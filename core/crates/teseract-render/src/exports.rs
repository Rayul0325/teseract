//! The list of export jobs, as the rest of the core sees it.

use std::collections::{HashMap, VecDeque};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc;
use std::sync::{Arc, Condvar, Mutex};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

use serde_json::Value;
use teseract_core::order::{Ordered, Rank};
use teseract_core::{
    Actor, BusyReason, ClientId, DrawnBy, Error, ExportJob, ExportSettings, ExportStartItem, ExportState,
    JobId, Language, PauseReason, RecordingId, Scene, SceneId, Timestamp,
};
use teseract_link::ToCore;
use teseract_store::{Store, TrashItem};

use crate::disk::{FreeSpace, Room, free_space};
use crate::fetch::{Build, Curl, Fetch};
use crate::ffmpeg::{Ffmpeg, usual_folders};
use crate::games::{Games, Watcher};
use crate::job::Record;
use crate::line::{FromGame, Job, State, no_job};
use crate::lock;
use crate::print::{Found, find};
use crate::shared::{Shared, check_shape, tell};
use crate::stop::Stop;

/// What does not come from the settings. [`Options::new`] has what the program needs; the tests change the rest.
pub struct Options {
    /// The folder for the shared pictures: [`teseract_link::LinkPlace::dir`].
    pub link_folder: PathBuf,
    /// The language of the computer, such as `ko-KR`, for errors.
    pub computer_language: Option<String>,
    /// Folders to look for an ffmpeg that the user has.
    pub search: Vec<PathBuf>,
    /// Try the graphics card before the processor.
    pub graphics_card: bool,
    /// The ffmpeg to download if there is none.
    pub build: Option<Build>,
    /// Downloads it.
    pub fetch: Box<dyn Fetch>,
    /// How much room a disk has.
    pub free_space: FreeSpace,
    /// Room that a video always leaves free, in bytes. Recordings and other programs need some.
    pub spare_room: u64,
    /// A game that sends no picture for this long or does not begin, or an encoder that does nothing, is given up.
    pub patience: Duration,
}

/// How long a video still has after its time is over: to end its ffmpeg and to look how far it is.
const THE_HARD_WAY: Duration = Duration::from_millis(300);

impl Options {
    /// For the real program.
    pub fn new(link_folder: impl Into<PathBuf>, computer_language: Option<String>) -> Self {
        Self {
            link_folder: link_folder.into(),
            computer_language,
            search: usual_folders(),
            graphics_card: true,
            build: Build::for_this_computer(),
            fetch: Box::new(Curl),
            free_space: free_space(),
            spare_room: 500 << 20,
            patience: Duration::from_secs(300),
        }
    }
}

/// All export jobs. Every method can be called from any thread and returns quickly, except where it says otherwise.
/// Dropping it ends all work as [`Exports::close`] does.
pub struct Exports {
    shared: Arc<Shared>,
    teller: Option<JoinHandle<()>>,
    /// Somebody could not wait any longer for the videos at work.
    given_up: AtomicBool,
}

/// Who wants a video, or wants one to go on.
#[derive(Debug, Clone)]
pub struct Asker {
    /// A person's videos are drawn by the user's game, all others by background games.
    pub who: Actor,
    /// The game in whose editor the person asked.
    pub game: Option<ClientId>,
}

impl From<&Actor> for Asker {
    fn from(who: &Actor) -> Self {
        Self { who: who.clone(), game: None }
    }
}

/// What the camera of a job is worked out from. It never changes.
#[derive(Debug, Clone, PartialEq)]
pub struct Snapshot {
    /// The scene as it was when the video was asked for. Its history is left out.
    pub scene: Scene,
    /// The moments of the frames.
    pub start: f64,
    /// Frames per second.
    pub fps: f64,
    /// How many.
    pub count: u64,
    /// The field of view without a track for it, as it was in the settings.
    pub default_fov: f64,
}

/// What [`Exports::delete`] did.
#[derive(Debug, Clone, PartialEq)]
pub struct Deleted {
    /// The files, in the trash. `None` if there were none.
    pub item: Option<TrashItem>,
    /// Files with the names of this job that were changed or belong to something else. They are still there.
    pub kept: Vec<PathBuf>,
}

/// The right to use one background game for preview pictures. The place is free again when this is dropped.
pub struct PreviewTurn {
    shared: Arc<Shared>,
}

impl Exports {
    /// Reads the jobs of the last core and goes on with those that wait. What was being made is now `failed` and can
    /// be resumed.
    ///
    /// `taken_back` are the scenes whose saved turn says that a person keeps them after taking them back, and since
    /// when. Jobs that wait for a scene that is not among them go on.
    pub fn open(
        store: Store,
        options: Options,
        games: Arc<dyn Games>,
        watcher: impl Watcher,
        taken_back: &[(SceneId, Timestamp)],
    ) -> Result<Self, Error> {
        let (notes, news) = mpsc::channel();
        let teller = thread::Builder::new()
            .name("export-news".to_owned())
            .spawn(move || tell(&watcher, &news))
            .map_err(Error::internal)?;
        let bin = Room {
            folder: store.folder().bin(),
            free: Arc::clone(&options.free_space),
            spare: options.spare_room,
        };
        let shared = Arc::new(Shared {
            ffmpeg: Ffmpeg {
                bin,
                search: options.search,
                graphics_card: options.graphics_card,
                build: options.build,
                fetch: options.fetch,
                known: Mutex::default(),
                joins: Mutex::default(),
                trying: Mutex::default(),
                getting: Mutex::default(),
            },
            store,
            games,
            link_folder: options.link_folder,
            free_space: options.free_space,
            spare_room: options.spare_room,
            patience: options.patience,
            rings: Mutex::default(),
            computer_language: options.computer_language,
            state: Ordered::new(
                Rank::Exports,
                State {
                    jobs: HashMap::new(),
                    next_line: 0,
                    taken: taken_back.iter().copied().collect(),
                    previews_waiting: VecDeque::new(),
                    next_preview: 0,
                    previews: 0,
                    main_places: 0,
                    worker_places: 0,
                    closing: false,
                },
            ),
            changed: Condvar::new(),
            notes: Mutex::new(Some(notes)),
            early: Stop::default(),
            tried_early: Mutex::default(),
            early_turn: Mutex::default(),
        });
        let exports = Self { shared, teller: Some(teller), given_up: AtomicBool::new(false) };
        exports.shared.load()?;
        exports.shared.pump();
        Ok(exports)
    }

    /// `export_start`: one job for each scene, or why there is none. One that is refused does not hold up the others.
    ///
    /// A person's videos are drawn by the user's game, all others by background games. `change` has settings for this time
    /// only, as in `export_start`, or is `null`. `load` reads a scene.
    pub fn start(
        &self,
        by: impl Into<Asker>,
        scenes: &[SceneId],
        change: &Value,
        load: impl Fn(SceneId) -> Result<Scene, Error>,
    ) -> Vec<ExportStartItem> {
        let by = by.into();
        let mut answers = Vec::with_capacity(scenes.len());
        for &scene_id in scenes {
            answers.push(match load(scene_id).and_then(|scene| self.shared.accept(&by, scene, change)) {
                Ok(job_id) => ExportStartItem::Started { scene_id, job_id },
                Err(error) => {
                    ExportStartItem::Refused { scene_id, error: error.body(self.shared.language()) }
                }
            });
        }
        self.shared.pump();
        answers
    }

    /// Finds out now what makes a video with these settings, so that the video does not have to wait for it. Returns when that is
    /// known, so give it a thread of its own. Does nothing if it is known already or was tried before, and never downloads
    /// anything. Whether it works does not matter here: the video tries what is still open, and says what is wrong.
    pub fn get_ready(&self, settings: &ExportSettings) {
        self.shared.get_ready(settings);
    }

    /// `export_pause`. The pictures made so far are kept, and the game is free for others. It goes on only when someone
    /// resumes it, also if a person had taken the scene back before.
    pub fn pause(&self, id: JobId) -> Result<ExportJob, Error> {
        self.shared.change(id, |job| {
            job.record.change(ExportState::Paused, Some(PauseReason::Requested))?;
            job.stop_run(Stop::pause);
            Ok(())
        })
    }

    /// `export_resume`: goes on with a paused or failed job, at the end of the line. An AI may not while a person keeps
    /// the scene (`taken_over`).
    ///
    /// If an AI resumes a video that the user's game was drawing, a background game draws the rest: no AI ever makes the
    /// user's game draw.
    ///
    /// If a person resumes one of the user's game in another game, that one draws the rest.
    pub fn resume(&self, id: JobId, by: impl Into<Asker>) -> Result<ExportJob, Error> {
        let Asker { who: by, game: asked_in } = by.into();
        let by = &by;
        let (drawn_by, recording) = {
            let state = self.shared.state();
            let job = state.jobs.get(&id).filter(|job| !job.forget).ok_or_else(|| no_job(id))?;
            state.check_taken(by, job.record.scene_id)?;
            let mut record = job.record.clone();
            check_shape(&record.settings)?;
            if matches!(record.state, ExportState::Queued | ExportState::Running) {
                return Ok(self.shared.view(&record));
            }
            record.change(ExportState::Queued, None)?;
            let drawn_by = if *by == Actor::Human { record.drawn_by } else { DrawnBy::Worker };
            (drawn_by, (!record.is_drawn()).then_some(record.recording_id))
        };
        if let Some(recording) = recording {
            self.shared.games.check(drawn_by, asked_in, recording)?;
        }
        let answer = self.shared.change_with(id, |state, id| {
            let scene = state.jobs.get(&id).map(|job| job.record.scene_id);
            scene.map_or(Ok(()), |scene| state.check_taken(by, scene))?;
            state.queue(id, drawn_by)?;
            if let Some(job) = state.jobs.get_mut(&id) {
                job.asked = Instant::now();
            }
            if *by == Actor::Human
                && let Some(job) = state.jobs.get_mut(&id)
            {
                job.record.let_on = Some(Timestamp::now());
                job.record.asked_in = asked_in;
            }
            Ok(())
        });
        self.shared.pump();
        answer
    }

    /// `export_cancel`: gives the job up and removes what was made of it.
    pub fn cancel(&self, id: JobId) -> Result<ExportJob, Error> {
        let answer = self.shared.change(id, |job| {
            job.record.change(ExportState::Cancelled, None)?;
            job.stop_run(Stop::drop_all);
            Ok(())
        });
        self.shared.pump();
        answer
    }

    /// `export_delete`: moves the finished video to the trash and takes the job off the list. A job that is not
    /// finished is cancelled. A file that is not surely the one this job made stays where it is.
    pub fn delete(&self, id: JobId) -> Result<Deleted, Error> {
        let shared = &self.shared;
        let find = |record: &Record| match record.state {
            ExportState::Done => {
                find(&record.output_paths(&shared.exports_folder()), &record.prints, record.frames_total)
            }
            _ => Found::default(),
        };
        // Looking at thousands of pictures takes a moment, in which the others must not wait.
        let mut before = shared.record(id)?;
        let mut found = find(&before);
        let mut state = loop {
            let state = shared.state();
            let now = state.jobs.get(&id).filter(|job| !job.forget).ok_or_else(|| no_job(id))?;
            if (now.record.state, &now.record.outputs) == (before.state, &before.outputs) {
                break state;
            }
            before = now.record.clone();
            drop(state);
            found = find(&before);
        };
        let job = state.jobs.get_mut(&id).ok_or_else(|| no_job(id))?;
        let mut item = None;
        if job.record.state != ExportState::Done {
            job.record.change(ExportState::Cancelled, None)?;
            job.stop_run(Stop::drop_all);
        } else if !found.ours.is_empty() {
            item = match shared.store.trash_export(&job.record.name, &found.ours) {
                Ok(item) => Some(item),
                Err(Error::NotFound { .. }) => None,
                Err(error) => return Err(error),
            };
        }
        job.forget = true;
        shared.write_down(&job.record);
        shared.tidy_away(&mut state, id);
        drop(state);
        shared.pump();
        Ok(Deleted { item, kept: found.others })
    }

    /// Exports got other names, because their folder was joined with another one: give this
    /// [`teseract_store::Moved::renamed`] after every [`Store::move_part`] of the exports. Until then the jobs name files
    /// that belong to others; those are safe, because no job deletes a file that it does not know again.
    pub fn files_renamed(&self, renamed: &[(PathBuf, PathBuf)]) {
        self.shared.rename_outputs(renamed);
    }

    /// A person took this scene back from an AI, or keeps it: [`teseract_timeline::ExportCue::Pause`]. The videos of this
    /// scene that AIs asked for stop, those that wait too.
    pub fn take_back(&self, scene: SceneId, since: Timestamp) {
        let mut state = self.shared.state();
        state.taken.insert(scene, since);
        for job in state.jobs.values_mut() {
            let theirs = matches!(job.record.requested_by, Actor::Ai(_)) && job.record.scene_id == scene;
            let active = matches!(job.record.state, ExportState::Queued | ExportState::Running);
            if theirs
                && active
                && job.record.change(ExportState::Paused, Some(PauseReason::TakenOver)).is_ok()
            {
                job.stop_run(Stop::pause);
                self.shared.say(job);
            }
        }
        drop(state);
        self.shared.pump();
    }

    /// The person let go of the scene: [`teseract_timeline::ExportCue::Resume`]. The videos that stopped because of them
    /// go on. Those that someone paused stay as they are.
    pub fn let_go(&self, scene: SceneId) {
        let mut state = self.shared.state();
        state.taken.remove(&scene);
        for id in state.waiting_for(|of| of == scene) {
            self.shared.queue_again(&mut state, id);
        }
        drop(state);
        self.shared.pump();
    }

    /// The scene was deleted: its unfinished videos are cancelled. Finished ones stay. If it comes back from the trash,
    /// nobody has it, so a person who took it back before keeps nobody from it any more.
    pub fn scene_deleted(&self, scene: SceneId) {
        self.cancel_all(|record| record.scene_id == scene);
        self.shared.state().taken.remove(&scene);
    }

    /// The recording was deleted, and all its scenes with it. `scenes` are those it had.
    pub fn recording_deleted(&self, recording: RecordingId, scenes: &[SceneId]) {
        self.cancel_all(|record| record.recording_id == recording);
        self.shared.state().taken.retain(|scene, _| !scenes.contains(scene));
    }

    fn cancel_all(&self, which: impl Fn(&Record) -> bool) {
        let ids: Vec<_> = {
            let state = self.shared.state();
            let hit = state.jobs.values().filter(|job| which(&job.record) && !job.record.is_over());
            hit.map(|job| job.record.id).collect()
        };
        for id in ids {
            // One that ended in this very moment is fine as it is.
            let _ = self.cancel(id);
        }
    }

    /// One job: `export_status`.
    pub fn job(&self, id: JobId) -> Result<ExportJob, Error> {
        self.job_in(id, None)
    }

    /// The same with its words in this language: whoever asks may have another one than the core.
    pub fn job_in(&self, id: JobId, language: Option<Language>) -> Result<ExportJob, Error> {
        let state = self.shared.state();
        let job = state.jobs.get(&id).filter(|job| !job.forget).ok_or_else(|| no_job(id))?;
        Ok(self.shared.view_in(&job.record, language))
    }

    /// All jobs, the latest first: `exports_list`. For `export_status` without a job, leave out those that are done or
    /// cancelled.
    pub fn jobs(&self) -> Vec<ExportJob> {
        self.jobs_in(None)
    }

    /// The same with their words in this language.
    pub fn jobs_in(&self, language: Option<Language>) -> Vec<ExportJob> {
        let state = self.shared.state();
        let mut all: Vec<_> = state.jobs.values().filter(|job| !job.forget).map(|job| &job.record).collect();
        all.sort_by_key(|record| std::cmp::Reverse((record.created_at, record.id)));
        all.into_iter().map(|record| self.shared.view_in(record, language)).collect()
    }

    /// The scene of a job, for its cameras. `not_found` once the video is finished.
    pub fn snapshot(&self, id: JobId) -> Result<Snapshot, Error> {
        let state = self.shared.state();
        let record = state.jobs.get(&id).map(|job| &job.record).ok_or_else(|| no_job(id))?;
        Ok(Snapshot {
            scene: record.scene.clone().ok_or_else(|| no_job(id))?,
            start: record.start,
            fps: record.settings.fps,
            count: record.frames_total,
            default_fov: record.default_fov,
        })
    }

    /// Whether anything is being made or waits to be made. While this is true, the core stays open.
    pub fn has_work(&self) -> bool {
        let state = self.shared.state();
        let busy = |job: &Job| job.run.is_some() || job.record.state == ExportState::Queued;
        state.previews > 0 || !state.previews_waiting.is_empty() || state.jobs.values().any(busy)
    }

    /// The videos for which there is too little memory now. They wait on the disk as well as in this core: the next one goes on
    /// with them.
    pub fn waiting_for_memory(&self) -> Vec<JobId> {
        self.shared.state().waiting_for_memory()
    }

    /// Waits for a place to draw preview pictures. A preview goes before every waiting video but never stops one that
    /// is being drawn. `client_busy` if none becomes free within `limit`. The time a game needs to start does not count:
    /// get it afterwards.
    pub fn preview_turn(&self, limit: Duration) -> Result<PreviewTurn, Error> {
        let shared = &self.shared;
        let until = Instant::now() + limit;
        shared.look_at_places();
        let mut state = shared.state();
        let ticket = state.next_preview;
        state.next_preview += 1;
        state.previews_waiting.push_back(ticket);
        loop {
            if state.previews_waiting.front() == Some(&ticket) && state.has_free_worker() {
                state.previews_waiting.pop_front();
                state.previews += 1;
                shared.changed.notify_all();
                return Ok(PreviewTurn { shared: Arc::clone(shared) });
            }
            let left = until.saturating_duration_since(Instant::now());
            if left.is_zero() || state.closing {
                state.previews_waiting.retain(|other| *other != ticket);
                shared.changed.notify_all();
                drop(state);
                shared.pump();
                return Err(Error::ClientBusy(BusyReason::WorkersBusy));
            }
            state = state.wait_at_most(&shared.changed, left);
        }
    }

    /// The answer of [`Games::places`] may have changed: a game came or went, or a setting.
    pub fn games_changed(&self) {
        self.shared.pump();
    }

    /// A game said something. Give every `export_frame` and `export_state` to this, in the order they came;
    /// everything else is ignored. Only the game that draws a job is listened to.
    pub fn message(&self, from: ClientId, message: &ToCore, body: Vec<u8>) {
        let (job_id, news) = match *message {
            ToCore::ExportFrame { job_id, generation, slot, frame, bottom_up, incomplete, land_from } => (
                job_id,
                FromGame::Frame { generation, slot, frame, bottom_up, incomplete, land_from, sound: body },
            ),
            ToCore::ExportState { job_id, generation, state, ref error, ref without, .. } => {
                (job_id, FromGame::State(generation, state, error.clone(), without.clone()))
            }
            _ => return,
        };
        let state = self.shared.state();
        let run = state.jobs.get(&job_id).and_then(|job| job.run.as_ref());
        if let Some(run) = run.filter(|run| run.game == Some(from)) {
            // The run may be over already.
            let _ = run.inbox.send(news);
        }
    }

    /// The link to a game ended.
    pub fn game_gone(&self, game: ClientId) {
        let state = self.shared.state();
        for run in state.jobs.values().filter_map(|job| job.run.as_ref()) {
            if run.game == Some(game) {
                let _ = run.inbox.send(FromGame::Gone);
            }
        }
        drop(state);
        self.shared.pump();
    }

    /// Ends all work so that nothing is lost, and waits for that: some seconds at most in the usual case. The next core
    /// finds the jobs that were being made as `failed`.
    pub fn close(mut self) {
        self.end();
    }

    /// Begins no video any more and pauses all of them. Waits for that, but not longer than until `until`: false if one was
    /// still at work then. Its ffmpeg is ended the hard way, and what is on the disk counts. [`Exports::close`] does not wait
    /// for it either.
    ///
    /// The games must still be heard meanwhile, see [`Exports::message`]: a video waits until its game lets go of it.
    pub fn stop(&self, until: Instant) -> bool {
        self.shared.early.drop_all();
        let mut state = self.shared.state();
        state.closing = true;
        for run in state.jobs.values().filter_map(|job| job.run.as_ref()) {
            run.stop.pause();
        }
        self.shared.changed.notify_all();
        let mut in_time = true;
        let mut until = until;
        while state.jobs.values().any(|job| job.run.is_some()) {
            if let Some(left) = until.checked_duration_since(Instant::now()) {
                state = state.wait_at_most(&self.shared.changed, left);
            } else if in_time {
                for run in state.jobs.values().filter_map(|job| job.run.as_ref()) {
                    run.stop.give_up();
                }
                in_time = false;
                until += THE_HARD_WAY;
            } else {
                self.given_up.store(true, Ordering::SeqCst);
                break;
            }
        }
        in_time
    }

    fn end(&mut self) {
        self.shared.early.drop_all();
        if !self.given_up.load(Ordering::SeqCst) {
            let mut state = self.shared.state();
            state.closing = true;
            state.jobs.values().filter_map(|job| job.run.as_ref()).for_each(|run| run.stop.pause());
            self.shared.changed.notify_all();
            while state.jobs.values().any(|job| job.run.is_some()) {
                state = state.wait(&self.shared.changed);
            }
        }
        *lock(&self.shared.notes) = None;
        if self.given_up.load(Ordering::SeqCst) {
            return;
        }
        if let Some(teller) =
            self.teller.take().filter(|teller| teller.thread().id() != thread::current().id())
        {
            let _ = teller.join();
        }
    }
}

impl Drop for Exports {
    fn drop(&mut self) {
        self.end();
    }
}

impl Drop for PreviewTurn {
    fn drop(&mut self) {
        self.shared.state().previews -= 1;
        self.shared.pump();
    }
}
