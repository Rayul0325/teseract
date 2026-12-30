//! One connection, and waiting for connections. The same for every system.

use std::io::{self, Read, Write};
use std::sync::Arc;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::Duration;

use crate::{Claim, LinkError, sys};

/// Waits for games. Only the same user can reach it.
pub struct Listener {
    inner: sys::Listener,
    // After `inner`: the folder is free again only when the place itself is gone.
    claim: Claim,
}

impl Listener {
    /// Opens the way in for the folder that was claimed, and writes down where it is.
    pub fn bind(claim: Claim) -> Result<Self, LinkError> {
        if let Some(old) = claim.place().read_address()? {
            sys::Listener::clear_leftover(&old);
        }
        let inner = sys::Listener::bind(claim.place().dir())?;
        claim.place().write_address(&inner.address())?;
        Ok(Self { inner, claim })
    }

    /// Waits for the next connection. [`LinkError::Closed`] after [`Listener::stop`].
    pub fn accept(&self) -> Result<Stream, LinkError> {
        self.inner.accept().map(Stream::new)
    }

    /// Ends the present and every later `accept`.
    pub fn stop(&self) {
        self.inner.stop();
    }

    /// The folder it belongs to.
    pub const fn claim(&self) -> &Claim {
        &self.claim
    }
}

impl Drop for Listener {
    fn drop(&mut self) {
        // Somebody may have deleted the folder while the core ran. What is there now belongs to the next core.
        let place = self.claim.place();
        let is_ours = place.read_address().ok().flatten().is_some_and(|now| now == self.inner.address());
        if is_ours && self.inner.is_in_place() {
            place.forget_address();
        }
    }
}

/// One connection. One thread may read while another writes; a clone is the same connection.
#[derive(Clone)]
pub struct Stream {
    inner: Arc<sys::Stream>,
    /// Counts the beginnings and ends of reads, so it is odd while one is waiting for bytes.
    reads: Arc<AtomicU64>,
}

impl Stream {
    fn new(inner: sys::Stream) -> Self {
        Self { inner: Arc::new(inner), reads: Arc::default() }
    }

    pub(crate) fn reads(&self) -> u64 {
        self.reads.load(Ordering::SeqCst)
    }

    pub(crate) fn connect(address: &str) -> io::Result<Self> {
        sys::Stream::connect(address).map(Self::new)
    }

    /// How long a single read or write may wait. `None`: forever.
    pub fn set_timeout(&self, time: Option<Duration>) -> io::Result<()> {
        self.inner.set_timeout(time)
    }

    /// Ends every read and write on it, here and on the other side.
    pub fn close(&self) {
        self.inner.close();
    }
}

impl Read for Stream {
    fn read(&mut self, into: &mut [u8]) -> io::Result<usize> {
        self.reads.fetch_add(1, Ordering::SeqCst);
        let result = self.inner.read(into);
        self.reads.fetch_add(1, Ordering::SeqCst);
        result
    }
}

impl Write for Stream {
    fn write(&mut self, from: &[u8]) -> io::Result<usize> {
        self.inner.write(from)
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}
