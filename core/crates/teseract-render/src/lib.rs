//! Teseract video: export jobs, ffmpeg, sound.
//!
//! [`Exports`] takes requests for videos and carries them out with whatever games there are. It does not know HTTP,
//! MCP or the link: games come in through [`Games`] and [`DrawingGame`], news go out through [`Watcher`].
//!
//! **How a video can go on where it stopped.** The core reads what ffmpeg makes and writes it itself, in
//! pieces of one second that need no earlier picture. Every run of a job adds one file of such pieces, and a file
//! that ends after any piece is good, so a pause, a dead encoder, a full disk or a dead core costs
//! little: at most the last second or two of video, or what was made in about the last second. After a sudden end, only
//! what surely reached the disk counts, so a power cut never leaves holes. The sound of all runs goes into one file of plain samples, cut to the sample. At the end
//! ffmpeg puts the pieces behind each other **without encoding them again**, and encodes the sound of the whole
//! video in one go. There is no joint in the sound, and every picture keeps its number. Pictures as PNG
//! are simply files that are there or not.
//!
//! **Where things are.** Records: `jobs/<job>.json` in the Teseract folder. Pieces and pictures that are not finished: `.unfinished/<job>/`
//! in the exports folder; they get their names only when all is done. ffmpeg: `bin/`, if the computer has none that works.
#![warn(missing_docs)]

mod check;
mod disk;
mod encoder;
mod exports;
mod fetch;
mod ffmpeg;
mod games;
mod job;
mod line;
mod mp4;
mod parts;
mod picture;
mod print;
mod process;
mod rate;
mod run;
mod safe;
mod shared;
mod sound;
mod stop;

pub use check::check_ffmpeg;
pub use disk::FreeSpace;
pub use encoder::bitrate_for;
pub use exports::{Asker, Deleted, Exports, Options, PreviewTurn, Snapshot};
pub use fetch::{Build, Curl, Fetch};
pub use games::{DrawingGame, Games, InLine, Watcher};
pub use job::game_gone;
pub use stop::Stop;

use std::sync::{Mutex, MutexGuard, PoisonError};

/// Nothing here is left half changed by a panic, so a poisoned lock is as good as any.
fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}
