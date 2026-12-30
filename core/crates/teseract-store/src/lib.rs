//! Teseract files: recordings, scenes, trash, settings.
//!
//! The only crate that reads and writes the Teseract folder. `docs/file-format.md` describes every file.
//!
//! - [`DataFolder`]: where the folder is; reads the small files without the lock
//! - [`FolderLock`]: only one core writes; also `key`, `endpoint.json`, `game-profiles.json` and thumbnails
//! - [`Store`]: everything else, also the records of videos being made. All its methods can be called from any
//!   thread.
//! - [`RecordingWriter`]: writes one recording; [`GameReader`] and [`SummaryReader`] read one
//!
//! After a crash at any moment, every file is whole, and [`Store::open`] tidies up what was begun.

mod block;
mod bytes;
mod exports;
mod files;
mod folder;
mod game;
mod jobs;
mod login;
mod moving;
mod places;
mod private;
mod recordings;
mod room;
mod scenes;
mod settings;
mod summary;
mod summary_format;
mod trash;
mod writer;

/// The helpers in `tests/common` use this crate by its name.
#[cfg(test)]
extern crate self as teseract_store;

#[cfg(test)]
#[path = "../tests/common/mod.rs"]
mod common;
#[cfg(test)]
mod crash_tests;
#[cfg(test)]
mod fault_tests;
#[cfg(test)]
mod stranger_tests;

use std::collections::{HashMap, HashSet};
use std::fs::File;
use std::ops::Deref;
use std::path::PathBuf;
use std::sync::atomic::AtomicUsize;
use std::sync::{Arc, Mutex, MutexGuard, PoisonError, TryLockError};

use serde_json::Value;
use teseract_core::{Error, RecordingId, Settings};

pub use exports::{ExportKind, ExportPaths};
pub use folder::{DataFolder, FolderLock};
pub use game::{Chunk, ChunkKind, ChunkRange, Chunks, GameReader, Gap, StartState};
pub use moving::{Left, Moved, WhyLeft};
pub use places::Part;
pub use recordings::{Interrupted, NewRecording, sha256};
pub use settings::LoadedSettings;
pub use summary::{PathPoint, SummaryReader};
pub use trash::{Emptied, Held, Restored, TrashItem, TrashKind};
pub use writer::{Position, RecordingWriter, StepData};

use files::failed;
use places::Places;
use writer::Lane;

/// What a folder holds, and what in it could not be read. One broken file does not hide the others.
#[derive(Debug, Clone, PartialEq)]
pub struct Listing<T> {
    /// Everything that could be read.
    pub items: Vec<T>,
    /// One error for each thing that could not.
    pub problems: Vec<Error>,
}

impl<T> Default for Listing<T> {
    fn default() -> Self {
        Self { items: Vec::new(), problems: Vec::new() }
    }
}

/// The Teseract folder, opened for writing. Cheap to clone.
///
/// Calls that change something wait for each other, and each is on the disk when it returns. The methods of
/// [`FolderLock`] can be called on it directly.
#[derive(Debug, Clone)]
pub struct Store {
    shared: Arc<Shared>,
}

/// What stores, readers and writers have in common.
#[derive(Debug)]
struct Shared {
    lock: FolderLock,
    places: Mutex<Places>,
    /// Held while anything outside the data of a recording changes.
    change: Mutex<()>,
    /// Held while a folder moves to another disk.
    moving: Mutex<()>,
    /// How many want the files closed that are being copied to another disk. See [`Shared::hold_copying`].
    holding: AtomicUsize,
    /// Held while `settings.toml` is read and written again.
    settings: Mutex<()>,
    /// Held while a resource pack grows or goes.
    packs: Mutex<()>,
    /// Recordings someone works on now. Without a lane while the files are being opened or recovered.
    active: Mutex<HashMap<RecordingId, Option<Arc<Lane>>>>,
    /// Recordings that are being brought in. Their folders have names of unfinished things, so nobody else sees them, and the
    /// next core clears them away.
    aside: Mutex<HashSet<RecordingId>>,
    /// Why recordings could not be recovered, and how often in a row.
    failures: Mutex<HashMap<RecordingId, (Error, u32)>>,
    /// Number of exports being written now.
    exporting: Mutex<usize>,
}

impl Shared {
    const fn folder(&self) -> &DataFolder {
        &self.lock.folder
    }

    fn places(&self) -> Places {
        lock(&self.places).clone()
    }

    fn set_places(&self, places: Places) {
        *lock(&self.places) = places;
    }
}

/// A file for a moment, see [`Store::scratch`].
#[derive(Debug)]
pub struct Scratch {
    file: File,
    path: PathBuf,
}

impl Scratch {
    /// The file. All handles have to be gone before this one goes.
    pub fn file(&self) -> std::io::Result<File> {
        self.file.try_clone()
    }
}

impl Drop for Scratch {
    fn drop(&mut self) {
        // Windows removes it when the last handle is closed. If that fails, the next core does it.
        let _ = std::fs::remove_file(&self.path);
    }
}

impl Deref for Store {
    type Target = FolderLock;

    fn deref(&self) -> &FolderLock {
        &self.shared.lock
    }
}

impl Store {
    /// Opens the folder and puts right what an earlier core left behind when it stopped. Makes missing folders
    /// and a `settings.toml` with every key.
    ///
    /// Afterwards, look at [`Store::interrupted_recordings`] and [`Store::moves_to_do`]. If the disk with the
    /// recordings is not connected, everything else works and those calls fail with `not_found`. What cannot be put
    /// right now, such as a file another program has open, waits for the next time and does not stop the start.
    pub fn open(lock: FolderLock) -> Result<Self, Error> {
        let folder = &lock.folder;
        for name in ["trash", "packs", "thumbnails", "workers", "bin", "jobs"] {
            let path = folder.join(name);
            files::create_folder(&path).map_err(failed(&path))?;
            if !matches!(name, "workers" | "bin") {
                files::remove_temps(&path);
            }
        }
        files::remove_temps(folder.path());
        // Without the file the defaults count, for example when the disk is full.
        let _ = folder.create_settings();
        let mut places = Places::load(folder)?;
        // A part got a new place, and the core stopped right then: the setting follows. A settings file that cannot
        // be read is not written over. The files are safe either way.
        for part in places.file.tell.clone() {
            let path = places.outside(part).map(|path| path.display().to_string());
            let _ = folder.write_setting(part.setting(), &path.into());
        }
        // If it cannot be written down, the next start finds the same and comes to the same end.
        let _ = places.repair(None);
        for part in Part::ALL {
            let path = places.path(part);
            if places.outside(part).is_none() {
                files::create_folder(&path).map_err(failed(&path))?;
            }
            files::remove_temps(&path);
        }
        for path in places.trashes() {
            files::remove_temps(&path);
        }
        if let Ok(place) = places.reach(Part::Recordings) {
            for recording in recordings::recording_folders(&place).unwrap_or_default() {
                files::remove_temps(&recording);
                files::remove_temps(&recording.join("scenes"));
            }
        }
        let shared = Shared {
            lock,
            places: Mutex::new(places),
            change: Mutex::default(),
            moving: Mutex::default(),
            holding: AtomicUsize::new(0),
            settings: Mutex::default(),
            packs: Mutex::default(),
            active: Mutex::default(),
            aside: Mutex::default(),
            failures: Mutex::default(),
            exporting: Mutex::default(),
        };
        let _ = shared.repair_trash();
        Ok(Self { shared: Arc::new(shared) })
    }

    /// The Teseract folder.
    pub fn folder(&self) -> &DataFolder {
        self.shared.folder()
    }

    /// Whether there is room for a [`Store::scratch`] file and a recording of these sizes, with `spare` bytes left. What the
    /// system does not know is no reason to refuse.
    pub fn check_room(&self, scratch: u64, recording: u64, spare: u64) -> Result<(), Error> {
        let data = self.folder().path();
        let recordings = self.shared.places().reach(Part::Recordings)?;
        // Usually both are on one disk.
        let scratch = if recordings.starts_with(data) { scratch.saturating_add(recording) } else { scratch };
        for (folder, bytes) in [(data, scratch), (recordings.as_path(), recording)] {
            if fs4::available_space(folder).is_ok_and(|free| free < bytes.saturating_add(spare)) {
                return Err(Error::DiskFull { folder: folder.display().to_string() });
            }
        }
        Ok(())
    }

    /// An empty file for something large that is needed only for a moment. It goes away with what this gives.
    pub fn scratch(&self) -> Result<Scratch, Error> {
        let path = files::temp_in(self.folder().path());
        let file = std::fs::OpenOptions::new().read(true).write(true).create_new(true).open(&path);
        Ok(Scratch { file: file.map_err(failed(&path))?, path })
    }

    /// The settings, read from the file each time, so that changes by hand count at once.
    pub fn settings(&self) -> Result<LoadedSettings, Error> {
        self.folder().read_settings()
    }

    /// Changes one setting: `settings_set`. Everything else in the file stays as the user wrote it. For
    /// `recordings_dir` and `exports_dir` this moves the files too; [`Store::move_part`] also tells how far it is
    /// and what could not be moved.
    pub fn set_setting(&self, key: &str, value: &Value) -> Result<Settings, Error> {
        settings::check_setting(key, value)?;
        match Part::ALL.into_iter().find(|part| part.setting() == key) {
            Some(part) => drop(self.move_part(part, value.as_str().map(AsRef::as_ref), |_, _| ())?),
            None => {
                let _settings = lock(&self.shared.settings);
                self.folder().write_setting(key, value)?;
            }
        }
        Ok(self.settings()?.settings)
    }
}

/// Nothing here is left half changed by a panic, so a poisoned lock is as good as any.
fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}

fn try_lock<T>(mutex: &Mutex<T>) -> Option<MutexGuard<'_, T>> {
    match mutex.try_lock() {
        Ok(guard) => Some(guard),
        Err(TryLockError::Poisoned(guard)) => Some(guard.into_inner()),
        Err(TryLockError::WouldBlock) => None,
    }
}
