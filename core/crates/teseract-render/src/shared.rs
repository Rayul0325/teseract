//! What the list of jobs does on its own: writing records down, beginning and ending runs, giving names to files.

use std::collections::HashSet;
use std::panic::{AssertUnwindSafe, catch_unwind};
use std::path::{Path, PathBuf};
use std::sync::mpsc::{self, Receiver, Sender};
use std::sync::{Arc, Condvar, Mutex};
use std::thread;
use std::time::{Duration, Instant};

use serde_json::Value;
use teseract_core::order::{Held, Ordered};
use teseract_core::{
    Actor, ClientId, DrawnBy, Error, ExportFormat, ExportJob, ExportSettings, ExportState, JobId, Language,
    PauseReason, Scene, Settings, Text, Timestamp,
};
use teseract_link::Graphics;
use teseract_store::{ExportKind, ExportPaths, Listing, Part, Store};
use teseract_timeline::{Frames, patch_export_settings};

use crate::disk::{FreeSpace, failed, rename};
use crate::encoder::{Shape, bitrate_for};
use crate::exports::Asker;
use crate::ffmpeg::{Broke, Ffmpeg, Need};
use crate::games::{Games, Watcher};
use crate::job::{NoLandYet, Record, Taking, VERSION, core_closed};
use crate::line::{Job, Phase, Run, State, no_job};
use crate::lock;
use crate::parts::{PICTURES, Parts, VIDEO, WAV};
use crate::print::{self, Print};
use crate::run::{self, Outcome};
use crate::sound::{SAMPLE_BYTES, SOUND};
use crate::stop::Stop;

/// How often a job that is drawn is reported.
const TELL_EVERY: Duration = Duration::from_millis(250);

/// Names of things that a game could not show. A scene has no more.
const MOST_NAMES: usize = 600;

/// News for the watcher.
pub(crate) enum Note {
    Job(Box<ExportJob>),
    Removed(JobId),
    Getting(u64, u64),
    Log(String),
}

pub(crate) struct Shared {
    pub(crate) store: Store,
    pub(crate) games: Arc<dyn Games>,
    pub(crate) ffmpeg: Ffmpeg,
    pub(crate) link_folder: PathBuf,
    pub(crate) free_space: FreeSpace,
    pub(crate) spare_room: u64,
    pub(crate) patience: Duration,
    /// Picture files in use. Held while one is made or old ones are cleared away.
    pub(crate) rings: Mutex<Vec<PathBuf>>,
    pub(crate) computer_language: Option<String>,
    pub(crate) state: Ordered<State>,
    pub(crate) changed: Condvar,
    pub(crate) notes: Mutex<Option<Sender<Note>>>,
    /// Ends the trials that no video waits for.
    pub(crate) early: Stop,
    /// What was tried before a video was asked for, with the ffmpeg from the settings then. Once is enough, whatever came of it.
    pub(crate) tried_early: Mutex<HashSet<(Option<PathBuf>, Shape, bool)>>,
    /// They use one folder, so there is one at a time.
    pub(crate) early_turn: Mutex<()>,
}

/// Passes the news on, one after the other.
pub(crate) fn tell(watcher: &impl Watcher, news: &Receiver<Note>) {
    for note in news {
        match note {
            Note::Job(job) => watcher.job_changed(&job),
            Note::Removed(id) => watcher.job_removed(id),
            Note::Getting(done, total) => watcher.getting_ffmpeg(done, total),
            Note::Log(line) => watcher.log(&line),
        }
    }
}

impl Shared {
    pub(crate) fn state(&self) -> Held<'_, State> {
        self.state.lock()
    }

    pub(crate) fn settings(&self) -> Settings {
        // A setting that cannot be read has its default. The store tells the user.
        self.store.settings().map(|loaded| loaded.settings).unwrap_or_default()
    }

    pub(crate) fn language(&self) -> Language {
        self.settings().language.resolve(self.computer_language.as_deref())
    }

    pub(crate) fn exports_folder(&self) -> PathBuf {
        self.store.place(Part::Exports)
    }

    pub(crate) fn view(&self, record: &Record) -> ExportJob {
        self.view_in(record, None)
    }

    /// In this language, or in that of the core.
    pub(crate) fn view_in(&self, record: &Record, language: Option<Language>) -> ExportJob {
        record.view(&self.exports_folder(), || language.unwrap_or_else(|| self.language()))
    }

    pub(crate) fn note(&self, note: Note) {
        if let Some(notes) = &*lock(&self.notes) {
            let _ = notes.send(note);
        }
    }

    pub(crate) fn log(&self, line: impl Into<String>) {
        self.note(Note::Log(line.into()));
    }

    pub(crate) fn getting_ffmpeg(&self, done: u64, total: u64) {
        self.note(Note::Getting(done, total));
    }

    /// Writes a job down and tells about it. A disk that is full must not stop the rest: the state in memory counts, and
    /// what is on the disk is at worst older.
    pub(crate) fn say(&self, job: &mut Job) {
        self.write_down(&job.record);
        job.told = Instant::now();
        self.note(Note::Job(Box::new(self.view(&job.record))));
    }

    pub(crate) fn write_down(&self, record: &Record) {
        if let Err(error) = self.store.save_job(record.id, record) {
            self.log(format!("the job {} could not be saved: {error}", record.id));
        }
    }

    /// Everything about a job, as it is now.
    pub(crate) fn record(&self, id: JobId) -> Result<Record, Error> {
        let state = self.state();
        state.jobs.get(&id).filter(|job| !job.forget).map(|job| job.record.clone()).ok_or_else(|| no_job(id))
    }

    pub(crate) fn change(
        &self,
        id: JobId,
        change: impl FnOnce(&mut Job) -> Result<(), Error>,
    ) -> Result<ExportJob, Error> {
        let answer =
            self.change_with(id, |state, id| state.jobs.get_mut(&id).map_or_else(|| Err(no_job(id)), change));
        self.changed.notify_all();
        answer
    }

    pub(crate) fn change_with(
        &self,
        id: JobId,
        change: impl FnOnce(&mut State, JobId) -> Result<(), Error>,
    ) -> Result<ExportJob, Error> {
        let mut state = self.state();
        let before = state.jobs.get(&id).filter(|job| !job.forget).ok_or_else(|| no_job(id))?.record.clone();
        change(&mut state, id)?;
        if let Some(job) = state.jobs.get_mut(&id).filter(|job| job.record != before) {
            self.say(job);
        }
        self.tidy_away(&mut state, id);
        state.jobs.get(&id).map(|job| self.view(&job.record)).ok_or_else(|| no_job(id))
    }

    pub(crate) fn queue_again(&self, state: &mut State, id: JobId) {
        let Some(drawn_by) = state.jobs.get(&id).map(|job| job.record.drawn_by) else { return };
        if state.queue(id, drawn_by).is_ok()
            && let Some(job) = state.jobs.get_mut(&id)
        {
            self.say(job);
        }
    }

    /// Removes the files of a job that is over, once nobody writes to them, and the job itself if it was deleted.
    pub(crate) fn tidy_away(&self, state: &mut State, id: JobId) {
        let Some(job) = state.jobs.get_mut(&id).filter(|job| job.run.is_none()) else { return };
        if job.record.is_over() {
            self.clear(&mut job.record);
        }
        if job.forget {
            if let Err(error) = self.store.remove_job(id) {
                self.log(format!("the job {id} could not be removed: {error}"));
            }
            state.jobs.remove(&id);
            self.note(Note::Removed(id));
        }
    }

    pub(crate) fn clear(&self, record: &mut Record) {
        let mut result = self.store.remove_unfinished_export(record.id);
        if record.state == ExportState::Cancelled && !record.outputs.is_empty() {
            let discarded = self.give_back(&record.outputs);
            if discarded.is_ok() {
                record.outputs.clear();
                record.scene = None;
                self.write_down(record);
            }
            result = result.and(discarded);
        }
        if let Err(error) = result {
            // Tried again when the core starts.
            self.log(format!("what is left of the job {} could not be removed: {error}", record.id));
        }
    }

    // Beginning

    pub(crate) fn load(&self) -> Result<(), Error> {
        let found = self.store.jobs::<Record>().unwrap_or_else(|problem| {
            let problems = vec![problem];
            Listing { problems, ..Listing::default() }
        });
        for problem in found.problems {
            self.log(format!("a job could not be read: {problem}"));
        }
        let mut state = self.state();
        for mut record in found.items {
            if record.format_version > VERSION {
                self.log(format!("the job {} was saved by a newer Teseract", record.id));
                continue;
            }
            let before = record.clone();
            if !self.give_back_taking(&mut record) {
                continue;
            }
            // Whatever is wrong with one job must not keep the core from starting.
            if let Err(error) = self.wake(&mut record, state.taken.get(&before.scene_id).copied()) {
                self.log(format!("the job {}: {error}", record.id));
            }
            if record.is_over() {
                self.clear(&mut record);
            }
            if record != before {
                self.write_down(&record);
            }
            state.next_line = state.next_line.max(record.line + 1);
            state.jobs.insert(record.id, Job::new(record, Instant::now()));
        }
        let taken: HashSet<_> = state.taken.keys().copied().collect();
        for id in state.waiting_for(|scene| !taken.contains(&scene)) {
            self.queue_again(&mut state, id);
        }
        Ok(())
    }

    /// Puts a job right that an earlier core left. `taken` says since when a person keeps its scene.
    fn wake(&self, record: &mut Record, taken: Option<Timestamp>) -> Result<(), Error> {
        let naming = record.naming;
        if naming && self.give_names(record).is_ok() {
            record.naming = false;
            record.scene = None;
            return record.change(ExportState::Done, None);
        }
        record.naming = false;
        let active = matches!(record.state, ExportState::Queued | ExportState::Running);
        if active && let Err(error) = check_shape(&record.settings) {
            record.change(ExportState::Running, None)?;
            return record.fail(&error);
        }
        let died = std::mem::take(&mut record.at_work) && active;
        if died {
            record.deaths += 1;
        }
        if record.working && !record.is_over() {
            // Counts what is really there. If the disk is not connected, the next run does it, and the job still has to
            // end in an honest state.
            match self.parts(record).and_then(|parts| parts.tidy(!naming)) {
                Ok(progress) => {
                    record.frames_done = progress.frames;
                    record.working = false;
                }
                Err(error) => self.log(format!("the job {}: {error}", record.id)),
            }
        }
        // The person took the scene back, and the core died before the job was paused.
        let theirs = matches!(record.requested_by, Actor::Ai(_));
        let is_taken = taken.is_some_and(|since| record.let_on.is_none_or(|at| at < since));
        if active && theirs && is_taken {
            return record.change(ExportState::Paused, Some(PauseReason::TakenOver));
        }
        // It may be this job that kills the core. Then it waits until someone wants it again.
        if died && record.state == ExportState::Queued && record.deaths >= MOST_DEATHS {
            record.change(ExportState::Running, None)?;
        }
        if record.state == ExportState::Running {
            record.fail(&core_closed())?;
        }
        Ok(())
    }

    /// Removes what was made for a name while the core died, before the job was written down with it. False if the job was
    /// never accepted: then nobody knows of it.
    fn give_back_taking(&self, record: &mut Record) -> bool {
        let Some(taking) = record.taking.take() else { return true };
        let ours: Vec<_> = taking.names.into_iter().filter(|name| !record.outputs.contains(name)).collect();
        let exports = self.exports_folder();
        // An empty file of that name, made in that very moment.
        let is_new = |name: &PathBuf| {
            let made = std::fs::symlink_metadata(exports.join(name)).and_then(|data| data.modified());
            made.is_ok_and(|made| {
                let (made, at) = (Timestamp::from(made).unix_millis(), taking.at.unix_millis());
                (at.saturating_sub(2_000)..at + 60_000).contains(&made)
            })
        };
        let ours: Vec<_> = ours.into_iter().filter(is_new).collect();
        if let Err(error) = self.give_back(&ours) {
            self.log(format!("an empty file is left in the exports: {error}"));
        }
        if !record.outputs.is_empty() || record.is_over() {
            return true;
        }
        if let Err(error) = self.store.remove_job(record.id) {
            self.log(format!("the job {} could not be removed: {error}", record.id));
        }
        false
    }

    /// Where the parts of a job are. Makes the folders.
    pub(crate) fn parts(&self, record: &Record) -> Result<Parts, Error> {
        let folder = self.store.unfinished_export(record.id)?;
        Ok(Parts {
            pictures: record.is_pictures().then(|| folder.join(PICTURES)),
            folder,
            fps: record.settings.fps,
            sound: record.settings.audio,
            total: record.frames_total,
        })
    }

    /// The settings with everything that they leave open.
    fn whole(&self, settings: ExportSettings) -> ExportSettings {
        let usual = || bitrate_for(&settings, self.settings().advanced.bitrate_mbps_at_1080p60);
        let bitrate = settings.bitrate_mbps.unwrap_or_else(usual);
        ExportSettings { bitrate_mbps: Some(bitrate), ..settings }
    }

    pub(crate) fn get_ready(&self, settings: &ExportSettings) {
        let settings = self.whole(*settings);
        let Some(shape) = check_shape(&settings).ok().and_then(|()| Shape::new(&settings, 40.0)) else {
            return;
        };
        let setting = self.settings().ffmpeg_path;
        if !self.ffmpeg.has_untried(setting.as_deref(), &shape)
            || !lock(&self.tried_early).insert((setting.clone(), shape, settings.audio))
        {
            return;
        }
        let _turn = lock(&self.early_turn);
        let begun = Instant::now();
        let need = Need {
            shape,
            sound: settings.audio,
            folder: &self.ffmpeg.bin.folder,
            broken: &[],
            just_broken: &[],
            download: false,
            last_resort: false,
        };
        let log = |line: &str| self.log(line);
        let found = self.ffmpeg.choose(setting.as_deref(), &need, &self.early, &|_, _| {}, &log);
        let what = found.map_or_else(|_| "nothing yet".to_owned(), |tool| tool.encoder.name.to_owned());
        self.log(format!("ready for a video with {what} after {} ms", begun.elapsed().as_millis()));
    }

    pub(crate) fn accept(&self, asker: &Asker, scene: Scene, change: &Value) -> Result<JobId, Error> {
        let asked = Instant::now();
        let Asker { who: by, game: asked_in } = asker;
        self.state().check_taken(by, scene.id)?;
        let mut settings = patch_export_settings(&scene.export_settings, change)?;
        settings.check()?;
        let advanced = self.settings().advanced;
        settings = self.whole(settings);
        let frames = Frames::new(&scene, settings.fps)?;
        check_shape(&settings)?;
        let drawn_by = if *by == Actor::Human { DrawnBy::Main } else { DrawnBy::Worker };
        self.games.check(drawn_by, *asked_in, scene.recording_id)?;

        let mut record = Record {
            format_version: VERSION,
            id: JobId::random(),
            scene_id: scene.id,
            recording_id: scene.recording_id,
            name: scene.name.clone(),
            requested_by: by.clone(),
            asked_in: *asked_in,
            drawn_by,
            state: ExportState::Queued,
            pause_reason: None,
            frames_done: 0,
            frames_total: frames.count,
            error: None,
            created_at: Timestamp::now(),
            line: 0,
            settings,
            start: frames.start,
            default_fov: advanced.default_fov,
            scene: Some(Scene { history: Vec::new(), ..scene }),
            outputs: Vec::new(),
            prints: Vec::new(),
            working: false,
            naming: false,
            broken: Vec::new(),
            let_on: None,
            taking: None,
            at_work: false,
            deaths: 0,
            drawn_with: Vec::new(),
            broke: 0,
            missing_from: None,
            no_land_yet: None,
            without: Vec::new(),
            waits_for: None,
        };
        // A user who deletes the empty file of a waiting job makes its name free. It still belongs to that job.
        let names = loop {
            let names = self.take_names(&mut record)?;
            if !self.state().is_promised(&record.outputs) {
                break names;
            }
        };
        record.taking = None;
        let mut state = self.state();
        record.line = state.next_line;
        // Someone may have taken the scene back while this was put together.
        let ready = state.check_taken(by, record.scene_id);
        if let Err(error) = ready.and_then(|()| self.store.save_job(record.id, &record)) {
            let _ = names.discard(&[]);
            let _ = self.store.remove_job(record.id);
            return Err(error);
        }
        state.next_line += 1;
        let id = record.id;
        self.note(Note::Job(Box::new(self.view(&record))));
        state.jobs.insert(id, Job::new(record, asked));
        self.log(format!("the job {id}: accepted after {} ms", asked.elapsed().as_millis()));
        Ok(id)
    }

    /// Takes new names for everything a job makes, and puts them into the record. The record on the disk knows of them
    /// before they are made; clear [`Record::taking`] and write it down again when they are in use.
    fn take_names(&self, record: &mut Record) -> Result<ExportPaths, Error> {
        let kinds: &[ExportKind<'_>] = match record.settings.format {
            ExportFormat::Mp4H264 | ExportFormat::Mp4H265 => &[ExportKind::File("mp4")],
            ExportFormat::PngSequence if record.settings.audio => {
                &[ExportKind::Folder, ExportKind::File("wav")]
            }
            ExportFormat::PngSequence => &[ExportKind::Folder],
        };
        let before = record.outputs.clone();
        let names = self.take(record, kinds);
        match names {
            Ok((names, outputs)) => {
                record.outputs = outputs;
                Ok(names)
            }
            Err(error) => {
                record.taking = None;
                if before.is_empty() {
                    let _ = self.store.remove_job(record.id);
                }
                Err(error)
            }
        }
    }

    fn take(
        &self,
        record: &mut Record,
        kinds: &[ExportKind<'_>],
    ) -> Result<(ExportPaths, Vec<PathBuf>), Error> {
        let exports = self.exports_folder();
        let below = |paths: &[PathBuf]| {
            let each = paths.iter().map(|path| path.strip_prefix(&exports).map(Path::to_path_buf));
            each.collect::<Result<Vec<_>, _>>().map_err(Error::internal)
        };
        let name = record.name.clone();
        let names = self.store.reserve_export(&name, kinds, |paths| {
            record.taking = Some(Taking { names: below(paths)?, at: Timestamp::now() });
            self.store.save_job(record.id, record)
        })?;
        let outputs = below(names.paths())?;
        Ok((names, outputs))
    }

    // The line

    pub(crate) fn look_at_places(&self) {
        // Not while holding the lock: the answer may need a lock of the other side.
        let (main, worker) = (self.games.places(DrawnBy::Main), self.games.places(DrawnBy::Worker));
        let mut state = self.state();
        (state.main_places, state.worker_places) = (main, worker);
    }

    /// Begins every job that can begin. Called after everything that may have made room.
    pub(crate) fn pump(self: &Arc<Self>) {
        self.look_at_places();
        let mut state = self.state();
        while !state.closing
            && let Some(id) = state.next_job()
            && let Some(job) = state.jobs.get_mut(&id)
        {
            let sudden = std::mem::replace(&mut job.record.working, true);
            job.record.at_work = true;
            // One that needs a game stays `queued` until it has one.
            if job.record.is_drawn()
                && let Err(error) = job.record.change(ExportState::Running, None)
            {
                self.log(error.to_string());
                break;
            }
            let (inbox, news) = mpsc::channel();
            let stop = Arc::new(Stop::default());
            let phase = if job.record.is_drawn() { Phase::Finishing } else { Phase::Preparing };
            job.run = Some(Run { stop: Arc::clone(&stop), phase, inbox, game: None });
            let record = job.record.clone();
            if record.is_drawn() {
                self.say(job);
            } else {
                self.write_down(&job.record);
            }
            let shared = Arc::clone(self);
            let begun = thread::Builder::new().name("export".to_owned()).spawn(move || {
                let work = AssertUnwindSafe(|| run::run(&shared, record, sudden, &stop, &news));
                let outcome = catch_unwind(work)
                    .unwrap_or_else(|_| Outcome::Failed(Error::internal("an export panicked")));
                shared.settle(id, outcome);
                shared.pump();
            });
            if let Err(error) = begun
                && let Some(job) = state.jobs.get_mut(&id)
            {
                job.run = None;
                job.record.working = sudden;
                job.record.at_work = false;
                let begun = job.record.change(ExportState::Running, None);
                let _ = begun.and_then(|()| job.record.fail(&Error::internal(error)));
                self.say(job);
            }
        }
        self.changed.notify_all();
    }

    /// Waits until a background game may be used, behind all waiting previews. False if the job should stop.
    pub(crate) fn wait_for_place(&self, id: JobId, stop: &Stop) -> bool {
        self.look_at_places();
        let mut state = self.state();
        // From here until it has a game, the job only waits.
        if let Some(job) = state.jobs.get_mut(&id) {
            job.record.at_work = false;
            self.write_down(&job.record);
        }
        loop {
            if stop.asked() {
                return false;
            }
            let free = |state: &State, who| match who {
                DrawnBy::Main => true,
                DrawnBy::Worker => state.previews_waiting.is_empty() && state.has_free_worker(),
            };
            let who = state.jobs.get(&id).map(|job| job.record.drawn_by);
            if who.is_some_and(|who| free(&state, who)) {
                self.set_phase(&mut state, id, Phase::Drawing);
                return true;
            }
            state = state.wait_at_most(&self.changed, Duration::from_millis(200));
        }
    }

    pub(crate) fn set_phase(&self, state: &mut State, id: JobId, phase: Phase) {
        if let Some(run) = state.jobs.get_mut(&id).and_then(|job| job.run.as_mut()) {
            run.phase = phase;
            run.game = None;
        }
        self.changed.notify_all();
    }

    // What a run says

    /// Why the job still has no game, if there is more to say than that others are first. Meanwhile it needs no place in the
    /// line.
    pub(crate) fn waits_for(self: &Arc<Self>, id: JobId, why: Option<&Error>) {
        let mut state = self.state();
        let Some(job) = state.jobs.get_mut(&id) else { return };
        if job.record.state != ExportState::Queued || job.record.waits_for.as_ref() == why {
            return;
        }
        let had = std::mem::replace(&mut job.record.waits_for, why.cloned()).is_some();
        // Not written down: the next core finds out by itself.
        self.note(Note::Job(Box::new(self.view(&job.record))));
        if had != why.is_some() {
            self.set_phase(&mut state, id, if why.is_some() { Phase::Short } else { Phase::Drawing });
            drop(state);
            self.pump();
        }
    }

    /// The job has a game and begins. False if someone stopped it in the last moment.
    pub(crate) fn has_game(&self, id: JobId) -> bool {
        let mut state = self.state();
        let Some(job) = state.jobs.get_mut(&id) else { return false };
        let stopped = job.run.as_ref().is_none_or(|run| run.stop.asked());
        if stopped || job.record.change(ExportState::Running, None).is_err() {
            return false;
        }
        job.record.at_work = true;
        if let Some(run) = job.run.as_mut() {
            run.phase = Phase::Drawing;
        }
        self.say(job);
        true
    }

    /// How the next frames should be drawn, so that they look like those that are there.
    pub(crate) fn look(&self, id: JobId) -> Option<Graphics> {
        self.state().jobs.get(&id).and_then(|job| job.record.look())
    }

    /// The next frames are drawn like this. `frames` are there already. Gives how those were drawn.
    pub(crate) fn draws_with(&self, id: JobId, graphics: Option<Graphics>, frames: u64) -> Vec<Graphics> {
        let mut state = self.state();
        let Some(job) = state.jobs.get_mut(&id) else { return Vec::new() };
        let before = (job.record.drawn_with.clone(), job.record.broke);
        if frames == 0 {
            job.record.drawn_with.clear();
            job.record.broke = 0;
            job.record.without.clear();
        }
        // Those pictures are drawn anew.
        job.record.missing_from = job.record.missing_from.filter(|from| *from < frames);
        job.record.no_land_yet = job.record.no_land_yet.filter(|gap| gap.frame < frames);
        if let Some(graphics) = graphics.filter(|graphics| !job.record.drawn_with.contains(graphics)) {
            job.record.drawn_with.push(graphics);
        }
        if (&job.record.drawn_with, job.record.broke) != (&before.0, before.1) {
            self.say(job);
        }
        if frames == 0 { Vec::new() } else { before.0 }
    }

    /// Not a single frame came of it, so the video looks as before.
    pub(crate) fn drew_nothing(&self, id: JobId, before: Vec<Graphics>) {
        if let Some(job) = self.state().jobs.get_mut(&id).filter(|job| job.record.drawn_with != before) {
            job.record.drawn_with = before;
            self.say(job);
        }
    }

    /// Not all land is on this picture.
    pub(crate) fn land_is_missing(&self, id: JobId, frame: u64) {
        if let Some(job) = self.state().jobs.get_mut(&id).filter(|job| job.record.missing_from.is_none()) {
            job.record.missing_from = Some(frame);
            self.say(job);
        }
    }

    /// The recording does not have all land for this picture. Only the first of them is told.
    pub(crate) fn land_comes_later(&self, id: JobId, gap: NoLandYet) {
        if let Some(job) = self.state().jobs.get_mut(&id).filter(|job| job.record.no_land_yet.is_none()) {
            job.record.no_land_yet = Some(gap);
            self.say(job);
        }
    }

    /// The game that draws it says that it cannot show these parts of the scene.
    pub(crate) fn cannot_show(&self, id: JobId, without: Vec<String>) {
        let mut state = self.state();
        let Some(job) = state.jobs.get_mut(&id) else { return };
        let new: Vec<_> = without.into_iter().filter(|name| !job.record.without.contains(name)).collect();
        let left = MOST_NAMES.saturating_sub(job.record.without.len());
        if !new.is_empty() && left > 0 {
            job.record.without.extend(new.into_iter().take(left));
            self.say(job);
        }
    }

    /// The game broke while it drew.
    pub(crate) fn game_broke(&self, id: JobId) {
        if let Some(job) = self.state().jobs.get_mut(&id) {
            job.record.broke = job.record.broke.saturating_add(1);
        }
    }

    /// From now on, messages of this game about this job count.
    pub(crate) fn listen_to(&self, id: JobId, game: ClientId) {
        if let Some(run) = self.state().jobs.get_mut(&id).and_then(|job| job.run.as_mut()) {
            run.game = Some(game);
        }
    }

    /// The game was let go before it drew anything, because it is not clear yet what makes the video. The job still waits
    /// where it was, so no other one begins in its place.
    pub(crate) fn still_prepares(&self, id: JobId) {
        let mut state = self.state();
        self.set_phase(&mut state, id, Phase::Preparing);
        if let Some(job) = state.jobs.get_mut(&id) {
            job.record.at_work = false;
            self.write_down(&job.record);
        }
    }

    /// The game is free again; the rest of the work needs none.
    pub(crate) fn game_not_needed(self: &Arc<Self>, id: JobId) {
        self.set_phase(&mut self.state(), id, Phase::Finishing);
        self.pump();
    }

    pub(crate) fn frames_done(&self, id: JobId, frames: u64) {
        if let Some(job) = self.state().jobs.get_mut(&id) {
            job.record.frames_done = frames;
            if job.told.elapsed() >= TELL_EVERY && job.record.state == ExportState::Running {
                job.told = Instant::now();
                self.note(Note::Job(Box::new(self.view(&job.record))));
            }
        }
    }

    pub(crate) fn something_broke(&self, id: JobId, what: Broke) {
        if let Some(job) = self.state().jobs.get_mut(&id)
            && !job.record.broken.contains(&what)
        {
            job.record.broken.push(what);
        }
    }

    /// A run ended. The state may have changed while it was winding down; then only the files matter.
    pub(crate) fn settle(&self, id: JobId, outcome: Outcome) {
        let settles = Instant::now();
        let mut state = self.state();
        let closing = state.closing;
        let Some(job) = state.jobs.get_mut(&id) else { return };
        let stopped = job.run.take().is_none_or(|run| run.stop.asked());
        let record = &mut job.record;
        // After an error in our own work or of the disk, only what is surely saved counts.
        record.working = matches!(outcome, Outcome::Failed(Error::Internal { .. } | Error::DiskFull { .. }));
        record.at_work = false;
        record.deaths = 0;
        // It failed before it had a game, unless it was stopped and `queued` is already about the next run.
        if matches!(outcome, Outcome::Failed(_)) && record.state == ExportState::Queued && !stopped {
            let _ = record.change(ExportState::Running, None);
        }
        let running = record.state == ExportState::Running;
        let result = match outcome {
            Outcome::Finished { prints, names: _names } if running => match self.publish(record, prints) {
                Ok(()) => record.change(ExportState::Done, None).map(|()| record.scene = None),
                Err(error) => record.fail(&error),
            },
            // Stays `running` on the disk, which the next core turns into `failed`.
            Outcome::Stopped if running && closing => Ok(()),
            Outcome::Stopped if running => record.fail(&Error::internal("an export stopped by itself")),
            Outcome::Failed(error) if running => {
                self.log(format!("the job {id} failed: {error}"));
                record.fail(&error)
            }
            Outcome::Failed(error) => {
                self.log(format!("the job {id} had a problem while it stopped: {error}"));
                Ok(())
            }
            Outcome::Finished { .. } | Outcome::Stopped => Ok(()),
        };
        if let Err(error) = result {
            self.log(format!("the job {id}: {error}"));
        }
        if job.record.state == ExportState::Done {
            self.log(format!(
                "the job {id}: done {} ms after it was asked for, the last {} for its name",
                job.asked.elapsed().as_millis(),
                settles.elapsed().as_millis()
            ));
        }
        self.say(job);
        self.tidy_away(&mut state, id);
        self.changed.notify_all();
    }

    /// Gives the finished files their names. Something empty with that name has been waiting for each. If there is
    /// something else by now, all get new names: nothing is ever overwritten.
    fn publish(&self, record: &mut Record, prints: Vec<Print>) -> Result<(), Error> {
        let exports = self.exports_folder();
        if !record.output_paths(&exports).iter().all(|path| is_reserved(path)) {
            let old = record.outputs.clone();
            let _names = self.take_names(record)?;
            self.give_back(&old)?;
        }
        record.taking = None;
        record.prints = prints;
        record.naming = true;
        self.write_down(record);
        let named = self.give_names(record);
        record.naming = false;
        named
    }

    /// Does what is left of giving names. Fine if some have theirs already. If the user has saved something under a name
    /// since, that file gets another one.
    fn give_names(&self, record: &mut Record) -> Result<(), Error> {
        let folder = self.store.unfinished_export(record.id)?;
        let exports = self.exports_folder();
        let files = if record.is_pictures() { &[PICTURES, WAV][..] } else { &[VIDEO] };
        for (at, file) in files.iter().take(record.outputs.len()).enumerate() {
            let file = folder.join(file);
            let name = record.outputs.get(at).map(|name| exports.join(name)).unwrap_or_default();
            if !file.exists() {
                let print = record.prints.get(at).cloned().into_iter().collect::<Vec<_>>();
                if print::find(&[name], &print, record.frames_total).ours.is_empty() {
                    return Err(Error::internal(format!("{} is missing", file.display())));
                }
                continue;
            }
            let mut name = name;
            if std::fs::symlink_metadata(&name).is_ok() && !is_reserved(&name) {
                let kind = match *files.get(at).unwrap_or(&VIDEO) {
                    PICTURES => ExportKind::Folder,
                    WAV => ExportKind::File("wav"),
                    _ => ExportKind::File("mp4"),
                };
                let (_names, new) = self.take(record, &[kind])?;
                if let (Some(new), Some(old)) = (new.into_iter().next(), record.outputs.get_mut(at)) {
                    name = exports.join(&new);
                    *old = new;
                }
                record.taking = None;
                self.write_down(record);
            }
            if file.is_dir() && name.is_dir() {
                // Works only if it is empty. Windows does not put a folder in the place of another.
                std::fs::remove_dir(&name).map_err(failed(&name))?;
            }
            rename(&file, &name).map_err(failed(&name))?;
        }
        Ok(())
    }

    /// Removes the empty files and folders that kept names free.
    fn give_back(&self, outputs: &[PathBuf]) -> Result<(), Error> {
        let exports = self.exports_folder();
        let mut paths: Vec<_> = outputs.iter().map(|path| exports.join(path)).collect();
        paths.retain(|path| is_reserved(path));
        self.store.continue_export(paths)?.discard(&[])
    }

    /// Files got other names. All at once, because one may have the old name of another now.
    pub(crate) fn rename_outputs(&self, renamed: &[(PathBuf, PathBuf)]) {
        let new_name = |path: &PathBuf| {
            let found = renamed.iter().find(|(before, _)| before.file_name() == Some(path.as_os_str()));
            found.and_then(|(_, after)| after.file_name()).map(PathBuf::from)
        };
        for job in self.state().jobs.values_mut() {
            let outputs: Vec<_> = job
                .record
                .outputs
                .iter()
                .map(|path| new_name(path).unwrap_or_else(|| path.clone()))
                .collect();
            if outputs != job.record.outputs {
                job.record.outputs = outputs;
                self.say(job);
            }
        }
    }
}

/// Whether this is an empty file or folder, as the store makes it to keep a name free.
fn is_reserved(path: &Path) -> bool {
    std::fs::symlink_metadata(path).is_ok_and(|data| match data.is_dir() {
        true => std::fs::read_dir(path).is_ok_and(|mut inside| inside.next().is_none()),
        false => data.is_file() && data.len() == 0,
    })
}

/// After dying this often with a job at work, the core does not begin it by itself any more.
const MOST_DEATHS: u32 = 3;
/// The longest side of a picture, in pixels. Encoders end here, too.
const LONGEST_SIDE: u32 = 16_384;

/// Refuses what no game and no encoder can do, so that it is known at once and not after the game has started.
pub(crate) fn check_shape(settings: &ExportSettings) -> Result<(), Error> {
    settings.check()?;
    // The sound of a frame comes in one message.
    let sound = f64::from(SOUND.rate) / settings.fps * SAMPLE_BYTES as f64;
    let too_slow = settings.audio && sound >= teseract_link::MAX_BODY as f64;
    if too_slow || Shape::new(settings, 1.0).is_none() {
        return Err(Error::invalid(
            Text::new(
                format!("1초에 {}장인 영상은 만들 수 없어요.", settings.fps),
                format!("A video with {} frames per second cannot be made.", settings.fps),
            ),
            Text::new("fps에는 24, 30, 60 같은 수를 넣어 주세요.", "Set fps to a number like 24, 30 or 60."),
        ));
    }
    // The pictures of a game go through one file of at most 2 GB with three places.
    let (width, height) = (settings.width, settings.height);
    // With sides below the limit, none of these numbers can become too large.
    let bytes = || (u64::from(width) * u64::from(height) * 4 + 8192) * u64::from(teseract_link::SLOTS);
    if width.max(height) > LONGEST_SIDE || bytes() > i32::MAX as u64 {
        return Err(Error::invalid(
            Text::new(
                format!("영상이 너무 커요({}x{}).", settings.width, settings.height),
                format!("The video is too large ({}x{}).", settings.width, settings.height),
            ),
            Text::new(
                "8K(7680x4320)나 그보다 작은 크기로 정해 주세요.",
                "Choose 8K (7680x4320) or a smaller size.",
            ),
        ));
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use teseract_core::RecordingId;
    use teseract_store::DataFolder;

    use super::*;
    use crate::job::tests::record;
    use crate::{Exports, Options};

    struct NoGames;

    impl Games for NoGames {
        fn places(&self, _: DrawnBy) -> usize {
            0
        }

        fn check(&self, _: DrawnBy, _: Option<ClientId>, _: RecordingId) -> Result<(), Error> {
            Ok(())
        }

        fn get(
            &self,
            _: DrawnBy,
            _: &Actor,
            _: Option<ClientId>,
            _: RecordingId,
            _: Option<Graphics>,
            _: &crate::InLine<'_>,
        ) -> Result<Box<dyn crate::DrawingGame>, Error> {
            Err(Error::NoClient)
        }
    }

    struct Nobody;

    impl Watcher for Nobody {
        fn job_changed(&self, _: &ExportJob) {}
    }

    /// The core dies while the finished file gets its name: before, or after.
    #[test]
    fn a_video_that_got_its_name_is_done() {
        for named in [false, true] {
            let dir = tempfile::tempdir().unwrap();
            let folder = DataFolder::at(dir.path());
            let store = Store::open(folder.lock().unwrap().unwrap()).unwrap();
            let names = store.new_export_files("shot", &["mp4"]).unwrap();
            if named {
                std::fs::write(&names.paths()[0], "video").unwrap();
            }
            drop(names);
            let video = dir.path().join("video");
            std::fs::write(&video, "video").unwrap();
            let prints = vec![Print::of_file(&video).unwrap()];
            let job = Record {
                naming: true,
                working: true,
                frames_done: 9,
                prints,
                ..record(ExportState::Running)
            };
            store.save_job(job.id, &job).unwrap();
            let options = Options::new(dir.path(), None);
            let exports = Exports::open(store, options, Arc::new(NoGames), Nobody, &[]).unwrap();
            let job = exports.job(job.id).unwrap();
            assert_eq!(job.state, if named { ExportState::Done } else { ExportState::Failed });
            assert_eq!(job.output_paths.len(), usize::from(named));
            // Closing and opening again changes nothing.
            exports.close();
            let store = Store::open(folder.lock().unwrap().unwrap()).unwrap();
            let options = Options::new(dir.path(), None);
            let exports = Exports::open(store, options, Arc::new(NoGames), Nobody, &[]).unwrap();
            assert_eq!(exports.job(job.id).unwrap(), job);
        }
    }

    #[test]
    fn a_record_of_a_newer_teseract_is_left_alone() {
        let dir = tempfile::tempdir().unwrap();
        let store = Store::open(DataFolder::at(dir.path()).lock().unwrap().unwrap()).unwrap();
        let newer = Record { format_version: VERSION + 1, ..record(ExportState::Running) };
        store.save_job(newer.id, &newer).unwrap();
        let options = Options::new(dir.path(), None);
        let exports = Exports::open(store.clone(), options, Arc::new(NoGames), Nobody, &[]).unwrap();
        assert!(exports.jobs().is_empty());
        exports.close();
        assert_eq!(store.jobs::<Record>().unwrap().items, [newer]);
    }

    /// A folder with one saved job, as a dead core leaves it.
    fn left_behind(job: &Record) -> (tempfile::TempDir, Store) {
        let dir = tempfile::tempdir().unwrap();
        let store = Store::open(DataFolder::at(dir.path()).lock().unwrap().unwrap()).unwrap();
        store.save_job(job.id, job).unwrap();
        (dir, store)
    }

    fn open(dir: &Path, store: &Store, taken_back: &[(teseract_core::SceneId, Timestamp)]) -> Exports {
        let options = Options { search: Vec::new(), build: None, ..Options::new(dir, None) };
        Exports::open(store.clone(), options, Arc::new(OneGame), Nobody, taken_back).unwrap()
    }

    /// There is a place for a background game, but no game comes.
    struct OneGame;

    impl Games for OneGame {
        fn places(&self, _: DrawnBy) -> usize {
            1
        }

        fn check(&self, _: DrawnBy, _: Option<ClientId>, _: RecordingId) -> Result<(), Error> {
            Ok(())
        }

        fn get(
            &self,
            _: DrawnBy,
            _: &Actor,
            _: Option<ClientId>,
            _: RecordingId,
            _: Option<Graphics>,
            _: &crate::InLine<'_>,
        ) -> Result<Box<dyn crate::DrawingGame>, Error> {
            Err(Error::NoClient)
        }
    }

    /// The size once wrapped around to 0 and later killed the core, at every start again.
    #[test]
    fn a_job_that_cannot_be_made_does_not_stop_the_core() {
        for (width, height) in [(1 << 31, 1 << 31), (u32::MAX - 1, 2), (1 << 20, 2), (3, 2), (0, 0)] {
            let settings = ExportSettings { width, height, ..ExportSettings::default() };
            assert!(settings.check().and_then(|()| check_shape(&settings)).is_err(), "{width}x{height}");
        }
        // The sound of one such frame would not fit into a message.
        let slow = ExportSettings { fps: 0.001, ..ExportSettings::default() };
        assert!(check_shape(&slow).is_err());
        assert!(check_shape(&ExportSettings { audio: false, ..slow }).is_ok());
        let mut job = Record { frames_done: 0, ..record(ExportState::Queued) };
        job.settings.width = 1 << 31;
        job.settings.height = 1 << 31;
        let (dir, store) = left_behind(&job);
        let exports = open(dir.path(), &store, &[]);
        let view = exports.job(job.id).unwrap();
        assert_eq!(view.state, ExportState::Failed);
        assert_eq!(view.error.unwrap().error, teseract_core::ErrorCode::InvalidArgument);
        assert!(exports.resume(job.id, &Actor::Human).is_err());
        exports.cancel(job.id).unwrap();
    }

    /// The turn was saved as taken back, but the core died before the job was.
    #[test]
    fn a_take_back_counts_even_if_the_core_died_in_between() {
        let since = Timestamp::now();
        for state in [ExportState::Queued, ExportState::Running] {
            let job = Record {
                requested_by: "ai:claude".parse().unwrap(),
                drawn_by: DrawnBy::Worker,
                ..record(state)
            };
            let (dir, store) = left_behind(&job);
            let exports = open(dir.path(), &store, &[(job.scene_id, since)]);
            let view = exports.job(job.id).unwrap();
            assert_eq!((view.state, view.pause_reason), (ExportState::Paused, Some(PauseReason::TakenOver)));
            // The person lets this one go on, and that counts after the next start too.
            exports.resume(job.id, &Actor::Human).unwrap();
            exports.close();
            assert_ne!(
                open(dir.path(), &store, &[(job.scene_id, since)]).job(job.id).unwrap().state,
                ExportState::Paused
            );
        }
        // A video of the person has nothing to do with it.
        let mine = record(ExportState::Queued);
        let (dir, store) = left_behind(&mine);
        assert_ne!(
            open(dir.path(), &store, &[(mine.scene_id, since)]).job(mine.id).unwrap().state,
            ExportState::Paused
        );
    }

    /// The core died before the finished video got its name, and then the user saved a file under that name.
    #[test]
    fn a_file_the_user_saved_meanwhile_is_not_overwritten() {
        for mine in [true, false] {
            let job = Record { naming: true, working: true, frames_done: 9, ..record(ExportState::Running) };
            let (dir, store) = left_behind(&job);
            std::fs::write(store.unfinished_export(job.id).unwrap().join(VIDEO), "video").unwrap();
            let name = store.place(Part::Exports).join("shot.mp4");
            std::fs::write(&name, if mine { "mine" } else { "" }).unwrap();
            let exports = open(dir.path(), &store, &[]);
            let view = exports.job(job.id).unwrap();
            assert_eq!(view.state, ExportState::Done);
            assert_eq!(std::fs::read(&view.output_paths[0]).unwrap(), b"video");
            assert_eq!(
                std::fs::read(&name).unwrap(),
                if mine { b"mine".to_vec() } else { b"video".to_vec() }
            );
        }
    }

    /// The core died while it took a name for a new job, or a new name for a finished one.
    #[test]
    fn empty_files_of_nobody_are_removed_and_no_others() {
        let new = "shot-7.mp4";
        let taking = |at| Some(Taking { names: vec![new.into()], at });
        let now = Timestamp::now();
        let long_ago = Timestamp::from(std::time::UNIX_EPOCH + Duration::from_secs(1_000_000));
        // Whether the job was accepted, when the name was taken, what is in the file, whether the file stays.
        for (accepted, at, inside, stays) in [
            (false, now, "", false),
            (true, now, "", false),
            (false, now, "mine", true),
            (false, long_ago, "", true),
        ] {
            let mut job = Record { taking: taking(at), ..record(ExportState::Paused) };
            if !accepted {
                job.outputs.clear();
            }
            let (dir, store) = left_behind(&job);
            let file = store.place(Part::Exports).join(new);
            std::fs::write(&file, inside).unwrap();
            let exports = open(dir.path(), &store, &[]);
            assert_eq!(exports.job(job.id).is_ok(), accepted);
            assert_eq!(file.exists(), stays, "{accepted} {inside:?}");
            assert_eq!(store.jobs::<Record>().unwrap().items.len(), usize::from(accepted));
        }
    }

    /// Nobody knows what is wrong with such a job, but beginning it again at every start would never end.
    #[test]
    fn a_job_that_keeps_killing_the_core_waits_for_someone() {
        let mut job = Record { working: true, at_work: true, ..record(ExportState::Queued) };
        job.drawn_by = DrawnBy::Main;
        let (dir, store) = left_behind(&job);
        for death in 1..=MOST_DEATHS {
            let options = Options { search: Vec::new(), build: None, ..Options::new(dir.path(), None) };
            let exports = Exports::open(store.clone(), options, Arc::new(NoGames), Nobody, &[]).unwrap();
            let state = exports.job(job.id).unwrap().state;
            assert_eq!(state == ExportState::Failed, death == MOST_DEATHS, "{death}");
            exports.close();
            // It was at work again when the core died.
            let mut saved = store.jobs::<Record>().unwrap().items.remove(0);
            assert_eq!(saved.deaths, death);
            (saved.working, saved.at_work) = (true, true);
            store.save_job(job.id, &saved).unwrap();
        }
    }

    /// The core died while it drew, and the disk with the exports is not there any more.
    #[test]
    fn a_job_ends_in_an_honest_state_without_its_disk() {
        let since = Timestamp::now();
        let theirs = |state| Record {
            requested_by: "ai:claude".parse().unwrap(),
            drawn_by: DrawnBy::Worker,
            working: true,
            ..record(state)
        };
        for (job, taken, expected) in [
            (Record { working: true, ..record(ExportState::Running) }, false, ExportState::Failed),
            (theirs(ExportState::Running), true, ExportState::Paused),
            (theirs(ExportState::Queued), true, ExportState::Paused),
        ] {
            let (dir, store) = left_behind(&job);
            let disk = tempfile::tempdir().unwrap();
            let place = disk.path().join("exports");
            store.move_part(Part::Exports, Some(&place), |_, _| ()).unwrap();
            std::fs::rename(&place, disk.path().join("unplugged")).unwrap();
            let options = Options { search: Vec::new(), build: None, ..Options::new(dir.path(), None) };
            let taken: Vec<_> = taken.then_some((job.scene_id, since)).into_iter().collect();
            let exports = Exports::open(store, options, Arc::new(NoGames), Nobody, &taken).unwrap();
            assert_eq!(exports.job(job.id).unwrap().state, expected);
            assert!(!exports.has_work());
        }
    }

    /// Three crashes long ago say nothing about a job that someone wants again and that only waits in the line.
    #[test]
    fn a_job_that_only_waits_is_not_blamed_for_a_crash() {
        let job = Record { deaths: MOST_DEATHS, drawn_by: DrawnBy::Main, ..record(ExportState::Failed) };
        let (dir, store) = left_behind(&job);
        for _ in 0..5 {
            let options = Options { search: Vec::new(), build: None, ..Options::new(dir.path(), None) };
            let exports = Exports::open(store.clone(), options, Arc::new(NoGames), Nobody, &[]).unwrap();
            exports.resume(job.id, &Actor::Human).unwrap();
            assert_eq!(exports.job(job.id).unwrap().state, ExportState::Queued);
            exports.close();
            let options = Options { search: Vec::new(), build: None, ..Options::new(dir.path(), None) };
            let exports = Exports::open(store.clone(), options, Arc::new(NoGames), Nobody, &[]).unwrap();
            assert_eq!(exports.job(job.id).unwrap().state, ExportState::Queued, "after a restart");
            exports.close();
        }
    }
}
