//! A Teseract folder that goes away after the test, and a made-up world whose every tick is known.
#![allow(dead_code, clippy::unwrap_used, clippy::panic)]

use std::path::{Path, PathBuf};

use tempfile::TempDir;
use teseract_core::*;
use teseract_store::*;

/// A folder for one test.
pub struct Space {
    dir: TempDir,
}

impl Space {
    pub fn new() -> Self {
        Self { dir: tempfile::tempdir().unwrap() }
    }

    pub fn folder(&self) -> DataFolder {
        DataFolder::at(self.dir.path().join("Teseract"))
    }

    /// A place outside of the Teseract folder, like another disk.
    pub fn outside(&self, name: &str) -> PathBuf {
        self.dir.path().join(name)
    }

    /// Starts a core. The one before must be gone.
    pub fn open(&self) -> Store {
        self.try_open().unwrap()
    }

    pub fn try_open(&self) -> Result<Store, Error> {
        Store::open(self.folder().lock().unwrap().unwrap())
    }
}

pub fn new_recording(name: &str) -> NewRecording {
    NewRecording {
        id: RecordingId::random(),
        name: name.into(),
        created_at: Timestamp::now(),
        mc_version: "26.4.1".into(),
        adapter: "fabric-26.4".into(),
        adapter_version: "0.1.0".into(),
        world_kind: WorldKind::Singleplayer,
        server_address: None,
    }
}

pub const RECORDER: Uuid = Uuid::from_u128(0xfeed);

pub fn uuid(number: u64) -> Uuid {
    // Spread out like real ones.
    Uuid::from_u128(u128::from(number.wrapping_mul(0x9e37_79b9_7f4a_7c15)) << 64 | u128::from(number))
}

/// When entity `number` is there: each goes and comes back at its own times, number 0 always stays.
pub fn is_there(number: u64, tick: u64) -> bool {
    number == 0 || (tick + number * 7) % (40 + number * 13) >= 9 + number
}

/// All values can be written exactly in the steps the summary keeps.
pub fn entity(number: u64, tick: u64) -> EntitySnapshot {
    let t = tick as f64;
    let n = number as f64;
    let walk = if number.is_multiple_of(3) { 0.0 } else { t * 0.125 };
    EntitySnapshot {
        uuid: uuid(number),
        kind: EntityKind::ALL[(number % 3) as usize],
        entity_type: ["minecraft:player", "minecraft:zombie", "minecraft:item"][(number % 3) as usize].into(),
        name: if number == 1 && tick >= 50 { "이름표".into() } else { format!("#{number}") },
        pos: [n * 4.0 + walk, 64.0 + (tick % 8) as f64 / 4096.0, -n],
        yaw: t * 3.5 + n,
        pitch: -12.25,
        head_yaw: t * 3.5 - n,
        height: 1.8,
        eye_height: if tick % 20 < 10 { 1.62 } else { 1.27 },
    }
}

pub fn tick(tick: u64, entities: u64) -> TickSummary {
    TickSummary {
        tick,
        recorder: Recorder {
            uuid: RECORDER,
            eye_pos: [tick as f64 / 3.0, 70.0 + (tick as f64).sin(), -0.1],
            yaw: f64::from(tick as f32 * 1.1),
            pitch: 0.3,
        },
        world: WorldSummary {
            dimension: if tick < 60 { "minecraft:overworld" } else { "minecraft:the_nether" }.into(),
            time_of_day: ((tick + 23_950) % 24_000) as u32,
            weather: Weather::ALL[(tick / 30 % 3) as usize],
        },
        entities: (0..entities).filter(|&n| is_there(n, tick)).map(|n| entity(n, tick)).collect(),
    }
}

pub fn changes(tick: u64) -> Vec<BlockChange> {
    if !tick.is_multiple_of(11) {
        return Vec::new();
    }
    let change = |n: i32| BlockChange {
        tick,
        pos: [n, 64 - n, i32::MIN + tick as i32],
        block: format!("minecraft:block_{n}"),
    };
    (0..3).map(change).collect()
}

/// Bytes that look random but are always the same.
pub fn noise(seed: u64, length: usize) -> Vec<u8> {
    let mut state = seed.wrapping_mul(0x9e37_79b9_7f4a_7c15) | 1;
    let next = || {
        state ^= state << 13;
        state ^= state >> 7;
        state ^= state << 17;
        state as u8
    };
    std::iter::repeat_with(next).take(length).collect()
}

/// The game data of one tick: a few packets and one own action.
pub fn chunks(tick: u64) -> Vec<Chunk> {
    let packets = (0..tick % 4).map(|n| Chunk {
        tick,
        to_tick: tick,
        kind: ChunkKind::Packet,
        data: noise(tick * 10 + n, 20 + n as usize),
    });
    packets
        .chain([Chunk { tick, to_tick: tick, kind: ChunkKind::OwnAction, data: tick.to_le_bytes().into() }])
        .collect()
}

pub fn start_state(tick: u64) -> Chunk {
    Chunk {
        tick,
        to_tick: tick,
        kind: ChunkKind::Start,
        data: [b"start".as_slice(), &tick.to_le_bytes(), &noise(tick, 300)].concat(),
    }
}

/// Hands over the next step.
pub fn step(writer: &RecordingWriter, data: StepData) -> Result<(), Error> {
    writer.add(writer.accepted().step, data)
}

pub fn add(writer: &RecordingWriter, chunk: &Chunk) {
    step(writer, StepData::Chunk(chunk.clone())).unwrap();
}

pub fn add_tick(writer: &RecordingWriter, summary: TickSummary) -> Result<(), Error> {
    step(writer, StepData::Ticks(vec![(summary, vec![])]))
}

pub fn chunk(tick: u64, kind: ChunkKind, data: Vec<u8>) -> StepData {
    StepData::Chunk(Chunk { tick, to_tick: tick, kind, data })
}

pub fn marker(tick: u64, label: Option<&str>) -> Marker {
    Marker { id: MarkerId::random(), tick, label: label.map(Into::into), color: Color::default() }
}

/// Brings a whole pack.
pub fn add_pack(store: &Store, id: RecordingId, hash: &str, pack: &[u8]) -> Result<(), Error> {
    store.need_pack(id, hash)?;
    while let Some(next) = store.next_pack_part(hash)? {
        let part = &pack[next as usize..];
        store.add_pack_part(hash, pack.len() as u64, next, &part[..part.len().min(100_000)])?;
    }
    Ok(())
}

/// SHA-256 of `noise(1, 5000)`, `noise(9, 300_000)`, `noise(3, 700_000)`.
pub const PACKS: [&str; 3] = [
    "c3c53ce3556ad549b5580c532f923bd1ecdb751cc06905cea640a0b3a6d1c558",
    "bc129445568f3c43602c542597d9d988a6c91241536c8556ff86e8d853eecb9e",
    "055335ebbaf08b259476504ec5321900e76e1df7af90a4a933961f6c616055e0",
];

/// Records whole ticks, writing to the disk after every 25.
pub fn record(writer: &RecordingWriter, ticks: std::ops::Range<u64>, entities: u64) {
    for now in ticks {
        chunks(now).iter().for_each(|chunk| add(writer, chunk));
        step(writer, StepData::Ticks(vec![(tick(now, entities), changes(now))])).unwrap();
        if now % 25 == 24 {
            writer.flush().unwrap();
        }
    }
}

/// What `record` made, with a start state in front.
pub fn expected_chunks(ticks: u64) -> Vec<Chunk> {
    std::iter::once(start_state(0)).chain((0..ticks).flat_map(chunks)).collect()
}

/// A finished recording.
pub fn recording(store: &Store, name: &str, ticks: u64, entities: u64) -> RecordingInfo {
    let mut writer = store.create_recording(new_recording(name)).unwrap();
    add(&writer, &start_state(0));
    record(&writer, 0..ticks, entities);
    writer.finish().unwrap()
}

pub fn all_chunks(game: &GameReader) -> Vec<Chunk> {
    let mut all = Vec::new();
    loop {
        let more = game.chunks_from(all.len() as u64).unwrap();
        assert_eq!(more.first, all.len() as u64);
        if more.list.is_empty() {
            return all;
        }
        all.extend(more.list);
    }
}

pub fn scene(recording: RecordingId, name: &str) -> Scene {
    Scene {
        id: SceneId::random(),
        recording_id: recording,
        name: name.into(),
        created_by: Actor::Human,
        start_tick: 3,
        in_point: Some(0.1),
        out_point: None,
        tracks: Vec::new(),
        visible: std::collections::BTreeMap::new(),
        export_settings: ExportSettings::default(),
        turn: Turn::free(Timestamp::now()),
        history: Vec::new(),
    }
}

/// Every file below a folder with its content, for comparing before and after. Without the lock of a running
/// core, which Windows lets nobody read.
pub fn content(folder: &Path) -> std::collections::BTreeMap<PathBuf, Vec<u8>> {
    let mut all = std::collections::BTreeMap::new();
    let mut open = vec![folder.to_path_buf()];
    while let Some(next) = open.pop() {
        for entry in std::fs::read_dir(&next).unwrap() {
            let path = entry.unwrap().path();
            if path.is_dir() {
                open.push(path);
            } else if path.file_name().unwrap() != "lock" {
                all.insert(path.strip_prefix(folder).unwrap().to_path_buf(), std::fs::read(&path).unwrap());
            }
        }
    }
    all
}

/// The order of entities means nothing, so tests compare them sorted.
pub fn sorted(mut summary: TickSummary) -> TickSummary {
    summary.entities.sort_by_key(|entity| entity.uuid);
    summary
}

/// Fails unless the reader shows the made-up world at each of these ticks.
pub fn check_ticks(summary: &SummaryReader, ticks: std::ops::Range<u64>, entities: u64) {
    for now in ticks {
        assert_eq!(sorted(summary.at(now).unwrap().unwrap()), sorted(tick(now, entities)), "tick {now}");
    }
}

pub fn code<T: std::fmt::Debug>(result: Result<T, Error>) -> ErrorCode {
    result.unwrap_err().code()
}

/// Interrupted recordings, each with the position its game goes on from.
pub fn found(store: &Store) -> Vec<(RecordingId, Position)> {
    let all = store.interrupted_recordings().unwrap();
    all.into_iter().filter_map(|found| Some((found.info.id, found.position.ok()?))).collect()
}
