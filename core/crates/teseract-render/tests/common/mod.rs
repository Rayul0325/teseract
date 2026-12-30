//! Pretend games, a pretend rest of the core, and ways to look into the finished files.
#![allow(dead_code, clippy::unwrap_used, clippy::panic)]

use std::cell::Cell;
use std::collections::{HashMap, HashSet};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::mpsc::{self, Receiver, Sender};
use std::sync::{Arc, Mutex, OnceLock, Weak};
use std::thread::{self, ThreadId};
use std::time::{Duration, Instant};

use serde_json::{Value, json};
use tempfile::TempDir;
use teseract_core::*;
use teseract_link::*;
use teseract_render::*;
use teseract_store::*;

pub const ME: Actor = Actor::Human;

pub fn ai() -> Actor {
    "ai:claude".parse().unwrap()
}

/// Waits until something is true. How long that takes depends on the computer and on what else it does, so this gives up
/// only when nobody would wait any longer.
pub fn wait_for(what: &str, mut is: impl FnMut() -> bool) {
    let begun = Instant::now();
    while !is() {
        assert!(begun.elapsed() < Duration::from_secs(180), "waited too long: {what}");
        thread::sleep(Duration::from_millis(2));
    }
}

// Pictures and sound that can be recognized

/// A picture that says which frame it is: stripes that are black or white, one for each bit, in both directions, so
/// that it survives any encoder, and a colored field.
pub fn picture(frame: u64, width: usize, height: usize, bottom_up: bool) -> Vec<u8> {
    let mut pixels = Vec::with_capacity(width * height * 4);
    for row in 0..height {
        let y = if bottom_up { height - 1 - row } else { row };
        for x in 0..width {
            pixels.extend_from_slice(&match (y * 4 / height, x * 16 / width) {
                // The number, 16 bits, in the upper half.
                (0 | 1, bit) => [if frame >> (15 - bit) & 1 == 1 { 235 } else { 20 }; 4],
                // Left red, right blue below.
                (2, bit) if bit < 8 => [200, 30, 30, 0],
                (2, _) => [30, 30, 200, 0],
                _ => [((frame * 5) % 200) as u8 + 20, 90, 60, 0],
            });
        }
    }
    pixels
}

/// The number in a picture, from its brightness values, `step` bytes for each pixel.
pub fn number_in(pixels: &[u8], width: usize, height: usize, step: usize) -> u64 {
    let y = height / 4;
    (0..16).fold(0, |number, bit| {
        let x = (2 * bit + 1) * width / 32;
        number << 1 | u64::from(pixels[(y * width + x) * step] > 127)
    })
}

/// Sample `at` of the sound of every pretend video: two tones, and a click at the start of every tenth frame of 60.
pub fn sample(at: u64) -> [f32; 2] {
    let time = at as f64 / 48_000.0;
    let click = if at.is_multiple_of(8_000) { 0.6 } else { 0.0 };
    let tone = |hertz: f64| (time * hertz * std::f64::consts::TAU).sin() as f32 * 0.3;
    [tone(440.0) + click, tone(660.0)]
}

fn sound_of(frame: u64, fps: f64) -> Vec<u8> {
    let first = |frame: u64| (frame as f64 * 48_000.0 / fps + 0.5).floor() as u64;
    (first(frame)..first(frame + 1)).flat_map(sample).flat_map(f32::to_le_bytes).collect()
}

// Games

/// What a pretend game should do wrong.
#[derive(Debug, Clone, Copy, PartialEq, Default)]
pub enum Fault {
    #[default]
    None,
    /// The link breaks before this frame.
    DiesAt(u64),
    /// The same, and the next one does it again.
    DiesTwiceAt(u64),
    /// Its graphics card stops at this frame. It says so, and then it is gone.
    LosesCardAt(u64),
    /// Some of the land is missing on the pictures from here on.
    MissesLandAt(u64),
    /// From this frame on, up to the tenth after it, the recording has no land where the camera looks. It has it from tick 12 on.
    NoLandYetAt(u64),
    /// It has no way to show the fog of a scene.
    LeavesOutFog,
    /// It says that it failed.
    FailsAt(u64),
    /// It says nothing more.
    SilentAt(u64),
    /// It needs five seconds for this frame, and says now and then that it is at work.
    BusyAt(u64),
    /// It leaves a frame out.
    SkipsAt(u64),
    /// It refuses the order.
    Refuses,
}

/// Where all games wait, except for some jobs.
#[derive(Default)]
struct Hold {
    before: Option<u64>,
    except: Vec<JobId>,
}

/// All pretend games, and what they may do. A new one is there after each [`Space::open`].
#[derive(Default)]
pub struct World {
    pub workers: AtomicUsize,
    pub main_here: AtomicBool,
    /// Milliseconds for each picture.
    pub slow: AtomicU64,
    /// For the next game that gets an order.
    pub fault: Mutex<Fault>,
    /// Answered by `check`.
    pub refuse: Mutex<Option<Error>>,
    /// Answered by `get`.
    pub refuse_start: Mutex<Option<Error>>,
    /// Why no game can start for now. Whoever wants one waits.
    pub short: Mutex<Option<Error>>,
    /// The same only for this recording.
    pub short_of: Mutex<Option<RecordingId>>,
    /// So many games are gone again before they can be used.
    pub vanishing: Mutex<u32>,
    /// Games drawing now, and the most there ever were.
    pub drawing: AtomicUsize,
    pub most: AtomicUsize,
    /// Every order: who asked for it, which game, the first frame.
    pub orders: Mutex<Vec<(Actor, DrawnBy, JobId, u64)>>,
    pub drawn: AtomicU64,
    /// As long as this is set, a game that got an order is still opening the recording.
    pub opening: AtomicBool,
    /// As long as this is set, a game that was told to stop does not let go.
    pub clinging: AtomicBool,
    /// Games that run and have nothing to do. The next one who needs a game gets the last of them again.
    pub idle: Mutex<Vec<(DrawnBy, ClientId)>>,
    /// How the next game draws, and how each one that was asked for should draw.
    pub graphics: Mutex<Option<Graphics>>,
    pub looks: Mutex<Vec<Option<Graphics>>>,
    /// As long as this is set, every game is only starting.
    pub starting: AtomicBool,
    /// How often a game was told to stop and did, and said so.
    pub let_go: AtomicU64,
    /// Draw a few pictures again and again: for measuring, where a real game would be quicker than this one.
    pub repeat: AtomicBool,
    hold: Mutex<Hold>,
    /// Who asked how many games there may be.
    pub asked: Mutex<HashSet<ThreadId>>,
    exports: OnceLock<Weak<Exports>>,
    link_folder: OnceLock<PathBuf>,
    /// Games that must not be used again.
    pub spoiled: AtomicUsize,
}

impl World {
    fn exports(&self) -> Option<Arc<Exports>> {
        self.exports.get().and_then(Weak::upgrade)
    }

    /// From now on, every game waits before this picture and draws it only after [`World::go_on`]. So a test can be sure
    /// that a video is not finished yet, however quick or slow the computer is.
    pub fn hold(&self, frame: u64) {
        *self.hold.lock().unwrap() = Hold { before: Some(frame), except: Vec::new() };
    }

    /// The games of this job do not wait any more.
    pub fn let_through(&self, job: JobId) {
        self.hold.lock().unwrap().except.push(job);
    }

    pub fn go_on(&self) {
        *self.hold.lock().unwrap() = Hold::default();
    }

    fn holds(&self, job: JobId, frame: u64) -> bool {
        let hold = self.hold.lock().unwrap();
        hold.before.is_some_and(|before| frame >= before) && !hold.except.contains(&job)
    }

    /// Waits as long as this is set and there is a core.
    fn wait_while(&self, set: &AtomicBool) {
        while set.load(Ordering::SeqCst) && self.exports().is_some() {
            thread::sleep(Duration::from_millis(2));
        }
    }
}

pub struct PretendGames(pub Arc<World>);

impl Games for PretendGames {
    fn places(&self, who: DrawnBy) -> usize {
        self.0.asked.lock().unwrap().insert(thread::current().id());
        match who {
            DrawnBy::Main => usize::from(self.0.main_here.load(Ordering::SeqCst)),
            DrawnBy::Worker => self.0.workers.load(Ordering::SeqCst),
        }
    }

    fn check(&self, who: DrawnBy, _: Option<ClientId>, _: RecordingId) -> Result<(), Error> {
        if who == DrawnBy::Main && self.places(who) == 0 {
            return Err(Error::NoClient);
        }
        self.0.refuse.lock().unwrap().clone().map_or(Ok(()), Err)
    }

    fn get(
        &self,
        who: DrawnBy,
        by: &Actor,
        _: Option<ClientId>,
        recording: RecordingId,
        graphics: Option<Graphics>,
        line: &InLine<'_>,
    ) -> Result<Box<dyn DrawingGame>, Error> {
        self.0.looks.lock().unwrap().push(graphics);
        assert!(who == DrawnBy::Worker || *by == ME);
        while self.0.starting.load(Ordering::SeqCst) && !line.stop.asked() {
            thread::sleep(Duration::from_millis(2));
        }
        let is_short = || self.0.short_of.lock().unwrap().is_none_or(|of| of == recording);
        while let Some(why) =
            self.0.short.lock().unwrap().clone().filter(|_| !line.stop.asked() && is_short())
        {
            line.waits_for(Some(&why));
            thread::sleep(Duration::from_millis(2));
        }
        if let Some(error) = self.0.refuse_start.lock().unwrap().clone() {
            return Err(error);
        }
        let mut vanishing = self.0.vanishing.lock().unwrap();
        if *vanishing > 0 {
            *vanishing -= 1;
            return Err(teseract_render::game_gone());
        }
        drop(vanishing);
        let now = self.0.drawing.fetch_add(1, Ordering::SeqCst) + 1;
        self.0.most.fetch_max(now, Ordering::SeqCst);
        let mut idle = self.0.idle.lock().unwrap();
        let again = idle.iter().rposition(|(other, _)| *other == who).map(|at| idle.remove(at).1);
        let id = again.unwrap_or_else(ClientId::random);
        drop(idle);
        Ok(Box::new(PretendGame {
            id,
            who,
            world: Arc::clone(&self.0),
            graphics: *self.0.graphics.lock().unwrap(),
            to_game: Mutex::new(None),
            last: Mutex::new(None),
        }))
    }
}

pub struct PretendGame {
    id: ClientId,
    who: DrawnBy,
    world: Arc<World>,
    graphics: Option<Graphics>,
    to_game: Mutex<Option<Sender<ToGame>>>,
    /// The order it had last.
    last: Mutex<Option<(JobId, u64)>>,
}

impl Drop for PretendGame {
    fn drop(&mut self) {
        self.world.idle.lock().unwrap().push((self.who, self.id));
        self.world.drawing.fetch_sub(1, Ordering::SeqCst);
    }
}

impl DrawingGame for PretendGame {
    fn id(&self) -> ClientId {
        self.id
    }

    fn graphics(&self) -> Option<Graphics> {
        self.graphics
    }

    fn spoil(&self) {
        self.world.spoiled.fetch_add(1, Ordering::SeqCst);
    }

    fn begin(&self, by: &Actor, order: &ExportOrder, _: Duration, _: &Stop) -> Result<(), Error> {
        *self.last.lock().unwrap() = Some((order.job_id, order.ring.generation));
        let fault = std::mem::take(&mut *self.world.fault.lock().unwrap());
        if let Fault::DiesTwiceAt(at) = fault {
            *self.world.fault.lock().unwrap() = Fault::DiesAt(at);
        }
        self.world.orders.lock().unwrap().push((by.clone(), self.who, order.job_id, order.first_frame));
        if fault == Fault::Refuses {
            return Err(Error::VersionMismatch { recorded: "26.4.1".into(), needed: "26.4".into() });
        }
        self.world.wait_while(&self.world.opening);
        let (tell, orders) = mpsc::channel();
        *self.to_game.lock().unwrap() = Some(tell);
        let (id, order, world) = (self.id, order.clone(), Arc::clone(&self.world));
        thread::spawn(move || draw(id, &order, &world, &orders, fault));
        Ok(())
    }

    fn send(&self, message: &ToGame) -> Result<(), Error> {
        // A game that is gone hears nothing, and the link does not say so at once.
        if let Some(to) = &*self.to_game.lock().unwrap() {
            let _ = to.send(message.clone());
        } else if let (ToGame::ExportCancel { .. }, Some((job_id, generation))) =
            (message, *self.last.lock().unwrap())
        {
            // It has nothing to stop, and says so.
            let state = ExportGameState::Cancelled;
            let answer = ToCore::ExportState {
                job_id,
                generation,
                state,
                next_frame: 0,
                error: None,
                without: Vec::new(),
            };
            if let Some(exports) = self.world.exports() {
                exports.message(self.id, &answer, Vec::new());
            }
        }
        Ok(())
    }
}

/// Draws like a real game: fills every free slot, waits when there is none.
fn draw(id: ClientId, order: &ExportOrder, world: &World, news: &Receiver<ToGame>, fault: Fault) {
    let say = |state, next_frame, error| {
        let (job_id, generation) = (order.job_id, order.ring.generation);
        let without = if state == ExportGameState::Running || state == ExportGameState::Done {
            matches!(fault, Fault::LeavesOutFog).then(|| "fog".to_owned()).into_iter().collect()
        } else {
            Vec::new()
        };
        let message = ToCore::ExportState { job_id, generation, state, next_frame, error, without };
        if let Some(exports) = world.exports() {
            exports.message(id, &message, Vec::new());
        }
    };
    let mut ring = RingWriter::open(order.ring.clone()).unwrap();
    let (width, height) = (order.ring.width as usize, order.ring.height as usize);
    let mut frame = order.first_frame;
    let told = Cell::new(false);
    let stopped = |ring: RingWriter, frame| {
        drop(ring);
        say(ExportGameState::Cancelled, frame, None);
        if told.get() {
            world.let_go.fetch_add(1, Ordering::SeqCst);
        }
    };
    let hear = |ring: &mut RingWriter, wait: bool| loop {
        let message = if wait { news.recv().ok() } else { news.try_recv().ok() };
        match message {
            Some(ToGame::ExportSlotFree { generation, slot, .. }) => {
                ring.freed(generation, slot);
                if wait {
                    return true;
                }
            }
            Some(ToGame::ExportCancel { .. }) => {
                world.wait_while(&world.clinging);
                told.set(true);
                return false;
            }
            Some(_) => {}
            None => return !wait,
        }
    };
    let few: Vec<_> = match world.repeat.load(Ordering::SeqCst) {
        true => (0..6).map(|frame| picture(frame * 1000, width, height, frame % 3 != 0)).collect(),
        false => Vec::new(),
    };
    let mut pixels;
    while frame < order.frames_total {
        if !hear(&mut ring, false) {
            return stopped(ring, frame);
        }
        if world.holds(order.job_id, frame) {
            if world.exports().is_none() {
                return;
            }
            thread::sleep(Duration::from_millis(2));
            continue;
        }
        match fault {
            Fault::DiesAt(at) | Fault::DiesTwiceAt(at) if frame >= at => {
                drop(ring);
                if let Some(exports) = world.exports() {
                    exports.game_gone(id);
                }
                return;
            }
            Fault::LosesCardAt(at) if frame >= at => {
                drop(ring);
                let detail = Some("graphics_lost".to_owned());
                say(
                    ExportGameState::Failed,
                    frame,
                    Some(GameFault { error: ErrorCode::ExportFailed, detail }),
                );
                if let Some(exports) = world.exports() {
                    exports.game_gone(id);
                }
                return;
            }
            Fault::FailsAt(at) if frame >= at => {
                drop(ring);
                let fault = GameFault { error: ErrorCode::ExportFailed, detail: None };
                return say(ExportGameState::Failed, frame, Some(fault));
            }
            Fault::SilentAt(at) if frame >= at => {
                while hear(&mut ring, true) {}
                return stopped(ring, frame);
            }
            Fault::BusyAt(at) if frame == at => {
                for _ in 0..25 {
                    thread::sleep(Duration::from_millis(200));
                    say(ExportGameState::Running, frame, None);
                }
            }
            Fault::SkipsAt(at) if frame == at => frame += 1,
            _ => {}
        }
        let slow = world.slow.load(Ordering::SeqCst);
        if slow > 0 {
            thread::sleep(Duration::from_millis(slow));
        }
        let bottom_up = !frame.is_multiple_of(3);
        let pixels = match few.get(frame as usize % 6) {
            Some(pixels) => pixels,
            None => {
                pixels = picture(frame, width, height, bottom_up);
                &pixels
            }
        };
        let slot = loop {
            match ring.write(frame, pixels).unwrap() {
                Some(slot) => break slot,
                None if hear(&mut ring, true) => {}
                None => return stopped(ring, frame),
            }
        };
        let sound = order.sound.map(|_| sound_of(frame, order.settings.fps)).unwrap_or_default();
        let generation = order.ring.generation;
        let incomplete = matches!(fault, Fault::MissesLandAt(at) if frame >= at);
        let land_from =
            matches!(fault, Fault::NoLandYetAt(at) if (at..at + 10).contains(&frame)).then_some(12);
        let message = ToCore::ExportFrame {
            job_id: order.job_id,
            generation,
            slot,
            frame,
            bottom_up,
            incomplete,
            land_from,
        };
        let Some(exports) = world.exports() else { return };
        exports.message(id, &message, sound);
        world.drawn.fetch_add(1, Ordering::SeqCst);
        frame += 1;
    }
    drop(ring);
    say(ExportGameState::Done, frame, None);
}

// The rest of the core

#[derive(Default)]
pub struct News {
    pub jobs: Vec<ExportJob>,
    pub removed: Vec<JobId>,
    pub getting: Vec<(u64, u64)>,
    pub log: Vec<String>,
}

struct Listening(Arc<Mutex<News>>);

impl Watcher for Listening {
    fn job_changed(&self, job: &ExportJob) {
        self.0.lock().unwrap().jobs.push(job.clone());
    }

    fn job_removed(&self, job: JobId) {
        self.0.lock().unwrap().removed.push(job);
    }

    fn getting_ffmpeg(&self, done: u64, total: u64) {
        self.0.lock().unwrap().getting.push((done, total));
    }

    fn log(&self, line: &str) {
        self.0.lock().unwrap().log.push(line.to_owned());
    }
}

/// Nothing is downloaded unless a test wants it.
pub struct NoInternet;

impl Fetch for NoInternet {
    fn fetch(&self, _: &str, _: u64, _: &Path, _: &Stop) -> Result<(), String> {
        Err("no internet in this test".to_owned())
    }
}

/// A Teseract folder with scenes, games and an ffmpeg.
pub struct Space {
    dir: TempDir,
    pub world: Arc<World>,
    pub news: Arc<Mutex<News>>,
    /// What the disk says is free. The largest number: it says nothing.
    pub free: Arc<AtomicU64>,
    pub scenes: Mutex<HashMap<SceneId, Scene>>,
    pub search: Vec<PathBuf>,
    pub graphics_card: bool,
    pub build: Option<Build>,
    /// Long, because a busy computer can be slow. Only a test in which someone really says nothing more has to wait for it.
    pub patience: Duration,
}

/// For a test in which someone says nothing more. The patience should be short then, but nobody knows how short it can
/// be for everything else on this computer. So `run` also says whether the silence was reached. If not, it was only the
/// computer that was slow, and the same is done again with more patience.
pub fn until_silent<T>(mut run: impl FnMut(Duration) -> (T, bool)) -> T {
    for seconds in [2, 8, 32, 128] {
        let (result, reached) = run(Duration::from_secs(seconds));
        if reached {
            return result;
        }
    }
    panic!("it never came as far as the silence");
}

pub struct Core {
    pub exports: Arc<Exports>,
    pub store: Store,
}

/// Small enough to be quick, large enough for x264 and x265.
pub const SMALL: (u32, u32) = (128, 72);

impl Space {
    /// With the pretend ffmpeg, which does what `plan` says.
    pub fn new(plan: &str) -> Self {
        let space = Self::with_ffmpeg(None);
        let program = space.pretend_ffmpeg();
        fs::create_dir_all(program.parent().unwrap()).unwrap();
        fs::copy(env!("CARGO_BIN_EXE_teseract-pretend-ffmpeg"), &program).unwrap();
        space.plan(plan);
        Self { search: vec![program.parent().unwrap().to_path_buf()], ..space }
    }

    /// With a real one from this folder, or none.
    pub fn with_ffmpeg(folder: Option<PathBuf>) -> Self {
        Self {
            dir: tempfile::tempdir().unwrap(),
            world: Arc::new(World { workers: 1.into(), main_here: true.into(), ..World::default() }),
            news: Arc::default(),
            free: Arc::new(u64::MAX.into()),
            scenes: Mutex::default(),
            search: folder.into_iter().collect(),
            graphics_card: true,
            build: None,
            patience: Duration::from_secs(60),
        }
    }

    /// Another space whose folder is what a sudden end at this very moment leaves of this one. With the same ffmpeg.
    pub fn after_a_crash(&self) -> Self {
        let space = Self {
            search: self.search.clone(),
            graphics_card: self.graphics_card,
            patience: self.patience,
            ..Self::with_ffmpeg(None)
        };
        space.world.slow.store(self.world.slow.load(Ordering::SeqCst), Ordering::SeqCst);
        // Copying takes a while. Only if no record changed meanwhile, it is like one moment.
        let records = || {
            let names =
                fs::read_dir(self.path().join("Teseract/jobs")).unwrap().flatten().map(|entry| entry.path());
            names.map(|path| (fs::read(&path).unwrap_or_default(), path)).collect::<Vec<_>>()
        };
        loop {
            let before = records();
            copy_folder(&self.path().join("Teseract"), &space.path().join("Teseract"));
            if records() == before {
                break;
            }
            fs::remove_dir_all(space.path().join("Teseract")).unwrap();
        }
        space.scenes.lock().unwrap().extend(self.scenes.lock().unwrap().clone());
        space
    }

    pub fn path(&self) -> &Path {
        self.dir.path()
    }

    pub fn pretend_ffmpeg(&self) -> PathBuf {
        self.path().join("tools").join(format!("ffmpeg{}", std::env::consts::EXE_SUFFIX))
    }

    /// Another pretend ffmpeg on the same computer, which is found after the first one.
    pub fn add_ffmpeg(&mut self, plan: &str) {
        let folder = self.path().join(format!("tools-{}", self.search.len()));
        fs::create_dir_all(&folder).unwrap();
        let program = folder.join(format!("ffmpeg{}", std::env::consts::EXE_SUFFIX));
        fs::copy(env!("CARGO_BIN_EXE_teseract-pretend-ffmpeg"), program).unwrap();
        fs::write(folder.join("pretend.txt"), plan).unwrap();
        self.search.push(folder);
    }

    /// The folder of a job that is not finished.
    pub fn unfinished(&self, id: JobId) -> PathBuf {
        self.path().join("Teseract/exports/.unfinished").join(id.to_string())
    }

    /// How many frames of a job are surely on the disk, as its list says.
    pub fn safe(&self, id: JobId) -> u64 {
        let list = fs::read_to_string(self.unfinished(id).join("safe.txt")).unwrap_or_default();
        let whole = list.rsplit_once('\n').map_or("", |(whole, _)| whole);
        whole.lines().last().and_then(|line| line.parse().ok()).unwrap_or(0)
    }

    /// How many frames of a job are in its files, safe or not.
    pub fn written(&self, id: JobId) -> u64 {
        written_in(&self.unfinished(id))
    }

    /// Takes back what the list says about later frames, as if the end had come before they were surely on the disk.
    pub fn only_safe(&self, id: JobId, frames: u64) {
        let path = self.unfinished(id).join("safe.txt");
        let list = fs::read_to_string(&path).unwrap();
        let known = list.lines().filter(|line| line.parse::<u64>().unwrap() <= frames);
        fs::write(&path, known.map(|line| format!("{line}\n")).collect::<String>()).unwrap();
        assert_eq!(self.safe(id), frames);
    }

    /// The same as [`Space::after_a_crash`], but the computer lost its power when only this many frames of the job were
    /// surely on the disk: everything after them is only zeros now, although the files have their full length. Or only
    /// the sound is, because the system writes files in any order.
    pub fn after_a_power_cut(&self, id: JobId, safe: u64, only_sound: bool) -> Self {
        let space = self.after_a_crash();
        space.only_safe(id, safe);
        let job = space.unfinished(id);
        let zero = |path: &Path, from: usize| {
            let mut bytes = fs::read(path).unwrap();
            let from = from.min(bytes.len());
            bytes[from..].fill(0);
            fs::write(path, bytes).unwrap();
        };
        if job.join("sound.f32").exists() {
            zero(&job.join("sound.f32"), safe as usize * 6400);
        }
        if only_sound {
            return space;
        }
        for picture in fs::read_dir(job.join("pictures")).into_iter().flatten().flatten() {
            let name = picture.file_name().into_string().unwrap();
            if name.trim_end_matches(".png").parse::<u64>().unwrap() >= safe {
                zero(&picture.path(), 0);
            }
        }
        let mut before = 0;
        for part in parts_in(&job) {
            let pieces = fragments(&fs::read(&part).unwrap());
            let good = pieces.iter().rfind(|(_, frames)| before + frames <= safe);
            zero(&part, good.map_or(0, |(end, _)| *end));
            before += pieces.last().map_or(0, |(_, frames)| *frames);
        }
        space
    }

    /// Changes what the pretend ffmpeg does from its next start on.
    pub fn plan(&self, plan: &str) {
        fs::write(self.pretend_ffmpeg().with_file_name("pretend.txt"), plan).unwrap();
    }

    pub fn open(&mut self) -> Core {
        self.open_with(Box::new(NoInternet), &[])
    }

    /// Starts a core. The one before must be gone.
    pub fn open_with(&mut self, fetch: Box<dyn Fetch>, taken_back: &[(SceneId, Timestamp)]) -> Core {
        let folder = DataFolder::at(self.path().join("Teseract"));
        // A pretend game may be saying its last words to the core before.
        let mut lock = None;
        wait_for("the lock", || {
            lock = folder.lock().unwrap();
            lock.is_some()
        });
        let store = Store::open(lock.unwrap()).unwrap();
        self.open_on(store, fetch, taken_back)
    }

    pub fn open_on(
        &mut self,
        store: Store,
        fetch: Box<dyn Fetch>,
        taken_back: &[(SceneId, Timestamp)],
    ) -> Core {
        let link = self.path().join("link");
        fs::create_dir_all(&link).unwrap();
        let free = Arc::clone(&self.free);
        let options = Options {
            search: self.search.clone(),
            graphics_card: self.graphics_card,
            build: self.build.clone(),
            fetch,
            free_space: Arc::new(move |_| Some(free.load(Ordering::SeqCst)).filter(|free| *free < u64::MAX)),
            spare_room: 1 << 20,
            patience: self.patience,
            ..Options::new(&link, Some("en".to_owned()))
        };
        // The games of the last core are gone with it.
        let old = &self.world;
        let world = Arc::new(World {
            workers: old.workers.load(Ordering::SeqCst).into(),
            main_here: old.main_here.load(Ordering::SeqCst).into(),
            repeat: old.repeat.load(Ordering::SeqCst).into(),
            slow: old.slow.load(Ordering::SeqCst).into(),
            fault: Mutex::new(*old.fault.lock().unwrap()),
            graphics: Mutex::new(*old.graphics.lock().unwrap()),
            ..World::default()
        });
        self.world = Arc::clone(&world);
        world.link_folder.set(link).unwrap();
        // Games can only reach a core that is there, so jobs of the last core wait for a moment.
        let workers = world.workers.swap(0, Ordering::SeqCst);
        let main = world.main_here.swap(false, Ordering::SeqCst);
        let games = Arc::new(PretendGames(Arc::clone(&world)));
        let watcher = Listening(Arc::clone(&self.news));
        let exports = Exports::open(store.clone(), options, games, watcher, taken_back).unwrap();
        let exports = Arc::new(exports);
        world.exports.set(Arc::downgrade(&exports)).unwrap();
        world.workers.store(workers, Ordering::SeqCst);
        world.main_here.store(main, Ordering::SeqCst);
        exports.games_changed();
        Core { exports, store }
    }

    /// A scene of this many frames at 60 per second.
    pub fn scene(&self, frames: u32) -> SceneId {
        self.scene_with(f64::from(frames) / 60.0, json!({}))
    }

    pub fn settings(&self, scene: SceneId) -> ExportSettings {
        self.scenes.lock().unwrap()[&scene].export_settings
    }

    pub fn scene_with(&self, seconds: f64, settings: Value) -> SceneId {
        let base = ExportSettings { width: SMALL.0, height: SMALL.1, ..ExportSettings::default() };
        let export_settings = teseract_timeline::patch_export_settings(&base, &settings).unwrap();
        let scene = Scene {
            id: SceneId::random(),
            recording_id: RecordingId::random(),
            name: "shot".to_owned(),
            created_by: ME,
            start_tick: 0,
            in_point: Some(1.0),
            out_point: Some(1.0 + seconds),
            tracks: Vec::new(),
            visible: std::collections::BTreeMap::new(),
            export_settings,
            turn: Turn::free(Timestamp::now()),
            history: Vec::new(),
        };
        let id = scene.id;
        self.scenes.lock().unwrap().insert(id, scene);
        id
    }

    pub fn load(&self, id: SceneId) -> Result<Scene, Error> {
        let missing = || Error::NotFound { what: Item::Scene, id: id.to_string() };
        self.scenes.lock().unwrap().get(&id).cloned().ok_or_else(missing)
    }

    pub fn start(&self, core: &Core, by: &Actor, scene: SceneId) -> JobId {
        self.start_with(core, by, scene, Value::Null).unwrap()
    }

    pub fn start_with(
        &self,
        core: &Core,
        by: &Actor,
        scene: SceneId,
        change: Value,
    ) -> Result<JobId, ErrorBody> {
        let mut answers = core.exports.start(by, &[scene], &change, |id| self.load(id));
        match answers.pop().unwrap() {
            ExportStartItem::Started { job_id, .. } => Ok(job_id),
            ExportStartItem::Refused { error, .. } => Err(error),
        }
    }

    pub fn log(&self) -> String {
        self.news.lock().unwrap().log.join("\n")
    }

    /// Files that a job leaves behind while it is not finished.
    pub fn leftovers(&self) -> Vec<PathBuf> {
        let mut all = Vec::new();
        for folder in ["Teseract/exports/.unfinished", "link"] {
            all.extend(
                fs::read_dir(self.path().join(folder)).into_iter().flatten().flatten().map(|e| e.path()),
            );
        }
        all
    }
}

impl Core {
    pub fn job(&self, id: JobId) -> ExportJob {
        self.exports.job(id).unwrap()
    }

    pub fn state(&self, id: JobId) -> ExportState {
        self.job(id).state
    }

    pub fn wait(&self, id: JobId, state: ExportState) -> ExportJob {
        wait_for(&format!("{state}, but it is {:?}", self.job(id)), || {
            let now = self.state(id);
            let wrong = [ExportState::Failed, ExportState::Done].contains(&now) && now != state;
            assert!(!wrong, "{:?} instead of {state}", self.job(id));
            now == state
        });
        self.job(id)
    }

    /// Waits until at least this many frames are there. To be sure that the video is not finished by then, let the games
    /// [`World::hold`] somewhere.
    pub fn wait_frames(&self, id: JobId, frames: u64) {
        wait_for("frames", || self.job(id).frames_done >= frames);
    }

    /// Waits until nothing is at work any more.
    pub fn wait_quiet(&self) {
        wait_for("quiet", || !self.exports.has_work());
    }
}

// Looking into finished files

/// The numbers of the frames and the sound of a video made by the pretend ffmpeg.
pub fn read_pretend(path: &Path) -> (Vec<u64>, Vec<[f32; 2]>) {
    let file = fs::read(path).unwrap();
    let (mut tables, mut data) = (Vec::new(), Vec::new());
    walk(&file, &mut |kind, content| match kind {
        b"stsz" => {
            let sizes = content[12..].as_chunks::<4>().0;
            tables.push(sizes.iter().map(|size| u32::from_be_bytes(*size) as usize).collect::<Vec<_>>());
        }
        b"mdat" => data = content.to_vec(),
        _ => {}
    });
    let mut at = 0;
    // The first row of each picture holds its number.
    let frames = tables[0].iter().map(|size| {
        let row = &data[at..at + size];
        at += size;
        number_in(row, SMALL.0 as usize, 1, 1)
    });
    let frames = frames.collect();
    let sound = data[at..].as_chunks::<4>().0.iter().map(|side| f32::from_le_bytes(*side));
    let sound: Vec<_> = sound.collect();
    (frames, sound.as_chunks::<2>().0.to_vec())
}

/// The numbers of the pictures in a folder, in the order of their names, made by the pretend ffmpeg.
pub fn read_pretend_pictures(folder: &Path) -> Vec<u64> {
    let mut names: Vec<_> = fs::read_dir(folder).unwrap().map(|entry| entry.unwrap().path()).collect();
    names.sort();
    let numbers = names.iter().enumerate().map(|(at, path)| {
        assert_eq!(path.file_name().unwrap().to_str().unwrap(), format!("{at:06}.png"));
        number_in(&fs::read(path).unwrap()[16..], SMALL.0 as usize, 1, 3)
    });
    numbers.collect()
}

/// The parts of an unfinished video, in order.
fn parts_in(folder: &Path) -> Vec<PathBuf> {
    let mut parts: Vec<_> =
        fs::read_dir(folder).into_iter().flatten().flatten().map(|entry| entry.path()).collect();
    parts.retain(|path| path.extension().is_some_and(|end| end == "mp4"));
    parts.sort();
    parts
}

/// The last piece of every PNG, with its check value.
const PNG_END: &[u8] = b"IEND\xAE\x42\x60\x82";

/// How many frames are in the files of an unfinished video, as far as they are whole.
pub fn written_in(folder: &Path) -> u64 {
    let whole = |picture: &PathBuf| fs::read(picture).is_ok_and(|bytes| bytes.ends_with(PNG_END));
    let pictures = fs::read_dir(folder.join("pictures")).into_iter().flatten().flatten();
    let pictures = pictures.map(|entry| entry.path()).filter(whole).count() as u64;
    let parts = parts_in(folder).into_iter().map(|part| fs::read(part).unwrap_or_default());
    pictures + parts.map(|bytes| fragments(&bytes).last().map_or(0, |(_, frames)| *frames)).sum::<u64>()
}

/// Where a part made by the pretend ffmpeg could end, and how many frames it has up to there.
fn fragments(bytes: &[u8]) -> Vec<(usize, u64)> {
    let (mut at, mut frames, mut ends) = (0, 0, Vec::new());
    while let Some(head) = bytes.get(at..at + 8) {
        let size = u32::from_be_bytes(*head.first_chunk().unwrap()) as usize;
        if at + size > bytes.len() {
            break;
        }
        if &head[4..] == b"moof" {
            // The only list of the pretend ffmpeg: heads of `moof`, `mfhd`, `traf`, `tfhd`, `trun`.
            frames += u64::from(u32::from_be_bytes(*bytes[at + 60..].first_chunk().unwrap()));
        }
        at += size;
        if &head[4..] != b"moof" {
            ends.push((at, frames));
        }
    }
    ends
}

/// How many of the first frames an encoder has given out: a video comes in whole seconds.
pub fn given_out(format: &str, frames: u64) -> u64 {
    if format == "png_sequence" { frames } else { frames / 60 * 60 }
}

/// The samples of a WAV file.
pub fn read_wav(path: &Path) -> Vec<[i16; 2]> {
    let file = fs::read(path).unwrap();
    assert_eq!(&file[36..40], b"data");
    let sides: Vec<_> = file[44..].as_chunks::<2>().0.iter().map(|side| i16::from_le_bytes(*side)).collect();
    sides.as_chunks::<2>().0.to_vec()
}

/// The sound every video of this many frames at 60 per second must have.
pub fn whole_sound(frames: u64) -> Vec<[f32; 2]> {
    (0..frames * 800).map(sample).collect()
}

/// A copy of a folder as it is at this very moment, like the disk after a sudden end.
pub fn copy_folder(from: &Path, to: &Path) {
    fs::create_dir_all(to).unwrap();
    // A folder may be gone by the time its turn comes.
    for entry in fs::read_dir(from).into_iter().flatten().flatten() {
        let (path, target) = (entry.path(), to.join(entry.file_name()));
        if path.is_dir() {
            copy_folder(&path, &target);
        } else {
            // It may be gone or have a new name by now, and Windows keeps others away from the lock.
            let _ = fs::copy(&path, &target);
        }
    }
}

fn walk(mut bytes: &[u8], each: &mut impl FnMut(&[u8; 4], &[u8])) {
    while let Some((head, _)) = bytes.split_first_chunk::<8>() {
        let [a, b, c, d, kind @ ..] = *head;
        let size = u32::from_be_bytes([a, b, c, d]) as usize;
        let content = &bytes[8..size];
        if [b"moov", b"trak", b"mdia", b"minf", b"stbl"].contains(&&kind) {
            walk(content, each);
        } else {
            each(&kind, content);
        }
        bytes = &bytes[size..];
    }
}
