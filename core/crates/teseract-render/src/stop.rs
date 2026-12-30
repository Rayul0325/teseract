//! Asking a running job to stop.

use std::sync::atomic::{AtomicU8, Ordering};

/// Shared between a job at work and whoever may stop it.
#[derive(Debug, Default)]
pub struct Stop(AtomicU8);

const PAUSE: u8 = 1;
const GIVE_UP: u8 = 2;
const DROP: u8 = 3;

impl Stop {
    /// Finish what was begun, so that it can be kept.
    pub(crate) fn pause(&self) {
        self.0.fetch_max(PAUSE, Ordering::SeqCst);
    }

    /// There is no time left to finish anything. End what hangs, and keep what is on the disk already.
    pub(crate) fn give_up(&self) {
        self.0.fetch_max(GIVE_UP, Ordering::SeqCst);
    }

    /// Stop at once. Nothing is needed any more.
    pub(crate) fn drop_all(&self) {
        self.0.fetch_max(DROP, Ordering::SeqCst);
    }

    /// Whether to stop. Work that takes long, such as starting a game, asks this a few times a second.
    pub fn asked(&self) -> bool {
        self.0.load(Ordering::SeqCst) > 0
    }

    /// Whether to wait for nobody any more.
    pub(crate) fn given_up(&self) -> bool {
        self.0.load(Ordering::SeqCst) >= GIVE_UP
    }

    pub(crate) fn dropped(&self) -> bool {
        self.0.load(Ordering::SeqCst) == DROP
    }
}
