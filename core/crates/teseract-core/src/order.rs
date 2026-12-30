//! Locks that are only ever taken in one order, and that notice at once if they are not.
//!
//! The core is many threads around a handful of locks. If one thread has the first and wants the second while another has
//! the second and wants the first, both wait forever, and so does everybody who comes later. The same happens to a thread
//! that calls outward with a lock and comes back to it by a long way round. Such a mistake hides until two things fall
//! together. With one order for all locks it cannot happen, and in builds with debug assertions, which all tests use, every
//! single use is checked: whoever takes a lock out of order panics there, long before it could hang.

use std::ops::{Deref, DerefMut};
use std::sync::{Condvar, Mutex, MutexGuard, PoisonError, TryLockError};
use std::time::Duration;

/// The locks of the core in their order: whoever has one may only take those below it.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
pub enum Rank {
    /// Whether work may begin or the core ends. Looks at everything.
    Gate,
    /// The names of the AIs. Asks who has a scene.
    Names,
    /// Scenes come to a recording, or it is deleted.
    Births,
    /// One scene, while it is changed, saved and told.
    Scene,
    /// Which scenes are in the memory.
    Scenes,
    /// Which scenes were read before.
    ScenesMet,
    /// Whose turn it is in a scene.
    Turn,
    /// Recordings in progress.
    Recorder,
    /// Recordings of other mods on their way in.
    Imports,
    /// The videos, for whoever wants to use them.
    ExportsHandle,
    /// The jobs of the videos.
    Exports,
    /// The background games.
    Workers,
    /// Cameras that a game watches.
    Watches,
    /// Open summaries.
    Summaries,
    /// Pictures and restart points on their way.
    Drawing,
    /// Resource packs on their way.
    Packs,
    /// The connected games.
    Players,
    /// What is known about restart points.
    Upkeep,
    /// Small things of the core that are only read or set.
    Facts,
    /// When the core ends, and its clock.
    Life,
    /// Starting a program, see [`crate::start`].
    Start,
    /// The log. Anybody may write a line at any time.
    Log,
}

/// A lock with its place in the order. A panic of somebody who had it does not count: nothing here is left half changed.
#[derive(Debug)]
pub struct Ordered<T> {
    rank: Rank,
    inner: Mutex<T>,
}

/// Having the lock.
#[derive(Debug)]
pub struct Held<'a, T> {
    inner: MutexGuard<'a, T>,
    // After `inner`: it counts until the lock is really free.
    note: Note,
}

impl<T> Ordered<T> {
    /// A lock for this.
    pub const fn new(rank: Rank, value: T) -> Self {
        Self { rank, inner: Mutex::new(value) }
    }

    /// Waits for the lock. The caller may only have locks that come before it.
    pub fn lock(&self) -> Held<'_, T> {
        let note = Note::new(self.rank, |last| last < self.rank);
        Held { inner: self.inner.lock().unwrap_or_else(PoisonError::into_inner), note }
    }

    /// The same for somebody who has others of the same rank already. Only one place in the program may do that, or two of
    /// them could wait for each other.
    pub fn lock_one_more(&self) -> Held<'_, T> {
        let note = Note::new(self.rank, |last| last <= self.rank);
        Held { inner: self.inner.lock().unwrap_or_else(PoisonError::into_inner), note }
    }

    /// The lock if it is free. Nobody waits, so the order does not matter.
    pub fn try_lock(&self) -> Option<Held<'_, T>> {
        let inner = match self.inner.try_lock() {
            Ok(inner) => inner,
            Err(TryLockError::Poisoned(error)) => error.into_inner(),
            Err(TryLockError::WouldBlock) => return None,
        };
        Some(Held { inner, note: Note::new(self.rank, |_| true) })
    }

    /// What is inside, for the only one who knows of the lock.
    pub fn get_mut(&mut self) -> &mut T {
        self.inner.get_mut().unwrap_or_else(PoisonError::into_inner)
    }
}

impl<T> Held<'_, T> {
    /// Gives the lock away until there is news, and takes it back.
    #[must_use]
    pub fn wait(self, news: &Condvar) -> Self {
        let Self { inner, note } = self;
        note.is_last();
        Self { inner: news.wait(inner).unwrap_or_else(PoisonError::into_inner), note }
    }

    /// The same, but at most this long.
    #[must_use]
    pub fn wait_at_most(self, news: &Condvar, time: Duration) -> Self {
        let Self { inner, note } = self;
        note.is_last();
        Self { inner: news.wait_timeout(inner, time).unwrap_or_else(PoisonError::into_inner).0, note }
    }
}

impl<T> Deref for Held<'_, T> {
    type Target = T;

    fn deref(&self) -> &T {
        &self.inner
    }
}

impl<T> DerefMut for Held<'_, T> {
    fn deref_mut(&mut self) -> &mut T {
        &mut self.inner
    }
}

/// Call this before waiting for somebody outside, such as a game: whoever has a lock then keeps everybody else waiting too,
/// maybe even the one who should answer.
#[track_caller]
pub fn has_no_lock() {
    #[cfg(debug_assertions)]
    {
        let held = held();
        assert!(held.is_empty(), "waits for somebody outside with the locks {held:?} (order of locks)");
    }
}

#[cfg(debug_assertions)]
thread_local! {
    /// The locks of this thread.
    static HELD: std::cell::RefCell<Vec<Rank>> = const { std::cell::RefCell::new(Vec::new()) };
}

/// A copy, so that whoever writes down what went wrong can take the lock of the log.
#[cfg(debug_assertions)]
fn held() -> Vec<Rank> {
    HELD.with_borrow(Vec::clone)
}

/// One entry in [`HELD`]. Nothing at all without debug assertions.
#[derive(Debug)]
struct Note {
    #[cfg(debug_assertions)]
    rank: Rank,
}

impl Note {
    #[track_caller]
    #[cfg_attr(not(debug_assertions), allow(unused_variables, clippy::missing_const_for_fn))]
    fn new(rank: Rank, fits: impl Fn(Rank) -> bool) -> Self {
        #[cfg(debug_assertions)]
        {
            let held = held();
            assert!(held.iter().all(|has| fits(*has)), "{rank:?} after {held:?} (order of locks)");
            HELD.with_borrow_mut(|held| held.push(rank));
            Self { rank }
        }
        #[cfg(not(debug_assertions))]
        Self {}
    }

    /// Whoever sleeps with other locks keeps those who should wake it waiting.
    #[track_caller]
    #[cfg_attr(not(debug_assertions), allow(clippy::unused_self, clippy::missing_const_for_fn))]
    fn is_last(&self) {
        #[cfg(debug_assertions)]
        {
            let held = held();
            assert!(held.len() == 1, "{:?} sleeps with {held:?} (order of locks)", self.rank);
        }
    }
}

#[cfg(debug_assertions)]
impl Drop for Note {
    fn drop(&mut self) {
        // While the thread ends, the list may be gone already.
        let _ = HELD.try_with(|held| {
            let mut held = held.borrow_mut();
            if let Some(at) = held.iter().rposition(|rank| *rank == self.rank) {
                held.remove(at);
            }
        });
    }
}

#[cfg(all(test, debug_assertions))]
mod tests {
    use std::panic::{AssertUnwindSafe, catch_unwind};
    use std::sync::Arc;
    use std::thread;

    use super::*;

    fn breaks(work: impl FnOnce()) -> bool {
        catch_unwind(AssertUnwindSafe(work)).is_err()
    }

    #[test]
    fn the_wrong_order_shows_without_hanging() {
        let (first, second) = (Ordered::new(Rank::Scene, 1), Ordered::new(Rank::Life, 2));
        {
            let one = first.lock();
            let two = second.lock();
            assert_eq!(*one + *two, 3);
            // Not freed in the order in which they were taken.
            drop(one);
            assert!(breaks(|| drop(first.lock())));
            drop(two);
        }
        // The same one again, which would hang forever.
        let held = second.lock();
        assert!(breaks(|| drop(second.lock())));
        assert!(breaks(|| drop(first.lock())));
        assert!(breaks(has_no_lock));
        assert!(second.try_lock().is_none());
        assert!(first.try_lock().is_some(), "who does not wait may try");
        drop(held);
        has_no_lock();
        drop(second.lock());
        // Several of one kind only where that is said.
        let third = Ordered::new(Rank::Scene, 3);
        let held = first.lock();
        assert!(breaks(|| drop(third.lock())));
        assert_eq!(*held + *third.lock_one_more(), 4);
    }

    #[test]
    fn waiting_for_news_gives_the_lock_away() {
        let shared = Arc::new((Ordered::new(Rank::Life, false), Condvar::new()));
        let other = Arc::clone(&shared);
        let thread = thread::spawn(move || {
            *other.0.lock() = true;
            other.1.notify_all();
        });
        let mut told = shared.0.lock();
        while !*told {
            told = told.wait_at_most(&shared.1, Duration::from_secs(1));
        }
        drop(told);
        assert!(thread.join().is_ok());
        let outer = Ordered::new(Rank::Gate, ());
        let _outer = outer.lock();
        assert!(breaks(|| drop(shared.0.lock().wait_at_most(&shared.1, Duration::ZERO))));
    }
}
