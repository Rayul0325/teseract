//! Room on the disk. A video never fills it up: other programs, and recordings above all, need some too.

use std::fs;
use std::io::{self, ErrorKind};
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::thread;
use std::time::Duration;

use teseract_core::Error;

/// Answers how many bytes are free where a folder is. `None` if the system does not say.
pub type FreeSpace = Arc<dyn Fn(&Path) -> Option<u64> + Send + Sync>;

/// What the system says.
pub(crate) fn free_space() -> FreeSpace {
    Arc::new(|folder| fs4::available_space(folder).ok())
}

/// Looks after the disk a video is made on.
#[derive(Clone)]
pub(crate) struct Room {
    pub(crate) folder: PathBuf,
    pub(crate) free: FreeSpace,
    /// Stays free, whatever happens.
    pub(crate) spare: u64,
}

impl Room {
    /// Fails with `disk_full` if there is no room for this many more bytes.
    pub(crate) fn check(&self, bytes: u64) -> Result<(), Error> {
        match (self.free)(&self.folder) {
            Some(free) if free < bytes.saturating_add(self.spare) => Err(self.full()),
            _ => Ok(()),
        }
    }

    pub(crate) fn full(&self) -> Error {
        Error::DiskFull { folder: self.folder.display().to_string() }
    }
}

/// Turns a failed file operation into our error.
pub(crate) fn failed(path: &Path) -> impl FnOnce(io::Error) -> Error + '_ {
    move |error| match error.kind() {
        ErrorKind::StorageFull | ErrorKind::QuotaExceeded => {
            let folder = if path.is_dir() { path } else { path.parent().unwrap_or(path) };
            Error::DiskFull { folder: folder.display().to_string() }
        }
        _ => Error::internal(format!("{}: {error}", path.display())),
    }
}

/// Gives a file another name on the same disk, over whatever has that name, and makes sure that it keeps it.
pub(crate) fn rename(from: &Path, to: &Path) -> io::Result<()> {
    patiently(|| fs::rename(from, to))?;
    [to, from].iter().filter_map(|path| path.parent()).for_each(sync_folder);
    Ok(())
}

/// Waits until a file is really on the disk.
pub(crate) fn sync_file(path: &Path) -> io::Result<()> {
    patiently(|| open_to_sync(path))?.sync_all()
}

/// Windows wants the right to write for this.
fn open_to_sync(path: &Path) -> io::Result<fs::File> {
    fs::OpenOptions::new().write(true).open(path)
}

/// On Windows, a virus scanner may have a new file open for a moment. Tries again for about a second.
fn patiently<T>(mut action: impl FnMut() -> io::Result<T>) -> io::Result<T> {
    let mut tries = 0;
    loop {
        match action() {
            Err(error)
                if cfg!(windows) && tries < 20 && matches!(error.raw_os_error(), Some(5 | 32 | 33)) =>
            {
                tries += 1;
                thread::sleep(Duration::from_millis(5 * tries));
            }
            done => return done,
        }
    }
}

/// Makes sure that new, renamed and removed files of a folder stay so after a power cut. Windows does this by itself.
pub(crate) fn sync_folder(folder: &Path) {
    #[cfg(unix)]
    if let Ok(folder) = fs::File::open(folder) {
        let _ = folder.sync_all();
    }
    #[cfg(not(unix))]
    let _ = folder;
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_system_says_how_much_room_there_is() {
        let folder = tempfile::tempdir().unwrap();
        let free = free_space()(folder.path()).unwrap();
        let room = |spare| Room { folder: folder.path().to_path_buf(), free: free_space(), spare };
        assert!(room(0).check(1).is_ok());
        assert!(matches!(room(free * 2).check(1), Err(Error::DiskFull { .. })));
        assert!(room(u64::MAX).check(u64::MAX).is_err());
    }

    /// As a virus scanner does it with every new file.
    #[cfg(windows)]
    #[test]
    fn a_file_that_is_locked_for_a_moment_is_still_saved() {
        use std::os::windows::fs::OpenOptionsExt;
        let folder = tempfile::tempdir().unwrap();
        let path = folder.path().join("000000.png");
        fs::write(&path, "picture").unwrap();
        let locked = fs::OpenOptions::new().read(true).share_mode(0).open(&path).unwrap();
        // It lets go after the third try.
        let (mut locked, mut tries) = (Some(locked), 0);
        let mut open = || {
            tries += 1;
            if tries > 3 {
                locked = None;
            }
            open_to_sync(&path)
        };
        assert!(open().is_err());
        patiently(open).unwrap().sync_all().unwrap();
        assert_eq!(tries, 4);
        sync_file(&path).unwrap();
    }
}
