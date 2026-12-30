//! Pictures: one file that the core and a game both see, with a few places for one picture each.
//!
//! The core makes the file and deletes it. The game maps it into memory and writes a picture into a free slot, then
//! says so on the link. The core copies it out and gives the slot back. Only one side uses a slot at a time.

use std::collections::VecDeque;
use std::fs::{self, File};
use std::io::Write;
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};
use teseract_core::Uuid;

use crate::LinkError;
use crate::sys::SharedFile;

/// Three slots are enough: one being written, one on the way, one being read.
pub const SLOTS: u32 = 3;
const MAGIC: &[u8; 8] = b"TSRFRAME";
/// Slots begin at multiples of this, the size of a memory page.
const PAGE: u64 = 4096;
/// Before the pixels of each slot: generation, frame, width, height, then unused.
const SLOT_HEAD: u64 = 64;
/// What Java can map in one piece.
const LARGEST_FILE: u64 = i32::MAX as u64;

/// The size of the pictures.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct RingShape {
    /// Pixels.
    pub width: u32,
    /// Pixels.
    pub height: u32,
    /// Usually [`SLOTS`].
    pub slots: u32,
}

/// Where everything lies in the file. Sent to the game, so that it has nothing to work out.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct RingInfo {
    /// The file.
    pub path: PathBuf,
    /// Different for every file, so that a late message about an old one is noticed.
    pub generation: u64,
    /// Pixels.
    pub width: u32,
    /// Pixels.
    pub height: u32,
    /// Number of slots.
    pub slots: u32,
    /// Where slot 0 begins.
    pub first_slot: u64,
    /// From the beginning of one slot to the next.
    pub slot_step: u64,
    /// From the beginning of a slot to its pixels: 4 bytes each, red, green, blue, and one to ignore.
    pub pixels_at: u64,
    /// The whole file.
    pub file_size: u64,
}

impl RingInfo {
    /// Bytes of one picture.
    pub const fn picture_bytes(&self) -> usize {
        self.width as usize * self.height as usize * 4
    }

    fn slot_start(&self, slot: u32) -> Result<u64, LinkError> {
        if slot >= self.slots {
            return Err(LinkError::BadPicture(format!("there is no slot {slot}")));
        }
        Ok(self.first_slot + u64::from(slot) * self.slot_step)
    }

    /// Whether the numbers fit together. A game checks this before it writes.
    fn check(&self) -> Result<(), LinkError> {
        let slot = self.pixels_at.checked_add(self.picture_bytes() as u64);
        let end = u64::from(self.slots)
            .checked_mul(self.slot_step)
            .and_then(|slots| slots.checked_add(self.first_slot));
        let fits = self.pixels_at >= 24
            && slot.is_some_and(|slot| slot <= self.slot_step)
            && end.is_some_and(|end| end <= self.file_size);
        if fits { Ok(()) } else { Err(LinkError::BadPicture("the sizes do not fit together".to_owned())) }
    }
}

/// The core's end. Deletes the file when dropped.
pub struct Ring {
    info: RingInfo,
    file: Option<SharedFile>,
}

impl Ring {
    /// Makes a file for pictures of this size in `dir`, the [`crate::LinkPlace::dir`]. A file never changes its size:
    /// for another size, make another one.
    ///
    /// The whole file is written once, so a full disk is noticed here and not while the game draws.
    pub fn create(dir: &Path, shape: RingShape) -> Result<Self, LinkError> {
        let bad = || LinkError::BadPicture(format!("no pictures of {}x{}", shape.width, shape.height));
        let picture = u64::from(shape.width)
            .checked_mul(u64::from(shape.height))
            .and_then(|pixels| pixels.checked_mul(4))
            .filter(|bytes| (1..LARGEST_FILE).contains(bytes))
            .ok_or_else(bad)?;
        let slot_step = (SLOT_HEAD + picture).next_multiple_of(PAGE);
        let file_size = PAGE + slot_step * u64::from(shape.slots);
        if shape.slots == 0 || file_size > LARGEST_FILE {
            return Err(bad());
        }
        let id = Uuid::new_v4();
        let info = RingInfo {
            path: dir.join(format!("{}.frames", id.simple())),
            // 53 bits, so that every JSON reader keeps all of it.
            generation: (id.as_u64_pair().0 >> 11).max(1),
            width: shape.width,
            height: shape.height,
            slots: shape.slots,
            first_slot: PAGE,
            slot_step,
            pixels_at: SLOT_HEAD,
            file_size,
        };
        // From here on, dropping it deletes the file.
        let mut ring = Self { info, file: None };
        let mut file = File::options().read(true).write(true).create_new(true).open(&ring.info.path)?;
        #[cfg(unix)]
        file.set_permissions(std::os::unix::fs::PermissionsExt::from_mode(0o600))?;
        let zeros = vec![0; 1 << 20];
        let mut left = file_size;
        while left > 0 {
            let some = left.min(zeros.len() as u64);
            file.write_all(&zeros[..some as usize])?;
            left -= some;
        }
        let file = SharedFile::new(file, file_size)?;
        file.write(0, MAGIC)?;
        file.write(8, &ring.info.generation.to_le_bytes())?;
        ring.file = Some(file);
        Ok(ring)
    }

    /// What the game needs to know.
    pub const fn info(&self) -> &RingInfo {
        &self.info
    }

    /// Copies the picture `frame` out of `slot` into `pixels`, which is resized to fit.
    /// Fails if the slot holds anything else, or if the file is gone.
    pub fn read(&self, slot: u32, frame: u64, pixels: &mut Vec<u8>) -> Result<(), LinkError> {
        let file = self.file.as_ref().ok_or(LinkError::Closed)?;
        let start = self.info.slot_start(slot)?;
        let gone = |error| LinkError::BadPicture(format!("the file cannot be read: {error}"));
        let mut head = [0; 24];
        file.read(start, &mut head).map_err(gone)?;
        let expected = slot_head(self.info.generation, frame, self.info.width, self.info.height);
        if head != expected {
            return Err(LinkError::BadPicture(format!(
                "slot {slot} does not hold frame {frame} of {}x{}",
                self.info.width, self.info.height
            )));
        }
        pixels.resize(self.info.picture_bytes(), 0);
        file.read(start + self.info.pixels_at, pixels).map_err(gone)
    }
}

impl Drop for Ring {
    fn drop(&mut self) {
        self.file = None;
        // Windows refuses while the game still has it mapped. `clear_leftovers` gets it later.
        let _ = fs::remove_file(&self.info.path);
    }
}

fn slot_head(generation: u64, frame: u64, width: u32, height: u32) -> [u8; 24] {
    let mut head = [0; 24];
    head[..8].copy_from_slice(&generation.to_le_bytes());
    head[8..16].copy_from_slice(&frame.to_le_bytes());
    head[16..20].copy_from_slice(&width.to_le_bytes());
    head[20..].copy_from_slice(&height.to_le_bytes());
    head
}

/// Deletes picture files that nobody uses: from a core that was killed, or that a game kept open for too long.
/// `in_use` are the ones to keep. [`crate::LinkPlace::claim`] does it when the core starts; call it when an
/// export ends.
pub fn clear_leftovers(dir: &Path, in_use: &[&Path]) {
    let Ok(entries) = fs::read_dir(dir) else { return };
    for path in entries.flatten().map(|entry| entry.path()) {
        if path.extension().is_some_and(|end| end == "frames") && !in_use.contains(&path.as_path()) {
            let _ = fs::remove_file(path);
        }
    }
}

/// The game's end, as the Java side does it.
pub struct RingWriter {
    info: RingInfo,
    file: SharedFile,
    /// In the order they were given back.
    free: VecDeque<u32>,
}

impl RingWriter {
    /// Opens the file the core made.
    pub fn open(info: RingInfo) -> Result<Self, LinkError> {
        info.check()?;
        let file = File::options().read(true).write(true).open(&info.path)?;
        let file = SharedFile::new(file, info.file_size)?;
        let mut head = [0; 16];
        file.read(0, &mut head)?;
        if head[..8] != *MAGIC || head[8..] != info.generation.to_le_bytes() {
            return Err(LinkError::BadPicture("this is another file".to_owned()));
        }
        let free = (0..info.slots).collect();
        Ok(Self { info, file, free })
    }

    /// Writes a picture into a free slot and returns the slot for `export_frame`.
    /// `None` if the core still has all of them: wait for `export_slot_free`.
    pub fn write(&mut self, frame: u64, pixels: &[u8]) -> Result<Option<u32>, LinkError> {
        if pixels.len() != self.info.picture_bytes() {
            return Err(LinkError::BadPicture(format!("{} bytes do not fill a picture", pixels.len())));
        }
        let Some(slot) = self.free.pop_front() else { return Ok(None) };
        let start = self.info.slot_start(slot)?;
        self.file.write(start + self.info.pixels_at, pixels)?;
        let head = slot_head(self.info.generation, frame, self.info.width, self.info.height);
        self.file.write(start, &head)?;
        Ok(Some(slot))
    }

    /// The core gave a slot back. Messages about another file, and slots that are free already, are ignored.
    pub fn freed(&mut self, generation: u64, slot: u32) {
        if generation == self.info.generation && slot < self.info.slots && !self.free.contains(&slot) {
            self.free.push_back(slot);
        }
    }
}
