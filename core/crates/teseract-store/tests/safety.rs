//! Nothing that was recorded may get lost, whatever breaks around it. Each test is a sequence that once lost
//! something or came close.
#![allow(clippy::unwrap_used, clippy::panic)]

mod common;

use std::fs;
use std::path::{Path, PathBuf};

use common::*;
use serde_json::json;
use teseract_core::*;
use teseract_store::*;

/// Where each block of a `.tsr` file begins: header, payload.
fn blocks(path: &Path) -> Vec<(usize, usize)> {
    let bytes = fs::read(path).unwrap();
    let mut all = Vec::new();
    let mut at = 16;
    while bytes.get(at..at + 4) == Some(b"TBLK") {
        let stored = u32::from_le_bytes(bytes[at + 40..at + 44].try_into().unwrap()) as usize;
        all.push((at, stored));
        at += 52 + stored;
    }
    all
}

fn break_byte(path: &Path, at: usize) {
    let mut bytes = fs::read(path).unwrap();
    bytes[at] ^= 0x55;
    fs::write(path, bytes).unwrap();
}

#[test]
fn a_finished_recording_with_damage_can_still_be_read() {
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "a", 200, 4).id;
    let folder = store.place(Part::Recordings).join(id.to_string());
    for file in ["game.tsr", "summary.tsr"] {
        let path = folder.join(file);
        let (header, stored) = blocks(&path)[3];
        break_byte(&path, header + 52 + stored / 2);
        break_byte(&path, header + 7);
    }
    let read = readable(&store.read_game(id).unwrap());
    assert!(read.len() + 80 > expected_chunks(200).len());
    assert_eq!(read.last(), expected_chunks(200).last());
    let summary = store.read_summary(id).unwrap();
    assert_eq!(summary.gaps().unwrap(), [Gap { from_tick: 75, to_tick: 99 }]);
    check_ticks(&summary, 100..200, 4);
    assert_eq!(summary.entity_path(uuid(0), 0, 199, 1).unwrap().len(), 175);
}

#[test]
fn what_the_game_has_forgotten_is_not_cut_off() {
    let space = Space::new();
    let store = space.open();
    let (id, folder, saved) = interrupted(&store, "a");
    let path = folder.join("game.tsr");
    // The last mark is damaged, so the steps before it look like a write that did not get through.
    let (header, _) = *blocks(&path).last().unwrap();
    break_byte(&path, header + 54);
    let before = content(&folder);
    let asked = found(&store)[0].1;
    assert!(asked.step < saved.step);
    // The game goes on where it left off.
    assert_eq!(code(store.continue_recording(id, saved.step)), ErrorCode::Internal);
    assert!(content(&folder) == before);
    assert_eq!(store.recover_recording(id).unwrap().duration_ticks, 200);
    assert_eq!(all_chunks(&store.read_game(id).unwrap()), expected_chunks(200));
}

/// A recording of 200 ticks whose core stopped, with a write every 25 ticks.
fn interrupted(store: &Store, name: &str) -> (RecordingId, PathBuf, Position) {
    let writer = store.create_recording(new_recording(name)).unwrap();
    add(&writer, &start_state(0));
    record(&writer, 0..200, 4);
    let saved = writer.saved();
    assert_eq!(saved, writer.accepted());
    (writer.id(), store.place(Part::Recordings).join(writer.id().to_string()), saved)
}

/// Chunks that can still be read, going past what is damaged.
fn readable(game: &GameReader) -> Vec<Chunk> {
    let (mut next, mut all) = (0, Vec::new());
    loop {
        let more = game.chunks_from(next).unwrap();
        if more.list.is_empty() {
            return all;
        }
        next = more.next();
        all.extend(more.list);
    }
}

#[test]
fn damage_in_the_middle_costs_only_itself() {
    // The start state or the first names, one in the middle, the last tick; in a header, and in the data; going
    // on, and giving up.
    let places =
        [("game.tsr", 0), ("game.tsr", 3), ("summary.tsr", 0), ("summary.tsr", 3), ("summary.tsr", 7)];
    for (file, number) in places {
        for (in_header, goes_on) in [(true, true), (true, false), (false, true), (false, false)] {
            let what = format!("{file} {number}, header: {in_header}, goes on: {goes_on}");
            let space = Space::new();
            let store = space.open();
            let (id, folder, saved) = interrupted(&store, "a");
            let path = folder.join(file);
            let (header, stored) = blocks(&path)[number];
            break_byte(&path, if in_header { header + 10 } else { header + 52 + stored / 2 });
            let before = fs::read(&path).unwrap();

            let info = if goes_on {
                let mut writer = store.continue_recording(id, saved.step).unwrap();
                assert_eq!(writer.accepted(), saved, "{what}: the game has forgotten these steps");
                record(&writer, 200..230, 4);
                writer.finish().unwrap()
            } else {
                store.recover_recording(id).unwrap()
            };
            assert_eq!(info.duration_ticks, if goes_on { 230 } else { 200 }, "{what}");
            assert!(fs::read(&path).unwrap().starts_with(&before), "{what}: nothing is cut off");

            let all = expected_chunks(info.duration_ticks);
            let read = readable(&store.read_game(id).unwrap());
            let summary = store.read_summary(id).unwrap();
            let there: Vec<_> =
                (0..info.duration_ticks).filter(|&t| summary.at(t).unwrap().is_some()).collect();
            if file == "game.tsr" {
                assert!(read.len() < all.len() && read.len() + 80 > all.len(), "{what}: {}", read.len());
                assert_eq!(read.last(), all.last(), "{what}");
                assert!(read.iter().all(|chunk| all.contains(chunk)), "{what}");
                assert_eq!(there.len() as u64, info.duration_ticks);
                assert_eq!(store.read_game(id).unwrap().gaps().unwrap().len(), 1, "{what}");
            } else {
                let from = number as u64 * 25;
                let gap = Gap { from_tick: from, to_tick: from + 24 };
                assert_eq!(summary.gaps().unwrap(), [gap], "{what}");
                // The camera of someone who follows the player stays near.
                assert!(summary.recorder(from + 5).unwrap().is_some());
                assert_eq!(summary.entity(uuid(0), from + 5).unwrap(), None);
                assert_eq!(summary.entity_spans(uuid(0)).len(), 1, "{what}: it was there all the time");
                assert_eq!(read, all, "{what}");
                assert_eq!(there.len() as u64, info.duration_ticks - 25, "{what}");
                for &t in &there {
                    assert_eq!(
                        sorted(summary.at(t).unwrap().unwrap()),
                        sorted(tick(t, 4)),
                        "{what}: tick {t}"
                    );
                }
            }
        }
    }
}

#[test]
fn one_broken_recording_does_not_hold_up_the_others() {
    let space = Space::new();
    let store = space.open();
    let (bad, folder, _) = interrupted(&store, "bad");
    let (good, _, saved) = interrupted(&store, "good");
    break_byte(&folder.join("game.tsr"), 3);
    drop(store);
    let store = space.open();
    let listed = found(&store);
    assert!(listed.contains(&(good, saved)));
    // Everything in the file can still be read, so nothing of it is lost.
    let info = store.recover_recording(bad).unwrap();
    assert_eq!((info.state, info.duration_ticks), (RecordingState::Recovered, 200));
    assert_eq!(readable(&store.read_game(bad).unwrap()), expected_chunks(200));
    store.recover_recording(good).unwrap();
}

#[test]
fn a_file_that_is_nothing_like_ours_is_left_alone() {
    let space = Space::new();
    let store = space.open();
    let (id, folder, _) = interrupted(&store, "bad");
    let (good, _, saved) = interrupted(&store, "good");
    fs::write(folder.join("game.tsr"), noise(5, 9000)).unwrap();
    assert!(found(&store).contains(&(good, saved)));
    let info = store.recover_recording(id).unwrap();
    assert_eq!((info.state, info.duration_ticks), (RecordingState::Recovered, 200));
    check_ticks(&store.read_summary(id).unwrap(), 0..200, 4);
    assert!(fs::read(folder.join("game.tsr")).unwrap() == noise(5, 9000));
}

#[test]
fn only_one_can_have_a_recording() {
    for round in 0..15 {
        let space = Space::new();
        let store = space.open();
        let (id, ..) = interrupted(&store, "a");
        let start = std::sync::Barrier::new(4);
        let results: Vec<_> = std::thread::scope(|scope| {
            let threads: Vec<_> = (0..4)
                .map(|n| {
                    let (store, start) = (&store, &start);
                    scope.spawn(move || {
                        start.wait();
                        if (n + round) % 2 == 0 {
                            store.recover_recording(id).map(|_| None)
                        } else {
                            store.continue_recording(id, 0).map(Some)
                        }
                    })
                })
                .collect();
            threads.into_iter().map(|thread| thread.join().unwrap()).collect()
        });
        assert_eq!(results.iter().filter(|result| result.is_ok()).count(), 1);
        let writer = results.into_iter().find_map(|result| result.ok().flatten());
        if let Some(mut writer) = writer {
            record(&writer, 200..210, 4);
            writer.finish().unwrap();
        }
        let ticks = store.recording(id).unwrap().duration_ticks;
        assert_eq!(all_chunks(&store.read_game(id).unwrap()), expected_chunks(ticks));
    }
}

#[test]
fn files_of_the_user_in_the_new_folder_stay() {
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "a", 50, 3).id;
    let away = space.outside("disk");
    let mine = away.join("내 메모.txt");
    let also = away.join(id.to_string()).join("notes/also mine.txt");
    let put = |_, _| {
        fs::create_dir_all(also.parent().unwrap()).unwrap();
        fs::write(&mine, "mine").unwrap();
        fs::write(&also, "mine").unwrap();
    };
    store.move_part(Part::Recordings, Some(&away), put).unwrap();
    assert_eq!(fs::read(&mine).unwrap(), b"mine");
    assert_eq!(fs::read(&also).unwrap(), b"mine");
    assert_eq!(store.recording(id).unwrap().id, id);
}

#[test]
fn a_move_that_fails_leaves_files_of_the_user() {
    let space = Space::new();
    let store = space.open();
    let export = store.new_export_files("movie", &["mp4", "txt"]).unwrap();
    fs::write(&export.paths()[0], noise(1, 3 << 20)).unwrap();
    fs::write(&export.paths()[1], "ours").unwrap();
    drop(export);
    let away = space.outside("disk");
    // The user saves something under a name that is about to be copied.
    let mine = away.join("movie.txt");
    let mut once = false;
    let result = store.move_part(Part::Exports, Some(&away), |_, _| {
        if !std::mem::replace(&mut once, true) {
            fs::write(&mine, "mine").unwrap();
        }
    });
    assert_eq!(fs::read(&mine).unwrap(), b"mine");
    assert_eq!(code(result), ErrorCode::InvalidArgument);
    let place = store.place(Part::Exports);
    assert_eq!(fs::read(place.join("movie.txt")).unwrap(), b"ours");
    assert_eq!(fs::read(place.join("movie.mp4")).unwrap(), noise(1, 3 << 20));
    assert!(!away.join("movie.mp4").exists());
}

/// Makes a recording that was cancelled but did not get into the trash, and keeps it from getting there.
#[cfg(unix)]
fn block_trash(space: &Space, _: &Path) -> impl Drop {
    use std::os::unix::fs::PermissionsExt;
    struct Open(PathBuf);
    impl Drop for Open {
        fn drop(&mut self) {
            fs::set_permissions(&self.0, fs::Permissions::from_mode(0o700)).unwrap();
        }
    }
    let trash = space.folder().path().join("trash");
    fs::set_permissions(&trash, fs::Permissions::from_mode(0o500)).unwrap();
    Open(trash)
}

/// Windows does not rename a folder with an open file.
#[cfg(windows)]
fn block_trash(_: &Space, recording: &Path) -> impl Drop {
    struct Open(#[allow(dead_code)] fs::File);
    impl Drop for Open {
        fn drop(&mut self) {}
    }
    Open(fs::File::open(recording.join("game.tsr")).unwrap())
}

#[test]
fn a_cancelled_recording_that_cannot_move_does_not_stop_the_core() {
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "oops", 20, 1).id;
    let other = recording(&store, "good", 20, 1).id;
    let folder = store.place(Part::Recordings).join(id.to_string());
    drop(store);
    let info = fs::read_to_string(folder.join("info.json")).unwrap();
    fs::write(folder.join("info.json"), info.replace("finished", "cancelled")).unwrap();
    let block = block_trash(&space, &folder);
    let store = space.try_open().unwrap();
    assert!(store.recording(other).is_ok());
    drop(block);
    // Later it goes by itself.
    assert_eq!(store.recordings().unwrap().items.iter().map(|info| info.id).collect::<Vec<_>>(), [other]);
    let item = store.trash().unwrap().items.remove(0);
    assert_eq!(item.recording_id, Some(id));
    store.restore(item.id).unwrap();
    assert_eq!(store.recording(id).unwrap().state, RecordingState::Finished);
}

#[test]
fn login_data_never_gets_into_the_file() {
    let space = Space::new();
    let store = space.open();
    let profiles = json!({"26.4": {
        "java": "/usr/bin/java",
        "jvm_args": ["-Xmx4G", "-Dsome.auth.token=SECRET1", "-XstartOnFirstThread"],
        "class_path": ["/libs/session-tokens.jar"],
        "game_args": ["--gameDir", "/g", "--accessToken", "SECRET2", "--username=SECRET3", "--UUID", "SECRET4",
            "--width", "800"],
        "command": "java -cp x Main --accessToken SECRET5 --demo",
        "accessToken": "SECRET6",
        "nested": [{"client_secret": {"a": "SECRET7"}, "keep": 1}],
        "login_args_removed": 0,
    }});
    store.save_game_profiles(&profiles).unwrap();
    let text = fs::read_to_string(space.folder().path().join("game-profiles.json")).unwrap();
    assert!(!text.contains("SECRET"), "{text}");
    let kept: serde_json::Value = store.game_profiles().unwrap().unwrap();
    let kept = &kept["26.4"];
    assert_eq!(kept["jvm_args"], json!(["-Xmx4G", "-XstartOnFirstThread"]));
    assert_eq!(kept["game_args"], json!(["--gameDir", "/g", "--width", "800"]));
    assert_eq!(kept["class_path"], profiles["26.4"]["class_path"]);
    assert_eq!((&kept["nested"], &kept["login_args_removed"]), (&json!([{"keep": 1}]), &json!(0)));
}

#[cfg(unix)]
#[test]
fn a_recording_behind_a_link_moves_too() {
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "a", 30, 2).id;
    let folder = store.place(Part::Recordings).join(id.to_string());
    let real = space.outside("elsewhere");
    fs::rename(&folder, &real).unwrap();
    std::os::unix::fs::symlink(&real, &folder).unwrap();
    assert!(store.recording(id).is_ok());
    let before = content(&real);
    let away = space.outside("disk");
    store.move_part(Part::Recordings, Some(&away), |_, _| ()).unwrap();
    assert_eq!(all_chunks(&store.read_game(id).unwrap()), expected_chunks(30));
    assert!(content(&real) == before, "what the link points to is not ours to remove");
    assert!(folder.symlink_metadata().is_err());

    // A link to a disk that is not there: better no move than a recording that is gone from the list.
    let other = recording(&store, "b", 5, 1).id;
    let link = away.join(other.to_string());
    fs::rename(&link, space.outside("unplugged")).unwrap();
    std::os::unix::fs::symlink(space.outside("nowhere"), &link).unwrap();
    assert_eq!(code(store.move_part(Part::Recordings, None, |_, _| ())), ErrorCode::NotFound);
    assert_eq!(store.place(Part::Recordings), away);
    assert!(store.recording(id).is_ok());
}

#[test]
fn a_disk_that_is_lost_for_good_can_be_given_up() {
    let space = Space::new();
    let store = space.open();
    let old = recording(&store, "old", 5, 1).id;
    store.need_pack(old, PACKS[0]).unwrap();
    add_pack(&store, old, PACKS[0], &noise(1, 5000)).unwrap();
    let away = space.outside("disk");
    store.move_part(Part::Recordings, Some(&away), |_, _| ()).unwrap();
    let gone = space.outside("gone");
    fs::rename(&away, &gone).unwrap();
    assert_eq!(code(store.recordings()), ErrorCode::NotFound);
    let settings = store.set_setting("recordings_dir", &json!("")).unwrap();
    assert_eq!(settings.recordings_dir, None);
    assert_eq!(store.given_up(), [(Part::Recordings, away.clone())], "nobody forgets where they are");
    let new = recording(&store, "new", 5, 1).id;
    assert_eq!(store.moves_to_do().unwrap(), []);
    store.empty_trash().unwrap();
    drop(store);
    let store = space.open();
    assert_eq!(store.recordings().unwrap().items.len(), 1);
    assert_eq!(store.given_up(), [(Part::Recordings, away.clone())]);
    // The disk turns up after all: both together, and the pack is still there.
    fs::rename(&gone, &away).unwrap();
    store.set_setting("recordings_dir", &json!(away)).unwrap();
    assert_eq!(store.given_up(), []);
    assert_eq!(store.recordings().unwrap().items.len(), 2);
    assert!(store.recording(new).is_ok());
    store.open_pack(PACKS[0]).unwrap();
}

#[test]
fn a_disk_with_videos_that_is_given_up_is_not_one_with_recordings() {
    let space = Space::new();
    let store = space.open();
    let away = space.outside("disk");
    store.move_part(Part::Exports, Some(&away), |_, _| ()).unwrap();
    fs::rename(&away, space.outside("gone")).unwrap();
    store.set_setting("exports_dir", &json!("")).unwrap();
    assert_eq!(store.given_up(), [(Part::Exports, away)]);
}

#[test]
fn a_folder_without_its_mark_can_be_chosen_again() {
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "a", 5, 1).id;
    let away = space.outside("disk");
    store.move_part(Part::Recordings, Some(&away), |_, _| ()).unwrap();
    fs::remove_file(away.join(".teseract-folder")).unwrap();
    assert_eq!(code(store.recordings()), ErrorCode::NotFound);
    store.set_setting("recordings_dir", &json!("")).unwrap();
    store.set_setting("recordings_dir", &json!(away)).unwrap();
    assert!(store.recording(id).is_ok());
}

#[test]
fn an_export_does_not_go_on_in_a_folder_that_moved_away() {
    let space = Space::new();
    let store = space.open();
    let paths = store.new_export_files("a", &["mp4"]).unwrap().paths().to_vec();
    drop(store.continue_export(paths.clone()).unwrap());
    store.move_part(Part::Exports, Some(&space.outside("disk")), |_, _| ()).unwrap();
    assert_eq!(code(store.continue_export(paths)), ErrorCode::NotFound);
}

#[test]
fn a_missing_disk_is_never_given_up_by_itself() {
    let space = Space::new();
    let store = space.open();
    recording(&store, "a", 5, 1);
    let away = space.outside("disk");
    store.move_part(Part::Recordings, Some(&away), |_, _| ()).unwrap();
    fs::rename(&away, space.outside("gone")).unwrap();
    // Someone deletes the settings file while the disk is not connected.
    fs::write(space.folder().path().join("settings.toml"), "").unwrap();
    assert_eq!(store.moves_to_do().unwrap(), []);
}

#[test]
fn one_locked_item_does_not_keep_the_rest_of_the_trash() {
    let space = Space::new();
    let store = space.open();
    let ids: Vec<_> = (0..3).map(|n| recording(&store, &format!("{n}"), 10, 1).id).collect();
    let items: Vec<_> = ids.iter().map(|&id| store.trash_recording(id).unwrap()).collect();
    let mut folders: Vec<_> =
        items.iter().map(|item| space.folder().path().join("trash").join(item.id.to_string())).collect();
    folders.sort();
    let recording = folders[0].join("recording");
    #[cfg(unix)]
    let _block = {
        use std::os::unix::fs::PermissionsExt;
        // Nothing can be taken out of this folder.
        fs::set_permissions(&recording, fs::Permissions::from_mode(0o500)).unwrap();
        recording.clone()
    };
    #[cfg(windows)]
    let _block = fs::File::open(recording.join("game.tsr")).unwrap();
    let emptied = store.empty_trash().unwrap();
    assert!(folders[1..].iter().all(|folder| !folder.exists()));
    assert_eq!(emptied.items + emptied.left, 3);
    assert!(emptied.items >= 2);
    #[cfg(unix)]
    for path in fs::read_dir(space.folder().path().join("trash")).unwrap() {
        use std::os::unix::fs::PermissionsExt;
        fs::set_permissions(path.unwrap().path().join("recording"), fs::Permissions::from_mode(0o700))
            .unwrap();
    }
}

#[test]
fn the_history_in_the_file_keeps_its_limit() {
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "a", 5, 1).id;
    let step = |n: u64| HistoryEntry {
        by: Actor::Human,
        at: Timestamp::now(),
        turn_id: TurnId::random(),
        action: format!("{n}"),
        undone: n >= 600,
        change: json!({"number": n}),
    };
    let mine = Scene { history: (0..610).map(step).collect(), ..scene(id, "s") };
    store.create_scene(&mine).unwrap();
    assert_eq!(store.scene(mine.id).unwrap().history, mine.history[110..]);
    store.save_scene(&mine).unwrap();
    assert_eq!(store.scene(mine.id).unwrap().history, mine.history[110..]);
    fs::write(space.folder().path().join("settings.toml"), "[advanced]\nhistory_limit = 7\n").unwrap();
    store.save_scene(&mine).unwrap();
    assert_eq!(store.scene(mine.id).unwrap().history, mine.history[603..]);
}

#[test]
fn a_broken_settings_file_costs_no_history() {
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "a", 5, 1).id;
    let step = |n: u64| HistoryEntry {
        by: Actor::Human,
        at: Timestamp::now(),
        turn_id: TurnId::random(),
        action: format!("{n}"),
        undone: false,
        change: json!({"number": n}),
    };
    let mine = Scene { history: (0..900).map(step).collect(), ..scene(id, "s") };
    for text in ["[advanced]\nhistory_limit = = 2000\n", "[advanced]\nhistory_limit = \"2000\"\n"] {
        fs::write(space.folder().path().join("settings.toml"), text).unwrap();
        let _ = store.create_scene(&mine);
        store.save_scene(&mine).unwrap();
        assert_eq!(store.scene(mine.id).unwrap().history.len(), 900, "{text}");
    }
}

#[test]
fn joined_exports_get_a_number_like_new_ones() {
    let space = Space::new();
    let store = space.open();
    let export = |name: &str, extensions: &[&str], text: &str| {
        let export = store.new_export_files(name, extensions).unwrap();
        export.paths().iter().for_each(|path| fs::write(path, text).unwrap());
    };
    let away = space.outside("disk");
    export("Intro", &["mp4", "json"], "first");
    export("same", &["mp4"], "same");
    store.move_part(Part::Exports, Some(&away), |_, _| ()).unwrap();
    let gone = space.outside("gone");
    fs::rename(&away, &gone).unwrap();
    store.set_setting("exports_dir", &json!("")).unwrap();
    export("Intro", &["mp4", "json"], "second");
    export("other", &["mp4"], "other");
    export("same", &["mp4"], "same");
    let pictures = store.new_export_folder("shot").unwrap().paths()[0].clone();
    fs::write(pictures.join("0.png"), "here").unwrap();
    fs::create_dir(gone.join("shot")).unwrap();
    fs::write(gone.join("shot/0.png"), "there").unwrap();
    fs::rename(&gone, &away).unwrap();
    store.move_part(Part::Exports, Some(&away), |_, _| ()).unwrap();
    let read = |name: &str| fs::read_to_string(away.join(name)).unwrap();
    for (name, text) in [
        ("Intro.mp4", "first"),
        ("Intro.json", "first"),
        ("Intro-2.mp4", "second"),
        ("Intro-2.json", "second"),
        ("other.mp4", "other"),
        ("same.mp4", "same"),
        ("shot/0.png", "there"),
        ("shot-2/0.png", "here"),
    ] {
        assert_eq!(read(name), text, "{name}");
    }
    assert!(!away.join("same-2.mp4").exists());
    let home = space.folder().path().join("exports");
    assert!(!home.exists() || content(&home).is_empty());
}

#[test]
fn a_recording_that_is_in_both_folders_is_never_overwritten() {
    let space = Space::new();
    let store = space.open();
    let ids = [recording(&store, "a", 20, 1).id, recording(&store, "b", 20, 1).id];
    let home = store.place(Part::Recordings);
    let away = space.outside("disk");
    store.move_part(Part::Recordings, Some(&away), |_, _| ()).unwrap();
    // Both are in both places, and one was changed since.
    for id in ids {
        for (name, bytes) in content(&away.join(id.to_string())) {
            let path = home.join(id.to_string()).join(name);
            fs::create_dir_all(path.parent().unwrap()).unwrap();
            fs::write(path, bytes).unwrap();
        }
    }
    store.rename_recording(ids[0], "changed").unwrap();
    let moved = store.move_part(Part::Recordings, None, |_, _| ()).unwrap();
    assert_eq!(
        moved.left.iter().map(|left| left.path.clone()).collect::<Vec<_>>(),
        [away.join(ids[0].to_string())]
    );
    assert_eq!(store.recording(ids[0]).unwrap().name, "a");
    assert_eq!(store.recording(ids[1]).unwrap().name, "b");
    assert!(fs::read_to_string(moved.left[0].path.join("info.json")).unwrap().contains("changed"));
    assert!(!away.join(ids[1].to_string()).exists());
    assert_eq!(store.left_behind(), [away]);
}

#[test]
fn a_damaged_version_number_is_not_a_newer_teseract() {
    for file in ["game.tsr", "summary.tsr", "jumps.tsr"] {
        let space = Space::new();
        let store = space.open();
        let (id, folder, saved) = interrupted(&store, "a");
        break_byte(&folder.join(file), 13);
        assert_eq!(found(&store), [(id, saved)], "{file}");
        assert_eq!(store.recover_recording(id).unwrap().duration_ticks, 200, "{file}");
        assert_eq!(readable(&store.read_game(id).unwrap()), expected_chunks(200));
        check_ticks(&store.read_summary(id).unwrap(), 0..200, 4);
    }
}

#[test]
fn a_deleted_recording_stays_in_the_trash_unless_the_same_one_is_back() {
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "a", 20, 1).id;
    let folder = store.place(Part::Recordings).join(id.to_string());
    let item = store.trash_recording(id).unwrap();
    let inside = space.folder().path().join("trash").join(item.id.to_string()).join("recording");
    // Another one with this id, such as from a backup of an earlier day.
    for (name, bytes) in content(&inside) {
        let path = folder.join(name);
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        fs::write(path, &bytes[..bytes.len() / 2]).unwrap();
    }
    drop(store);
    let store = space.open();
    assert_eq!(store.trash().unwrap().items, [item]);
    assert!(inside.join("game.tsr").exists());
}

/// Windows does not let go of a folder with an open file, so there this cannot be played.
#[cfg(unix)]
#[test]
fn a_disk_that_is_pulled_out_during_a_move_did_not_delete_everything() {
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "a", 200, 4).id;
    let (disk, gone, other) = (space.outside("disk"), space.outside("gone"), space.outside("other"));
    store.move_part(Part::Recordings, Some(&disk), |_, _| ()).unwrap();
    let mut calls = 0;
    let result = store.move_part(Part::Recordings, Some(&other), |_, _| {
        calls += 1;
        if calls == 4 {
            fs::rename(&disk, &gone).unwrap();
        }
    });
    assert_eq!(code(result), ErrorCode::NotFound);
    assert_eq!(store.place(Part::Recordings), disk);
    fs::rename(&gone, &disk).unwrap();
    assert_eq!(all_chunks(&store.read_game(id).unwrap()), expected_chunks(200));
    assert!(!other.exists());
    store.move_part(Part::Recordings, Some(&other), |_, _| ()).unwrap();
    assert_eq!(all_chunks(&store.read_game(id).unwrap()), expected_chunks(200));
}

/// The same folder by a path that does not look the same, even after links are followed. `None` if this system
/// has none, such as a Windows without its hidden shares.
fn other_path(path: &Path) -> Option<PathBuf> {
    let real = path.canonicalize().unwrap();
    let other = if cfg!(target_os = "macos") {
        Path::new("/System/Volumes/Data").join(real.strip_prefix("/").unwrap())
    } else {
        // `C:\\folder` as the share `\\\\localhost\\C$\\folder`.
        let text = real.to_str()?.strip_prefix(r"\\?\")?.replacen(':', "$", 1);
        PathBuf::from(format!(r"\\localhost\{text}"))
    };
    let is_other = other.is_dir() && other.canonicalize().unwrap() != real;
    is_other.then_some(other)
}

#[test]
fn a_folder_is_never_joined_with_itself() {
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "a", 50, 2).id;
    let export = store.new_export_files("movie", &["mp4"]).unwrap();
    fs::write(&export.paths()[0], "video").unwrap();
    drop(export);
    let around = space.outside("around");
    let (disk, videos) = (around.join("disk"), space.outside("videos"));
    store.move_part(Part::Recordings, Some(&disk), |_, _| ()).unwrap();
    store.move_part(Part::Exports, Some(&videos), |_, _| ()).unwrap();
    let Some(same) = other_path(&disk) else { return };
    // Marked, as if it had been a folder of recordings itself.
    fs::write(around.join(".teseract-folder"), "recordings").unwrap();
    let before = (content(&around), content(&videos));
    let above = same.parent().unwrap().to_path_buf();
    for bad in [&same, &same.join("new"), &above, &other_path(&videos).unwrap().join("new")] {
        let result = store.move_part(Part::Recordings, Some(bad), |_, _| ());
        assert!((content(&around), content(&videos)) == before, "{}", bad.display());
        assert_eq!(code(result), ErrorCode::InvalidArgument, "{}", bad.display());
        assert_eq!(store.place(Part::Recordings), disk);
    }
    let same = other_path(&videos).unwrap();
    assert_eq!(code(store.move_part(Part::Exports, Some(&same), |_, _| ())), ErrorCode::InvalidArgument);
    assert!(content(&videos) == before.1);
    assert_eq!(all_chunks(&store.read_game(id).unwrap()), expected_chunks(50));
    let location = fs::read_to_string(space.folder().path().join("location.toml")).unwrap();
    assert!(!location.contains("moves"), "{location}");
}

#[test]
fn packs_stay_while_a_recording_cannot_be_seen() {
    for way in 0..3 {
        let space = Space::new();
        let store = space.open();
        let id = recording(&store, "a", 5, 1).id;
        add_pack(&store, id, PACKS[0], &noise(1, 5000)).unwrap();
        let (disk, gone) = (space.outside("disk"), space.outside("gone"));
        let home = store.place(Part::Recordings);
        let link = home.join(id.to_string());
        match way {
            // `location.toml` was deleted while the disk is away.
            0 => {
                store.move_part(Part::Recordings, Some(&disk), |_, _| ()).unwrap();
                fs::rename(&disk, &gone).unwrap();
                fs::remove_file(space.folder().path().join("location.toml")).unwrap();
            }
            // The recording is a link, or the whole folder is one, and what is behind it is away.
            1 => {
                fs::rename(&link, &gone).unwrap();
                link_folder(&disk, &link);
            }
            _ => {
                fs::rename(&home, &gone).unwrap();
                link_folder(&disk, &home);
            }
        }
        drop(store);
        // With a folder that is a dead link, a core does not start; then nothing is deleted either.
        if let Ok(store) = space.try_open() {
            let _ = store.empty_trash();
        }
        assert!(space.folder().path().join("packs").join(PACKS[0]).exists(), "{way}");
    }
}

fn link_folder(to: &Path, link: &Path) {
    #[cfg(unix)]
    std::os::unix::fs::symlink(to, link).unwrap();
    #[cfg(windows)]
    std::os::windows::fs::symlink_dir(to, link).unwrap();
}

#[test]
fn a_recording_behind_a_dead_link_stays_in_the_trash() {
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "a", 5, 1).id;
    let (disk, gone) = (space.outside("disk"), space.outside("gone"));
    let link = store.place(Part::Recordings).join(id.to_string());
    fs::rename(&link, &disk).unwrap();
    link_folder(&disk, &link);
    let item = store.trash_recording(id).unwrap();
    fs::rename(&disk, &gone).unwrap();
    drop(store);
    drop(space.open());
    fs::rename(&gone, &disk).unwrap();
    let store = space.open();
    store.restore(item.id).unwrap();
    assert_eq!(all_chunks(&store.read_game(id).unwrap()), expected_chunks(5));
}

#[test]
fn json_is_copied_again_whatever_its_time_says() {
    let space = Space::new();
    let store = space.open();
    let export = store.new_export_files("a", &["json", "mp4"]).unwrap();
    let [json, video] = export.paths() else { unreachable!() };
    fs::write(json, vec![b'1'; 2 << 20]).unwrap();
    fs::write(video, noise(1, 2 << 20)).unwrap();
    let json = json.clone();
    drop(export);
    let away = space.outside("disk");
    let mut once = false;
    store
        .move_part(Part::Exports, Some(&away), |_, _| {
            if away.join("a.mp4").exists() && !std::mem::replace(&mut once, true) {
                let time = fs::metadata(&json).unwrap().modified().unwrap();
                fs::write(&json, vec![b'2'; 2 << 20]).unwrap();
                fs::File::options().write(true).open(&json).unwrap().set_modified(time).unwrap();
            }
        })
        .unwrap();
    assert!(once && fs::read(away.join("a.json")).unwrap() == vec![b'2'; 2 << 20]);
}

#[test]
fn a_file_is_never_its_own_copy() {
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "a", 20, 1).id;
    let home = store.place(Part::Recordings);
    let away = space.outside("disk");
    store.move_part(Part::Recordings, Some(&away), |_, _| ()).unwrap();
    // Each file is in both folders, but there is only one of it, with two names.
    let (old, new) = (away.join(id.to_string()), home.join(id.to_string()));
    for name in content(&old).into_keys() {
        fs::create_dir_all(new.join(&name).parent().unwrap()).unwrap();
        fs::hard_link(old.join(&name), new.join(&name)).unwrap();
    }
    let moved = store.move_part(Part::Recordings, None, |_, _| ()).unwrap();
    assert_eq!(moved.left.len(), 1);
    assert_eq!(moved.left[0].path, old);
    assert!(content(&old) == content(&new));
}
