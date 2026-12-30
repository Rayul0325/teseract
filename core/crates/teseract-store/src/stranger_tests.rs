//! Files that somebody made to fill the memory of whoever opens them.
#![allow(clippy::unwrap_used, clippy::panic)]

use std::fs::OpenOptions;
use std::io::Write;

use teseract_core::{BlockChange, ErrorCode};

use crate::block::{Block, BlockKind, FileKind, pack};
use crate::bytes::{fold, put_bytes, put_number};
use crate::common::*;
use crate::recordings::file_name;
use crate::summary_format::{Names, SummaryBlock};
use crate::*;

/// The blocks of a file whose data is damaged, all with the same numbers.
fn add_broken(folder: &std::path::Path, kind: FileKind, block: Block, times: usize) {
    let packed = pack(kind, block, b"nothing that can be read").unwrap();
    let mut file = OpenOptions::new().append(true).open(folder.join(file_name(kind))).unwrap();
    for _ in 0..times {
        file.write_all(packed.bytes()).unwrap();
    }
}

#[test]
fn blocks_that_say_they_have_many_chunks_do_not_add_up() {
    const MANY: u32 = 1_000_000;
    let space = Space::new();
    let store = space.open();
    let id = store.create_recording(new_recording("a")).unwrap().id();
    let folder = store.place(Part::Recordings).join(id.to_string());
    // Each says that it has the same million chunks. Together they are still one million.
    add_broken(&folder, FileKind::Game, Block::new(BlockKind::Data, 0, MANY, (0, 9)), 20);
    let game = store.read_game(id).unwrap();
    assert_eq!(game.chunk_count(), u64::from(MANY));
    assert_eq!(game.ranges().unwrap().len(), MANY as usize);
    assert!(game.chunks_from(0).unwrap().list.is_empty());
    store.recover_recording(id).unwrap();
}

/// An index that names one block again and again. The file has it once, and so has the answer.
#[test]
fn an_index_cannot_name_a_block_twice() {
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "a", 10, 1).id;
    let folder = store.place(Part::Recordings).join(id.to_string());
    let changes = |store: &Store| store.read_summary(id).unwrap().block_changes(0, 9).unwrap().len();
    let all = changes(&store);
    assert!(all > 0);
    // One that lies in the index itself could never be read. But game data is counted before it is read.
    for (kind, lies_in_index) in [(FileKind::Summary, false), (FileKind::Game, false), (FileKind::Game, true)]
    {
        let path = folder.join(file_name(kind));
        let whole = std::fs::read(&path).unwrap();
        let index_at = u64::from_le_bytes(whole[whole.len() - 12..][..8].try_into().unwrap()) as usize;
        let second = if lies_in_index { index_at } else { FIRST_BLOCK };
        let headers = [FIRST_BLOCK, second].map(|at| (at, header_at(&whole, FIRST_BLOCK)));
        std::fs::write(&path, with_index(kind, &whole[..index_at], &headers)).unwrap();
        assert_eq!(changes(&store), all);
        assert_eq!(all_chunks(&store.read_game(id).unwrap()), expected_chunks(10));
        std::fs::write(&path, whole).unwrap();
    }
}

/// Where the first block of a file is, and how long a header is.
const FIRST_BLOCK: usize = 16;
const HEADER: usize = 52;

fn header_at(file: &[u8], at: usize) -> Vec<u8> {
    file[at..at + HEADER].to_vec()
}

/// Ends a file with an index that says where these headers are.
fn with_index(kind: FileKind, file: &[u8], headers: &[(usize, Vec<u8>)]) -> Vec<u8> {
    let entry = |(at, header): &(usize, Vec<u8>)| [&(*at as u64).to_le_bytes(), header.as_slice()].concat();
    let content: Vec<u8> = headers.iter().flat_map(entry).collect();
    let index = Block::new(BlockKind::Index, 0, headers.len() as u32, (0, 0));
    let mut end = [b"TEND".as_slice(), &(file.len() as u64).to_le_bytes()].concat();
    end.extend(crc32fast::hash(&end).to_le_bytes());
    [file, pack(kind, index, &content).unwrap().bytes(), &end].concat()
}

/// What a stranger can write into one block of a summary. Nothing in it changes but what is said here.
#[derive(Default)]
struct Story {
    /// The number of the first name, and the names from there on.
    first_text: u64,
    texts: Vec<String>,
    /// Entities from number 0 on. The type of each is the name with the number 0.
    entities: Vec<u64>,
    /// The number of the first of them.
    first_entity: u64,
    /// How far east the recorder is, for every tick.
    walk: Vec<f64>,
    /// Number of the entity, and its [`track`].
    tracks: Vec<(u64, Vec<u8>)>,
    /// Ticks since the change before, the way from its place, and the number of the name.
    changes: Vec<(u64, [i64; 3], u64)>,
}

/// A value that is 0 all the time.
const ZERO: [u8; 3] = [1, 0, 0];

impl Story {
    fn bytes(&self) -> Vec<u8> {
        let mut out = Vec::new();
        put_number(&mut out, self.first_text);
        put_number(&mut out, self.texts.len() as u64);
        self.texts.iter().for_each(|text| put_bytes(&mut out, text.as_bytes()));
        put_number(&mut out, self.first_entity);
        put_number(&mut out, self.entities.len() as u64);
        for number in &self.entities {
            out.extend_from_slice(uuid(*number).as_bytes());
            out.extend([0, 0]);
        }
        out.extend(ZERO);
        put_number(&mut out, self.walk.len().max(1) as u64);
        (0..self.walk.len().max(1)).for_each(|_| out.push(0));
        let mut before = 0;
        for x in self.walk.iter().copied().chain(self.walk.is_empty().then_some(0.0)) {
            put_number(&mut out, (x.to_bits() ^ before).swap_bytes());
            before = x.to_bits();
        }
        (0..7).for_each(|_| out.extend(ZERO));
        put_number(&mut out, self.tracks.len() as u64);
        for (entity, track) in &self.tracks {
            put_number(&mut out, *entity);
            put_bytes(&mut out, track);
        }
        put_number(&mut out, self.changes.len() as u64);
        for (ticks, way, name) in &self.changes {
            put_number(&mut out, *ticks);
            way.iter().for_each(|step| put_number(&mut out, fold(*step)));
            put_number(&mut out, *name);
        }
        out
    }

    fn read(&self, ticks: u32, names: Option<&mut Names>) -> Option<SummaryBlock> {
        SummaryBlock::read(&self.bytes(), 0, ticks, names, None)
    }
}

/// An entity with the name 0 that is there in these stretches: how long after the one before, and for how many ticks.
fn track(runs: &[(u64, u64)]) -> Vec<u8> {
    let mut out = Vec::new();
    put_number(&mut out, runs.len() as u64);
    for (after, ticks) in runs {
        put_number(&mut out, *after);
        put_number(&mut out, *ticks);
    }
    (0..9).for_each(|_| out.extend(ZERO));
    out
}

/// One that is there for a whole block of 1200 ticks, where every value is said for every tick.
fn wordy_track() -> Vec<u8> {
    let mut out = vec![1, 0];
    put_number(&mut out, 1200);
    for _ in 0..9 {
        put_number(&mut out, 1200);
        out.extend([0; 2400]);
    }
    out
}

/// A recording of 10 ticks whose summary has these blocks instead: first tick, number of ticks, content.
fn with_summary(store: &Store, blocks: &[(u64, u32, &[u8])]) -> (RecordingId, std::path::PathBuf) {
    let id = recording(store, "a", 10, 1).id;
    let path = store.place(Part::Recordings).join(id.to_string()).join(file_name(FileKind::Summary));
    let mut file = std::fs::read(&path).unwrap()[..FIRST_BLOCK].to_vec();
    for (first, ticks, content) in blocks {
        let block = Block::new(BlockKind::Data, *first, *ticks, (*first, first + u64::from(*ticks) - 1));
        file.extend(pack(FileKind::Summary, block, content).unwrap().bytes());
    }
    std::fs::write(&path, file).unwrap();
    (id, path)
}

/// One long name, and a thousand things that have it.
#[test]
fn an_answer_does_not_fill_the_memory() {
    let space = Space::new();
    let store = space.open();
    let story = Story {
        texts: vec!["n".repeat(60_000)],
        entities: (0..1000).collect(),
        tracks: (0..1000).map(|entity| (entity, track(&[(0, 10)]))).collect(),
        changes: vec![(0, [1, 0, 0], 0); 1000],
        ..Story::default()
    };
    let (id, path) = with_summary(&store, &[(0, 10, &story.bytes())]);
    assert!(std::fs::metadata(path).unwrap().len() < 50_000);
    let summary = store.read_summary(id).unwrap();
    assert_eq!(code(summary.block_changes(0, 9)), ErrorCode::InvalidArgument);
    assert_eq!(code(summary.block_history(0, 9, &[], |_| true)), ErrorCode::InvalidArgument);
    assert_eq!(code(summary.entities_in_range(0, 9)), ErrorCode::InvalidArgument);
    assert_eq!(code(summary.entities_near(0, 9, None)), ErrorCode::InvalidArgument);
    assert_eq!(summary.at(0).unwrap(), None);
    // Each of them alone is no problem.
    assert_eq!(summary.block_history(0, 9, &[], |pos| pos[0] <= 5).unwrap().len(), 5);
    assert_eq!(summary.entity_spans(uuid(3)).len(), 1);
    assert_eq!(summary.entity(uuid(3), 0).unwrap().unwrap().name.len(), 60_000);
}

#[test]
fn one_entity_does_not_fill_the_memory() {
    let space = Space::new();
    let store = space.open();
    let always = Story { entities: vec![0], tracks: vec![(0, track(&[(0, 1200)]))], ..Story::default() };
    let always = always.bytes();
    let blocks: Vec<_> = (0..260).map(|n| (n * 1200, 1200, always.as_slice())).collect();
    let summary = store.read_summary(with_summary(&store, &blocks).0).unwrap();
    let end = 260 * 1200 - 1;
    assert_eq!(code(summary.entity_path(uuid(0), 0, end, 1)), ErrorCode::InvalidArgument);
    assert_eq!(summary.entity_path(uuid(0), 0, end, 100).unwrap().len(), 260 * 12);
    assert_eq!(summary.entity_path(uuid(0), 5, 5, u64::MAX).unwrap().len(), 1);

    // It comes and goes all the time, and has a long name.
    let story = Story {
        texts: vec!["n".repeat(60_000)],
        entities: vec![0],
        tracks: vec![(0, track(&[(1, 1); 600]))],
        ..Story::default()
    };
    let (id, _) = with_summary(&store, &[(0, 1200, &story.bytes())]);
    assert_eq!(store.read_summary(id).unwrap().entity_spans(uuid(0)), []);
}

/// What was there before the range is looked at, too: here half a million places, one above the other.
#[test]
fn looking_for_what_was_there_before_does_not_fill_the_memory() {
    let space = Space::new();
    let store = space.open();
    let tower = Story { changes: vec![(0, [0, 1, 0], 0); 500_000], ..Story::default() }.bytes();
    let empty = Story::default().bytes();
    let (id, _) = with_summary(&store, &[(0, 1, &tower), (1, 1, &empty), (2, 1, &empty)]);
    let summary = store.read_summary(id).unwrap();
    assert_eq!(code(summary.block_history(1, 2, &[], |_| true)), ErrorCode::InvalidArgument);
    assert_eq!(summary.block_history(1, 2, &[], |pos| pos[1] < 9).unwrap(), []);
    // Nothing more is unpacked once there is no answer.
    let mut read = 0;
    let stopped = summary.each_block(0, 2, None, |_| {
        read += 1;
        None
    });
    assert_eq!((code(stopped), read), (ErrorCode::InvalidArgument, 1));
}

#[test]
fn a_block_does_not_fill_the_memory() {
    let many = |count: u64| Story {
        tracks: (0..count).map(|entity| (entity, wordy_track())).collect(),
        ..Story::default()
    };
    assert!(many(100).read(1200, None).is_some());
    assert!(many(180).read(1200, None).is_none());
    // Only those that are kept count.
    assert!(SummaryBlock::read(&many(180).bytes(), 0, 1200, None, Some(&[3].into())).is_some());
    // An entity takes memory even if nothing is said of it, and so does every stretch of time.
    let short = |count: u64, runs: &[(u64, u64)]| Story {
        tracks: (0..count).map(|entity| (entity, track(runs))).collect(),
        ..Story::default()
    };
    assert!(short(25_000, &[(0, 1)]).read(1200, None).is_some());
    assert!(short(40_000, &[(0, 1)]).read(1200, None).is_none());
    assert!(short(2_000, &[(1, 1); 600]).read(1200, None).is_some());
    assert!(short(4_000, &[(1, 1); 600]).read(1200, None).is_none());
    let changes = |count| Story { changes: vec![(0, [0; 3], 0); count], ..Story::default() };
    assert!(changes(800_000).read(1, None).is_some());
    assert!(changes(900_000).read(1, None).is_none());

    // Nothing is there or happens outside of the ticks of the block.
    let there = |runs: &[(u64, u64)]| Story { tracks: vec![(0, track(runs))], ..Story::default() };
    assert!(there(&[(0, 1), (1, 8)]).read(10, None).is_some());
    assert!(there(&[(0, 1), (1, 9)]).read(10, None).is_none());
    assert!(there(&[(0, 1), (0, 0)]).read(10, None).is_none());
    let later = |ticks| Story { changes: vec![(ticks, [0; 3], 0)], ..Story::default() };
    assert!(later(9).read(10, None).is_some());
    assert!(later(10).read(10, None).is_none());
}

#[test]
fn blocks_that_are_kept_do_not_fill_the_memory() {
    let space = Space::new();
    let store = space.open();
    let large =
        Story { tracks: (0..100).map(|entity| (entity, wordy_track())).collect(), ..Story::default() };
    let large = large.bytes();
    let blocks: Vec<_> = (0..3).map(|n| (n * 1200, 1200, large.as_slice())).collect();
    let summary = store.read_summary(with_summary(&store, &blocks).0).unwrap();
    for n in 0..3 {
        assert!(summary.at(n * 1200).unwrap().is_some());
        assert!((1..=16 << 20).contains(&summary.kept_size()), "{}", summary.kept_size());
    }
}

#[test]
fn names_do_not_fill_the_memory() {
    let read = |names: &mut Names, first_text: u64, text: String| {
        Story { first_text, texts: vec![text], ..Story::default() }.read(1, Some(names)).is_some()
    };
    let mut names = Names::default();
    assert!(read(&mut names, 0, "n".repeat(0xffff)));
    assert!(!read(&mut names, 1, "n".repeat(0x1_0000)));
    let last = (1..1000).find(|n| !read(&mut names, *n, format!("{n:0>60000}"))).unwrap();
    assert!(last > 100, "{last}");

    // Four million that are left out.
    for story in [
        Story { first_text: 1 << 22, ..Story::default() },
        Story { first_entity: 1 << 22, ..Story::default() },
    ] {
        assert!(story.read(1, Some(&mut Names::default())).is_none());
    }
    let entities = |count| Story { entities: (0..count).collect(), ..Story::default() };
    assert!(entities(100_000).read(1, Some(&mut Names::default())).is_some());
    assert!(entities(110_000).read(1, Some(&mut Names::default())).is_none());

    // Who comes and goes all the time.
    let restless = track(&[(1, 1); 600]);
    let restless =
        Story { tracks: (0..100).map(|entity| (entity, restless.clone())).collect(), ..Story::default() };
    let restless = restless.read(1200, None).unwrap();
    let mut names = Names::default();
    assert!(names.note_stays(&restless));
    assert!(Names::read_all(&names.write_all()).is_some());
    assert!(names.note_stays(&restless));
    assert!(!names.note_stays(&restless));
    assert!(Names::read_all(&names.write_all()).is_none());
}

/// Ten blocks of 8 MB, each a few hundred bytes in the file.
#[test]
fn unpacking_has_an_end() {
    let space = Space::new();
    let store = space.open();
    let good = Story { changes: vec![(0, [0; 3], 0)], ..Story::default() }.bytes();
    let large = vec![0; 8 << 20];
    let mut blocks = vec![(0, 1, good.as_slice())];
    blocks.extend((1..=10).map(|n| (n, 1, large.as_slice())));
    let late = Story { entities: vec![5], tracks: vec![(0, track(&[(0, 1)]))], ..Story::default() }.bytes();
    blocks.push((11, 1, &late));
    let (id, path) = with_summary(&store, &blocks);
    assert!(std::fs::metadata(path).unwrap().len() < 20_000);
    let summary = store.read_summary(id).unwrap();
    assert_eq!(summary.block_changes(0, 5).unwrap().len(), 1);
    assert_eq!(code(summary.block_changes(0, 10)), ErrorCode::InvalidArgument);
    assert_eq!(code(summary.gaps()), ErrorCode::InvalidArgument);
    // The eyes stay where they were last seen, if that is not too far back.
    assert!(summary.recorder(5).unwrap().is_some());
    // What it found counts for later ones too. Without that, the way from there is too long.
    assert!(summary.recorder(9).unwrap().is_some());
    assert!(store.read_summary(id).unwrap().recorder(9).unwrap().is_none());
    // Opening it does not get to the end either, so nobody knows who was there.
    assert_eq!(summary.entity_spans(uuid(5)), []);
}

/// A camera asks for the eyes and the time at every moment. In a part that cannot be read it gets the same answer each time,
/// and nothing is unpacked twice for it, wherever the good block is and also if there is none.
#[test]
fn a_damaged_part_is_gone_through_once() {
    let space = Space::new();
    let store = space.open();
    let good = Story::default().bytes();
    for place in [Some(0), Some(4), Some(9), None] {
        let blocks: Vec<_> = (0..10)
            .map(|n| (n, 1, if Some(n) == place { good.as_slice() } else { b"nothing that can be read" }))
            .collect();
        let summary = store.read_summary(with_summary(&store, &blocks).0).unwrap();
        for tick in (0..10).chain((0..10).rev()).chain([3, 8, 1, 6]) {
            assert_eq!(summary.recorder(tick).unwrap().is_some(), place.is_some(), "tick {tick}, {place:?}");
            assert_eq!(summary.time_of_day(tick).unwrap().is_some(), place.is_some());
            assert_eq!(summary.at(tick).unwrap().is_some(), Some(tick) == place);
        }
        assert_eq!(summary.unpacked.load(std::sync::atomic::Ordering::Relaxed), 10, "{place:?}");
    }
}

/// Each of these is a small file that keeps every other limit, and would be busy for minutes or hours if it were larger.
#[test]
fn work_has_an_end() {
    let space = Space::new();
    let store = space.open();
    let open = |blocks: &[(u64, u32, &[u8])]| store.read_summary(with_summary(&store, blocks).0).unwrap();
    let refused = |result| assert_eq!(code(result), ErrorCode::InvalidArgument);

    // Nothing happens, for a long time.
    let empty = Story::default().bytes();
    let blocks: Vec<_> = (0..500).map(|n| (n * 1200, 1200, empty.as_slice())).collect();
    let summary = open(&blocks);
    assert_eq!(summary.block_history(0, 1200, &[], |_| true).unwrap(), []);
    refused(summary.block_history(0, 600_000, &[], |_| true).map(|_| ()));

    // Many who stand around. Number 0 would be the one who recorded, whose name nobody knows here.
    let crowd = Story {
        entities: (1..=6000).collect(),
        tracks: (0..6000).map(|entity| (entity, track(&[(0, 1200)]))).collect(),
        ..Story::default()
    };
    let summary = open(&[(0, 1200, &crowd.bytes())]);
    assert_eq!(summary.entities_near(0, 99, None).unwrap().len(), 6000);
    refused(summary.entities_near(0, 1199, None).map(|_| ()));

    // One that has many numbers, and is there under each of them.
    let one = Story {
        entities: vec![7; 1000],
        tracks: (0..1000).map(|entity| (entity, track(&[(0, 1200)]))).collect(),
        ..Story::default()
    };
    let summary = open(&[(0, 1200, &one.bytes())]);
    assert_eq!(summary.entities_near(0, 9, Some(uuid(7))).unwrap(), []);
    refused(summary.entities_near(0, 1199, Some(uuid(7))).map(|_| ()));
    assert_eq!(summary.entity_path(uuid(7), 0, 9, 1).unwrap().len(), 10);
    refused(summary.entity_path(uuid(7), 0, 1199, 1).map(|_| ()));

    // The same, with nothing in many blocks.
    let one = Story { entities: vec![7; 1000], ..Story::default() }.bytes();
    let mut blocks = vec![(0, 1, one.as_slice())];
    blocks.extend((1..600).map(|n| (n, 1, empty.as_slice())));
    let summary = open(&blocks);
    assert_eq!(summary.entities_near(0, 9, Some(uuid(7))).unwrap(), []);
    refused(summary.entities_near(0, 599, Some(uuid(7))).map(|_| ()));
}

/// A step from chunk to chunk does not look at all places again, nor a tick at all pauses: 2 billion and 4 billion times here.
#[test]
fn going_to_and_fro_is_quick() {
    let space = Space::new();
    let store = space.open();
    let tower = Story { changes: vec![(0, [0, 1, 0], 0); 200_000], ..Story::default() }.bytes();
    let walk = Story { walk: [8.0, 24.0].repeat(600), ..Story::default() }.bytes();
    let mut blocks = vec![(0, 1, tower.as_slice())];
    blocks.extend((0..10).map(|n| (1 + n * 1200, 1200, walk.as_slice())));
    let summary = store.read_summary(with_summary(&store, &blocks).0).unwrap();
    let pauses: Vec<u64> = (0..300_000).map(|n| 1_000_000 + n).collect();
    let begin = std::time::Instant::now();
    assert_eq!(summary.block_history(12_000, 12_000, &pauses, |_| true).unwrap(), []);
    assert!(begin.elapsed().as_secs() < 10, "it took {:?}", begin.elapsed());
}

/// Whether there is an index or not, every tick is there once.
#[test]
fn ticks_do_not_go_back() {
    let space = Space::new();
    let store = space.open();
    let one = Story { changes: vec![(0, [0; 3], 0); 3], ..Story::default() }.bytes();
    let blocks =
        [(0, 10), (0, 10), (20, 10), (5, 10), (25, 10)].map(|(first, ticks)| (first, ticks, &one[..]));
    let (id, path) = with_summary(&store, &blocks);
    let changes = || {
        let all = store.read_summary(id).unwrap().block_changes(0, 99).unwrap();
        all.into_iter().map(|change| change.tick).collect::<Vec<_>>()
    };
    let expected = [0, 0, 0, 20, 20, 20];
    assert_eq!(changes(), expected);
    let file = std::fs::read(&path).unwrap();
    let places: Vec<_> = (0..file.len() - HEADER).filter(|at| file[*at..].starts_with(b"TBLK")).collect();
    assert_eq!(places.len(), blocks.len());
    let headers: Vec<_> = places.into_iter().map(|at| (at, header_at(&file, at))).collect();
    std::fs::write(&path, with_index(FileKind::Summary, &file, &headers)).unwrap();
    assert_eq!(changes(), expected);
}

/// The other side of the limits: 300,000 changes are too many for one answer here, but not for a small question.
#[test]
fn a_long_recording_answers_small_questions() {
    let space = Space::new();
    let store = space.open();
    let mut writer = store.create_recording(new_recording("a")).unwrap();
    let id = writer.id();
    add(&writer, &start_state(0));
    for now in 0..300 {
        let change = |n: i32| BlockChange {
            tick: now,
            pos: [n % 32, now as i32, n / 32],
            block: "minecraft:stone".into(),
        };
        step(&writer, StepData::Ticks(vec![(tick(now, 0), (0..1000).map(change).collect())])).unwrap();
        if now % 25 == 24 {
            writer.flush().unwrap();
        }
    }
    writer.finish().unwrap();
    let summary = store.read_summary(id).unwrap();
    assert_eq!(code(summary.block_changes(0, 299)), ErrorCode::InvalidArgument);
    assert_eq!(code(summary.block_history(0, 299, &[], |_| true)), ErrorCode::InvalidArgument);
    assert_eq!(summary.block_changes(290, 299).unwrap().len(), 10_000);
    let found = summary.block_history(0, 299, &[], |pos| pos == [5, 7, 0]).unwrap();
    assert_eq!(found.iter().map(|one| one.tick).collect::<Vec<_>>(), [7]);
}

/// The other side of it: nothing is written that could not be read. The recording is worth more than its summary, so it goes
/// on without.
#[test]
fn a_recording_with_too_many_names_goes_on_without_a_summary() {
    // Many short ones, and some long ones.
    goes_on_without_a_summary("place ");
    goes_on_without_a_summary(&"place ".repeat(10_000));
}

fn goes_on_without_a_summary(name: &str) {
    let space = Space::new();
    let store = space.open();
    let mut writer = store.create_recording(new_recording("a")).unwrap();
    let id = writer.id();
    let summary_of = |now: u64| {
        let mut summary = tick(now, 3);
        summary.world.dimension = format!("{name}{now}");
        summary
    };
    let write = |writer: &RecordingWriter, now: u64| {
        step(writer, chunk(now, ChunkKind::Packet, now.to_le_bytes().into())).unwrap();
        add_tick(writer, summary_of(now)).unwrap();
        writer.flush().unwrap();
    };
    add(&writer, &start_state(0));
    let mut end = 0;
    while !writer.summary_is_over() {
        write(&writer, end);
        end += 1;
        assert!(end < 2000, "it never stops");
    }
    (end..end + 20).for_each(|now| write(&writer, now));
    // Another core goes on with it. The summary stays as it is.
    drop(writer);
    drop(store);
    let store = space.open();
    let [(_, position)] = found(&store)[..] else { panic!("it is not there") };
    assert_eq!(position.ticks, end + 20);
    writer = store.continue_recording(id, position.step).unwrap();
    assert!(writer.summary_is_over());
    (end + 20..end + 40).for_each(|now| write(&writer, now));
    assert_eq!(writer.finish().unwrap().duration_ticks, end + 40);

    let game = all_chunks(&store.read_game(id).unwrap());
    assert_eq!(game.len() as u64, 1 + end + 40);
    assert_eq!(game.last().unwrap().data, (end + 39).to_le_bytes());
    let summary = store.read_summary(id).unwrap();
    assert_eq!(summary.duration_ticks(), end + 40);
    for now in 0..end {
        assert_eq!(sorted(summary.at(now).unwrap().unwrap()), sorted(summary_of(now)));
    }
    assert_eq!(summary.at(end).unwrap(), None);
    assert_eq!(summary.gaps().unwrap(), [Gap { from_tick: end, to_tick: end + 39 }]);
    assert_eq!(summary.recorder(end + 39).unwrap(), Some(summary_of(end - 1).recorder));
}

/// A name that is too long is cut at a whole letter.
#[test]
fn a_name_that_could_not_be_read_is_not_written() {
    let space = Space::new();
    let store = space.open();
    let mut writer = store.create_recording(new_recording("a")).unwrap();
    add(&writer, &start_state(0));
    let mut summary = tick(0, 1);
    summary.entities[0].name = format!("a{}", "가".repeat(30_000));
    add_tick(&writer, summary).unwrap();
    writer.finish().unwrap();
    let summary = store.read_summary(writer.id()).unwrap().at(0).unwrap().unwrap();
    assert_eq!(summary.entities[0].name, format!("a{}", "가".repeat(21_844)));
}

#[test]
fn numbers_of_names_are_not_believed() {
    // The same whether they are kept or only gone over.
    let read = |content: &[u8]| {
        let kept = SummaryBlock::read(content, 0, 1, Some(&mut Names::default()), None).is_some();
        assert_eq!(SummaryBlock::read(content, 0, 1, None, None).is_some(), kept);
        kept
    };
    let names = |first: u64| {
        let mut content = Vec::new();
        // No new texts from this number on, and no new entities.
        [first, 0, 0, 0].into_iter().for_each(|number| put_number(&mut content, number));
        // One value that never changes for each of 9 series, no entities and no changed blocks.
        content.extend([0; 11]);
        content
    };
    assert!(read(&names(0)));
    assert!(read(&names(1000)));
    // That would be some gigabytes of empty places.
    assert!(!read(&names(1 << 27)));
}
