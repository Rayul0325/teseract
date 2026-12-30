//! Bringing in recordings of other mods. A hidden game makes them: this core takes the file apart, the game turns the pieces
//! into a recording of ours while it plays it, and this core writes that down.
//!
//! The file is only read. The new recording stays aside, unseen, until it is complete, see
//! [`teseract_store::Store::begin_import`]. So whatever goes wrong, nothing half finished is left.

use std::collections::VecDeque;
use std::fs::File;
use std::io::{self, Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::thread;
use std::time::{Duration, Instant};

use serde::Serialize;
use teseract_core::order::{Held, Ordered, Rank};
use teseract_core::{
    Actor, AiName, Error, ErrorBody, ForeignFormat, ImportedFrom, Item, Language, LeftBehind, Marker,
    MarkerId, NotBrought, RecordingId, RecordingState, Text, Timestamp, WorldKind, check_local,
};
use teseract_import::{About, Flashback, Item as Thing, Mark, Trouble};
use teseract_link::{
    Arrival, ForeignItems, ForeignKind, Game, Imported, Inbox, Library, OutStream, PIECE, RecordingEvent,
    StreamItem, ToGame, decode_summary,
};
use teseract_store::{Chunk, ChunkKind, NewRecording, RecordingWriter, StepData, sha256};
use teseract_workers::{Ask, Lease, Work};

use crate::games::ask_while;
use crate::recorder::ticks;
use crate::service::Core;

/// How many that are over are still told about.
const REMEMBERED: usize = 20;
/// Each one that waits holds a thread and an open file.
const MOST_AT_ONCE: usize = 100;
/// No import takes longer. A game that hangs is noticed much earlier.
const LONGEST: Duration = Duration::from_secs(12 * 3600);
/// Between two looks whether somebody called it off.
const LOOK: Duration = Duration::from_millis(200);
/// How long the game may take to say good things that are already on their way.
const LAST_STEPS: Duration = Duration::from_secs(30);

#[derive(Default)]
struct State {
    /// The newest one last.
    jobs: VecDeque<Job>,
}

pub(crate) struct Imports(Ordered<State>);

impl Default for Imports {
    fn default() -> Self {
        Self(Ordered::new(Rank::Imports, State::default()))
    }
}

/// How an import stands.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
enum Stage {
    /// It waits for a hidden game.
    Waiting,
    Running,
    Done,
    Failed,
    Cancelled,
}

impl Stage {
    const fn is_over(self) -> bool {
        matches!(self, Self::Done | Self::Failed | Self::Cancelled)
    }
}

struct Job {
    recording: RecordingId,
    name: String,
    file_name: String,
    by: Actor,
    stage: Stage,
    ticks: u64,
    ticks_total: u64,
    error: Option<Error>,
    without: Vec<NotBrought>,
    is_wanted: bool,
    /// Until the game reads it.
    source: Option<Flashback<File>>,
    /// While the game sends.
    inbox: Inbox,
    writer: Option<RecordingWriter>,
    is_complete: bool,
}

/// One import, for whoever asks.
#[derive(Debug, Serialize)]
pub(crate) struct View {
    /// That of the new recording. It can be opened when this is done.
    recording_id: RecordingId,
    name: String,
    file_name: String,
    requested_by: Actor,
    state: Stage,
    /// From 0 to 1.
    progress: f64,
    without: Vec<Missing>,
    #[serde(skip_serializing_if = "Option::is_none")]
    error: Option<ErrorBody>,
}

#[derive(Debug, Serialize)]
struct Missing {
    what: LeftBehind,
    count: u64,
    message: String,
}

fn words(left: &NotBrought) -> Text {
    let count = left.count;
    match left.what {
        LeftBehind::Packets => Text::new(
            format!("게임이 읽지 못한 것이 {count}개 있어서 뺐어요. 블록이나 생물 몇이 다를 수 있어요."),
            format!(
                "{count} things could not be read and were left out. Some blocks or creatures may differ."
            ),
        ),
        LeftBehind::ResourcePacks => Text::new(
            format!("서버 리소스 팩 {count}개가 파일에 없어서 기본 모습으로 보여요."),
            format!("{count} server resource packs are not in the file, so things look as they usually do."),
        ),
        LeftBehind::Unknown => Text::new(
            format!("아직 모르는 기록이 {count}가지 있어서 뺐어요."),
            format!("{count} kinds of notes are not known yet and were left out."),
        ),
        LeftBehind::End => {
            let seconds = count / 20;
            Text::new(
                format!("파일의 뒷부분이 깨져 있어서 앞의 {seconds}초만 가져왔어요."),
                format!(
                    "The rest of the file is damaged, so only the first {seconds} seconds were brought in."
                ),
            )
        }
    }
}

impl Job {
    fn view(&self, lang: Language) -> View {
        let done = self.ticks as f64 / self.ticks_total.max(1) as f64;
        let missing = |left: &NotBrought| Missing {
            what: left.what,
            count: left.count,
            message: words(left).get(lang).to_owned(),
        };
        View {
            recording_id: self.recording,
            name: self.name.clone(),
            file_name: self.file_name.clone(),
            requested_by: self.by.clone(),
            state: self.stage,
            // The last bit is putting it in its place.
            progress: if self.stage == Stage::Done { 1.0 } else { done.min(0.99) },
            without: self.without.iter().map(missing).collect(),
            error: self.error.as_ref().map(|error| error.body(lang)),
        }
    }
}

fn no_import(id: RecordingId) -> Error {
    Error::NotFound { what: Item::Recording, id: id.to_string() }
}

impl Imports {
    fn state(&self) -> Held<'_, State> {
        self.0.lock()
    }

    fn with<T>(&self, id: RecordingId, look: impl FnOnce(&mut Job) -> T) -> Option<T> {
        self.state().jobs.iter_mut().find(|job| job.recording == id).map(look)
    }

    /// Whether anything is on its way in.
    pub(crate) fn is_active(&self) -> bool {
        self.state().jobs.iter().any(|job| !job.stage.is_over())
    }

    pub(crate) fn all(&self, lang: Language) -> Vec<View> {
        self.state().jobs.iter().rev().map(|job| job.view(lang)).collect()
    }

    pub(crate) fn find(&self, id: RecordingId, lang: Language) -> Result<View, Error> {
        self.with(id, |job| job.view(lang)).ok_or_else(|| no_import(id))
    }

    /// Calls it off. Fine if it is over already.
    pub(crate) fn cancel(&self, id: RecordingId) -> Result<(), Error> {
        self.with(id, |job| job.is_wanted = false).ok_or_else(|| no_import(id))
    }

    /// A game sent a step of the new recording.
    pub(crate) fn step(
        &self,
        core: &Core,
        game: &Arc<Game>,
        id: RecordingId,
        seq: u64,
        event: RecordingEvent,
        body: Vec<u8>,
    ) {
        let mut state = self.state();
        let Some(job) = state.jobs.iter_mut().find(|job| job.recording == id) else {
            drop(state);
            let _ = game.send(&Inbox::ended(id, RecordingState::Cancelled), Vec::new());
            return core
                .log
                .line(format!("the hidden game {} records something that nobody asked for", game.id()));
        };
        // It is over, and what comes now was on its way already. The game hears that nobody wants more.
        if job.writer.is_none() {
            return;
        }
        let result = match job.inbox.arrived(game.id(), id, seq, event, body) {
            Arrival::New(event, body) => job.take(core, seq, event, body),
            Arrival::Piece | Arrival::Duplicate => Ok(()),
            // The link loses nothing, and there is no going on after a break.
            Arrival::Gap(_) | Arrival::GiveUp | Arrival::Unknown => {
                Err(Error::internal(format!("step {seq} of an import does not fit")))
            }
        };
        if let Err(error) = result {
            job.error.get_or_insert(error);
        }
    }

    /// Tells the game what it may forget, and says whether everything is well.
    fn look(&self, game: &Game, id: RecordingId) -> Result<bool, Error> {
        let ask = |job: &mut Job| {
            if let Some(error) = job.error.clone() {
                return Err(error);
            }
            let Some(writer) = &job.writer else { return Ok((job.is_wanted, None)) };
            if let Some(problem) = writer.problem() {
                return Err(problem);
            }
            let saved = writer.saved().step;
            Ok((job.is_wanted, job.inbox.saved(id, saved)))
        };
        let (is_wanted, ack) = self.with(id, ask).unwrap_or(Ok((false, None)))?;
        if let Some(ack) = ack {
            let _ = game.send(&ack.into(), Vec::new());
        }
        Ok(is_wanted)
    }
}

impl Job {
    fn take(&mut self, core: &Core, seq: u64, event: RecordingEvent, body: Vec<u8>) -> Result<(), Error> {
        let writer = self.writer.as_ref().ok_or_else(|| Error::internal("an import begins twice"))?;
        let chunk = |kind, tick, to_tick, data| StepData::Chunk(Chunk { tick, to_tick, kind, data });
        let data = match event {
            RecordingEvent::Started { .. } => StepData::Nothing,
            RecordingEvent::StartState { tick, .. } => chunk(ChunkKind::Start, tick, tick, body),
            RecordingEvent::RestartPoint { tick, .. } => StepData::RestartPoint { tick, data: body },
            RecordingEvent::Packets { from_tick, to_tick, .. } => {
                chunk(ChunkKind::Packet, from_tick, to_tick, body)
            }
            RecordingEvent::OwnActions { from_tick, to_tick, .. } => {
                chunk(ChunkKind::OwnAction, from_tick, to_tick, body)
            }
            RecordingEvent::Summary { to_tick, .. } => {
                self.ticks = to_tick + 1;
                StepData::Ticks(ticks(decode_summary(&body).map_err(Error::internal)?))
            }
            RecordingEvent::ResourcePack { ref sha256, .. } => {
                core.store.need_pack(self.recording, sha256)?;
                StepData::Nothing
            }
            RecordingEvent::Marker { marker, .. } => {
                core.store.add_marker(self.recording, marker)?;
                StepData::Nothing
            }
            RecordingEvent::Stopped { complete: true, .. } => {
                self.is_complete = true;
                writer.write_soon();
                StepData::Nothing
            }
            // It cannot pause: a cut in the old recording is only another start state.
            RecordingEvent::Paused { .. }
            | RecordingEvent::Resumed { .. }
            | RecordingEvent::Stopped { .. }
            | RecordingEvent::Cancelled { .. } => return Err(Error::internal("the game gave up an import")),
        };
        writer.add(seq, data)
    }
}

/// Looks at the file that somebody named. It has to be a usual file on a disk of this computer: Windows signs in at whatever
/// computer a path names, and a pipe or a device could keep whoever opens it waiting.
fn open(path: &Path) -> Result<(PathBuf, File), Error> {
    let usual = Text::new(
        "마인크래프트 폴더의 flashback/replays에 있는 .zip 파일의 전체 경로를 넣어 주세요.",
        "Give the full path of a .zip file from flashback/replays in the Minecraft folder.",
    );
    let person = Text::new(
        "마인크래프트 폴더의 flashback/replays에서 다시 골라 주세요.",
        "Choose it again from flashback/replays in the Minecraft folder.",
    );
    let refuse = |ko: &str, en: &str| {
        let place = path.display();
        let problem = Text::new(format!("{ko} ({place})."), format!("{en} ({place})."));
        Error::invalid(problem.clone(), usual.clone()).for_people(problem, person.clone())
    };
    check_local(path)?;
    if !path.is_absolute() {
        return Err(refuse("파일의 전체 경로가 아니에요", "This is not the full path of a file"));
    }
    let gone = || refuse("그 파일을 읽을 수 없어요", "This file cannot be read");
    // Links are followed first, and what they lead to has to be here as well.
    let real = path.canonicalize().map_err(|_| gone())?;
    check_local(&real)?;
    if !real.metadata().map_err(|_| gone())?.is_file() {
        return Err(refuse("파일이 아니에요", "This is not a file"));
    }
    let file = File::open(&real).map_err(|_| gone())?;
    Ok((real, file))
}

impl Core {
    /// Begins to bring in a file. What can be said about it at once is said at once.
    pub(crate) fn begin_import(&self, who: &Actor, path: &Path, name: Option<String>) -> Result<View, Error> {
        let (real, file) = open(path)?;
        let hashed = file.try_clone().map_err(Error::internal)?;
        let source = Flashback::open(file).map_err(|trouble| self.refused(trouble))?;
        let about = source.about().clone();
        self.workers.check(&about.mc_version)?;
        // Ours are about as large. It is a guess, and while it is made somebody looks again and again.
        let size = hashed.metadata().map_err(Error::internal)?.len();
        self.import_has_room(about.land_bytes, size.saturating_mul(2))?;
        let file_name = real.file_name().unwrap_or_default().to_string_lossy().into_owned();
        let stem = real.file_stem().unwrap_or_default().to_string_lossy().into_owned();
        let name = name.filter(|name| !name.trim().is_empty()).or_else(|| about.name.clone()).unwrap_or(stem);
        let id = RecordingId::random();
        let job = Job {
            recording: id,
            name,
            file_name,
            by: who.clone(),
            stage: Stage::Waiting,
            ticks: 0,
            ticks_total: about.ticks,
            error: None,
            without: Vec::new(),
            is_wanted: true,
            source: Some(source),
            inbox: Inbox::default(),
            writer: None,
            is_complete: false,
        };
        let view = job.view(self.language());
        let core = self.arc().ok_or_else(|| Error::internal("the core closes"))?;
        {
            let mut state = self.imports.state();
            if state.jobs.iter().filter(|job| !job.stage.is_over()).count() >= MOST_AT_ONCE {
                return Err(Error::invalid(
                    Text::new(
                        format!("이미 {MOST_AT_ONCE}개를 가져오고 있어요."),
                        format!("{MOST_AT_ONCE} recordings are being brought in already."),
                    ),
                    Text::new("몇 개가 끝난 뒤에 더 골라 주세요.", "Choose more when some of them are done."),
                ));
            }
            while state.jobs.len() >= REMEMBERED
                && let Some(old) = state.jobs.iter().position(|job| job.stage.is_over())
            {
                state.jobs.remove(old);
            }
            state.jobs.push_back(job);
        }
        let begun =
            thread::Builder::new().name("import".to_owned()).spawn(move || run(&core, id, &about, hashed));
        if let Err(error) = begun {
            self.imports.state().jobs.retain(|job| job.recording != id);
            return Err(Error::internal(error));
        }
        Ok(view)
    }

    /// What is wrong with a file is for the log, and people get plain words.
    fn refused(&self, trouble: Trouble) -> Error {
        if let Some(what) = trouble.what() {
            self.log.line(format!("a file to bring in: {what}"));
        }
        match trouble {
            Trouble::Disk(error)
                if matches!(error.kind(), io::ErrorKind::StorageFull | io::ErrorKind::QuotaExceeded) =>
            {
                Error::DiskFull { folder: self.store.folder().path().display().to_string() }
            }
            trouble => trouble.into_error(),
        }
    }

    fn import_has_room(&self, scratch: u64, recording: u64) -> Result<(), Error> {
        let spare = u64::from(self.settings().advanced.import_spare_mb) << 20;
        self.store.check_room(scratch, recording, spare)
    }

    /// Also whether the disk still has room. If it has none, that ends the import.
    fn may_import_go_on(&self, id: RecordingId) -> bool {
        if let Err(error) = self.import_has_room(0, 0) {
            self.imports.with(id, |job| {
                job.error.get_or_insert(error);
            });
            return false;
        }
        self.is_import_wanted(id)
    }

    fn is_import_wanted(&self, id: RecordingId) -> bool {
        !self.is_closing() && self.imports.with(id, |job| job.is_wanted).unwrap_or(false)
    }
}

fn run(core: &Core, id: RecordingId, about: &About, file: File) {
    let result = bring_in(core, id, about, file);
    // The files are closed before anything is removed.
    let rest = core.imports.with(id, |job| (job.writer.take(), job.source.take()));
    drop(rest);
    core.store.drop_import(id);
    let is_wanted = core.is_import_wanted(id);
    let line = core.imports.with(id, |job| {
        job.stage = match &result {
            Ok(without) => {
                job.without.clone_from(without);
                Stage::Done
            }
            Err(_) if !is_wanted => {
                // Whatever went wrong on the way out is nobody's concern.
                job.error = None;
                Stage::Cancelled
            }
            Err(error) => {
                job.error = Some(error.clone());
                Stage::Failed
            }
        };
        // Nothing of the file, only how it went.
        match &job.error {
            Some(error) => format!("the import {id} failed: {error}"),
            None => format!("the import {id} is over: {:?}", job.stage),
        }
    });
    core.log.line(line.unwrap_or_default());
    core.tell_library(Library::Recordings);
    core.wake();
}

/// The file as long as somebody wants the import. Reading all of a large one takes a while.
struct Wanted<'a> {
    file: &'a mut File,
    core: &'a Core,
    id: RecordingId,
}

impl Read for Wanted<'_> {
    fn read(&mut self, to: &mut [u8]) -> io::Result<usize> {
        if !self.core.is_import_wanted(self.id) {
            return Err(io::Error::other("called off"));
        }
        self.file.read(to)
    }
}

/// How wide the land is, so that the game gets enough memory.
fn width(core: &Core, id: RecordingId) -> Result<u64, Error> {
    let Some(mut source) = core.imports.with(id, |job| job.source.take()).flatten() else { return Ok(0) };
    let width = source.view_bytes(|| core.is_import_wanted(id)).map_err(|trouble| core.refused(trouble))?;
    core.imports.with(id, |job| job.source = Some(source));
    Ok(width)
}

fn bring_in(core: &Core, id: RecordingId, about: &About, file: File) -> Result<Vec<NotBrought>, Error> {
    let who = core.imports.with(id, |job| job.by.clone()).unwrap_or(Actor::Human);
    let who = match who {
        Actor::Ai(name) => name,
        Actor::Human => AiName::new("teseract").map_err(Error::internal)?,
    };
    let ask = Ask {
        work: Work::Import,
        who,
        mc_version: about.mc_version.clone(),
        recording: id,
        graphics: None,
        land: width(core, id)?,
    };
    let ticket = core.workers.ask(ask, Arc::new(()))?;
    let lease = loop {
        match ticket.wait_for(LOOK) {
            Some(lease) => break lease?,
            None if core.is_import_wanted(id) => {}
            None => return Err(Error::internal("called off")),
        }
    };
    let game = core.players.find(lease.game()).ok_or_else(|| Error::internal("the game is gone"))?;
    let result = make(core, id, about, file, &game, &lease);
    if result.is_err() {
        // First nothing is taken any more, and then the game may forget all that it still holds.
        let writer = core.imports.with(id, |job| job.writer.take());
        drop(writer);
        let _ = game.send(&Inbox::ended(id, RecordingState::Cancelled), Vec::new());
    }
    result
}

/// With the game that does it.
fn make(
    core: &Core,
    id: RecordingId,
    about: &About,
    mut file: File,
    game: &Arc<Game>,
    lease: &Lease,
) -> Result<Vec<NotBrought>, Error> {
    file.seek(SeekFrom::Start(0)).map_err(Error::internal)?;
    let sha256 = sha256(&mut Wanted { file: &mut file, core, id }).map_err(Error::internal)?;
    file.seek(SeekFrom::Start(0)).map_err(Error::internal)?;
    drop(file);
    let (name, file_name) =
        core.imports.with(id, |job| (job.name.clone(), job.file_name.clone())).unwrap_or_default();
    let hello = game.hello();
    let writer = core.store.begin_import(
        NewRecording {
            id,
            name: name.clone(),
            created_at: Timestamp::now(),
            // The game that plays it makes it a recording of its own version.
            mc_version: hello.mc_version.clone(),
            adapter: hello.adapter.clone(),
            adapter_version: hello.adapter_version.clone(),
            // It says the name of a world, and of a server nothing.
            world_kind: if about.world.is_some() { WorldKind::Singleplayer } else { WorldKind::Multiplayer },
            server_address: None,
        },
        ImportedFrom {
            format: ForeignFormat::Flashback,
            mod_version: about.mod_version.clone(),
            mc_version: about.mc_version.clone(),
            file_name,
            sha256,
            at: Timestamp::now(),
            without: Vec::new(),
        },
    )?;
    core.imports.with(id, |job| {
        job.writer = Some(writer);
        job.stage = Stage::Running;
    });

    let trouble = std::cell::RefCell::new(None);
    let goes_on = || match core.imports.look(game, id) {
        Ok(is_wanted) => {
            let goes_on = is_wanted && core.may_import_go_on(id);
            if !goes_on {
                *trouble.borrow_mut() = core.imports.with(id, |job| job.error.clone()).flatten();
            }
            goes_on
        }
        Err(error) => {
            *trouble.borrow_mut() = Some(error);
            false
        }
    };
    let begin =
        |order| ToGame::ImportBegin { id: order, recording_id: id, format: ForeignFormat::Flashback, name };
    let answer = ask_while(game, LONGEST, begin, Vec::new(), goes_on);
    if let Some(error) = trouble.into_inner() {
        return Err(error);
    }
    // The file may be the reason why the game gave up, and that is known better here.
    if let Some(error) = core.imports.with(id, |job| job.error.clone()).flatten() {
        return Err(error);
    }
    let imported: Imported = serde_json::from_value(answer?).map_err(Error::internal)?;
    // The answer may overtake nothing, but the disk may still be busy.
    let until = Instant::now() + LAST_STEPS;
    while !core.imports.with(id, |job| job.is_complete).unwrap_or(false) {
        if Instant::now() >= until || lease.check().is_err() || !core.imports.look(game, id)? {
            lease.spoil();
            return Err(Error::internal("the game did not send the end of an import"));
        }
        thread::sleep(Duration::from_millis(10));
    }
    let mut writer = core
        .imports
        .with(id, |job| job.writer.take())
        .flatten()
        .ok_or_else(|| Error::internal("an import without a writer"))?;
    writer.finish()?;
    drop(writer);
    if let Some(ack) = core.imports.with(id, |job| job.inbox.closed(id)).flatten() {
        let _ = game.send(&ack.into(), Vec::new());
    }
    core.store.publish_import(id, imported.without.clone(), about.markers.iter().map(marker).collect())?;
    core.wants_restart_points(id);
    Ok(imported.without)
}

fn marker(mark: &Mark) -> Marker {
    let color = mark.color.and_then(|color| format!("#{color:06x}").parse().ok());
    Marker {
        id: MarkerId::random(),
        tick: mark.tick,
        label: mark.label.clone(),
        color: color.unwrap_or_default(),
    }
}

/// `import_read`
pub(crate) fn read(core: &Arc<Core>, game: &Arc<Game>, stream: u64, id: RecordingId) {
    let source = core.imports.with(id, |job| job.source.take()).flatten();
    crate::replay::stream(core, game, stream, move |core, out| {
        let source = source.ok_or_else(|| Error::internal("an import that nobody asked for"))?;
        send(core, id, source, out).inspect_err(|error| {
            core.imports.with(id, |job| {
                job.error.get_or_insert_with(|| error.clone());
            });
        })
    });
}

fn send(core: &Core, id: RecordingId, source: Flashback<File>, out: &OutStream) -> Result<(), Error> {
    let scratch = core.store.scratch()?;
    let mut items = ForeignItems::default();
    let land = scratch.file().map_err(Error::internal)?;
    let wanted = || core.may_import_go_on(id);
    let result = source.read(land, wanted, |thing| {
        match thing {
            Thing::Begins { is_first } => items.add(ForeignKind::Begins, &[&[u8::from(is_first)]]),
            Thing::Begun => items.add(ForeignKind::Begun, &[]),
            Thing::Configuration(bytes) => items.add(ForeignKind::Configuration, &[bytes]),
            Thing::Packet(bytes) => items.add(ForeignKind::Packet, &[bytes]),
            Thing::Action(name, bytes) => items.add(ForeignKind::Action, &[name.as_bytes(), &[0], bytes]),
            Thing::Tick => items.add(ForeignKind::Tick, &[]),
        }
        items.len() < PIECE || out.send(&StreamItem::Import {}, &items.take())
    });
    match result {
        Ok(taken) => {
            if taken.damaged.is_some() {
                items.add(ForeignKind::Damaged, &[]);
            }
            if !items.is_empty() {
                out.send(&StreamItem::Import {}, &items.take());
            }
            Ok(())
        }
        // The game closed the stream.
        Err(Trouble::Stopped) => Ok(()),
        Err(trouble) => Err(core.refused(trouble)),
    }
}
