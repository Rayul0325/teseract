//! What differs between the systems. The only `unsafe` code of this crate is here.
//!
//! - `language`: the language of the computer
//! - `start_apart`: starts a program that outlives whoever started it
//! - `leave_session`: the program itself leaves the terminal and the session it was started from
//! - `watch_for_end`: hears that the user signs out, the computer shuts down, or somebody wants the program to end
//! - `said_goodbye`: everything is saved, and the system need not wait any longer

#[cfg(unix)]
mod unix;
#[cfg(unix)]
pub(crate) use unix::{language, leave_session, said_goodbye, start_apart, watch_for_end};

#[cfg(windows)]
mod windows;
#[cfg(windows)]
pub(crate) use windows::{language, leave_session, said_goodbye, start_apart, watch_for_end};
