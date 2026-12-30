//! Decides who gets which background game, and when one starts or ends. Only decides: it knows no processes, no
//! link and no clock, so the tests can play through hours in a moment. [`crate::Workers`] does what it says.

use std::collections::{HashMap, HashSet};
use std::time::Duration;

use teseract_core::{AiName, BusyReason, ClientId, Error, RecordingId, Settings, Text, WorkerState};

use teseract_link::Graphics;

use crate::VersionLine;

/// What a background game is needed for. Earlier ones go first, but nothing that runs is ever cut off.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub enum Work {
    /// Pictures an AI waits for.
    Preview,
    /// Bringing in a recording of another mod.
    Import,
    /// A video.
    Export,
    /// Restart points and other things nobody waits for. Never starts a game; it is done when one is there anyway.
    Upkeep,
}

/// A request for a background game. Only AIs, scripts and the command line make them, so a person is never in
/// this line.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Ask {
    /// What for.
    pub work: Work,
    /// Who asked. Everybody in the line gets a game in turn, however much each one asks for.
    pub who: AiName,
    /// The `mc_version` of the recording.
    pub mc_version: String,
    /// The recording. A game that has it open already is preferred.
    pub recording: RecordingId,
    /// Only a game that draws like this, for a video whose first part was drawn so. `None` if any will do.
    pub graphics: Option<Graphics>,
    /// How large the land of the recording is, in bytes: its largest start state, unpacked. A wide view needs more memory.
    pub land: u64,
}

/// What a wide land needs beside the memory of an ordinary game, in bytes. Measured with 12, 24 and 32 chunks around the
/// player, with and without shaders, on Windows and on a Mac: up to about 40 MB of land (12 chunks have 28, 24 have 100, 32
/// have 170) the usual 4 GB are right, and every byte above needs about sixteen, for Java, the meshes and the graphics card.
/// In steps, so that a slightly wider recording does not need a new game.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, PartialOrd, Ord)]
pub struct Wide(u64);

impl Wide {
    const USUAL: u64 = 40 << 20;
    const EACH: u64 = 16;
    const STEP: u64 = 512 << 20;

    pub(crate) const fn of(land: u64) -> Self {
        let more = land.saturating_sub(Self::USUAL).saturating_mul(Self::EACH);
        Self(more.div_ceil(Self::STEP).saturating_mul(Self::STEP))
    }

    /// Whether a game with this much more is good for such a land.
    pub fn holds(self, land: u64) -> bool {
        Self::of(land) <= self
    }

    /// The memory of the whole game.
    const fn with(self, usual: u64) -> u64 {
        usual.saturating_add(self.0)
    }
}

/// How much of the memory of a game is Java's, in megabytes. Three quarters are not: the meshes, what the graphics driver
/// keeps, and the pictures. Many mods need more, which the user allows with `worker_memory_gb`.
pub(crate) fn heap_mb(memory: u64) -> u64 {
    (memory >> 22).clamp(512, 4096)
}

/// WorkerLimits of time and number.
#[derive(Debug, Clone, PartialEq)]
pub struct WorkerLimits {
    /// How many games may run at once: `worker_max`.
    pub most: usize,
    /// Free memory needed to start one for a recording with an ordinary view, in bytes: `worker_memory_gb`.
    pub memory: u64,
    /// A game without work for this long is closed: `worker_idle_seconds`.
    pub idle: Duration,
    /// How long a preview waits for its place, not counting the time a game takes to start: `preview_wait_seconds`.
    pub preview_wait: Duration,
    /// A starting game that prints nothing and says nothing for this long hangs.
    pub start_silence: Duration,
    /// No start takes longer than this.
    pub start_longest: Duration,
    /// A working game that says nothing for this long hangs. Opening a long recording and preparing shaders are the
    /// longest silences of a healthy game.
    pub work_silence: Duration,
    /// How long a game may take to clean up after its work.
    pub finish: Duration,
    /// How long a game may take to close by itself.
    pub close: Duration,
    /// After this many games in a row that broke, no more are started for a while.
    pub tries: u32,
    /// How long that is.
    pub rest: Duration,
    /// How long a game works before the memory it takes shows in what the system says.
    pub settle: Duration,
    /// How often to look whether memory became free while somebody waits for it.
    pub look_again: Duration,
    /// How long a video waits for memory at most.
    pub memory_wait: Duration,
}

impl Default for WorkerLimits {
    fn default() -> Self {
        Self::of(&Settings::default())
    }
}

impl WorkerLimits {
    /// The usual limits with the numbers from the settings.
    pub fn of(settings: &Settings) -> Self {
        let seconds = |seconds: u32| Duration::from_secs(seconds.into());
        Self {
            most: usize::try_from(settings.worker_max.get()).unwrap_or(usize::MAX),
            memory: (settings.worker_memory_gb * GB) as u64,
            idle: seconds(settings.advanced.worker_idle_seconds),
            preview_wait: seconds(settings.advanced.preview_wait_seconds),
            start_silence: seconds(120),
            start_longest: seconds(600),
            work_silence: seconds(120),
            finish: seconds(30),
            close: seconds(10),
            tries: 2,
            rest: seconds(60),
            settle: seconds(30),
            look_again: seconds(10),
            memory_wait: seconds(2 * 60 * 60),
        }
    }
}

pub(crate) const GB: f64 = (1_u64 << 30) as f64;

/// The memory of the computer, in bytes.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Measured {
    /// What programs can still get.
    pub free: u64,
    /// All there is.
    pub all: u64,
}

impl Measured {
    /// The system and what always runs beside it take at least this much, so it is not worth waiting for.
    const TAKEN: u64 = 2 << 30;

    const fn can_ever_have(self, needed: u64) -> bool {
        needed <= self.all.saturating_sub(Self::TAKEN)
    }
}

pub(crate) type TicketId = u64;

/// Something to do now.
#[derive(Debug, Clone, PartialEq)]
pub(crate) enum Do {
    /// Start a game with this id and number. Afterwards tell `ended`, or `not_started`. `graphics` is set if it must
    /// draw in another way than the usual ones. `heap_mb` is for Java.
    Start { id: ClientId, number: u32, line: VersionLine, graphics: Option<Graphics>, heap_mb: u64 },
    /// Give the game to the ticket.
    Grant { ticket: TicketId, id: ClientId },
    /// Tell the ticket why it gets none.
    Refuse { ticket: TicketId, error: Error },
    /// Tell the ticket what it waits for, or that it does not wait for that any more. It stays in the line.
    Short { ticket: TicketId, why: Option<Error> },
    /// Hidden games of this line draw with Vulkan from now on, because one that drew with OpenGL broke.
    GiveUpOpengl { line: VersionLine },
    /// Tell who has the game that it is gone.
    Lost { id: ClientId, error: Error },
    /// Tell who has the game, and does not need it at the moment, that others do.
    Wanted { id: ClientId },
    /// Ask the game to close. If its link is gone it has begun to close by itself, and only gets its time.
    Close { id: ClientId },
    /// End the game at once: it has not heard that it is welcome, so it has nothing on the graphics card, or it did not close in time.
    Kill { id: ClientId },
}

/// What [`Plan::step`] decided.
#[derive(Debug, Default)]
pub(crate) struct Step {
    pub(crate) todo: Vec<Do>,
    /// Whether to call it again with the free memory.
    pub(crate) measure: bool,
    /// When to call it again even if nothing happens.
    pub(crate) wake: Option<Duration>,
}

#[derive(Debug, Clone, PartialEq)]
enum Phase {
    Starting,
    /// Waiting for work since `Game::since`.
    Ready,
    /// Working for a ticket. `resting`: a paused video that keeps the game for now.
    Working {
        ask: Ask,
        resting: Option<Duration>,
        told: bool,
    },
    /// The work was given back, but the game has not said yet that it is done with it.
    Finishing,
    Closing {
        killed: bool,
    },
}

#[derive(Debug, Clone)]
pub(crate) struct Game {
    pub(crate) id: ClientId,
    pub(crate) number: u32,
    pub(crate) line: VersionLine,
    phase: Phase,
    /// Since when it is in this phase.
    since: Duration,
    /// Its last sign of life.
    heard: Duration,
    connected: bool,
    /// It has heard that it is welcome. Until then it does not touch the graphics card.
    may_draw: bool,
    /// The recording it has open.
    pub(crate) open: Option<RecordingId>,
    /// When it was first given work. Some time later its memory shows in what the system says is used.
    first_work: Option<Duration>,
    says_busy: bool,
    /// How it draws, as far as that is known.
    graphics: Option<Graphics>,
    /// It is one of the usual ones and draws with OpenGL, so there is Vulkan to try instead.
    opengl: bool,
    /// It was started to draw in another way than the usual ones, for whoever asked for that.
    special: Option<Graphics>,
    /// It was started with so much more memory than usual.
    wide: Wide,
    /// It stopped by itself while it was loading or drawing with OpenGL. Whether it crashed or somebody ended it shows
    /// when the program is gone.
    suspect: bool,
    /// It said that its memory is full, so that is why it breaks.
    memory_full: bool,
    /// The next game would be started in another way: the user's game was started again since, maybe with other mods or
    /// shaders, or OpenGL was given up.
    outdated: bool,
}

impl Game {
    pub(crate) const fn state(&self) -> WorkerState {
        match self.phase {
            Phase::Starting => WorkerState::Starting,
            Phase::Ready => WorkerState::Ready,
            Phase::Working { .. } | Phase::Finishing => WorkerState::Busy,
            Phase::Closing { .. } => WorkerState::Stopping,
        }
    }

    pub(crate) const fn working_for(&self) -> Option<&Ask> {
        match &self.phase {
            Phase::Working { ask, .. } => Some(ask),
            _ => None,
        }
    }

    /// It is not needed any more, or of no use. A program that is ended while the graphics card draws for it can take the whole
    /// computer along, so one that has begun to draw is always asked, and has its time to close.
    fn close(&mut self, now: Duration) -> Do {
        self.enter(Phase::Closing { killed: !self.may_draw }, now);
        if self.may_draw { Do::Close { id: self.id } } else { Do::Kill { id: self.id } }
    }

    fn enter(&mut self, phase: Phase, now: Duration) {
        self.phase = phase;
        self.since = now;
        self.heard = now;
    }

    const fn is_closing(&self) -> bool {
        matches!(self.phase, Phase::Closing { .. })
    }

    /// Whether it is good for somebody who wants pictures drawn like this, of a land like this.
    fn fits(&self, wish: Option<Graphics>, wide: Wide) -> bool {
        self.wide >= wide && self.draws_like(wish)
    }

    fn draws_like(&self, wish: Option<Graphics>) -> bool {
        match wish {
            None => self.special.is_none(),
            // One that was started for it counts also if it draws in another way in the end. Nothing better will come.
            Some(_) => self.graphics == wish || self.special == wish,
        }
    }
}

#[derive(Debug)]
struct Waiting {
    ticket: TicketId,
    ask: Ask,
    line: VersionLine,
    /// Only the time in which no game was starting for it.
    waited: Duration,
    /// Until when that is counted.
    counted: Duration,
    /// What it was told last with [`Do::Short`].
    short: Option<Error>,
    /// Since when it waits for that.
    short_since: Option<Duration>,
}

/// Games of one line that broke in a row.
#[derive(Debug, Default)]
struct Trouble {
    broken: u32,
    /// Start none before this.
    until: Option<Duration>,
    why: Why,
}

/// Why games break.
#[derive(Debug, Default, Clone, PartialEq)]
enum Why {
    #[default]
    Unknown,
    Mods,
    Memory,
}

/// The games, the line of requests, and the rules.
#[derive(Debug)]
pub(crate) struct Plan {
    pub(crate) limits: WorkerLimits,
    games: Vec<Game>,
    waiting: Vec<Waiting>,
    trouble: HashMap<VersionLine, Trouble>,
    /// How the usual games draw.
    usual: HashMap<VersionLine, Graphics>,
    /// When each one had its last turn, counted in turns.
    served: HashMap<(Work, AiName), u64>,
    turns: u64,
    last_ticket: TicketId,
    /// Somebody waits only because there was too little memory at this time.
    short_since: Option<Duration>,
    /// The lines for which a game was starting at the end of the last step.
    starting: HashSet<VersionLine>,
    /// The core begins to end, and only videos still have their games.
    leaving: bool,
    /// The core is closing.
    over: bool,
}

/// The words for a game that broke.
fn broke(ko: &str, en: &str) -> Text {
    Text::new(ko, en)
}

/// The same trouble, said about a video or about anything else.
fn trouble_for(work: Work, problem: Text) -> Error {
    match work {
        Work::Export => Error::ExportFailed { problem },
        Work::Preview | Work::Import | Work::Upkeep => Error::WorkerFailed { problem },
    }
}

fn link_text() -> Text {
    broke("뒤쪽 게임과 연결이 끊겼어요.", "The link to the background game broke.")
}

pub(crate) fn link_broke(work: Work) -> Error {
    trouble_for(work, link_text())
}

pub(crate) fn core_closes(work: Work) -> Error {
    trouble_for(work, broke("Teseract가 꺼지는 중이에요.", "Teseract is closing."))
}

impl Plan {
    pub(crate) fn new(limits: WorkerLimits) -> Self {
        Self {
            limits,
            games: Vec::new(),
            waiting: Vec::new(),
            trouble: HashMap::new(),
            usual: HashMap::new(),
            served: HashMap::new(),
            turns: 0,
            last_ticket: 0,
            short_since: None,
            starting: HashSet::new(),
            leaving: false,
            over: false,
        }
    }

    pub(crate) fn games(&self) -> &[Game] {
        &self.games
    }

    /// Taken as free if the system does not say.
    pub(crate) fn enough_for_one(&self) -> u64 {
        let widest = self.waiting().map(|ask| Wide::of(ask.land)).max().unwrap_or_default();
        widest.with(self.limits.memory)
    }

    /// Whether anybody waits for something else than memory.
    pub(crate) fn is_wanted(&self) -> bool {
        self.waiting.iter().any(|waiting| waiting.ask.work != Work::Upkeep && waiting.short.is_none())
    }

    pub(crate) fn waiting(&self) -> impl Iterator<Item = &Ask> {
        self.waiting.iter().map(|waiting| &waiting.ask)
    }

    /// The settings changed. Games with another amount of memory are of no use any more, and what broke for want of it may work.
    pub(crate) fn set_limits(&mut self, limits: WorkerLimits) {
        if limits.memory != self.limits.memory {
            self.games.iter_mut().for_each(|game| game.outdated = true);
            self.trouble.retain(|_, trouble| trouble.why != Why::Memory);
        }
        self.limits = limits;
    }

    fn game(&mut self, id: ClientId) -> Option<&mut Game> {
        self.games.iter_mut().find(|game| game.id == id)
    }

    // What happened

    /// Joins the line.
    pub(crate) fn ask(&mut self, ask: Ask, line: VersionLine, now: Duration) -> TicketId {
        self.last_ticket += 1;
        self.waiting.push(Waiting {
            ticket: self.last_ticket,
            ask,
            line,
            waited: Duration::ZERO,
            counted: now,
            short: None,
            short_since: None,
        });
        self.last_ticket
    }

    /// Leaves the line. False if it was not in it any more.
    pub(crate) fn leave(&mut self, ticket: TicketId) -> bool {
        let before = self.waiting.len();
        self.waiting.retain(|waiting| waiting.ticket != ticket);
        self.waiting.len() < before
    }

    /// The user's game told how to start it. What went wrong before may be fixed.
    pub(crate) fn new_profile(&mut self, line: &VersionLine) {
        self.trouble.remove(line);
        for game in self.games.iter_mut().filter(|game| game.line == *line) {
            game.outdated = true;
        }
    }

    /// A hidden game is about to hear that it is welcome. False if it is ending already. One that nobody here knows is sent away
    /// after its welcome, so that it closes by itself.
    pub(crate) fn welcomes(&mut self, id: ClientId) -> bool {
        match self.game(id) {
            Some(game) if game.is_closing() => false,
            Some(game) => {
                game.may_draw = true;
                true
            }
            None => true,
        }
    }

    /// A hidden game connects. True only for one that was started here, runs, and is not connected yet.
    pub(crate) fn connected(&mut self, id: ClientId, now: Duration) -> bool {
        match self.game(id) {
            Some(game) if !game.connected && !game.is_closing() => {
                game.connected = true;
                game.may_draw = true;
                game.heard = now;
                true
            }
            _ => false,
        }
    }

    /// Any sign of life.
    pub(crate) fn heard(&mut self, id: ClientId, now: Duration) {
        if let Some(game) = self.game(id) {
            game.heard = now;
        }
    }

    /// The game says how it is.
    pub(crate) fn says(&mut self, id: ClientId, state: WorkerState, now: Duration) {
        let Some(game) = self.game(id).filter(|game| game.connected) else { return };
        game.heard = now;
        game.says_busy = state == WorkerState::Busy;
        match (state, &game.phase) {
            (WorkerState::Ready, Phase::Starting | Phase::Finishing) => game.enter(Phase::Ready, now),
            (WorkerState::Stopping, Phase::Starting | Phase::Ready | Phase::Finishing) => {
                game.enter(Phase::Closing { killed: false }, now);
            }
            _ => {}
        }
    }

    /// How a game draws, as it says or as it was told.
    pub(crate) fn draws(&mut self, id: ClientId, graphics: Option<Graphics>) {
        let Some(game) = self.game(id) else { return };
        game.graphics = graphics;
        let line = game.line.clone();
        let is_usual = game.special.is_none() && self.usual.get(&line) != Some(&Graphics::Vulkan);
        if let Some(game) = self.game(id) {
            game.opengl = graphics == Some(Graphics::Opengl) && is_usual;
        }
    }

    /// How games of this line draw from now on if nobody wants anything else.
    pub(crate) fn usually_draws(&mut self, line: &VersionLine, graphics: Option<Graphics>) {
        match graphics {
            Some(graphics) => self.usual.insert(line.clone(), graphics),
            None => self.usual.remove(line),
        };
    }

    /// How the pictures must be drawn, if the usual way is not good enough.
    fn wish(&self, waiting: &Waiting) -> Option<Graphics> {
        waiting.ask.graphics.filter(|graphics| self.usual.get(&waiting.line) != Some(graphics))
    }

    /// The version lines for which a game has nothing to do and nobody waits, and how wide a land it can have.
    pub(crate) fn idle_lines(&self) -> HashMap<VersionLine, Wide> {
        let is_wanted = |line: &VersionLine| {
            self.waiting.iter().any(|waiting| waiting.line == *line && waiting.ask.work != Work::Upkeep)
        };
        let mut idle = HashMap::new();
        for game in self.idle_games().filter(|game| !is_wanted(&game.line)) {
            let wide: &mut Wide = idle.entry(game.line.clone()).or_default();
            *wide = game.wide.max(*wide);
        }
        idle
    }

    /// Which recording it has open now.
    pub(crate) fn opened(&mut self, id: ClientId, recording: Option<RecordingId>) {
        if let Some(game) = self.game(id) {
            game.open = recording;
        }
    }

    /// The work is done, or given up. `fit`: the game can go on with something else.
    pub(crate) fn give_back(&mut self, id: ClientId, fit: bool, now: Duration) {
        let Some(game) = self.game(id) else { return };
        let Phase::Working { resting, .. } = game.phase else { return };
        let line = game.line.clone();
        if fit {
            // It got over it.
            game.memory_full = false;
            if game.says_busy {
                game.enter(Phase::Finishing, now);
            } else {
                game.enter(Phase::Ready, now);
                // It has been idle since the pause.
                game.since = resting.unwrap_or(now);
            }
            // Nobody else wants one like this.
            game.outdated |= game.special.is_some();
            self.trouble.remove(&line);
        } else {
            game.enter(Phase::Closing { killed: false }, now);
        }
    }

    /// Whoever has the game does not need it for now, or needs it again.
    pub(crate) fn rest(&mut self, id: ClientId, rests: bool, now: Duration) {
        if let Some(game) = self.game(id) {
            game.heard = now;
            if let Phase::Working { resting, told, .. } = &mut game.phase {
                *resting = rests.then(|| resting.unwrap_or(now));
                *told = false;
            }
        }
    }

    /// The game could not even be started. Trying again would not help.
    pub(crate) fn not_started(&mut self, id: ClientId, error: &Error, now: Duration) -> Vec<Do> {
        let Some(at) = self.games.iter().position(|game| game.id == id) else { return Vec::new() };
        let line = self.games.remove(at).line;
        if self.games.iter().any(|game| game.line == line && !game.is_closing()) {
            // The others go on. Without this it would be tried again and again.
            self.trouble.insert(
                line,
                Trouble { broken: self.limits.tries, until: Some(now + self.limits.rest), why: Why::Unknown },
            );
            return Vec::new();
        }
        self.refuse(&line, |_| error.clone())
    }

    /// The link to it ended. It is of no use any more, whether it still runs or not. Later calls change nothing.
    pub(crate) fn link_ended(&mut self, id: ClientId, now: Duration) -> Vec<Do> {
        self.breaks(id, now, link_text(), true)
    }

    /// The program is gone, and said that the mods do not fit together. Another one would say the same.
    pub(crate) fn mods_do_not_fit(&mut self, id: ClientId, now: Duration) -> Vec<Do> {
        let line = self.game(id).filter(|game| game.phase == Phase::Starting).map(|game| game.line.clone());
        let todo = self.ended(id, now, false);
        if let Some(line) = line {
            let until = Some(now + self.limits.rest);
            self.trouble.insert(line, Trouble { broken: self.limits.tries, until, why: Why::Mods });
        }
        todo
    }

    /// It printed that its memory is full. Whatever comes next comes from that.
    pub(crate) fn memory_is_full(&mut self, id: ClientId) {
        if let Some(game) = self.game(id) {
            game.memory_full = true;
        }
    }

    /// The error if this game said that.
    pub(crate) fn full_memory_of(&self, id: ClientId) -> Option<Error> {
        self.games.iter().find(|game| game.id == id && game.memory_full).map(|_| self.memory_full())
    }

    /// What to say then. One more try with the same memory would end in the same way.
    pub(crate) fn memory_full(&self) -> Error {
        let has_gb = self.limits.memory as f64 / GB;
        Error::WorkerMemoryFull { has_gb: (has_gb * 10.0).round() / 10.0, needs_gb: (has_gb * 1.5).ceil() }
    }

    /// The program is gone. `crashed`: it broke, and nobody ended it.
    pub(crate) fn ended(&mut self, id: ClientId, now: Duration, crashed: bool) -> Vec<Do> {
        let mut todo = self.breaks(
            id,
            now,
            broke("뒤쪽 게임이 갑자기 꺼졌어요.", "The background game closed suddenly."),
            true,
        );
        if let Some(game) = self.games.iter().find(|game| game.id == id && game.suspect) {
            let line = game.line.clone();
            if crashed {
                // OpenGL may have been the reason. The next one draws in another way, so it gets all its tries. The others
                // that draw like this one would break as well.
                self.trouble.remove(&line);
                self.usual.insert(line.clone(), Graphics::Vulkan);
                for game in self.games.iter_mut().filter(|game| game.line == line && game.opengl) {
                    game.outdated = true;
                }
                todo.push(Do::GiveUpOpengl { line });
            } else {
                self.count_trouble(line, now);
            }
        }
        self.games.retain(|game| game.id != id);
        todo.into_iter().filter(|todo| !matches!(todo, Do::Kill { .. } | Do::Close { .. })).collect()
    }

    /// The core begins to end. Every game is asked to close at once, so that it has as much time as possible, but one that draws
    /// a video only when the video has let go of it.
    pub(crate) fn begin_to_end(&mut self, now: Duration) -> Vec<Do> {
        self.leaving = true;
        let is_video = |waiting: &Waiting| waiting.ask.work == Work::Export;
        let (left, gone): (Vec<_>, Vec<_>) = self.waiting.drain(..).partition(is_video);
        self.waiting = left;
        let refuse =
            |waiting: Waiting| Do::Refuse { ticket: waiting.ticket, error: core_closes(waiting.ask.work) };
        let mut todo: Vec<Do> = gone.into_iter().map(refuse).collect();
        for game in self.games.iter_mut().filter(|game| !game.is_closing()) {
            match game.working_for().map(|ask| ask.work) {
                Some(Work::Export) => continue,
                Some(work) => todo.push(Do::Lost { id: game.id, error: core_closes(work) }),
                None => {}
            }
            todo.push(game.close(now));
        }
        todo
    }

    /// The core closes: no more games, and all of them end.
    pub(crate) fn close_all(&mut self, now: Duration) -> Vec<Do> {
        self.over = true;
        let mut todo: Vec<Do> = self
            .waiting
            .drain(..)
            .map(|waiting| Do::Refuse { ticket: waiting.ticket, error: core_closes(waiting.ask.work) })
            .collect();
        for game in self.games.iter_mut().filter(|game| !game.is_closing()) {
            if let Some(ask) = game.working_for() {
                todo.push(Do::Lost { id: game.id, error: core_closes(ask.work) });
            }
            todo.push(game.close(now));
        }
        todo
    }

    /// Something went wrong with a game that was not closing. It ends, and counts against its line. `by_itself`: nobody here
    /// ends it because it hangs.
    fn breaks(&mut self, id: ClientId, now: Duration, problem: Text, by_itself: bool) -> Vec<Do> {
        let Some(game) = self.game(id).filter(|game| !game.is_closing()) else { return Vec::new() };
        let mut todo = Vec::new();
        let (line, memory_full) = (game.line.clone(), game.memory_full);
        let work = game.working_for().map(|ask| ask.work);
        let is_at_work =
            matches!(game.phase, Phase::Starting | Phase::Working { resting: None, .. } | Phase::Finishing);
        game.suspect = by_itself && game.opengl && is_at_work && !memory_full;
        // A game that breaks while it has nothing to do is simply gone.
        if game.phase != Phase::Ready && !game.suspect {
            self.count_trouble(line.clone(), now);
        }
        if let Some(trouble) = self.trouble.get_mut(&line).filter(|_| memory_full) {
            trouble.why = Why::Memory;
        }
        if let Some(work) = work {
            let error = if memory_full { self.memory_full() } else { trouble_for(work, problem) };
            todo.push(Do::Lost { id, error });
        }
        todo.extend(self.game(id).map(|game| game.close(now)));
        todo
    }

    fn count_trouble(&mut self, line: VersionLine, now: Duration) {
        let trouble = self.trouble.entry(line).or_default();
        trouble.broken += 1;
        if trouble.broken >= self.limits.tries {
            trouble.until = Some(now + self.limits.rest);
        }
    }

    fn refuse(&mut self, line: &VersionLine, error: impl Fn(&Ask) -> Error) -> Vec<Do> {
        let (gone, left) = std::mem::take(&mut self.waiting).into_iter().partition(|w| w.line == *line);
        self.waiting = left;
        let gone: Vec<Waiting> = gone;
        gone.into_iter().map(|w| Do::Refuse { ticket: w.ticket, error: error(&w.ask) }).collect()
    }

    // What to do now

    /// Looks at everything and decides. `measured` is the memory, if somebody just looked.
    pub(crate) fn step(&mut self, now: Duration, measured: Option<Measured>) -> Step {
        let mut step = Step::default();
        self.count_waiting(now, &mut step.todo);
        self.end_hanging(now, &mut step.todo);
        self.grant(now, &mut step.todo);
        self.refuse_troubled(now, &mut step.todo);
        if !self.over && !self.leaving {
            self.make_room(now, measured, &mut step);
        }
        self.close_idle(now, &mut step.todo);
        self.starting = self
            .games
            .iter()
            .filter(|game| game.phase == Phase::Starting)
            .map(|game| game.line.clone())
            .collect();
        step.wake = self.next_wake(now);
        step
    }

    fn count_waiting(&mut self, now: Duration, todo: &mut Vec<Do>) {
        for waiting in &mut self.waiting {
            if !self.starting.contains(&waiting.line) {
                waiting.waited += now.saturating_sub(waiting.counted);
            }
            waiting.counted = now;
        }
        // A game may be free just now. Then it is given out below, late or not.
        let limit = self.limits.preview_wait;
        let has_free: HashSet<VersionLine> = self.idle_games().map(|game| game.line.clone()).collect();
        self.waiting.retain(|waiting| {
            let late = waiting.ask.work == Work::Preview
                && waiting.waited >= limit
                && !has_free.contains(&waiting.line);
            if late {
                let error = Error::ClientBusy(BusyReason::WorkersBusy);
                todo.push(Do::Refuse { ticket: waiting.ticket, error });
            }
            !late
        });
    }

    fn end_hanging(&mut self, now: Duration, todo: &mut Vec<Do>) {
        let limits = self.limits.clone();
        let silent = |game: &Game| now.saturating_sub(game.heard);
        let lasts = |game: &Game| now.saturating_sub(game.since);
        let mut hanging = Vec::new();
        for game in &mut self.games {
            match &game.phase {
                Phase::Starting => {
                    if silent(game) >= limits.start_silence || lasts(game) >= limits.start_longest {
                        let text = broke(
                            "뒤쪽 게임이 켜지다가 멈췄어요.",
                            "The background game hung while starting.",
                        );
                        hanging.push((game.id, text));
                    }
                }
                Phase::Working { resting: None, .. } if silent(game) >= limits.work_silence => {
                    let text =
                        broke("뒤쪽 게임이 대답하지 않아요.", "The background game stopped answering.");
                    hanging.push((game.id, text));
                }
                Phase::Finishing if lasts(game) >= limits.finish => {
                    let text =
                        broke("뒤쪽 게임이 대답하지 않아요.", "The background game stopped answering.");
                    hanging.push((game.id, text));
                }
                Phase::Closing { killed: false } if lasts(game) >= limits.close => {
                    game.phase = Phase::Closing { killed: true };
                    todo.push(Do::Kill { id: game.id });
                }
                _ => {}
            }
        }
        for (id, text) in hanging {
            todo.extend(self.breaks(id, now, text, false));
        }
    }

    /// Those that are good for anybody.
    fn idle_games(&self) -> impl Iterator<Item = &Game> {
        self.games.iter().filter(|game| Self::is_free(game) && game.draws_like(None))
    }

    const fn is_free(game: &Game) -> bool {
        matches!(game.phase, Phase::Ready) && !game.outdated
    }

    /// The line in the order in which they get a game: by the kind of work, then whoever had no turn for the
    /// longest time, then whoever came first.
    fn order(&self) -> Vec<TicketId> {
        let mut order: Vec<_> = self
            .waiting
            .iter()
            .map(|waiting| {
                let Ask { work, who, .. } = &waiting.ask;
                let served = self.served.get(&(*work, who.clone())).copied().unwrap_or(0);
                (*work, served, waiting.ticket)
            })
            .collect();
        order.sort_unstable();
        order.into_iter().map(|(_, _, ticket)| ticket).collect()
    }

    fn grant(&mut self, now: Duration, todo: &mut Vec<Do>) {
        if self.waiting.is_empty() && self.games.iter().all(|game| game.working_for().is_none()) {
            // Nobody to be fair to.
            self.served.clear();
        }
        // After every turn the order is another one.
        while let Some((ticket, game)) = self.next_grant() {
            let Some(at) = self.waiting.iter().position(|waiting| waiting.ticket == ticket) else { return };
            let ask = self.waiting.remove(at).ask;
            self.turns += 1;
            self.served.insert((ask.work, ask.who.clone()), self.turns);
            let Some(game) = self.games.get_mut(game) else { return };
            game.enter(Phase::Working { ask, resting: None, told: false }, now);
            game.first_work.get_or_insert(now);
            game.says_busy = false;
            todo.push(Do::Grant { ticket, id: game.id });
        }
    }

    /// The first in the line for whom a game is free, and the best game for it.
    fn next_grant(&self) -> Option<(TicketId, usize)> {
        self.order().into_iter().find_map(|ticket| {
            let waiting = self.waiting.iter().find(|waiting| waiting.ticket == ticket)?;
            let (wish, wide) = (self.wish(waiting), Wide::of(waiting.ask.land));
            let wants = |game: &Game| {
                self.waiting
                    .iter()
                    .any(|other| other.ticket != ticket && Some(other.ask.recording) == game.open)
            };
            let best = self
                .games
                .iter()
                .enumerate()
                .filter(|(_, game)| Self::is_free(game) && game.line == waiting.line && game.fits(wish, wide))
                // The one with this recording. Otherwise one whose recording nobody else in the line needs.
                .min_by_key(|(_, game)| {
                    (game.open != Some(waiting.ask.recording), wants(game), game.number)
                })?;
            Some((ticket, best.0))
        })
    }

    /// After several games in a row broke, the requests hear about it instead of starting more.
    fn refuse_troubled(&mut self, now: Duration, todo: &mut Vec<Do>) {
        self.trouble.retain(|_, trouble| trouble.until.is_none_or(|until| now < until));
        let lines: Vec<VersionLine> = self
            .trouble
            .iter()
            .filter(|(_, trouble)| trouble.until.is_some())
            .map(|(line, _)| line.clone())
            .collect();
        for line in lines {
            if self.games.iter().any(|game| game.line == line && !game.is_closing()) {
                continue;
            }
            let text = match self.trouble.get(&line).map_or(Why::Unknown, |trouble| trouble.why.clone()) {
                Why::Memory => {
                    let full = self.memory_full();
                    todo.extend(self.refuse(&line, |_| full.clone()));
                    continue;
                }
                Why::Mods => broke(
                    "마크에 깐 모드끼리 서로 맞지 않아요. 빠진 모드나 버전이 다른 모드가 있어요.",
                    "The mods installed in Minecraft do not fit together. One is missing or has the wrong version.",
                ),
                Why::Unknown => broke(
                    "뒤쪽 게임이 거듭 꺼지거나 멈춰서 더 켜지 않았어요.",
                    "Background games kept closing or hanging, so no more were started.",
                ),
            };
            todo.extend(self.refuse(&line, |ask| trouble_for(ask.work, text.clone())));
        }
    }

    /// Starts games for those who still wait, or frees one.
    fn make_room(&mut self, now: Duration, measured: Option<Measured>, step: &mut Step) {
        self.short_since = None;
        // Whoever waited for memory still does, whatever else happens meanwhile, until there is a game for it. Otherwise its
        // time would begin anew with every small game that comes and goes.
        let reason = |waiting: &Waiting| Some((waiting.ticket, waiting.short.clone()?));
        let mut short: HashMap<TicketId, Error> = self.waiting.iter().filter_map(reason).collect();
        // How many of the line can count on a game that is starting already.
        let is_coming = |game: &&Game| game.phase == Phase::Starting && !game.outdated;
        let mut coming: HashSet<ClientId> = self.games.iter().filter(is_coming).map(|game| game.id).collect();
        let mut wanted = HashSet::new();
        for ticket in self.order() {
            let Some(waiting) = self.waiting.iter().find(|waiting| waiting.ticket == ticket) else {
                continue;
            };
            let (work, line, wish) = (waiting.ask.work, waiting.line.clone(), self.wish(waiting));
            let since = waiting.short_since.unwrap_or(now);
            let wide = Wide::of(waiting.ask.land);
            let needed = wide.with(self.limits.memory);
            let fits = |game: &Game| game.line == line && game.fits(wish, wide);
            if self.games.iter().any(|game| !game.is_closing() && !game.outdated && fits(game)) {
                short.remove(&ticket);
            }
            if let Some(game) = self.games.iter().find(|game| coming.contains(&game.id) && fits(game)) {
                coming.remove(&game.id);
                continue;
            }
            if work == Work::Upkeep {
                continue;
            }
            // A game that only waits for a paused video to go on is there at once.
            if self.want_back(fits, &mut wanted, &mut step.todo) {
                continue;
            }
            // How the next one should draw is known in a moment.
            if self.games.iter().any(|game| game.line == line && game.suspect) {
                continue;
            }
            // A game that closes soon leaves its place.
            if self.games.iter().any(Game::is_closing) && self.games.len() >= self.limits.most {
                continue;
            }
            if self.trouble.get(&line).is_some_and(|trouble| trouble.until.is_some()) {
                continue;
            }
            let is_full = self.games.len() >= self.limits.most;
            let other = self.idle_other(&line, wish, wide);
            if is_full && other.is_none() {
                // All have work. Whether there is more memory shows when one is done.
                self.want_back(|_| true, &mut wanted, &mut step.todo);
                continue;
            }
            let Some(measured) = measured else {
                step.measure = true;
                return;
            };
            let left = self.left(measured.free, now);
            if !is_full && left >= needed {
                step.todo.push(self.start(line, wish, wide, now));
                short.remove(&ticket);
                continue;
            }
            self.short_since = Some(now);
            if self.games.iter().any(Game::is_closing) {
                continue;
            }
            // Nobody has anything of a game that ends for a larger one that cannot start then either.
            let enough = |game: &&Game| self.left_without(game, measured.free, now, needed) >= needed;
            let enough: HashSet<_> = self.games.iter().filter(enough).map(|game| game.id).collect();
            if let Some(other) = other.filter(|id| enough.contains(id)) {
                self.close(other, now, &mut step.todo);
                short.remove(&ticket);
                continue;
            }
            if self.want_back(|_| true, &mut wanted, &mut step.todo) {
                continue;
            }
            // One of these does it as soon as it can, or leaves more memory.
            let helps = |game: &Game| work == Work::Preview || fits(game) || enough.contains(&game.id);
            if self.games.iter().any(|game| game.phase != Phase::Ready && helps(game)) {
                continue;
            }
            let (needed_gb, free_gb) = (needed as f64 / GB, left as f64 / GB);
            // Nobody looks at a video, so it can wait until other programs need less.
            let is_late = now >= since + self.limits.memory_wait;
            if work == Work::Export && measured.can_ever_have(needed) && !is_late {
                // As exact as it is shown, or there would be news about it all the time.
                let free_gb = (free_gb * 10.0).floor() / 10.0;
                short.insert(ticket, Error::NotEnoughMemory { needed_gb, free_gb });
                continue;
            }
            self.waiting.retain(|waiting| waiting.ticket != ticket);
            let error = Error::NotEnoughMemory { needed_gb, free_gb };
            step.todo.push(Do::Refuse { ticket, error });
        }
        for waiting in &mut self.waiting {
            let why = short.remove(&waiting.ticket);
            waiting.short_since = why.is_some().then(|| waiting.short_since.unwrap_or(now));
            if waiting.short != why {
                waiting.short.clone_from(&why);
                step.todo.push(Do::Short { ticket: waiting.ticket, why });
            }
        }
    }

    fn start(&mut self, line: VersionLine, special: Option<Graphics>, wide: Wide, now: Duration) -> Do {
        let number = (1..).find(|number| self.games.iter().all(|game| game.number != *number)).unwrap_or(1);
        let id = ClientId::random();
        self.games.push(Game {
            id,
            number,
            line: line.clone(),
            phase: Phase::Starting,
            since: now,
            heard: now,
            connected: false,
            may_draw: false,
            open: None,
            first_work: None,
            says_busy: false,
            graphics: None,
            opengl: false,
            special,
            wide,
            suspect: false,
            memory_full: false,
            outdated: false,
        });
        Do::Start { id, number, line, graphics: special, heap_mb: heap_mb(wide.with(self.limits.memory)) }
    }

    /// The free memory without what the games still take that have not drawn yet.
    fn left(&self, free: u64, now: Duration) -> u64 {
        let fresh = self.games.iter().filter(|game| !self.is_settled(game, now));
        free.saturating_sub(fresh.map(|game| self.size(game)).sum())
    }

    /// The same if this one, which draws nothing now, were gone, for somebody who needs so much. Some games take less than
    /// they are reckoned with: those with an ordinary view and no shaders had three quarters. That counts only for a larger
    /// one, or none could ever take the place of another.
    fn left_without(&self, closed: &Game, free: u64, now: Duration, needed: u64) -> u64 {
        let size = self.size(closed);
        let back = if !self.is_settled(closed, now) || size >= needed { size } else { size / 4 * 3 };
        self.left(free, now).saturating_add(back)
    }

    const fn size(&self, game: &Game) -> u64 {
        game.wide.with(self.limits.memory)
    }

    fn is_settled(&self, game: &Game, now: Duration) -> bool {
        game.first_work.is_some_and(|at| now >= at + self.limits.settle)
    }

    /// The game that has had nothing to do for the longest time and is no good for this.
    fn idle_other(&self, line: &VersionLine, wish: Option<Graphics>, wide: Wide) -> Option<ClientId> {
        let is_other = |game: &Game| game.line != *line || game.outdated || !game.fits(wish, wide);
        let idle = self.games.iter().filter(|game| game.phase == Phase::Ready && is_other(game));
        idle.min_by_key(|game| game.since).map(|game| game.id)
    }

    fn close(&mut self, id: ClientId, now: Duration, todo: &mut Vec<Do>) {
        if let Some(game) = self.game(id) {
            todo.push(game.close(now));
        }
    }

    /// Asks for a game that rests and is not in `wanted` for somebody else yet. False if there is none.
    fn want_back(
        &mut self,
        fits: impl Fn(&Game) -> bool,
        wanted: &mut HashSet<ClientId>,
        todo: &mut Vec<Do>,
    ) -> bool {
        for game in self.games.iter_mut().filter(|game| fits(game)) {
            if let Phase::Working { resting: Some(_), told, .. } = &mut game.phase
                && wanted.insert(game.id)
            {
                if !std::mem::replace(told, true) {
                    todo.push(Do::Wanted { id: game.id });
                }
                return true;
            }
        }
        false
    }

    fn close_idle(&mut self, now: Duration, todo: &mut Vec<Do>) {
        let idle = if self.leaving { Duration::ZERO } else { self.limits.idle };
        let mut too_many =
            self.games.iter().filter(|game| !game.is_closing()).count().saturating_sub(self.limits.most);
        for game in &mut self.games {
            match &mut game.phase {
                Phase::Ready if game.outdated || too_many > 0 || now.saturating_sub(game.since) >= idle => {
                    too_many = too_many.saturating_sub(1);
                    todo.push(game.close(now));
                }
                // It was made from what is out of date now.
                Phase::Starting if game.outdated => todo.push(game.close(now)),
                // A video that stays paused does not keep a game alive forever.
                Phase::Working { resting: Some(since), told: told @ false, .. }
                    if now.saturating_sub(*since) >= idle =>
                {
                    *told = true;
                    todo.push(Do::Wanted { id: game.id });
                }
                _ => {}
            }
        }
    }

    fn next_wake(&self, now: Duration) -> Option<Duration> {
        let limits = &self.limits;
        let games = self.games.iter().filter_map(|game| match &game.phase {
            Phase::Starting => {
                Some((game.heard + limits.start_silence).min(game.since + limits.start_longest))
            }
            Phase::Ready => Some(game.since + limits.idle),
            Phase::Working { resting: None, .. } => Some(game.heard + limits.work_silence),
            Phase::Working { resting: Some(since), told: false, .. } => Some(*since + limits.idle),
            Phase::Working { .. } | Phase::Closing { killed: true } => None,
            Phase::Finishing => Some(game.since + limits.finish),
            Phase::Closing { killed: false } => Some(game.since + limits.close),
        });
        let waiting = self
            .waiting
            .iter()
            .filter(|waiting| waiting.ask.work == Work::Preview && !self.starting.contains(&waiting.line))
            .map(|waiting| now + limits.preview_wait.saturating_sub(waiting.waited));
        let memory = self.short_since.map(|since| since + limits.look_again);
        let trouble = self.trouble.values().filter_map(|trouble| trouble.until);
        games.chain(waiting).chain(trouble.filter(|_| !self.waiting.is_empty())).chain(memory).min()
    }

    /// When a game that has nothing to do is closed.
    pub(crate) fn closes_at(&self, game: &Game) -> Option<Duration> {
        (game.phase == Phase::Ready).then(|| game.since + self.limits.idle)
    }
}

#[cfg(test)]
#[path = "plan_tests.rs"]
mod tests;
