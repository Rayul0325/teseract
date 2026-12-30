//! Writing a recording. The caller hands over data and goes on at once; a thread of its own packs it and writes
//! it to the disk every few seconds.

use std::collections::VecDeque;
use std::collections::hash_map::Entry;
use std::path::Path;
use std::sync::{Arc, Condvar, Mutex, PoisonError};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

use serde::{Deserialize, Serialize};
use teseract_core::{BlockChange, Error, RecordingId, RecordingInfo, RecordingState, TickSummary};

use crate::block::{
    BLOCK_TICKS, Base, Block, BlockKind, BlockWriter, FileKind, MAX_CONTENT, MOST_CHUNKS, Nearby, OpenBlocks,
    Packed, pack, pack_near,
};
use crate::bytes::{Reader, put_number};
use crate::files;
use crate::game::{
    Chunk, ChunkKind, ChunkRange, StartState, ranges_in, ranges_of, write_chunks, write_ranges,
};
use crate::recordings::{file_name, is_unfinished};
use crate::summary_format::{NameCount, Names, SummaryBlock, Tick};
use crate::trash::TrashItem;
use crate::{Shared, lock};

/// Chunks are packed together up to this size.
const BLOCK_CONTENT: usize = 4 << 20;
/// More waiting data than this is written before its time.
const WRITE_EARLY: usize = 16 << 20;
/// More waiting data than this is refused. It only comes to this when the disk is full.
const MOST_WAITING: usize = 256 << 20;
/// The most entities and changed blocks in one block of the summary, counted anew in every tick. It only comes to this when
/// the disk is slow. Readers refuse blocks that are much larger than such a one.
const BLOCK_THINGS: usize = 1 << 18;
/// What a chunk takes in a block besides its data, at most.
const CHUNK_HEAD: usize = 32;
/// If the summary leaves out ticks, the world counts as standing still, but not for longer than an hour.
const LONGEST_GAP: u64 = 72_000;
/// So many chunks are remembered to find the place of a restart point. There are about two in a second.
const RECENT: usize = 2048;
/// With more waiting data than this, restart points are left out.
const NO_POINTS: usize = 96 << 20;
/// A rough size of one entity in memory.
const ENTITY_SIZE: usize = 200;

/// How far a recording is.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Position {
    /// The number of the next step. The game numbers everything it sends for a recording from 0.
    pub step: u64,
    /// Number of chunks of game data.
    pub chunks: u64,
    /// Number of ticks in the summary. The next tick has this number.
    pub ticks: u64,
}

/// What a step brings.
#[derive(Debug, Clone, PartialEq)]
pub enum StepData {
    /// Game data, whole. If it came in several pieces, put them together and use the number of the last one.
    Chunk(Chunk),
    /// The summary of some ticks in a row, each with the blocks that changed in it. If ticks were left out, the
    /// world counts as standing still in them.
    Ticks(Vec<(TickSummary, Vec<BlockChange>)>),
    /// A state to jump to: the world at the beginning of `tick`. It may come some time after the chunks of that tick.
    /// Playing on does not show it. It only saves time, so it is left out without an error if a chunk goes over that
    /// tick, while the recording is paused, and when the disk has enough to do.
    #[allow(missing_docs)]
    RestartPoint { tick: u64, data: Vec<u8> },
    /// Nothing for these files, such as a marker or a pause. Do what it says first, then add it: until then the
    /// game sends it again after a crash.
    Nothing,
}

/// What the caller and the writing thread share.
#[derive(Debug, Default)]
pub(crate) struct Lane {
    state: Mutex<LaneState>,
    /// Tells the thread that there is something to do.
    wake: Condvar,
    /// Tells the callers that something was written.
    done: Condvar,
}

#[derive(Debug, Default)]
struct LaneState {
    waiting: Batch,
    /// Rough size of `waiting`.
    waiting_bytes: usize,
    /// Size of what the thread holds because the disk did not take it.
    stuck_bytes: usize,
    accepted: Position,
    saved: Position,
    /// The ticks of the last chunks that were accepted.
    recent: VecDeque<ChunkRange>,
    paused: bool,
    /// The next chunk must be a start state.
    needs_start: bool,
    ended: bool,
    /// The summary has as many names as anybody can read. The recording goes on without it.
    is_full: bool,
    problem: Option<Error>,
    /// Counts the calls of `flush`, and how many of them are served.
    asked: u64,
    served: u64,
    stop: bool,
}

#[derive(Debug, Default)]
pub(crate) struct Batch {
    pub chunks: Vec<Chunk>,
    pub jumps: Vec<StartState>,
    pub ticks: Vec<Tick>,
    /// How far the recording is with all of this.
    pub end: Position,
}

impl LaneState {
    fn note(&mut self, range: ChunkRange) {
        if self.recent.len() == RECENT {
            self.recent.pop_front();
        }
        self.recent.push_back(range);
    }

    /// The chunk to go on with after a restart point at `tick`: all before it end earlier, and none after it begins
    /// earlier. `None` if there is no such place, or it is too long ago to be known.
    fn place_of(&self, tick: u64) -> Option<u64> {
        let after = self.recent.iter().rev().take_while(|range| range.tick >= tick).count();
        let before = self.recent.len() - after;
        let fits = before > 0 && self.recent.range(..before).all(|range| range.to_tick < tick);
        fits.then(|| self.accepted.chunks - after as u64)
    }

    /// Whether a restart point of this size is welcome now.
    fn has_room_for_point(&self, bytes: usize) -> bool {
        !self.paused
            && !self.needs_start
            && self.problem.is_none()
            && bytes <= MAX_CONTENT - 64
            && self.waiting_bytes + self.stuck_bytes + bytes <= NO_POINTS
    }
}

impl Lane {
    pub(crate) fn accepted(&self) -> Position {
        lock(&self.state).accepted
    }
}

/// The right to work on the files of one recording. Only one at a time has it, from before the files are opened
/// until they are closed.
#[derive(Debug)]
pub(crate) struct Claim {
    shared: Arc<Shared>,
    id: RecordingId,
}

impl Drop for Claim {
    fn drop(&mut self) {
        lock(&self.shared.active).remove(&self.id);
    }
}

impl Shared {
    /// Claims a recording that has not ended. The lock for changes is held only for a moment, so scenes can be
    /// saved while a long recording is being read.
    pub(crate) fn claim(self: &Arc<Self>, id: RecordingId) -> Result<Claim, Error> {
        let _change = lock(&self.change);
        let info = self.stored_info(id)?.info;
        if !is_unfinished(info.state) {
            return Err(Error::NotRecording);
        }
        match lock(&self.active).entry(id) {
            Entry::Occupied(_) => Err(Error::RecordingActive { name: info.name }),
            Entry::Vacant(place) => {
                place.insert(None);
                Ok(Claim { shared: Arc::clone(self), id })
            }
        }
    }
}

/// Writes one recording. Made with [`crate::Store::create_recording`] or, after a break,
/// [`crate::Store::continue_recording`].
///
/// Dropping it writes what is left and leaves the recording unfinished, as if the core had stopped.
#[derive(Debug)]
pub struct RecordingWriter {
    lane: Arc<Lane>,
    thread: Option<JoinHandle<RecordingFiles>>,
    /// Set once the files are complete.
    length: Option<u64>,
    /// Goes last.
    claim: Claim,
}

/// If the last mark is damaged, the one before counts, and the game has forgotten the steps in between. Then
/// going on would cut them off for nothing.
fn check_step(step: u64, saved: Position) -> Result<(), Error> {
    if step > saved.step {
        let wanted = saved.step;
        return Err(Error::internal(format!("the game goes on with step {step}, not with {wanted}")));
    }
    Ok(())
}

impl RecordingWriter {
    /// Opens the files, cuts off what the game will send again, and starts the thread.
    pub(crate) fn start(claim: Claim, step: u64, every: Duration) -> Result<Self, Error> {
        let folder = claim.shared.recording_folder(claim.id);
        // Once before any file is touched, and once more with the mark that decides what is cut off.
        check_step(step, saved_position(&folder)?)?;
        let files = RecordingFiles::open_at(&folder, Keep::WholeSteps, step)?;
        let saved = files.saved();
        let state = LaneState {
            accepted: saved,
            saved,
            needs_start: saved.chunks == 0,
            is_full: files.names.are_enough(),
            recent: files.ranges.iter().rev().take(RECENT).rev().copied().collect(),
            ..LaneState::default()
        };
        let lane = Arc::new(Lane { state: Mutex::new(state), ..Lane::default() });
        let thread = std::thread::Builder::new()
            .name("recording".into())
            .spawn({
                let lane = Arc::clone(&lane);
                move || write_until_stopped(&lane, files, every)
            })
            .map_err(Error::internal)?;
        lock(&claim.shared.active).insert(claim.id, Some(Arc::clone(&lane)));
        Ok(Self { lane, thread: Some(thread), length: None, claim })
    }

    /// The recording this writes.
    pub const fn id(&self) -> RecordingId {
        self.claim.id
    }

    /// What was handed over so far. After a break, the game goes on sending from step `accepted().step`.
    pub fn accepted(&self) -> Position {
        lock(&self.lane.state).accepted
    }

    /// What is on the disk and survives anything. The game may forget every step below `saved().step`.
    pub fn saved(&self) -> Position {
        lock(&self.lane.state).saved
    }

    /// Why the last write to the disk failed, such as `disk_full`. The data waits in memory and is tried again
    /// every few seconds. Tell the user.
    pub fn problem(&self) -> Option<Error> {
        lock(&self.lane.state).problem.clone()
    }

    /// Whether the summary has ended because it names too much: millions of entities or names. The game data goes on, so the
    /// recording can be played to its end. Ticks after that count as missing in the summary.
    pub fn summary_is_over(&self) -> bool {
        lock(&self.lane.state).is_full
    }

    /// Hands over one step. A step that is here already is passed over, so nothing is ever there twice; numbers
    /// may be left out. If this fails, the step counts as not handed over.
    ///
    /// The first game data of a recording and the first after a pause must be a start state.
    pub fn add(&self, step: u64, data: StepData) -> Result<(), Error> {
        let mut state = lock(&self.lane.state);
        if step < state.accepted.step {
            return Ok(());
        }
        let data = match data {
            StepData::RestartPoint { data, .. } if !state.has_room_for_point(data.len()) => StepData::Nothing,
            data => data,
        };
        let bytes = match &data {
            StepData::Chunk(Chunk { data, .. }) | StepData::RestartPoint { data, .. } => data.len(),
            StepData::Ticks(_) if state.is_full => 0,
            StepData::Ticks(ticks) => {
                ticks.iter().map(|(tick, changes)| (tick.entities.len() + changes.len()) * ENTITY_SIZE).sum()
            }
            StepData::Nothing => 0,
        };
        if state.ended || (state.paused && data != StepData::Nothing) {
            return Err(Error::NotRecording);
        }
        // Leaves room in a block for the few bytes around the data.
        if !matches!(data, StepData::Ticks(_)) && bytes > MAX_CONTENT - 64 {
            return Err(Error::internal("this chunk is too large"));
        }
        if state.accepted.chunks >= MOST_CHUNKS && matches!(data, StepData::Chunk(_)) {
            return Err(Error::internal("the recording has too many chunks"));
        }
        if state.waiting_bytes + state.stuck_bytes > MOST_WAITING {
            return Err(state.problem.clone().unwrap_or_else(|| Error::internal("the disk is too slow")));
        }
        match data {
            StepData::Chunk(chunk) => {
                if state.needs_start && chunk.kind != ChunkKind::Start {
                    return Err(Error::internal("game data must begin with a start state"));
                }
                if chunk.to_tick < chunk.tick {
                    return Err(Error::internal("a chunk ends before it begins"));
                }
                state.needs_start = false;
                state.accepted.chunks += 1;
                state.note(chunk.range());
                state.waiting.chunks.push(chunk);
            }
            StepData::RestartPoint { tick, data } => {
                if let Some(next) = state.place_of(tick) {
                    state.waiting.jumps.push(StartState { tick, data, next });
                }
            }
            StepData::Ticks(ticks) => {
                let mut next = state.accepted.ticks;
                for (summary, _) in &ticks {
                    if !(next..next.saturating_add(LONGEST_GAP)).contains(&summary.tick) {
                        return Err(Error::internal(format!("tick {} instead of tick {next}", summary.tick)));
                    }
                    next = summary.tick + 1;
                }
                // The recording is as long as ever, also where it has no summary.
                state.accepted.ticks = next;
                if !state.is_full {
                    state.waiting.ticks.extend(ticks);
                }
            }
            StepData::Nothing => {}
        }
        state.accepted.step = step + 1;
        state.waiting_bytes += bytes;
        if state.waiting_bytes >= WRITE_EARLY {
            self.lane.wake.notify_one();
        }
        Ok(())
    }

    /// Has everything written now, without waiting for it. [`RecordingWriter::is_written`] says when that is done.
    pub fn write_soon(&self) {
        lock(&self.lane.state).asked += 1;
        self.lane.wake.notify_one();
    }

    /// Whether everything that was asked for is written, or the disk refused it: see [`RecordingWriter::problem`].
    pub fn is_written(&self) -> bool {
        let state = lock(&self.lane.state);
        state.served >= state.asked
    }

    /// Writes everything now and waits until it is on the disk.
    pub fn flush(&self) -> Result<(), Error> {
        let mut state = lock(&self.lane.state);
        if self.thread.is_none() {
            return Ok(());
        }
        state.asked += 1;
        let mine = state.asked;
        self.lane.wake.notify_one();
        while state.served < mine {
            // Looks up now and then, because a thread that broke down never answers.
            let wait = self.lane.done.wait_timeout(state, Duration::from_millis(200));
            state = wait.unwrap_or_else(PoisonError::into_inner).0;
            if state.served < mine && self.thread.as_ref().is_none_or(JoinHandle::is_finished) {
                return Err(Error::internal("the thread that writes the recording broke down"));
            }
        }
        state.problem.clone().map_or(Ok(()), Err)
    }

    /// Pauses. Ticks do not go on meanwhile. Fine if it is paused already.
    pub fn pause(&self) -> Result<RecordingInfo, Error> {
        // What could not be written stays waiting, and `problem` tells about it.
        let _ = self.flush();
        let info = self.claim.shared.change_state(self.claim.id, RecordingState::Paused, None)?;
        lock(&self.lane.state).paused = true;
        Ok(self.claim.shared.with_live_length(info))
    }

    /// Goes on after a pause, wherever the player is now. The next game data must be a start state.
    pub fn resume(&self) -> Result<RecordingInfo, Error> {
        let info = self.claim.shared.change_state(self.claim.id, RecordingState::Recording, None)?;
        let mut state = lock(&self.lane.state);
        state.paused = false;
        state.needs_start = true;
        drop(state);
        Ok(self.claim.shared.with_live_length(info))
    }

    /// Ends the recording normally. If the disk does not take the rest, such as when it is full, this fails and
    /// can be called again; [`RecordingWriter::recover`] gives up the rest instead.
    pub fn finish(&mut self) -> Result<RecordingInfo, Error> {
        // Nothing may come in between the last write and the end.
        let ended = std::mem::replace(&mut lock(&self.lane.state).ended, true);
        if let Err(error) = self.flush() {
            lock(&self.lane.state).ended = ended;
            return Err(error);
        }
        self.end(RecordingState::Finished)
    }

    /// Ends a recording whose game did not come back.
    pub fn recover(&mut self) -> Result<RecordingInfo, Error> {
        self.end(RecordingState::Recovered)
    }

    /// Throws the recording into the trash. Restored, it is a finished one.
    pub fn cancel(&mut self) -> Result<TrashItem, Error> {
        self.end(RecordingState::Cancelled)?;
        self.claim.shared.trash_recording(self.claim.id)
    }

    fn end(&mut self, state: RecordingState) -> Result<RecordingInfo, Error> {
        if let Some(files) = self.stop() {
            self.length = Some(files.finish());
        }
        let info = self.claim.shared.change_state(self.claim.id, state, self.length)?;
        // Nobody can claim it again now, so it need not wait until this writer is dropped.
        lock(&self.claim.shared.active).remove(&self.claim.id);
        Ok(info)
    }

    /// Stops the thread after a last write.
    fn stop(&mut self) -> Option<RecordingFiles> {
        let thread = self.thread.take()?;
        let mut state = lock(&self.lane.state);
        (state.stop, state.ended) = (true, true);
        drop(state);
        self.lane.wake.notify_one();
        let folder = self.claim.shared.recording_folder(self.claim.id);
        thread.join().ok().or_else(|| RecordingFiles::open(&folder, Keep::Everything).ok())
    }
}

impl Drop for RecordingWriter {
    fn drop(&mut self) {
        self.stop();
    }
}

fn write_until_stopped(lane: &Lane, mut files: RecordingFiles, every: Duration) -> RecordingFiles {
    let mut next = Instant::now() + every;
    loop {
        let mut state = lock(&lane.state);
        loop {
            let left = next.saturating_duration_since(Instant::now());
            let full = state.waiting_bytes >= WRITE_EARLY;
            if state.stop || state.asked > state.served || full || left.is_zero() {
                break;
            }
            state = lane.wake.wait_timeout(state, left).unwrap_or_else(PoisonError::into_inner).0;
        }
        let batch = Batch { end: state.accepted, ..std::mem::take(&mut state.waiting) };
        state.stuck_bytes += std::mem::take(&mut state.waiting_bytes);
        let (asked, stop) = (state.asked, state.stop);
        drop(state);

        let result = files.save(batch);

        let mut state = lock(&lane.state);
        state.stuck_bytes = files.waiting.iter().map(Waiting::size).sum();
        state.saved = files.saved();
        state.problem = result.err();
        state.is_full = files.names.are_enough();
        state.served = asked;
        lane.done.notify_all();
        if stop {
            return files;
        }
        drop(state);
        next = Instant::now() + every;
    }
}

/// What to keep of a recording that was cut short.
#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) enum Keep {
    /// Up to the last mark. The game goes on from the step it names, so nothing is lost and nothing doubled.
    WholeSteps,
    /// Every block that is whole, also of the last write that did not get through. The game does not come back.
    Everything,
}

/// A block that is not surely on the disk yet.
#[derive(Debug)]
struct Waiting {
    kind: FileKind,
    block: Block,
    data: Data,
    /// If the block is a mark: how far the recording is with it.
    mark: Option<Position>,
}

#[derive(Debug)]
enum Data {
    Plain(Vec<u8>),
    Packed(Packed),
}

impl Waiting {
    const fn size(&self) -> usize {
        match &self.data {
            Data::Plain(content) => content.len(),
            Data::Packed(packed) => packed.size(),
        }
    }
}

/// The open files of a recording.
///
/// Every write goes: game data, restart points, summary, and then a mark in the game file that says how far all
/// three are and which step comes next. Each waits for the one before to be on the disk. So a mark never
/// promises too much, and a tick that has a summary can be played.
#[derive(Debug)]
pub(crate) struct RecordingFiles {
    game: BlockWriter,
    jumps: BlockWriter,
    summary: BlockWriter,
    /// The ticks of every chunk, for the index.
    ranges: Vec<ChunkRange>,
    names: Names,
    /// How many names there were before the last block. The next block writes its names once more.
    names_before: NameCount,
    /// The last tick of the summary, for ticks that are left out.
    last: Option<TickSummary>,
    /// Blocks to write, in this order.
    waiting: VecDeque<Waiting>,
    /// Blocks of one file that were written, but may not be on the disk. They are kept until they surely are.
    unsure: Vec<Waiting>,
    next_chunk: u64,
    next_tick: u64,
    marked: Position,
    saved: Position,
}

/// What a mark says: the position, and the number of restart points.
fn read_mark(block: &Block, content: &[u8]) -> Option<(Position, u64)> {
    if block.kind != BlockKind::Mark {
        return None;
    }
    let mut from = Reader::new(content);
    let (step, ticks, jumps) = (from.number()?, from.number()?, from.number()?);
    Some((Position { step, chunks: block.first, ticks }, jumps))
}

/// The number of the last good mark among the blocks of a game file, and what it says. Every step it counts was
/// promised to the game, which has forgotten them. So it holds, whatever else in the files is damaged.
fn last_mark(game: &mut OpenBlocks) -> Result<Option<(usize, Position, u64)>, Error> {
    for index in (0..game.blocks.list.len()).rev() {
        let block = game.blocks.list[index];
        if block.kind == BlockKind::Mark
            && let Some((position, jumps)) = game.read(index)?.and_then(|content| read_mark(&block, &content))
        {
            return Ok(Some((index, position, jumps)));
        }
    }
    Ok(None)
}

/// How far a recording is that nobody writes now: what [`RecordingWriter::accepted`] will say. Changes nothing.
pub(crate) fn saved_position(folder: &Path) -> Result<Position, Error> {
    let game = OpenBlocks::look(folder.join(file_name(FileKind::Game)), FileKind::Game, false)?;
    let Some(mut game) = game else { return Ok(Position::default()) };
    if game.is_foreign() {
        return Err(game.unreadable());
    }
    Ok(last_mark(&mut game)?.map(|(_, position, _)| position).unwrap_or_default())
}

/// The length in ticks of a recording with places that cannot be read. Changes nothing.
pub(crate) fn readable_length(folder: &Path) -> Result<u64, Error> {
    let look = |kind| OpenBlocks::look(folder.join(file_name(kind)), kind, true);
    let mut ticks = 0;
    let mut game_ticks = 0;
    if let Some(mut game) = look(FileKind::Game)? {
        ticks = last_mark(&mut game)?.map_or(0, |(_, position, _)| position.ticks);
        game_ticks = game
            .blocks
            .list
            .iter()
            .filter(|b| b.count > 0)
            .map(|b| b.last_tick.saturating_add(1))
            .max()
            .unwrap_or(0);
    }
    if let Some(mut summary) = look(FileKind::Summary)? {
        // At the end there may be a write that did not get through.
        for index in (0..summary.blocks.list.len()).rev() {
            if summary.read(index)?.is_some() {
                ticks = ticks.max(summary.blocks.list[index].end());
                break;
            }
        }
    }
    Ok(if ticks > 0 { ticks } else { game_ticks })
}

/// The restart points that go on with a chunk that is still there, and how many of them count. If a chunk was
/// lost, another one would take its number.
fn open_jumps(folder: &Path, next_chunk: u64, most: u64) -> Result<(OpenBlocks, usize), Error> {
    let mut jumps = OpenBlocks::open(folder.join(file_name(FileKind::Jumps)), FileKind::Jumps)?;
    if jumps.is_foreign() {
        return Err(jumps.unreadable());
    }
    let mut good = 0;
    for index in 0..jumps.blocks.list.len() {
        if jumps.blocks.list[index].first > next_chunk || index as u64 >= most {
            break;
        }
        if jumps.is_whole(index)? {
            good = index + 1;
        }
    }
    Ok((jumps, good))
}

impl RecordingFiles {
    /// Creates the files that are not there and opens those that are. Cuts off only what the game will send again,
    /// and nothing at all before everything was read.
    pub(crate) fn open(folder: &Path, keep: Keep) -> Result<Self, Error> {
        Self::open_at(folder, keep, 0)
    }

    /// The same, but if whole steps are kept, fails before anything is cut when the game has forgotten steps
    /// before `step` that are missing here.
    fn open_at(folder: &Path, keep: Keep, step: u64) -> Result<Self, Error> {
        let open = |kind| OpenBlocks::open(folder.join(file_name(kind)), kind);
        let all = keep == Keep::Everything;
        let (mut game, mut summary) = (open(FileKind::Game)?, open(FileKind::Summary)?);
        if !all && let Some(foreign) = [&game, &summary].into_iter().find(|file| file.is_foreign()) {
            return Err(foreign.unreadable());
        }
        let mark = last_mark(&mut game)?;
        let marked_blocks = mark.map_or(0, |(index, ..)| index + 1);
        let (saved, jump_count) = mark.map(|(_, position, jumps)| (position, jumps)).unwrap_or_default();
        if !all {
            check_step(step, saved)?;
        }

        // Game data. Behind the last mark, blocks count up to the last good one.
        let mut game_count = marked_blocks;
        let mut found = Vec::new();
        for index in 0..if all { game.blocks.list.len() } else { marked_blocks } {
            let block = game.blocks.list[index];
            let content = game.read(index)?;
            if content.is_some() {
                game_count = game_count.max(index + 1);
            }
            found.push((block, content.and_then(|content| ranges_in(&content))));
        }
        found.truncate(game_count);
        let next_chunk = found.last().map_or(0, |(block, _)| block.end());
        let ranges = ranges_of(&found);

        // The summary.
        let mut summary_count = summary.blocks.list.iter().take_while(|b| b.end() <= saved.ticks).count();
        let mut names = Names::default();
        let mut last = None;
        for index in 0..if all { summary.blocks.list.len() } else { summary_count } {
            let block = summary.blocks.list[index];
            let content = summary.read(index)?;
            let read =
                |c: Vec<u8>| SummaryBlock::read(&c, block.first_tick, block.count, Some(&mut names), None);
            if let Some(block) = content.and_then(read) {
                names.note_stays(&block);
                last = block.snapshot(block.ticks.saturating_sub(1), &names);
                summary_count = summary_count.max(index + 1);
            }
        }
        let summary_end = summary.blocks.list[..summary_count].last().map_or(0, Block::end);
        let next_tick = summary_end.max(saved.ticks);

        // Restart points only save time, so whatever is wrong with them, the recording goes on without.
        let most = if all { u64::MAX } else { jump_count };
        let found = open_jumps(folder, next_chunk, most)
            .or_else(|_| open_jumps(folder, next_chunk, most))
            .or_else(|_| open_jumps(folder, next_chunk, most));
        let (jumps, good_jumps) = match found {
            Ok(found) => found,
            Err(_) => (OpenBlocks::set_aside(folder.join(file_name(FileKind::Jumps)), FileKind::Jumps)?, 0),
        };

        // Everything could be read. Only now something changes.
        let names_before = names.count();
        Ok(Self {
            game: if all { game.only_add(game_count)? } else { game.go_on(game_count, true)? },
            jumps: if all { jumps.only_add(good_jumps)? } else { jumps.go_on(good_jumps, true)? },
            summary: if all {
                summary.only_add(summary_count)?
            } else {
                summary.go_on(summary_count, summary_end >= saved.ticks)?
            },
            ranges,
            names,
            names_before,
            last,
            waiting: VecDeque::new(),
            unsure: Vec::new(),
            next_chunk,
            next_tick,
            marked: saved,
            saved,
        })
    }

    pub(crate) const fn saved(&self) -> Position {
        self.saved
    }

    const fn file(&mut self, kind: FileKind) -> &mut BlockWriter {
        match kind {
            FileKind::Game => &mut self.game,
            FileKind::Jumps => &mut self.jumps,
            FileKind::Summary => &mut self.summary,
        }
    }

    /// Writes this and everything that is still waiting. If something goes wrong, nothing is lost: it waits for
    /// the next call.
    pub(crate) fn save(&mut self, batch: Batch) -> Result<(), Error> {
        self.line_up(batch);
        while let Some((kind, is_mark)) = self.waiting.front().map(|next| (next.kind, next.mark.is_some())) {
            // Before another file, and before a mark, all that came before must be on the disk. A disk does not
            // write in order: a mark could get there without the data it speaks of.
            if self.unsure.last().is_some_and(|before| before.kind != kind || is_mark) {
                self.sync()?;
            }
            let Some(mut next) = self.waiting.pop_front() else { break };
            let result = self.write(&mut next);
            if result.is_err() {
                self.waiting.push_front(next);
                return result;
            }
            self.unsure.push(next);
        }
        self.sync()
    }

    /// What a restart point is packed against. All game data before it is written, because that goes first.
    fn base_for(&self, tick: u64) -> Option<Base> {
        let (mut jumps, mut game) = (self.jumps.source().ok()?, self.game.source().ok()?);
        let (jumps, game) = ((&mut jumps, self.jumps.blocks()), (&mut game, self.game.blocks()));
        Nearby { jumps, game }.base_for(tick)
    }

    fn write(&mut self, next: &mut Waiting) -> Result<(), Error> {
        if let Data::Plain(content) = &next.data {
            let packed = match next.kind {
                FileKind::Jumps => {
                    let base = self.base_for(next.block.first_tick);
                    pack_near(next.kind, next.block, content, base)
                }
                _ => pack(next.kind, next.block, content),
            };
            next.data = Data::Packed(packed.map_err(Error::internal)?);
        }
        match &next.data {
            Data::Packed(packed) => self.file(next.kind).add(packed),
            Data::Plain(_) => Ok(()),
        }
    }

    /// Makes sure that the last file written to is on the disk, and only then counts it as saved. If that fails,
    /// its blocks are written again: after a failure some systems forget what they could not write, and say the
    /// next time that all is well.
    fn sync(&mut self) -> Result<(), Error> {
        let Some(kind) = self.unsure.last().map(|last| last.kind) else { return Ok(()) };
        if let Err(error) = self.file(kind).sync() {
            let again = std::mem::take(&mut self.unsure);
            self.file(kind).take_back(again.len());
            again.into_iter().rev().for_each(|block| self.waiting.push_front(block));
            return Err(error);
        }
        self.saved = self.unsure.iter().rev().find_map(|block| block.mark).unwrap_or(self.saved);
        self.unsure.clear();
        Ok(())
    }

    fn wait(&mut self, kind: FileKind, block: Block, content: Vec<u8>) {
        self.waiting.push_back(Waiting { kind, block, data: Data::Plain(content), mark: None });
    }

    /// Puts a batch into blocks. Cannot fail, so that what was handed over is never dropped.
    fn line_up(&mut self, batch: Batch) {
        self.line_up_chunks(&batch.chunks);
        for StartState { tick, data, next } in batch.jumps {
            let (block, content) = jump_block(tick, data, next);
            self.wait(FileKind::Jumps, block, content);
        }
        self.line_up_ticks(&batch.ticks);
        if batch.end == self.marked {
            return;
        }
        let waiting = self.waiting.iter().filter(|waiting| waiting.kind == FileKind::Jumps).count();
        let mut content = Vec::new();
        for number in [batch.end.step, batch.end.ticks, (self.jumps.blocks().len() + waiting) as u64] {
            put_number(&mut content, number);
        }
        let block = Block::new(BlockKind::Mark, self.next_chunk, 0, (0, 0));
        let data = Data::Plain(content);
        self.waiting.push_back(Waiting { kind: FileKind::Game, block, data, mark: Some(batch.end) });
        self.marked = batch.end;
    }

    fn line_up_chunks(&mut self, chunks: &[Chunk]) {
        let mut rest = chunks;
        while let Some(first) = rest.first() {
            let alone = first.kind == ChunkKind::Start;
            let mut size = 0;
            let mut fits = |chunk: &&Chunk| {
                size += chunk.data.len() + CHUNK_HEAD;
                chunk.kind != ChunkKind::Start && size <= BLOCK_CONTENT
            };
            // At least one, however large it is.
            let count = if alone { 1 } else { rest.iter().take_while(&mut fits).count().max(1) };
            let (together, after) = rest.split_at(count);
            rest = after;
            let ticks = together
                .iter()
                .fold((u64::MAX, 0), |(from, to), chunk| (chunk.tick.min(from), chunk.to_tick.max(to)));
            let kind = if alone { BlockKind::Start } else { BlockKind::Data };
            let block = Block::new(kind, self.next_chunk, count as u32, ticks);
            self.wait(FileKind::Game, block, write_chunks(together));
            self.ranges.extend(together.iter().map(Chunk::range));
            self.next_chunk += count as u64;
        }
    }

    fn line_up_ticks(&mut self, ticks: &[Tick]) {
        let mut filled: Vec<(&TickSummary, &[BlockChange])> = Vec::with_capacity(ticks.len());
        let before = self.last.take();
        let mut last = before.as_ref();
        let mut next = self.next_tick;
        for (summary, changes) in ticks {
            let still = last.unwrap_or(summary);
            filled.extend((next..summary.tick).map(|_| (still, &[][..])));
            filled.push((summary, changes));
            last = Some(summary);
            next = summary.tick + 1;
        }
        let mut rest = filled.as_slice();
        while !rest.is_empty() {
            let mut things = 0;
            let fits = |(summary, changes): &&(&TickSummary, &[BlockChange])| {
                things += summary.entities.len() + changes.len();
                things <= BLOCK_THINGS
            };
            let count = rest.iter().take(BLOCK_TICKS).take_while(fits).count().max(1);
            let (ticks, after) = rest.split_at(count);
            rest = after;
            let before = self.names.count();
            let block = SummaryBlock::build(self.next_tick, ticks.iter().copied(), &mut self.names);
            self.names.note_stays(&block);
            let span = (self.next_tick, self.next_tick + u64::from(block.ticks) - 1);
            let header = Block::new(BlockKind::Data, self.next_tick, block.ticks, span);
            let from = std::mem::replace(&mut self.names_before, before);
            self.wait(FileKind::Summary, header, block.write(&self.names, from));
            self.next_tick += u64::from(block.ticks);
        }
        self.last = last.cloned();
    }

    /// Writes the indexes and returns the length in ticks. The files are complete without an index, so nothing is
    /// lost if the disk is full.
    pub(crate) fn finish(self) -> u64 {
        let length = if self.next_tick > 0 {
            self.summary.blocks().last().map_or(0, Block::end).max(self.saved.ticks)
        } else {
            self.game.blocks().iter().map(|block| block.last_tick.saturating_add(1)).max().unwrap_or(0)
        };
        // The names and ranges know everything. If some did not get to the disk, an index would promise too much.
        if self.waiting.is_empty() && self.unsure.is_empty() {
            let _ = self.game.finish(&write_ranges(&self.ranges));
            let _ = self.jumps.finish(&[]);
            // With names missing, readers gather them from the blocks.
            let names = if self.names.is_whole() { self.names.write_all() } else { Vec::new() };
            let _ = self.summary.finish(&names);
        }
        length
    }
}

fn jump_block(tick: u64, data: Vec<u8>, next: u64) -> (Block, Vec<u8>) {
    let chunk = Chunk { tick, to_tick: tick, kind: ChunkKind::Start, data };
    (Block::new(BlockKind::Start, next, 1, (tick, tick)), write_chunks(&[chunk]))
}

/// A restart point as it will be in the file, for [`add_jump`]. `base` is one of those that are there.
pub(crate) fn pack_jump(jump: StartState, base: Option<Base>) -> Result<Packed, Error> {
    let (block, content) = jump_block(jump.tick, jump.data, jump.next);
    pack_near(FileKind::Jumps, block, &content, base).map_err(Error::internal)
}

/// Adds a restart point to a recording that has ended. Its game data stays as it is.
pub(crate) fn add_jump(folder: &Path, packed: &Packed) -> Result<(), Error> {
    let path = folder.join(file_name(FileKind::Jumps));
    let open = || {
        let mut file = OpenBlocks::open(path.clone(), FileKind::Jumps)?;
        if file.is_foreign() {
            return Err(file.unreadable());
        }
        // Only the last one can be half written.
        let mut count = file.blocks.list.len();
        if count > 0 && !file.is_whole(count - 1)? {
            count -= 1;
        }
        Ok((file, count))
    };
    let (file, count) = match open().or_else(|_| open()).or_else(|_| open()) {
        Ok(found) => found,
        Err(_) => (OpenBlocks::set_aside(path.clone(), FileKind::Jumps)?, 0),
    };
    let mut file = file.go_on(count, true)?;
    file.add(packed)?;
    if let Err(error) = file.sync() {
        file.take_back(1);
        return Err(error);
    }
    files::sync_folder(folder);
    Ok(())
}
