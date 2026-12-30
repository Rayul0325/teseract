//! Recordings of Flashback: a zip file with `metadata.json`, the pieces it names (`c0.flashback`, …), and the land in
//! `level_chunk_caches/`.
//!
//! A piece begins with a snapshot, the whole state of the game, and goes on with what happened, tick by tick. Both are lists of
//! actions: a number, a length, and that many bytes. The names of the numbers stand at the beginning of the piece.

use std::collections::BTreeMap;
use std::fs::File;
use std::io::{self, BufReader, BufWriter, Read, Seek, SeekFrom, Write};

use serde::Deserialize;

use crate::Trouble;
use crate::zip::{Zip, broken};

const MAGIC: [u8; 4] = [0xd7, 0x80, 0xe8, 0x84];
/// So many pieces of land are in one file of the cache.
const LAND_IN_ONE: u64 = 10_000;
const LAND: &str = "level_chunk_caches/";
const DESCRIPTION: u64 = 8 << 20;
/// The protocols that a 26.4.1 game reads as they are: 26.4 and 26.4.1.
const PROTOCOLS: [i64; 2] = [778, 779];

/// More than a day.
const MOST_TICKS: u64 = 2_000_000;
const MOST_NAMES: u32 = 256;
const LONGEST_NAME: u32 = 256;
/// The game takes no packet that is larger than 8 MB; a list of all places in a crowded world is far below that.
const LARGEST_ACTION: u32 = 16 << 20;
/// One piece of land. Far below what the game takes.
const LARGEST_LAND: u32 = 8 << 20;
/// All land together may take so many times the size of the file, and always this much. Real ones take six times.
const MOST_LAND: u64 = 100;
const ALWAYS_LAND: u64 = 256 << 20;
/// What one piece of land takes, for [`Flashback::view_bytes`].
const USUAL_LAND: u64 = 44 << 10;
const MOST_MARKERS: usize = 10_000;
/// After so many bytes of land somebody looks whether it may go on, and whether the disk has room.
const LOOK_AFTER: u64 = 16 << 20;

/// What the file says about itself.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct About {
    /// The name the user gave it.
    pub name: Option<String>,
    /// The name of the world or server.
    pub world: Option<String>,
    /// The version of Minecraft, as text.
    pub mc_version: String,
    /// The version of Flashback.
    pub mod_version: Option<String>,
    /// How many ticks it should have. Only for showing how far it is.
    pub ticks: u64,
    /// How many bytes the land takes when it is unpacked.
    pub land_bytes: u64,
    /// The moments that somebody marked, or Flashback itself.
    pub markers: Vec<Mark>,
}

/// A marked moment.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Mark {
    /// The tick.
    pub tick: u64,
    /// What stands there.
    pub label: Option<String>,
    /// `0xrrggbb`
    pub color: Option<u32>,
}

/// One thing of a recording, in the order in which it belongs into the game.
#[derive(Debug, PartialEq, Eq)]
pub enum Item<'a> {
    /// A snapshot begins: what follows until [`Item::Begun`] is a whole new state. `is_first` is false after a cut.
    Begins {
        /// Whether it is the first one of the recording.
        is_first: bool,
    },
    /// The snapshot is complete.
    Begun,
    /// A packet of the configuration phase.
    Configuration(&'a [u8]),
    /// A packet of the game.
    Packet(&'a [u8]),
    /// Anything else that Flashback writes down, by its name.
    Action(&'a str, &'a [u8]),
    /// A tick ends.
    Tick,
}

/// What became of it.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Taken {
    /// So many ticks were given.
    pub ticks: u64,
    /// If the rest of the file is damaged: why it ends early.
    pub damaged: Option<&'static str>,
}

#[derive(Deserialize)]
struct Description {
    name: Option<String>,
    version_string: Option<String>,
    world_name: Option<String>,
    protocol_version: i64,
    #[serde(default)]
    total_ticks: u64,
    #[serde(default, rename = "customNamespacesForRegistries")]
    #[allow(dead_code)]
    foreign: serde_json::Value,
    #[serde(default, rename = "modVersions")]
    mods: BTreeMap<String, serde_json::Value>,
    chunks: serde_json::Map<String, serde_json::Value>,
    #[serde(default)]
    markers: serde_json::Value,
}

/// By their tick. One that makes no sense is no reason to refuse the rest.
fn marks(said: &serde_json::Value) -> Vec<Mark> {
    let mut all: Vec<Mark> = said
        .as_object()
        .into_iter()
        .flatten()
        .take(MOST_MARKERS)
        .filter_map(|(tick, mark)| {
            let label = mark.get("description").and_then(|one| one.as_str()).map(str::to_owned);
            let color = mark.get("colour").and_then(serde_json::Value::as_i64);
            Some(Mark {
                tick: tick.parse().ok()?,
                label: clean(label),
                // Whatever is above the color says how clear it is.
                color: color.map(|color| u32::try_from(color & 0x00ff_ffff).unwrap_or_default()),
            })
        })
        .collect();
    all.sort_by_key(|mark| mark.tick);
    all
}

struct Piece {
    entry: String,
    /// Its snapshot counts although something came before it.
    begins_anew: bool,
}

/// An open recording of Flashback.
pub struct Flashback<T> {
    zip: Zip<T>,
    about: About,
    pieces: Vec<Piece>,
}

/// The number in `c12.flashback`.
fn order(name: &str) -> Option<u32> {
    name.strip_prefix('c')?.strip_suffix(".flashback")?.parse().ok()
}

/// A text of a stranger that people will read.
fn clean(text: Option<String>) -> Option<String> {
    let text: String = text?.chars().filter(|one| !one.is_control()).take(200).collect();
    Some(text.trim().to_owned()).filter(|text| !text.is_empty())
}

impl<T: Read + Seek> Flashback<T> {
    /// Looks at the file: what it is, and whether it can be brought in.
    pub fn open(from: T) -> Result<Self, Trouble> {
        let mut zip = Zip::open(from)?;
        let json = zip.read_small("metadata.json", DESCRIPTION)?.ok_or(Trouble::Stranger)?;
        let said: Description = serde_json::from_slice(&json).map_err(|_| Trouble::Stranger)?;
        let mc_version = clean(said.version_string).unwrap_or_default();
        if !PROTOCOLS.contains(&said.protocol_version) {
            return Err(Trouble::Version(mc_version));
        }
        let mut pieces: Vec<(u32, Piece)> = Vec::new();
        for (name, piece) in &said.chunks {
            let number = order(name).ok_or(Trouble::Damaged("the name of a piece"))?;
            if zip.find(name).is_none() {
                return Err(Trouble::Damaged("a piece is missing"));
            }
            let begins_anew =
                piece.get("forcePlaySnapshot").and_then(serde_json::Value::as_bool).unwrap_or(false);
            pieces.push((number, Piece { entry: name.clone(), begins_anew }));
        }
        if pieces.is_empty() {
            return Err(Trouble::Damaged("it has no pieces"));
        }
        pieces.sort_by_key(|(number, _)| *number);
        if said.total_ticks > MOST_TICKS {
            return Err(Trouble::TooLarge("the number of ticks"));
        }
        let land_bytes: u64 =
            zip.entries.iter().filter(|one| land_number(&one.name).is_some()).map(|one| one.size).sum();
        // It goes to the disk before it is looked at, and a small file must not fill that.
        if land_bytes > zip.size.saturating_mul(MOST_LAND).max(ALWAYS_LAND) {
            return Err(Trouble::TooLarge("the land"));
        }
        let mod_version = said.mods.get("flashback").and_then(|one| one.as_str()).map(str::to_owned);
        Ok(Self {
            about: About {
                name: clean(said.name),
                world: clean(said.world_name),
                mc_version,
                mod_version: clean(mod_version),
                ticks: said.total_ticks,
                land_bytes,
                markers: marks(&said.markers),
            },
            pieces: pieces.into_iter().map(|(_, piece)| piece).collect(),
            zip,
        })
    }

    /// What the file says about itself.
    pub fn about(&self) -> &About {
        &self.about
    }

    /// About how many bytes the land takes that is there when it begins.
    pub fn view_bytes(&mut self, wanted: impl Fn() -> bool) -> Result<u64, Trouble> {
        let Some(entry) = self.pieces.first().and_then(|piece| self.zip.find(&piece.entry)).cloned() else {
            return Ok(0);
        };
        let from = Counted { from: BufReader::with_capacity(1 << 16, self.zip.read(&entry)?), at: 0 };
        let mut count = 0;
        // Only the snapshot is asked for: whoever wants no more after it is not interrupted.
        let result = walk_piece(from, Some(true), &wanted, &mut 0, &mut |thing| match thing {
            Thing::Item(Item::Begun) => Err(Trouble::Stopped),
            Thing::Land(_) => {
                count += 1;
                Ok(())
            }
            Thing::Item(_) => Ok(()),
        });
        match result {
            Ok(()) | Err(Trouble::Stopped | Trouble::Damaged(_)) => Ok(count * USUAL_LAND),
            Err(trouble) => Err(trouble),
        }
    }

    /// Gives everything in order. `land` is an empty file for the unpacked land, at most [`About::land_bytes`] long. `to` gives
    /// false when it wants no more; `wanted` is asked again and again while there is nothing to give. A file that breaks off keeps
    /// what came before.
    pub fn read(
        mut self,
        land: File,
        wanted: impl Fn() -> bool,
        mut to: impl FnMut(Item<'_>) -> bool,
    ) -> Result<Taken, Trouble> {
        let mut land = Land::unpack(&mut self.zip, land, &wanted)?;
        let mut give = |item: Item<'_>| if to(item) { Ok(()) } else { Err(Trouble::Stopped) };
        let mut taken = Taken::default();
        for (index, piece) in self.pieces.iter().enumerate() {
            let wants = index == 0 || piece.begins_anew;
            let entry = self.zip.find(&piece.entry).cloned().ok_or(Trouble::Damaged("a piece is missing"))?;
            let reader = Counted { from: BufReader::with_capacity(1 << 16, self.zip.read(&entry)?), at: 0 };
            let mut place = |thing: Thing<'_>| match thing {
                Thing::Item(item) => give(item),
                Thing::Land(number) => give(Item::Packet(land.get(number)?)),
            };
            match walk_piece(reader, wants.then_some(index == 0), &wanted, &mut taken.ticks, &mut place) {
                Ok(()) => {}
                // Something was given already, and that is worth keeping.
                Err(Trouble::Damaged(what)) if taken.ticks > 0 => {
                    taken.damaged = Some(what);
                    break;
                }
                Err(trouble) => return Err(trouble),
            }
        }
        if taken.ticks == 0 {
            return Err(Trouble::Damaged("nothing happens in it"));
        }
        Ok(taken)
    }
}

/// A reader that knows how far it is.
struct Counted<R> {
    from: R,
    at: u64,
}

impl<R: Read> Counted<R> {
    /// False at the end, if nothing was read.
    fn fill(&mut self, to: &mut [u8]) -> Result<bool, Trouble> {
        let mut done = 0;
        while let Some(rest) = to.get_mut(done..).filter(|rest| !rest.is_empty()) {
            match self.from.read(rest) {
                Ok(0) if done == 0 => return Ok(false),
                Ok(0) => return Err(Trouble::Damaged("it ends in the middle")),
                Ok(count) => done += count,
                Err(error) if error.kind() == io::ErrorKind::Interrupted => {}
                Err(error) => return Err(broken(error)),
            }
        }
        self.at += done as u64;
        Ok(true)
    }

    fn all<const N: usize>(&mut self) -> Result<[u8; N], Trouble> {
        let mut bytes = [0; N];
        if self.fill(&mut bytes)? { Ok(bytes) } else { Err(Trouble::Damaged("it ends in the middle")) }
    }

    /// A length in four bytes, the first one highest.
    fn length(&mut self, most: u32, what: &'static str) -> Result<u32, Trouble> {
        let length = u32::from_be_bytes(self.all()?);
        if length > most { Err(Trouble::Damaged(what)) } else { Ok(length) }
    }

    fn small(&mut self) -> Result<Option<u32>, Trouble> {
        let mut value = 0;
        for turn in 0..5 {
            let mut byte = [0];
            if !self.fill(&mut byte)? {
                return if turn == 0 { Ok(None) } else { Err(Trouble::Damaged("it ends in the middle")) };
            }
            value |= u32::from(byte[0] & 0x7f) << (7 * turn);
            if byte[0] < 0x80 {
                return Ok(Some(value));
            }
        }
        Err(Trouble::Damaged("a number"))
    }

    fn bytes(&mut self, count: u32, to: &mut Vec<u8>) -> Result<(), Trouble> {
        to.clear();
        to.resize(count as usize, 0);
        if count == 0 || self.fill(to)? { Ok(()) } else { Err(Trouble::Damaged("it ends in the middle")) }
    }
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Kind {
    Tick,
    Packet,
    Configuration,
    Land,
    Other,
}

/// What stands in a piece. The land is only a number there.
enum Thing<'a> {
    Item(Item<'a>),
    Land(u32),
}

/// `snapshot`: whether it counts, and then whether it is the first one of the recording.
fn walk_piece<R: Read>(
    mut from: Counted<R>,
    snapshot: Option<bool>,
    wanted: &impl Fn() -> bool,
    ticks: &mut u64,
    to: &mut impl FnMut(Thing<'_>) -> Result<(), Trouble>,
) -> Result<(), Trouble> {
    if from.all::<4>()? != MAGIC {
        return Err(Trouble::Damaged("a piece begins wrongly"));
    }
    let count = from
        .small()?
        .filter(|count| *count <= MOST_NAMES)
        .ok_or(Trouble::Damaged("the names of the actions"))?;
    let mut bytes = Vec::new();
    let mut names = Vec::new();
    for _ in 0..count {
        let length = from.small()?.filter(|length| *length <= LONGEST_NAME);
        from.bytes(length.ok_or(Trouble::Damaged("the names of the actions"))?, &mut bytes)?;
        let name = std::str::from_utf8(&bytes).map_err(|_| Trouble::Damaged("the names of the actions"))?;
        let kind = match name {
            "flashback:action/next_tick" => Kind::Tick,
            "flashback:action/game_packet" => Kind::Packet,
            "flashback:action/configuration_packet" => Kind::Configuration,
            "flashback:action/level_chunk_cached" => Kind::Land,
            _ => Kind::Other,
        };
        names.push((name.to_owned(), kind));
    }
    let length = from.length(i32::MAX as u32, "the length of a snapshot")?;
    let end = from.at + u64::from(length);
    let mut in_snapshot = true;
    let mut passed = 0_u32;
    // After a pause the snapshot is empty, and the whole new state stands before the first tick instead.
    let mut anew = false;
    let snapshot = snapshot.filter(|_| length > 0);
    if let Some(is_first) = snapshot {
        to(Thing::Item(Item::Begins { is_first }))?;
    }
    loop {
        if in_snapshot && from.at >= end {
            if from.at > end {
                return Err(Trouble::Damaged("a snapshot is longer than it says"));
            }
            in_snapshot = false;
            if snapshot.is_some() {
                to(Thing::Item(Item::Begun))?;
            }
        }
        let Some(number) = from.small()? else { break };
        let (name, kind) = names.get(number as usize).ok_or(Trouble::Damaged("an unknown action"))?;
        let length = from.length(LARGEST_ACTION, "the length of an action")?;
        from.bytes(length, &mut bytes)?;
        passed = passed.wrapping_add(1);
        if passed.is_multiple_of(1000) && !wanted() {
            return Err(Trouble::Stopped);
        }
        if in_snapshot && snapshot.is_none() {
            continue;
        }
        match kind {
            Kind::Tick if in_snapshot => return Err(Trouble::Damaged("a tick in a snapshot")),
            Kind::Tick => {
                if *ticks >= MOST_TICKS {
                    return Err(Trouble::TooLarge("the number of ticks"));
                }
                if std::mem::take(&mut anew) {
                    to(Thing::Item(Item::Begun))?;
                }
                *ticks += 1;
                to(Thing::Item(Item::Tick))?;
            }
            Kind::Packet => to(Thing::Item(Item::Packet(&bytes)))?,
            Kind::Configuration => {
                // The game is only configured when it begins anew.
                if !in_snapshot && !std::mem::replace(&mut anew, true) {
                    to(Thing::Item(Item::Begins { is_first: *ticks == 0 }))?;
                }
                to(Thing::Item(Item::Configuration(&bytes)))?;
            }
            Kind::Land => {
                let mut number = Counted { from: bytes.as_slice(), at: 0 };
                let index = number.small()?.ok_or(Trouble::Damaged("the number of a piece of land"))?;
                to(Thing::Land(index))?;
            }
            Kind::Other => to(Thing::Item(Item::Action(name, &bytes)))?,
        }
    }
    if in_snapshot { Err(Trouble::Damaged("it ends in the middle")) } else { Ok(()) }
}

/// The number in `level_chunk_caches/3`.
fn land_number(name: &str) -> Option<u32> {
    name.strip_prefix(LAND)?.parse().ok()
}

/// The land is named by numbers from anywhere in the recording, and all of it together may be larger than the memory.
struct Land {
    file: File,
    /// By number: where it begins, and how long it is.
    places: BTreeMap<u32, (u64, u32)>,
    bytes: Vec<u8>,
}

impl Land {
    fn unpack<T: Read + Seek>(
        zip: &mut Zip<T>,
        file: File,
        wanted: &impl Fn() -> bool,
    ) -> Result<Self, Trouble> {
        let mut places = BTreeMap::new();
        let mut out = BufWriter::with_capacity(1 << 20, file);
        let (mut at, mut looked) = (0, 0);
        let mut bytes = Vec::new();
        let entries: Vec<_> =
            zip.entries.iter().filter_map(|one| Some((land_number(&one.name)?, one.clone()))).collect();
        for (number, entry) in entries {
            let first = u64::from(number) * LAND_IN_ONE;
            let mut from = Counted { from: BufReader::with_capacity(1 << 16, zip.read(&entry)?), at: 0 };
            for index in first.. {
                if index % 100 == 0 || at - looked >= LOOK_AFTER {
                    looked = at;
                    if !wanted() {
                        return Err(Trouble::Stopped);
                    }
                }
                let mut length = [0; 4];
                // What a damaged end takes away is missed only where it is asked for.
                if !matches!(from.fill(&mut length), Ok(true)) {
                    break;
                }
                let length = u32::from_be_bytes(length);
                if length > LARGEST_LAND
                    || index >= first + LAND_IN_ONE
                    || from.bytes(length, &mut bytes).is_err()
                {
                    break;
                }
                out.write_all(&bytes)?;
                places.insert(
                    u32::try_from(index).map_err(|_| Trouble::Damaged("the number of a piece of land"))?,
                    (at, length),
                );
                at += u64::from(length);
            }
        }
        let file = out.into_inner().map_err(io::IntoInnerError::into_error)?;
        Ok(Self { file, places, bytes })
    }

    fn get(&mut self, number: u32) -> Result<&[u8], Trouble> {
        let (at, length) = *self.places.get(&number).ok_or(Trouble::Damaged("a piece of land is missing"))?;
        self.file.seek(SeekFrom::Start(at))?;
        self.bytes.resize(length as usize, 0);
        self.file.read_exact(&mut self.bytes)?;
        Ok(&self.bytes)
    }
}
