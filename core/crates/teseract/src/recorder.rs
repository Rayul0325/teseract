//! Taking in recordings: from the steps a game sends to the files, whatever breaks in between.
//!
//! [`Inbox`] knows which step comes next, [`RecordingWriter`] writes. This joins the two, ends recordings whose game
//! does not come back, and tries again what a disk refused.

use std::collections::HashMap;
use std::sync::{Arc, Condvar, Mutex, PoisonError};
use std::time::{Duration, Instant};

use teseract_core::order::{Held, Ordered, Rank};
use teseract_core::{
    BlockChange, Error, Language, RecordingId, RecordingState, Settings, TickSummary, Words,
};
use teseract_link::{
    Arrival, BadMessage, Continue, Game, Inbox, RecordingEvent, SummaryRow, ToGame, decode_summary,
};
use teseract_store::{Chunk, ChunkKind, NewRecording, RecordingWriter, StepData, Store};

/// Between two tries to end a recording that the disk refused to save.
const AGAIN: Duration = Duration::from_secs(5);
/// How often a normal end is tried if the disk is not the reason. After that, everything that is on the disk already
/// is kept without the rest.
const NORMAL_TRIES: u32 = 12;
/// After this many tries the files are left as they are. The next core takes care of them.
const ALL_TRIES: u32 = 60;
/// How long the core keeps what the disk refuses after the game has gone. While the game is there, it keeps it for as
/// long as it takes: the player was told so.
const ALONE: Duration = Duration::from_secs(300);

/// Who hears about recordings. Called with the lock of the recorder held: only pass it on.
pub(crate) trait Listener: Send + Sync {
    /// A recording began, was paused, got a marker, or ended.
    fn recordings_changed(&self);
    /// It ended and can be played.
    fn recording_ended(&self, id: RecordingId, state: RecordingState);
    fn log(&self, line: &str);
}

pub(crate) struct Recorder {
    store: Store,
    listener: Arc<dyn Listener>,
    state: Ordered<State>,
    ended: Condvar,
    /// The language of the player's game, once it has said it.
    speaks: Mutex<Option<String>>,
}

#[derive(Default)]
struct State {
    inbox: Inbox,
    writers: HashMap<RecordingId, Live>,
    endings: Vec<Ending>,
    /// Recordings of an earlier core whose game was not back yet, and the step from which it sends again.
    waiting: HashMap<RecordingId, u64>,
}

/// A recording in progress.
struct Live {
    writer: RecordingWriter,
    acked: u64,
    /// The last trouble with the disk, so that it is told only once.
    problem: Option<Error>,
    /// It was said in the log that the summary has ended before the recording.
    summary_is_over: bool,
    /// The present link to its game.
    game: Arc<Game>,
}

/// How a recording ends.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum How {
    Finish,
    Recover,
    Cancel,
}

/// One that could not be saved at the first try.
struct Ending {
    id: RecordingId,
    how: How,
    writer: Option<RecordingWriter>,
    tries: u32,
    next: Instant,
    /// The last step arrived, so the game waits for its acknowledgement.
    complete: bool,
    /// Why it is not saved. The game was told, so it wants to hear when that is over.
    problem: Option<Error>,
    game: Option<Arc<Game>>,
    /// Since when its game is not there.
    alone_since: Option<Instant>,
}

/// What to do with an end that failed.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Next {
    Again,
    /// Without the rest, which is not coming.
    WithoutTheRest,
    GiveUp,
}

/// `waits`: the disk refuses data that is only in memory. `alone`: how long the game has been gone.
fn next(how: How, tries: u32, waits: bool, alone: Option<Duration>) -> Next {
    if waits {
        return if alone.is_some_and(|alone| alone >= ALONE) { Next::GiveUp } else { Next::Again };
    }
    match tries {
        ALL_TRIES.. => Next::GiveUp,
        NORMAL_TRIES.. if how == How::Finish => Next::WithoutTheRest,
        _ => Next::Again,
    }
}

/// What `status` tells about a recording in progress.
#[derive(Debug, Clone, serde::Serialize)]
pub(crate) struct Active {
    pub recording_id: RecordingId,
    pub name: String,
    pub state: RecordingState,
    pub duration_ticks: u64,
    /// Such as a full disk.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub problem: Option<teseract_core::ErrorBody>,
}

fn send(game: &Game, message: &ToGame) {
    // A game that is gone hears it again after it comes back.
    let _ = game.send(message, Vec::new());
}

/// What the user has to know soon: nobody looks into the log while playing.
fn tell_problem(game: &Game, id: RecordingId, problem: Option<&Error>, lang: Language) {
    let problem = problem.map(|error| error.body(lang));
    send(game, &ToGame::RecordingProblem { recording_id: id, problem });
}

impl Recorder {
    /// Finds the recordings that the last core left unfinished. They wait for their games from now on.
    pub(crate) fn open(store: Store, listener: Arc<dyn Listener>) -> Self {
        let mut state = State::default();
        let now = Instant::now();
        match store.interrupted_recordings() {
            Ok(all) => {
                for one in all {
                    let id = one.info.id;
                    match one.position {
                        Ok(position) => {
                            state.inbox.restore(id, position.step, now);
                            state.waiting.insert(id, position.step);
                        }
                        Err(error) => {
                            listener.log(&format!("the recording {id} cannot go on: {error}"));
                            state.endings.push(Ending::now(id, How::Recover, None, None));
                        }
                    }
                }
            }
            Err(error) => listener.log(&format!("unfinished recordings cannot be looked for: {error}")),
        }
        Self {
            store,
            listener,
            state: Ordered::new(Rank::Recorder, state),
            ended: Condvar::new(),
            speaks: Mutex::default(),
        }
    }

    fn state(&self) -> Held<'_, State> {
        self.state.lock()
    }

    /// Whether there is a recording in progress, waiting for its game, or not saved yet.
    pub(crate) fn is_active(&self) -> bool {
        let state = self.state();
        !state.writers.is_empty()
            || !state.endings.is_empty()
            || state.inbox.next_check(Duration::ZERO).is_some()
    }

    /// Recordings in progress, for `status`.
    pub(crate) fn active(&self, lang: Language) -> Vec<Active> {
        let state = self.state();
        let mut all: Vec<_> = state
            .writers
            .iter()
            .filter_map(|(id, live)| {
                let info = self.store.recording(*id).ok()?;
                Some(Active {
                    recording_id: *id,
                    name: info.name,
                    state: info.state,
                    duration_ticks: info.duration_ticks,
                    problem: live.writer.problem().map(|error| error.body(lang)),
                })
            })
            .collect();
        all.sort_by_key(|one| one.recording_id);
        all
    }

    // What games say

    /// One step arrived.
    pub(crate) fn step(
        &self,
        game: &Arc<Game>,
        id: RecordingId,
        seq: u64,
        event: RecordingEvent,
        body: Vec<u8>,
    ) {
        let mut state = self.state();
        if matches!(event, RecordingEvent::Started { .. })
            && state.inbox.next(id).is_none()
            && let Some(over) = self.saved_state(id)
        {
            // It ended with an earlier core.
            send(game, &Inbox::ended(id, over));
            return;
        }
        match state.inbox.arrived(game.id(), id, seq, event, body) {
            Arrival::New(event, body) => {
                if let Err(error) = self.apply(&mut state, game, id, seq, event, body) {
                    self.listener.log(&format!("step {seq} of the recording {id} cannot be used: {error}"));
                    let _ = state.inbox.refuse(id);
                    if state.writers.contains_key(&id) || self.saved_state(id).is_some() {
                        self.end(&mut state, id, How::Recover, Some(game));
                    } else {
                        // It could not even begin, so there is nothing to save, now or later.
                        tell_problem(game, id, Some(&error), self.language());
                        send(game, &Inbox::ended(id, RecordingState::Recovered));
                    }
                }
            }
            Arrival::Piece | Arrival::Duplicate => {}
            Arrival::Gap(ack) => send(game, &ack.into()),
            Arrival::GiveUp => {
                self.listener.log(&format!("step {seq} of the recording {id} does not fit"));
                self.end(&mut state, id, How::Recover, Some(game));
            }
            Arrival::Unknown => {
                let over = self.saved_state(id).unwrap_or(RecordingState::Recovered);
                send(game, &Inbox::ended(id, over));
            }
        }
    }

    /// The state of a recording that is among the saved ones, or in the trash.
    fn saved_state(&self, id: RecordingId) -> Option<RecordingState> {
        let state = self.store.state_of(id).unwrap_or_else(|error| {
            self.listener.log(&format!("the recording {id} cannot be looked up: {error}"));
            None
        })?;
        // One that is not open here and not ended there is about to be.
        let is_over = !matches!(state, RecordingState::Recording | RecordingState::Paused);
        Some(if is_over { state } else { RecordingState::Recovered })
    }

    fn apply(
        &self,
        state: &mut State,
        game: &Arc<Game>,
        id: RecordingId,
        seq: u64,
        event: RecordingEvent,
        body: Vec<u8>,
    ) -> Result<(), Error> {
        if let RecordingEvent::Started { name, world_kind, server_address, at, .. } = &event {
            let hello = game.hello();
            let writer = self.store.create_recording(NewRecording {
                id,
                name: name.clone().filter(|name| !name.trim().is_empty()).unwrap_or_else(|| self.new_name()),
                created_at: *at,
                mc_version: hello.mc_version.clone(),
                adapter: hello.adapter.clone(),
                adapter_version: hello.adapter_version.clone(),
                world_kind: *world_kind,
                server_address: server_address.clone(),
            })?;
            writer.add(seq, StepData::Nothing)?;
            state.writers.insert(
                id,
                Live { writer, acked: 0, problem: None, summary_is_over: false, game: Arc::clone(game) },
            );
            self.listener.recordings_changed();
            return Ok(());
        }
        if !state.writers.contains_key(&id) {
            // It began with an earlier core.
            // This step may have come in pieces, so its own number can be higher than the one the game began with.
            let first = state.waiting.remove(&id).unwrap_or(seq);
            let writer = self.store.continue_recording(id, first)?;
            state.writers.insert(
                id,
                Live { writer, acked: first, problem: None, summary_is_over: false, game: Arc::clone(game) },
            );
        }
        let Some(live) = state.writers.get_mut(&id) else { return Ok(()) };
        live.game = Arc::clone(game);
        let writer = &live.writer;
        let chunk = |kind, tick, to_tick, data| StepData::Chunk(Chunk { tick, to_tick, kind, data });
        let mut changed = false;
        let data = match event {
            RecordingEvent::StartState { tick, .. } => chunk(ChunkKind::Start, tick, tick, body),
            RecordingEvent::RestartPoint { tick, .. } => StepData::RestartPoint { tick, data: body },
            RecordingEvent::Packets { from_tick, to_tick, .. } => {
                chunk(ChunkKind::Packet, from_tick, to_tick, body)
            }
            RecordingEvent::OwnActions { from_tick, to_tick, .. } => {
                chunk(ChunkKind::OwnAction, from_tick, to_tick, body)
            }
            RecordingEvent::Summary { .. } => {
                StepData::Ticks(ticks(decode_summary(&body).map_err(Error::internal)?))
            }
            RecordingEvent::ResourcePack { ref sha256, .. } => {
                self.store.need_pack(id, sha256)?;
                StepData::Nothing
            }
            RecordingEvent::Marker { ref marker, .. } => {
                changed = true;
                // A recording is worth more than one marker.
                if let Err(error) = self.store.add_marker(id, marker.clone()) {
                    self.listener.log(&format!("a marker of the recording {id} was not saved: {error}"));
                }
                StepData::Nothing
            }
            RecordingEvent::Paused { .. } => {
                changed = true;
                writer.pause()?;
                StepData::Nothing
            }
            RecordingEvent::Resumed { .. } => {
                changed = true;
                writer.resume()?;
                StepData::Nothing
            }
            RecordingEvent::Stopped { complete, .. } => {
                let how = if complete { How::Finish } else { How::Recover };
                self.end_complete(state, id, how, game);
                return Ok(());
            }
            RecordingEvent::Cancelled { .. } => {
                self.end_complete(state, id, How::Cancel, game);
                return Ok(());
            }
            RecordingEvent::Started { .. } => return Ok(()),
        };
        writer.add(seq, data)?;
        if changed {
            self.listener.recordings_changed();
        }
        Ok(())
    }

    /// The game says which language the player reads.
    pub(crate) fn speaks(&self, language: Option<String>) {
        if language.is_some() {
            *self.speaks.lock().unwrap_or_else(PoisonError::into_inner) = language;
        }
    }

    fn language(&self) -> Language {
        self.language_with(&self.store.settings().map(|loaded| loaded.settings).unwrap_or_default())
    }

    fn language_with(&self, settings: &Settings) -> Language {
        match &*self.speaks.lock().unwrap_or_else(PoisonError::into_inner) {
            Some(theirs) => settings.language.resolve(Some(theirs)),
            None => crate::language_of(settings),
        }
    }

    fn new_name(&self) -> String {
        const WORD: Words = Words { ko: "녹화", en: "Recording" };
        let word = WORD.get(self.language());
        let names: Vec<_> =
            self.store.recordings().unwrap_or_default().items.into_iter().map(|info| info.name).collect();
        (1..)
            .map(|number| format!("{word} {number}"))
            .find(|name| !names.contains(name))
            .unwrap_or_else(|| word.to_owned())
    }

    /// The game asks where to go on after a break.
    pub(crate) fn go_on(&self, game: &Arc<Game>, id: RecordingId) {
        let mut state = self.state();
        let answer = match state.inbox.continues(game.id(), id) {
            Continue::From(ack) => {
                if let Some(live) = state.writers.get_mut(&id) {
                    live.game = Arc::clone(game);
                    live.acked = live.acked.max(ack.next);
                    if live.problem.is_some() {
                        tell_problem(game, id, live.problem.as_ref(), self.language());
                    }
                }
                ack.into()
            }
            Continue::Ended => Inbox::ended(id, self.saved_state(id).unwrap_or(RecordingState::Recovered)),
            Continue::Unknown => match self.saved_state(id) {
                Some(over) => Inbox::ended(id, over),
                None => Inbox::from_the_start(id).into(),
            },
        };
        let is_over = matches!(answer, ToGame::RecordingEnded { .. });
        send(game, &answer);
        // This core ended it while the game was away, and some of it still waits for the disk.
        if let Some(ending) = state.endings.iter_mut().find(|ending| ending.id == id && is_over) {
            ending.game = Some(Arc::clone(game));
            ending.alone_since = None;
            if ending.problem.is_some() {
                tell_problem(game, id, ending.problem.as_ref(), self.language());
            }
        }
    }

    /// This game is connected, maybe again. What was told over a link that broke is told once more: the end of a
    /// recording may be waiting for the disk, and the player should leave the game open for it.
    pub(crate) fn connected(&self, game: &Arc<Game>) {
        let mut state = self.state();
        for ending in &mut state.endings {
            if ending.game.as_ref().is_some_and(|before| before.id() == game.id()) {
                ending.game = Some(Arc::clone(game));
                ending.alone_since = None;
                if ending.problem.is_some() {
                    tell_problem(game, ending.id, ending.problem.as_ref(), self.language());
                }
            }
        }
    }

    /// The game sent something that cannot be read. If it may have been a step, its recording ends here.
    pub(crate) fn bad_message(&self, game: &Arc<Game>, bad: &BadMessage) {
        let mut state = self.state();
        for id in state.inbox.bad_message(game.id(), bad) {
            self.end(&mut state, id, How::Recover, Some(game));
        }
    }

    /// The game said goodbye.
    pub(crate) fn left(&self, game: &Arc<Game>) {
        let mut state = self.state();
        for id in state.inbox.left(game.id()) {
            self.end(&mut state, id, How::Recover, None);
        }
    }

    /// The link broke. The game may come back.
    pub(crate) fn link_lost(&self, game: &Arc<Game>) {
        self.state().inbox.link_lost(game.id(), Instant::now());
    }

    // Ending

    fn end(&self, state: &mut State, id: RecordingId, how: How, game: Option<&Arc<Game>>) {
        let ending = Ending::of(id, how, state.writers.remove(&id), game.cloned());
        self.try_to_end(state, ending);
    }

    fn end_complete(&self, state: &mut State, id: RecordingId, how: How, game: &Arc<Game>) {
        let live = state.writers.remove(&id);
        let ending = Ending { complete: true, ..Ending::of(id, how, live, Some(Arc::clone(game))) };
        self.try_to_end(state, ending);
    }

    /// Saves the end. What the disk refuses is tried again later.
    fn try_to_end(&self, state: &mut State, mut ending: Ending) {
        let id = ending.id;
        let result = match (&mut ending.writer, ending.how) {
            (Some(writer), How::Finish) => writer.finish().map(|info| info.state),
            // What the disk refuses at the moment is worth waiting for here too.
            (Some(writer), How::Recover) => match writer.flush() {
                Err(error) if writer.problem().is_some() => Err(error),
                _ => writer.recover().map(|info| info.state),
            },
            (Some(writer), How::Cancel) => writer.cancel().map(|_| RecordingState::Cancelled),
            (None, _) => self.store.recover_recording(id).map(|info| info.state),
        };
        match result {
            Ok(over) => {
                // Closes its files before anybody hears of it.
                ending.writer = None;
                let ack = if ending.complete { state.inbox.closed(id) } else { None };
                if let Some(game) = &ending.game {
                    if ending.problem.is_some() {
                        tell_problem(game, id, None, self.language());
                    }
                    // A game that said how it ends waits for the acknowledgement; it knows the rest.
                    send(game, &ack.map_or_else(|| Inbox::ended(id, over), ToGame::from));
                }
                self.listener.recordings_changed();
                self.listener.recording_ended(id, over);
                self.ended.notify_all();
            }
            Err(error) => {
                ending.tries = ending.tries.saturating_add(1);
                if ending.tries == 1 {
                    self.listener.log(&format!("the recording {id} cannot be saved yet: {error}"));
                    if let (false, Some(game)) = (ending.complete, &ending.game) {
                        // It takes no more steps, so the game must not go on as if it did.
                        send(game, &Inbox::ended(id, RecordingState::Recovered));
                        ending.problem = None;
                    }
                }
                let waits = matches!(error, Error::DiskFull { .. })
                    || ending.writer.as_ref().is_some_and(|writer| writer.problem().is_some());
                if ending.problem.as_ref() != Some(&error) {
                    if let Some(game) = &ending.game {
                        tell_problem(game, id, Some(&error), self.language());
                    }
                    ending.problem = Some(error);
                }
                let now = Instant::now();
                let is_there = ending.game.as_ref().is_some_and(|game| !game.link().is_closed());
                ending.alone_since = if is_there { None } else { ending.alone_since.or(Some(now)) };
                let alone = ending.alone_since.map(|since| now.duration_since(since));
                match next(ending.how, ending.tries, waits, alone) {
                    Next::GiveUp => {
                        self.listener.log(&format!(
                            "the recording {id} is left as it is on the disk, without what could not be written"
                        ));
                        // A game that comes back later hears that it was cut short.
                        let _ = state.inbox.refuse(id);
                        if let Some(game) = &ending.game {
                            tell_problem(game, id, None, self.language());
                            send(game, &Inbox::ended(id, RecordingState::Recovered));
                        }
                        self.ended.notify_all();
                        return;
                    }
                    Next::WithoutTheRest => ending.how = How::Recover,
                    Next::Again => {}
                }
                ending.next = now + AGAIN;
                state.endings.push(ending);
            }
        }
    }

    /// What has to be done now and then: acknowledging what is on the disk, ending what waited too long, trying again.
    /// Returns whether it should be called again soon.
    pub(crate) fn tick(&self, settings: &Settings) -> bool {
        let mut state = self.state();
        let now = Instant::now();
        let wait = Duration::from_secs(settings.advanced.reconnect_wait_seconds.into());
        for id in state.inbox.overdue(now, wait) {
            self.end(&mut state, id, How::Recover, None);
        }
        let State { inbox, writers, endings, .. } = &mut *state;
        for (id, live) in writers.iter_mut() {
            let saved = live.writer.saved().step;
            if saved > live.acked {
                live.acked = saved;
                if let Some(ack) = inbox.saved(*id, saved) {
                    send(&live.game, &ack.into());
                }
            }
            if live.writer.summary_is_over() && !live.summary_is_over {
                live.summary_is_over = true;
                self.listener
                    .log(&format!("the recording {id} names too much, and goes on without a summary"));
            }
            let problem = live.writer.problem();
            if problem != live.problem {
                if let Some(error) = &problem {
                    self.listener.log(&format!("the recording {id} cannot be written: {error}"));
                }
                tell_problem(&live.game, *id, problem.as_ref(), self.language_with(settings));
                live.problem = problem;
            }
        }
        let (due, later) = std::mem::take(endings).into_iter().partition(|ending| ending.next <= now);
        *endings = later;
        let due: Vec<Ending> = due;
        for ending in due {
            self.try_to_end(&mut state, ending);
        }
        !state.writers.is_empty() || !state.endings.is_empty()
    }

    /// Waits until this recording is saved. False if that takes too long.
    pub(crate) fn wait_until_ended(&self, id: RecordingId, time: Duration) -> bool {
        let until = Instant::now() + time;
        let mut state = self.state();
        while state.inbox.next(id).is_some() || state.endings.iter().any(|ending| ending.id == id) {
            let Some(left) = until.checked_duration_since(Instant::now()) else { return false };
            state = state.wait_at_most(&self.ended, left);
        }
        true
    }

    /// Has everything that arrived written to the disk now, without waiting for it.
    pub(crate) fn save_soon(&self) {
        self.state().writers.values().for_each(|live| live.writer.write_soon());
    }

    /// Waits until that is done, but not longer than until `until`. Whether everything is on the disk.
    pub(crate) fn wait_until_saved(&self, until: Instant) -> bool {
        loop {
            let state = self.state();
            if state.writers.values().all(|live| live.writer.is_written()) {
                return state.writers.values().all(|live| live.writer.problem().is_none());
            }
            drop(state);
            if Instant::now() >= until {
                return false;
            }
            std::thread::sleep(Duration::from_millis(2));
        }
    }

    /// The core closes. What arrived goes to the disk; the recordings stay unfinished, for the next core.
    pub(crate) fn close(&self) {
        let mut state = self.state();
        let writers = std::mem::take(&mut state.writers);
        state.endings.clear();
        drop(state);
        drop(writers);
    }
}

impl Ending {
    fn now(id: RecordingId, how: How, writer: Option<RecordingWriter>, game: Option<Arc<Game>>) -> Self {
        Self {
            id,
            how,
            writer,
            tries: 0,
            next: Instant::now(),
            complete: false,
            problem: None,
            game,
            alone_since: None,
        }
    }

    fn of(id: RecordingId, how: How, live: Option<Live>, game: Option<Arc<Game>>) -> Self {
        let problem = live.as_ref().and_then(|live| live.problem.clone());
        Self { problem, ..Self::now(id, how, live.map(|live| live.writer), game) }
    }
}

/// Puts the rows of a summary together: ticks in a row, each with the blocks that changed in it.
pub(crate) fn ticks(rows: Vec<SummaryRow>) -> Vec<(TickSummary, Vec<BlockChange>)> {
    let mut ticks: Vec<(TickSummary, Vec<BlockChange>)> = Vec::new();
    let mut blocks = Vec::new();
    for row in rows {
        match row {
            SummaryRow::Tick(tick) => ticks.push((tick, Vec::new())),
            SummaryRow::Block(block) => blocks.push(block),
        }
    }
    for block in blocks {
        // A block of a tick that is not here has no place. That is no reason to lose the rest.
        if let Ok(place) = ticks.binary_search_by_key(&block.tick, |(tick, _)| tick.tick)
            && let Some((_, changes)) = ticks.get_mut(place)
        {
            changes.push(block);
        }
    }
    ticks
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn what_the_disk_refuses_is_kept_while_the_game_is_there() {
        let minutes = |count: u64| Some(Duration::from_secs(60 * count));
        for how in [How::Finish, How::Recover, How::Cancel] {
            for tries in [1, NORMAL_TRIES, ALL_TRIES, u32::MAX] {
                assert_eq!(next(how, tries, true, None), Next::Again);
                assert_eq!(next(how, tries, true, minutes(4)), Next::Again);
                assert_eq!(next(how, tries, true, minutes(5)), Next::GiveUp);
            }
        }
        // If the disk is not the reason, trying for ever helps nobody.
        assert_eq!(next(How::Finish, 1, false, None), Next::Again);
        assert_eq!(next(How::Finish, NORMAL_TRIES, false, None), Next::WithoutTheRest);
        assert_eq!(next(How::Recover, NORMAL_TRIES, false, None), Next::Again);
        assert_eq!(next(How::Recover, ALL_TRIES, false, None), Next::GiveUp);
    }
}
