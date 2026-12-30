//! The running core: all parts put together, and its life from the start to the end.

use std::path::Path;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{Arc, Condvar, Weak};
use std::time::{Duration, Instant};
use std::{fmt, thread};

use teseract_core::order::{Ordered, Rank};
use teseract_core::{
    Actor, DrawnBy, Error, ExportJob, ExportState, Handlers, Language, RecordingId, RecordingState, Scene,
    SceneId, Settings, Timestamp, Turn,
};
use teseract_link::{Claim, GoodbyeReason, LinkError, LinkPlace, Server, ServerOptions, ToGame};
use teseract_render::{Exports, Options, Watcher};
use teseract_store::{DataFolder, FolderLock, Part, Store};
use teseract_timeline::{ExportCue, Idle};
use teseract_workers::{SystemMemory, Workers};

use crate::drawing::{Drawing, GamesForVideos};
use crate::endpoint::Endpoint;
use crate::games::{LinkSide, Players};
use crate::http::Http;
use crate::imports::Imports;
use crate::log::Log;
use crate::names::Names;
use crate::recorder::Recorder;
use crate::scenes::{Rules, Scenes};
use crate::summaries::{Summaries, Summary};
use crate::tools::Handler;
use crate::upkeep::Upkeep;
use crate::{VERSION, scenes};

/// How often the clock looks while something is going on, and while nothing is.
const SOON: Duration = Duration::from_secs(1);
const LATER: Duration = Duration::from_secs(5);

/// How long a core that no longer answers may still hold the folder.
const OTHER_ENDS: Duration = Duration::from_secs(3);

/// How long after the beginning of its end the core waits at most for each kind of thing. All count from the beginning, so
/// that one that hangs does not add up with the next.
struct Patience {
    /// The recordings on their way to the disk. They come first: everything else is safe already or can be made again.
    disk: Duration,
    /// Whoever asked something over HTTP.
    clients: Duration,
    /// Videos: their game and ffmpeg. One that does not end goes on later from what is surely on the disk.
    videos: Duration,
    /// Hidden games. Then they are ended the hard way.
    hidden_games: Duration,
    /// The last words of all games.
    links: Duration,
    /// Tools of the editor, such as the last change of a scene.
    work: Duration,
}

/// Somebody asked for the end, mostly the system because the user signs out. Windows ends a program that takes more than
/// five seconds, and some of that goes by before the core hears of it.
const IN_A_HURRY: Patience = Patience {
    disk: Duration::from_millis(1000),
    clients: Duration::from_millis(1300),
    videos: Duration::from_millis(2300),
    hidden_games: Duration::from_millis(2800),
    links: Duration::from_millis(3500),
    work: Duration::from_millis(4000),
};

/// The core ends by itself, and nobody waits for that.
const WITH_TIME: Patience = Patience {
    disk: Duration::from_secs(1),
    clients: Duration::from_secs(3),
    videos: Duration::from_secs(10),
    hidden_games: Duration::from_secs(20),
    links: Duration::from_secs(26),
    work: Duration::from_secs(27),
};

/// How long the folder of the core may be gone before it ends.
const FOLDER_GONE: Duration = Duration::from_secs(10);
/// The same while something is being recorded. A drive that was unplugged or a network folder that dropped may come back, and
/// the steps that are not saved yet are only here and in the game.
const FOLDER_GONE_RECORDING: Duration = Duration::from_secs(1800);
/// Between two looks counts at most this long. If more time passed, the computer slept or a disk hung, and nobody knows
/// whether the folder was gone all the time.
const LONGEST_LOOK: Duration = Duration::from_secs(6);

/// Why the core ends.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum End {
    /// Nobody needed it any more.
    Idle,
    /// A newer one takes its place.
    Replaced,
    /// The system or somebody asked for it.
    Asked,
    /// Somebody deleted its folder.
    FolderGone,
}

/// Why it could not start.
#[derive(Debug)]
pub(crate) enum NoStart {
    /// Another core has this folder.
    AlreadyRunning,
    Failed(Error),
}

impl From<Error> for NoStart {
    fn from(error: Error) -> Self {
        Self::Failed(error)
    }
}

impl fmt::Display for NoStart {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::AlreadyRunning => f.write_str("another core runs already"),
            Self::Failed(error) => error.fmt(f),
        }
    }
}

pub(crate) struct Core {
    pub store: Store,
    pub log: Arc<Log>,
    pub workers: Workers,
    pub scenes: Scenes,
    pub recorder: Recorder,
    pub imports: Imports,
    pub players: Players,
    pub drawing: Drawing,
    pub upkeep: Upkeep,
    pub names: Names,
    pub summaries: Summaries,
    pub handlers: Handlers<Handler>,
    pub computer_language: Option<String>,
    pub started_at: Timestamp,
    /// While ffmpeg is being downloaded: bytes there, bytes in all.
    pub getting_ffmpeg: Ordered<Option<(u64, u64)>>,
    /// Where it listens.
    pub endpoint: Ordered<Option<Endpoint>>,
    exports: Ordered<Option<Arc<Exports>>>,
    /// Tool calls and moves of folders at work.
    at_work: AtomicUsize,
    /// Held while work begins and while the core decides to end, so that no work begins on a core that ends.
    gate: Ordered<()>,
    /// A newer mod is waiting for its own core.
    is_outdated: AtomicBool,
    life: Ordered<Life>,
    changed: Condvar,
    me: Weak<Self>,
}

/// Whether the folder of the core is gone for good.
#[derive(Default)]
struct FolderWatch {
    /// When it was found gone last, and for how long it had been gone then. `None` while it is there.
    gone: Option<(Instant, Duration)>,
}

impl FolderWatch {
    /// Takes note of a look at the folder. True if the core should end.
    fn look(&mut self, is_there: bool, now: Instant, is_recording: impl FnOnce() -> bool) -> bool {
        if is_there {
            self.gone = None;
            return false;
        }
        // Counts from the first look that did not find it.
        let time = self.gone.map_or(Duration::ZERO, |(last, time)| {
            time + now.saturating_duration_since(last).min(LONGEST_LOOK)
        });
        self.gone = Some((now, time));
        time >= FOLDER_GONE && (time >= FOLDER_GONE_RECORDING || !is_recording())
    }
}

struct Life {
    end: Option<End>,
    /// When somebody last needed the core.
    needed: Instant,
    /// Something happened: look at once.
    is_new: bool,
}

/// Passes news from the scenes, the recordings and the videos on to whoever has to know.
#[derive(Clone)]
struct News {
    core: Arc<Ordered<Weak<Core>>>,
    log: Arc<Log>,
}

impl News {
    fn core(&self) -> Option<Arc<Core>> {
        self.core.lock().upgrade()
    }
}

impl scenes::Listener for News {
    fn scene_changed(&self, scene: &Scene, revision: u64, by: &Actor) {
        let Some(core) = self.core() else { return };
        for watches in core.players.watches() {
            watches.scene_changed(scene.id);
        }
        let (scene_id, recording_id) = (scene.id, scene.recording_id);
        core.players.tell(&ToGame::SceneChanged { scene_id, recording_id, revision, by: by.clone() }, &[]);
    }

    fn turn_changed(&self, scene: SceneId, turn: &Turn) {
        let Some(core) = self.core() else { return };
        core.players.tell(&ToGame::TurnChanged { scene_id: scene, turn: turn.clone() }, &[]);
        core.wake();
    }

    fn cue(&self, scene: SceneId, since: Timestamp, cue: ExportCue) {
        let Some(exports) = self.core().and_then(|core| core.exports()) else { return };
        match cue {
            ExportCue::Pause => exports.take_back(scene, since),
            ExportCue::Resume => exports.let_go(scene),
        }
    }

    fn log(&self, line: &str) {
        self.log.line(line);
    }
}

impl crate::recorder::Listener for News {
    fn recordings_changed(&self) {
        if let Some(core) = self.core() {
            core.tell_library(teseract_link::Library::Recordings);
        }
    }

    fn recording_ended(&self, id: RecordingId, state: RecordingState) {
        self.log.line(format!("the recording {id} is {state}"));
        let Some(core) = self.core() else { return };
        if state == RecordingState::Cancelled {
            core.recording_cancelled(id);
            core.tell_library(teseract_link::Library::Trash);
        } else {
            core.wants_restart_points(id);
        }
        core.wake();
    }

    fn log(&self, line: &str) {
        self.log.line(line);
    }
}

impl Watcher for News {
    fn job_changed(&self, job: &ExportJob) {
        let Some(core) = self.core() else { return };
        *core.getting_ffmpeg.lock() = None;
        let has_words = job.error.is_some() || job.note.is_some();
        for game in core.players.mains() {
            let mut job = job.clone();
            if has_words && let Some(exports) = core.exports() {
                // Each game may have a language of its own.
                let language = core.language_for(Some(game.id()));
                if let Ok(theirs) = exports.job_in(job.id, Some(language)) {
                    job.error = job.error.and(theirs.error);
                    job.note = job.note.and(theirs.note);
                }
            }
            job.error = job.error.map(teseract_core::ErrorBody::for_people);
            job.note = job.note.map(|note| teseract_core::without_names(&note));
            let _ = game.send(&ToGame::ExportChanged { job }, Vec::new());
        }
        core.wake();
    }

    fn job_removed(&self, _: teseract_core::JobId) {
        // Its files went to the trash. Whoever shows the list of videos asks for it again.
        if let Some(core) = self.core() {
            core.tell_library(teseract_link::Library::Trash);
        }
    }

    fn getting_ffmpeg(&self, done: u64, total: u64) {
        if let Some(core) = self.core() {
            *core.getting_ffmpeg.lock() = Some((done, total));
        }
    }

    fn log(&self, line: &str) {
        self.log.line(line);
    }
}

/// Counts as work as long as it lives.
pub(crate) struct AtWork(Weak<Core>);

impl Drop for AtWork {
    fn drop(&mut self) {
        let Some(core) = self.0.upgrade() else { return };
        core.life.lock().needed = Instant::now();
        core.at_work.fetch_sub(1, Ordering::SeqCst);
        core.wake();
    }
}

/// Runs the core of this folder until it ends. Everything is saved when this returns.
///
/// `on_start` is called when everything answers, with something that ends the core from outside.
pub(crate) fn run(data: &Path, on_start: impl FnOnce(Arc<dyn Fn() + Send + Sync>)) -> Result<(), NoStart> {
    let begun = Instant::now();
    let folder = DataFolder::at(data);
    let place = LinkPlace::new(data);
    let (lock_, claim) = take_folder(&folder, &place)?;
    // An old one would lead others to whoever has that port now.
    lock_.remove_endpoint()?;
    let log = Arc::new(Log::open(data));
    log.line(format!("the core {VERSION} starts, process {}", std::process::id()));
    // A thread that breaks must not do so in silence: nobody sees what the core prints.
    let panics = Arc::clone(&log);
    std::panic::set_hook(Box::new(move |info| panics.line(format!("a thread panicked: {info}"))));
    let computer_language = crate::sys::language();
    if lock_.was_open() {
        // Whoever named this folder, or made a link to it, may wonder.
        log.line(format!("others could look into {}, now only this user can", folder.path().display()));
    }
    let store = Store::open(lock_).inspect_err(|error| log.line(error))?;
    let settings = loaded(&store, &log);
    let workers = Workers::new(&folder, &settings, SystemMemory, store.clone())?;
    let news = News { core: Arc::new(Ordered::new(Rank::Facts, Weak::new())), log: Arc::clone(&log) };
    let handlers = crate::tools::handlers()?;
    let scenes = Scenes::open(store.clone(), Arc::new(news.clone()));
    let recorder = Recorder::open(store.clone(), Arc::new(news.clone()));
    let core = Arc::new_cyclic(|me| Core {
        summaries: Summaries::new(store.clone()),
        store,
        log: Arc::clone(&log),
        workers,
        scenes,
        recorder,
        imports: Imports::default(),
        players: Players::default(),
        drawing: Drawing::default(),
        upkeep: Upkeep::default(),
        names: Names::default(),
        handlers,
        computer_language: computer_language.clone(),
        started_at: Timestamp::now(),
        getting_ffmpeg: Ordered::new(Rank::Facts, None),
        endpoint: Ordered::new(Rank::Facts, None),
        exports: Ordered::new(Rank::ExportsHandle, None),
        at_work: AtomicUsize::new(0),
        gate: Ordered::new(Rank::Gate, ()),
        is_outdated: AtomicBool::new(false),
        life: Ordered::new(Rank::Life, Life { end: None, needed: Instant::now(), is_new: false }),
        changed: Condvar::new(),
        me: Weak::clone(me),
    });
    *news.core.lock() = Arc::downgrade(&core);
    let exports = Exports::open(
        core.store.clone(),
        Options::new(place.dir(), computer_language),
        Arc::new(GamesForVideos(Arc::downgrade(&core))),
        news,
        &core.scenes.taken_back(),
    )?;
    core.cancel_leftover_videos(&exports);
    *core.exports.lock() = Some(Arc::new(exports));
    let http = Http::start(&core, settings.advanced.http_port)?;
    let endpoint = Endpoint::new(http.port(), core.started_at);
    core.store.save_endpoint(&endpoint)?;
    *core.endpoint.lock() = Some(endpoint);
    // Last: whoever finds the link open finds everything else ready too.
    let options = ServerOptions {
        language: core.language(),
        reconnect_wait_seconds: settings.advanced.reconnect_wait_seconds,
        ..ServerOptions::new(VERSION)
    };
    let link = Arc::new(LinkSide(Arc::downgrade(&core)));
    let server = Server::start(claim, options, link).map_err(Error::internal)?;
    core.games_changed();
    core.finish_moves();
    log.line(format!("ready after {} ms on port {}", begun.elapsed().as_millis(), http.port()));
    let weak = Arc::downgrade(&core);
    on_start(Arc::new(move || {
        if let Some(core) = weak.upgrade() {
            core.end(End::Asked);
        }
    }));

    let why = core.live();

    // Nobody may ask for anything new, the work ends, and the links last: what the games still say counts.
    log.line(format!("the core ends: {why:?}"));
    let begun = Instant::now();
    // Whoever looks for a core from now on starts the next one, which waits for this one to be gone.
    if core.has_folder() {
        let _ = core.store.remove_endpoint();
    }
    let patience = if why == End::Asked { IN_A_HURRY } else { WITH_TIME };
    // For whoever wonders where the time went, and which of them hangs.
    let done = |what: &str, is_done: bool| {
        let how = if is_done { "" } else { ", not waiting any longer" };
        log.line(format!("ending, {} ms: {what}{how}", begun.elapsed().as_millis()));
    };
    // `end` asks for this too, but only after it has woken us.
    core.recorder.save_soon();
    // A game that is ended by force while it draws can take the whole computer along. So all of them are asked right now, and
    // the videos let go of theirs while the rest goes on.
    core.workers.leave();
    let exports = core.exports();
    let stop_videos = || exports.as_ref().is_none_or(|exports| exports.stop(begun + patience.videos));
    thread::scope(|scope| {
        let videos = thread::Builder::new().name("videos-end".to_owned()).spawn_scoped(scope, stop_videos);
        done("recordings on the disk", core.recorder.wait_until_saved(begun + patience.disk));
        done("clients", http.stop(begun + patience.clients));
        done("videos", videos.map_or_else(|_| stop_videos(), |videos| videos.join().unwrap_or(false)));
    });
    // Until now whoever looked for them still found them: a game that lets go of its video says so to them.
    drop(exports);
    empty(&core.exports);
    done("hidden games", core.workers.stop_until(begun + patience.hidden_games));
    if core.workers.ended_by_force() > 0 {
        log.line(format!(
            "{} hidden games did not close when asked and were ended by force",
            core.workers.ended_by_force()
        ));
    }
    let reason = if why == End::Replaced { GoodbyeReason::ReplaceCore } else { GoodbyeReason::Closing };
    server.stop_until(reason, begun + patience.links);
    // What the games said in between.
    core.recorder.close();
    done("links", true);
    // However long the disk took: edits that were already sent get a moment.
    let until = (begun + patience.work).max(Instant::now() + Duration::from_millis(300));
    done("work", finish_work(&core, until));
    log.line(format!("ended after {} ms", begun.elapsed().as_millis()));
    Ok(())
}

/// Makes this the one core of the folder.
///
/// A core that ends stops answering a moment before the system lets go of its locks. Whoever starts the next one in that
/// moment should not hear that another one runs. So that is only said if the other one answers, or stays for longer.
fn take_folder(folder: &DataFolder, place: &LinkPlace) -> Result<(FolderLock, Claim), NoStart> {
    let until = Instant::now() + OTHER_ENDS;
    loop {
        // Always in this order, so that of two cores that start together exactly one gets both.
        if let Some(lock) = folder.lock()? {
            match place.claim() {
                Ok(claim) => return Ok((lock, claim)),
                Err(LinkError::AlreadyRunning) => {}
                Err(error) => return Err(NoStart::Failed(Error::internal(error))),
            }
        }
        if place.connect().is_ok() || Instant::now() >= until {
            return Err(NoStart::AlreadyRunning);
        }
        thread::sleep(Duration::from_millis(10));
    }
}

/// Takes out what is in there and lets it end after the lock is free. The end of [`Exports`] waits for the thread that tells the
/// news about them, and that one looks in here.
fn empty<T>(place: &Ordered<Option<T>>) {
    let last = place.lock().take();
    drop(last);
}

/// What the games said last may still be under way, such as the last change of a scene and that the person closed it.
/// False if that takes too long.
fn finish_work(core: &Core, until: Instant) -> bool {
    while core.at_work.load(Ordering::SeqCst) > 0 {
        if Instant::now() >= until {
            return false;
        }
        thread::sleep(Duration::from_millis(2));
    }
    true
}

/// The settings, with what is wrong with them in the log.
fn loaded(store: &Store, log: &Log) -> Settings {
    match store.settings() {
        Ok(loaded) => {
            loaded.problems.iter().for_each(|problem| log.line(problem));
            loaded.settings
        }
        Err(error) => {
            log.line(error);
            Settings::default()
        }
    }
}

impl Core {
    /// The settings as they are in the file now.
    pub(crate) fn settings(&self) -> Settings {
        self.store.settings().map(|loaded| loaded.settings).unwrap_or_default()
    }

    /// The language of all texts right now.
    pub(crate) fn language(&self) -> Language {
        self.settings().language.resolve(self.computer_language.as_deref())
    }

    /// For what a person reads in this game: the language of the game, unless the settings name one.
    pub(crate) fn language_for(&self, game: Option<teseract_core::ClientId>) -> Language {
        let theirs = game.and_then(|id| self.players.with(id, |player| player.language.clone()).flatten());
        self.settings().language.resolve(theirs.as_deref().or(self.computer_language.as_deref()))
    }

    /// For names that somebody gets who gave none: the language of the player's game, also if an AI asks.
    pub(crate) fn language_of_names(&self, caller: Option<teseract_core::ClientId>) -> Language {
        self.language_for(caller.or_else(|| self.players.mains().first().map(|game| game.id())))
    }

    pub(crate) fn rules(&self) -> Rules {
        let advanced = self.settings().advanced;
        Rules { idle: Idle::from(&advanced), history_limit: advanced.history_limit }
    }

    /// The videos. `None` while the core closes.
    pub(crate) fn exports(&self) -> Option<Arc<Exports>> {
        self.exports.lock().clone()
    }

    /// The same for whoever cannot go on without them.
    pub(crate) fn videos(&self) -> Result<Arc<Exports>, Error> {
        self.exports().ok_or_else(|| Error::internal("the core closes"))
    }

    /// Whoever works on a scene will want a video of it. What makes one is tried now, so that the video does not wait for that.
    /// Returns at once.
    pub(crate) fn get_video_ready(&self, scene: SceneId) {
        let (Some(work), Some(exports), Some(core)) = (self.begin_work(), self.exports(), self.me.upgrade())
        else {
            return;
        };
        // Without a thread for it, the video tries it itself.
        let _ = thread::Builder::new().name("video-ready".to_owned()).spawn(move || {
            let _work = work;
            if let Ok((scene, _)) = core.scenes.get(scene) {
                exports.get_ready(&scene.export_settings);
            }
        });
    }

    /// The scene summary of a recording, for the camera.
    pub(crate) fn summary(&self, recording: RecordingId) -> Result<Arc<Summary>, Error> {
        self.summaries.get(recording)
    }

    pub(crate) fn arc(&self) -> Option<Arc<Self>> {
        self.me.upgrade()
    }

    pub(crate) fn tell_library(&self, what: teseract_link::Library) {
        self.players.tell(&ToGame::LibraryChanged { what }, &[]);
    }

    /// Notes what went wrong, if it is a mistake of Teseract and not of whoever asked.
    pub(crate) fn note_error(&self, where_: &str, error: &Error) {
        if matches!(error, Error::Internal { .. } | Error::WorkerFailed { .. } | Error::DiskFull { .. }) {
            self.log.line(format!("{where_}: {error}"));
        }
    }

    /// Something works from now on until the answer is dropped. The core stays open meanwhile.
    pub(crate) fn at_work(&self) -> AtWork {
        self.at_work.fetch_add(1, Ordering::SeqCst);
        AtWork(Weak::clone(&self.me))
    }

    /// The same for work that somebody asks for from outside. `None` if the core ends: then nothing may begin any more,
    /// and whoever asked finds the next core.
    pub(crate) fn begin_work(&self) -> Option<AtWork> {
        let work = self.at_work();
        let _gate = self.gate.lock();
        (!self.is_closing()).then_some(work)
    }

    /// Folders in the settings may have been changed by hand. The files follow, however long that takes.
    fn finish_moves(self: &Arc<Self>) {
        let todo = match self.store.moves_to_do() {
            Ok(todo) if todo.is_empty() => return,
            Ok(todo) => todo,
            Err(error) => return self.log.line(format!("folders cannot be looked at: {error}")),
        };
        let core = Arc::clone(self);
        let begun = thread::Builder::new().name("move".to_owned()).spawn(move || {
            let _at_work = core.at_work();
            for (part, to) in todo {
                if let Err(error) = core.move_folder(part, to.as_deref()) {
                    core.log.line(format!("the folder {} was not moved: {error}", part.setting()));
                }
            }
        });
        if let Err(error) = begun {
            self.log.line(format!("no thread for moving a folder: {error}"));
        }
    }

    /// Moves recordings or exports, and tells everybody who knows files by their names.
    pub(crate) fn move_folder(&self, part: Part, to: Option<&Path>) -> Result<teseract_store::Moved, Error> {
        self.summaries.clear();
        let moved = self.store.move_part(part, to, |_, _| ())?;
        self.summaries.clear();
        if part == Part::Exports
            && let Some(exports) = self.exports()
        {
            exports.files_renamed(&moved.renamed);
        }
        for left in &moved.left {
            self.log.line(format!("a move left {} behind: {:?}", left.path.display(), left.why));
        }
        self.tell_library(teseract_link::Library::Recordings);
        Ok(moved)
    }

    // Its life

    /// Whether there is work that must not be cut off: a tool call, a video, a recording, a scene in somebody's hands.
    /// A game or an AI program that is only connected is none: it finds the next core by itself. Neither is a video that waits
    /// for memory, which the next core goes on with.
    pub(crate) fn is_working(&self) -> bool {
        self.at_work.load(Ordering::SeqCst) > 0
            || self.has_videos(false)
            || self.workers.is_busy()
            || self.recorder.is_active()
            || self.imports.is_active()
            || self.scenes.any_held()
    }

    /// A video that waits for the user's game while there is none can wait on the disk as well. `all`: also those that wait
    /// for memory.
    fn has_videos(&self, all: bool) -> bool {
        let Some(exports) = self.exports() else { return false };
        let main_here = !self.players.mains().is_empty();
        let waiting = if all { Vec::new() } else { exports.waiting_for_memory() };
        exports.jobs().iter().any(|job| match job.state {
            ExportState::Running => true,
            ExportState::Queued => {
                (main_here || job.drawn_by == DrawnBy::Worker) && !waiting.contains(&job.id)
            }
            _ => false,
        })
    }

    /// Whether anybody is there who needs the core, or anything goes on. Without a core nobody would go on with a video that
    /// waits for memory.
    fn is_needed(&self) -> bool {
        !self.players.mains().is_empty()
            || self.names.connections() > 0
            || self.is_working()
            || self.has_videos(true)
    }

    /// The same without counting what hidden games do by themselves.
    pub(crate) fn has_company(&self) -> bool {
        !self.players.mains().is_empty()
            || self.names.connections() > 0
            || self.at_work.load(Ordering::SeqCst) > 0
            || self.has_videos(true)
            || self.recorder.is_active()
            || self.imports.is_active()
            || self.scenes.any_held()
    }

    /// Whether the folder is still there and belongs to this core. Whoever deletes it takes the lock away, and the next
    /// core can begin in a new one.
    fn has_folder(&self) -> bool {
        let folder = self.store.folder();
        // An error is no answer: only a file that is surely not there counts.
        let is_there = folder.path().join("lock").try_exists().unwrap_or(true);
        let other = folder.read_endpoint::<Endpoint>().ok().flatten();
        is_there && other.is_none_or(|endpoint| endpoint.pid == std::process::id())
    }

    pub(crate) fn is_outdated(&self) -> bool {
        self.is_outdated.load(Ordering::SeqCst)
    }

    /// A mod with a newer core is there. As soon as there is nothing to do, this one makes room.
    pub(crate) fn outdated(&self) {
        self.is_outdated.store(true, Ordering::SeqCst);
        self.wake();
    }

    /// Makes room for a newer core, unless something is going on. Work that begins in this very moment either keeps this
    /// core or finds the next one.
    pub(crate) fn make_room(&self) -> bool {
        self.end_unless(End::Replaced, Self::is_working)
    }

    fn end_unless(&self, why: End, is_busy: impl Fn(&Self) -> bool) -> bool {
        // Asked once before, so that nobody waits at the gate while this looks at a core that is busy.
        if is_busy(self) {
            return false;
        }
        let _gate = self.gate.lock();
        if self.is_closing() || is_busy(self) {
            return false;
        }
        self.end(why);
        true
    }

    /// A recording went to the trash because it was cancelled. Its scenes and videos go as if it had been deleted.
    ///
    /// On a thread of its own: whoever tells of it still has the recordings, and nobody may wait for scenes or videos then.
    fn recording_cancelled(&self, recording: RecordingId) {
        let (core, work) = (self.arc(), self.at_work());
        let begun = thread::Builder::new().name("cancelled".to_owned()).spawn(move || {
            let _at_work = work;
            let Some(core) = core else { return };
            // First the scenes: a video that is being accepted meanwhile finds its scene gone, and gives up.
            let scenes = core.scenes.forget_recording(recording);
            core.summaries.forget(recording);
            if let Some(exports) = core.exports() {
                exports.recording_deleted(recording, &scenes);
            }
            for watches in core.players.watches() {
                scenes.iter().for_each(|scene| watches.scene_changed(*scene));
            }
        });
        if let Err(error) = begun {
            self.log.line(format!("no thread for the scenes of a cancelled recording: {error}"));
        }
    }

    /// Videos of recordings that are in the trash. The last core may have ended before it could cancel them.
    fn cancel_leftover_videos(&self, exports: &Exports) {
        match self.store.trashed_recordings() {
            Ok(recordings) => recordings.into_iter().for_each(|id| exports.recording_deleted(id, &[])),
            Err(error) => self.log.line(format!("the trash cannot be read: {error}")),
        }
    }

    /// Ends the turn of somebody who has been idle for too long, on a thread of its own: the disk may hang.
    fn end_turn(&self, scene: SceneId, rules: Rules) {
        let (core, work) = (self.arc(), self.at_work());
        let begun = thread::Builder::new().name("turn".to_owned()).spawn(move || {
            let _at_work = work;
            if let Some(core) = core {
                core.scenes.end_turn(scene, rules);
            }
        });
        if begun.is_err() {
            self.scenes.not_ending(scene);
        }
    }

    pub(crate) fn end(&self, why: End) {
        self.life.lock().end.get_or_insert(why);
        self.changed.notify_all();
        // At once, whatever the clock is doing right now.
        self.recorder.save_soon();
    }

    pub(crate) fn is_closing(&self) -> bool {
        self.life.lock().end.is_some()
    }

    /// Something changed that the clock should look at.
    pub(crate) fn wake(&self) {
        self.life.lock().is_new = true;
        self.changed.notify_all();
    }

    /// Does what has to be done now and then, until the core ends. Sleeps in between.
    fn live(&self) -> End {
        let mut looked = Instant::now();
        let mut folder = FolderWatch::default();
        loop {
            if folder.look(self.has_folder(), Instant::now(), || self.recorder.is_active()) {
                self.log.line("the folder of this core is gone or belongs to another one, so it ends");
                self.end(End::FolderGone);
            }
            let settings = self.settings();
            let rules = self.rules();
            let soon = self.recorder.tick(&settings);
            for scene in self.scenes.tidy(rules) {
                self.end_turn(scene, rules);
            }
            self.names.tidy(rules.idle.ai);
            self.summaries.tidy();
            self.upkeep();
            let outdated = self.is_outdated();
            if outdated {
                self.make_room();
            }
            let idle = Duration::from_secs(settings.advanced.core_idle_seconds.into());
            if self.is_needed() {
                self.life.lock().needed = Instant::now();
            } else if self.life.lock().needed.elapsed() >= idle {
                self.end_unless(End::Idle, Self::is_needed);
            }
            let mut life = self.life.lock();
            if let Some(end) = life.end {
                return end;
            }
            let left = idle.saturating_sub(life.needed.elapsed());
            let nap = if soon || outdated { SOON } else { LATER.min(left.max(Duration::from_millis(1))) };
            // News wake it up, but a video that tells of its progress all the time must not keep it busy.
            life.is_new = false;
            let until = Instant::now() + nap;
            let rest = looked + Duration::from_millis(100);
            loop {
                let now = Instant::now();
                if life.end.is_some() || now >= until || (life.is_new && now >= rest) {
                    break;
                }
                let next = if life.is_new { until.min(rest) } else { until };
                let nap = next.saturating_duration_since(now);
                life = life.wait_at_most(&self.changed, nap);
            }
            looked = Instant::now();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Looks every five seconds, as the clock does while nothing happens. Gives after how many seconds the core ends.
    fn ends_after(watch: &mut FolderWatch, from: Instant, is_recording: bool) -> Option<u64> {
        let second = |number| from + Duration::from_secs(number);
        (0..4000).step_by(5).find(|now| watch.look(false, second(*now), || is_recording))
    }

    /// Something whose end waits for a thread that looks into its place, as the last news about a video does.
    struct LooksBack {
        place: Weak<Ordered<Option<Self>>>,
        ended: std::sync::mpsc::Sender<bool>,
    }

    impl Drop for LooksBack {
        fn drop(&mut self) {
            let (place, (to, looked)) = (Weak::clone(&self.place), std::sync::mpsc::channel());
            thread::spawn(move || {
                let is_empty = place.upgrade().is_some_and(|place| place.lock().is_none());
                let _ = to.send(is_empty);
            });
            let _ = self.ended.send(looked.recv_timeout(Duration::from_secs(10)) == Ok(true));
        }
    }

    #[test]
    fn what_is_taken_out_ends_without_the_lock() {
        let (ended, has_ended) = std::sync::mpsc::channel();
        let place = Arc::new(Ordered::new(Rank::ExportsHandle, None));
        *place.lock() = Some(LooksBack { place: Arc::downgrade(&place), ended });
        empty(&place);
        assert_eq!(has_ended.recv(), Ok(true), "it waited in vain for somebody who waits for the lock");
    }

    #[test]
    fn who_signs_out_does_not_wait_too_long() {
        let Patience { disk, clients, videos, hidden_games, links, work } = IN_A_HURRY;
        // The recordings come first, and everybody has some time left when the one before has used up its own.
        assert!(disk <= Duration::from_secs(1));
        let each = [disk, clients, videos, hidden_games, links, work];
        assert!(each.windows(2).all(|two| two[0] + Duration::from_millis(300) <= two[1]), "{each:?}");
        // Windows gives five seconds.
        assert!(work <= Duration::from_secs(4));
    }

    #[test]
    fn a_folder_is_gone_for_good_only_after_a_while() {
        let start = Instant::now();
        let later = |seconds| start + Duration::from_secs(seconds);
        assert_eq!(ends_after(&mut FolderWatch::default(), start, false), Some(10));
        assert_eq!(ends_after(&mut FolderWatch::default(), start, true), Some(1800));
        // It counts from the first look without it, however long ago the last good one was.
        let mut watch = FolderWatch::default();
        assert!(!watch.look(true, start, || false));
        assert!(!watch.look(false, later(3600), || false));
        // The computer slept for an hour with the folder gone. That is no hour of looking.
        assert!(!watch.look(false, later(7200), || false));
        // It comes back, and everything counts anew.
        assert!(!watch.look(true, later(7201), || false));
        assert_eq!(ends_after(&mut watch, later(7205), false), Some(10));
        // The recording is over in the meantime.
        let mut watch = FolderWatch::default();
        assert!((0..20).all(|look| !watch.look(false, later(look * 5), || true)));
        assert!(watch.look(false, later(100), || false));
    }
}
