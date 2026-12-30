//! Starting other programs, one at a time. Every program the core starts goes through here; a test looks for others.
//!
//! What a program starts gets all of its open files, unless that is forbidden for each of them. On a Mac the standard
//! library makes a pipe first and forbids it then. Another program that starts in between gets the pipe too, and as long as
//! it lives nobody sees that the pipe has closed. That is how a background game learns that the core is gone, and ffmpeg
//! that the video is over: two programs with each other's pipe would never end. Windows has the same with pipes that are
//! made for one program while another one starts.

use std::io;
use std::process::{Child, Command, Output, Stdio};

use crate::order::{Held, Ordered, Rank};

static ONE_AT_A_TIME: Ordered<()> = Ordered::new(Rank::Start, ());

/// The right to start programs. Whoever makes pipes for one holds it from the first pipe until the program has started.
#[derive(Debug)]
pub struct Turn {
    _held: Held<'static, ()>,
}

impl Turn {
    /// Starts a program, with the pipes that the command asks for.
    pub fn spawn(&self, command: &mut Command) -> io::Result<Child> {
        command.spawn()
    }
}

/// Waits for the turn. Whoever has it does nothing but start programs.
pub fn turn() -> Turn {
    Turn { _held: ONE_AT_A_TIME.lock() }
}

/// Starts a program that needs nothing prepared.
pub fn spawn(command: &mut Command) -> io::Result<Child> {
    turn().spawn(command)
}

/// Runs a program to its end without any input, and gives what it printed. Only its start needs a turn.
pub fn output(command: &mut Command) -> io::Result<Output> {
    spawn(command.stdin(Stdio::null()).stdout(Stdio::piped()).stderr(Stdio::piped()))?.wait_with_output()
}
