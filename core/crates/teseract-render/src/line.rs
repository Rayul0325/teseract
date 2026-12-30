//! The rules of the line: which job is next, who may use a game, and what a scene that was taken back stops. Nothing here
//! waits, reads files or starts anything.

use std::collections::{HashMap, HashSet, VecDeque};
use std::path::PathBuf;
use std::sync::Arc;
use std::sync::mpsc::Sender;
use std::time::Instant;

use teseract_core::{
    Actor, ClientId, DrawnBy, Error, ExportState, Item, JobId, PauseReason, RecordingId, SceneId, Timestamp,
};
use teseract_link::{ExportGameState, GameFault};

use crate::job::Record;
use crate::stop::Stop;

/// What a game said about its job.
pub(crate) enum FromGame {
    Frame {
        generation: u64,
        slot: u32,
        frame: u64,
        bottom_up: bool,
        incomplete: bool,
        land_from: Option<u64>,
        sound: Vec<u8>,
    },
    /// About the order with this generation. The last is what the game cannot show of the scene.
    State(u64, ExportGameState, Option<GameFault>, Vec<String>),
    Gone,
}

/// What a run is busy with. Only while it draws does it need a game.
#[derive(Clone, Copy, PartialEq, Eq)]
pub(crate) enum Phase {
    /// Looking for ffmpeg, or waiting behind a preview. The job is still `queued`.
    Preparing,
    /// Waiting until there is memory for its game. The job is still `queued`, and others that need less go first.
    Short,
    Drawing,
    Finishing,
}

pub(crate) struct Run {
    pub(crate) stop: Arc<Stop>,
    pub(crate) phase: Phase,
    pub(crate) inbox: Sender<FromGame>,
    pub(crate) game: Option<ClientId>,
}

pub(crate) struct Job {
    pub(crate) record: Record,
    /// A thread works on it. It may still be winding down after the state has changed.
    pub(crate) run: Option<Run>,
    pub(crate) told: Instant,
    /// Since when somebody waits for it, or since when this core has it.
    pub(crate) asked: Instant,
    /// Leaves the list as soon as the run has ended.
    pub(crate) forget: bool,
}

pub(crate) struct State {
    pub(crate) jobs: HashMap<JobId, Job>,
    pub(crate) next_line: u64,
    /// Scenes that a person took back from an AI and still has.
    pub(crate) taken: HashMap<SceneId, Timestamp>,
    pub(crate) previews_waiting: VecDeque<u64>,
    pub(crate) next_preview: u64,
    pub(crate) previews: usize,
    pub(crate) main_places: usize,
    pub(crate) worker_places: usize,
    pub(crate) closing: bool,
}

pub(crate) fn no_job(id: JobId) -> Error {
    Error::NotFound { what: Item::ExportJob, id: id.to_string() }
}

impl Job {
    pub(crate) fn new(record: Record, asked: Instant) -> Self {
        Self { record, run: None, told: Instant::now(), asked, forget: false }
    }

    pub(crate) fn stop_run(&self, how: fn(&Stop)) {
        if let Some(run) = &self.run {
            how(&run.stop);
        }
    }
}

impl State {
    /// An AI may not begin or go on while a person keeps the scene.
    pub(crate) fn check_taken(&self, by: &Actor, scene: SceneId) -> Result<(), Error> {
        match (by, self.taken.get(&scene)) {
            (Actor::Ai(_), Some(since)) => Err(Error::TakenOver { since: *since }),
            _ => Ok(()),
        }
    }

    /// Jobs that wait until a person lets go of their scene.
    pub(crate) fn waiting_for(&self, which: impl Fn(SceneId) -> bool) -> Vec<JobId> {
        let waits = |record: &Record| record.pause_reason.is_some_and(PauseReason::resumes_on_release);
        let mut all: Vec<_> =
            self.jobs.values().map(|job| &job.record).filter(|r| waits(r) && which(r.scene_id)).collect();
        all.sort_by_key(|record| record.line);
        all.into_iter().map(|record| record.id).collect()
    }

    pub(crate) fn queue(&mut self, id: JobId, drawn_by: DrawnBy) -> Result<(), Error> {
        let line = self.next_line;
        let job = self.jobs.get_mut(&id).ok_or_else(|| no_job(id))?;
        if matches!(job.record.state, ExportState::Queued | ExportState::Running) {
            return Ok(());
        }
        job.record.change(ExportState::Queued, None)?;
        job.record.drawn_by = drawn_by;
        job.record.line = line;
        job.record.deaths = 0;
        self.next_line += 1;
        Ok(())
    }

    pub(crate) fn is_promised(&self, outputs: &[PathBuf]) -> bool {
        let unfinished = self.jobs.values().map(|job| &job.record).filter(|record| !record.is_over());
        unfinished.flat_map(|record| &record.outputs).any(|path| outputs.contains(path))
    }

    pub(crate) fn runs(&self, who: DrawnBy, phases: &[Phase]) -> usize {
        let counts = |job: &&Job| {
            job.record.drawn_by == who && job.run.as_ref().is_some_and(|run| phases.contains(&run.phase))
        };
        self.jobs.values().filter(counts).count()
    }

    pub(crate) fn has_free_worker(&self) -> bool {
        self.previews + self.runs(DrawnBy::Worker, &[Phase::Drawing]) < self.worker_places
    }

    /// The recordings for which no background game can start until there is more memory.
    fn short_recordings(&self) -> HashSet<RecordingId> {
        let is_short = |job: &&Job| job.run.as_ref().is_some_and(|run| run.phase == Phase::Short);
        self.jobs.values().filter(is_short).map(|job| job.record.recording_id).collect()
    }

    fn is_among(short: &HashSet<RecordingId>, record: &Record) -> bool {
        record.drawn_by == DrawnBy::Worker && short.contains(&record.recording_id)
    }

    /// The jobs that wait for memory, and those behind them that will need as much.
    pub(crate) fn waiting_for_memory(&self) -> Vec<JobId> {
        let short = self.short_recordings();
        let waits = |job: &&Job| {
            let record = &job.record;
            let is_waiting = job.run.as_ref().is_none_or(|run| run.phase == Phase::Short);
            record.state == ExportState::Queued && is_waiting && Self::is_among(&short, record)
        };
        self.jobs.values().filter(waits).map(|job| job.record.id).collect()
    }

    /// The job that can begin now and has waited longest.
    pub(crate) fn next_job(&self) -> Option<JobId> {
        let busy = [Phase::Preparing, Phase::Drawing];
        let main = self.runs(DrawnBy::Main, &busy) < self.main_places;
        let worker = self.previews_waiting.is_empty()
            && self.has_free_worker()
            && self.runs(DrawnBy::Worker, &busy) < self.worker_places;
        let can_begin = |record: &&Record| {
            record.is_drawn()
                || match record.drawn_by {
                    DrawnBy::Main => main,
                    DrawnBy::Worker => worker,
                }
        };
        // A job whose last run is still winding down has to wait for it.
        let waiting = self.jobs.values().filter(|job| job.run.is_none()).map(|job| &job.record);
        let waiting = waiting.filter(|record| record.state == ExportState::Queued);
        // What is too wide once is too wide twice.
        let short = self.short_recordings();
        let waiting = waiting.filter(|record| record.is_drawn() || !Self::is_among(&short, record));
        waiting.filter(can_begin).min_by_key(|record| record.line).map(|record| record.id)
    }
}
