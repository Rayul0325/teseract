//! The shared picture file: order, wrong claims, and either side disappearing.
#![allow(clippy::unwrap_used, clippy::panic, clippy::print_stdout)]

mod common;

use std::fs::{self, File};
use std::path::Path;

use common::body_of;
use teseract_core::{ExportSettings, JobId, RecordingId};
use teseract_link::*;

const SMALL: RingShape = RingShape { width: 64, height: 36, slots: SLOTS };

fn order(ring: &Ring, first_frame: u64, frames_total: u64) -> ExportOrder {
    let RingInfo { width, height, .. } = *ring.info();
    ExportOrder {
        job_id: JobId::random(),
        recording_id: RecordingId::random(),
        settings: ExportSettings { width, height, ..ExportSettings::default() },
        visible: std::collections::BTreeMap::new(),
        start: 0.0,
        first_frame,
        frames_total,
        ring: ring.info().clone(),
        sound: Some(SoundShape { rate: 48_000, channels: 2, format: SoundFormat::S16le }),
    }
}

fn picture(info: &RingInfo, frame: u64) -> Vec<u8> {
    body_of(frame, info.picture_bytes())
}

fn frames_in(dir: &Path) -> usize {
    fs::read_dir(dir)
        .unwrap()
        .flatten()
        .filter(|e| e.path().extension().is_some_and(|x| x == "frames"))
        .count()
}

#[test]
fn pictures_go_round_in_order() {
    let dir = tempfile::tempdir().unwrap();
    let ring = Ring::create(dir.path(), SMALL).unwrap();
    let info = ring.info().clone();
    let order = order(&ring, 10, 60);
    let job = order.job_id;
    let mut game = RingWriter::open(info.clone()).unwrap();
    let mut core = FrameIntake::new(order, ring).unwrap();
    let (sound, mut pixels) = (vec![0; 3200], Vec::new());
    let mut waiting = std::collections::VecDeque::new();
    let mut next = 10;
    while !core.is_complete() {
        // The game fills every free slot, then has to wait.
        while next < 60
            && let Some(slot) = game.write(next, &picture(&info, next)).unwrap()
        {
            waiting.push_back((slot, next));
            next += 1;
        }
        assert!(waiting.len() <= 3);
        let (slot, frame) = waiting.pop_front().unwrap();
        let free = core.take((job, info.generation), slot, frame, &sound, &mut pixels).unwrap();
        assert!(pixels == picture(&info, frame), "frame {frame}");
        assert_eq!(free, Some(ToGame::ExportSlotFree { job_id: job, generation: info.generation, slot }));
        game.freed(info.generation, slot);
    }
    assert_eq!(core.next_frame(), 60);
}

#[test]
fn a_game_never_writes_into_a_slot_the_core_has() {
    let dir = tempfile::tempdir().unwrap();
    let ring = Ring::create(dir.path(), SMALL).unwrap();
    let info = ring.info().clone();
    let mut game = RingWriter::open(info.clone()).unwrap();
    for frame in 0..3 {
        assert!(game.write(frame, &picture(&info, frame)).unwrap().is_some());
    }
    assert_eq!(game.write(3, &picture(&info, 3)).unwrap(), None);
    game.freed(info.generation + 1, 0); // Another file.
    game.freed(info.generation, 7); // No such slot.
    assert_eq!(game.write(3, &picture(&info, 3)).unwrap(), None);
    game.freed(info.generation, 1);
    game.freed(info.generation, 1);
    assert_eq!(game.write(3, &picture(&info, 3)).unwrap(), Some(1));
    assert_eq!(game.write(4, &picture(&info, 4)).unwrap(), None);
}

#[test]
fn wrong_claims_are_noticed() {
    let dir = tempfile::tempdir().unwrap();
    let ring = Ring::create(dir.path(), SMALL).unwrap();
    let info = ring.info().clone();
    let order = order(&ring, 0, 5);
    let me = (order.job_id, info.generation);
    let mut game = RingWriter::open(info.clone()).unwrap();
    let mut core = FrameIntake::new(order, ring).unwrap();
    let (sound, mut pixels) = (vec![0; 3200], Vec::new());
    let slot = game.write(0, &picture(&info, 0)).unwrap().unwrap();
    let mut take = |who, slot, frame, sound: &[u8]| core.take(who, slot, frame, sound, &mut pixels);

    let bad = |result| matches!(result, Err(LinkError::BadPicture(_)));
    assert!(bad(take(me, slot + 1, 0, &sound)), "an empty slot");
    assert!(bad(take(me, 9, 0, &sound)), "no such slot");
    assert!(bad(take(me, slot, 1, &sound)), "a frame too early");
    assert!(bad(take(me, slot, 0, &sound[4..])), "too little sound");
    // Late messages about something else are no error.
    assert_eq!(take((JobId::random(), me.1), slot, 0, &sound).unwrap(), None);
    assert_eq!(take((me.0, 1), slot, 0, &sound).unwrap(), None);
    assert!(take(me, slot, 0, &sound).unwrap().is_some());
    assert!(bad(take(me, slot, 0, &sound)), "the same frame twice");
}

#[test]
fn another_size_needs_another_file() {
    let dir = tempfile::tempdir().unwrap();
    let small = Ring::create(dir.path(), SMALL).unwrap();
    let mut game = RingWriter::open(small.info().clone()).unwrap();
    // A game whose window changed its size cannot sneak in a picture.
    assert!(matches!(game.write(0, &[0; 128 * 72 * 4]), Err(LinkError::BadPicture(_))));
    let large = Ring::create(dir.path(), RingShape { width: 128, height: 72, slots: 3 }).unwrap();
    let wrong = ExportOrder { ring: small.info().clone(), ..order(&large, 0, 5) };
    assert!(FrameIntake::new(wrong, large).is_err());
    // A mapping of the old file cannot be taken for the new one.
    let mixed = RingInfo { generation: 5, ..small.info().clone() };
    assert!(matches!(RingWriter::open(mixed), Err(LinkError::BadPicture(_))));
    let mut too_large = small.info().clone();
    too_large.width = 100_000;
    assert!(matches!(RingWriter::open(too_large), Err(LinkError::BadPicture(_))));
}

#[test]
fn impossible_sizes_are_refused_without_a_file() {
    let dir = tempfile::tempdir().unwrap();
    for (width, height, slots) in [(0, 2, 3), (2, 2, 0), (u32::MAX, u32::MAX, 3), (30_000, 30_000, 3)] {
        assert!(Ring::create(dir.path(), RingShape { width, height, slots }).is_err());
    }
    assert_eq!(frames_in(dir.path()), 0);
}

/// The game dies in the middle of a picture: the core keeps what it has and goes on with a new file.
#[test]
fn a_game_that_dies_costs_only_the_frames_on_the_way() {
    let dir = tempfile::tempdir().unwrap();
    let ring = Ring::create(dir.path(), SMALL).unwrap();
    let info = ring.info().clone();
    let first = order(&ring, 0, 20);
    let me = (first.job_id, info.generation);
    let mut core = FrameIntake::new(first.clone(), ring).unwrap();
    let (sound, mut pixels) = (vec![0; 3200], Vec::new());
    let mut game = RingWriter::open(info.clone()).unwrap();
    for frame in 0..4 {
        let slot = game.write(frame, &picture(&info, frame)).unwrap().unwrap();
        core.take(me, slot, frame, &sound, &mut pixels).unwrap();
        game.freed(info.generation, slot);
    }
    game.write(4, &picture(&info, 4)).unwrap();
    drop(game);
    let next = core.next_frame();
    assert_eq!(next, 4);
    drop(core);
    assert_eq!(frames_in(dir.path()), 0);

    let ring = Ring::create(dir.path(), SMALL).unwrap();
    let info = ring.info().clone();
    let again = ExportOrder { first_frame: next, ring: info.clone(), ..first };
    let mut core = FrameIntake::new(again, ring).unwrap();
    let mut game = RingWriter::open(info.clone()).unwrap();
    let slot = game.write(4, &picture(&info, 4)).unwrap().unwrap();
    // The last message of the dead game changes nothing.
    assert_eq!(core.take(me, 1, 4, &sound, &mut pixels).unwrap(), None);
    assert!(core.take((me.0, info.generation), slot, 4, &sound, &mut pixels).unwrap().is_some());
}

/// The core dies: its files stay behind, the game can still let go, and the next core clears up.
#[test]
fn what_a_dead_core_leaves_is_cleared() {
    let dir = tempfile::tempdir().unwrap();
    let ring = Ring::create(dir.path(), SMALL).unwrap();
    let info = ring.info().clone();
    let mut game = RingWriter::open(info.clone()).unwrap();
    std::mem::forget(ring);
    File::create(dir.path().join("lock")).unwrap();
    assert!(game.write(0, &picture(&info, 0)).unwrap().is_some());

    let ours = Ring::create(dir.path(), SMALL).unwrap();
    clear_leftovers(dir.path(), &[&ours.info().path]);
    drop(game);
    if cfg!(unix) {
        assert_eq!(frames_in(dir.path()), 1);
    }
    assert!(ours.info().path.exists() && dir.path().join("lock").exists());
    clear_leftovers(&dir.path().join("nowhere"), &[]);
}

/// A file that was cut short or deleted is an error and never kills the core.
#[test]
fn a_damaged_file_is_an_ordinary_error() {
    let dir = tempfile::tempdir().unwrap();
    let ring = Ring::create(dir.path(), SMALL).unwrap();
    let info = ring.info().clone();
    let mut game = RingWriter::open(info.clone()).unwrap();
    let slot = game.write(0, &picture(&info, 0)).unwrap().unwrap();
    let cut = File::options().write(true).open(&info.path).unwrap().set_len(5000);
    let mut pixels = Vec::new();
    if cut.is_ok() {
        assert!(matches!(ring.read(slot, 0, &mut pixels), Err(LinkError::BadPicture(_))));
        assert!(RingWriter::open(info.clone()).is_err());
    } else {
        // Windows does not allow it while someone uses the file.
        ring.read(slot, 0, &mut pixels).unwrap();
        assert_eq!(std::env::consts::OS, "windows");
    }
    drop((game, ring));
    assert!(RingWriter::open(info).is_err());
}

#[test]
fn sound_never_drifts() {
    for (fps, rate) in
        [(60.0, 48_000), (59.94, 48_000), (24_000.0 / 1001.0, 48_000), (7.0, 44_100), (1000.0, 48_000)]
    {
        let mut sum = 0;
        for frame in 0..5_000 {
            sum += sound_samples(frame, rate, fps);
            let exact = (frame + 1) as f64 * f64::from(rate) / fps;
            assert!((sum as f64 - exact).abs() <= 0.5 + 1e-6, "{fps}: {sum} {exact}");
        }
    }
    assert!((0..300).all(|frame| sound_samples(frame, 48_000, 60.0) == 800));
}

/// Both sides in Rust, over a real link. Run with `--release --ignored --nocapture`.
#[test]
#[ignore = "a measurement"]
fn time_600_pictures() {
    use std::time::Instant;
    const FRAMES: u64 = 600;
    let data = tempfile::tempdir().unwrap();
    let core = std::sync::Arc::new(common::Core::default());
    let _server = core.start(data.path());
    let ring = Ring::create(&data.path().join("link"), RingShape { width: 1920, height: 1080, slots: SLOTS })
        .unwrap();
    let mut game = RingWriter::open(ring.info().clone()).unwrap();
    let source = body_of(1, ring.info().picture_bytes());
    let mut pixels = Vec::new();
    let start = Instant::now();
    let (mut writing, mut reading) = (0.0, 0.0);
    for frame in 0..FRAMES {
        let at = Instant::now();
        let slot = game.write(frame, &source).unwrap().unwrap();
        writing += at.elapsed().as_secs_f64();
        let at = Instant::now();
        ring.read(slot, frame, &mut pixels).unwrap();
        reading += at.elapsed().as_secs_f64();
        game.freed(ring.info().generation, slot);
    }
    assert!(pixels == source);
    let each = |seconds: f64| seconds * 1000.0 / FRAMES as f64;
    println!(
        "600 pictures, one after the other: {:.2} s, write {:.2} ms, read {:.2} ms each",
        start.elapsed().as_secs_f64(),
        each(writing),
        each(reading)
    );
}
