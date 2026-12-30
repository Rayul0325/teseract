//! Scenes, the trash and the names of exported files. Spec 6.1, 9 and 14.
#![allow(clippy::unwrap_used, clippy::panic)]

mod common;

use std::collections::HashSet;
use std::fs;
use std::path::PathBuf;

use common::*;
use serde_json::json;
use teseract_core::*;
use teseract_store::*;

/// A scene with one of everything.
fn rich_scene(recording: RecordingId) -> Scene {
    let ai = Actor::Ai(AiName::new("claude-code").unwrap());
    let turn_id = TurnId::random();
    let now = Timestamp::now();
    let keyframe = |t: f64| Keyframe {
        id: KeyframeId::random(),
        t,
        value: KeyframeValue::Camera {
            pos: [0.1 + 0.2, 1.0 / 3.0, -1e-17],
            yaw: 359.999_999_999_999_94,
            pitch: 5e-324,
        },
        interpolation: Interpolation::Hermite,
        tangent_in: None,
        tangent_out: Some(KeyframeValue::Camera { pos: [1e300, 2.0, 3.0], yaw: 0.1, pitch: 0.7 }),
        ease: Ease::default(),
    };
    Scene {
        created_by: ai.clone(),
        tracks: vec![Track {
            id: TrackId::random(),
            name: "카메라".into(),
            color: Color::default(),
            enabled: true,
            settings: TrackSettings::Camera,
            keyframes: vec![keyframe(0.1), keyframe(0.7)],
        }],
        turn: Turn {
            turn_id: Some(turn_id),
            holder: ai.clone().into(),
            since: now,
            taken_back: false,
            connected: true,
        },
        history: vec![HistoryEntry {
            by: ai,
            at: now,
            turn_id,
            action: "keyframe_set".into(),
            undone: true,
            change: json!({"anything": [0.1 + 0.2, null, {"deep": [1, 2.5e-300]}], "number": u64::MAX}),
        }],
        ..scene(recording, "인트로")
    }
}

#[test]
fn a_scene_comes_back_exactly() {
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "a", 5, 1).id;
    let mine = rich_scene(id);
    store.create_scene(&mine).unwrap();
    drop(store);
    let store = space.open();
    assert_eq!(store.scene(mine.id).unwrap(), mine);
    assert_eq!(store.scenes(id).unwrap().items, std::slice::from_ref(&mine));
    let copy = Scene { id: SceneId::random(), name: "가".into(), history: vec![], ..mine.clone() };
    store.create_scene(&copy).unwrap();
    assert_eq!(store.scenes(id).unwrap().items, [copy.clone(), mine.clone()]);

    assert_eq!(code(store.create_scene(&copy)), ErrorCode::Internal);
    assert_eq!(code(store.save_scene(&scene(id, "new"))), ErrorCode::NotFound);
    assert_eq!(code(store.create_scene(&scene(RecordingId::random(), "x"))), ErrorCode::NotFound);
    assert_eq!(code(store.scene(SceneId::random())), ErrorCode::NotFound);
    assert_eq!(code(store.scenes(RecordingId::random())), ErrorCode::NotFound);
}

#[test]
fn one_broken_scene_does_not_hide_the_others() {
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "a", 5, 1).id;
    let (good, bad, newer) = (scene(id, "good"), scene(id, "bad"), scene(id, "newer"));
    [&good, &bad, &newer].iter().for_each(|scene| store.create_scene(scene).unwrap());
    let path = |scene: &Scene| {
        store.place(Part::Recordings).join(id.to_string()).join(format!("scenes/{}.json", scene.id))
    };
    fs::write(path(&bad), "{").unwrap();
    fs::write(path(&newer), r#"{"format_version": 2, "scene": "something else"}"#).unwrap();
    let list = store.scenes(id).unwrap();
    assert_eq!(list.items, [good]);
    let mut codes: Vec<_> = list.problems.iter().map(Error::code).collect();
    codes.sort();
    assert_eq!(codes, [ErrorCode::Unsupported, ErrorCode::Internal]);
}

#[test]
fn deleting_and_restoring() {
    let space = Space::new();
    let store = space.open();
    let (a, b) = (recording(&store, "a", 30, 2).id, recording(&store, "b", 5, 1).id);
    let (one, two) = (scene(a, "one"), rich_scene(a));
    store.create_scene(&one).unwrap();
    store.create_scene(&two).unwrap();
    assert_eq!(store.thumbnail_time(one.id), None);
    let before = Timestamp::now();
    store.save_thumbnail(one.id, b"png").unwrap();
    let made = store.thumbnail_time(one.id).unwrap();
    // The clock of a disk can be a little coarser.
    let off = made.since(before).max(before.since(made));
    assert!(off < std::time::Duration::from_secs(5), "{off:?}");

    // A single scene, then the whole recording with the other one.
    let single = store.trash_scene(one.id).unwrap();
    assert_eq!((single.kind, single.name.as_str(), single.recording_id), (TrashKind::Scene, "one", Some(a)));
    assert_eq!(code(store.scene(one.id)), ErrorCode::NotFound);
    assert_eq!(code(store.save_scene(&one)), ErrorCode::NotFound, "a late save does not bring it back");
    let whole = store.trash_recording(a).unwrap();
    assert_eq!(store.trash().unwrap().items, [whole.clone(), single.clone()]);
    assert_eq!(store.recordings().unwrap().items.len(), 1);
    for error in [
        code(store.recording(a)),
        code(store.scene(two.id)),
        code(store.read_game(a)),
        code(store.trash_recording(a)),
    ] {
        assert_eq!(error, ErrorCode::NotFound);
    }

    // The recording returns with the scene it had when it was deleted. Only its turn is over.
    let back = store.restore(whole.id).unwrap();
    assert_eq!(back.items, std::slice::from_ref(&whole));
    let scenes = store.scenes(a).unwrap().items;
    assert_eq!(scenes[0].turn.holder, TurnHolder::None);
    let two = Scene { turn: scenes[0].turn.clone(), ..two };
    assert_eq!(scenes, std::slice::from_ref(&two));
    assert_eq!(all_chunks(&store.read_game(a).unwrap()), expected_chunks(30));
    assert_eq!(code(store.restore(whole.id)), ErrorCode::NotFound);

    // The scene alone brings the recording along.
    let whole = store.trash_recording(a).unwrap();
    let back = store.restore(single.id).unwrap();
    assert_eq!(back.items, [whole, single]);
    assert_eq!(store.scene(one.id).unwrap(), one);
    assert_eq!(store.scenes(a).unwrap().items.len(), 2);
    assert_eq!(store.thumbnail(one.id).unwrap().unwrap(), b"png");
    assert!(store.trash().unwrap().items.is_empty());

    // The game keeps small pictures of its own. They go when what they show goes, and not before.
    let own = space.folder().path().join("pictures");
    std::fs::create_dir_all(own.join("recordings")).unwrap();
    let kept = [own.join(format!("{}.png", two.id)), own.join(format!("recordings/{a}.png"))];
    let gone = [
        own.join(format!("{}.png", one.id)),
        own.join(format!("recordings/{b}.png")),
        own.join(format!("recordings/{b}.png.77.new")),
    ];
    kept.iter().chain(&gone).for_each(|path| std::fs::write(path, b"png").unwrap());

    // For good.
    store.trash_scene(one.id).unwrap();
    store.trash_recording(b).unwrap();
    let held = store.held_in_trash().unwrap();
    assert_eq!((held.ids.len(), held.recordings), (2, 1));
    // Nobody was shown anything of this, so it stays, and so do its pictures.
    let other = store.empty_trash_of(&[TrashItemId::random()]).unwrap();
    assert_eq!(other, Emptied { items: 0, bytes: 0, left: 2 });
    assert!(kept.iter().chain(&gone).all(|path| path.exists()));
    let emptied = store.empty_trash_of(&held.ids).unwrap();
    assert!(emptied.items == 2 && emptied.left == 0 && emptied.bytes > 100);
    assert_eq!(held.bytes, emptied.bytes);
    assert_eq!(store.empty_trash().unwrap(), Emptied::default());
    assert_eq!(store.held_in_trash().unwrap(), Held::default());
    assert_eq!(store.thumbnail(one.id).unwrap(), None);
    assert!(kept.iter().all(|path| path.exists()) && !gone.iter().any(|path| path.exists()));
    assert_eq!(code(store.recording(b)), ErrorCode::NotFound);
    assert_eq!(store.scenes(a).unwrap().items, [two]);
}

#[test]
fn a_cancelled_recording_comes_back_as_finished() {
    let space = Space::new();
    let store = space.open();
    let mut writer = store.create_recording(new_recording("oops")).unwrap();
    let id = writer.id();
    add(&writer, &start_state(0));
    record(&writer, 0..30, 2);
    let item = writer.cancel().unwrap();
    assert_eq!((item.kind, item.name.as_str()), (TrashKind::Recording, "oops"));
    assert_eq!(code(store.recording(id)), ErrorCode::NotFound);
    store.restore(item.id).unwrap();
    let info = store.recording(id).unwrap();
    assert_eq!((info.state, info.duration_ticks), (RecordingState::Finished, 30));
    check_ticks(&store.read_summary(id).unwrap(), 0..30, 2);
}

#[test]
fn scenes_from_the_trash_are_nobodys() {
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "a", 5, 1).id;
    let turn = Turn {
        turn_id: Some(TurnId::random()),
        holder: "ai:x".parse().unwrap(),
        since: Timestamp::now(),
        taken_back: false,
        connected: false,
    };
    let held = Scene { turn, ..scene(id, "held") };
    store.create_scene(&held).unwrap();
    // Together with its recording, and alone.
    for whole in [true, false] {
        store.save_scene(&held).unwrap();
        let item = if whole { store.trash_recording(id) } else { store.trash_scene(held.id) }.unwrap();
        store.restore(item.id).unwrap();
        let back = store.scene(held.id).unwrap();
        assert_eq!((back.turn.holder.clone(), back.turn.turn_id), (TurnHolder::None, None), "{whole}");
        assert_eq!(Scene { turn: held.turn.clone(), ..back }, held, "nothing else changed");
    }
}

#[test]
fn a_scene_of_a_recording_that_is_gone_for_good() {
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "a", 5, 1).id;
    let mine = scene(id, "s");
    store.create_scene(&mine).unwrap();
    let item = store.trash_scene(mine.id).unwrap();
    fs::remove_dir_all(store.place(Part::Recordings).join(id.to_string())).unwrap();
    assert_eq!(code(store.restore(item.id)), ErrorCode::NotFound);
    assert_eq!(store.trash().unwrap().items, [item], "it is still in the trash");
}

#[test]
fn exported_files_go_and_return_without_writing_over_others() {
    let space = Space::new();
    let store = space.open();
    let export = store.new_export_files("영상: 1", &["mp4", "json"]).unwrap();
    let paths = export.paths().to_vec();
    drop(export);
    let names = |paths: &[std::path::PathBuf]| -> Vec<String> {
        paths.iter().map(|path| path.file_name().unwrap().to_str().unwrap().to_owned()).collect()
    };
    assert_eq!(names(&paths), ["영상_ 1.mp4", "영상_ 1.json"]);
    fs::write(&paths[0], "video").unwrap();
    fs::write(&paths[1], "camera").unwrap();
    let item = store.trash_export("영상: 1", &paths).unwrap();
    assert!(!paths[0].exists() && !paths[1].exists());
    // The name is free again, and someone takes it.
    let again = store.new_export_files("영상: 1", &["mp4"]).unwrap();
    assert_eq!(names(again.paths()), ["영상_ 1.mp4"]);
    fs::write(&again.paths()[0], "newer").unwrap();
    let back = store.restore(item.id).unwrap();
    assert_eq!(names(&back.files), ["영상_ 1-2.mp4", "영상_ 1.json"]);
    assert_eq!(fs::read(&back.files[0]).unwrap(), b"video");
    assert_eq!(fs::read(&back.files[1]).unwrap(), b"camera");
    assert_eq!(fs::read(&again.paths()[0]).unwrap(), b"newer");

    let pictures = store.new_export_folder("shot").unwrap();
    fs::write(pictures.paths()[0].join("0001.png"), "1").unwrap();
    let item = store.trash_export("shot", pictures.paths()).unwrap();
    let taken = store.new_export_folder("shot").unwrap();
    let back = store.restore(item.id).unwrap();
    assert_eq!(names(&back.files), ["shot-2"]);
    assert_eq!(fs::read(back.files[0].join("0001.png")).unwrap(), b"1");
    taken.discard(&[]).unwrap();
    assert!(!store.place(Part::Exports).join("shot").exists());

    // Nothing else can be moved away this way.
    let outside = space.outside("mine.txt");
    fs::write(&outside, "x").unwrap();
    let climbing = store.place(Part::Exports).join("../settings.toml");
    for bad in [outside, climbing, store.place(Part::Exports)] {
        assert_eq!(code(store.trash_export("x", &[bad])), ErrorCode::InvalidArgument);
    }
    let gone = store.place(Part::Exports).join("gone.mp4");
    assert_eq!(code(store.trash_export("x", &[gone])), ErrorCode::NotFound);
    assert!(store.trash().unwrap().items.is_empty());
}

#[test]
fn many_exports_asking_at_once_get_different_names() {
    let space = Space::new();
    let store = space.open();
    fs::write(store.place(Part::Exports).join("a-3.glb"), "old").unwrap();
    let all: Vec<_> = std::thread::scope(|scope| {
        let ask = |n: usize| {
            let store = store.clone();
            move || match n % 3 {
                0 => store.new_export_folder("a").unwrap(),
                1 => store.new_export_files("a", &["json", "glb"]).unwrap(),
                _ => store.new_export_files("a", &["mp4"]).unwrap(),
            }
        };
        let asked: Vec<_> = (0..24).map(|n| scope.spawn(ask(n))).collect();
        asked.into_iter().map(|thread| thread.join().unwrap()).collect()
    });
    let paths: Vec<_> = all.iter().flat_map(|export| export.paths()).collect();
    assert_eq!(paths.len(), 8 + 16 + 8);
    assert_eq!(paths.iter().collect::<HashSet<_>>().len(), paths.len());
    assert!(paths.iter().all(|path| path.exists()));
    // Files that belong together have the same number.
    for export in &all {
        let stems: HashSet<_> = export.paths().iter().map(|path| path.file_stem().unwrap()).collect();
        assert_eq!(stems.len(), 1);
    }
    let place = store.place(Part::Exports);
    assert_eq!(fs::read(place.join("a-3.glb")).unwrap(), b"old");
    assert!(place.join("a.mp4").exists() && place.join("a-2.mp4").exists() && place.join("a-8.mp4").exists());
    assert!(!place.join("a-3.json").exists() && place.join("a-9.json").exists());
}

/// A folder of pictures and the sound beside it belong together, so they get the same number.
#[test]
fn pictures_and_their_sound_share_a_number() {
    let space = Space::new();
    let store = space.open();
    drop(store.new_export_files("shot", &["wav"]).unwrap());
    let kinds = [ExportKind::Folder, ExportKind::File("wav")];
    let mut told = Vec::new();
    let tell = |paths: &[PathBuf]| {
        // They are told before they are there.
        assert!(paths.iter().all(|path| !path.exists()));
        told.push(paths.to_vec());
        Ok(())
    };
    let both = store.reserve_export("shot", &kinds, tell).unwrap();
    assert_eq!(told, [both.paths()]);
    let names: Vec<_> = both.paths().iter().map(|p| p.file_name().unwrap().to_str().unwrap()).collect();
    assert_eq!(names, ["shot-2", "shot-2.wav"]);
    assert!(both.paths()[0].is_dir() && both.paths()[1].is_file());
    let refuse = |_: &[PathBuf]| Err(Error::internal("no"));
    assert!(store.reserve_export("shot", &kinds, refuse).is_err());
    assert_eq!(fs::read_dir(both.paths()[0].parent().unwrap()).unwrap().count(), 3, "nothing was made");
}

#[test]
fn records_of_jobs_outlive_the_core() {
    let space = Space::new();
    let store = space.open();
    let (a, b) = (JobId::random(), JobId::random());
    store.save_job(a, &"first").unwrap();
    store.save_job(a, &"second").unwrap();
    store.save_job(b, &"other").unwrap();
    store.remove_job(b).unwrap();
    store.remove_job(b).unwrap();
    let parts = store.unfinished_export(a).unwrap();
    std::fs::write(parts.join("0.mp4"), "part").unwrap();
    drop(store);

    let store = space.open();
    std::fs::write(space.folder().path().join("jobs/broken.json"), "{").unwrap();
    let jobs = store.jobs::<String>().unwrap();
    assert_eq!((jobs.items, jobs.problems.len()), (vec!["second".to_owned()], 1));
    assert_eq!(store.unfinished_export(a).unwrap(), parts);
    assert!(parts.join("0.mp4").exists());
    store.remove_unfinished_export(a).unwrap();
    store.remove_unfinished_export(a).unwrap();
    assert!(!parts.parent().unwrap().exists());
}

#[test]
fn discarding_an_export_leaves_what_the_user_saved_there() {
    let space = Space::new();
    let store = space.open();
    let export = store.new_export_folder("shot").unwrap();
    let folder = export.paths()[0].clone();
    let ours = ["000000.png", "000001.png"].map(|name| folder.join(name));
    ours.iter().for_each(|path| fs::write(path, "ours").unwrap());
    let mine = folder.join("000002.png");
    fs::write(&mine, "mine").unwrap();
    let outside = space.outside("other.png");
    fs::write(&outside, "mine").unwrap();
    let written = [ours.as_slice(), &[outside.clone(), folder.join("../../key")]].concat();
    fs::write(space.folder().path().join("key"), "key").unwrap();
    export.discard(&written).unwrap();
    assert_eq!(fs::read(&mine).unwrap(), b"mine");
    assert!(ours.iter().all(|path| !path.exists()) && outside.exists());
    assert!(space.folder().path().join("key").exists());

    let export = store.new_export_folder("b").unwrap();
    let folder = export.paths()[0].clone();
    let picture = folder.join("000000.png");
    fs::write(&picture, "ours").unwrap();
    export.discard(&[picture]).unwrap();
    assert!(!folder.exists());
}

#[test]
fn only_what_was_shown_goes_for_good() {
    let space = Space::new();
    let store = space.open();
    let [a, b, c] = ["a", "b", "c"].map(|name| recording(&store, name, 30, 2).id);
    let shown = store.trash_recording(a).unwrap();
    store.trash_recording(b).unwrap();
    let held = store.held_in_trash().unwrap();

    // While the person reads: one comes back, and another of the same size takes its place.
    store.restore(shown.id).unwrap();
    let later = store.trash_recording(c).unwrap();
    let emptied = store.empty_trash_of(&held.ids).unwrap();
    assert_eq!((emptied.items, emptied.left), (1, 1));
    assert!(store.recording(a).is_ok());
    assert_eq!(code(store.recording(b)), ErrorCode::NotFound);
    assert_eq!(store.trash().unwrap().items, std::slice::from_ref(&later));

    // Deleted again, it is another item. The old yes does not reach it.
    store.trash_recording(a).unwrap();
    assert_eq!(store.empty_trash_of(&held.ids).unwrap().items, 0);
    store.restore(later.id).unwrap();
    assert_eq!(all_chunks(&store.read_game(c).unwrap()), expected_chunks(30));
}
