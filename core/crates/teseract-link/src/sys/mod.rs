//! What each system does in its own way: the local connection and the file both sides see.

#[cfg(unix)]
mod unix;
#[cfg(unix)]
pub(crate) use unix::{Listener, SharedFile, Stream, make_private};

#[cfg(windows)]
mod windows;
#[cfg(windows)]
pub(crate) use windows::{Listener, SharedFile, Stream, make_private};
