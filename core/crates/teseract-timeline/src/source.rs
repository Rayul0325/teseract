use std::sync::Arc;

use teseract_core::{EntitySnapshot, EntitySpan, Recorder, Uuid};

/// Read-only data of one recording that the camera calculation needs. The store implements it.
///
/// A recording of length `n` has the ticks 0 to `n - 1`, and the world stands still at `n`. An answer for tick
/// `n` is welcome but not needed: without one, the calculation uses tick `n - 1`.
pub trait SummarySource {
    /// `RecordingInfo::duration_ticks`.
    fn duration_ticks(&self) -> u64;
    /// The entity at this tick. `None` if it is not there.
    fn entity(&self, uuid: Uuid, tick: u64) -> Option<EntitySnapshot>;
    /// Every time the entity was around, in any order. More than one if it left and came back. Empty if it is
    /// nowhere in the recording.
    fn entity_spans(&self, uuid: Uuid) -> Vec<EntitySpan>;
    /// The eyes of the person who recorded.
    fn recorder(&self, tick: u64) -> Option<Recorder>;
    /// Time of day of the recorded world: `WorldSummary::time_of_day`.
    fn time_of_day(&self, tick: u64) -> Option<u32>;
}

macro_rules! pass_on {
    ($($type:ty),+) => {$(
        impl<T: SummarySource + ?Sized> SummarySource for $type {
            fn duration_ticks(&self) -> u64 {
                (**self).duration_ticks()
            }
            fn entity(&self, uuid: Uuid, tick: u64) -> Option<EntitySnapshot> {
                (**self).entity(uuid, tick)
            }
            fn entity_spans(&self, uuid: Uuid) -> Vec<EntitySpan> {
                (**self).entity_spans(uuid)
            }
            fn recorder(&self, tick: u64) -> Option<Recorder> {
                (**self).recorder(tick)
            }
            fn time_of_day(&self, tick: u64) -> Option<u32> {
                (**self).time_of_day(tick)
            }
        }
    )+};
}
pass_on!(&T, Arc<T>);
