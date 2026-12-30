use std::{fmt, io};

use crate::Refused;

/// What can go wrong on the link. For logs and decisions, not for the user: the one text a user sees
/// is inside [`Refused`].
#[derive(Debug)]
pub enum LinkError {
    /// The system refused or failed.
    Io(io::Error),
    /// The other side is gone, or this side closed the link.
    Closed,
    /// The other side did not say anything in time.
    TimedOut,
    /// Whoever connected does not speak this language at all.
    NotTeseract,
    /// A size above the limit. Nothing was reserved for it.
    TooLarge {
        /// `head` or `body`.
        part: &'static str,
        /// The size it named.
        size: u64,
        /// The most that is allowed.
        limit: u64,
    },
    /// A message that cannot be read.
    BadMessage(String),
    /// The core said no.
    Refused(Box<Refused>),
    /// No core is running for this folder.
    NoCore,
    /// Another core already runs for this folder.
    AlreadyRunning,
    /// The shared picture file does not hold what the message says.
    BadPicture(String),
}

impl fmt::Display for LinkError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Io(error) => write!(f, "link: {error}"),
            Self::Closed => f.write_str("the link is closed"),
            Self::TimedOut => f.write_str("no answer in time"),
            Self::NotTeseract => f.write_str("the other side is not Teseract"),
            Self::TooLarge { part, size, limit } => write!(f, "{part} of {size} bytes, the limit is {limit}"),
            Self::BadMessage(why) => write!(f, "unreadable message: {why}"),
            Self::Refused(refused) => write!(f, "refused: {}", refused.error.message),
            Self::NoCore => f.write_str("no core is running"),
            Self::AlreadyRunning => f.write_str("another core is running"),
            Self::BadPicture(why) => write!(f, "bad picture: {why}"),
        }
    }
}

impl std::error::Error for LinkError {}

impl From<io::Error> for LinkError {
    fn from(error: io::Error) -> Self {
        use io::ErrorKind::*;
        match error.kind() {
            TimedOut | WouldBlock => Self::TimedOut,
            BrokenPipe | ConnectionReset | ConnectionAborted | NotConnected | UnexpectedEof => Self::Closed,
            _ => Self::Io(error),
        }
    }
}
