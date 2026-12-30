//! Reading the scene summary of a recording. Works without the game, also while it is being recorded.

use std::collections::{HashMap, HashSet, VecDeque};
use std::sync::{Arc, Mutex};

use serde::{Deserialize, Serialize};
use teseract_core::{
    BlockChange, EntityNear, EntitySnapshot, EntitySpan, Error, Item, KnownChange, Nearest, Recorder,
    RecordingId, Text, TickSummary, Uuid, Vec3,
};

use crate::block::{Blocks, FileKind, read_content};
use crate::files::failed;
use crate::game::Gap;
use crate::room::{ANSWER_ROOM, BLOCK_ROOM, LOOK, Room, STEPS, UNPACK_ROOM};
use crate::summary_format::{Names, SummaryBlock};
use crate::{Shared, lock};

/// Unpacked blocks kept in memory. Asking for one tick after another then unpacks each block once, also for a
/// few cameras in different places at the same time. Fewer if together they take more than [`BLOCK_ROOM`].
const KEPT_BLOCKS: usize = 8;
/// About what a place takes for which it is known what is there.
const KNOWN_SIZE: usize = 40;

/// One point of a path.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct PathPoint {
    /// Recording tick.
    pub tick: u64,
    /// The feet.
    pub pos: Vec3,
    /// Direction of the body, in degrees.
    pub yaw: f64,
    /// Up and down, positive when looking down.
    pub pitch: f64,
    /// Direction of the head.
    pub head_yaw: f64,
}

/// The scene summary of one recording. Made with [`crate::Store::read_summary`]. Can be shared between threads.
///
/// If a part of the file is damaged, the ticks in it have no answer and everything else is as before. See
/// [`SummaryReader::gaps`].
///
/// Places come back rounded to 1/4096 block and angles to 1/1024 degree. The eyes of the recorder and all
/// heights are exact.
#[derive(Debug)]
pub struct SummaryReader {
    shared: Arc<Shared>,
    id: RecordingId,
    blocks: Blocks,
    names: Names,
    /// Length of a recording that has ended.
    length: Option<u64>,
    kept: Mutex<Kept>,
    /// The blocks that could not be read. Nobody tries them again, and whoever once looked for the nearest one that can be
    /// read leaves the answer here for all of them on the way.
    unreadable: Mutex<HashMap<usize, Option<Nearby>>>,
    /// How often a block was unpacked.
    #[cfg(test)]
    pub(crate) unpacked: std::sync::atomic::AtomicUsize,
}

type Kept = VecDeque<(usize, Arc<SummaryBlock>)>;
/// The number of a block, and the place of a tick in it. `None` if there is none.
type Nearby = Option<(usize, u32)>;

fn size_of_kept(kept: &Kept) -> usize {
    kept.iter().map(|(_, block)| block.size).sum()
}

impl SummaryReader {
    pub(crate) fn open(shared: Arc<Shared>, id: RecordingId, length: Option<u64>) -> Result<Self, Error> {
        let (blocks, names) = shared.with_file(id, FileKind::Summary, |file| {
            let blocks = Blocks::find(file, FileKind::Summary)?;
            let names = blocks.extra.as_deref().and_then(Names::read_all);
            Ok((blocks, names))
        })?;
        let mut reader = Self {
            shared,
            id,
            blocks,
            names: Names::default(),
            length,
            kept: Mutex::default(),
            unreadable: Mutex::default(),
            #[cfg(test)]
            unpacked: std::sync::atomic::AtomicUsize::default(),
        };
        match names {
            Some(names) => reader.names = names,
            None => reader.learn(0)?,
        }
        Ok(reader)
    }

    /// Takes in what was written since. Returns whether there is something new.
    pub fn refresh(&mut self) -> Result<bool, Error> {
        if self.blocks.extra.is_some() {
            return Ok(false);
        }
        // The nearest one may be new.
        lock(&self.unreadable).clear();
        let known = self.blocks.list.len();
        let blocks = &mut self.blocks;
        let more = self.shared.with_file(self.id, FileKind::Summary, |file| {
            blocks.find_more(file).map_err(failed(&file.path))
        })?;
        self.learn(known)?;
        Ok(more)
    }

    /// Reads names and stays out of the blocks from `first` on. Damaged ones are passed over, except at the end:
    /// there it is a write that did not get through. What is too much to be unpacked at once counts as damaged. If the
    /// recording still grows, the next time goes on from there.
    fn learn(&mut self, first: usize) -> Result<(), Error> {
        let (blocks, names) = (&mut self.blocks, &mut self.names);
        if first >= blocks.list.len() {
            return Ok(());
        }
        let good = self.shared.with_file(self.id, FileKind::Summary, |file| {
            let (mut good, mut room) = (first, Room::new(UNPACK_ROOM));
            for (index, block) in blocks.list.iter().enumerate().skip(first) {
                if room.take(block.sizes().0 as usize).is_none() {
                    break;
                }
                let content = read_content(file, block).map_err(failed(&file.path))?;
                let read = |c: Vec<u8>| {
                    SummaryBlock::read(&c, block.first_tick, block.count, Some(&mut *names), None)
                };
                if let Some(block) = content.and_then(read)
                    && names.note_stays(&block)
                {
                    good = index + 1;
                }
            }
            Ok(good)
        })?;
        if self.length.is_none() {
            blocks.shorten(good);
        }
        Ok(())
    }

    /// Where the summary is damaged. Reads all of it once, well below a second for an hour.
    pub fn gaps(&self) -> Result<Vec<Gap>, Error> {
        let missing = |from: u64, to: u64| (from < to).then(|| Gap { from_tick: from, to_tick: to - 1 });
        self.shared.with_file(self.id, FileKind::Summary, |file| {
            let (mut gaps, mut end, mut room) = (Vec::new(), 0, Room::new(UNPACK_ROOM));
            for block in &self.blocks.list {
                room.take(block.sizes().0 as usize).ok_or_else(too_much)?;
                gaps.extend(missing(end, block.first_tick));
                end = block.end();
                if read_content(file, block).map_err(failed(&file.path))?.is_none() {
                    gaps.extend(missing(block.first_tick, end));
                }
            }
            gaps.extend(missing(end, self.duration_ticks()));
            Ok(gaps)
        })
    }

    /// How many ticks there are: 0 to one less than this.
    pub fn duration_ticks(&self) -> u64 {
        self.length.unwrap_or_else(|| self.known_ticks())
    }

    pub(crate) fn known_ticks(&self) -> u64 {
        self.blocks.list.last().map_or(0, |block| block.end())
    }

    /// Everything at one tick: `summary_at`. `None` after the end and in a damaged part.
    pub fn at(&self, tick: u64) -> Result<Option<TickSummary>, Error> {
        Ok(self.block_at(tick)?.and_then(|(block, at)| block.snapshot(at, &self.names)))
    }

    /// One entity at one tick. `None` if it is not there.
    pub fn entity(&self, uuid: Uuid, tick: u64) -> Result<Option<EntitySnapshot>, Error> {
        let numbers = self.names.numbers(uuid);
        if numbers.is_empty() {
            return Ok(None);
        }
        let Some((block, at)) = self.block_at(tick)? else { return Ok(None) };
        Ok(find(&block, numbers, at, &self.names))
    }

    /// Every stay of one entity. Empty if it is nowhere in the recording, or has more stays than fit in the memory.
    pub fn entity_spans(&self, uuid: Uuid) -> Vec<EntitySpan> {
        self.names.spans(Some(uuid), 0, u64::MAX, self.known_ticks()).unwrap_or_default()
    }

    /// The eyes of the person who recorded. In a damaged part they stay where they were last seen, so that a
    /// camera does not jump away.
    pub fn recorder(&self, tick: u64) -> Result<Option<Recorder>, Error> {
        Ok(self.near(tick)?.and_then(|(block, at)| block.recorder(at, &self.names)))
    }

    /// Time of day of the recorded world. In a damaged part it stands still.
    pub fn time_of_day(&self, tick: u64) -> Result<Option<u32>, Error> {
        Ok(self.near(tick)?.and_then(|(block, at)| block.time_of_day(at)))
    }

    /// Where one entity went, from the first to the last tick, one point every `step` ticks:
    /// `summary_entity_path`. Ticks without the entity are left out. Fails with `not_found` if the entity is
    /// nowhere in the recording.
    pub fn entity_path(&self, uuid: Uuid, from: u64, to: u64, step: u64) -> Result<Vec<PathPoint>, Error> {
        check_range(from, to)?;
        let numbers = self.names.numbers(uuid);
        if numbers.is_empty() {
            return Err(Error::NotFound { what: Item::Entity, id: uuid.to_string() });
        }
        let step = step.max(1);
        let (mut points, mut room, mut steps) = (Vec::new(), Room::new(ANSWER_ROOM), Room::new(STEPS));
        self.each_block(from, to, Some(&numbers.iter().copied().collect()), |block| {
            let first = from.max(block.first_tick);
            let first = (first - from).div_ceil(step).saturating_mul(step).saturating_add(from);
            let last = to.min(block.first_tick + u64::from(block.ticks) - 1);
            for tick in (first..=last).step_by(usize::try_from(step).unwrap_or(usize::MAX)) {
                let at = (tick - block.first_tick) as u32;
                steps.take(numbers.len() * LOOK)?;
                if let Some(entity) = find(block, numbers, at, &self.names) {
                    let EntitySnapshot { pos, yaw, pitch, head_yaw, .. } = entity;
                    room.take_all::<PathPoint>(1)?;
                    points.push(PathPoint { tick, pos, yaw, pitch, head_yaw });
                }
            }
            Some(())
        })?;
        Ok(points)
    }

    /// Who was there at some time from the first to the last tick, both included: `summary_entities_in_range`.
    /// An entity that left and came back is there twice.
    pub fn entities_in_range(&self, from: u64, to: u64) -> Result<Vec<EntitySpan>, Error> {
        check_range(from, to)?;
        self.names.spans(None, from, to, self.known_ticks()).ok_or_else(too_much)
    }

    /// Blocks that changed from the first to the last tick, both included.
    pub fn block_changes(&self, from: u64, to: u64) -> Result<Vec<BlockChange>, Error> {
        check_range(from, to)?;
        let (mut changes, mut room) = (Vec::new(), Room::new(ANSWER_ROOM));
        self.each_block(from, to, Some(&HashSet::new()), |block| {
            for (tick, pos, name) in block.changes(&self.names).filter(|one| (from..=to).contains(&one.0)) {
                room.take(size_of::<BlockChange>() + name.len())?;
                changes.push(BlockChange { tick, pos, block: name.to_owned() });
            }
            Some(())
        })?;
        Ok(changes)
    }

    /// The changes of a range with what was there before, where that is certain: an earlier change of the same place says it,
    /// and all the time since then the land there was loaded, because the recorder was near. Land that a game forgets and gets
    /// again may have changed without a word. `anew` are the ticks at which the recording went on after a pause: then, too,
    /// anything may be different. Only the places that are `wanted` count, so a small question about a long recording has
    /// an answer.
    pub fn block_history(
        &self,
        from: u64,
        to: u64,
        anew: &[u64],
        wanted: impl Fn([i32; 3]) -> bool,
    ) -> Result<Vec<KnownChange>, Error> {
        check_range(from, to)?;
        let (mut changes, mut room, mut steps) = (Vec::new(), Room::new(ANSWER_ROOM), Room::new(STEPS));
        let anew: HashSet<u64> = anew.iter().copied().collect();
        let mut known = Known::default();
        let (mut stands, mut end) = (None, 0);
        self.each_block(0, to, Some(&HashSet::new()), |block| {
            steps.take(block.ticks as usize * LOOK)?;
            if block.first_tick != end {
                known = Known::default();
            }
            end = block.first_tick + u64::from(block.ticks);
            let mut left = block.raw_changes().iter().peekable();
            for at in 0..block.ticks {
                let tick = block.first_tick + u64::from(at);
                if tick > to {
                    break;
                }
                let Some((eyes, dimension)) = block.whereabouts(at) else { continue };
                let chunk = [eyes[0], eyes[2]].map(|value| (value / CHUNK).floor() as i64);
                if anew.contains(&tick) || stands.is_some_and(|(_, before)| before != dimension) {
                    known = Known::default();
                } else if stands.is_some_and(|(before, _)| before != chunk) {
                    known.stay_near(chunk);
                }
                stands = Some((chunk, dimension));
                while let Some(&(_, pos, now)) = left.next_if(|change| change.0 == at) {
                    if !wanted(pos) {
                        continue;
                    }
                    if tick >= from {
                        let [dimension, block] = [dimension, now].map(|id| self.names.text(id));
                        let before =
                            known.get(pos).map(|id| self.names.text(id)).filter(|name| !name.is_empty());
                        let names = dimension.len() + block.len() + before.map_or(0, str::len);
                        room.take(size_of::<KnownChange>() + names)?;
                        changes.push(KnownChange {
                            tick,
                            dimension: dimension.to_owned(),
                            pos,
                            block: block.to_owned(),
                            before: before.map(str::to_owned),
                        });
                    }
                    if is_near(chunk_of(pos), chunk) {
                        known.insert(pos, now);
                    }
                    // What is known now shares the room with the answer.
                    (known.places * KNOWN_SIZE <= room.left()).then_some(())?;
                }
            }
            Some(())
        })?;
        Ok(changes)
    }

    /// Those of [`Self::entities_in_range`] with how near they came to `whom`, or to the one who recorded, within the range.
    /// The one itself is left out. Fails with `not_found` if `whom` is nowhere in the recording.
    pub fn entities_near(&self, from: u64, to: u64, whom: Option<Uuid>) -> Result<Vec<EntityNear>, Error> {
        let spans = self.entities_in_range(from, to)?;
        if let Some(uuid) = whom.filter(|uuid| self.names.numbers(*uuid).is_empty()) {
            return Err(Error::NotFound { what: Item::Entity, id: uuid.to_string() });
        }
        let mut of: HashMap<Uuid, Vec<usize>> = HashMap::new();
        for (index, span) in spans.iter().enumerate() {
            of.entry(span.uuid).or_default().push(index);
        }
        let mut nearest: Vec<Option<Nearest>> = vec![None; spans.len()];
        let (mut itself, mut steps) = (whom, Room::new(STEPS));
        self.each_block(from, to, None, |block| {
            itself = whom.or_else(|| block.recorder(0, &self.names).map(|recorder| recorder.uuid)).or(itself);
            let numbers = itself.map_or(&[][..], |uuid| self.names.numbers(uuid));
            steps.take(numbers.len() * LOOK)?;
            let numbers: HashSet<u32> = numbers.iter().copied().collect();
            let (bodies, others): (Vec<_>, Vec<_>) =
                block.entities.iter().partition(|track| numbers.contains(&track.entity));
            let first = from.saturating_sub(block.first_tick) as u32;
            let end = (to - block.first_tick).min(u64::from(block.ticks) - 1) as u32 + 1;
            steps.take((end - first) as usize * (1 + bodies.len()) * LOOK)?;
            let center = |at: u32| {
                let body = bodies.iter().find_map(|track| track.feet(at));
                // Whoever recorded has a body in the summary except when dead. Then the eyes say where the view was.
                body.or_else(|| whom.is_none().then(|| block.whereabouts(at).map(|(eyes, _)| eyes)).flatten())
            };
            let centers: Vec<_> = (first..end).map(center).collect();
            for track in others {
                let Some(places) = self.names.uuid(track.entity).and_then(|uuid| of.get(&uuid)) else {
                    continue;
                };
                let mut feet = track.walk();
                for (start, stop) in track.runs_in(first, end) {
                    steps.take(LOOK + (stop - start) as usize)?;
                    // The stay that it belongs to. They are in the order they began.
                    let tick = block.first_tick + u64::from(start);
                    let begun = places.partition_point(|index| spans[*index].appeared_tick <= tick);
                    let Some(&index) = begun.checked_sub(1).and_then(|last| places.get(last)) else {
                        continue;
                    };
                    if spans[index].vanished_tick.is_some_and(|end| end <= tick) {
                        continue;
                    }
                    for at in start..stop {
                        let (Some(center), Some(feet)) = (&centers[(at - first) as usize], feet(at)) else {
                            continue;
                        };
                        let square: f64 = feet.iter().zip(center).map(|(a, b)| (a - b) * (a - b)).sum();
                        let distance = square.sqrt();
                        if nearest[index].is_none_or(|best| distance < best.distance) {
                            nearest[index] =
                                Some(Nearest { distance, tick: block.first_tick + u64::from(at) });
                        }
                    }
                }
            }
            Some(())
        })?;
        let others = spans.into_iter().zip(nearest).filter(|(span, _)| Some(span.uuid) != itself);
        Ok(others.map(|(span, nearest)| EntityNear { span, nearest }).collect())
    }

    /// Goes through the blocks of a range without keeping them. Only the entities in `only` are read. Fails at once if the
    /// action has no more room, or if more than [`UNPACK_ROOM`] would be unpacked.
    pub(crate) fn each_block(
        &self,
        from: u64,
        to: u64,
        only: Option<&HashSet<u32>>,
        mut action: impl FnMut(&SummaryBlock) -> Option<()>,
    ) -> Result<(), Error> {
        let list = &self.blocks.list;
        let start = list.partition_point(|block| block.last_tick < from);
        self.shared.with_file(self.id, FileKind::Summary, |file| {
            let mut room = Room::new(UNPACK_ROOM);
            for block in list[start..].iter().take_while(|block| block.first_tick <= to) {
                room.take(block.sizes().0 as usize).ok_or_else(too_much)?;
                let content = read_content(file, block).map_err(failed(&file.path))?;
                let read = |c: Vec<u8>| SummaryBlock::read(&c, block.first_tick, block.count, None, only);
                if let Some(block) = content.and_then(read) {
                    action(&block).ok_or_else(too_much)?;
                }
            }
            Ok(())
        })
    }

    /// The block with this tick, and the place of the tick in it. `None` after the end and in a damaged part.
    fn block_at(&self, tick: u64) -> Result<Option<(Arc<SummaryBlock>, u32)>, Error> {
        let index = self.blocks.list.partition_point(|block| block.last_tick < tick);
        let Some(header) = self.blocks.list.get(index).filter(|block| block.first_tick <= tick) else {
            return Ok(None);
        };
        Ok(self.block(index)?.map(|block| (block, (tick - header.first_tick) as u32)))
    }

    /// Like `block_at`, but in a damaged part the last tick before it, or else the first one after it.
    fn near(&self, tick: u64) -> Result<Option<(Arc<SummaryBlock>, u32)>, Error> {
        if tick >= self.duration_ticks() {
            return Ok(None);
        }
        if let Some(found) = self.block_at(tick)? {
            return Ok(Some(found));
        }
        let Some((index, at)) = self.nearest(tick)? else { return Ok(None) };
        Ok(self.block(index)?.map(|block| (block, at)))
    }

    /// Where the last tick before this one is that can be read, or else the first one after it. This one cannot. However often
    /// it is asked, each block is read once.
    fn nearest(&self, tick: u64) -> Result<Nearby, Error> {
        let list = &self.blocks.list;
        let after = list.partition_point(|block| block.last_tick < tick);
        let here = list.get(after).filter(|block| block.first_tick <= tick).map(|_| after);
        let (mut passed, mut room, mut found) = (Vec::new(), Room::new(UNPACK_ROOM), None);
        for index in here.into_iter().chain((0..after).rev()).chain(after..list.len()) {
            let known = lock(&self.unreadable).get(&index).copied();
            if let Some(Some(answer)) = known {
                // Nothing between this one and that one can be read either.
                found = answer;
                break;
            }
            if known.is_none() {
                if room.take(list[index].sizes().0 as usize).is_none() {
                    break;
                }
                if let Some(block) = self.block(index)? {
                    found = Some((index, if index < after { block.ticks.saturating_sub(1) } else { 0 }));
                    break;
                }
            }
            passed.push(index);
        }
        lock(&self.unreadable).extend(passed.into_iter().map(|index| (index, Some(found))));
        Ok(found)
    }

    /// The block with this number, from memory if it was asked for lately.
    fn block(&self, index: usize) -> Result<Option<Arc<SummaryBlock>>, Error> {
        let mut kept = lock(&self.kept);
        if lock(&self.unreadable).contains_key(&index) {
            return Ok(None);
        }
        if let Some(place) = kept.iter().position(|(kept, _)| *kept == index) {
            let found = kept.swap_remove_back(place);
            kept.extend(found);
            return Ok(kept.back().map(|(_, block)| Arc::clone(block)));
        }
        let Some(header) = self.blocks.list.get(index) else { return Ok(None) };
        let content = self.shared.with_file(self.id, FileKind::Summary, |file| {
            read_content(file, header).map_err(failed(&file.path))
        })?;
        let read = |c: Vec<u8>| SummaryBlock::read(&c, header.first_tick, header.count, None, None);
        #[cfg(test)]
        self.unpacked.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
        let Some(block) = content.and_then(read).map(Arc::new) else {
            lock(&self.unreadable).insert(index, None);
            return Ok(None);
        };
        kept.push_back((index, Arc::clone(&block)));
        while kept.len() > KEPT_BLOCKS || (kept.len() > 1 && size_of_kept(&kept) > BLOCK_ROOM) {
            kept.pop_front();
        }
        Ok(Some(block))
    }

    /// What the blocks take that are kept in memory.
    #[cfg(test)]
    pub(crate) fn kept_size(&self) -> usize {
        size_of_kept(&lock(&self.kept))
    }
}

const CHUNK: f64 = 16.0;
/// A server never keeps less land around a player than this many chunks to each side.
const ALWAYS_THERE: u64 = 2;

fn chunk_of(pos: [i32; 3]) -> [i64; 2] {
    [pos[0], pos[2]].map(|place| i64::from(place).div_euclid(16))
}

/// Whether a game that stands in this chunk surely has the land of the other one.
fn is_near(other: [i64; 2], chunk: [i64; 2]) -> bool {
    other.iter().zip(chunk).all(|(other, chunk)| other.abs_diff(chunk) <= ALWAYS_THERE)
}

/// What became of the places around the recorder, chunk by chunk: a step into the next chunk need not look at every place again.
#[derive(Default)]
struct Known {
    chunks: HashMap<[i64; 2], HashMap<[i32; 3], u32>>,
    places: usize,
}

impl Known {
    fn get(&self, pos: [i32; 3]) -> Option<u32> {
        self.chunks.get(&chunk_of(pos))?.get(&pos).copied()
    }

    fn insert(&mut self, pos: [i32; 3], block: u32) {
        let before = self.chunks.entry(chunk_of(pos)).or_default().insert(pos, block);
        self.places += usize::from(before.is_none());
    }

    /// Forgets the land that a game in this chunk may have forgotten.
    fn stay_near(&mut self, chunk: [i64; 2]) {
        self.chunks.retain(|other, _| is_near(*other, chunk));
        self.places = self.chunks.values().map(HashMap::len).sum();
    }
}

/// The entity with one of these numbers, if it is there.
fn find(block: &SummaryBlock, numbers: &[u32], at: u32, names: &Names) -> Option<EntitySnapshot> {
    numbers.iter().find_map(|number| {
        let index = block.entities.binary_search_by_key(number, |track| track.entity).ok()?;
        block.entities[index].snapshot(at, names)
    })
}

/// An answer that would fill the memory. Only a file that somebody made for it, or a range that nobody could read, has one.
fn too_much() -> Error {
    Error::invalid(
        Text::new(
            "한 번에 답하기에는 이 구간에 든 것이 너무 많아요.",
            "There is too much in this range for one answer.",
        ),
        Text::new("더 짧은 구간으로 나눠 주세요.", "Ask for shorter ranges."),
    )
}

fn check_range(from: u64, to: u64) -> Result<(), Error> {
    if from <= to {
        return Ok(());
    }
    Err(Error::invalid(
        Text::new(
            format!("처음 틱({from})이 마지막 틱({to})보다 뒤예요."),
            format!("The first tick ({from}) is after the last tick ({to})."),
        ),
        Text::new("두 값을 바꿔서 다시 해 주세요.", "Swap the two and try again."),
    ))
}
