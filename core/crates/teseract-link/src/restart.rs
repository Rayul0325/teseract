//! Restart points: states along the way from which playing can begin.
//!
//! The core cannot look into a body, so it can only go on with a whole one. A restart point in the middle
//! of ticks 600 to 619 would lose the ticks up to 619, or play some twice. Therefore the core chooses the
//! ticks, and takes no others.

use std::collections::{BTreeSet, VecDeque};

use crate::{LinkError, MAX_STEP};

/// The ticks of one recording at which a restart point may be made.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RestartTicks(Vec<u64>);

impl RestartTicks {
    /// `ranges` are `(from_tick, to_tick)` of every `packets` and `own_actions`, in the order they were recorded.
    /// So both must be saved with every body.
    ///
    /// A tick is allowed if a body begins with it, everything recorded before that body ends before the tick, and
    /// everything recorded from there on begins with it or later.
    pub fn new(ranges: &[(u64, u64)]) -> Self {
        let mut lowest_after = u64::MAX;
        let mut begins: Vec<(u64, bool)> = ranges
            .iter()
            .rev()
            .map(|(from, _)| {
                lowest_after = lowest_after.min(*from);
                (*from, *from == lowest_after)
            })
            .collect();
        begins.reverse();
        let mut ends_before = None;
        let mut ticks = Vec::new();
        for ((from, first_of_rest), (_, to)) in begins.into_iter().zip(ranges) {
            if first_of_rest && ends_before.is_none_or(|end| end < from) {
                ticks.push(from);
            }
            ends_before = ends_before.max(Some(*to));
        }
        Self(ticks)
    }

    /// Whether `tick` is one of them.
    pub fn allows(&self, tick: u64) -> bool {
        self.0.binary_search(&tick).is_ok()
    }

    /// Where one is missing, for `make_restart_points`, if there should be about one for every `step` ticks. `has` are those
    /// that are there, wherever they are. From one to the next it may be half a step more. Tick 0 has the start state
    /// already.
    pub fn missing(&self, step: u64, has: &BTreeSet<u64>) -> Vec<u64> {
        let step = step.max(1);
        let (mut last, mut chosen) = (0_u64, Vec::new());
        loop {
            let wanted = last.saturating_add(step);
            let next = self.0.get(self.0.partition_point(|tick| *tick < wanted));
            let far = wanted.saturating_add(step / 2).max(next.copied().unwrap_or(0));
            last = match (has.range(last + 1..=far).next_back(), next) {
                (Some(there), _) => *there,
                (None, Some(next)) => {
                    chosen.push(*next);
                    *next
                }
                (None, None) => return chosen,
            };
        }
    }
}

/// The core's end of one `make_restart_points`: takes in exactly the states it asked for.
#[derive(Debug)]
pub struct RestartIntake {
    wanted: VecDeque<u64>,
    body: Vec<u8>,
}

impl RestartIntake {
    /// Begins an order. Send the returned ticks. Fails if one is not allowed.
    pub fn new(allowed: &RestartTicks, mut ticks: Vec<u64>) -> Result<(Self, Vec<u64>), LinkError> {
        ticks.sort_unstable();
        ticks.dedup();
        if let Some(wrong) = ticks.iter().find(|tick| !allowed.allows(**tick)) {
            return Err(LinkError::BadMessage(format!("tick {wrong} is in the middle of a body")));
        }
        Ok((Self { wanted: ticks.iter().copied().collect(), body: Vec::new() }, ticks))
    }

    /// A `restart_point` of this order arrived. Returns the state once it is complete.
    ///
    /// Any tick but the next one of the order is an error. Send `cancel` and forget the order: the points that were
    /// complete are good, and the recording plays without the others.
    pub fn take(&mut self, tick: u64, more: bool, piece: &[u8]) -> Result<Option<(u64, Vec<u8>)>, LinkError> {
        if self.wanted.front() != Some(&tick) {
            return Err(LinkError::BadMessage(format!("nobody asked for a restart point at {tick}")));
        }
        if self.body.len() + piece.len() > MAX_STEP {
            return Err(LinkError::BadMessage(format!("the restart point at {tick} is too large")));
        }
        self.body.extend_from_slice(piece);
        if more {
            return Ok(None);
        }
        self.wanted.pop_front();
        Ok(Some((tick, std::mem::take(&mut self.body))))
    }

    /// Every one is here.
    pub fn is_complete(&self) -> bool {
        self.wanted.is_empty()
    }
}
