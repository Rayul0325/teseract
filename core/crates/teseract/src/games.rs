//! The games that are connected, and what they say.

use std::collections::HashMap;
use std::sync::mpsc::{self, Sender};
use std::sync::{Arc, Weak};
use std::thread;
use std::time::{Duration, Instant};

use serde::Serialize;
use serde_json::{Value, json};
use teseract_core::order::{self, Held, Ordered, Rank};
use teseract_core::{Actor, ClientId, ClientRole, Error, Item, RecordingId, SceneId, Surface, WorkerState};
use teseract_link::{
    BadMessage, Game, GameFault, Handler, Hello, LinkError, Outcome, Place, ToCore, ToGame, is_older,
};
use teseract_timeline::Presence;
use teseract_workers::Channel;

use crate::drawing::Gaps;
use crate::replay::Replay;
use crate::service::{AtWork, Core};
use crate::tools::{Caller, is_slow, sees_edits};
use crate::watches::{Watch, Watches};

/// How often somebody who waits for a game looks whether that is still wanted.
const LOOK: Duration = Duration::from_millis(200);
/// Somebody who looks at a recording and pressed no key for this long went away.
const AWAY: Duration = Duration::from_secs(180);
/// While a recording plays, the game asks for more of it all the time.
const FED: Duration = Duration::from_secs(15);

/// How long the user's game may take to answer. It answers from its own thread at the next picture.
const ANSWER: Duration = Duration::from_secs(10);

/// What the core knows about a game while it is connected.
pub(crate) struct Player {
    pub game: Arc<Game>,
    pub place: Option<Place>,
    pub open_recording: Option<RecordingId>,
    pub open_scene: Option<SceneId>,
    /// The language of the game, once it has said it.
    pub language: Option<String>,
    /// The last key or click. Only for a game of the user.
    pub used: Instant,
    /// When it last got a piece of a recording.
    pub fed: Option<Instant>,
    /// Does what the editor says, one thing after the other.
    editor: Option<Sender<Step>>,
    pub watches: Arc<Watches>,
    pub replay: Arc<Replay>,
}

struct Call {
    id: u64,
    tool: String,
    args: Value,
}

/// Something the editor said that has to wait for what it said before.
struct Step {
    what: Said,
    /// The core stays until it is done.
    _at_work: AtWork,
}

enum Said {
    Call(Call),
    /// The person closed this scene or went to another one.
    Left(SceneId),
}

pub(crate) struct Players {
    all: Ordered<HashMap<ClientId, Player>>,
    /// Games of the user that are not connected any more, and since when. `None` for one that said goodbye.
    away: Ordered<HashMap<ClientId, Option<Instant>>>,
    /// When the core started. A game of the core before may be on its way.
    since: Instant,
}

impl Default for Players {
    fn default() -> Self {
        Self {
            all: Ordered::new(Rank::Players, HashMap::new()),
            away: Ordered::new(Rank::Facts, HashMap::new()),
            since: Instant::now(),
        }
    }
}

/// A connected game, for `status`.
#[derive(Debug, Clone, Serialize)]
pub(crate) struct PlayerView {
    client_id: ClientId,
    role: ClientRole,
    mc_version: String,
    adapter: String,
    adapter_version: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    place: Option<Place>,
    #[serde(skip_serializing_if = "Option::is_none")]
    open_recording: Option<RecordingId>,
    #[serde(skip_serializing_if = "Option::is_none")]
    open_scene: Option<SceneId>,
}

impl Players {
    fn all(&self) -> Held<'_, HashMap<ClientId, Player>> {
        self.all.lock()
    }

    pub(crate) fn find(&self, id: ClientId) -> Option<Arc<Game>> {
        self.all().get(&id).map(|player| Arc::clone(&player.game))
    }

    /// Looks at one game, or changes what is known about it.
    pub(crate) fn with<T>(&self, id: ClientId, look: impl FnOnce(&mut Player) -> T) -> Option<T> {
        self.all().get_mut(&id).map(look)
    }

    /// The games of the user, the one used last first.
    pub(crate) fn mains(&self) -> Vec<Arc<Game>> {
        let all = self.all();
        let mut mains: Vec<_> =
            all.values().filter(|player| player.game.role() == ClientRole::Main).collect();
        mains.sort_by_key(|player| std::cmp::Reverse(player.used));
        mains.iter().map(|player| Arc::clone(&player.game)).collect()
    }

    /// Whether this game is not here, but will probably be back within `wait` after it was lost.
    pub(crate) fn may_come_back(&self, id: ClientId, wait: Duration) -> bool {
        if self.find(id).is_some() {
            return false;
        }
        let lost = self.away.lock().get(&id).copied().unwrap_or(Some(self.since));
        lost.is_some_and(|since| since.elapsed() < wait)
    }

    /// The game of the user for a recording tool.
    pub(crate) fn main(&self, wanted: Option<ClientId>) -> Result<Arc<Game>, Error> {
        let mains = self.mains();
        match wanted {
            None => mains.into_iter().next().ok_or(Error::NoClient),
            Some(_) if mains.is_empty() => Err(Error::NoClient),
            Some(id) => mains
                .into_iter()
                .find(|game| game.id() == id)
                .ok_or_else(|| Error::NotFound { what: Item::Game, id: id.to_string() }),
        }
    }

    /// The games of the user that have this open in the editor: the recording itself, or one of these scenes.
    pub(crate) fn editing(&self, recording: Option<RecordingId>, scenes: &[SceneId]) -> Vec<Arc<Game>> {
        let all = self.all();
        let has = |player: &&Player| {
            player.game.role() == ClientRole::Main
                && (player.open_recording.is_some_and(|open| Some(open) == recording)
                    || player.open_scene.is_some_and(|open| scenes.contains(&open)))
        };
        all.values().filter(has).map(|player| Arc::clone(&player.game)).collect()
    }

    /// Whether a person plays a scene or works on one, as far as the core can tell: the game does not say when it plays.
    pub(crate) fn is_playing(&self) -> bool {
        self.all().values().any(|player| {
            player.game.role() == ClientRole::Main
                && player.place == Some(Place::Replay)
                && (player.used.elapsed() < AWAY || player.fed.is_some_and(|at| at.elapsed() < FED))
        })
    }

    /// Tells all games of the user. Never waits.
    pub(crate) fn tell(&self, message: &ToGame, body: &[u8]) {
        for game in self.mains() {
            let _ = game.send(message, body.to_vec());
        }
    }

    pub(crate) fn watches(&self) -> Vec<Arc<Watches>> {
        self.all().values().map(|player| Arc::clone(&player.watches)).collect()
    }

    pub(crate) fn view(&self) -> Vec<PlayerView> {
        let all = self.all();
        let mut views: Vec<_> = all
            .values()
            .map(|player| {
                let hello = player.game.hello();
                PlayerView {
                    client_id: player.game.id(),
                    role: player.game.role(),
                    mc_version: hello.mc_version.clone(),
                    adapter: hello.adapter.clone(),
                    adapter_version: hello.adapter_version.clone(),
                    place: player.place,
                    open_recording: player.open_recording,
                    open_scene: player.open_scene,
                }
            })
            .collect();
        views.sort_by_key(|view| (view.role == ClientRole::Worker, view.client_id));
        views
    }
}

/// Asks a game for something and waits for its answer. `recorded` is the version of the recording, for the error.
pub(crate) fn ask(
    game: &Game,
    time: Duration,
    make: impl FnOnce(u64) -> ToGame,
    body: Vec<u8>,
) -> Result<Value, Error> {
    ask_while(game, time, make, body, || true)
}

/// The same as long as it is wanted.
pub(crate) fn ask_while(
    game: &Game,
    time: Duration,
    make: impl FnOnce(u64) -> ToGame,
    body: Vec<u8>,
    is_wanted: impl Fn() -> bool,
) -> Result<Value, Error> {
    order::has_no_lock();
    let broken = |error: LinkError| Error::internal(format!("the game {}: {error}", game.id()));
    let pending = game.request(make, body).map_err(broken)?;
    let until = Instant::now() + time;
    let why = loop {
        let left = until.saturating_duration_since(Instant::now());
        match pending.wait_for(left.min(LOOK)) {
            Some(Ok((Outcome::Result(value), _))) => return Ok(value),
            Some(Ok((Outcome::Error(fault), _))) => {
                return Err(match serde_json::from_value::<GameFault>(fault) {
                    Ok(fault) => fault.into_error(),
                    Err(error) => Error::internal(format!("an error of a game that cannot be read: {error}")),
                });
            }
            Some(Err(error)) => break broken(error),
            None if left.is_zero() => break broken(LinkError::TimedOut),
            None if !is_wanted() => break Error::internal("not wanted any more"),
            None => {}
        }
    };
    let _ = game.send(&ToGame::Cancel { request: pending.id() }, Vec::new());
    Err(why)
}

/// The same with the time the user's game gets.
pub(crate) fn ask_main(game: &Game, make: impl FnOnce(u64) -> ToGame) -> Result<Value, Error> {
    ask(game, ANSWER, make, Vec::new())
}

/// The core's ear for the link.
pub(crate) struct LinkSide(pub Weak<Core>);

impl Handler for LinkSide {
    fn busy(&self) -> bool {
        self.0.upgrade().is_some_and(|core| core.is_working())
    }

    fn give_way(&self) {
        let Some(core) = self.0.upgrade() else { return };
        // The game took a moment to read that it was sent away, and somebody may have begun to work.
        if core.make_room() {
            core.log.line("a newer mod is here, and there is nothing to do: making room for its core");
        } else {
            // The game comes back and is let in as long as this goes on.
            core.log.line("a newer mod is here, but work has just begun: making room when it is done");
            core.outdated();
        }
    }

    fn welcomes(&self, hello: &Hello) -> bool {
        self.0.upgrade().is_none_or(|core| core.workers.welcomes(hello))
    }

    fn connected(&self, game: &Arc<Game>) {
        let Some(core) = self.0.upgrade() else { return game.link().close() };
        let hello = game.hello();
        if game.role() == ClientRole::Worker
            && !core.workers.connected(hello, Arc::clone(game) as Arc<dyn Channel>)
        {
            core.log
                .line(format!("a background game {} that this core did not start was sent away", game.id()));
            game.link().close();
            return;
        }
        core.log.line(format!(
            "connected: the {} game {}, Minecraft {}, {} {}",
            game.role(),
            game.id(),
            hello.mc_version,
            hello.adapter,
            hello.adapter_version
        ));
        let player = Player {
            game: Arc::clone(game),
            place: None,
            open_recording: None,
            open_scene: None,
            language: None,
            used: Instant::now(),
            fed: None,
            editor: None,
            watches: Watches::new(&core, game),
            replay: Arc::new(Replay::new(Arc::clone(game))),
        };
        core.players.all().insert(game.id(), player);
        core.players.away.lock().remove(&game.id());
        if game.role() == ClientRole::Main && is_older(crate::VERSION, &hello.core_version) {
            core.outdated();
        }
        core.recorder.connected(game);
        core.games_changed();
        core.wake();
    }

    fn message(&self, game: &Arc<Game>, message: ToCore, body: Vec<u8>) {
        let Some(core) = self.0.upgrade() else { return };
        if game.role() == ClientRole::Worker {
            core.workers.heard(game.id(), &message);
        }
        match message {
            ToCore::ExportFrame { .. } | ToCore::ExportState { .. } => {
                if let Some(exports) = core.exports() {
                    exports.message(game.id(), &message, body);
                }
            }
            ToCore::PreviewPicture { order, index, incomplete, land_from } => {
                core.drawing.picture((game.id(), order), index, body, Gaps { incomplete, land_from });
            }
            ToCore::RestartPoint { order, tick, more } => {
                core.drawing.restart_point(&core, game, order, tick, more, &body);
            }
            ToCore::KeepRestartPoint { id, recording_id, tick } => {
                if let Err(error) = core.keep_point(game, id, recording_id, tick) {
                    refuse(&core, game, id, &error);
                }
            }
            // A hidden game records nothing but what it was told to bring in.
            ToCore::Recording { recording_id, seq, event } if game.role() == ClientRole::Worker => {
                core.imports.step(&core, game, recording_id, seq, event, body);
            }
            ToCore::ImportRead { stream, recording_id, .. } => {
                crate::imports::read(&core, game, stream, recording_id);
            }
            ToCore::Recording { recording_id, seq, event } => {
                core.recorder.step(game, recording_id, seq, event, body);
                core.wake();
            }
            ToCore::RecordingContinue { recording_id } => core.recorder.go_on(game, recording_id),
            ToCore::GameState { place, open_recording, open_scene, used_ms_ago, language } => {
                if game.role() == ClientRole::Main {
                    core.recorder.speaks(language.clone());
                }
                core.players.with(game.id(), |player| player.language = language);
                core.game_state(game, place, open_recording, open_scene, used_ms_ago);
            }
            ToCore::LaunchProfile { profile } => {
                if let Err(error) = core.workers.remember(game.hello(), profile) {
                    core.log.line(format!("how the game was started cannot be kept: {error}"));
                }
                core.games_changed();
            }
            ToCore::ToolCall { id, tool, args } => editor_call(&core, game, Call { id, tool, args }),
            ToCore::PackOffer { sha256, size } => {
                if let Some(replay) = core.replay_of(game) {
                    replay.pack_offer(&core, sha256, size);
                }
            }
            ToCore::PackPart { sha256, offset } => {
                if let Some(replay) = core.replay_of(game) {
                    replay.pack_part(&core, &sha256, offset, &body);
                }
            }
            ToCore::ReplayOpen { id, recording_id } => crate::replay::open(&core, game, id, recording_id),
            ToCore::ReplayRead { stream, recording_id, tick, .. } => {
                crate::replay::read(&core, game, stream, recording_id, tick);
            }
            ToCore::PackRead { stream, sha256, .. } => crate::replay::read_pack(&core, game, stream, sha256),
            ToCore::ThumbnailsGet { id, recording_id } => {
                crate::replay::thumbnails(&core, game, id, recording_id);
            }
            ToCore::CameraWatch { watch, range, of, start, fps, count, only, draft } => {
                if let Some(watches) = core.players.with(game.id(), |player| Arc::clone(&player.watches)) {
                    let (only, draft) = (only.map(Arc::from), draft.map(Arc::from));
                    watches.watch(watch, Watch { range, of, start, fps, count, only, draft, due: true });
                }
            }
            ToCore::CameraUnwatch { watch } => {
                if let Some(watches) = core.players.with(game.id(), |player| Arc::clone(&player.watches)) {
                    watches.unwatch(watch);
                }
            }
            ToCore::Goodbye { .. } => {
                core.players.away.lock().insert(game.id(), None);
                core.recorder.left(game);
                core.closed(game);
            }
            // Tools that the editor asked for finish quickly, or cannot stop halfway. They still get their answer.
            ToCore::Cancel { .. } => {}
            ToCore::WorkerState { state, .. } => {
                if state == WorkerState::Ready {
                    core.games_changed();
                    core.wake();
                }
            }
            // The link itself takes these.
            ToCore::StreamCredit { .. } | ToCore::StreamClose { .. } | ToCore::Reply { .. } => {}
        }
    }

    fn bad_message(&self, game: &Arc<Game>, bad: &BadMessage) {
        let Some(core) = self.0.upgrade() else { return };
        core.log.line(format!(
            "the game {} sent a {:?} that cannot be used: {}",
            game.id(),
            bad.kind,
            bad.problem
        ));
        core.recorder.bad_message(game, bad);
    }

    fn gone(&self, game: &Arc<Game>) {
        let Some(core) = self.0.upgrade() else { return };
        let player = {
            let mut all = core.players.all();
            // One that was sent away was never in the list.
            match all.get(&game.id()) {
                Some(player) if Arc::ptr_eq(&player.game, game) => all.remove(&game.id()),
                _ => None,
            }
        };
        let Some(player) = player else { return };
        player.watches.close();
        core.log.line(format!("gone: the {} game {}", game.role(), game.id()));
        core.recorder.link_lost(game);
        if game.role() == ClientRole::Worker {
            core.workers.gone(game.id());
        } else {
            core.players.away.lock().entry(game.id()).or_insert_with(|| Some(Instant::now()));
        }
        core.drawing.game_gone(game.id());
        if let Some(exports) = core.exports() {
            exports.game_gone(game.id());
        }
        core.wake();
    }
}

/// Uses a tool for the editor. Changes happen in the order in which the editor asked for them, and whatever looks at them
/// comes after them. What may take long gets a thread of its own, so that dragging a keyframe never waits for a folder that
/// is being moved.
fn editor_call(core: &Arc<Core>, game: &Arc<Game>, call: Call) {
    // Also while the core ends: the links close last, and a change that the person made still counts.
    let work = core.at_work();
    let id = call.id;
    let sent = if is_slow(&call.tool) && !sees_edits(&call.tool) {
        let (core, game) = (Arc::downgrade(core), Arc::clone(game));
        let slow = move || {
            let _at_work = work;
            use_tool(&core, &game, call);
        };
        thread::Builder::new().name("editor-slow".to_owned()).spawn(slow).is_ok()
    } else {
        in_order(core, game, Step { what: Said::Call(call), _at_work: work })
    };
    if !sent {
        no_thread(core, game, id);
    }
}

fn no_thread(core: &Core, game: &Game, id: u64) {
    let error = Error::internal("no thread for a tool of the editor");
    let error = error.plain_body(core.language_for(Some(game.id())));
    let _ = game.send(&ToGame::Reply { id, outcome: Outcome::Error(error) }, Vec::new());
}

fn use_tool(core: &Weak<Core>, game: &Arc<Game>, call: Call) {
    let Some(core) = core.upgrade() else { return };
    let caller = Caller {
        who: Actor::Human,
        presence: Presence::Calls,
        way: Surface::Editor,
        game: Some(game.id()),
        gone: Arc::new({
            let game = Arc::clone(game);
            move || game.link().is_closed()
        }),
        agreed: None,
    };
    let outcome = match core.call(&caller, &call.tool, call.args) {
        Ok(answer) => {
            let mut value = answer.with_pictures_inside();
            // Videos carry the words about what went wrong with them, and those are for everybody.
            if call.tool.starts_with("export") || call.tool == "status" {
                for_people(&mut value);
            }
            Outcome::Result(value)
        }
        Err(error) => Outcome::Error(error.plain_body(core.language_for(Some(game.id())))),
    };
    let _ = game.send(&ToGame::Reply { id: call.id, outcome }, Vec::new());
}

/// Takes the names of tools out of every text that a person reads.
fn for_people(value: &mut Value) {
    match value {
        Value::Array(all) => all.iter_mut().for_each(for_people),
        Value::Object(fields) => {
            for (name, one) in fields {
                match one {
                    Value::String(text) if matches!(name.as_str(), "message" | "hint" | "note") => {
                        *text = teseract_core::without_names(text);
                    }
                    other => for_people(other),
                }
            }
        }
        _ => {}
    }
}

/// Does this after everything the editor of this game said before. False if that is not possible.
fn in_order(core: &Arc<Core>, game: &Arc<Game>, step: Step) -> bool {
    let work = || {
        let (core, game) = (Arc::downgrade(core), Arc::clone(game));
        move |step: Step| take_step(&core, &game, step)
    };
    core.players
        .with(game.id(), |player| {
            if player.editor.is_none() {
                let (send, steps) = mpsc::channel::<Step>();
                let work = work();
                let begun = thread::Builder::new()
                    .name("editor".to_owned())
                    .spawn(move || steps.into_iter().for_each(work));
                player.editor = begun.is_ok().then_some(send);
            }
            player.editor.as_ref().is_some_and(|editor| editor.send(step).is_ok())
        })
        .unwrap_or(false)
}

fn take_step(core: &Weak<Core>, game: &Arc<Game>, step: Step) {
    let Step { what, _at_work } = step;
    match what {
        Said::Left(scene) => {
            if let Some(core) = core.upgrade() {
                core.leave_scene(scene);
            }
        }
        // It sees every change from before, and those that follow do not wait for it.
        Said::Call(call) if is_slow(&call.tool) => {
            let id = call.id;
            let slow = {
                let (core, game) = (Weak::clone(core), Arc::clone(game));
                move || {
                    let _at_work = _at_work;
                    use_tool(&core, &game, call);
                }
            };
            if thread::Builder::new().name("editor-slow".to_owned()).spawn(slow).is_err()
                && let Some(core) = core.upgrade()
            {
                no_thread(&core, game, id);
            }
        }
        Said::Call(call) => use_tool(core, game, call),
    }
}

/// An answer that is no error of anybody, only a no.
pub(crate) fn refuse(core: &Core, game: &Game, id: u64, why: &Error) {
    let outcome = Outcome::Error(why.plain_body(core.language_for(Some(game.id()))));
    let _ = game.send(&ToGame::Reply { id, outcome }, Vec::new());
}

/// Answers a request of a game.
pub(crate) fn reply(core: &Core, game: &Game, id: u64, answer: Result<Value, Error>) {
    let outcome = match answer {
        Ok(value) => Outcome::Result(value),
        Err(error) => {
            core.note_error("a game", &error);
            Outcome::Error(error.plain_body(core.language_for(Some(game.id()))))
        }
    };
    let _ = game.send(&ToGame::Reply { id, outcome }, Vec::new());
}

impl Core {
    fn replay_of(&self, game: &Game) -> Option<Arc<Replay>> {
        self.players.with(game.id(), |player| Arc::clone(&player.replay))
    }

    fn game_state(
        self: &Arc<Self>,
        game: &Arc<Game>,
        place: Place,
        open_recording: Option<RecordingId>,
        open_scene: Option<SceneId>,
        used_ms_ago: u64,
    ) {
        let left = self.players.with(game.id(), |player| {
            player.place = Some(place);
            player.open_recording = open_recording;
            let used = Instant::now().checked_sub(Duration::from_millis(used_ms_ago));
            player.used = used.unwrap_or(player.used);
            let before = std::mem::replace(&mut player.open_scene, open_scene);
            let is_new = open_scene.filter(|_| before != open_scene && game.role() == ClientRole::Main);
            (before.filter(|before| Some(*before) != open_scene), is_new)
        });
        let (left, opened) = left.unwrap_or_default();
        if let Some(scene) = opened {
            self.get_video_ready(scene);
        }
        self.left(game, left);
    }

    /// A game of the user closed: that closes the scene it had open.
    fn closed(self: &Arc<Self>, game: &Arc<Game>) {
        let left = self.players.with(game.id(), |player| player.open_scene.take());
        self.left(game, left.flatten());
    }

    /// The person closed this scene. The last changes to it may still be under way. If it were let go of before them, they
    /// would take it back, and it would stay with a person who does not have it open.
    fn left(self: &Arc<Self>, game: &Arc<Game>, scene: Option<SceneId>) {
        let Some(scene) = scene.filter(|_| game.role() == ClientRole::Main) else { return };
        if !in_order(self, game, Step { what: Said::Left(scene), _at_work: self.at_work() }) {
            self.leave_scene(scene);
        }
    }

    /// Lets go of a scene that the person closed, unless a game shows it, maybe again.
    fn leave_scene(&self, scene: SceneId) {
        if self.players.editing(None, &[scene]).is_empty()
            && let Err(error) = self.scenes.release(scene, &Actor::Human)
            && !matches!(error, Error::NotFound { .. })
        {
            self.log.line(format!("the scene {scene} cannot be let go of: {error}"));
        }
        self.wake();
    }
}

/// `{count}`
pub(crate) fn count(number: usize) -> Value {
    json!({ "count": number })
}
