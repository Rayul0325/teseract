//! Mac and Linux: a socket file inside a folder only the user can enter.
#![allow(unsafe_code)]

use std::fs::{DirBuilder, File, Permissions};
use std::io::{self, Read, Write};
use std::net::Shutdown;
use std::os::fd::AsRawFd;
use std::os::unix::fs::{DirBuilderExt, FileExt, MetadataExt, PermissionsExt};
use std::os::unix::net::{UnixListener, UnixStream};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;
use std::{env, fs};

use teseract_core::Uuid;

use crate::LinkError;

/// Socket names have room for 103 bytes on Mac and 107 on Linux, but Java on Mac takes only 102.
const LONGEST_NAME: usize = 102;

/// Makes `dir` if needed, and makes sure only this user can enter it. `probe` is a file this program just
/// made there: a folder of someone else is refused.
pub(crate) fn make_private(dir: &Path, probe: Option<&File>) -> io::Result<()> {
    DirBuilder::new().recursive(true).mode(0o700).create(dir)?;
    fs::set_permissions(dir, Permissions::from_mode(0o700))?;
    if let Some(probe) = probe {
        probe.set_permissions(Permissions::from_mode(0o600))?;
        if probe.metadata()?.uid() != fs::metadata(dir)?.uid() {
            return Err(io::Error::new(
                io::ErrorKind::PermissionDenied,
                "the folder belongs to someone else",
            ));
        }
    }
    Ok(())
}

pub(crate) struct Listener {
    socket: UnixListener,
    path: PathBuf,
    /// Made only when the usual place has too long a name.
    own_folder: Option<PathBuf>,
    /// What the file of the socket was when it was made.
    made: Option<Mark>,
    stopped: AtomicBool,
    /// Closing the first one wakes who waits at the second one. The file of the socket may be gone by then, and nobody
    /// could connect to it to do that.
    wake: (UnixStream, UnixStream),
}

/// Tells one file from another one that has the same name later.
type Mark = (u64, u64, i64, i64);

fn mark_of(path: &Path) -> Option<Mark> {
    let data = fs::symlink_metadata(path).ok()?;
    Some((data.dev(), data.ino(), data.ctime(), data.ctime_nsec()))
}

impl Listener {
    /// The caller holds the lock of the folder, so a socket that is still there is a leftover.
    pub(crate) fn bind(dir: &Path) -> io::Result<Self> {
        let usual = dir.join("socket");
        let (path, own_folder) = if usual.as_os_str().len() <= LONGEST_NAME {
            (usual, None)
        } else {
            let folder = env::temp_dir().join(format!("teseract-{}", Uuid::new_v4().simple()));
            // Fails if it is already there, so nobody can have prepared it.
            DirBuilder::new().mode(0o700).create(&folder)?;
            (folder.join("socket"), Some(folder))
        };
        match fs::remove_file(&path) {
            Err(error) if error.kind() != io::ErrorKind::NotFound => return Err(error),
            _ => {}
        }
        let socket = UnixListener::bind(&path)?;
        fs::set_permissions(&path, Permissions::from_mode(0o600))?;
        socket.set_nonblocking(true)?;
        let made = mark_of(&path);
        Ok(Self {
            socket,
            path,
            own_folder,
            made,
            stopped: AtomicBool::new(false),
            wake: UnixStream::pair()?,
        })
    }

    pub(crate) fn address(&self) -> String {
        self.path.to_string_lossy().into_owned()
    }

    /// A core that was killed leaves its own folder behind. `address` is what it had written down.
    pub(crate) fn clear_leftover(address: &str) {
        let path = Path::new(address);
        if let Some(folder) = path.parent()
            && folder.parent() == Some(&env::temp_dir())
            && folder.file_name().is_some_and(|name| name.to_string_lossy().starts_with("teseract-"))
        {
            let _ = fs::remove_file(path);
            let _ = fs::remove_dir(folder);
        }
    }

    /// Whether the file is still the one of this socket. Somebody may have deleted the folder, and the next core may have
    /// made its own there.
    pub(crate) fn is_in_place(&self) -> bool {
        self.made.is_some() && mark_of(&self.path) == self.made
    }

    pub(crate) fn accept(&self) -> Result<Stream, LinkError> {
        loop {
            if self.stopped.load(Ordering::SeqCst) {
                return Err(LinkError::Closed);
            }
            match self.socket.accept() {
                Ok((socket, _)) => {
                    // On a Mac it is like the one that waits.
                    socket.set_nonblocking(false)?;
                    return Ok(Stream(socket));
                }
                Err(error) if error.kind() == io::ErrorKind::WouldBlock => self.wait()?,
                Err(error) if error.kind() == io::ErrorKind::Interrupted => {}
                Err(error) => return Err(error.into()),
            }
        }
    }

    /// Until somebody connects or `stop` is called.
    fn wait(&self) -> io::Result<()> {
        let ready = |fd| libc::pollfd { fd, events: libc::POLLIN, revents: 0 };
        let mut both = [ready(self.socket.as_raw_fd()), ready(self.wake.1.as_raw_fd())];
        // SAFETY: the pointer and the number are those of `both`, which lives through the call, and both sockets stay open
        // as long as `self`.
        let count = unsafe { libc::poll(both.as_mut_ptr(), both.len() as libc::nfds_t, -1) };
        match io::Error::last_os_error() {
            error if count < 0 && error.kind() != io::ErrorKind::Interrupted => Err(error),
            _ => Ok(()),
        }
    }

    /// Ends the present and every later `accept`.
    pub(crate) fn stop(&self) {
        self.stopped.store(true, Ordering::SeqCst);
        let _ = self.wake.0.shutdown(Shutdown::Both);
    }
}

impl Drop for Listener {
    fn drop(&mut self) {
        if self.is_in_place() {
            let _ = fs::remove_file(&self.path);
        }
        if let Some(folder) = &self.own_folder {
            let _ = fs::remove_dir(folder);
        }
    }
}

pub(crate) struct Stream(UnixStream);

impl Stream {
    pub(crate) fn connect(address: &str) -> io::Result<Self> {
        UnixStream::connect(address).map(Self)
    }

    pub(crate) fn read(&self, into: &mut [u8]) -> io::Result<usize> {
        (&self.0).read(into)
    }

    pub(crate) fn write(&self, from: &[u8]) -> io::Result<usize> {
        (&self.0).write(from)
    }

    /// How long one `read` or `write` may take. `None` waits forever.
    pub(crate) fn set_timeout(&self, time: Option<Duration>) -> io::Result<()> {
        match self.0.set_read_timeout(time).and_then(|()| self.0.set_write_timeout(time)) {
            // Mac answers this when the other side has closed already. What it had sent can still be read, and
            // nothing waits on such a connection.
            Err(error) if error.kind() == io::ErrorKind::InvalidInput => Ok(()),
            other => other,
        }
    }

    /// Ends every read and write, here and on the other side.
    pub(crate) fn close(&self) {
        let _ = self.0.shutdown(Shutdown::Both);
    }
}

/// The picture file. The game maps it into memory; the core reads it like any file.
///
/// On these systems both ways see the same memory, so it is as quick as a mapping (one copy). It needs no
/// `unsafe`, and a file that was cut short is an ordinary error. With a mapping the system would
/// kill the core for touching the missing part.
pub(crate) struct SharedFile(File);

impl SharedFile {
    pub(crate) fn new(file: File, len: u64) -> io::Result<Self> {
        if file.metadata()?.len() < len {
            return Err(io::ErrorKind::UnexpectedEof.into());
        }
        Ok(Self(file))
    }

    pub(crate) fn read(&self, at: u64, into: &mut [u8]) -> io::Result<()> {
        self.0.read_exact_at(into, at)
    }

    pub(crate) fn write(&self, at: u64, from: &[u8]) -> io::Result<()> {
        self.0.write_all_at(from, at)
    }
}
