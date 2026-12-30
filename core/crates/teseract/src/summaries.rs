//! Scene summaries that are open, so that dragging a keyframe does not open the same file sixty times a second.

use std::collections::HashMap;
use std::sync::Arc;
use std::time::{Duration, Instant};

use teseract_core::order::{Held, Ordered, Rank};
use teseract_core::{EntitySnapshot, EntitySpan, Error, Recorder, RecordingId, RecordingState, Uuid};
use teseract_store::{Store, SummaryReader};
use teseract_timeline::SummarySource;

/// A summary nobody asked for leaves the memory after this time.
const KEEP: Duration = Duration::from_secs(30);
/// More are never kept.
const MOST: usize = 4;

/// The summary as the camera calculation wants it. What cannot be read counts as not there: the calculation then uses
/// the last place it knows, and says so in its warnings.
pub(crate) struct Summary(SummaryReader);

impl std::ops::Deref for Summary {
    type Target = SummaryReader;

    fn deref(&self) -> &SummaryReader {
        &self.0
    }
}

impl SummarySource for Summary {
    fn duration_ticks(&self) -> u64 {
        self.0.duration_ticks()
    }

    fn entity(&self, uuid: Uuid, tick: u64) -> Option<EntitySnapshot> {
        self.0.entity(uuid, tick).ok().flatten()
    }

    fn entity_spans(&self, uuid: Uuid) -> Vec<EntitySpan> {
        self.0.entity_spans(uuid)
    }

    fn recorder(&self, tick: u64) -> Option<Recorder> {
        self.0.recorder(tick).ok().flatten()
    }

    fn time_of_day(&self, tick: u64) -> Option<u32> {
        self.0.time_of_day(tick).ok().flatten()
    }
}

pub(crate) struct Summaries {
    store: Store,
    open: Ordered<HashMap<RecordingId, (Arc<Summary>, Instant)>>,
}

impl Summaries {
    pub(crate) fn new(store: Store) -> Self {
        Self { store, open: Ordered::new(Rank::Summaries, HashMap::new()) }
    }

    fn open(&self) -> Held<'_, HashMap<RecordingId, (Arc<Summary>, Instant)>> {
        self.open.lock()
    }

    pub(crate) fn get(&self, recording: RecordingId) -> Result<Arc<Summary>, Error> {
        if let Some((summary, used)) = self.open().get_mut(&recording) {
            *used = Instant::now();
            return Ok(Arc::clone(summary));
        }
        let state = self.store.recording(recording)?.state;
        let summary = Arc::new(Summary(self.store.read_summary(recording)?));
        // One that still grows is opened anew each time.
        if !matches!(state, RecordingState::Recording | RecordingState::Paused) {
            let mut open = self.open();
            if open.len() >= MOST
                && let Some(oldest) = open.iter().min_by_key(|(_, (_, used))| *used).map(|(id, _)| *id)
            {
                open.remove(&oldest);
            }
            open.insert(recording, (Arc::clone(&summary), Instant::now()));
        }
        Ok(summary)
    }

    /// Closes the files of one recording, before it goes to the trash.
    pub(crate) fn forget(&self, recording: RecordingId) {
        self.open().remove(&recording);
    }

    pub(crate) fn clear(&self) {
        self.open().clear();
    }

    pub(crate) fn tidy(&self) {
        self.open().retain(|_, (_, used)| used.elapsed() < KEEP);
    }
}
