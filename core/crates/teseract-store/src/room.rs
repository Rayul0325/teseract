//! How much memory a file may ask for. Anybody can have made it, and a few hundred bytes can unpack to any amount. So whoever
//! keeps something out of a file, or answers with it, takes room for it first. Real recordings stay far below.

const MB: usize = 1 << 20;

/// One block of the summary, unpacked. A tick with as many entities and changed blocks as a game sends takes 240 MB.
pub(crate) const BLOCK_ROOM: usize = if cfg!(test) { 16 * MB } else { 256 * MB };
/// One answer, together with what is kept only to find it. Such as a million changed blocks.
pub(crate) const ANSWER_ROOM: usize = if cfg!(test) { 16 * MB } else { 256 * MB };
/// Everything a recording names, and who was there when. Such as three million entities.
pub(crate) const NAMES_ROOM: usize = if cfg!(test) { 16 * MB } else { 1024 * MB };
/// With so much of that a summary ends, and the recording goes on without. What was handed over by then still fits.
pub(crate) const ENOUGH_NAMES: usize = if cfg!(test) { 10 * MB } else { 640 * MB };
/// What is unpacked for one answer, one block after the other. That takes time, not memory: a few seconds. An hour with 150
/// entities has about 40 MB.
pub(crate) const UNPACK_ROOM: usize = if cfg!(test) { 64 * MB } else { 4096 * MB };
/// So many steps of work for one answer, where the same things are looked at again and again. One step is one entity at one tick
/// in [`crate::SummaryReader::entities_near`], and every stretch, block and tick count a few more: 150 entities for about 37
/// hours, or 1000 for 6, in blocks of 5 seconds. A second or two.
pub(crate) const STEPS: usize = if cfg!(test) { 5_000_000 } else { 500_000_000 };
/// As many steps count for looking something up, such as where the recorder was at one tick: a month of ticks.
pub(crate) const LOOK: usize = 10;

/// So many bytes, or steps, may still be taken.
#[derive(Debug, Clone, Copy)]
pub(crate) struct Room(usize);

impl Room {
    pub(crate) const fn new(bytes: usize) -> Self {
        Self(bytes)
    }

    pub(crate) const fn left(self) -> usize {
        self.0
    }

    /// Takes so many bytes. `None` if there are not enough.
    pub(crate) fn take(&mut self, bytes: usize) -> Option<()> {
        self.0 = self.0.checked_sub(bytes)?;
        Some(())
    }

    /// Takes the bytes of so many things of one kind.
    pub(crate) fn take_all<T>(&mut self, count: usize) -> Option<()> {
        self.take(count.checked_mul(size_of::<T>())?)
    }
}
