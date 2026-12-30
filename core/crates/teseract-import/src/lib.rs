//! Takes recordings of other mods apart, so that a hidden game can make a recording of ours out of them.
//!
//! Only the container is known here: the zip file, the pieces in it, and where one thing ends and the next begins. What the
//! packets mean is for the game. The file is one that a stranger may have made, so nothing in it is believed: every size
//! is looked at before memory is taken for it, and no name in it ever becomes a path. It is only read.
//!
//! What is known about the format comes from recordings that we made ourselves, see `docs/verification/import.md`.

mod flashback;
mod trouble;
mod zip;

pub use flashback::{About, Flashback, Item, Mark, Taken};
pub use trouble::Trouble;
