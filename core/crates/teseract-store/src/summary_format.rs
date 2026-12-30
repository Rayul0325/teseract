//! What is inside a block of the scene summary. A block covers some ticks in a row. For every value it holds
//! the first one and then only the changes, one value after another over all ticks, because equal kinds of
//! numbers side by side pack best. `docs/file-format.md` describes the bytes.

use std::collections::{HashMap, HashSet};

use teseract_core::{
    BlockChange, EntityKind, EntitySnapshot, EntitySpan, Recorder, TickSummary, Uuid, Weather, WorldSummary,
};

use crate::bytes::{Reader, fold, put_bytes, put_number, unfold};
use crate::room::{self, ANSWER_ROOM, BLOCK_ROOM, NAMES_ROOM, Room};

/// Places of entities are kept in steps of 1/4096 block, the step the game itself uses on the network.
const PLACE_STEPS: f64 = 4096.0;
/// Angles of entities are kept in steps of 1/1024 degree.
const ANGLE_STEPS: f64 = 1024.0;
/// More names than a recording has. A number is believed before the names below it are known.
const MOST_NAMES: u64 = 1 << 23;
/// With so many names a summary ends. What was handed over by then still fits below [`MOST_NAMES`].
const ENOUGH_NAMES: usize = if cfg!(test) { 1000 } else { 6 << 20 };
/// The longest name, in bytes: the link between the core and the games has two bytes for the length.
const MOST_NAME: usize = 0xffff;
/// About what one of these takes in memory, with its entries in the lists that find it. A name takes its letters twice more.
const NAME_SIZE: usize = 100;
const ENTITY_SIZE: usize = 160;
const STAY_SIZE: usize = 128;

/// One value over the ticks of a block: where it changed, and what it became.
#[derive(Debug, Clone, Default, PartialEq)]
struct Series {
    at: Vec<u32>,
    values: Vec<i64>,
}

/// How a value is written, given the one before.
#[derive(Clone, Copy)]
enum Step {
    /// The difference. For whole numbers.
    Difference,
    /// The bits that differ, so that the exact number comes back.
    Bits,
}

impl Series {
    fn push(&mut self, at: u32, value: i64) {
        if self.values.last() != Some(&value) {
            self.at.push(at);
            self.values.push(value);
        }
    }

    fn get(&self, at: u32) -> Option<i64> {
        self.values.get(self.at.partition_point(|&changed| changed <= at).checked_sub(1)?).copied()
    }

    fn exact(&self, at: u32) -> Option<f64> {
        self.get(at).map(|bits| f64::from_bits(bits as u64))
    }

    fn write(&self, out: &mut Vec<u8>, step: Step) {
        put_number(out, self.at.len() as u64);
        let mut next = 0;
        for &at in &self.at {
            put_number(out, u64::from(at - next));
            next = at + 1;
        }
        let mut before = 0;
        for &value in &self.values {
            match step {
                Step::Difference => put_number(out, fold(value.wrapping_sub(before))),
                Step::Bits => put_number(out, ((value ^ before) as u64).swap_bytes()),
            }
            before = value;
        }
    }

    /// `ticks` is how many the block has: a value cannot change more often.
    fn read(from: &mut Reader, step: Step, ticks: u32, room: &mut Room) -> Option<Self> {
        let count = from.count().filter(|&count| count <= ticks as usize)?;
        room.take_all::<u32>(count)?;
        room.take_all::<i64>(count)?;
        let (mut at, mut values) = (Vec::with_capacity(count), Vec::with_capacity(count));
        let mut next = 0u32;
        for _ in 0..count {
            let changed = next.checked_add(u32::try_from(from.number()?).ok()?)?;
            at.push(changed);
            next = changed.checked_add(1)?;
        }
        let mut before = 0i64;
        for _ in 0..count {
            before = match step {
                Step::Difference => before.wrapping_add(unfold(from.number()?)),
                Step::Bits => before ^ from.number()?.swap_bytes() as i64,
            };
            values.push(before);
        }
        Some(Self { at, values })
    }
}

/// One entity over the ticks of a block.
#[derive(Debug, Default)]
pub(crate) struct EntityTrack {
    pub entity: u32,
    /// When it was there: from the first offset up to, but not including, the second.
    runs: Vec<(u32, u32)>,
    /// x, y, z, yaw, pitch, head_yaw
    moves: [Series; 6],
    /// height, eye_height
    sizes: [Series; 2],
    name: Series,
}

impl EntityTrack {
    pub(crate) fn is_there(&self, at: u32) -> bool {
        let after = self.runs.partition_point(|run| run.0 <= at);
        after > 0 && at < self.runs[after - 1].1
    }

    /// When it was there between these two offsets: from the first up to, but not including, the second.
    pub(crate) fn runs_in(&self, first: u32, end: u32) -> impl Iterator<Item = (u32, u32)> {
        let clipped = self.runs.iter().map(move |&(from, to)| (from.max(first), to.min(end)));
        clipped.filter(|(from, to)| from < to)
    }

    /// The feet at offsets that only go forward.
    pub(crate) fn walk(&self) -> impl FnMut(u32) -> Option<[f64; 3]> {
        let mut next = [0usize; 3];
        move |at| {
            let mut feet = [0.0; 3];
            for ((series, next), feet) in self.moves.iter().zip(&mut next).zip(&mut feet) {
                while series.at.get(*next).is_some_and(|changed| *changed <= at) {
                    *next += 1;
                }
                *feet = *series.values.get(next.checked_sub(1)?)? as f64 / PLACE_STEPS;
            }
            Some(feet)
        }
    }

    fn write(&self, out: &mut Vec<u8>) {
        put_number(out, self.runs.len() as u64);
        let mut last = 0;
        for &(from, to) in &self.runs {
            put_number(out, u64::from(from - last));
            put_number(out, u64::from(to - from));
            last = to;
        }
        self.moves.iter().for_each(|series| series.write(out, Step::Difference));
        self.sizes.iter().for_each(|series| series.write(out, Step::Bits));
        self.name.write(out, Step::Difference);
    }

    fn read(entity: u32, bytes: &[u8], ticks: u32, room: &mut Room) -> Option<Self> {
        room.take_all::<Self>(1)?;
        let mut from = Reader::new(bytes);
        let mut track = Self { entity, ..Self::default() };
        let mut last = 0u32;
        let runs = from.count().filter(|&count| count <= ticks as usize)?;
        room.take_all::<(u32, u32)>(runs)?;
        for _ in 0..runs {
            let start = last.checked_add(u32::try_from(from.number()?).ok()?)?;
            last = start.checked_add(u32::try_from(from.number()?).ok()?)?;
            (start < last && last <= ticks).then(|| track.runs.push((start, last)))?;
        }
        for series in &mut track.moves {
            *series = Series::read(&mut from, Step::Difference, ticks, room)?;
        }
        for series in &mut track.sizes {
            *series = Series::read(&mut from, Step::Bits, ticks, room)?;
        }
        track.name = Series::read(&mut from, Step::Difference, ticks, room)?;
        Some(track)
    }

    /// The feet, if it is there.
    pub(crate) fn feet(&self, at: u32) -> Option<[f64; 3]> {
        let step = |index: usize| self.moves[index].get(at).map(|value| value as f64 / PLACE_STEPS);
        self.is_there(at).then(|| Some([step(0)?, step(1)?, step(2)?])).flatten()
    }

    /// What [`Self::snapshot`] takes in memory.
    fn size_at(&self, at: u32, names: &Names) -> usize {
        let entity = names.entities.get(self.entity as usize).and_then(Option::as_ref);
        let Some(entity) = entity.filter(|_| self.is_there(at)) else { return 0 };
        let name = names.text(self.name.get(at).unwrap_or_default() as u32);
        size_of::<EntitySnapshot>() + names.text(entity.entity_type).len() + name.len()
    }

    /// The entity at this offset, or `None` if it is not there.
    pub(crate) fn snapshot(&self, at: u32, names: &Names) -> Option<EntitySnapshot> {
        if !self.is_there(at) {
            return None;
        }
        let entity = names.entities.get(self.entity as usize)?.as_ref()?;
        let step = |index: usize, steps: f64| self.moves[index].get(at).map(|value| value as f64 / steps);
        Some(EntitySnapshot {
            uuid: entity.uuid,
            kind: entity.kind,
            entity_type: names.text(entity.entity_type).to_owned(),
            name: names.text(self.name.get(at)? as u32).to_owned(),
            pos: [step(0, PLACE_STEPS)?, step(1, PLACE_STEPS)?, step(2, PLACE_STEPS)?],
            yaw: step(3, ANGLE_STEPS)?,
            pitch: step(4, ANGLE_STEPS)?,
            head_yaw: step(5, ANGLE_STEPS)?,
            height: self.sizes[0].exact(at)?,
            eye_height: self.sizes[1].exact(at)?,
        })
    }
}

/// The content of one block.
#[derive(Debug, Default)]
pub(crate) struct SummaryBlock {
    pub first_tick: u64,
    pub ticks: u32,
    /// About what it takes in memory, once it was read.
    pub size: usize,
    recorder: Series,
    /// x, y, z, yaw, pitch, exact
    eyes: [Series; 5],
    dimension: Series,
    time_of_day: Series,
    weather: Series,
    pub entities: Vec<EntityTrack>,
    /// Offset, place, block name.
    changes: Vec<(u32, [i32; 3], u32)>,
}

/// One tick as it comes in.
pub(crate) type Tick = (TickSummary, Vec<BlockChange>);

impl SummaryBlock {
    /// Turns ticks into a block. `ticks` holds one entry for each tick from `first_tick` on.
    pub(crate) fn build<'a>(
        first_tick: u64,
        ticks: impl Iterator<Item = (&'a TickSummary, &'a [BlockChange])>,
        names: &mut Names,
    ) -> Self {
        let mut block = Self { first_tick, ..Self::default() };
        let mut places: HashMap<u32, usize> = HashMap::new();
        for (tick, changes) in ticks {
            let at = block.ticks;
            block.ticks += 1;
            block.recorder.push(at, names.id_of(&tick.recorder.uuid.to_string()));
            let [x, y, z] = tick.recorder.eye_pos;
            for (series, value) in
                block.eyes.iter_mut().zip([x, y, z, tick.recorder.yaw, tick.recorder.pitch])
            {
                series.push(at, exact(value));
            }
            block.dimension.push(at, names.id_of(&tick.world.dimension));
            block.time_of_day.push(at, i64::from(tick.world.time_of_day));
            block.weather.push(at, tick.world.weather as i64);
            for entity in &tick.entities {
                let id = names.entity(entity);
                let index = *places.entry(id).or_insert_with(|| {
                    block.entities.push(EntityTrack { entity: id, ..EntityTrack::default() });
                    block.entities.len() - 1
                });
                let track = &mut block.entities[index];
                match track.runs.last_mut() {
                    // The same entity twice in one tick: the first one counts.
                    Some((_, to)) if *to > at => continue,
                    Some((_, to)) if *to == at => *to = at + 1,
                    _ => track.runs.push((at, at + 1)),
                }
                let place = entity.pos.map(|value| (value * PLACE_STEPS).round() as i64);
                let angles = [entity.yaw, entity.pitch, entity.head_yaw]
                    .map(|value| (value * ANGLE_STEPS).round() as i64);
                for (series, value) in track.moves.iter_mut().zip(place.into_iter().chain(angles)) {
                    series.push(at, value);
                }
                track.sizes[0].push(at, exact(entity.height));
                track.sizes[1].push(at, exact(entity.eye_height));
                track.name.push(at, names.id_of(&entity.name));
            }
            block.changes.extend(changes.iter().map(|c| (at, c.pos, names.id_of(&c.block) as u32)));
        }
        block.entities.sort_unstable_by_key(|track| track.entity);
        block
    }

    /// The bytes of the block, together with the names that are new since `from`.
    pub(crate) fn write(&self, names: &Names, from: NameCount) -> Vec<u8> {
        let mut out = Vec::new();
        names.write(from, &mut out);
        self.recorder.write(&mut out, Step::Difference);
        self.eyes.iter().for_each(|series| series.write(&mut out, Step::Bits));
        for series in [&self.dimension, &self.time_of_day, &self.weather] {
            series.write(&mut out, Step::Difference);
        }
        put_number(&mut out, self.entities.len() as u64);
        let mut bytes = Vec::new();
        for track in &self.entities {
            bytes.clear();
            track.write(&mut bytes);
            put_number(&mut out, u64::from(track.entity));
            put_bytes(&mut out, &bytes);
        }
        put_number(&mut out, self.changes.len() as u64);
        let mut before = (0, [0; 3]);
        for &(at, pos, block) in &self.changes {
            put_number(&mut out, u64::from(at - before.0));
            for (value, before) in pos.iter().zip(before.1) {
                put_number(&mut out, fold(i64::from(*value) - i64::from(before)));
            }
            put_number(&mut out, u64::from(block));
            before = (at, pos);
        }
        out
    }

    /// Reads a block. New names go into `names`, or nowhere. With `only`, all other entities are skipped. `None` if no
    /// recording has such a block, also if it takes more than [`BLOCK_ROOM`].
    pub(crate) fn read(
        content: &[u8],
        first_tick: u64,
        ticks: u32,
        names: Option<&mut Names>,
        only: Option<&HashSet<u32>>,
    ) -> Option<Self> {
        let (mut from, mut room) = (Reader::new(content), Room::new(BLOCK_ROOM));
        Names::read(names, &mut from)?;
        let mut block = Self { first_tick, ticks, ..Self::default() };
        block.recorder = Series::read(&mut from, Step::Difference, ticks, &mut room)?;
        for series in &mut block.eyes {
            *series = Series::read(&mut from, Step::Bits, ticks, &mut room)?;
        }
        for series in [&mut block.dimension, &mut block.time_of_day, &mut block.weather] {
            *series = Series::read(&mut from, Step::Difference, ticks, &mut room)?;
        }
        for _ in 0..from.count()? {
            let entity = u32::try_from(from.number()?).ok()?;
            let bytes = from.bytes()?;
            if only.is_none_or(|only| only.contains(&entity)) {
                block.entities.push(EntityTrack::read(entity, bytes, ticks, &mut room)?);
            }
        }
        let mut before = (0u32, [0i32; 3]);
        let changes = from.count()?;
        room.take_all::<(u32, [i32; 3], u32)>(changes)?;
        block.changes.reserve_exact(changes);
        for _ in 0..changes {
            before.0 = before.0.checked_add(u32::try_from(from.number()?).ok()?).filter(|at| *at < ticks)?;
            for value in &mut before.1 {
                *value = i32::try_from(i64::from(*value).checked_add(unfold(from.number()?))?).ok()?;
            }
            block.changes.push((before.0, before.1, u32::try_from(from.number()?).ok()?));
        }
        block.size = BLOCK_ROOM - room.left();
        from.is_empty().then_some(block)
    }

    pub(crate) fn recorder(&self, at: u32, names: &Names) -> Option<Recorder> {
        let [x, y, z, yaw, pitch] = &self.eyes;
        Some(Recorder {
            uuid: names.text(self.recorder.get(at)? as u32).parse().unwrap_or_default(),
            eye_pos: [x.exact(at)?, y.exact(at)?, z.exact(at)?],
            yaw: yaw.exact(at)?,
            pitch: pitch.exact(at)?,
        })
    }

    pub(crate) fn time_of_day(&self, at: u32) -> Option<u32> {
        u32::try_from(self.time_of_day.get(at)?).ok()
    }

    /// Where the recorder's eyes were, and the number of the dimension.
    pub(crate) fn whereabouts(&self, at: u32) -> Option<([f64; 3], u32)> {
        let [x, y, z, ..] = &self.eyes;
        let dimension = u32::try_from(self.dimension.get(at)?).ok()?;
        Some(([x.exact(at)?, y.exact(at)?, z.exact(at)?], dimension))
    }

    /// Everything at one tick of this block. `None` if it is damaged, or takes more than [`ANSWER_ROOM`]: thousands of
    /// entities with one long name are few bytes in a file.
    pub(crate) fn snapshot(&self, at: u32, names: &Names) -> Option<TickSummary> {
        let mut room = Room::new(ANSWER_ROOM);
        self.entities.iter().try_for_each(|track| room.take(track.size_at(at, names)))?;
        Some(TickSummary {
            tick: self.first_tick + u64::from(at),
            recorder: self.recorder(at, names)?,
            world: WorldSummary {
                dimension: names.text(self.dimension.get(at)? as u32).to_owned(),
                time_of_day: self.time_of_day(at)?,
                weather: *Weather::ALL.get(usize::try_from(self.weather.get(at)?).ok()?)?,
            },
            entities: self.entities.iter().filter_map(|track| track.snapshot(at, names)).collect(),
        })
    }

    /// The changes as offset, place and the number of the block.
    pub(crate) fn raw_changes(&self) -> &[(u32, [i32; 3], u32)] {
        &self.changes
    }

    /// The changes with their tick, place, and the name of the block.
    pub(crate) fn changes<'a>(
        &'a self,
        names: &'a Names,
    ) -> impl Iterator<Item = (u64, [i32; 3], &'a str)> + 'a {
        let changes = self.changes.iter();
        changes.map(move |&(at, pos, block)| (self.first_tick + u64::from(at), pos, names.text(block)))
    }
}

/// The exact bits. The game never means "not a number", and JSON could not carry it.
fn exact(value: f64) -> i64 {
    if value.is_finite() { value.to_bits() as i64 } else { 0 }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
struct Entity {
    uuid: Uuid,
    kind: EntityKind,
    entity_type: u32,
}

/// One stay of an entity.
#[derive(Debug, Clone, Copy, PartialEq)]
struct Stay {
    entity: u32,
    name: u32,
    from: u64,
    /// The first tick without it.
    to: u64,
}

/// How many names there are.
#[derive(Debug, Clone, Copy, Default)]
pub(crate) struct NameCount {
    texts: usize,
    entities: usize,
}

/// Everything a recording names, each meant by its number, and who was there when.
///
/// A name is written in the block where it is new and once more in the next one. So one damaged block costs no
/// name. If more are damaged, there can be holes: numbers whose name nobody knows any more.
#[derive(Debug, Clone, Default)]
pub(crate) struct Names {
    texts: Vec<Option<String>>,
    text_ids: HashMap<String, u32>,
    entities: Vec<Option<Entity>>,
    entity_ids: HashMap<Entity, u32>,
    by_uuid: HashMap<Uuid, Vec<u32>>,
    stays: Vec<Stay>,
    /// Where the stays of each entity are in `stays`.
    stays_of: HashMap<u32, Vec<usize>>,
    /// The end of the last block that was noted.
    end: u64,
    /// About what all of this takes in memory.
    size: usize,
}

impl Names {
    pub(crate) fn count(&self) -> NameCount {
        NameCount { texts: self.texts.len(), entities: self.entities.len() }
    }

    /// Whether a summary should get no more of them, because its next blocks could not be read.
    pub(crate) fn are_enough(&self) -> bool {
        self.texts.len().max(self.entities.len()) >= ENOUGH_NAMES || self.size >= room::ENOUGH_NAMES
    }

    /// `None` once there is more than any recording has.
    fn fits(&self) -> Option<()> {
        (self.size <= NAMES_ROOM).then_some(())
    }

    /// Whether there are no holes.
    pub(crate) fn is_whole(&self) -> bool {
        self.texts.iter().all(Option::is_some) && self.entities.iter().all(Option::is_some)
    }

    /// The text with this number, or nothing if it is lost.
    pub(crate) fn text(&self, id: u32) -> &str {
        self.texts.get(id as usize).and_then(Option::as_deref).unwrap_or_default()
    }

    fn id_of(&mut self, text: &str) -> i64 {
        let mut end = text.len().min(MOST_NAME);
        while !text.is_char_boundary(end) {
            end -= 1;
        }
        let text = &text[..end];
        i64::from(match self.text_ids.get(text) {
            Some(&id) => id,
            None => self.add_text(self.texts.len(), text),
        })
    }

    /// Adds a text under its number. Numbers in between become holes, and holes are filled.
    fn add_text(&mut self, place: usize, text: &str) -> u32 {
        if self.texts.len() <= place {
            self.texts.resize(place + 1, None);
        }
        if self.texts[place].is_none() {
            self.texts[place] = Some(text.to_owned());
            self.text_ids.insert(text.to_owned(), place as u32);
            self.size += NAME_SIZE + 2 * text.len();
        }
        place as u32
    }

    fn entity(&mut self, of: &EntitySnapshot) -> u32 {
        let entity_type = self.id_of(&of.entity_type) as u32;
        let entity = Entity { uuid: of.uuid, kind: of.kind, entity_type };
        match self.entity_ids.get(&entity) {
            Some(&id) => id,
            None => self.add_entity(self.entities.len(), entity),
        }
    }

    fn add_entity(&mut self, place: usize, entity: Entity) -> u32 {
        let id = place as u32;
        if self.entities.len() <= place {
            self.entities.resize(place + 1, None);
        }
        if self.entities[place].is_none() {
            self.entities[place] = Some(entity);
            self.entity_ids.insert(entity, id);
            self.by_uuid.entry(entity.uuid).or_default().push(id);
            self.size += ENTITY_SIZE;
        }
        id
    }

    /// The entity with this number, or nothing if its name is lost.
    pub(crate) fn uuid(&self, number: u32) -> Option<Uuid> {
        self.entities.get(number as usize)?.as_ref().map(|entity| entity.uuid)
    }

    /// The numbers of the entity with this uuid. More than one only if it changed its type.
    pub(crate) fn numbers(&self, uuid: Uuid) -> &[u32] {
        self.by_uuid.get(&uuid).map_or(&[], Vec::as_slice)
    }

    fn write(&self, from: NameCount, out: &mut Vec<u8>) {
        put_number(out, from.texts as u64);
        put_number(out, (self.texts.len() - from.texts) as u64);
        let texts = self.texts[from.texts..].iter();
        texts.for_each(|text| put_bytes(out, text.as_deref().unwrap_or_default().as_bytes()));
        put_number(out, from.entities as u64);
        put_number(out, (self.entities.len() - from.entities) as u64);
        for entity in self.entities[from.entities..].iter().flatten() {
            out.extend_from_slice(entity.uuid.as_bytes());
            out.push(entity.kind as u8);
            put_number(out, u64::from(entity.entity_type));
        }
    }

    /// Makes a list so long that the thing with this number comes next. Those in between are holes for now.
    fn leave<T: Clone>(list: &mut Vec<Option<T>>, size: &mut usize, first: usize) -> Option<()> {
        let holes = first.saturating_sub(list.len());
        *size += holes * size_of::<Option<T>>();
        (*size <= NAMES_ROOM).then(|| list.resize(list.len() + holes, None))
    }

    /// Reads names into `names`, or only goes over them. Those already known are passed over.
    fn read(mut names: Option<&mut Self>, from: &mut Reader) -> Option<()> {
        let place = |number: u64| (number < MOST_NAMES).then_some(number as usize);
        let first = place(from.number()?)?;
        if let Some(names) = &mut names {
            Self::leave(&mut names.texts, &mut names.size, first)?;
        }
        for id in (first..).take(from.count()?) {
            let text = from.bytes().filter(|text| text.len() <= MOST_NAME)?;
            let text = std::str::from_utf8(text).ok()?;
            if let Some(names) = &mut names {
                names.add_text(id, text);
                names.fits()?;
            }
        }
        let first = place(from.number()?)?;
        if let Some(names) = &mut names {
            Self::leave(&mut names.entities, &mut names.size, first)?;
        }
        for id in (first..).take(from.count()?) {
            let uuid = Uuid::from_slice(from.take(16)?).ok()?;
            let kind = *EntityKind::ALL.get(usize::from(from.u8()?))?;
            let entity_type = u32::try_from(from.number()?).ok()?;
            if let Some(names) = &mut names {
                names.add_entity(id, Entity { uuid, kind, entity_type });
                names.fits()?;
            }
        }
        Some(())
    }

    fn add_stay(&mut self, stay: Stay) {
        self.stays_of.entry(stay.entity).or_default().push(self.stays.len());
        self.stays.push(stay);
        self.size += STAY_SIZE;
    }

    /// Notes who was there in a block. Call it once for each block, in order. If ticks are missing in between,
    /// those who were there before and after count as having stayed. False if there were more than any recording has.
    pub(crate) fn note_stays(&mut self, block: &SummaryBlock) -> bool {
        let end = std::mem::replace(&mut self.end, block.first_tick + u64::from(block.ticks));
        for track in &block.entities {
            for &(from, to) in &track.runs {
                let name = track.name.get(to.saturating_sub(1)).unwrap_or_default() as u32;
                let (from, to) = (block.first_tick + u64::from(from), block.first_tick + u64::from(to));
                let latest = self.stays_of.get(&track.entity).and_then(|stays| stays.last());
                match latest.and_then(|&index| self.stays.get_mut(index)) {
                    Some(stay) if stay.to == from || (stay.to == end && from == block.first_tick) => {
                        (stay.to, stay.name) = (to, name);
                    }
                    _ => self.add_stay(Stay { entity: track.entity, name, from, to }),
                }
            }
            if self.fits().is_none() {
                return false;
            }
        }
        true
    }

    /// Stays that touch the ticks from `from` to `to`, both included, of one entity or of all, in the order they
    /// began. `end` is the length of the recording. `None` if they take more than [`ANSWER_ROOM`].
    pub(crate) fn spans(&self, of: Option<Uuid>, from: u64, to: u64, end: u64) -> Option<Vec<EntitySpan>> {
        let touches = |stay: &&Stay| stay.from <= to && stay.to > from;
        let mut stays: Vec<&Stay> = match of {
            None => self.stays.iter().filter(touches).collect(),
            Some(uuid) => {
                let places =
                    self.numbers(uuid).iter().filter_map(|number| self.stays_of.get(number)).flatten();
                places.filter_map(|&place| self.stays.get(place)).filter(touches).collect()
            }
        };
        stays.sort_by_key(|stay| stay.from);
        let (mut spans, mut room) = (Vec::new(), Room::new(ANSWER_ROOM));
        for stay in stays {
            let Some(entity) = self.entities.get(stay.entity as usize).and_then(Option::as_ref) else {
                continue;
            };
            let [entity_type, name] = [entity.entity_type, stay.name].map(|id| self.text(id));
            room.take(size_of::<EntitySpan>() + entity_type.len() + name.len())?;
            spans.push(EntitySpan {
                uuid: entity.uuid,
                kind: entity.kind,
                entity_type: entity_type.to_owned(),
                name: name.to_owned(),
                appeared_tick: stay.from,
                vanished_tick: (stay.to < end).then_some(stay.to),
            });
        }
        Some(spans)
    }

    /// Everything, for the index of a finished file.
    pub(crate) fn write_all(&self) -> Vec<u8> {
        let mut out = Vec::new();
        self.write(NameCount::default(), &mut out);
        put_number(&mut out, self.stays.len() as u64);
        for stay in &self.stays {
            for number in [u64::from(stay.entity), u64::from(stay.name), stay.from, stay.to - stay.from] {
                put_number(&mut out, number);
            }
        }
        out
    }

    pub(crate) fn read_all(bytes: &[u8]) -> Option<Self> {
        let mut from = Reader::new(bytes);
        let mut names = Self::default();
        Self::read(Some(&mut names), &mut from)?;
        for _ in 0..from.count()? {
            let entity = u32::try_from(from.number()?).ok()?;
            let name = u32::try_from(from.number()?).ok()?;
            let start = from.number()?;
            let to = start.checked_add(from.number()?)?;
            names.add_stay(Stay { entity, name, from: start, to });
            names.fits()?;
        }
        Some(names)
    }
}
