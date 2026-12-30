//! Stops the program at every single step of everything that changes files, also while it tidies up after the
//! stop before, and cuts recording files at every byte.
#![allow(clippy::unwrap_used, clippy::panic)]

use std::collections::BTreeMap;
use std::path::{Path, PathBuf};

use teseract_core::*;

use crate::block::FileKind;
use crate::common::*;
use crate::files::{Fault, crash};
use crate::recordings::file_name;
use crate::writer::{Keep, Position, RecordingFiles, saved_position};
use crate::*;

/// Runs `action` again and again, each time stopping one step later, until it gets through. After every stop a
/// new core starts, is itself stopped after `again` steps, and starts once more. `check` sees the result, and
/// whether `action` got through. Returns how many places there were to stop.
fn stop_everywhere<T, R: std::fmt::Debug>(
    setup: impl Fn(&Space, &Store) -> T,
    action: impl Fn(&Store, &T) -> Result<R, Error>,
    check: impl Fn(&Space, &Store, &T, bool),
) -> u32 {
    stop_again(&[None, Some(1), Some(3), Some(8)], setup, action, check)
}

fn stop_again<T, R: std::fmt::Debug>(
    again: &[Option<u32>],
    setup: impl Fn(&Space, &Store) -> T,
    action: impl Fn(&Store, &T) -> Result<R, Error>,
    check: impl Fn(&Space, &Store, &T, bool),
) -> u32 {
    let mut places = 0;
    for &again in again {
        for steps in 0..u32::MAX {
            let space = Space::new();
            let store = space.open();
            let made = setup(&space, &store);
            crash::after(steps);
            let result = action(&store, &made);
            let stopped = crash::stop();
            crash::went_wrong();
            if !stopped {
                result.unwrap();
            }
            drop(store);
            if let Some(again) = again {
                crash::after(again);
                let _ = space.try_open();
                crash::stop();
            }
            let store = space.open();
            check(&space, &store, &made, !stopped);
            assert_no_leftovers(space.folder().path());
            drop(store);
            if !stopped {
                places += steps;
                break;
            }
        }
    }
    places
}

fn assert_no_leftovers(folder: &Path) {
    for path in content(folder).keys() {
        assert!(!path.to_str().unwrap().contains(".tmp-"), "{}", path.display());
    }
}

/// A recording with markers, a pack, two scenes and a restart point.
fn full_recording(store: &Store, name: &str) -> (RecordingInfo, Vec<Scene>) {
    let id = recording(store, name, 30, 3).id;
    store.add_marker(id, marker(4, Some("x"))).unwrap();
    add_pack(store, id, PACKS[0], &noise(1, 5000)).unwrap();
    store.add_restart_point(id, 10, noise(2, 100)).unwrap();
    let scenes = vec![scene(id, "one"), scene(id, "two")];
    scenes.iter().for_each(|scene| store.create_scene(scene).unwrap());
    (store.recording(id).unwrap(), scenes)
}

fn check_recording(store: &Store, (info, scenes): &(RecordingInfo, Vec<Scene>)) {
    assert_eq!(store.recording(info.id).unwrap(), *info);
    assert_eq!(all_chunks(&store.read_game(info.id).unwrap()), expected_chunks(30));
    assert_eq!(store.read_game(info.id).unwrap().starts().len(), 2);
    check_ticks(&store.read_summary(info.id).unwrap(), 0..30, 3);
    assert_eq!(store.scenes(info.id).unwrap(), Listing { items: scenes.clone(), problems: vec![] });
    for pack in store.packs_of(info.id).unwrap() {
        store.open_pack(&pack).unwrap();
    }
}

#[test]
fn a_scene_is_the_old_one_or_the_new_one() {
    let changed =
        |scene: &Scene| Scene { name: "changed".repeat(100), in_point: Some(0.1 + 0.2), ..scene.clone() };
    let places = stop_everywhere(
        |_, store| full_recording(store, "a").1.remove(0),
        |store, scene| store.save_scene(&changed(scene)),
        |_, store, scene, done| {
            let now = store.scene(scene.id).unwrap();
            assert!(now == changed(scene) || (!done && now == *scene));
        },
    );
    assert!(places >= 3 * 4);
}

#[test]
fn a_new_recording_or_scene_is_there_or_not() {
    stop_everywhere(
        |_, store| full_recording(store, "a").0,
        |store, info| store.create_scene(&scene(info.id, "three")),
        |_, store, info, done| {
            let scenes = store.scenes(info.id).unwrap();
            assert!(scenes.problems.is_empty());
            assert!(scenes.items.len() == 3 || (!done && scenes.items.len() == 2));
        },
    );
    stop_everywhere(
        |_, _| (),
        |store, ()| store.create_recording(new_recording("a")).map(drop),
        |_, store, (), done| {
            let list = store.recordings().unwrap();
            assert!(list.problems.is_empty());
            assert!(list.items.len() == 1 || (!done && list.items.is_empty()));
            for info in list.items {
                assert_eq!(store.recover_recording(info.id).unwrap().state, RecordingState::Recovered);
            }
        },
    );
}

#[test]
fn a_marker_and_a_pack_and_a_restart_point() {
    stop_everywhere(
        |_, store| full_recording(store, "a"),
        |store, (info, _)| {
            store.add_marker(info.id, marker(9, None))?;
            store.add_restart_point(info.id, 20, noise(3, 100))?;
            add_pack(store, info.id, PACKS[1], &noise(9, 300_000))
        },
        |_, store, (info, _), done| {
            let now = store.recording(info.id).unwrap();
            assert!(now.markers.len() == 2 || (!done && now.markers.len() == 1));
            let packs = store.packs_of(info.id).unwrap();
            assert!(packs.len() == 2 || (!done && packs.len() == 1));
            store.open_pack(PACKS[0]).unwrap();
            // Whatever got there, the rest can follow.
            add_pack(store, info.id, PACKS[1], &noise(9, 300_000)).unwrap();
            store.open_pack(PACKS[1]).unwrap();
            let start = store.read_game(info.id).unwrap().best_start(25).unwrap().unwrap();
            assert!(start.tick == 20 || (!done && start.tick == 10));
            // One more goes in, whatever the stop left behind.
            store.add_restart_point(info.id, 24, noise(4, 100)).unwrap();
            let start = store.read_game(info.id).unwrap().best_start(25).unwrap().unwrap();
            assert_eq!((start.tick, start.data), (24, noise(4, 100)));
        },
    );
}

#[test]
fn recordings_that_move_away_are_all_there() {
    move_and_stop(Part::Recordings, false);
}

#[test]
fn recordings_that_come_back_are_all_there() {
    move_and_stop(Part::Recordings, true);
}

#[test]
fn exports_that_move_away_are_all_there() {
    move_and_stop(Part::Exports, false);
}

#[test]
fn exports_that_come_back_are_all_there() {
    move_and_stop(Part::Exports, true);
}

fn move_and_stop(part: Part, back: bool) {
    // The way back has many more steps. The way there covers a second start that is not stopped.
    let again: &[_] = if back { &[Some(4)] } else { &[None, Some(4)] };
    let places = stop_again(
        again,
        |space, store| {
            let all = [full_recording(store, "a")];
            let paths = store.new_export_files("영상", &["mp4", "json"]).unwrap();
            std::fs::write(&paths.paths()[0], vec![5; 1_100_000]).unwrap();
            std::fs::write(&paths.paths()[1], "camera").unwrap();
            drop(paths);
            if back {
                store.move_part(part, Some(&space.outside("disk")), |_, _| ()).unwrap();
                // This one is in the trash of the other disk.
                let extra = recording(store, "c", 3, 1).id;
                store.trash_recording(extra).unwrap();
            }
            (space.outside("disk"), all, store.place(part), content(&store.place(part)))
        },
        |store, (disk, ..)| store.move_part(part, if back { None } else { Some(disk) }, |_, _| ()),
        |space, store, (disk, all, before, files), done| {
            let after = store.place(part);
            assert!(after != *before || !done);
            let hidden = |all: BTreeMap<PathBuf, Vec<u8>>| -> BTreeMap<PathBuf, Vec<u8>> {
                all.into_iter().filter(|(path, _)| !path.starts_with(".teseract-folder")).collect()
            };
            assert!(hidden(content(&after)) == hidden(files.clone()));
            all.iter().for_each(|recording| check_recording(store, recording));
            assert_eq!(store.trash().unwrap().items.len(), usize::from(back));
            // The setting says the same, or the next start would move everything back.
            assert_eq!(store.moves_to_do().unwrap(), []);
            let inside = space.folder().path().join(part.setting().trim_end_matches("_dir"));
            let other = if after == *disk { inside } else { disk.clone() };
            let left: Vec<_> = if other.exists() { content(&other).into_keys().collect() } else { vec![] };
            assert!(left.is_empty(), "left behind: {left:?}");
            // And it can be tried again.
            if !done && after == *before {
                store.move_part(part, if back { None } else { Some(disk) }, |_, _| ()).unwrap();
                all.iter().for_each(|recording| check_recording(store, recording));
            }
        },
    );
    assert!(places > 30, "{places} places to stop");
}

/// The program stops at every step of a move, and when it starts again, the new disk is not connected.
fn without_the_disk(then: impl Fn(&Space, &Store, &Path, &(RecordingInfo, Vec<Scene>))) {
    for steps in 0..u32::MAX {
        let space = Space::new();
        let store = space.open();
        let made = full_recording(&store, "a");
        let (disk, gone) = (space.outside("disk"), space.outside("gone"));
        crash::after(steps);
        let result = store.move_part(Part::Recordings, Some(&disk), |_, _| ());
        let stopped = crash::stop();
        assert!(stopped || result.is_ok());
        drop(store);
        if disk.exists() {
            std::fs::rename(&disk, &gone).unwrap();
        }
        let store = space.open();
        let _ = store.recordings();
        drop(store);
        let back = || {
            if gone.exists() {
                std::fs::rename(&gone, &disk).unwrap();
            }
        };
        let store = space.open();
        if store.place(Part::Recordings) != disk {
            // It never got there. What was copied goes when the disk is back.
            check_recording(&store, &made);
            drop(store);
            back();
            let store = space.open();
            check_recording(&store, &made);
            assert!(!disk.exists() || content(&disk).is_empty());
        } else {
            back();
            then(&space, &store, &disk, &made);
        }
        if !stopped {
            return;
        }
    }
}

#[test]
fn an_old_list_never_deletes_what_is_used_now() {
    without_the_disk(|space, store, disk, made| {
        check_recording(store, made);
        let new = recording(store, "new", 5, 1).id;
        // Teseract is installed anew, and the disk is chosen again.
        for name in ["location.toml", "settings.toml"] {
            let _ = std::fs::remove_file(space.folder().path().join(name));
        }
        store.shared.folder().create_settings().unwrap();
        store.shared.set_places(Places::load(store.folder()).unwrap());
        store.move_part(Part::Recordings, Some(disk), |_, _| ()).unwrap();
        check_recording(store, made);
        assert!(store.recording(new).is_ok());
    });
}

#[test]
fn a_disk_that_leaves_after_a_move_can_be_given_up_and_chosen_again() {
    without_the_disk(|space, store, disk, made| {
        let away = space.outside("away again");
        std::fs::rename(disk, &away).unwrap();
        store.move_part(Part::Recordings, None, |_, _| ()).unwrap();
        // If the originals were still there, they are what counts now.
        if store.recording(made.0.id).is_ok() {
            check_recording(store, made);
        }
        assert_eq!(store.moves_to_do().unwrap(), []);
        let new = recording(store, "new", 5, 1).id;
        std::fs::rename(&away, disk).unwrap();
        store.move_part(Part::Recordings, Some(disk), |_, _| ()).unwrap();
        check_recording(store, made);
        assert!(store.recording(new).is_ok());
    });
}

#[test]
fn the_originals_go_when_the_disk_is_back() {
    without_the_disk(|space, store, disk, made| {
        check_recording(store, made);
        let _ = disk;
        let store = store.clone();
        let home = space.folder().path().join("recordings");
        // The list cannot be removed now. Then the move is not forgotten: later the list would be an old one.
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let lock = |mode| std::fs::set_permissions(disk, std::fs::Permissions::from_mode(mode)).unwrap();
            let count = || store.shared.places().file.moves.len();
            let before = count();
            lock(0o500);
            store.shared.repair_moves(None);
            lock(0o700);
            let has_list =
                content(disk).keys().any(|path| path.to_str().unwrap().starts_with(".teseract-copying"));
            assert_eq!(count(), if has_list { before } else { 0 });
        }
        // Any later start or move finds the disk and finishes.
        store.shared.repair_moves(None);
        assert!(!home.exists() || content(&home).is_empty());
        check_recording(&store, made);
    });
}

#[test]
fn a_folder_that_is_taken_over_stays_whole() {
    stop_everywhere(
        |space, store| {
            let made = full_recording(store, "a");
            store.move_part(Part::Recordings, Some(&space.outside("disk")), |_, _| ()).unwrap();
            // As if the Teseract folder were new.
            for name in ["location.toml", "settings.toml"] {
                std::fs::remove_file(space.folder().path().join(name)).unwrap();
            }
            store.shared.folder().create_settings().unwrap();
            store.shared.set_places(Places::load(store.folder()).unwrap());
            (made, space.outside("disk"))
        },
        |store, (_, disk)| store.move_part(Part::Recordings, Some(disk), |_, _| ()),
        |_, store, (made, disk), done| {
            assert_eq!(store.moves_to_do().unwrap(), []);
            if !done && store.place(Part::Recordings) != *disk {
                store.move_part(Part::Recordings, Some(disk), |_, _| ()).unwrap();
            }
            check_recording(store, made);
        },
    );
}

#[test]
fn an_original_that_changed_since_stays() {
    without_the_disk(|space, store, _, made| {
        let old = space.folder().path().join("recordings").join(made.0.id.to_string());
        let there = old.join("game.tsr").exists();
        if there {
            std::fs::write(old.join("mine.txt"), "mine").unwrap();
        }
        store.shared.repair_moves(None);
        // Whole, and not only the new file.
        assert_eq!((old.join("mine.txt").exists(), old.join("game.tsr").exists()), (there, there));
        assert_eq!(store.left_behind().len(), usize::from(there));
        check_recording(store, made);
    });
}

#[test]
fn giving_up_a_disk_is_done_or_not() {
    stop_everywhere(
        |space, store| {
            let made = full_recording(store, "a");
            let (disk, gone, other) = (space.outside("disk"), space.outside("gone"), space.outside("other"));
            store.move_part(Part::Recordings, Some(&disk), |_, _| ()).unwrap();
            std::fs::rename(&disk, &gone).unwrap();
            (made, disk, gone, other)
        },
        |store, (.., other)| store.move_part(Part::Recordings, Some(other), |_, _| ()),
        |_, store, (made, disk, gone, other), done| {
            let place = store.place(Part::Recordings);
            assert!(place == *other || (!done && place == *disk));
            let wish = store.settings().unwrap().settings.recordings_dir;
            assert_eq!(wish.as_ref(), Some(&place), "or the next start would look for the old disk");
            std::fs::rename(gone, disk).unwrap();
            store.move_part(Part::Recordings, Some(disk), |_, _| ()).unwrap();
            check_recording(store, made);
        },
    );
}

/// The recording is in its place or in the trash, whole, and nowhere twice.
fn check_once(store: &Store, made: &(RecordingInfo, Vec<Scene>), must_be: Option<bool>) {
    let trash = store.trash().unwrap();
    assert!(trash.problems.is_empty());
    let there = store.recording(made.0.id).is_ok();
    assert_eq!(trash.items.len(), usize::from(!there));
    assert!(must_be.is_none_or(|must| must == there));
    if !there {
        store.restore(trash.items[0].id).unwrap();
        assert!(store.trash().unwrap().items.is_empty());
    }
    check_recording(store, made);
}

#[test]
fn the_trash_loses_nothing() {
    stop_everywhere(
        |_, store| full_recording(store, "a"),
        |store, (info, _)| store.trash_recording(info.id),
        |_, store, made, done| check_once(store, made, done.then_some(false)),
    );
    stop_everywhere(
        |_, store| {
            let made = full_recording(store, "a");
            store.trash_recording(made.0.id).unwrap();
            made
        },
        |store, _| store.restore(store.trash()?.items[0].id),
        |_, store, made, done| check_once(store, made, done.then_some(true)),
    );
    // Back from another disk.
    stop_everywhere(
        |_, store| {
            let made = full_recording(store, "a");
            store.trash_recording(made.0.id).unwrap();
            made
        },
        |store, _| {
            crash::go_wrong(Fault::OtherDisk, 0, 1);
            store.restore(store.trash()?.items[0].id)
        },
        |_, store, made, done| check_once(store, made, done.then_some(true)),
    );
}

#[test]
fn a_scene_goes_and_returns_with_its_recording() {
    stop_everywhere(
        |_, store| full_recording(store, "a"),
        |store, (_, scenes)| store.trash_scene(scenes[0].id),
        |_, store, (info, scenes), done| {
            let there = store.scene(scenes[0].id).is_ok();
            assert!(!there || !done);
            assert_eq!(store.trash().unwrap().items.len(), usize::from(!there));
            if !there {
                store.restore(store.trash().unwrap().items[0].id).unwrap();
            }
            assert_eq!(store.scenes(info.id).unwrap().items, *scenes);
        },
    );
    stop_everywhere(
        |_, store| {
            let made = full_recording(store, "a");
            let item = store.trash_scene(made.1[0].id).unwrap();
            store.trash_recording(made.0.id).unwrap();
            (made, item.id)
        },
        |store, (_, item)| store.restore(*item),
        |_, store, (made, item), done| {
            if !done && store.scene(made.1[0].id).is_err() {
                store.restore(*item).unwrap();
            }
            assert!(store.trash().unwrap().items.is_empty());
            check_recording(store, made);
        },
    );
}

#[test]
fn exported_files_in_the_trash() {
    let files = |store: &Store| -> Vec<Vec<u8>> {
        let mut all: Vec<_> = content(&store.place(Part::Exports)).into_values().collect();
        all.retain(|bytes| !bytes.is_empty());
        all.sort();
        all
    };
    let mut wanted = [noise(1, 900), noise(2, 900), noise(3, 900)];
    wanted.sort();
    for back in [false, true] {
        stop_everywhere(
            |_, store| {
                let video = store.new_export_files("a", &["mp4", "json"]).unwrap();
                let pictures = store.new_export_folder("a").unwrap();
                let mut paths = video.paths().to_vec();
                paths.extend(pictures.paths().to_vec());
                std::fs::write(&paths[0], noise(1, 900)).unwrap();
                std::fs::write(&paths[1], noise(2, 900)).unwrap();
                std::fs::write(paths[2].join("0.png"), noise(3, 900)).unwrap();
                back.then(|| store.trash_export("a", &paths).unwrap());
                paths
            },
            |store, paths| {
                if back {
                    store.restore(store.trash()?.items[0].id).map(drop)
                } else {
                    store.trash_export("a", paths).map(drop)
                }
            },
            |_, store, _, done| {
                let items = store.trash().unwrap().items;
                assert!(!done || (files(store).is_empty() != back && items.is_empty() == back));
                // Whatever is in the trash comes back, next to what never left.
                items.iter().for_each(|item| drop(store.restore(item.id).unwrap()));
                assert!(files(store) == wanted);
            },
        );
    }
}

#[test]
fn emptying_never_leaves_half_a_recording() {
    stop_everywhere(
        |_, store| {
            let (a, b) = (full_recording(store, "a"), full_recording(store, "b"));
            store.trash_recording(a.0.id).unwrap();
            (a, b)
        },
        |store, _| store.empty_trash(),
        |_, store, (a, b), done| {
            check_recording(store, b);
            let left = store.trash().unwrap().items;
            assert!(!done || left.is_empty());
            for item in left {
                store.restore(item.id).unwrap();
                check_recording(store, a);
            }
        },
    );
}

#[test]
fn a_cancelled_recording_ends_up_in_the_trash_or_is_recovered() {
    stop_everywhere(
        |_, _| (),
        |store, ()| {
            // Everything up to here is as in other tests.
            let left = crash::pause();
            let mut writer = store.create_recording(new_recording("a")).unwrap();
            add(&writer, &start_state(0));
            record(&writer, 0..30, 3);
            crash::go_on(left);
            writer.cancel()
        },
        |_, store, (), done| {
            for (id, _) in found(store) {
                assert!(!done);
                store.recover_recording(id).unwrap();
            }
            for item in store.trash().unwrap().items {
                assert_eq!(store.restore(item.id).unwrap().items[0].name, "a");
            }
            let info = store.recordings().unwrap().items.remove(0);
            let state = if done { RecordingState::Finished } else { info.state };
            assert_eq!((info.state, info.duration_ticks), (state, 30));
            assert_ne!(info.state, RecordingState::Cancelled);
            assert_eq!(all_chunks(&store.read_game(info.id).unwrap()), expected_chunks(30));
        },
    );
}

#[test]
fn the_key_is_whole_or_not_there() {
    stop_everywhere(
        |_, _| (),
        |store, ()| store.key(),
        |space, store, (), _| {
            let key = store.key().unwrap();
            assert_eq!((key.len(), space.folder().read_key().unwrap()), (64, Some(key.clone())));
        },
    );
}

/// The files of a recording that was written in several rounds.
fn files_to_cut(store: &Store) -> (PathBuf, BTreeMap<PathBuf, Vec<u8>>, Vec<Position>) {
    let mut writer = store.create_recording(new_recording("a")).unwrap();
    let folder = store.place(Part::Recordings).join(writer.id().to_string());
    let mut saved = vec![Position::default()];
    add(&writer, &start_state(0));
    for round in 0..4 {
        for now in round * 3..round * 3 + 3 {
            chunks(now).iter().for_each(|chunk| add(&writer, chunk));
            step(&writer, StepData::Ticks(vec![(tick(now, 3), changes(now))])).unwrap();
        }
        step(&writer, StepData::RestartPoint { tick: round * 3 + 2, data: noise(round, 40) }).unwrap();
        writer.flush().unwrap();
        saved.push(writer.saved());
    }
    writer.finish().unwrap();
    let files = content(&folder);
    (folder, files, saved)
}

#[test]
fn a_recording_cut_at_any_byte_keeps_every_whole_write() {
    let space = Space::new();
    let store = space.open();
    let (folder, files, saved) = files_to_cut(&store);
    let id = files::name_of(&folder).parse().unwrap();
    for kind in [FileKind::Game, FileKind::Summary, FileKind::Jumps] {
        let whole = &files[Path::new(file_name(kind))];
        let mut best = 0;
        for length in 0..=whole.len() {
            let cut = || {
                for (name, bytes) in &files {
                    std::fs::write(folder.join(name), bytes).unwrap();
                }
                std::fs::write(folder.join(file_name(kind)), &whole[..length]).unwrap();
            };
            cut();
            // Takes turns, because every opening writes the files again. The length of the whole file is odd or
            // even, so its last two lengths have both.
            if length % 2 == whole.len() % 2 {
                // The game goes on after the last mark. It has forgotten everything before, so a summary that
                // is cut short does not set it back.
                let told = saved_position(&folder).unwrap();
                let now = RecordingFiles::open(&folder, Keep::WholeSteps).unwrap().saved();
                assert_eq!(told, now);
                let round = saved.iter().position(|round| *round == now).unwrap();
                assert!(round >= best, "more of the file never gives less");
                assert!(kind == FileKind::Game || round == 4);
                best = round;
                let game = store.read_game(id).unwrap();
                assert_eq!(all_chunks(&game), expected_chunks(12)[..now.chunks as usize]);
                assert!(game.starts().len() <= if round == 0 { 0 } else { 1 + round });
                let summary = store.read_summary(id).unwrap();
                let ticks = summary.known_ticks();
                assert!(ticks == now.ticks || (kind == FileKind::Summary && ticks < now.ticks));
                check_ticks(&summary, 0..ticks, 3);
            } else {
                // The game does not come back: every whole block stays, also of a write that did not get through.
                let now = saved_position(&folder).unwrap();
                drop(RecordingFiles::open(&folder, Keep::Everything).unwrap());
                let game = store.read_game(id).unwrap();
                let chunks = all_chunks(&game);
                assert_eq!(chunks, expected_chunks(12)[..chunks.len()]);
                assert!(chunks.len() as u64 >= now.chunks);
                assert_eq!(game.best_start(11).unwrap().is_some(), !chunks.is_empty());
                let ticks = store.read_summary(id).unwrap().known_ticks();
                assert!(ticks == 12 || kind == FileKind::Summary);
                check_ticks(&store.read_summary(id).unwrap(), 0..ticks, 3);
            }
        }
        assert_eq!(best, 4, "the whole file has all rounds");
    }
}

#[test]
fn a_reader_of_a_cut_file_sees_the_whole_writes_too() {
    // Nobody recovered it yet: the core waits for the game to come back.
    let space = Space::new();
    let store = space.open();
    let (folder, files, _) = files_to_cut(&store);
    let id = files::name_of(&folder).parse().unwrap();
    for kind in [FileKind::Game, FileKind::Summary] {
        let whole = &files[Path::new(file_name(kind))];
        for length in 0..=whole.len() {
            std::fs::write(folder.join(file_name(kind)), &whole[..length]).unwrap();
            let game = all_chunks(&store.read_game(id).unwrap());
            assert_eq!(game, expected_chunks(12)[..game.len()]);
            let summary = store.read_summary(id).unwrap();
            check_ticks(&summary, 0..summary.known_ticks(), 3);
        }
    }
}

#[test]
fn a_wrong_byte_costs_only_what_follows() {
    let space = Space::new();
    let store = space.open();
    let (folder, files, saved) = files_to_cut(&store);
    let id = files::name_of(&folder).parse().unwrap();
    for kind in [FileKind::Game, FileKind::Summary] {
        let whole = &files[Path::new(file_name(kind))];
        for at in (16..whole.len()).step_by(3) {
            let mut bytes = whole.clone();
            bytes[at] ^= 0x10;
            for (name, bytes) in &files {
                std::fs::write(folder.join(name), bytes).unwrap();
            }
            std::fs::write(folder.join(file_name(kind)), bytes).unwrap();
            let now = RecordingFiles::open(&folder, Keep::WholeSteps).unwrap().saved();
            // Only damage to the last mark itself looks like a write that did not get through.
            let last_mark = whole.windows(5).rposition(|bytes| bytes == b"TBLK\x04").unwrap_or(usize::MAX);
            let in_mark = (last_mark..last_mark.saturating_add(90)).contains(&at);
            assert!(now == saved[4] || (in_mark && now == saved[3]), "byte {at}");
            // Everything else that can be read is right, and at most one block is lost.
            let game = store.read_game(id).unwrap();
            let (mut next, mut read) = (0, 0);
            loop {
                let more = game.chunks_from(next).unwrap();
                if more.list.is_empty() {
                    break;
                }
                let place = more.first as usize;
                assert_eq!(more.list, expected_chunks(12)[place..place + more.list.len()]);
                next = more.next();
                read += more.list.len() as u64;
            }
            let summary = store.read_summary(id).unwrap();
            let there: Vec<u64> = (0..now.ticks).filter(|&t| summary.at(t).unwrap().is_some()).collect();
            there.iter().for_each(|&t| check_ticks(&summary, t..t + 1, 3));
            assert!(there.len() as u64 >= now.ticks - if kind == FileKind::Summary { 3 } else { 0 });
            assert!(read + if kind == FileKind::Game { 9 } else { 0 } >= now.chunks, "byte {at}: {read}");
            assert_eq!(read < now.chunks, !game.gaps().unwrap().is_empty(), "byte {at}");
        }
    }
}
