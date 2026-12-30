//! Taking in the frames of one video, in order, each with its sound.

use teseract_core::JobId;

use crate::{ExportOrder, LinkError, Ring, SoundFormat, SoundShape, ToGame};

/// How many samples (for each side) belong to `frame`, so that sound and picture never drift apart, whatever
/// the frame rate. Sample `floor(i * rate / fps + 0.5)` is the first one of frame `i`.
pub fn sound_samples(frame: u64, rate: u32, fps: f64) -> u64 {
    let first = |frame: u64| (frame as f64 * f64::from(rate) / fps + 0.5).floor() as u64;
    first(frame + 1) - first(frame)
}

impl SoundShape {
    /// The size of the body of `export_frame`.
    pub fn bytes(&self, frame: u64, fps: f64) -> u64 {
        let sample = match self.format {
            SoundFormat::S16le => 2,
            SoundFormat::F32le => 4,
        };
        sound_samples(frame, self.rate, fps) * u64::from(self.channels) * sample
    }
}

/// The core's end of one `export_begin`. It lives as long as the game draws: when the link breaks or the job
/// pauses for good, drop it and begin again from [`FrameIntake::next_frame`] with a new ring.
pub struct FrameIntake {
    order: ExportOrder,
    ring: Ring,
    next: u64,
}

impl FrameIntake {
    /// `order.ring` must be the [`Ring::info`] of `ring`.
    pub fn new(order: ExportOrder, ring: Ring) -> Result<Self, LinkError> {
        let info = ring.info();
        if order.ring != *info || (order.settings.width, order.settings.height) != (info.width, info.height) {
            return Err(LinkError::BadPicture("the order names another file or size".to_owned()));
        }
        Ok(Self { next: order.first_frame, order, ring })
    }

    /// An `export_frame` arrived with its sound. Copies the picture into `pixels` and returns the message that gives
    /// the slot back. `Ok(None)` for a late message about an older file: ignore it.
    ///
    /// Any error means that the game breaks the rules or the file is gone: the export has failed, but
    /// every frame before [`FrameIntake::next_frame`] is good.
    pub fn take(
        &mut self,
        (job_id, generation): (JobId, u64),
        slot: u32,
        frame: u64,
        sound: &[u8],
        pixels: &mut Vec<u8>,
    ) -> Result<Option<ToGame>, LinkError> {
        if (job_id, generation) != (self.order.job_id, self.ring.info().generation) {
            return Ok(None);
        }
        if frame != self.next || frame >= self.order.frames_total {
            return Err(LinkError::BadPicture(format!("frame {frame} came instead of {}", self.next)));
        }
        let expected = self.order.sound.map_or(0, |shape| shape.bytes(frame, self.order.settings.fps));
        if sound.len() as u64 != expected {
            return Err(LinkError::BadPicture(format!(
                "frame {frame} has {} bytes of sound instead of {expected}",
                sound.len()
            )));
        }
        self.ring.read(slot, frame, pixels)?;
        self.next += 1;
        Ok(Some(ToGame::ExportSlotFree { job_id, generation, slot }))
    }

    /// The frame that must come next, which is also how many frames of the video are there.
    pub const fn next_frame(&self) -> u64 {
        self.next
    }

    /// Every frame arrived.
    pub const fn is_complete(&self) -> bool {
        self.next >= self.order.frames_total
    }

    /// What was ordered.
    pub const fn order(&self) -> &ExportOrder {
        &self.order
    }
}
