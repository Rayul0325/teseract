//! The Teseract folder: lock, private files, settings, moving to another disk. Spec 15.3 and 16.
#![allow(clippy::unwrap_used, clippy::panic)]

mod common;

use std::fs;
use std::path::{Path, PathBuf};

use common::*;
use serde_json::json;
use teseract_core::*;
use teseract_store::*;

#[test]
fn the_folder_of_this_user() {
    let path = DataFolder::of_this_user().unwrap().path().to_path_buf();
    let ending = if cfg!(windows) {
        r"AppData\Roaming\Teseract"
    } else if cfg!(target_os = "macos") {
        "Library/Application Support/Teseract"
    } else {
        ".local/share/teseract"
    };
    assert!(path.is_absolute() && path.ends_with(ending), "{}", path.display());
}

#[test]
fn everything_of_the_spec_has_its_place() {
    let space = Space::new();
    let store = space.open();
    store.key().unwrap();
    store.save_endpoint(&json!({"port": 1})).unwrap();
    store.save_game_profiles(&json!([])).unwrap();
    store.move_part(Part::Exports, Some(&space.outside("exports")), |_, _| ()).unwrap();
    let mut names: Vec<_> = fs::read_dir(space.folder().path())
        .unwrap()
        .map(|entry| entry.unwrap().file_name().into_string().unwrap())
        .collect();
    names.sort();
    let wanted = [
        "bin",
        "endpoint.json",
        "game-profiles.json",
        // Not in the spec's list: the records of videos being made.
        "jobs",
        "key",
        "location.toml",
        "lock",
        "packs",
        "recordings",
        "settings.toml",
        "thumbnails",
        "trash",
        "workers",
    ];
    assert_eq!(names, wanted);
}

#[test]
fn a_second_core_is_kept_out() {
    let space = Space::new();
    let store = space.open();
    assert!(space.folder().lock().unwrap().is_none());
    // As long as anything of the first one is alive.
    let writer = store.create_recording(new_recording("a")).unwrap();
    drop(store);
    assert!(space.folder().lock().unwrap().is_none());
    drop(writer);
    assert!(space.folder().lock().unwrap().is_some());
    // Reading the small files needs no lock.
    let _store = space.open();
    assert_eq!(space.folder().read_endpoint::<serde_json::Value>().unwrap(), None);
}

/// Fails unless only this user can read the file.
#[cfg(unix)]
fn assert_private(path: &Path) {
    use std::os::unix::fs::PermissionsExt;
    let mode = fs::metadata(path).unwrap().permissions().mode();
    assert_eq!(mode & 0o777, 0o600, "{}: {mode:o}", path.display());
}

/// `icacls` lists one line for each entry of the access list. `(I)` would mean taken from the folder.
#[cfg(windows)]
fn assert_private(path: &Path) {
    let run = |program: &str, args: &[&str]| {
        let output = std::process::Command::new(program).args(args).output().unwrap();
        assert!(output.status.success());
        String::from_utf8_lossy(&output.stdout).into_owned()
    };
    let shown = run("icacls", &[path.to_str().unwrap()]);
    let user = run("whoami", &[]).trim().to_lowercase();
    let entries: Vec<_> = shown.lines().filter(|line| line.contains(":(")).collect();
    assert_eq!(entries.len(), 1, "{shown}");
    assert!(entries[0].to_lowercase().contains(&format!("{user}:(f)")), "{shown} for {user}");
}

/// Lets everyone read the file, as after copying the folder from elsewhere.
fn open_to_all(path: &Path) {
    let text = fs::read(path).unwrap();
    fs::remove_file(path).unwrap();
    fs::write(path, text).unwrap();
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        fs::set_permissions(path, fs::Permissions::from_mode(0o644)).unwrap();
    }
}

#[test]
fn only_this_user_reads_the_key_and_the_game_profiles() {
    let space = Space::new();
    let store = space.open();
    let folder = space.folder();
    assert_eq!(folder.read_key().unwrap(), None);
    let key = store.key().unwrap();
    assert!(key.len() == 64 && key.bytes().all(|byte| byte.is_ascii_hexdigit()));
    assert_eq!(store.key().unwrap(), key);
    assert_eq!(folder.read_key().unwrap(), Some(key.clone()));
    let path = folder.path().join("key");
    assert_private(&path);
    open_to_all(&path);
    assert_eq!(store.key().unwrap(), key);
    assert_private(&path);
    assert_ne!(Space::new().open().key().unwrap(), key);

    let path = folder.path().join("game-profiles.json");
    assert_eq!(store.game_profiles::<serde_json::Value>().unwrap(), None);
    for profiles in [json!({"26.4.1": 1}), json!({"26.4.1": 2})] {
        store.save_game_profiles(&profiles).unwrap();
        assert_eq!(store.game_profiles().unwrap(), Some(profiles));
        assert_private(&path);
        open_to_all(&path);
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        assert_eq!(fs::metadata(folder.path()).unwrap().permissions().mode() & 0o777, 0o700);
    }
}

#[test]
fn the_endpoint_comes_and_goes() {
    let space = Space::new();
    let store = space.open();
    store.save_endpoint(&json!({"port": 47825})).unwrap();
    assert_eq!(space.folder().read_endpoint().unwrap(), Some(json!({"port": 47825})));
    store.remove_endpoint().unwrap();
    store.remove_endpoint().unwrap();
    assert_eq!(space.folder().read_endpoint::<serde_json::Value>().unwrap(), None);
}

fn settings_file(space: &Space) -> PathBuf {
    space.folder().path().join("settings.toml")
}

#[test]
fn a_new_settings_file_has_every_key_with_its_default() {
    let space = Space::new();
    let store = space.open();
    let loaded = store.settings().unwrap();
    assert_eq!(loaded, LoadedSettings { settings: Settings::default(), problems: vec![] });
    let text = fs::read_to_string(settings_file(&space)).unwrap();
    let all = serde_json::to_value(Settings::default()).unwrap();
    let mut count = 0;
    for (key, value) in all.as_object().unwrap().iter().chain(all["advanced"].as_object().unwrap()) {
        if key == "advanced" {
            continue;
        }
        count += 1;
        let value = if value.is_null() { json!("") } else { value.clone() };
        let line = format!("{key} = {value}");
        assert!(text.lines().any(|other| other == line), "{line} is missing in\n{text}");
        let at = text.lines().position(|other| other == line).unwrap();
        assert!(text.lines().nth(at - 1).unwrap().starts_with("# "), "{key} has no explanation");
    }
    assert_eq!(count, 26);
    // A file from before a key existed.
    fs::write(settings_file(&space), "worker_max = 3\n").unwrap();
    let loaded = store.settings().unwrap();
    assert_eq!(loaded.settings, Settings { worker_max: 3.try_into().unwrap(), ..Settings::default() });
    assert_eq!(loaded.problems, []);
}

#[test]
fn changing_a_setting_keeps_what_the_user_wrote() {
    let space = Space::new();
    let store = space.open();
    let text = "# 내 메모\nworker_max = 1 # 컴퓨터가 느려서\nauto_record=false\n\n[advanced]\nhttp_port = 5000 # 바꿈\n";
    fs::write(settings_file(&space), text).unwrap();
    let settings = store.set_setting("worker_max", &json!(2)).unwrap();
    assert_eq!((settings.worker_max.get(), settings.advanced.http_port), (2, 5000));
    let now = fs::read_to_string(settings_file(&space)).unwrap();
    assert_eq!(now, text.replace("worker_max = 1", "worker_max = 2"));
    let settings = store.set_setting("language", &json!("ko")).unwrap();
    assert_eq!(settings.language, LanguageSetting::Ko);
    let now = fs::read_to_string(settings_file(&space)).unwrap();
    assert!(now.contains("# 내 메모") && now.find("language = \"ko\"") < now.find("[advanced]"), "{now}");

    for (key, value) in [
        ("auto_record", json!(true)),
        ("marker_on_dimension_change", json!(false)),
        ("worker_memory_gb", json!(6)),
        ("worker_memory_gb", json!(2.5)),
        ("show_onboarding", json!(false)),
        ("composition_lines", json!("thirds")),
        ("frame_lines", json!("2.39:1")),
        ("ffmpeg_path", json!(space.outside("도구 \"x\"/ffmpeg"))),
        ("ffmpeg_path", json!(null)),
    ] {
        let settings = store.set_setting(key, &value).unwrap();
        let now = serde_json::to_value(&settings).unwrap()[key].clone();
        assert!(now == value || now.as_f64() == value.as_f64(), "{key}: {now}");
        assert_eq!(store.settings().unwrap().problems, []);
    }
}

#[test]
fn wrong_settings_are_refused_in_plain_words() {
    let space = Space::new();
    let store = space.open();
    let before = fs::read(settings_file(&space)).unwrap();
    for (key, value) in [
        ("auto_record", json!("yes")),
        ("worker_max", json!(0)),
        ("worker_max", json!(1.5)),
        ("worker_memory_gb", json!(0)),
        ("language", json!("fr")),
        ("recordings_dir", json!("relative/folder")),
        ("ffmpeg_path", json!(3)),
        ("exports_dir", json!(["x"])),
        ("http_port", json!(1)),
        ("nothing", json!(1)),
    ] {
        let error = store.set_setting(key, &value).unwrap_err();
        assert_eq!(error.code(), ErrorCode::InvalidArgument);
        for lang in [Language::Ko, Language::En] {
            assert!(error.message(lang).contains(key), "{}", error.message(lang));
            assert_ne!(error.hint(lang), "");
        }
    }
    assert_eq!(fs::read(settings_file(&space)).unwrap(), before);
}

#[test]
fn a_broken_settings_file_is_kept_and_explained() {
    let space = Space::new();
    let store = space.open();
    // A line that cannot be read: nothing of the file counts, and nothing writes over it.
    let text = "auto_record = true\nworker_max = = 2\nlanguage = \"ko\"\n";
    fs::write(settings_file(&space), text).unwrap();
    let loaded = store.settings().unwrap();
    assert_eq!((loaded.settings, loaded.problems.len()), (Settings::default(), 1));
    assert!(loaded.problems[0].message(Language::Ko).contains("2번째 줄"), "{}", loaded.problems[0]);
    assert!(loaded.problems[0].message(Language::En).contains("Line 2"));
    assert_eq!(code(store.set_setting("auto_record", &json!(false))), ErrorCode::InvalidArgument);
    let away = space.outside("disk");
    assert_eq!(code(store.move_part(Part::Exports, Some(&away), |_, _| ())), ErrorCode::InvalidArgument);
    assert!(!away.exists());
    assert_eq!(store.moves_to_do().unwrap(), []);
    drop(store);
    let store = space.open();
    assert_eq!(fs::read_to_string(settings_file(&space)).unwrap(), text);

    // Lines that can be read but make no sense: only they are left out.
    let text = "auto_record = true\nworker_max = 0\nworker_mx = 3\nlanguage = \"kr\"\nrecordings_dir = 5\n\
                [advanced]\nhttp_port = 99999\npreview_width = 800\ndefault_fov = \"wide\"\n";
    fs::write(settings_file(&space), text).unwrap();
    let LoadedSettings { settings, problems } = store.settings().unwrap();
    let mut wanted = Settings { auto_record: true, ..Settings::default() };
    wanted.advanced.preview_width = 800;
    assert_eq!(settings, wanted);
    let told: Vec<_> = problems.iter().map(|problem| problem.message(Language::En)).collect();
    assert_eq!(told.len(), 6, "{told:?}");
    for (told, key) in
        told.iter().zip(["worker_max", "worker_mx", "language", "recordings_dir", "http_port", "default_fov"])
    {
        assert!(told.contains(key), "{told}");
    }
    assert_eq!(store.moves_to_do().unwrap(), [], "a wrong path is no reason to move everything");
    fs::write(settings_file(&space), "advanced = 3").unwrap();
    assert_eq!(store.settings().unwrap().problems.len(), 1);
    fs::write(settings_file(&space), b"auto_record = true\n# \xff\xfe\n").unwrap();
    assert!(store.settings().unwrap().problems[0].message(Language::En).contains("Line 2"));
}

#[test]
fn recordings_move_to_another_disk_and_back() {
    let space = Space::new();
    let store = space.open();
    let home = store.place(Part::Recordings);
    let id = recording(&store, "a", 100, 5).id;
    let mine = scene(id, "s");
    store.create_scene(&mine).unwrap();
    let reader = store.read_summary(id).unwrap();
    let game = store.read_game(id).unwrap();
    let (away, before) = (space.outside("disk").join("녹화"), content(&home));

    let mut told = Vec::new();
    store.move_part(Part::Recordings, Some(&away), |done, all| told.push((done, all))).unwrap();
    assert!(!home.exists() && store.place(Part::Recordings) == away);
    let size: u64 = before.values().map(|bytes| bytes.len() as u64).sum();
    assert_eq!(told.last(), Some(&(size, size)));
    assert!(told.is_sorted());
    assert_eq!(store.settings().unwrap().settings.recordings_dir, Some(away.clone()));
    let location = fs::read_to_string(space.folder().path().join("location.toml")).unwrap();
    assert!(location.contains("recordings = ") && !location.contains("moving"), "{location}");
    // Readers that were open go on.
    check_ticks(&reader, 0..100, 5);
    assert_eq!(all_chunks(&game), expected_chunks(100));
    assert_eq!(store.scene(mine.id).unwrap(), mine);

    // Deleting stays on that disk, and new recordings go there.
    let item = store.trash_recording(id).unwrap();
    assert!(away.join(".trash").join(item.id.to_string()).exists());
    recording(&store, "b", 5, 1);
    drop((store, reader, game));
    let store = space.open();
    assert_eq!(store.recordings().unwrap().items.len(), 1);
    assert_eq!(store.trash().unwrap().items, std::slice::from_ref(&item));
    store.set_setting("recordings_dir", &json!("")).unwrap();
    assert_eq!(store.place(Part::Recordings), home);
    assert!(!away.exists());
    assert_eq!(store.trash().unwrap().items, std::slice::from_ref(&item), "the trash moved along");
    store.restore(item.id).unwrap();
    assert!(before.iter().all(|(path, bytes)| content(&home)[path] == *bytes));
}

#[test]
fn a_disk_that_is_not_there_is_not_replaced_by_an_empty_folder() {
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "a", 5, 1).id;
    let (away, unplugged) = (space.outside("disk"), space.outside("unplugged"));
    store.move_part(Part::Recordings, Some(&away), |_, _| ()).unwrap();
    drop(store);
    fs::rename(&away, &unplugged).unwrap();
    // Some systems leave an empty folder where the disk was.
    for empty in [false, true] {
        if empty {
            fs::create_dir(&away).unwrap();
        }
        let store = space.open();
        let error = store.recordings().unwrap_err();
        assert_eq!(error.code(), ErrorCode::NotFound);
        assert!(error.message(Language::Ko).contains(away.to_str().unwrap()));
        assert_eq!(code(store.create_recording(new_recording("b"))), ErrorCode::NotFound);
        // The rest works.
        store.new_export_files("a", &["mp4"]).unwrap();
        store.empty_trash().unwrap();
        assert!(!away.join("recordings").exists());
    }
    fs::remove_dir(&away).unwrap();
    fs::rename(&unplugged, &away).unwrap();
    assert_eq!(space.open().recordings().unwrap().items[0].id, id);
}

#[test]
fn only_a_fitting_folder_is_taken() {
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "a", 5, 1).id;
    let used = space.outside("used");
    fs::create_dir(&used).unwrap();
    fs::write(used.join("내 영상.mp4"), "mine").unwrap();
    let file = space.outside("file");
    fs::write(&file, "x").unwrap();
    let inside = space.folder().path().join("elsewhere");
    let above = space.folder().path().parent().unwrap().to_path_buf();
    for bad in [&used, &file, &inside, &above, &space.folder().path().join("exports"), Path::new("relative")]
    {
        let error = store.move_part(Part::Recordings, Some(bad), |_, _| ()).unwrap_err();
        assert_eq!(error.code(), ErrorCode::InvalidArgument, "{}", bad.display());
        assert_eq!(store.settings().unwrap().settings.recordings_dir, None);
    }
    assert_eq!(fs::read(used.join("내 영상.mp4")).unwrap(), b"mine");
    let away = space.outside("disk");
    store.move_part(Part::Recordings, Some(&away), |_, _| ()).unwrap();
    let below = away.join("exports");
    assert_eq!(code(store.move_part(Part::Exports, Some(&below), |_, _| ())), ErrorCode::InvalidArgument);
    // What a system puts into a folder by itself does not count.
    let fresh = space.outside("fresh");
    fs::create_dir(&fresh).unwrap();
    fs::write(fresh.join(".DS_Store"), "x").unwrap();
    store.move_part(Part::Recordings, Some(&fresh), |_, _| ()).unwrap();
    assert_eq!(store.recording(id).unwrap().id, id);
    // The same place again is no work.
    store.move_part(Part::Recordings, Some(&fresh), |_, _| panic!("nothing to copy")).unwrap();
}

#[test]
fn a_folder_from_an_earlier_installation_is_taken_over() {
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "a", 5, 1).id;
    let away = space.outside("disk");
    store.move_part(Part::Recordings, Some(&away), |_, _| ()).unwrap();
    drop(store);
    let new = Space::new();
    let store = new.open();
    store.move_part(Part::Recordings, Some(&away), |_, _| ()).unwrap();
    assert_eq!(store.recording(id).unwrap().id, id);
    // What is here already joins it.
    let other = Space::new();
    let store = other.open();
    let mine = recording(&store, "mine", 5, 1).id;
    store.move_part(Part::Recordings, Some(&away), |_, _| ()).unwrap();
    assert_eq!(all_chunks(&store.read_game(id).unwrap()), expected_chunks(5));
    assert_eq!(all_chunks(&store.read_game(mine).unwrap()), expected_chunks(5));
}

#[test]
fn a_part_in_use_does_not_move() {
    let space = Space::new();
    let store = space.open();
    let away = space.outside("disk");
    let mut writer = store.create_recording(new_recording("a")).unwrap();
    assert_eq!(code(store.move_part(Part::Recordings, Some(&away), |_, _| ())), ErrorCode::RecordingActive);
    writer.finish().unwrap();
    let paths = store.new_export_files("a", &["mp4"]).unwrap();
    assert_eq!(code(store.move_part(Part::Exports, Some(&away), |_, _| ())), ErrorCode::InvalidArgument);
    drop(paths);
    // A recording that begins while the files are copied is worth more than the move.
    let mut begun = None;
    let result = store.move_part(Part::Recordings, Some(&away), |_, _| {
        begun.get_or_insert_with(|| store.create_recording(new_recording("b")).unwrap());
    });
    assert_eq!(code(result), ErrorCode::RecordingActive);
    let mut writer = begun.unwrap();
    add(&writer, &start_state(0));
    writer.finish().unwrap();
    assert!(!away.exists());
    assert_eq!(store.recordings().unwrap().items.len(), 2);
    assert_eq!(store.settings().unwrap().settings.recordings_dir, None);
}

#[test]
fn what_changes_during_a_move_moves_too() {
    let space = Space::new();
    let store = space.open();
    let ids: Vec<_> = (0..4).map(|n| recording(&store, &format!("{n}"), 20, 2).id).collect();
    let mine = scene(ids[0], "before");
    store.create_scene(&mine).unwrap();
    let away = space.outside("disk");
    let (tell, told) = std::sync::mpsc::channel();
    let told = std::sync::Mutex::new(told);
    std::thread::scope(|scope| {
        scope.spawn(|| {
            told.lock().unwrap().recv().unwrap();
            store.trash_recording(ids[1]).unwrap();
            store.save_scene(&Scene { name: "after!".into(), ..mine.clone() }).unwrap();
            store.rename_recording(ids[2], "x").unwrap();
            store.add_marker(ids[3], marker(3, None)).unwrap();
        });
        // Slow enough that all of it happens while files are being copied.
        let slowly = |_, _| {
            tell.send(()).unwrap_or_default();
            std::thread::sleep(std::time::Duration::from_millis(15));
        };
        store.move_part(Part::Recordings, Some(&away), slowly).unwrap();
    });
    assert_eq!(store.place(Part::Recordings), away);
    assert_eq!(store.recordings().unwrap().items.len(), 3);
    assert_eq!(store.scene(mine.id).unwrap().name, "after!");
    assert_eq!(store.recording(ids[2]).unwrap().name, "x");
    assert_eq!(store.recording(ids[3]).unwrap().markers.len(), 1);
    let item = store.trash().unwrap().items.remove(0);
    store.restore(item.id).unwrap();
    for id in ids {
        assert_eq!(all_chunks(&store.read_game(id).unwrap()), expected_chunks(20));
    }
}

#[test]
fn a_folder_written_by_hand_is_noticed() {
    let space = Space::new();
    let store = space.open();
    let away = space.outside("disk");
    let toml = |path: &Path| format!("exports_dir = '{}'\n", path.display());
    fs::write(settings_file(&space), toml(&away)).unwrap();
    assert_eq!(store.moves_to_do().unwrap(), [(Part::Exports, Some(away.clone()))]);
    for (part, to) in store.moves_to_do().unwrap() {
        store.move_part(part, to.as_deref(), |_, _| ()).unwrap();
    }
    assert_eq!((store.place(Part::Exports), store.moves_to_do().unwrap()), (away, vec![]));
    fs::write(settings_file(&space), "").unwrap();
    assert_eq!(store.moves_to_do().unwrap(), [(Part::Exports, None)]);
}

#[test]
fn an_unreadable_location_file_is_explained() {
    let space = Space::new();
    drop(space.open());
    fs::write(space.folder().path().join("location.toml"), "recordings = ").unwrap();
    let error = space.try_open().unwrap_err();
    assert_eq!(error.code(), ErrorCode::InvalidArgument);
    assert!(error.message(Language::Ko).contains("location.toml"));
}

/// The mod may have made it first, or a system that lets others read what is new.
#[cfg(unix)]
#[test]
fn the_folder_is_private_whoever_made_it() {
    use std::os::unix::fs::PermissionsExt;
    let dir = tempfile::tempdir().unwrap();
    let mode = |path: &std::path::Path| std::fs::metadata(path).unwrap().permissions().mode() & 0o777;
    let open = dir.path().join("made by others");
    std::fs::create_dir(&open).unwrap();
    std::fs::set_permissions(&open, std::fs::Permissions::from_mode(0o755)).unwrap();
    for (folder, was_open) in [(open.clone(), true), (open, false), (dir.path().join("new"), false)] {
        let lock = DataFolder::at(&folder).lock().unwrap().unwrap();
        assert_eq!(lock.was_open(), was_open, "{}", folder.display());
        assert_eq!(mode(&folder), 0o700, "{}", folder.display());
        drop(lock);
    }
}

#[test]
fn a_yes_counts_once_and_only_for_a_moment() {
    let space = Space::new();
    let store = space.open();
    let path = space.folder().path().join("yes.json");
    let items = [TrashItemId::random(), TrashItemId::random()];
    assert_eq!(store.take_yes(|_| true), None);

    let number = space.folder().write_yes(&items).unwrap();
    assert_eq!(number.len(), 64);
    assert_private(&path);
    // A wrong number does not take it away.
    assert_eq!(store.take_yes(|_| false), None);
    assert_eq!(store.take_yes(|right| right == number).unwrap(), items);
    assert!(!path.exists());
    assert_eq!(store.take_yes(|_| true), None);
    assert_ne!(space.folder().write_yes(&items).unwrap(), number);
    space.folder().remove_yes();
    assert_eq!(store.take_yes(|_| true), None);

    // One that nobody took, one from before the clock was set back, one without a number, and one that names nothing.
    for text in [
        json!({ "number": number, "at": "2026-12-24T01:02:03Z", "items": items }).to_string(),
        json!({ "number": number, "at": "9999-01-01T00:00:00Z", "items": items }).to_string(),
        json!({ "number": "", "at": Timestamp::now(), "items": items }).to_string(),
        json!({ "number": number, "at": Timestamp::now() }).to_string(),
        String::new(),
    ] {
        fs::write(&path, &text).unwrap();
        assert_eq!(store.take_yes(|_| true), None, "{text}");
    }
}
