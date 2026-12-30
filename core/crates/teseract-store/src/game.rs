//! Reading the game data of a recording. What the bytes mean is known only to the game side.

use std::collections::HashSet;
use std::io;
use std::iter::repeat_n;
use std::sync::Arc;

use serde::{Deserialize, Serialize};
use teseract_core::{Error, RecordingId};

use crate::Shared;
use crate::block::{Base, Block, BlockKind, Blocks, FileKind, Nearby, read_content};
use crate::bytes::{Reader, fold, put_bytes, put_number, unfold};
use crate::files::failed;

/// What a piece of game data is.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
#[repr(u8)]
pub enum ChunkKind {
    /// The whole state of the world. The first chunk, and the first one after every pause. Playing on past it
    /// means starting anew from it.
    Start = 1,
    /// Packets the game received.
    Packet = 2,
    /// What the recording player did, which no server sends back.
    OwnAction = 3,
}

/// One piece of game data.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Chunk {
    /// Its first recording tick.
    pub tick: u64,
    /// Its last recording tick, which belongs to it. The same as `tick` for a start state.
    pub to_tick: u64,
    /// What it is.
    pub kind: ChunkKind,
    /// Only the game side understands this.
    pub data: Vec<u8>,
}

/// The ticks one chunk covers.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ChunkRange {
    /// Its first tick.
    pub tick: u64,
    /// Its last tick, which belongs to it.
    pub to_tick: u64,
    /// What it is.
    pub kind: ChunkKind,
}

/// Some chunks in a row.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Chunks {
    /// The number of the first one. All chunks of a recording are numbered from 0. Higher than asked for if the
    /// ones in between cannot be read.
    pub first: u64,
    /// In the order they were recorded. Empty at the end of the recording.
    pub list: Vec<Chunk>,
}

impl Chunks {
    /// Where to go on reading.
    pub const fn next(&self) -> u64 {
        self.first + self.list.len() as u64
    }
}

/// A state to begin playing from.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct StartState {
    /// The state of the world at the beginning of this tick.
    pub tick: u64,
    /// Only the game side understands this.
    pub data: Vec<u8>,
    /// The chunk to go on with: `chunks_from(next)`.
    pub next: u64,
}

impl Chunk {
    pub(crate) const fn range(&self) -> ChunkRange {
        ChunkRange { tick: self.tick, to_tick: self.to_tick, kind: self.kind }
    }
}

impl ChunkRange {
    fn write(self, out: &mut Vec<u8>, before: &mut u64) {
        put_number(out, fold(self.tick.wrapping_sub(*before) as i64));
        put_number(out, self.to_tick - self.tick);
        out.push(self.kind as u8);
        *before = self.tick;
    }

    fn read(from: &mut Reader, before: &mut u64) -> Option<Self> {
        let tick = before.wrapping_add_signed(unfold(from.number()?));
        let to_tick = tick.checked_add(from.number()?)?;
        let kind = match from.u8()? {
            1 => ChunkKind::Start,
            2 => ChunkKind::Packet,
            3 => ChunkKind::OwnAction,
            _ => return None,
        };
        *before = tick;
        Some(Self { tick, to_tick, kind })
    }
}

pub(crate) fn write_chunks(chunks: &[Chunk]) -> Vec<u8> {
    let mut out = Vec::with_capacity(chunks.iter().map(|chunk| chunk.data.len() + 16).sum());
    let mut before = 0;
    for chunk in chunks {
        chunk.range().write(&mut out, &mut before);
        put_bytes(&mut out, &chunk.data);
    }
    out
}

/// All ranges, for the index of a finished file.
pub(crate) fn write_ranges(ranges: &[ChunkRange]) -> Vec<u8> {
    let (mut out, mut before) = (Vec::new(), 0);
    ranges.iter().for_each(|range| range.write(&mut out, &mut before));
    out
}

fn read_ranges(bytes: &[u8]) -> Option<Vec<ChunkRange>> {
    let (mut from, mut before, mut ranges) = (Reader::new(bytes), 0, Vec::new());
    while !from.is_empty() {
        ranges.push(ChunkRange::read(&mut from, &mut before)?);
    }
    Some(ranges)
}

/// The ranges of the chunks in one block, without their data.
pub(crate) fn ranges_in(content: &[u8]) -> Option<Vec<ChunkRange>> {
    let (mut from, mut before, mut ranges) = (Reader::new(content), 0, Vec::new());
    while !from.is_empty() {
        ranges.push(ChunkRange::read(&mut from, &mut before)?);
        from.bytes()?;
    }
    Some(ranges)
}

fn read_chunks(content: &[u8], count: u32) -> Option<Vec<Chunk>> {
    let mut from = Reader::new(content);
    // Each takes at least four bytes.
    let mut chunks = Vec::with_capacity((count as usize).min(content.len() / 4));
    let mut before = 0;
    while !from.is_empty() {
        let ChunkRange { tick, to_tick, kind } = ChunkRange::read(&mut from, &mut before)?;
        chunks.push(Chunk { tick, to_tick, kind, data: from.bytes()?.to_vec() });
    }
    (chunks.len() == count as usize).then_some(chunks)
}

/// The ranges of all chunks in these blocks, each with what could be read of it. A chunk that is lost stands for
/// all ticks it may have had, so nothing that needs a clean border falls into it.
///
/// There are never more than the numbers of the chunks allow, whatever the blocks say.
pub(crate) fn ranges_of(blocks: &[(Block, Option<Vec<ChunkRange>>)]) -> Vec<ChunkRange> {
    let room = |all: &Vec<_>, end: u64| end.saturating_sub(all.len() as u64) as usize;
    let mut all: Vec<ChunkRange> = Vec::new();
    let mut last_tick = 0;
    for (block, ranges) in blocks {
        let begins = if block.count > 0 { block.first_tick } else { last_tick };
        let lost = ChunkRange {
            tick: last_tick.min(begins),
            to_tick: begins.max(last_tick),
            kind: ChunkKind::Packet,
        };
        let hole = room(&all, block.first);
        all.extend(repeat_n(lost, hole));
        if block.count == 0 {
            continue;
        }
        let room = room(&all, block.end());
        match ranges {
            Some(ranges) => all.extend(ranges.iter().take(room)),
            None => {
                let kind = if block.kind == BlockKind::Start { ChunkKind::Start } else { ChunkKind::Packet };
                let lost = ChunkRange { tick: block.first_tick, to_tick: block.last_tick, kind };
                all.extend(repeat_n(lost, room));
            }
        }
        last_tick = last_tick.max(block.last_tick);
    }
    all
}

/// A stretch of a recording that cannot be read, because the file is damaged there.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct Gap {
    /// The first tick that may be touched.
    pub from_tick: u64,
    /// The last tick that may be touched.
    pub to_tick: u64,
}

/// A place between chunks where all before it end earlier than all after it begin.
struct Boundary {
    /// The number of the chunk after it.
    next: u64,
    /// The last tick before it. `None` at the very beginning.
    end: Option<u64>,
    /// The first tick after it. `None` at the very end.
    begin: Option<u64>,
}

fn boundaries(ranges: &[ChunkRange]) -> impl Iterator<Item = Boundary> {
    // The earliest tick from each chunk on.
    let mut begins = vec![None; ranges.len() + 1];
    for (at, range) in ranges.iter().enumerate().rev() {
        begins[at] = Some(begins[at + 1].map_or(range.tick, |later: u64| later.min(range.tick)));
    }
    let mut last = None;
    begins.into_iter().enumerate().filter_map(move |(at, begin)| {
        let end = last;
        last = ranges.get(at).map(|range| range.to_tick).max(last);
        let is_one = begin.is_none_or(|begin| end.is_none_or(|end| end < begin));
        is_one.then_some(Boundary { next: at as u64, end, begin })
    })
}

/// The game data of one recording. Made with [`crate::Store::read_game`]. Any number of them can read the same
/// recording at once, also while it is being recorded.
#[derive(Debug)]
pub struct GameReader {
    shared: Arc<Shared>,
    id: RecordingId,
    blocks: Blocks,
    /// Extra start states along the way.
    jumps: Blocks,
}

impl GameReader {
    pub(crate) fn open(shared: Arc<Shared>, id: RecordingId) -> Result<Self, Error> {
        let find = |kind| shared.with_file(id, kind, |file| Blocks::find(file, kind));
        let blocks = find(FileKind::Game)?;
        // The jumps only save time, so a recording without them is as good.
        let jumps = find(FileKind::Jumps).unwrap_or_default();
        Ok(Self { blocks, jumps, shared, id })
    }

    /// Takes in what was written since, restart points as well. Returns whether there are more chunks.
    pub fn refresh(&mut self) -> Result<bool, Error> {
        let new = Self::open(Arc::clone(&self.shared), self.id)?;
        let more = new.chunk_count() > self.chunk_count();
        *self = new;
        Ok(more)
    }

    /// How many chunks can be read.
    pub fn chunk_count(&self) -> u64 {
        self.blocks.list.last().map_or(0, Block::end)
    }

    /// The states one can begin from, as pairs of tick and next chunk, in playing order.
    pub fn starts(&self) -> Vec<(u64, u64)> {
        self.start_blocks().into_iter().map(|(_, block, next)| (block.first_tick, next)).collect()
    }

    /// The ticks at which the recording began or went on after a pause, in playing order.
    pub fn own_starts(&self) -> Vec<u64> {
        let starts = self.blocks.list.iter().filter(|block| block.kind == BlockKind::Start);
        starts.map(|block| block.first_tick).collect()
    }

    /// How large the largest start state is: its bytes, and those it takes in the file. 0 if there is none.
    pub fn largest_start(&self) -> (u64, u64) {
        let sizes = self.start_blocks().into_iter().map(|(_, block, _)| block.sizes());
        sizes.max().unwrap_or_default()
    }

    /// Every start state: the file it is in, its block, and the chunk that follows.
    fn start_blocks(&self) -> Vec<(FileKind, Block, u64)> {
        let count = self.chunk_count();
        let starts = |blocks: &Blocks| {
            blocks.list.iter().filter(|block| block.kind.is_start()).copied().collect::<Vec<_>>()
        };
        let own = starts(&self.blocks).into_iter().map(|block| (FileKind::Game, block, block.end()));
        let extra = starts(&self.jumps).into_iter().map(|block| (FileKind::Jumps, block, block.first));
        let mut all: Vec<_> = own.chain(extra).filter(|(_, _, next)| *next <= count).collect();
        all.sort_by_key(|&(_, _, next)| next);
        all
    }

    /// The state that needs the least replaying to reach the beginning of `tick`: the last one that is not
    /// later. If none of those can be read, the first one after it. `None` if there is none at all.
    pub fn best_start(&self, tick: u64) -> Result<Option<StartState>, Error> {
        let (mut before, after): (Vec<_>, Vec<_>) =
            self.start_blocks().into_iter().partition(|(_, block, _)| block.first_tick <= tick);
        before.reverse();
        for (kind, block, next) in before.into_iter().chain(after) {
            if let Some(chunk) = self.read_block(kind, &block)?.and_then(|mut chunks| chunks.pop()) {
                return Ok(Some(StartState { tick: chunk.tick, data: chunk.data, next }));
            }
        }
        Ok(None)
    }

    /// The chunks from number `next` on: as many as lie together in the file, up to a few megabytes.
    pub fn chunks_from(&self, next: u64) -> Result<Chunks, Error> {
        let index = self.blocks.list.partition_point(|block| block.end() <= next);
        for block in self.blocks.list[index..].iter().filter(|block| block.count > 0) {
            if let Some(mut list) = self.read_block(FileKind::Game, block)? {
                let first = next.max(block.first);
                list.drain(..(first - block.first) as usize);
                return Ok(Chunks { first, list });
            }
        }
        Ok(Chunks { first: next, list: Vec::new() })
    }

    /// Where game data is damaged. Reads the whole recording once, about a second for some hours. Playing across
    /// a gap is possible, but the world may be wrong until the next start state.
    pub fn gaps(&self) -> Result<Vec<Gap>, Error> {
        self.shared.with_file(self.id, FileKind::Game, |file| {
            let (mut gaps, mut end, mut last_tick) = (Vec::new(), 0, 0);
            for block in &self.blocks.list {
                if block.first > end {
                    let to = if block.count > 0 { block.first_tick } else { last_tick };
                    gaps.push(Gap { from_tick: last_tick, to_tick: to.max(last_tick) });
                }
                end = block.end();
                if block.count > 0 {
                    if read_content(file, block).map_err(failed(&file.path))?.is_none() {
                        gaps.push(Gap { from_tick: block.first_tick, to_tick: block.last_tick });
                    }
                    last_tick = last_tick.max(block.last_tick);
                }
            }
            Ok(gaps)
        })
    }

    /// The ticks of every chunk, by chunk number, without reading their data. A recording that has ended has
    /// them in its index; before that, the game data is gone through once at each call.
    pub fn ranges(&self) -> Result<Vec<ChunkRange>, Error> {
        if let Some(ranges) = self.blocks.extra.as_deref().and_then(read_ranges)
            && ranges.len() as u64 == self.chunk_count()
        {
            return Ok(ranges);
        }
        self.shared.with_file(self.id, FileKind::Game, |file| {
            let mut found = Vec::with_capacity(self.blocks.list.len());
            for block in &self.blocks.list {
                let content = read_content(file, block).map_err(failed(&file.path))?;
                found.push((*block, content.and_then(|content| ranges_in(&content))));
            }
            Ok(ranges_of(&found))
        })
    }

    /// The ticks at which a restart point may be added: those where a chunk begins, everything before it ends
    /// earlier and nothing after it begins earlier. Leaves out ticks that have a start state of the recording.
    pub fn restart_ticks(&self) -> Result<Vec<u64>, Error> {
        let ranges = self.ranges()?;
        let starts = ranges.iter().filter(|range| range.kind == ChunkKind::Start).map(|range| range.tick);
        let starts: HashSet<u64> = starts.collect();
        let begins = boundaries(&ranges).filter_map(|boundary| boundary.begin);
        Ok(begins.filter(|tick| !starts.contains(tick)).collect())
    }

    /// The chunk to go on with after a restart point at `tick`. `None` if a chunk would be cut in two.
    pub(crate) fn boundary_at(&self, tick: u64) -> Result<Option<u64>, Error> {
        let ranges = self.ranges()?;
        // Where two chunks have a gap between them, every tick of the gap will do.
        let fits = |boundary: &Boundary| {
            boundary.end.is_none_or(|end| end < tick) && boundary.begin.is_none_or(|begin| tick <= begin)
        };
        Ok(boundaries(&ranges).find(fits).map(|boundary| boundary.next))
    }

    /// Both files at once, for restart points.
    fn with_nearby<T>(&self, action: impl FnOnce(Nearby<'_>) -> io::Result<T>) -> Result<T, Error> {
        // Without any of them, their file may not be there either, and nobody reads from it.
        let jumps = if self.jumps.list.is_empty() { FileKind::Game } else { FileKind::Jumps };
        self.shared.with_file(self.id, jumps, |jumps| {
            self.shared.with_file(self.id, FileKind::Game, |game| {
                let path = jumps.path.clone();
                let (jumps, game) = ((jumps, &self.jumps.list[..]), (game, &self.blocks.list[..]));
                action(Nearby { jumps, game }).map_err(failed(&path))
            })
        })
    }

    /// What a new restart point at this tick is packed against.
    pub(crate) fn base_for(&self, tick: u64) -> Option<Base> {
        self.with_nearby(|mut nearby| Ok(nearby.base_for(tick))).ok().flatten()
    }

    /// `None` if the block is damaged.
    fn read_block(&self, kind: FileKind, block: &Block) -> Result<Option<Vec<Chunk>>, Error> {
        if kind == FileKind::Jumps {
            let content = self.with_nearby(|mut nearby| nearby.read(block))?;
            return Ok(content.and_then(|content| read_chunks(&content, block.count)));
        }
        self.shared.with_file(self.id, kind, |file| {
            let content = read_content(file, block).map_err(failed(&file.path))?;
            Ok(content.and_then(|content| read_chunks(&content, block.count)))
        })
    }
}
