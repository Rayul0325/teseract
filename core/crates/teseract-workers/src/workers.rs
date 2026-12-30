//! Does what [`crate::plan`] decides, with real programs.

use std::collections::HashMap;
use std::io;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc;
use std::sync::{Arc, Condvar, Mutex, MutexGuard, PoisonError, Weak};
use std::thread;
use std::time::{Duration, Instant};

use serde::Serialize;
use teseract_core::order::{Ordered, Rank};
use teseract_core::{ClientId, ClientRole, Error, Language, RecordingId, Settings, Text, WorkerState};
use teseract_link::{Game, Graphics, Hello, LaunchProfile, Place, ToCore, ToGame};
use teseract_store::{DataFolder, Store};

use crate::folder::{self, ARGUMENTS};
use crate::plan::{Ask, Do, GB, Measured, Plan, TicketId, Wide, Work, WorkerLimits, core_closes, link_broke};
use crate::profile::{GameProfile, GameProfiles, VersionLine};
use crate::sys::{self, Process, Start};
use crate::{crash, launch, log};

/// The link to one background game.
pub trait Channel: Send + Sync + 'static {
    /// Asks the game to close: `worker_stop`. Must not wait.
    fn ask_to_close(&self);

    /// The game is lost for whoever works with it, though it may still be closing. Nobody waits for its answers any more.
    fn give_up_requests(&self) {}

    /// Whether the link still works. Its end is known here a moment before [`Workers::gone`] is called.
    fn is_open(&self) -> bool;
}

impl Channel for Game {
    fn ask_to_close(&self) {
        // If the link is gone, the game is ended the hard way a little later.
        let _ = self.send(&ToGame::WorkerStop {}, Vec::new());
    }

    fn give_up_requests(&self) {
        self.link().give_up_requests();
    }

    fn is_open(&self) -> bool {
        !self.link().is_closed()
    }
}

/// Whoever works with a background game, such as a video being made. The calls must not wait for anything.
pub trait Holder: Send + Sync + 'static {
    /// The game is lost, and the work with it, though the program may still be closing. [`Lease::check`] says the same from now on.
    fn lost(&self, _game: ClientId, _why: &Error) {}

    /// Somebody else needs the game, and [`Lease::rest`] said that it is not needed here right now: send
    /// `export_cancel`, and drop the lease when the game is done with it.
    fn wanted(&self) {}
}

/// For work that only looks at [`Lease::check`].
impl Holder for () {}

/// Measures the memory of the computer.
pub trait Memory: Send + Sync + 'static {
    /// `None` if the system does not say; then only one game is started at a time.
    fn measure(&self) -> Option<Measured>;
}

/// Asks the system.
#[derive(Debug, Clone, Copy, Default)]
pub struct SystemMemory;

impl Memory for SystemMemory {
    fn measure(&self) -> Option<Measured> {
        sys::memory()
    }
}

/// Keeps [`GameProfiles`] from one start of the core to the next.
pub trait KeepProfiles: Send + Sync + 'static {
    /// What was saved last.
    fn load(&self) -> Result<Option<serde_json::Value>, Error>;
    /// Saves them, readable only by this user.
    fn save(&self, profiles: &GameProfiles) -> Result<(), Error>;
}

impl KeepProfiles for Store {
    fn load(&self) -> Result<Option<serde_json::Value>, Error> {
        self.game_profiles()
    }

    fn save(&self, profiles: &GameProfiles) -> Result<(), Error> {
        self.save_game_profiles(profiles)
    }
}

/// All background games of the core.
///
/// Every method can be called from any thread, also from a [`teseract_link::Handler`], and none waits, except
/// [`Workers::stop`].
#[derive(Clone)]
pub struct Workers {
    shared: Arc<Shared>,
    /// Ends the games when the last copy of [`Workers`] is dropped.
    _owner: Arc<Owner>,
}

struct Owner(Weak<Shared>);

impl Drop for Owner {
    fn drop(&mut self) {
        if let Some(shared) = self.0.upgrade() {
            shared.close_all();
            shared.kill_all();
        }
    }
}

struct Shared {
    folder: PathBuf,
    memory: Box<dyn Memory>,
    /// Gone after the end, because it may hold the lock of the Teseract folder, which the next core needs.
    keep: Mutex<Option<Box<dyn KeepProfiles>>>,
    began: Instant,
    state: Ordered<State>,
    /// Something happened, so there may be something to do.
    news: Condvar,
    /// A game ended.
    ended: Condvar,
}

struct State {
    plan: Plan,
    profiles: GameProfiles,
    running: HashMap<ClientId, Running>,
    tickets: HashMap<TicketId, Arc<Seat>>,
    leases: HashMap<ClientId, Arc<Held>>,
    /// The next step should come at once.
    is_new: bool,
    /// See [`Workers::leave`].
    leaving: bool,
    over: bool,
    /// The last measured free memory, for `status`.
    free: Option<u64>,
    /// How many games had to be ended by force after they had begun to draw.
    forced: u32,
}

#[derive(Default)]
struct Running {
    /// `None` while its folder is being made ready.
    process: Option<Arc<Process>>,
    channel: Option<Arc<dyn Channel>>,
    killed: bool,
    /// It has heard that it is welcome, so it may have something on the graphics card.
    may_draw: bool,
    /// How it draws, as it says, and how the user's game draws, as `--graphicsBackend` says.
    graphics: Option<Graphics>,
    wanted: Option<Graphics>,
    /// It was told to use Vulkan, because OpenGL broke.
    opengl_broke: bool,
    /// It was told to draw in another way than the usual ones, to go on with a video that began so.
    special: Option<Graphics>,
}

impl Running {
    /// It did not close when it was asked. One that never was welcome has drawn nothing yet.
    const fn is_forced(&self) -> bool {
        self.killed && self.may_draw
    }

    /// For the log.
    const fn how_it_ends(&self) -> &'static str {
        match (self.killed, self.may_draw) {
            (false, _) => "by itself",
            (true, true) => "by force",
            (true, false) => "by force, before it drew anything,",
        }
    }

    /// Why it does not draw like the user's game, if so.
    fn fell_back(&self) -> Option<Text> {
        if self.graphics != Some(Graphics::Vulkan) || self.special.is_some() {
            return None;
        }
        if self.opengl_broke {
            return Some(broke_text());
        }
        (self.wanted == Some(Graphics::Opengl)).then(fallback_text)
    }
}

fn broke_text() -> Text {
    Text::new(
        "뒤쪽 게임이 OpenGL로 그리다가 꺼져서 지금은 Vulkan으로 그리고 있어요. 그림이 조금 다를 수 있어요. 내 게임을 다시 켜면 OpenGL로 다시 해 봐요.",
        "A hidden game that drew with OpenGL broke, so hidden games draw with Vulkan now. Pictures may look slightly different. After you start your game again, OpenGL is tried again.",
    )
}

fn fallback_text() -> Text {
    Text::new(
        "내 게임은 OpenGL로 그리지만, 뒤쪽 게임은 이 컴퓨터에서 OpenGL로 숨어서 그릴 수 없어 Vulkan으로 그리고 있어요. 그림이 조금 다를 수 있어요.",
        "Your game draws with OpenGL, but a hidden game cannot do that on this computer, so it draws with Vulkan. Pictures may look slightly different.",
    )
}

/// Where the answer to a ticket is put.
struct Seat {
    answer: Mutex<Option<Result<Lease, Error>>>,
    short_of: Mutex<Option<Error>>,
    here: Condvar,
    holder: Arc<dyn Holder>,
}

/// What a lease and the supervisor share. `channel` is always there: only connected games get work.
struct Held {
    work: Work,
    channel: Option<Arc<dyn Channel>>,
    lost: Mutex<Option<Error>>,
    holder: Arc<dyn Holder>,
}

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    // Nothing here is left half changed by a panic.
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}

impl Workers {
    /// Gets ready. Starts no game: that happens when somebody asks for one.
    pub fn new(
        data: &DataFolder,
        settings: &Settings,
        memory: impl Memory,
        keep: impl KeepProfiles,
    ) -> Result<Self, Error> {
        Self::with_limits(data, WorkerLimits::of(settings), memory, keep)
    }

    /// The same with limits of your choice, for tests.
    pub fn with_limits(
        data: &DataFolder,
        limits: WorkerLimits,
        memory: impl Memory,
        keep: impl KeepProfiles,
    ) -> Result<Self, Error> {
        // A file that cannot be read must not keep the core from starting. The user's game fills it again.
        let profiles = keep.load().ok().flatten().map(GameProfiles::read).unwrap_or_default();
        let shared = Arc::new(Shared {
            folder: std::path::absolute(data.workers()).map_err(Error::internal)?,
            memory: Box::new(memory),
            keep: Mutex::new(Some(Box::new(keep))),
            began: Instant::now(),
            state: Ordered::new(
                Rank::Workers,
                State {
                    plan: Plan::new(limits),
                    profiles,
                    running: HashMap::new(),
                    tickets: HashMap::new(),
                    leases: HashMap::new(),
                    is_new: false,
                    leaving: false,
                    over: false,
                    free: None,
                    forced: 0,
                },
            ),
            news: Condvar::new(),
            ended: Condvar::new(),
        });
        let owner = Arc::new(Owner(Arc::downgrade(&shared)));
        let supervised = Arc::clone(&shared);
        thread::Builder::new()
            .name("workers".to_owned())
            .spawn(move || supervised.supervise())
            .map_err(Error::internal)?;
        Ok(Self { shared, _owner: owner })
    }

    // What the link hears

    /// The user's game told how it was started. Of each version line, the game that started last is kept.
    pub fn remember(&self, hello: &Hello, told: LaunchProfile) -> Result<(), Error> {
        if hello.role != ClientRole::Main || told.game_dir.starts_with(&self.shared.folder) {
            return Ok(());
        }
        let mut state = self.shared.state.lock();
        let Some(line) = state.profiles.remember(hello, told) else { return Ok(()) };
        let usual = state.profiles.get(&line).and_then(GameProfile::usual_graphics);
        state.plan.usually_draws(&line, usual);
        state.plan.new_profile(&line);
        self.shared.tell(&mut state);
        // Under the lock, so that of two games the last one stays in the file too.
        lock(&self.shared.keep).as_ref().map_or(Ok(()), |keep| keep.save(&state.profiles))
    }

    /// A game is about to hear that it is welcome, and opens the graphics card then. From here on it is not ended at once any
    /// more. False if it is to end already: then it must not hear it.
    pub fn welcomes(&self, hello: &Hello) -> bool {
        let mut state = self.shared.state.lock();
        let may_draw = state.plan.welcomes(hello.client_id);
        if may_draw && let Some(running) = state.running.get_mut(&hello.client_id) {
            running.may_draw = true;
        }
        may_draw
    }

    /// A game with the role `worker` connected. False if this core did not start it, or if it is connected
    /// already: then close the link and do not count it as a game.
    pub fn connected(&self, hello: &Hello, channel: Arc<dyn Channel>) -> bool {
        let now = self.shared.now();
        let mut state = self.shared.state.lock();
        let ours = hello.role == ClientRole::Worker && state.plan.connected(hello.client_id, now);
        if ours && let Some(running) = state.running.get_mut(&hello.client_id) {
            running.channel = Some(channel);
        }
        self.shared.tell(&mut state);
        ours
    }

    /// Call it for every message of a background game. It reads `worker_state` and `game_state`, and takes
    /// everything else as a sign of life.
    pub fn heard(&self, game: ClientId, message: &ToCore) {
        let now = self.shared.now();
        let mut state = self.shared.state.lock();
        match message {
            ToCore::WorkerState { state: says, graphics } => {
                if let Some(running) = state.running.get_mut(&game) {
                    running.graphics = graphics.or(running.graphics);
                    if graphics.is_some() {
                        state.plan.draws(game, *graphics);
                    }
                }
                state.plan.says(game, *says, now);
                self.shared.tell(&mut state);
            }
            ToCore::GameState { place, open_recording, .. } => {
                state.plan.heard(game, now);
                state.plan.opened(game, open_recording.filter(|_| *place == Place::Replay));
            }
            // The supervisor looks at the time of the last sign when it wakes up. No need to wake it.
            _ => state.plan.heard(game, now),
        }
    }

    /// The link to a background game ended.
    pub fn gone(&self, game: ClientId) {
        let now = self.shared.now();
        self.shared.with_todo(|state| {
            if let Some(running) = state.running.get_mut(&game) {
                running.channel = None;
            }
            state.plan.link_ended(game, now)
        });
    }

    // Asking for a game

    /// Whether a recording of this version could be drawn: `version_mismatch` and `no_game_profile` if not.
    pub fn check(&self, mc_version: &str) -> Result<(), Error> {
        self.shared.state.lock().profiles.line_for(mc_version).map(|_| ())
    }

    /// Joins the line for a background game, and starts one if needed and possible.
    ///
    /// Fails at once with `version_mismatch` or `no_game_profile`. Later, [`Ticket::wait`] may give
    /// `not_enough_memory` (a video only if the computer never has so much), `client_busy` (only previews), or that the games keep breaking.
    pub fn ask(&self, ask: Ask, holder: Arc<dyn Holder>) -> Result<Ticket, Error> {
        let now = self.shared.now();
        let mut state = self.shared.state.lock();
        // A video that asks just now is about to hear that it stops. It waits, as it has not failed: the next core goes on with it.
        if state.over || state.leaving && ask.work != Work::Export {
            return Err(core_closes(ask.work));
        }
        let line = state.profiles.line_for(&ask.mc_version)?;
        // The profile may be from the last core.
        let usual = state.profiles.get(&line).and_then(GameProfile::usual_graphics);
        state.plan.usually_draws(&line, usual);
        let id = state.plan.ask(ask, line, now);
        let seat = Arc::new(Seat {
            answer: Mutex::new(None),
            short_of: Mutex::new(None),
            here: Condvar::new(),
            holder,
        });
        state.tickets.insert(id, Arc::clone(&seat));
        self.shared.tell(&mut state);
        Ok(Ticket { id, seat, shared: Arc::downgrade(&self.shared) })
    }

    /// Waits for a game and does the work with it. If the game breaks, the work is tried once more with another
    /// one, so it must be able to go on or begin again. `work` returns what went wrong as usual; whether it was the
    /// game that broke is looked up here.
    pub fn with_game<T>(
        &self,
        ask: &Ask,
        holder: &Arc<dyn Holder>,
        mut work: impl FnMut(&Lease) -> Result<T, Error>,
    ) -> Result<T, Error> {
        const TRIES: u32 = 2;
        let mut tried = 1;
        loop {
            let lease = self.ask(ask.clone(), Arc::clone(holder))?.wait()?;
            let result = work(&lease);
            match (result, lease.check()) {
                (Err(_), Err(broke @ Error::WorkerMemoryFull { .. })) => return Err(broke),
                (Err(_), Err(broke)) if tried == TRIES => return Err(broke),
                (Err(_), Err(_)) => tried += 1,
                (result, _) => return result,
            }
        }
    }

    /// How a background game draws, as far as that is known.
    pub fn graphics_of(&self, game: ClientId) -> Option<Graphics> {
        let state = self.shared.state.lock();
        let running = state.running.get(&game)?;
        running.graphics.or(running.special).or(if running.opengl_broke {
            Some(Graphics::Vulkan)
        } else {
            running.wanted
        })
    }

    /// How the user's own game of this version draws, as it said when it started.
    pub fn graphics_of_user(&self, mc_version: &str) -> Option<Graphics> {
        self.shared.state.lock().profiles.get(&VersionLine::of(mc_version))?.graphics()
    }

    /// What to say when a game had not enough memory for its work: what to set, and how much.
    pub fn memory_full(&self) -> Error {
        self.shared.state.lock().plan.memory_full()
    }

    // The rest

    /// The settings changed.
    pub fn set_settings(&self, settings: &Settings) {
        let mut state = self.shared.state.lock();
        state.plan.set_limits(WorkerLimits::of(settings));
        self.shared.tell(&mut state);
    }

    /// Whether anybody works with a background game or waits for one. Idle games do not count, and neither does
    /// [`Work::Upkeep`] that waits, since it may never get a game.
    pub fn is_working(&self) -> bool {
        let state = self.shared.state.lock();
        !state.leases.is_empty() || state.plan.waiting().any(|ask| ask.work != Work::Upkeep)
    }

    /// The same without whoever only waits for memory, which can take hours.
    pub fn is_busy(&self) -> bool {
        let state = self.shared.state.lock();
        !state.leases.is_empty() || state.plan.is_wanted()
    }

    /// The version lines for which a game has nothing to do and nobody waits: time for [`Work::Upkeep`], if its
    /// recording is not too wide for that game.
    pub fn idle_lines(&self) -> HashMap<VersionLine, Wide> {
        self.shared.state.lock().plan.idle_lines()
    }

    /// Whether the games are a reason for the core to stay: a game of the user is connected, or a background game has
    /// work or is wanted. An idle background game is none, though it is connected like any other. Pass
    /// [`teseract_link::Server::games`]. When the core closes after its two minutes, [`Workers::stop`] ends that game too.
    pub fn keep_core_open(&self, connected: &[Arc<Game>]) -> bool {
        connected.iter().any(|game| game.role() == ClientRole::Main) || self.is_working()
    }

    /// For the tool `status`, with texts in this language.
    pub fn view(&self, language: Language) -> WorkersView {
        let now = self.shared.now();
        let state = self.shared.state.lock();
        let plan = &state.plan;
        let count = |work| plan.waiting().filter(|ask| ask.work == work).count();
        WorkersView {
            most: plan.limits.most,
            memory_needed_gb: plan.limits.memory as f64 / GB,
            memory_free_gb: state.free.map(|free| free as f64 / GB),
            waiting_previews: count(Work::Preview),
            waiting_exports: count(Work::Export),
            games: plan
                .games()
                .iter()
                .map(|game| WorkerView {
                    client_id: game.id,
                    number: game.number,
                    state: game.state(),
                    mc_version: state
                        .profiles
                        .get(&game.line)
                        .map_or_else(|| game.line.to_string(), |profile| profile.mc_version.clone()),
                    working_for: game.working_for().map(|ask| format!("ai:{}", ask.who)),
                    open_recording: game.open,
                    graphics: state.running.get(&game.id).and_then(|running| running.graphics),
                    graphics_note: state
                        .running
                        .get(&game.id)
                        .and_then(Running::fell_back)
                        .map(|text| text.get(language).to_owned()),
                    closes_in_seconds: plan.closes_at(game).map(|at| at.saturating_sub(now).as_secs()),
                })
                .collect(),
        }
    }

    /// How many games did not close in time, though they were asked, and were ended by force.
    pub fn ended_by_force(&self) -> u32 {
        self.shared.state.lock().forced
    }

    /// The core begins to end. Refuses everything from now on, and asks all games to close but those that draw a video: these
    /// are asked as soon as the video has let go of them. Does not wait. [`Workers::stop_until`] comes later.
    pub fn leave(&self) {
        let now = self.shared.now();
        self.shared.with_todo(|state| {
            state.leaving = true;
            state.plan.begin_to_end(now)
        });
    }

    /// Refuses everything from now on, asks all games to close, and waits until they are gone. Those that do not
    /// listen are ended after a few seconds. Call it before the server of the link stops.
    pub fn stop(&self) {
        let longest = self.shared.state.lock().plan.limits.close + Duration::from_secs(5);
        self.stop_until(Instant::now() + longest);
    }

    /// The same, but at this moment every game that is still there is ended the hard way. False if there was one.
    pub fn stop_until(&self, until: Instant) -> bool {
        self.shared.close_all();
        let mut state = self.shared.state.lock();
        while !state.running.is_empty()
            && let Some(left) = until.checked_duration_since(Instant::now())
        {
            state = state.wait_at_most(&self.shared.ended, left);
        }
        let all_left = state.running.is_empty();
        drop(state);
        self.shared.kill_all();
        all_left
    }
}

impl Shared {
    fn now(&self) -> Duration {
        self.began.elapsed()
    }

    /// Wakes the supervisor.
    fn tell(&self, state: &mut State) {
        state.is_new = true;
        self.news.notify_all();
    }

    /// Changes something and does what follows from it.
    fn with_todo(self: &Arc<Self>, change: impl FnOnce(&mut State) -> Vec<Do>) {
        let mut state = self.state.lock();
        let todo = change(&mut state);
        self.tell(&mut state);
        let calls = self.act(&mut state, todo);
        drop(state);
        calls.into_iter().for_each(|call| call());
    }

    fn close_all(self: &Arc<Self>) {
        let now = self.now();
        self.with_todo(|state| {
            state.over = true;
            state.plan.close_all(now)
        });
    }

    /// The thread that decides. Sleeps until something happens or a time limit is reached.
    fn supervise(self: Arc<Self>) {
        let mut state = self.state.lock();
        loop {
            if state.over && state.running.is_empty() {
                return;
            }
            state.is_new = false;
            let mut step = state.plan.step(self.now(), None);
            if step.measure {
                // Takes a moment, so nobody has to wait for the lock.
                drop(state);
                let measured = self.memory.measure();
                state = self.state.lock();
                state.free = measured.map(|memory| memory.free);
                let one = state.plan.enough_for_one();
                let enough_for_one = Measured { free: one, all: one };
                let more = state.plan.step(self.now(), Some(measured.unwrap_or(enough_for_one)));
                step.todo.extend(more.todo);
                step.wake = more.wake;
            }
            let calls = self.act(&mut state, step.todo);
            if !calls.is_empty() {
                drop(state);
                calls.into_iter().for_each(|call| call());
                state = self.state.lock();
            }
            while !state.is_new {
                let Some(wake) = step.wake else {
                    state = state.wait(&self.news);
                    continue;
                };
                let Some(left) = wake.checked_sub(self.now()).filter(|left| !left.is_zero()) else { break };
                state = state.wait_at_most(&self.news, left);
            }
        }
    }

    /// Does what was decided. Calls to code outside are given back, to be made without the lock.
    fn act(self: &Arc<Self>, state: &mut State, todo: Vec<Do>) -> Vec<Box<dyn FnOnce()>> {
        let mut calls: Vec<Box<dyn FnOnce()>> = Vec::new();
        for todo in todo {
            match todo {
                Do::Start { id, number, line, graphics, heap_mb } => {
                    let profile = state.profiles.get(&line).cloned();
                    let wanted = profile.as_ref().and_then(GameProfile::graphics);
                    let opengl_broke = profile.as_ref().is_some_and(|profile| profile.opengl_broke);
                    let running = Running { wanted, opengl_broke, special: graphics, ..Running::default() };
                    state.running.insert(id, running);
                    // It may break before it can say so itself.
                    let told = graphics.or_else(|| profile.as_ref()?.usual_graphics());
                    state.plan.draws(id, told);
                    let other = graphics.or(opengl_broke.then_some(Graphics::Vulkan));
                    let shared = Arc::clone(self);
                    let run = move || shared.run(id, number, profile, other, heap_mb);
                    if let Err(error) = thread::Builder::new().name(format!("worker-{number}")).spawn(run) {
                        state.running.remove(&id);
                        let todo = state.plan.not_started(id, &Error::internal(error), self.now());
                        calls.extend(self.act(state, todo));
                    }
                }
                Do::Grant { ticket, id } => {
                    let Some(seat) = state.tickets.remove(&ticket) else { continue };
                    let game = state.plan.games().iter().find(|game| game.id == id);
                    let held = Arc::new(Held {
                        lost: Mutex::new(None),
                        holder: Arc::clone(&seat.holder),
                        channel: state.running.get(&id).and_then(|running| running.channel.clone()),
                        work: game.and_then(|game| game.working_for()).map_or(Work::Export, |ask| ask.work),
                    });
                    let had = game.and_then(|game| game.open);
                    state.leases.insert(id, Arc::clone(&held));
                    let lease = Lease { id, had, held, shared: Arc::downgrade(self), fit: true.into() };
                    // If nobody sits there any more, dropping the lease gives the game back. Not under this lock.
                    calls.push(Box::new(move || seat.put(Ok(lease))));
                }
                Do::Refuse { ticket, error } => {
                    if let Some(seat) = state.tickets.remove(&ticket) {
                        seat.put(Err(error));
                    }
                }
                Do::Short { ticket, why } => {
                    if let Some(seat) = state.tickets.get(&ticket) {
                        *lock(&seat.short_of) = why;
                    }
                }
                Do::GiveUpOpengl { line } => {
                    if state.profiles.give_up_opengl(&line)
                        && let Some(keep) = &*lock(&self.keep)
                    {
                        // If it cannot be saved, the next core finds out in the same way.
                        let _ = keep.save(&state.profiles);
                    }
                }
                Do::Lost { id, error } => {
                    if let Some(held) = state.leases.remove(&id) {
                        *lock(&held.lost) = Some(error.clone());
                        calls.push(Box::new(move || {
                            if let Some(channel) = &held.channel {
                                channel.give_up_requests();
                            }
                            held.holder.lost(id, &error);
                        }));
                    }
                }
                Do::Wanted { id } => {
                    if let Some(held) = state.leases.get(&id).cloned() {
                        calls.push(Box::new(move || held.holder.wanted()));
                    }
                }
                Do::Close { id } => {
                    // Without a link it closes by itself: it has noticed that too.
                    if let Some(channel) = state.running.get(&id).and_then(|running| running.channel.clone())
                    {
                        calls.push(Box::new(move || channel.ask_to_close()));
                    }
                }
                Do::Kill { id } => calls.extend(kill(state, id)),
            }
        }
        calls
    }

    /// The life of one game, on a thread of its own.
    fn run(
        self: Arc<Self>,
        id: ClientId,
        number: u32,
        profile: Option<GameProfile>,
        graphics: Option<Graphics>,
        heap_mb: u64,
    ) {
        let started = profile
            .ok_or(Error::NoGameProfile)
            .and_then(|profile| self.start(id, number, &profile, graphics, heap_mb));
        let end = match started {
            Ok((process, output)) => {
                let shared = Arc::clone(&self);
                let path = log::path(&self.folder, number);
                let mut last = Instant::now();
                let (done, read) = mpsc::channel();
                let keep = move || {
                    let mut mods_fit = true;
                    log::keep(output, &path, |line| {
                        mods_fit &= !launch::says_mods_do_not_fit(line);
                        if launch::says_memory_is_full(line) {
                            shared.state.lock().plan.memory_is_full(id);
                        }
                        // Printing is a sign of life. Once a second is enough.
                        if last.elapsed() >= Duration::from_secs(1) {
                            last = Instant::now();
                            shared.state.lock().plan.heard(id, shared.now());
                        }
                    });
                    let _ = done.send(mods_fit);
                };
                if thread::Builder::new().name(format!("worker-log-{number}")).spawn(keep).is_err() {
                    process.kill();
                }
                let code = process.wait();
                let has_report = crash::keep(&self.folder, number);
                let crashed = has_report || code.is_some_and(sys::is_crash);
                // The last lines may still be on their way.
                let mods_fit = read.recv_timeout(Duration::from_secs(2)).unwrap_or(true);
                let how = self.state.lock().running.get(&id).map_or("by force", Running::how_it_ends);
                log::end(&log::path(&self.folder, number), code, how);
                Ok((mods_fit, crashed))
            }
            Err(error) => Err(error),
        };
        let now = self.now();
        self.with_todo(|state| {
            let killed = state.running.remove(&id).is_none_or(|running| running.killed);
            self.ended.notify_all();
            match end {
                Err(error) if !killed => state.plan.not_started(id, &error, now),
                Ok((false, _)) if !killed => state.plan.mods_do_not_fit(id, now),
                Ok((_, crashed)) => state.plan.ended(id, now, crashed),
                // It was told to end before it began.
                Err(_) => state.plan.ended(id, now, false),
            }
        });
    }

    fn start(
        &self,
        id: ClientId,
        number: u32,
        profile: &GameProfile,
        graphics: Option<Graphics>,
        heap_mb: u64,
    ) -> Result<(Arc<Process>, io::PipeReader), Error> {
        // Once a second is enough.
        let last = Mutex::new(Instant::now());
        let alive = || {
            let mut last = lock(&last);
            if last.elapsed() >= Duration::from_secs(1) {
                *last = Instant::now();
                self.state.lock().plan.heard(id, self.now());
            }
        };
        let folder = folder::prepare(&self.folder, number, profile, &alive)?;
        let failed = |error: io::Error| folder::failed(&folder, &error);
        let args = launch::argument_file(&launch::arguments(profile, &folder, heap_mb, id, graphics))
            .map_err(|error| match error.kind() {
                io::ErrorKind::InvalidData => unreadable_path(),
                _ => failed(error),
            })?;
        std::fs::write(folder.join(ARGUMENTS), args).map_err(failed)?;
        let start = Start {
            program: &launch::program(profile),
            argument: &format!("@{ARGUMENTS}"),
            folder: &folder,
            unset: launch::unwanted_variables(std::env::vars_os().map(|(name, _)| name)),
        };
        let is_wanted = || self.state.lock().running.get(&id).is_some_and(|running| !running.killed);
        let not_wanted = || Error::internal("the game was not needed any more");
        if !is_wanted() {
            return Err(not_wanted());
        }
        // Not under the lock: another program may be starting, and everybody would wait for that.
        let (process, output) = Process::start(&start).map_err(failed)?;
        let process = Arc::new(process);
        let mut state = self.state.lock();
        // Whoever ended it meanwhile had nothing to end yet.
        let Some(running) = state.running.get_mut(&id).filter(|running| !running.killed) else {
            drop(state);
            process.kill();
            process.wait();
            return Err(not_wanted());
        };
        running.process = Some(Arc::clone(&process));
        state.plan.heard(id, self.now());
        Ok((process, output))
    }

    fn kill_all(&self) {
        // Dropped after the lock: whatever its end does may want to look here.
        let last = lock(&self.keep).take();
        drop(last);
        let mut state = self.state.lock();
        state.over = true;
        let all: Vec<ClientId> = state.running.keys().copied().collect();
        let calls: Vec<_> = all.into_iter().filter_map(|id| kill(&mut state, id)).collect();
        self.tell(&mut state);
        drop(state);
        calls.into_iter().for_each(|call| call());
    }
}

/// Marks the game as ended and gives the call that does it.
fn kill(state: &mut State, id: ClientId) -> Option<Box<dyn FnOnce()>> {
    let running = state.running.get_mut(&id)?;
    let is_new = !std::mem::replace(&mut running.killed, true);
    let process = running.process.clone()?;
    state.forced += u32::from(is_new && running.is_forced());
    Some(Box::new(move || process.kill()))
}

fn unreadable_path() -> Error {
    Error::Unsupported {
        problem: Text::new(
            "마크나 Teseract 폴더의 이름에 자바가 읽지 못하는 글자가 있어서 뒤쪽 게임을 켤 수 없어요.",
            "A folder of Minecraft has letters in its name that Java cannot read, so no background game can start.",
        ),
        fix: Text::new(
            "마크를 영어로 된 이름의 폴더에 깔고 한 번 켠 뒤 다시 해 주세요.",
            "Install Minecraft in a folder with a name in plain English letters, start it once, and try again.",
        ),
    }
}

impl Seat {
    fn put(&self, answer: Result<Lease, Error>) {
        let old = lock(&self.answer).replace(answer);
        self.here.notify_all();
        drop(old);
    }
}

/// A place in the line for a background game. Dropping it leaves the line.
pub struct Ticket {
    id: TicketId,
    seat: Arc<Seat>,
    shared: Weak<Shared>,
}

impl Ticket {
    /// Waits for the turn.
    pub fn wait(self) -> Result<Lease, Error> {
        let mut answer = lock(&self.seat.answer);
        loop {
            if let Some(answer) = answer.take() {
                return answer;
            }
            answer = self.seat.here.wait(answer).unwrap_or_else(PoisonError::into_inner);
        }
    }

    /// Waits at most this long. `None` if the turn has not come; the place in the line stays. After an answer
    /// there is no other.
    pub fn wait_for(&self, time: Duration) -> Option<Result<Lease, Error>> {
        let answer = lock(&self.seat.answer);
        let waited = self.seat.here.wait_timeout_while(answer, time, |answer| answer.is_none());
        waited.unwrap_or_else(PoisonError::into_inner).0.take()
    }

    /// `not_enough_memory` while that is why nothing happens. Only for a video, which waits until there is room; a preview gets
    /// it as its answer.
    pub fn short_of(&self) -> Option<Error> {
        lock(&self.seat.short_of).clone()
    }
}

impl Drop for Ticket {
    fn drop(&mut self) {
        if let Some(shared) = self.shared.upgrade() {
            let mut state = shared.state.lock();
            state.plan.leave(self.id);
            state.tickets.remove(&self.id);
            shared.tell(&mut state);
        }
        // The turn may have come just now. Then the game goes back.
        let answer = lock(&self.seat.answer).take();
        drop(answer);
    }
}

/// Having a background game. Nobody else gets it until this is dropped, which gives it back.
///
/// Drop it only when the game is done with the last order: after its answer to `preview_request`, or after
/// `done`, `failed` or `cancelled` of a video.
pub struct Lease {
    id: ClientId,
    had: Option<RecordingId>,
    held: Arc<Held>,
    shared: Weak<Shared>,
    fit: AtomicBool,
}

impl std::fmt::Debug for Lease {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Lease").field("id", &self.id).field("had", &self.had).finish_non_exhaustive()
    }
}

impl Lease {
    /// The game. It is connected.
    pub const fn game(&self) -> ClientId {
        self.id
    }

    /// The recording it had open when it was given out, so that it need not be opened again.
    pub const fn open_recording(&self) -> Option<RecordingId> {
        self.had
    }

    /// Fails if the game is gone, with the reason in plain words.
    pub fn check(&self) -> Result<(), Error> {
        // Not while the plan is asked: whoever has the lock of the plan may want this one.
        let lost = lock(&self.held.lost).clone();
        match lost {
            Some(why) => Err(why),
            None if self.is_connected() => Ok(()),
            None => Err(self.why_broken()),
        }
    }

    /// The link just ended, and the plan has not heard of it yet. It may know the reason already.
    fn why_broken(&self) -> Error {
        let shared = self.shared.upgrade();
        let full = shared.and_then(|shared| shared.state.lock().plan.full_memory_of(self.id));
        full.unwrap_or_else(|| link_broke(self.held.work))
    }

    fn is_connected(&self) -> bool {
        self.held.channel.as_ref().is_some_and(|channel| channel.is_open())
    }

    /// Says that the game is not needed for now, as while a video is paused, or that it is needed again. While it
    /// rests, [`Holder::wanted`] may ask for it.
    pub fn rest(&self, rests: bool) {
        if let Some(shared) = self.shared.upgrade() {
            let mut state = shared.state.lock();
            state.plan.rest(self.id, rests, shared.now());
            shared.tell(&mut state);
        }
    }

    /// Something is wrong with the game, such as an answer that makes no sense. It is closed instead of being used
    /// again.
    pub fn spoil(&self) {
        self.fit.store(false, Ordering::SeqCst);
    }
}

impl Drop for Lease {
    fn drop(&mut self) {
        let Some(shared) = self.shared.upgrade() else { return };
        let fit = self.fit.load(Ordering::SeqCst);
        let now = shared.now();
        shared.with_todo(|state| {
            // After `lost` the lease was taken out already.
            if state.leases.remove(&self.id).is_none() {
                return Vec::new();
            }
            if !self.is_connected() {
                return state.plan.link_ended(self.id, now);
            }
            state.plan.give_back(self.id, fit, now);
            if fit { Vec::new() } else { vec![Do::Close { id: self.id }] }
        });
    }
}

/// The background games, for the tool `status`.
#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct WorkersView {
    /// `worker_max`
    pub most: usize,
    /// `worker_memory_gb`
    pub memory_needed_gb: f64,
    /// When it was last measured, which happens before a game starts.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub memory_free_gb: Option<f64>,
    /// Previews without a game.
    pub waiting_previews: usize,
    /// Videos without a game.
    pub waiting_exports: usize,
    /// Every game that runs, also while it starts or closes.
    pub games: Vec<WorkerView>,
}

/// One background game, for the tool `status`.
#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct WorkerView {
    /// The same as in the list of connected games.
    pub client_id: ClientId,
    /// The name of its folder in `workers`, and of its log.
    pub number: u32,
    /// What it does.
    pub state: WorkerState,
    /// Such as `26.4.1`.
    pub mc_version: String,
    /// Who asked for the work, as `ai:<name>`.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub working_for: Option<String>,
    /// The recording it has open.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub open_recording: Option<RecordingId>,
    /// How it really draws, once it has said so.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub graphics: Option<Graphics>,
    /// Set if it cannot draw the way the user's game does.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub graphics_note: Option<String>,
    /// Without new work.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub closes_in_seconds: Option<u64>,
}
