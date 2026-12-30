//! Restart points: states to jump to, about one for every 30 seconds of a recording. Without them the editor has to play
//! from the last state before the place the person wants to see, which takes seconds in a long recording.
//!
//! A recording gets them while it is made. Where some are missing, the user's game keeps them as it comes by, and hidden
//! games make them when they have nothing else to do. No game is ever started for it. Every recording gets its turn as
//! long as something is missing, a few points at a time, so that an AI that needs the game does not wait long. Nobody waits
//! for the points, so they are no reason for the core to stay either. While a person records or is at a scene, nothing is
//! made, and in between the game rests: the person's game needs the computer more.

use std::collections::{BTreeSet, HashMap, HashSet};
use std::sync::{Arc, Weak};
use std::thread;
use std::time::{Duration, Instant};

use teseract_core::order::{self, Held, Ordered, Rank};
use teseract_core::{AiName, Error, RecordingId, RecordingInfo, RecordingState};
use teseract_link::{Game, RestartIntake, RestartTicks, ToGame};
use teseract_workers::{Ask, Lease, Ticket, VersionLine, Wide, Work};

use crate::games::ask_while;
use crate::service::Core;

/// In ticks.
const EVERY: u64 = 600;
/// The same for a land so wide that each takes some ten megabytes on the disk.
const EVERY_WIDE: u64 = 3000;
/// How many a game makes before others can have it.
const AT_ONCE: usize = 5;
/// After so many failures in a row, none of which made a single point, a recording is left as it is until the next core.
const TRIES: u32 = 3;
/// How long a game may take for them. One that hangs is ended earlier, which also ends this.
const LONG: Duration = Duration::from_secs(600);
/// A game that was idle a moment ago is there at once, or somebody else got it.
const PATIENCE: Duration = Duration::from_secs(5);

/// After each order the game rests for so many times as long as the order took, but within these limits.
const REST: u32 = 2;
const SHORTEST_REST: Duration = Duration::from_millis(500);
const LONGEST_REST: Duration = Duration::from_secs(60);
/// How often it looks whether a person needs the computer now.
const LOOK: Duration = Duration::from_millis(200);

/// The same between two orders. If it takes longer, somebody else has the game now.
const READY: Duration = Duration::from_secs(1);

/// What is known about the restart points of all recordings.
pub(crate) struct Upkeep(Ordered<State>);

impl Default for Upkeep {
    fn default() -> Self {
        Self(Ordered::new(Rank::Upkeep, State::default()))
    }
}

#[derive(Default)]
struct State {
    has_thread: bool,
    /// Recordings that somebody just made or looked at. The last one goes first.
    first: Vec<RecordingId>,
    complete: HashSet<RecordingId>,
    failures: HashMap<RecordingId, u32>,
    /// For the recordings of these versions there is nothing left to do, if their land is not wider.
    settled: HashMap<VersionLine, Wide>,
    /// Goes up when there may be something new to do.
    asked: u64,
}

/// What to make next.
struct Todo {
    recording: RecordingId,
    mc_version: String,
    ticks: Vec<u64>,
}

impl State {
    fn has_settled(&self, line: &VersionLine, wide: Wide) -> bool {
        self.settled.get(line).is_some_and(|settled| *settled >= wide)
    }
}

impl Upkeep {
    fn state(&self) -> Held<'_, State> {
        self.0.lock()
    }
}

impl Core {
    /// A recording ended, or somebody looks at it. Only a note: whoever calls this may have locks, such as the one of the
    /// recorder. The clock of the core begins the work.
    pub(crate) fn wants_restart_points(&self, recording: RecordingId) {
        {
            let mut state = self.upkeep.state();
            state.first.retain(|other| *other != recording);
            state.first.push(recording);
        }
        self.look_for_upkeep();
    }

    /// There may be recordings that nobody looked at yet, such as one from the trash.
    pub(crate) fn look_for_upkeep(&self) {
        {
            let mut state = self.upkeep.state();
            state.settled.clear();
            state.asked += 1;
        }
        self.wake();
    }

    /// Whether anybody is there for whom hidden games may go on. The points themselves do not count.
    fn may_do_upkeep(&self) -> bool {
        !self.is_closing() && !self.is_outdated() && self.has_company() && !self.is_person_busy()
    }

    /// Whether a person needs the power of the computer: they record, or they are at a scene.
    fn is_person_busy(&self) -> bool {
        self.recorder.is_active() || self.players.is_playing()
    }

    /// Begins to make what is missing if a hidden game has nothing to do. Only the clock calls this, now and then: it looks
    /// at everything, so nobody may have a lock.
    pub(crate) fn upkeep(&self) {
        let idle = self.workers.idle_lines();
        if idle.is_empty() || !self.may_do_upkeep() {
            return;
        }
        let mut state = self.upkeep.state();
        if state.has_thread || idle.iter().all(|(line, wide)| state.has_settled(line, *wide)) {
            return;
        }
        let core = self.arc().map(|core| Arc::downgrade(&core)).unwrap_or_default();
        let begun = thread::Builder::new().name("upkeep".to_owned()).spawn(move || {
            while core.upgrade().is_some_and(|core| core.has_more_upkeep()) {
                let begun = Instant::now();
                if !make_some(&core) {
                    break;
                }
                // The computer has other things to do as well.
                let until = Instant::now() + (begun.elapsed() * REST).clamp(SHORTEST_REST, LONGEST_REST);
                while Instant::now() < until && core.upgrade().is_some_and(|core| core.may_do_upkeep()) {
                    thread::sleep(LOOK);
                }
            }
            if let Some(core) = core.upgrade() {
                core.upkeep.state().has_thread = false;
            }
        });
        state.has_thread = begun.is_ok();
    }

    fn has_more_upkeep(&self) -> bool {
        // A game says that it is ready a moment after its answer.
        let until = Instant::now() + READY;
        while self.may_do_upkeep() {
            if !self.workers.idle_lines().is_empty() {
                return true;
            }
            if Instant::now() >= until {
                return false;
            }
            thread::sleep(Duration::from_millis(20));
        }
        false
    }

    /// What an idle game can do now. `None` if there is nothing.
    fn next_points(&self) -> Option<Todo> {
        for (line, wide) in self.workers.idle_lines() {
            let asked = {
                let state = self.upkeep.state();
                if state.has_settled(&line, wide) {
                    continue;
                }
                state.asked
            };
            for info in self.without_points(&line) {
                // The game has no memory for it. Nobody waits for the points, so they come when a game is there that has.
                if !wide.holds(self.land_of(info.id)) {
                    continue;
                }
                match self.missing_points(info.id) {
                    Ok(ticks) if ticks.is_empty() => {
                        self.upkeep.state().complete.insert(info.id);
                    }
                    Ok(mut ticks) => {
                        ticks.truncate(AT_ONCE);
                        return Some(Todo { recording: info.id, mc_version: info.mc_version, ticks });
                    }
                    Err(error) => self.points_failed(info.id, &error),
                }
            }
            let mut state = self.upkeep.state();
            // Unless something new came while this looked.
            if state.asked == asked {
                state.settled.insert(line, wide);
            }
        }
        None
    }

    /// The recordings of these versions that may still need some, the most urgent first.
    fn without_points(&self, line: &VersionLine) -> Vec<RecordingInfo> {
        let mut all = self.store.recordings().unwrap_or_default().items;
        let state = self.upkeep.state();
        let failures = |id: &RecordingId| state.failures.get(id).copied().unwrap_or(0);
        all.retain(|info| {
            matches!(info.state, RecordingState::Finished | RecordingState::Recovered)
                && VersionLine::of(&info.mc_version) == *line
                && !state.complete.contains(&info.id)
                && failures(&info.id) < TRIES
        });
        all.sort_by_key(|info| {
            let wanted = state.first.iter().position(|id| *id == info.id);
            // One that failed lets the others go first.
            (failures(&info.id), std::cmp::Reverse(wanted), std::cmp::Reverse(info.created_at))
        });
        all
    }

    fn missing_points(&self, recording: RecordingId) -> Result<Vec<u64>, Error> {
        let (allowed, has) = self.points_of(recording)?;
        let (whole, stored) = self.store.read_game(recording)?.largest_start();
        let every = if crate::drawing::is_packed(whole, stored) { EVERY_WIDE } else { EVERY };
        Ok(allowed.missing(every, &has))
    }

    /// Where a recording can have some, and where it has some.
    fn points_of(&self, recording: RecordingId) -> Result<(RestartTicks, BTreeSet<u64>), Error> {
        let reader = self.store.read_game(recording)?;
        let ranges: Vec<_> = reader
            .ranges()?
            .iter()
            .filter(|range| range.kind != teseract_store::ChunkKind::Start)
            .map(|range| (range.tick, range.to_tick))
            .collect();
        let has = reader.starts().into_iter().map(|(tick, _)| tick).collect();
        Ok((RestartTicks::new(&ranges), has))
    }

    /// `keep_restart_point`: the user's game plays a recording and came by a place where a point would help the next time. An
    /// error says why it is not wanted.
    pub(crate) fn keep_point(
        &self,
        game: &Game,
        id: u64,
        recording: RecordingId,
        tick: u64,
    ) -> Result<(), Error> {
        crate::replay::check_version(&self.store.recording(recording)?, game)?;
        let (allowed, has) = self.points_of(recording)?;
        if has.contains(&tick) {
            return Err(Error::internal(format!("there is a restart point at {tick} already")));
        }
        let (intake, _) = RestartIntake::new(&allowed, vec![tick]).map_err(Error::internal)?;
        self.drawing.expect_kept_point((game.id(), id), recording, intake);
        Ok(())
    }

    fn points_failed(&self, recording: RecordingId, error: &Error) {
        // Deleted meanwhile.
        if self.store.recording(recording).is_err() {
            return;
        }
        let failures = {
            let mut state = self.upkeep.state();
            let failures = state.failures.entry(recording).or_default();
            *failures += 1;
            *failures
        };
        let after = if failures >= TRIES { ", no more tries" } else { "" };
        self.log.line(format!("restart points of {recording}: {error}{after}"));
    }

    fn order_points(&self, lease: &Lease, recording: RecordingId, ticks: Vec<u64>) -> Result<(), Error> {
        let game = self.players.find(lease.game()).ok_or_else(|| Error::internal("the game is gone"))?;
        let (allowed, _) = self.points_of(recording)?;
        let (intake, ticks) = RestartIntake::new(&allowed, ticks).map_err(Error::internal)?;
        let mut key = None;
        let make = |id| {
            // Known before the game can answer.
            key = Some((game.id(), id));
            self.drawing.expect_points((game.id(), id), recording, intake);
            ToGame::MakeRestartPoints { id, recording_id: recording, ticks }
        };
        let result = ask_while(&game, LONG, make, Vec::new(), || self.may_do_upkeep());
        if let Some(key) = key {
            self.drawing.forget_points(key);
        }
        result.map(|_| ())
    }
}

/// Has an idle game make a few points. False if there is nothing to do, or no game for it any more.
fn make_some(weak: &Weak<Core>) -> bool {
    order::has_no_lock();
    let Some(core) = weak.upgrade() else { return false };
    let Some(Todo { recording, mc_version, ticks }) = core.next_points() else { return false };
    let Ok(who) = AiName::new("teseract") else { return false };
    let land = core.land_of(recording);
    let asked = core
        .workers
        .ask(Ask { work: Work::Upkeep, who, mc_version, recording, graphics: None, land }, Arc::new(()));
    let Some(lease) = asked.ok().and_then(|ticket: Ticket| ticket.wait_for(PATIENCE)?.ok()) else {
        return false;
    };
    let result = core.order_points(&lease, recording, ticks.clone());
    let broke = lease.check().is_err();
    drop(lease);
    if !core.may_do_upkeep() {
        // It was called off, which says nothing about the recording.
        return false;
    }
    // What arrived is good, whatever came after it.
    let left = core.missing_points(recording);
    let made_some = left.is_ok_and(|left| ticks.iter().any(|tick| !left.contains(tick)));
    match result {
        _ if made_some => {
            core.upkeep.state().failures.remove(&recording);
        }
        Err(error) => core.points_failed(recording, &error),
        Ok(()) => core.points_failed(recording, &Error::internal("the game made none")),
    }
    !broke
}
