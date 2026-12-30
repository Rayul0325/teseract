//! Disks that do not write, do not read, or are elsewhere, and calls that come at the worst moment.
#![allow(clippy::unwrap_used, clippy::panic)]

use std::path::Path;
use std::rc::Rc;
use std::time::Duration;

use teseract_core::*;

use crate::block::FileKind;
use crate::common::*;
use crate::files::{Fault, crash};
use crate::recordings::file_name;
use crate::writer::{Batch, Keep, Position, RecordingFiles, saved_position};
use crate::*;

/// The ticks as one write brings them. Tick 0 comes with the start state.
fn batch(ticks: std::ops::Range<u64>) -> Batch {
    let mut list = if ticks.start == 0 { vec![start_state(0)] } else { Vec::new() };
    list.extend(ticks.clone().flat_map(chunks));
    let end = Position { step: ticks.end, chunks: expected_chunks(ticks.end).len() as u64, ticks: ticks.end };
    let jumps = vec![StartState { tick: ticks.end, data: noise(ticks.end, 50), next: end.chunks }];
    Batch { chunks: list, jumps, ticks: ticks.map(|now| (tick(now, 3), changes(now))).collect(), end }
}

/// Nothing new, only what is still waiting.
fn rest(end: u64) -> Batch {
    Batch { end: batch(0..end).end, ..Batch::default() }
}

/// An interrupted recording without anything in it, and its folder.
fn empty(store: &Store) -> (RecordingId, std::path::PathBuf) {
    let id = store.create_recording(new_recording("a")).unwrap().id();
    (id, store.place(Part::Recordings).join(id.to_string()))
}

fn check(store: &Store, id: RecordingId, ticks: u64) {
    let (info, position) = found(store).into_iter().find(|(found, _)| *found == id).unwrap();
    assert_eq!((info, position), (id, batch(0..ticks).end));
    assert_eq!(store.recover_recording(id).unwrap().duration_ticks, ticks);
    assert_eq!(all_chunks(&store.read_game(id).unwrap()), expected_chunks(ticks));
    check_ticks(&store.read_summary(id).unwrap(), 0..ticks, 3);
}

#[test]
fn what_the_disk_did_not_take_is_written_again() {
    // Game data, restart points, summary, mark: each waits for the one before.
    for fails_at in 0..4 {
        let space = Space::new();
        let store = space.open();
        let (id, folder) = empty(&store);
        let mut files = RecordingFiles::open(&folder, Keep::WholeSteps).unwrap();
        files.save(batch(0..3)).unwrap();
        let before = content(&folder);
        crash::go_wrong(Fault::Sync, fails_at, 1);
        files.save(batch(3..6)).unwrap_err();
        assert!(crash::went_wrong());
        assert_eq!(files.saved(), batch(0..3).end, "nothing is promised");
        // After a failure Linux forgets what it could not write, and the next try succeeds without it. So the
        // file must not count on it: the blocks are gone and will be written again.
        let kind = [FileKind::Game, FileKind::Jumps, FileKind::Summary, FileKind::Game][fails_at as usize];
        let now = std::fs::read(folder.join(file_name(kind))).unwrap();
        let was = &before[Path::new(file_name(kind))];
        if fails_at < 3 {
            assert!(now == *was);
        } else {
            let marks = |bytes: &[u8]| bytes.windows(5).filter(|w| *w == b"TBLK\x04").count();
            assert_eq!(marks(&now), marks(was));
        }

        files.save(rest(6)).unwrap();
        assert_eq!(files.saved(), batch(0..6).end);
        files.save(batch(6..9)).unwrap();
        drop(files);
        check(&store, id, 9);
        assert_eq!(store.read_game(id).unwrap().starts().len(), 4);
    }
}

#[test]
fn what_could_not_be_packed_is_packed_again() {
    let mut places = 0;
    for good in 0..20 {
        let space = Space::new();
        let store = space.open();
        let (id, folder) = empty(&store);
        let mut files = RecordingFiles::open(&folder, Keep::WholeSteps).unwrap();
        files.save(batch(0..3)).unwrap();
        crash::go_wrong(Fault::Pack, good, 1);
        let result = files.save(batch(3..6));
        if !crash::went_wrong() {
            result.unwrap();
            break;
        }
        places += 1;
        result.unwrap_err();
        assert_eq!(files.saved(), batch(0..3).end);
        files.save(batch(6..9)).unwrap();
        assert_eq!(files.saved(), batch(0..9).end);
        drop(files);
        check(&store, id, 9);
    }
    assert_eq!(places, 4);
}

#[test]
fn a_disk_that_cannot_be_read_changes_nothing() {
    let space = Space::new();
    let store = space.open();
    let (id, folder) = empty(&store);
    let mut files = RecordingFiles::open(&folder, Keep::WholeSteps).unwrap();
    (0..5).for_each(|n| files.save(batch(n * 3..n * 3 + 3)).unwrap());
    drop(files);
    let before = content(&folder);
    let mut places = 0;
    for goes_on in [true, false] {
        for good in 0..500 {
            crash::go_wrong(Fault::Read, good, 1);
            let result = if goes_on {
                store.continue_recording(id, 0).map(drop)
            } else {
                store.recover_recording(id).map(drop)
            };
            if !crash::went_wrong() {
                result.unwrap();
                break;
            }
            places += 1;
            assert!(goes_on || content(&folder) == before || result.is_ok(), "place {good}");
            if result.is_ok() {
                // Only restart points may fail without a word. They were read once more.
                let jumps = Path::new("jumps.tsr");
                assert!(content(&folder)[jumps].starts_with(&before[jumps]));
                assert!(!folder.join("old-jumps.tsr").exists());
                if goes_on { continue } else { break }
            }
            assert!(content(&folder) == before, "place {good}");
            assert_eq!(store.recording(id).unwrap().state, RecordingState::Recording);
        }
    }
    assert!(places > 40);
    check_ticks(&store.read_summary(id).unwrap(), 0..15, 3);
}

#[test]
fn nobody_waits_for_a_long_recording_to_be_read() {
    let space = Space::new();
    let store = space.open();
    let (id, folder) = empty(&store);
    RecordingFiles::open(&folder, Keep::WholeSteps).unwrap().save(batch(0..9)).unwrap();
    let calls = Rc::new(std::cell::Cell::new(0));
    let (shared, count) = (Arc::clone(&store.shared), Rc::clone(&calls));
    crash::on_read(Some(Rc::new(move || {
        count.set(count.get() + 1);
        assert!(try_lock(&shared.change).is_some(), "a scene could not be saved now");
    })));
    drop(store.continue_recording(id, 0).unwrap());
    store.recover_recording(id).unwrap();
    crash::on_read(None);
    assert!(calls.get() > 10);
}

/// Restores while a move is about to switch: the restore waits, and by then the place is another one.
#[test]
fn what_comes_back_during_a_move_goes_to_the_new_place() {
    for (from_outside, other_disk) in [(false, false), (true, false), (false, true), (true, true)] {
        let space = Space::new();
        let store = space.open();
        if from_outside {
            store.move_part(Part::Recordings, Some(&space.outside("first")), |_, _| ()).unwrap();
        }
        let ids = [recording(&store, "a", 20, 2).id, recording(&store, "b", 20, 2).id];
        let mine = scene(ids[0], "s");
        store.create_scene(&mine).unwrap();
        let single = store.trash_scene(mine.id).unwrap();
        let whole = store.trash_recording(ids[1]).unwrap();
        let away = space.outside("second");
        std::thread::scope(|scope| {
            let mut threads = Vec::new();
            let progress = |_, _| {
                // The second round holds the lock.
                if threads.is_empty() && try_lock(&store.shared.change).is_none() {
                    for item in [single.id, whole.id] {
                        let store = &store;
                        threads.push(scope.spawn(move || {
                            if other_disk {
                                crash::go_wrong(Fault::OtherDisk, 0, 1);
                            }
                            store.restore(item).unwrap();
                        }));
                    }
                    std::thread::sleep(Duration::from_millis(150));
                }
            };
            store.move_part(Part::Recordings, Some(&away), progress).unwrap();
        });
        let what = format!("from outside: {from_outside}, other disk: {other_disk}");
        assert_eq!(store.scene(mine.id).unwrap(), mine, "{what}");
        assert_eq!(all_chunks(&store.read_game(ids[1]).unwrap()), expected_chunks(20), "{what}");
        assert!(store.trash().unwrap().items.is_empty(), "{what}");
        assert!(away.join(ids[1].to_string()).exists(), "{what}");
    }
}

#[test]
fn things_come_back_from_another_disk_whole() {
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "a", 20, 2).id;
    let export = store.new_export_folder("shot").unwrap();
    std::fs::write(export.paths()[0].join("0.png"), "png").unwrap();
    let items = [store.trash_recording(id).unwrap(), store.trash_export("shot", export.paths()).unwrap()];
    for item in items {
        crash::go_wrong(Fault::OtherDisk, 0, 1);
        store.restore(item.id).unwrap();
        assert!(crash::went_wrong());
    }
    assert_eq!(all_chunks(&store.read_game(id).unwrap()), expected_chunks(20));
    assert_eq!(std::fs::read(export.paths()[0].join("0.png")).unwrap(), b"png");
    assert!(store.trash().unwrap().items.is_empty());
}

/// Every file of a recording that is one block after another, as `(header, end)`.
fn blocks(path: &Path) -> Vec<std::ops::Range<u64>> {
    let bytes = std::fs::read(path).unwrap();
    let (mut all, mut at) = (Vec::new(), 16);
    while bytes.get(at..at + 5).is_some_and(|b| b.starts_with(b"TBLK") && b[4] != 3) {
        let stored = u32::from_le_bytes(bytes[at + 40..at + 44].try_into().unwrap()) as usize;
        all.push(at as u64..(at + 52 + stored) as u64);
        at += 52 + stored;
    }
    all
}

#[test]
fn game_data_is_on_the_disk_before_its_mark() {
    let space = Space::new();
    let store = space.open();
    let (_, folder) = empty(&store);
    let mut files = RecordingFiles::open(&folder, Keep::WholeSteps).unwrap();
    // A step without a summary: only the game file gets something.
    let list = vec![start_state(0)];
    let end = Position { step: 1, chunks: 1, ticks: 0 };
    crash::go_wrong(Fault::Sync, 1, 1);
    files.save(Batch { chunks: list, end, ..Batch::default() }).unwrap_err();
    assert!(crash::went_wrong(), "the mark must have a sync of its own");
    assert_eq!(files.saved(), Position::default());
    files.save(Batch { end, ..Batch::default() }).unwrap();
    assert_eq!(files.saved(), end);
}

#[test]
fn restoring_never_loses_a_file_it_could_not_look_at() {
    for good in 0..40 {
        let space = Space::new();
        let store = space.open();
        let export = store.new_export_files("a", &["mp4", "json"]).unwrap();
        for (n, path) in (1..).zip(export.paths()) {
            std::fs::write(path, noise(n, 500)).unwrap();
        }
        let item = store.trash_export("a", export.paths()).unwrap();
        crash::go_wrong(Fault::ReadSmall, good, 1);
        let result = store.restore(item.id);
        let went_wrong = crash::went_wrong();
        if result.is_err() {
            store.restore(item.id).unwrap();
        }
        for (n, path) in (1..).zip(export.paths()) {
            assert!(std::fs::read(path).is_ok_and(|bytes| bytes == noise(n, 500)), "read {good}");
        }
        if !went_wrong {
            assert!(good > 2);
            return;
        }
    }
}

/// Three writes of three ticks each.
fn interrupted(store: &Store) -> (RecordingId, std::path::PathBuf) {
    let (id, folder) = empty(store);
    let mut files = RecordingFiles::open(&folder, Keep::WholeSteps).unwrap();
    (0..5).for_each(|n| files.save(batch(n * 3..n * 3 + 3)).unwrap());
    (id, folder)
}

#[test]
fn a_sector_that_can_never_be_read_costs_only_itself() {
    // Each block of each file, its header and its data.
    let count = |kind| {
        let space = Space::new();
        blocks(&interrupted(&space.open()).1.join(file_name(kind))).len()
    };
    for kind in [FileKind::Game, FileKind::Summary, FileKind::Jumps] {
        for (number, in_header) in (0..count(kind)).flat_map(|n| [(n, true), (n, false)]) {
            let space = Space::new();
            let store = space.open();
            let (id, folder) = interrupted(&store);
            let path = folder.join(file_name(kind));
            let block = blocks(&path)[number].clone();
            let place = if in_header { block.start..block.start + 9 } else { block.end - 3..block.end };
            let before = content(&folder);
            crash::bad_sector(Some((std::fs::metadata(&path).unwrap().len(), place)));
            let what = format!("{} {number}, header: {in_header}", file_name(kind));

            let mut tries = 1;
            let info = loop {
                match store.recover_recording(id) {
                    Ok(info) => break info,
                    Err(_) => tries += 1,
                }
                assert!(tries < 6, "{what}: it never ends");
            };
            assert_eq!(info.state, RecordingState::Recovered);
            assert_eq!(info.duration_ticks, 15, "{what}");
            if kind != FileKind::Jumps {
                assert!(tries > 2, "{what}: it may have been for once");
                let after = content(&folder);
                assert!(
                    before.iter().all(|(name, bytes)| name.ends_with("info.json") || after[name] == *bytes)
                );
            }
            let summary = store.read_summary(id).unwrap();
            let there = (0..15).filter(|&t| summary.at(t).unwrap().is_some()).count();
            assert_eq!(there, if kind == FileKind::Summary { 12 } else { 15 }, "{what}");
            let game = store.read_game(id).unwrap();
            assert!(game.best_start(14).unwrap().is_some(), "{what}");
            let (mut next, mut read) = (0, 0);
            loop {
                let more = game.chunks_from(next).unwrap();
                if more.list.is_empty() {
                    break;
                }
                next = more.next();
                read += more.list.len();
            }
            let all = expected_chunks(15).len();
            assert!(
                if kind == FileKind::Game { read + 9 >= all } else { read == all },
                "{what}: {read} of {all}"
            );
            crash::bad_sector(None);
        }
    }
}

#[test]
fn an_unreadable_recording_does_not_keep_the_others_on_a_failing_disk() {
    let space = Space::new();
    let store = space.open();
    let ids = [30, 40, 50].map(|ticks| recording(&store, &format!("{ticks}"), ticks, 2).id);
    let home = store.place(Part::Recordings);
    let bad = home.join(ids[1].to_string());
    let length = std::fs::metadata(bad.join("game.tsr")).unwrap().len();
    crash::bad_sector(Some((length, 100..110)));
    let away = space.outside("disk");
    let moved = store.move_part(Part::Recordings, Some(&away), |_, _| ()).unwrap();
    crash::bad_sector(None);
    assert_eq!(moved.left.len(), 1);
    assert_eq!(moved.left[0].path, bad);
    assert_eq!(store.recordings().unwrap().items.len(), 2);
    assert!(bad.join("summary.tsr").exists() && !away.join(ids[1].to_string()).exists());
    assert!(!home.join(ids[0].to_string()).exists());
    assert_eq!(store.left_behind(), std::slice::from_ref(&home));
    // Later, when it can be read after all, it joins the others.
    store.move_part(Part::Recordings, None, |_, _| ()).unwrap();
    assert_eq!(store.recordings().unwrap().items.len(), 3);
    assert!(store.left_behind().is_empty());

    // If nothing at all can be read, the disk is gone rather than broken, and nothing changes.
    crash::go_wrong(Fault::Read, 0, 1_000_000);
    store.move_part(Part::Recordings, Some(&away), |_, _| ()).unwrap_err();
    crash::went_wrong();
    assert_eq!(store.place(Part::Recordings), home);
    assert!(!away.exists() && store.left_behind().is_empty());
    assert_eq!(store.recordings().unwrap().items.len(), 3);

    // Restart points only save time. A recording does not stay behind for them, not even the last one.
    let jumps = home.join(ids[0].to_string()).join("jumps.tsr");
    store.add_restart_point(ids[0], 10, noise(1, 777)).unwrap();
    crash::bad_sector(Some((std::fs::metadata(&jumps).unwrap().len(), 0..5)));
    let moved = store.move_part(Part::Recordings, Some(&away), |_, _| ()).unwrap();
    crash::bad_sector(None);
    assert_eq!(moved, Moved::default());
    assert!(!home.exists());
    let game = store.read_game(ids[0]).unwrap();
    assert_eq!(all_chunks(&game), expected_chunks(30));
    store.add_restart_point(ids[0], 10, noise(1, 777)).unwrap();
}

#[test]
fn the_step_is_checked_against_the_mark_that_is_used() {
    // The last mark can be read when the step is checked, and not any more when the files are opened.
    let space = Space::new();
    let store = space.open();
    let (id, folder) = interrupted(&store);
    let path = folder.join("game.tsr");
    let reads = Rc::new(std::cell::Cell::new(0));
    let count = Rc::clone(&reads);
    crash::on_read(Some(Rc::new(move || count.set(count.get() + 1))));
    let step = saved_position(&folder).unwrap().step;
    let (first, mark) = (reads.take(), blocks(&path).pop().unwrap());
    let (count, file) = (Rc::clone(&reads), path.clone());
    crash::on_read(Some(Rc::new(move || {
        count.set(count.get() + 1);
        if count.get() == first + 1 {
            let mut bytes = std::fs::read(&file).unwrap();
            bytes[mark.end as usize - 1] ^= 1;
            std::fs::write(&file, bytes).unwrap();
        }
    })));
    let result = store.continue_recording(id, step).map(drop);
    crash::on_read(None);
    assert!(reads.get() > first);
    result.unwrap_err();
    assert_eq!(store.recover_recording(id).unwrap().duration_ticks, 15);
    check_ticks(&store.read_summary(id).unwrap(), 0..15, 3);
}

#[test]
fn a_place_by_another_path_is_not_cleaned_up() {
    // The old folder counts again, but by another path, while the move away from it is not wholly done.
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "a", 30, 2).id;
    let disk = space.outside("disk").join("inner");
    store.move_part(Part::Recordings, Some(&disk), |_, _| ()).unwrap();
    let same = std::path::Path::new("/System/Volumes/Data").join(
        space
            .outside("disk")
            .canonicalize()
            .unwrap()
            .strip_prefix("/")
            .unwrap_or(std::path::Path::new("none")),
    );
    if !same.is_dir() {
        return;
    }
    let other = space.outside("other");
    for steps in 0.. {
        crash::after(steps);
        let result = store.move_part(Part::Recordings, Some(&other), |_, _| ());
        crash::stop();
        if store.place(Part::Recordings) == other {
            result.unwrap_err();
            break;
        }
    }
    assert!(disk.join(id.to_string()).exists());
    let mut places = store.shared.places();
    places.set_place(Part::Recordings, &same.join("inner"), None);
    places.save().unwrap();
    store.shared.set_places(places);
    store.shared.repair_moves(None);
    assert_eq!(all_chunks(&store.read_game(id).unwrap()), expected_chunks(30));
}
