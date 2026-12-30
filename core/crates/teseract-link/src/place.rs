//! Where the core of one data folder is found.

use std::fs::{self, File, TryLockError};
use std::io::{ErrorKind, Write};
use std::path::{Path, PathBuf};
use std::thread;
use std::time::Duration;

use crate::{LinkError, Stream, clear_leftovers, sys};

/// The `link` folder inside the Teseract data folder. It holds:
///
/// - `lock`: held by the running core, freed by the system when the core ends in any way
/// - `address`: one line of text, the path of the socket or the name of the pipe
/// - `socket`: Mac and Linux only
/// - `*.frames`: shared picture files
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LinkPlace {
    dir: PathBuf,
}

impl LinkPlace {
    /// `data` is the Teseract data folder.
    pub fn new(data: &Path) -> Self {
        Self { dir: data.join("link") }
    }

    /// The folder itself.
    pub fn dir(&self) -> &Path {
        &self.dir
    }

    /// Makes this program the one core of the folder. [`LinkError::AlreadyRunning`] if there is one.
    pub fn claim(&self) -> Result<Claim, LinkError> {
        sys::make_private(&self.dir, None)?;
        let lock = File::options().create(true).truncate(false).write(true).open(self.dir.join("lock"))?;
        match lock.try_lock() {
            Ok(()) => {}
            Err(TryLockError::WouldBlock) => return Err(LinkError::AlreadyRunning),
            Err(TryLockError::Error(error)) => return Err(error.into()),
        }
        sys::make_private(&self.dir, Some(&lock))?;
        // Picture files of a core that was killed.
        clear_leftovers(&self.dir, &[]);
        Ok(Claim { place: self.clone(), _lock: lock })
    }

    /// Connects to the running core. [`LinkError::NoCore`] if there is none.
    pub fn connect(&self) -> Result<Stream, LinkError> {
        let address = self.read_address()?.ok_or(LinkError::NoCore)?;
        Stream::connect(&address).map_err(|error| match error.kind() {
            // The core was killed and could not clean up.
            ErrorKind::NotFound | ErrorKind::ConnectionRefused => LinkError::NoCore,
            _ => LinkError::Io(error),
        })
    }

    /// Where the core listens, if one wrote it down.
    pub fn read_address(&self) -> Result<Option<String>, LinkError> {
        match fs::read_to_string(self.dir.join("address")) {
            Ok(text) => Ok(Some(text.trim_end().to_owned()).filter(|text| !text.is_empty())),
            Err(error) if error.kind() == ErrorKind::NotFound => Ok(None),
            Err(error) => Err(LinkError::Io(error)),
        }
    }

    /// Whole or not at all: a game never reads half of it.
    pub(crate) fn write_address(&self, address: &str) -> Result<(), LinkError> {
        let fresh = self.dir.join("address.new");
        let mut file = File::create(&fresh)?;
        file.write_all(address.as_bytes())?;
        file.write_all(b"\n")?;
        drop(file);
        // On Windows someone may have the old one open for a moment, such as a virus scanner or, on some
        // file systems, a game that is looking for the core. The core would not start for that.
        let mut tries = 0;
        loop {
            match fs::rename(&fresh, self.dir.join("address")) {
                Err(error) if error.kind() == ErrorKind::PermissionDenied && tries < 200 => {
                    tries += 1;
                    thread::sleep(Duration::from_millis(10));
                }
                other => return Ok(other?),
            }
        }
    }

    pub(crate) fn forget_address(&self) {
        let _ = fs::remove_file(self.dir.join("address"));
    }
}

/// Being the one core of a folder. Ends when it is dropped, or when the program ends.
#[derive(Debug)]
pub struct Claim {
    place: LinkPlace,
    _lock: File,
}

impl Claim {
    /// The folder.
    pub const fn place(&self) -> &LinkPlace {
        &self.place
    }
}
