//! Teseract background games: starting, sharing and ending the hidden games that draw pictures and videos for AIs.
//!
//! - [`Workers`]: all of them. Give it what the link hears, ask it for a game, and stop it with the core.
//! - [`Ask`], [`Ticket`], [`Lease`]: waiting for a game, and having one
//! - [`GameProfile`]: how to start a game, learned from the user's own one and free of login data
//! - what the core program connects: [`Channel`] (the link to one game), [`Holder`] (who works with a game),
//!   [`Memory`] (how much is free) and [`KeepProfiles`] (the file with the profiles)
//!
//! What holds whatever happens:
//!
//! - Nothing in the folder of the user's game is changed. A background game has real copies of what it needs.
//! - No login data reaches a file, a log or an error.
//! - No background game outlives the core, even if the core is killed.
//! - A game that has begun to draw is asked to close and has time for it. Force comes only after that, or with the end of the core.
//! - A game that keeps breaking is not started again and again.
#![warn(missing_docs)]

mod copy;
mod crash;
mod folder;
mod jar;
mod launch;
mod log;
mod mods;
mod options;
mod plan;
mod profile;
mod secrets;
mod sys;
mod workers;

pub use plan::{Ask, Measured, Wide, Work, WorkerLimits};
pub use profile::{GameProfile, GameProfiles, VersionLine};
pub use workers::{
    Channel, Holder, KeepProfiles, Lease, Memory, SystemMemory, Ticket, WorkerView, Workers, WorkersView,
};
