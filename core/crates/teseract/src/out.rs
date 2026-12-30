//! The only place that prints. Everything else goes to the log of the core.

use std::io::{self, Write};

/// Prints a line of the answer. Nobody may be reading any more, as with `| head`; that is no problem.
pub(crate) fn line(text: &str) {
    let mut out = io::stdout().lock();
    let _ = out.write_all(text.as_bytes()).and_then(|()| out.write_all(b"\n")).and_then(|()| out.flush());
}

/// Prints a line for the person at the terminal, apart from the answer.
pub(crate) fn note(text: &str) {
    let mut out = io::stderr().lock();
    let _ = out.write_all(text.as_bytes()).and_then(|()| out.write_all(b"\n")).and_then(|()| out.flush());
}
