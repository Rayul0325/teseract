//! A recording that arrives whole, whatever happens to the link.
//!
//! The game numbers every step and keeps it until the core says it is on the disk. After a break the core
//! says which number it wants next. Both halves are plain bookkeeping without threads or clocks, so that the
//! Java side can be written the same way and tests can try every order of events.

use std::collections::{HashMap, HashSet, VecDeque};
use std::time::{Duration, Instant};

use teseract_core::{Actor, ClientId, RecordingId, RecordingState};

use crate::{BadMessage, PIECE, RecordingEvent, ToCore, ToGame};

/// How long a game that quits waits for the acknowledgement of its last step and for its resource packs, before
/// it says goodbye anyway.
pub const LEAVE_WAIT: Duration = Duration::from_secs(10);

/// The largest body of one step, all its pieces together. A larger one ends the recording.
pub const MAX_STEP: usize = 256 << 20;

/// The game's half: what the core does not have safely yet.
///
/// [`Outbox::push`] never waits, so the thread that runs the game may call it. When the link is slow or
/// gone, steps pile up here, up to `limit` bytes. After that nothing more fits: see [`OutboxFull`].
#[derive(Debug)]
pub struct Outbox {
    recording_id: RecordingId,
    steps: VecDeque<(RecordingEvent, Vec<u8>)>,
    /// The number of the first step in `steps`.
    first: u64,
    /// The number of the next step to send.
    next: u64,
    bytes: usize,
    limit: usize,
    piece: usize,
    /// Set once the last step is in: nothing may follow.
    closed: bool,
}

/// The core has been away or slow for so long that the memory set aside is used up. The recording ends here:
/// the outbox has already added a last step (`stopped` with `complete: false`). Tell the player.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct OutboxFull;

impl Outbox {
    /// What one step costs besides its body.
    const STEP: usize = 256;

    /// `limit` in bytes. A 60-second break with a new start state needs about 30 MB; [`MAX_STEP`] is a good value.
    pub const fn new(recording_id: RecordingId, limit: usize) -> Self {
        Self {
            recording_id,
            steps: VecDeque::new(),
            first: 0,
            next: 0,
            bytes: 0,
            limit,
            piece: PIECE,
            closed: false,
        }
    }

    /// Cuts bodies into smaller pieces than usual, for tests.
    #[doc(hidden)]
    #[must_use]
    pub const fn with_pieces_of(mut self, bytes: usize) -> Self {
        self.piece = bytes;
        self
    }

    /// The recording.
    pub const fn recording_id(&self) -> RecordingId {
        self.recording_id
    }

    /// Adds a step with its whole body, and cuts a large one into pieces. They go in together, so nothing can come
    /// between them. `now` is the present tick and is only used when the outbox is full.
    /// Steps after the last one of a recording are ignored.
    pub fn push(&mut self, event: RecordingEvent, body: Vec<u8>, now: u64) -> Result<(), OutboxFull> {
        if self.closed {
            return Ok(());
        }
        let last = event.is_last();
        let size = body.len() + body.len().div_ceil(self.piece).max(1) * Self::STEP;
        // The last step always fits, or the recording could never end.
        if !last && self.bytes + size > self.limit {
            self.add(RecordingEvent::Stopped { tick: now, by: Actor::Human, complete: false }, Vec::new());
            self.closed = true;
            return Err(OutboxFull);
        }
        if event.can_be_cut() && body.len() > self.piece {
            let mut pieces = body.chunks(self.piece).peekable();
            while let Some(piece) = pieces.next() {
                self.add(event.clone().with_more(pieces.peek().is_some()), piece.to_vec());
            }
        } else {
            self.add(event.with_more(false), body);
        }
        self.closed = last;
        Ok(())
    }

    fn add(&mut self, event: RecordingEvent, body: Vec<u8>) {
        self.bytes += body.len() + Self::STEP;
        self.steps.push_back((event, body));
    }

    /// The next step to send, if any. It stays in the outbox.
    pub fn next_unsent(&mut self) -> Option<(ToCore, Vec<u8>)> {
        let (event, body) = self.steps.get(usize::try_from(self.next - self.first).ok()?)?;
        let step =
            ToCore::Recording { recording_id: self.recording_id, seq: self.next, event: event.clone() };
        self.next += 1;
        Some((step, body.clone()))
    }

    /// The core answered with `recording_ack`.
    pub fn acked(&mut self, next: u64, resend: bool) {
        while self.first < next
            && let Some((_, body)) = self.steps.pop_front()
        {
            self.bytes -= body.len() + Self::STEP;
            self.first += 1;
        }
        self.next = if resend { self.first } else { self.next.max(self.first) };
    }

    /// The link broke and is back. Nothing is sent before the core answers `recording_continue`, and that answer
    /// comes here.
    pub fn reconnected(&mut self, next: u64) {
        self.acked(next, true);
    }

    /// The core answered with `recording_ended`: it has everything it will ever take. Stop recording, and tell the
    /// player unless the recording was already stopped here.
    pub fn ended(&mut self) {
        self.acked(u64::MAX, false);
        self.closed = true;
    }

    /// Everything was sent and is safe, the last step included. A game that quits waits for this, for at most
    /// [`LEAVE_WAIT`].
    pub fn is_done(&self) -> bool {
        self.closed && self.steps.is_empty()
    }

    /// Bytes kept at the moment.
    pub const fn bytes(&self) -> usize {
        self.bytes
    }
}

/// What to do with a step that arrived.
#[derive(Debug, Clone, PartialEq)]
pub enum Arrival {
    /// The next step, with its whole body. Keep it under the number of the message that completed it.
    New(RecordingEvent, Vec<u8>),
    /// A piece of a body that is not complete yet. Nothing to do.
    Piece,
    /// It is here already, or belongs to a recording that ended. Forget it.
    Duplicate,
    /// Something before it is missing. Send this answer.
    Gap(Ack),
    /// This recording cannot go on: the same step is missing again, or a body is too large. It is not open any more.
    /// Save it as `recovered` and answer with [`Inbox::ended`].
    GiveUp,
    /// Nobody opened this recording, or it belongs to another game. Answer with [`Inbox::ended`].
    Unknown,
}

/// The `recording_ack` to send.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Ack {
    /// The recording.
    pub recording_id: RecordingId,
    /// The first number that is not on the disk.
    pub next: u64,
    /// Whether the game must send everything from there again.
    pub resend: bool,
}

impl From<Ack> for ToGame {
    fn from(ack: Ack) -> Self {
        Self::RecordingAck { recording_id: ack.recording_id, next: ack.next, resend: ack.resend }
    }
}

/// The answer to `recording_continue`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Continue {
    /// Go on. Send this.
    From(Ack),
    /// It ended while this core was running, or it belongs to another game. Answer with [`Inbox::ended`].
    Ended,
    /// This core never saw it. If it is among the saved ones (or in the trash), answer with [`Inbox::ended`]. If
    /// nobody ever heard of it, the last core ended before the first step was on the disk, but the game still
    /// has everything: answer with [`Inbox::from_the_start`].
    Unknown,
}

/// A request to send again.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Asked {
    No,
    /// Steps that were on their way already may still come.
    Waiting,
    /// The game began again. Another gap means that it does not have the step.
    Again,
}

#[derive(Debug)]
struct Open {
    /// `None` after a restart of the core: whoever knows the id may go on with it.
    owner: Option<ClientId>,
    /// The number that must come next.
    next: u64,
    /// The number after the last complete step.
    whole: u64,
    /// Everything below it is on the disk. Never above `whole`.
    saved: u64,
    /// The last step is here. All that is missing is the disk.
    complete: bool,
    /// The body that is not complete yet.
    partial: Option<(RecordingEvent, Vec<u8>)>,
    /// Set while its game is away.
    away_since: Option<Instant>,
    asked: Asked,
}

impl Open {
    const fn new(owner: Option<ClientId>, saved: u64, away_since: Option<Instant>) -> Self {
        Self {
            owner,
            next: saved,
            whole: saved,
            saved,
            complete: false,
            partial: None,
            away_since,
            asked: Asked::No,
        }
    }
}

/// The core's half: every recording in progress, and which step comes next.
///
/// Many calls return recordings that end here because something went wrong. They are not open any more:
/// save each as `recovered` with what came before, and tell the game with [`Inbox::ended`] if it is there.
///
/// Once the last step has arrived (`stopped` or `cancelled`), nothing can go wrong with the link any more. Such a
/// recording is in none of these lists and stays open until the program has saved it and calls
/// [`Inbox::closed`].
#[derive(Debug, Default)]
pub struct Inbox {
    open: HashMap<RecordingId, Open>,
    /// The ones that ended while this core was running. Steps that were still on their way are ignored.
    over: HashSet<RecordingId>,
}

impl Inbox {
    /// A recording that was still open when the core ended. `saved` is the first number that is not on the disk.
    /// It waits for its game from `now` on.
    pub fn restore(&mut self, recording_id: RecordingId, saved: u64, now: Instant) {
        self.open.insert(recording_id, Open::new(None, saved, Some(now)));
    }

    /// A `recording` step arrived. `started` opens the recording.
    pub fn arrived(
        &mut self,
        from: ClientId,
        recording_id: RecordingId,
        seq: u64,
        event: RecordingEvent,
        body: Vec<u8>,
    ) -> Arrival {
        if self.over.contains(&recording_id) {
            return Arrival::Duplicate;
        }
        if seq == 0 && matches!(event, RecordingEvent::Started { .. }) {
            self.open.entry(recording_id).or_insert(Open::new(Some(from), 0, None));
        }
        let Some(open) = self.open.get_mut(&recording_id) else { return Arrival::Unknown };
        if open.owner.is_some_and(|owner| owner != from) {
            return Arrival::Unknown;
        }
        // Nothing can follow the last step.
        if open.complete {
            return Arrival::Duplicate;
        }
        open.owner = Some(from);
        open.away_since = None;
        if open.asked == Asked::Waiting && seq == open.saved {
            open.asked = Asked::Again;
        }
        if seq < open.next {
            return Arrival::Duplicate;
        }
        if seq > open.next {
            return match open.asked {
                Asked::No => {
                    open.asked = Asked::Waiting;
                    Arrival::Gap(Ack { recording_id, next: open.saved, resend: true })
                }
                Asked::Waiting => Arrival::Duplicate,
                Asked::Again => {
                    self.end(recording_id);
                    Arrival::GiveUp
                }
            };
        }
        open.next += 1;
        open.asked = Asked::No;

        let more = event.more();
        let event = event.with_more(false);
        let body = match open.partial.take() {
            Some((same, mut start)) if same == event => {
                start.extend_from_slice(&body);
                start
            }
            // Anything else means that the last body was never finished: it is dropped as a whole.
            _ => body,
        };
        if body.len() > MAX_STEP {
            self.end(recording_id);
            return Arrival::GiveUp;
        }
        if more {
            open.partial = Some((event, body));
            return Arrival::Piece;
        }
        open.whole = open.next;
        open.complete = event.is_last();
        Arrival::New(event, body)
    }

    fn end(&mut self, recording_id: RecordingId) {
        self.open.remove(&recording_id);
        self.over.insert(recording_id);
    }

    /// Only recordings that still miss something. One whose last step is here waits for [`Inbox::closed`].
    fn end_all(&mut self, which: impl Fn(&Open) -> bool) -> Vec<RecordingId> {
        let ended: Vec<_> =
            self.open.extract_if(|_, open| !open.complete && which(open)).map(|(id, _)| id).collect();
        self.over.extend(&ended);
        ended
    }

    /// Something unusable arrived. If it was, or may have been, a step of a recording, that recording cannot go on:
    /// the same bytes would only come again, and everything after them would wait forever. Returns what ends.
    ///
    /// If the message does not say which recording it belongs to, it is the one this game is making.
    #[must_use]
    pub fn bad_message(&mut self, from: ClientId, bad: &BadMessage) -> Vec<RecordingId> {
        if !bad.kind.is_empty() && bad.kind != "recording" {
            return Vec::new();
        }
        if let Some(id) = bad.recording_id {
            let theirs = self
                .open
                .get(&id)
                .is_some_and(|open| !open.complete && open.owner.is_none_or(|owner| owner == from));
            return if theirs { self.refuse(id).into_iter().collect() } else { Vec::new() };
        }
        self.end_all(|open| open.owner == Some(from))
    }

    /// The core cannot use a step for good, for example because its body makes no sense, or cannot save the end.
    /// Returns the recording if it was still open.
    #[must_use]
    pub fn refuse(&mut self, recording_id: RecordingId) -> Option<RecordingId> {
        let was_open = self.open.contains_key(&recording_id);
        self.end(recording_id);
        was_open.then_some(recording_id)
    }

    /// Every step below `next` is on the disk now. The answer never points into the middle of a body, so a core that
    /// starts anew never has half of one.
    pub fn saved(&mut self, recording_id: RecordingId, next: u64) -> Option<Ack> {
        let open = self.open.get_mut(&recording_id)?;
        open.saved = next.clamp(open.saved, open.whole);
        Some(Ack { recording_id, next: open.saved, resend: false })
    }

    /// The number after the last complete step.
    pub fn next(&self, recording_id: RecordingId) -> Option<u64> {
        self.open.get(&recording_id).map(|open| open.whole)
    }

    /// A `recording_continue` arrived. The game sends everything from the answer on; what is here but not on the
    /// disk yet comes as a duplicate.
    pub fn continues(&mut self, from: ClientId, recording_id: RecordingId) -> Continue {
        if self.over.contains(&recording_id) {
            return Continue::Ended;
        }
        let Some(open) = self.open.get_mut(&recording_id) else { return Continue::Unknown };
        if open.owner.is_some_and(|owner| owner != from) {
            return Continue::Ended;
        }
        open.owner = Some(from);
        open.away_since = None;
        open.asked = Asked::No;
        Continue::From(Ack { recording_id, next: open.saved, resend: false })
    }

    /// Asks for every step from number 0 on.
    pub const fn from_the_start(recording_id: RecordingId) -> Ack {
        Ack { recording_id, next: 0, resend: false }
    }

    /// The link to this game ended. It may come back.
    pub fn link_lost(&mut self, game: ClientId, now: Instant) {
        for open in self.open.values_mut().filter(|open| open.owner == Some(game)) {
            open.away_since.get_or_insert(now);
        }
    }

    /// The game said goodbye and will not come back. Returns the recordings whose last step never came.
    #[must_use]
    pub fn left(&mut self, game: ClientId) -> Vec<RecordingId> {
        self.end_all(|open| open.owner == Some(game))
    }

    /// Returns the recordings whose game has been away for `wait`. Call it when [`Inbox::next_check`] says.
    #[must_use]
    pub fn overdue(&mut self, now: Instant, wait: Duration) -> Vec<RecordingId> {
        self.end_all(|open| open.away_since.is_some_and(|since| now.duration_since(since) >= wait))
    }

    /// When the next recording becomes overdue. `None`: no game is away, so there is nothing to wake up for.
    pub fn next_check(&self, wait: Duration) -> Option<Instant> {
        self.open
            .values()
            .filter(|open| !open.complete)
            .filter_map(|open| open.away_since)
            .min()
            .map(|since| since + wait)
    }

    /// The last step came and all of the recording is on the disk. Returns the last acknowledgement, for which the
    /// game waits before it quits.
    pub fn closed(&mut self, recording_id: RecordingId) -> Option<Ack> {
        let next = self.open.get(&recording_id)?.whole;
        self.end(recording_id);
        Some(Ack { recording_id, next, resend: false })
    }

    /// The answer for a recording that is not open any more.
    pub const fn ended(recording_id: RecordingId, state: RecordingState) -> ToGame {
        ToGame::RecordingEnded { recording_id, state }
    }
}
