//! Whole stories with a game of the user, hidden games and AI programs.
#![allow(clippy::unwrap_used, clippy::expect_used, clippy::panic, clippy::unit_arg)]

mod common;

use std::sync::Arc;
use std::thread;

use common::game::{Manners, PretendGame};
use common::{Mcp, Space, wait_for};
use serde_json::{Value, json};
use teseract_core::{ClientId, ClientRole, ErrorCode};
use teseract_link::{Place, ToGame};
use teseract_workers::{Memory, SystemMemory};

fn code(error: &Value) -> &str {
    error["error"].as_str().unwrap()
}

/// How many videos the user's game was asked to draw.
fn drawn_by_user(game: &PretendGame) -> usize {
    game.heard.lock().unwrap().iter().filter(|message| matches!(message, ToGame::ExportBegin { .. })).count()
}

#[test]
fn from_a_recording_to_two_videos_with_a_person_in_between() {
    let space = Space::new();
    space.manners(json!({ "frame_ms": 15 }));
    space.start();
    let game = space.game();
    let mut ai = Mcp::modern(&space, "director");

    // An AI records in the user's game, who sees a small note.
    let started = ai.tool("recording_start", json!({ "name": "Walk" })).unwrap();
    let recording = started["recording_id"].clone();
    game.play_seconds(6);
    ai.tool("marker_add", json!({ "label": "here" })).unwrap();
    assert_eq!(ai.tool("recording_stop", json!({})).unwrap()["state"], "finished");
    game.wait_for("the note", |message| match message {
        ToGame::RecordingNotice { by, .. } => Some(assert_eq!(by.to_string(), "ai:director")),
        _ => None,
    });

    // It makes two scenes and looks at one.
    let mut scenes = Vec::new();
    for name in ["One", "Two"] {
        let scene = ai.tool("scene_create", json!({ "recording_id": recording, "name": name })).unwrap();
        let id = scene["id"].clone();
        ai.tool("turn_take", json!({ "scene_id": id })).unwrap();
        let track = ai.tool("track_add", json!({ "scene_id": id, "kind": "camera" })).unwrap();
        let at = |t: f64| json!({ "track_id": track["track_id"], "t": t, "value": { "pos": [0, 66, t], "yaw": 0, "pitch": 5 } });
        ai.tool("keyframes_set_bulk", json!({ "scene_id": id, "keyframes": [at(0.0), at(2.0)] })).unwrap();
        let small = json!({ "width": 64, "height": 36, "fps": 30 });
        ai.tool("scene_set_export_settings", json!({ "scene_id": id, "settings": small })).unwrap();
        scenes.push(id.as_str().unwrap().to_owned());
    }
    let looked = ai.result("preview_frames", json!({ "scene_id": scenes[0], "t": [0, 1] }));
    assert_eq!(
        looked["content"].as_array().unwrap().iter().filter(|part| part["type"] == "image").count(),
        2
    );
    game.wait_for("the small picture", |message| match message {
        ToGame::Thumbnail { scene_id, by, .. } => {
            assert_eq!(by.as_ref().unwrap().to_string(), "ai:director");
            Some(assert_eq!(scene_id.to_string(), scenes[0]))
        }
        _ => None,
    });

    // Both videos are asked for at once. There is one hidden game, so they are drawn one after the other.
    let asked = ai.tool("export_start", json!({ "scene_ids": scenes })).unwrap();
    let jobs: Vec<_> = asked["items"]
        .as_array()
        .unwrap()
        .iter()
        .map(|item| item["job_id"].as_str().unwrap().to_owned())
        .collect();
    wait_for("some frames", || (space.job(&jobs[0])["frames_done"].as_u64().unwrap() > 10).then_some(()));
    assert_eq!(space.job(&jobs[1])["state"], "queued");

    // The person changes the first scene in the editor. That takes it back, and the change goes through.
    game.state(
        Place::Replay,
        Some(recording.as_str().unwrap().parse().unwrap()),
        Some(scenes[0].parse().unwrap()),
    );
    let renamed = game.tool("scene_rename", json!({ "scene_id": scenes[0], "name": "Mine" })).unwrap();
    assert_eq!((&renamed["name"], &renamed["turn"]["holder"]), (&json!("Mine"), &json!("human")));
    assert_eq!(renamed["turn"]["taken_back"], true);
    let paused = space.wait_job(&jobs[0], "paused");
    assert_eq!(paused["pause_reason"], "taken_over");
    for (tool, args) in [
        ("scene_rename", json!({ "scene_id": scenes[0], "name": "No, mine" })),
        ("turn_take", json!({ "scene_id": scenes[0] })),
        ("export_resume", json!({ "job_id": jobs[0] })),
    ] {
        assert_eq!(code(&ai.tool(tool, args).unwrap_err()), "taken_over", "{tool}");
    }
    let again = ai.tool("export_start", json!({ "scene_ids": [scenes[0]] })).unwrap();
    assert_eq!(code(&again["items"][0]["error"]), "taken_over");
    // What is open in the editor is not for an AI to delete.
    assert_eq!(
        code(&ai.tool("recording_delete", json!({ "recording_id": recording })).unwrap_err()),
        "in_use"
    );
    // The other scene is still the AI's, and its video is made meanwhile.
    ai.tool("scene_rename", json!({ "scene_id": scenes[1], "name": "Two!" })).unwrap();
    space.wait_job(&jobs[1], "done");
    assert_eq!(space.job(&jobs[0])["state"], "paused");

    // The person makes a video too. Their own game draws it, and nobody else can stop it.
    assert_eq!(drawn_by_user(&game), 0);
    let mine = game.tool("export_start", json!({ "scene_ids": [scenes[0]] })).unwrap();
    let mine = mine["items"][0]["job_id"].as_str().unwrap().to_owned();
    let done = space.wait_job(&mine, "done");
    assert_eq!(done["drawn_by"], "main");
    assert_eq!(drawn_by_user(&game), 1);

    // The person goes to the other scene, which lets go of the first. The video goes on where it stopped.
    game.state(
        Place::Replay,
        Some(recording.as_str().unwrap().parse().unwrap()),
        Some(scenes[1].parse().unwrap()),
    );
    let done = space.wait_job(&jobs[0], "done");
    assert_eq!((&done["frames_done"], &done["frames_total"]), (&json!(60), &json!(60)));
    for job in [&jobs[0], &jobs[1], &mine] {
        let path = space.job(job)["output_paths"][0].as_str().unwrap().to_owned();
        assert!(std::fs::metadata(&path).unwrap().len() > 1000, "{path}");
    }
    let history = ai.tool("scene_get", json!({ "scene_id": scenes[0] })).unwrap()["history"].clone();
    let last = history.as_array().unwrap().last().unwrap();
    assert_eq!((&last["by"], &last["action"]), (&json!("human"), &json!("scene_rename")));

    // Only one hidden game was ever needed.
    let status = ai.tool("status", json!({})).unwrap();
    assert_eq!(status["background_games"]["games"].as_array().unwrap().len(), 1);

    // The person deletes the recording that is open: the game closes it, and the scenes go along and come back.
    let deleted = game.tool("recording_delete", json!({ "recording_id": recording })).unwrap();
    game.wait_for("closing", |message| matches!(message, ToGame::CloseRecording { .. }).then_some(()));
    assert_eq!(code(&ai.tool("scene_get", json!({ "scene_id": scenes[1] })).unwrap_err()), "not_found");
    ai.tool("trash_restore", json!({ "item_id": deleted["item"]["id"] })).unwrap();
    let back = ai.tool("scene_get", json!({ "scene_id": scenes[1] })).unwrap();
    assert_eq!((&back["name"], &back["turn"]["holder"]), (&json!("Two!"), &json!("none")));
    assert_eq!(back["tracks"][0]["keyframes"].as_array().unwrap().len(), 2);
    assert_eq!(drawn_by_user(&game), 1);
}

#[test]
fn an_ai_cannot_stop_what_the_person_is_making() {
    let space = Space::new();
    space.start();
    let slow = common::game::Manners { frame_ms: 30, ..Default::default() };
    let id = teseract_core::ClientId::random();
    let game = PretendGame::connect(&space.data, teseract_core::ClientRole::Main, id, slow).unwrap();
    space.introduce(&game);
    let recording = space.record(&game, "a", 3);
    let scene = space.scene("ai", &recording, 2.0);
    space.ok("ai", "turn_release", json!({ "scene_id": scene }));
    let job =
        game.tool("export_start", json!({ "scene_ids": [scene] })).unwrap()["items"][0]["job_id"].clone();
    let id = job.as_str().unwrap();
    space.wait_job(id, "running");
    for tool in ["export_pause", "export_cancel", "export_delete"] {
        assert_eq!(space.fails("ai", tool, json!({ "job_id": job })), "unsupported");
    }
    space.ok("ai", "turn_take", json!({ "scene_id": scene }));
    assert_eq!(space.fails("ai", "scene_delete", json!({ "scene_id": scene })), "in_use");
    assert_eq!(space.job(id)["state"], "running");
    // The same while a video of the person waits for its turn.
    let next =
        game.tool("export_start", json!({ "scene_ids": [scene] })).unwrap()["items"][0]["job_id"].clone();
    assert_eq!(space.job(next.as_str().unwrap())["state"], "queued");
    for tool in ["export_pause", "export_cancel", "export_delete"] {
        assert_eq!(space.fails("ai", tool, json!({ "job_id": next })), "unsupported");
    }
    game.tool("export_cancel", json!({ "job_id": next })).unwrap();
    // The person can pause it. What is made of it so far is still not for an AI to throw away.
    game.tool("export_pause", json!({ "job_id": job })).unwrap();
    for tool in ["export_cancel", "export_delete"] {
        assert_eq!(space.fails("ai", tool, json!({ "job_id": job })), "unsupported");
    }
    assert_eq!(space.fails("ai", "scene_delete", json!({ "scene_id": scene })), "in_use");
    assert_eq!(space.fails("ai", "recording_delete", json!({ "recording_id": recording })), "in_use");
    assert_eq!(space.job(id)["state"], "paused");
    // An AI may go on with it, in a hidden game, and pause that again. It stays the video of the person.
    let resumed = space.ok("ai", "export_resume", json!({ "job_id": job }));
    assert_eq!(resumed["drawn_by"], "worker");
    space.ok("ai", "export_pause", json!({ "job_id": job }));
    for tool in ["export_cancel", "export_delete"] {
        assert_eq!(space.fails("ai", tool, json!({ "job_id": job })), "unsupported");
    }
    space.ok("ai", "export_resume", json!({ "job_id": job }));
    space.wait_job(id, "done");
    assert_eq!(drawn_by_user(&game), 1);
    // A finished one goes to the trash like any other file, and so can come back.
    space.ok("ai", "export_delete", json!({ "job_id": job }));
}

#[test]
fn a_video_is_drawn_by_the_game_that_asked_for_it() {
    let space = Space::new();
    space.start();
    let slow = || common::game::Manners { frame_ms: 30, ..Default::default() };
    let connect = || {
        let id = teseract_core::ClientId::random();
        let game = PretendGame::connect(&space.data, teseract_core::ClientRole::Main, id, slow()).unwrap();
        space.introduce(&game);
        game
    };
    let games = [connect(), connect()];
    let recording = space.record(&games[1], "a", 3);
    let scene = space.scene("ai", &recording, 1.0);
    // Both show it.
    for game in &games {
        game.state(Place::Replay, Some(recording.parse().unwrap()), None);
        game.tool("status", json!({})).unwrap();
    }
    let ask = |game: &PretendGame| {
        let asked = game.tool("export_start", json!({ "scene_ids": [scene] })).unwrap();
        asked["items"][0]["job_id"].as_str().unwrap().to_owned()
    };
    for round in 0..4 {
        let (mine, other) = (&games[round % 2], &games[(round + 1) % 2]);
        let before = (drawn_by_user(mine), drawn_by_user(other));
        let job = ask(mine);
        // The other one is used last.
        other.tool("status", json!({})).unwrap();
        space.wait_job(&job, "done");
        assert_eq!((drawn_by_user(mine), drawn_by_user(other)), (before.0 + 1, before.1), "round {round}");
    }
    // It goes on where the person goes on with it.
    let job = ask(&games[0]);
    space.wait_job(&job, "running");
    games[0].tool("export_pause", json!({ "job_id": job })).unwrap();
    let before = drawn_by_user(&games[1]);
    games[1].tool("export_resume", json!({ "job_id": job })).unwrap();
    space.wait_job(&job, "done");
    assert_eq!(drawn_by_user(&games[1]), before + 1);
    // If the game that asked is gone, any other of the person will do.
    let first = ask(&games[1]);
    let second = ask(&games[0]);
    space.wait_job(&first, "running");
    games[0].leave();
    space.wait_job(&second, "done");
}

#[test]
fn after_a_restart_a_video_waits_for_the_game_that_asked_for_it() {
    let space = Space::with("reconnect_wait_seconds = 6");
    space.start();
    let ids = [teseract_core::ClientId::random(), teseract_core::ClientId::random()];
    let connect = |which: usize| {
        let slow = common::game::Manners { frame_ms: 30, ..Default::default() };
        let game =
            PretendGame::connect(&space.data, teseract_core::ClientRole::Main, ids[which], slow).unwrap();
        space.introduce(&game);
        game
    };
    let mine = connect(0);
    let recording = space.record(&mine, "a", 3);
    let scene = space.scene("ai", &recording, 1.0);
    let other = connect(1);
    for comes_back in [true, false] {
        let mine = if comes_back { Arc::clone(&mine) } else { connect(0) };
        let ask = || {
            let asked = mine.tool("export_start", json!({ "scene_ids": [scene] })).unwrap();
            asked["items"][0]["job_id"].as_str().unwrap().to_owned()
        };
        let (first, waits) = (ask(), ask());
        space.wait_job(&first, "running");
        space.kill();
        other.wait_until_closed();
        mine.wait_until_closed();
        space.start();
        let begun = std::time::Instant::now();
        // The other one is back first.
        let other = connect(1);
        thread::sleep(std::time::Duration::from_secs(2));
        assert_eq!(space.job(&waits)["state"], "queued");
        assert_eq!(drawn_by_user(&other), 0);
        if comes_back {
            let mine = connect(0);
            space.wait_job(&waits, "done");
            assert_eq!((drawn_by_user(&mine), drawn_by_user(&other)), (1, 0));
        } else {
            // Not for ever.
            space.wait_job(&waits, "done");
            assert_eq!(drawn_by_user(&other), 1);
            assert!(begun.elapsed() > std::time::Duration::from_secs(5));
        }
    }
}

#[test]
fn a_cancelled_recording_takes_its_scenes_and_videos_along() {
    let space = Space::new();
    space.manners(json!({ "frame_ms": 100 }));
    space.start();
    let game = space.game();
    let started = space.ok("ai", "recording_start", json!({ "name": "a" }));
    let recording = started["recording_id"].as_str().unwrap().to_owned();
    game.play_seconds(6);
    let mine = space.scene("ai", &recording, 4.0);
    let taken = space.scene("ai", &recording, 4.0);
    let job = space.export("ai", &mine);
    let waits = space.export("ai", &taken);
    // The person takes one of them back, which pauses its video.
    game.tool("scene_rename", json!({ "scene_id": taken, "name": "x" })).unwrap();
    space.wait_job(&waits, "paused");
    space.ok("ai", "recording_cancel", json!({}));
    space.wait_job(&job, "cancelled");
    space.wait_job(&waits, "cancelled");
    for scene in [&mine, &taken] {
        wait_for("the scene to be gone", || {
            let (status, error) = space.api_as("ai", "scene_get", json!({ "scene_id": scene }));
            (status == 404).then(|| assert_eq!(error["error"], "not_found"))
        });
        assert_eq!(space.fails("ai", "turn_take", json!({ "scene_id": scene })), "not_found");
    }
    // They come back with it, and nobody has them.
    let trash = space.ok("ai", "trash_list", json!({}));
    space.ok("ai", "trash_restore", json!({ "item_id": trash["items"][0]["id"] }));
    for scene in [&mine, &taken] {
        let turn = turn_of(&space, scene);
        assert_eq!((&turn["holder"], &turn["taken_back"]), (&json!("none"), &json!(false)));
        let job = space.export("ai", scene);
        space.ok("ai", "export_cancel", json!({ "job_id": job }));
    }
}

#[test]
fn two_windows_of_one_program_are_two() {
    let space = Space::new();
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 2);
    let mut one = Mcp::modern(&space, "claude-code");
    let mut two = Mcp::legacy(&space, "claude-code");
    let scene_of = |mcp: &mut Mcp, name: &str| {
        let who = mcp.tool("status", json!({})).unwrap()["you_are"].clone();
        assert_eq!(who, name);
        let scene = mcp.tool("scene_create", json!({ "recording_id": recording })).unwrap();
        assert_eq!(scene["created_by"], name);
        let turn = mcp.tool("turn_take", json!({ "scene_id": scene["id"] })).unwrap();
        assert_eq!(turn["holder"], name);
        scene["id"].clone()
    };
    let first = scene_of(&mut one, "ai:claude-code");
    let second = scene_of(&mut two, "ai:claude-code-2");
    assert_eq!(code(&two.tool("turn_take", json!({ "scene_id": first })).unwrap_err()), "turn_held");
    assert_eq!(
        code(&two.tool("scene_rename", json!({ "scene_id": first, "name": "x" })).unwrap_err()),
        "turn_required"
    );

    // Both work at the same time, each on its own scene.
    let work = |mut mcp: Mcp, scene: Value, word: &'static str| {
        thread::spawn(move || {
            let track =
                mcp.tool("track_add", json!({ "scene_id": scene, "kind": "fov", "name": word })).unwrap();
            for t in 0..25 {
                let set =
                    json!({ "scene_id": scene, "track_id": track["track_id"], "t": t, "value": 60 + t });
                mcp.tool("keyframe_set", set).unwrap();
            }
            mcp
        })
    };
    let (a, b) = (work(one, first.clone(), "first"), work(two, second.clone(), "second"));
    let (one, two) = (a.join().unwrap(), b.join().unwrap());
    for (scene, word, name) in [(&first, "first", "ai:claude-code"), (&second, "second", "ai:claude-code-2")]
    {
        let scene = space.ok("x", "scene_get", json!({ "scene_id": scene }));
        assert_eq!(scene["tracks"].as_array().unwrap().len(), 1);
        assert_eq!(scene["tracks"][0]["name"], word);
        assert_eq!(scene["tracks"][0]["keyframes"].as_array().unwrap().len(), 25);
        assert!(scene["history"].as_array().unwrap().iter().all(|step| step["by"] == name));
        assert_eq!(scene["history_count"], 26);
    }
    // One window closes, the other is killed. Both let go at once.
    one.close();
    two.kill();
    for scene in [&first, &second] {
        wait_for("letting go", || {
            let turn = space.ok("x", "turn_status", json!({ "scene_id": scene }));
            (turn["holder"] == "none").then_some(())
        });
    }
}

#[test]
fn the_editor_gets_its_cameras_and_its_changes_in_order() {
    use teseract_link::{CameraSource, ToCore};
    let space = Space::new();
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 5);
    let scene = game.tool("scene_create", json!({ "recording_id": recording })).unwrap()["id"].clone();
    let track =
        game.tool("track_add", json!({ "scene_id": scene, "kind": "fov" })).unwrap()["track_id"].clone();
    let id = scene.as_str().unwrap().parse().unwrap();
    let watch = |range, count| ToCore::CameraWatch {
        watch: 1,
        range,
        of: CameraSource::SceneId(id),
        start: 0.0,
        fps: 60.0,
        count,
        only: None,
        draft: None,
    };
    game.send(&watch(1, 5000), Vec::new());
    game.wait_for("all frames, in pieces", |message| match message {
        ToGame::CameraFrames { range: 1, first, count, .. } => (first + count == 5000).then_some(()),
        _ => None,
    });
    // Dragging a keyframe: many changes, and at the end the cameras of the last one.
    for value in 30..90 {
        let set = json!({ "scene_id": scene, "track_id": track, "t": 0, "value": value });
        game.tool("keyframe_set", set).unwrap();
    }
    let last = game.wait_for("the last change", |message| match message {
        ToGame::SceneChanged { revision, .. } => Some(*revision),
        _ => None,
    });
    game.wait_for("its cameras", |message| match message {
        ToGame::CameraFrames { revision, .. } => (*revision == last).then_some(()),
        _ => None,
    });
    // Another range counts from its own beginning.
    game.send(&watch(2, 3), Vec::new());
    game.wait_for("the new range", |message| match message {
        ToGame::CameraFrames { range: 2, first: 0, count: 3, .. } => Some(()),
        _ => None,
    });
    game.tool("scene_delete", json!({ "scene_id": scene })).unwrap();
    game.wait_for("the end", |message| match message {
        ToGame::CameraEnd { error, .. } => Some(assert_eq!(error.error, ErrorCode::NotFound)),
        _ => None,
    });
}

#[test]
fn videos_are_made_in_the_order_they_were_asked_for() {
    let space = Space::new();
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 2);
    let scene = space.scene("ai", &recording, 0.5);
    let asked =
        space.ok("ai", "export_start", json!({ "scene_ids": [scene, scene, scene, scene, scene, scene] }));
    let jobs: Vec<_> = asked["items"]
        .as_array()
        .unwrap()
        .iter()
        .map(|item| item["job_id"].as_str().unwrap().to_owned())
        .collect();
    for job in &jobs {
        space.wait_job(job, "done");
    }
    let mut begun: Vec<String> = Vec::new();
    for message in &*game.heard.lock().unwrap() {
        if let ToGame::ExportChanged { job } = message
            && job.state == teseract_core::ExportState::Running
            && !begun.contains(&job.id.to_string())
        {
            begun.push(job.id.to_string());
        }
    }
    assert_eq!(begun, jobs);
}

#[test]
fn what_a_game_cannot_do_is_said_in_plain_words() {
    use common::game::{Manners, hello};
    use teseract_core::{ClientId, ClientRole};
    let space = Space::new();
    space.start();
    assert_eq!(space.fails("ai", "recording_start", json!({})), "no_client");
    let connect = |version: &str| {
        let hello = teseract_link::Hello {
            mc_version: version.to_owned(),
            ..hello(ClientRole::Main, ClientId::random())
        };
        PretendGame::connect_as(&space.data, &hello, Manners::default()).unwrap()
    };
    let game = connect("26.4.1");
    for (place, code) in [(Place::Menu, "not_in_world"), (Place::Replay, "client_busy")] {
        game.state(place, None, None);
        game.tool("status", json!({})).unwrap();
        assert_eq!(space.fails("ai", "recording_start", json!({})), code);
    }
    game.state(Place::World, None, None);
    game.tool("status", json!({})).unwrap();
    let recording = space.record(&game, "a", 1);
    let scene = space.scene("ai", &recording, 1.0);
    // It never said how it was started, so there is no way to start a hidden one.
    let preview = json!({ "scene_id": scene, "t": [0] });
    assert_eq!(space.fails("ai", "preview_frames", preview.clone()), "no_game_profile");
    let refused =
        |answer: Value| answer["items"][0]["error"]["error"].as_str().unwrap_or_default().to_owned();
    let asked = json!({ "scene_ids": [scene] });
    assert_eq!(refused(space.ok("ai", "export_start", asked.clone())), "no_game_profile");
    game.leave();
    // A game of another version cannot play it, but everything that needs no game works.
    let other = connect("27.1");
    assert_eq!(refused(other.tool("export_start", asked).unwrap()), "version_mismatch");
    space.introduce(&other);
    assert_eq!(space.fails("ai", "preview_frames", preview), "version_mismatch");
    space.ok("ai", "camera_export", json!({ "scene_id": scene, "formats": ["json"] }));
    // The texts follow the setting at once.
    space.ok("ai", "settings_set", json!({ "key": "language", "value": "ko" }));
    let (_, error) = space.api_as("ai", "scene_get", json!({}));
    assert_eq!(error["message"], "꼭 필요한 인자가 빠졌어요: scene_id.");
    let told = space.cli(&["scene_get"]);
    let told = String::from_utf8(told.stderr).unwrap();
    assert!(told.contains("꼭 필요한 인자가 빠졌어요: scene_id."), "{told}");
}

/// Whose turn it is, as somebody sees it who only looks.
fn turn_of(space: &Space, scene: &str) -> Value {
    space.ok("watcher", "turn_status", json!({ "scene_id": scene }))
}

fn restore(space: &Space, deleted: &Value) {
    space.ok("ai", "trash_restore", json!({ "item_id": deleted["item"]["id"] }));
}

#[test]
fn what_comes_back_from_the_trash_belongs_to_nobody() {
    let space = Space::new();
    space.manners(json!({ "frame_ms": 20 }));
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 3);
    let scene = space.scene("ai", &recording, 2.0);
    // The person deletes a scene that an AI has. That takes it back first.
    let job = space.export("ai", &scene);
    let deleted = game.tool("scene_delete", json!({ "scene_id": scene })).unwrap();
    assert_eq!(space.job(&job)["state"], "cancelled");
    assert_eq!(space.fails("ai", "turn_take", json!({ "scene_id": scene })), "not_found");
    restore(&space, &deleted);
    assert_eq!(turn_of(&space, &scene)["holder"], "none");
    let job = space.export("ai", &scene);
    assert_eq!(space.ok("ai", "export_cancel", json!({ "job_id": job }))["state"], "cancelled");

    // The same with the whole recording, after the person took one scene back.
    space.ok("ai", "turn_take", json!({ "scene_id": scene }));
    game.tool("scene_rename", json!({ "scene_id": scene, "name": "mine" })).unwrap();
    assert_eq!(turn_of(&space, &scene)["taken_back"], true);
    let deleted = game.tool("recording_delete", json!({ "recording_id": recording })).unwrap();
    restore(&space, &deleted);
    let turn = turn_of(&space, &scene);
    assert_eq!((&turn["holder"], &turn["taken_back"]), (&json!("none"), &json!(false)));
    space.export("ai", &scene);
}

#[test]
fn a_recording_that_cannot_be_deleted_loses_nothing() {
    let space = Space::new();
    space.manners(json!({ "frame_ms": 100 }));
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 6);
    let scene = space.scene("ai", &recording, 5.0);
    let job = space.export("ai", &scene);
    wait_for("some frames", || (space.job(&job)["frames_done"].as_u64().unwrap() > 3).then_some(()));
    let before = turn_of(&space, &scene);
    // Nothing can be put into this trash.
    let trash = space.data.join("trash");
    let aside = space.data.join("aside");
    if trash.exists() {
        std::fs::rename(&trash, &aside).unwrap();
    }
    std::fs::write(&trash, "in the way").unwrap();
    for _ in 0..2 {
        game.tool("recording_delete", json!({ "recording_id": recording })).unwrap_err();
        assert_eq!(turn_of(&space, &scene), before, "whoever had the scene still has it");
        assert!(["queued", "running"].contains(&space.job(&job)["state"].as_str().unwrap()));
    }
    space.ok("ai", "scene_rename", json!({ "scene_id": scene, "name": "still mine" }));
    std::fs::remove_file(&trash).unwrap();
    if aside.exists() {
        std::fs::rename(&aside, &trash).unwrap();
    }
    game.tool("recording_delete", json!({ "recording_id": recording })).unwrap();
    assert_eq!(space.job(&job)["state"], "cancelled");
}

#[test]
fn what_the_editor_says_counts_in_the_order_it_was_said() {
    let space = Space::new();
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 3);
    let scene = game.tool("scene_create", json!({ "recording_id": recording })).unwrap();
    let scene = scene["id"].as_str().unwrap().to_owned();
    let small = json!({ "width": 64, "height": 36, "fps": 30 });
    game.tool("scene_set_export_settings", json!({ "scene_id": scene, "settings": small })).unwrap();
    let track = game.tool("track_add", json!({ "scene_id": scene, "kind": "fov" })).unwrap();
    let track = track["track_id"].clone();
    let open = |scene: Option<&String>| {
        let (recording, scene) = (recording.parse().ok(), scene.and_then(|scene| scene.parse().ok()));
        game.state(Place::Replay, recording, scene);
    };
    let edits = |from: usize| -> Vec<_> {
        let set =
            |t: usize| json!({ "scene_id": scene, "track_id": track, "t": t as f64 / 10.0, "value": 50 + t });
        (from..from + 20).map(|t| game.begin("keyframe_set", set(t))).collect()
    };
    // The data for other programs has every change that was made before it was asked for.
    open(Some(&scene));
    let work = edits(0);
    let asked = json!({ "scene_id": scene, "formats": ["json"] });
    let made = game.tool("camera_export", asked).unwrap();
    assert!(work.iter().all(|edit| edit.wait_for(std::time::Duration::ZERO).is_some()));
    // The last keyframe is at 1.9 seconds, and a second has 30 pictures.
    assert_eq!(made["frame_count"], 57, "{made}");

    // The person closes the scene right after the last change.
    let work = edits(20);
    open(None);
    for edit in work {
        assert!(matches!(edit.wait(common::LONG).unwrap().0, teseract_link::Outcome::Result(_)));
    }
    wait_for("the scene to be free", || (turn_of(&space, &scene)["holder"] == "none").then_some(()));
    thread::sleep(std::time::Duration::from_millis(300));
    assert_eq!(turn_of(&space, &scene)["holder"], "none");
    space.ok("ai", "turn_take", json!({ "scene_id": scene }));

    // Closing and opening at once does not let go of what is open.
    open(Some(&scene));
    let mut work = edits(0);
    open(None);
    open(Some(&scene));
    work.extend(edits(20));
    work.into_iter().for_each(|edit| drop(edit.wait(common::LONG).unwrap()));
    assert_eq!(turn_of(&space, &scene)["holder"], "human");
    // The game closes with changes under way.
    let _work = edits(0);
    game.leave();
    wait_for("the scene to be free", || (turn_of(&space, &scene)["holder"] == "none").then_some(()));
    thread::sleep(std::time::Duration::from_millis(300));
    assert_eq!(turn_of(&space, &scene)["holder"], "none");
}

#[test]
fn a_command_under_the_name_of_a_window_leaves_the_turn_with_the_window() {
    let space = Space::new();
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 1);
    let mut window = Mcp::modern(&space, "claude-code");
    let scene = window.tool("scene_create", json!({ "recording_id": recording })).unwrap();
    let scene = scene["id"].as_str().unwrap();
    window.tool("turn_take", json!({ "scene_id": scene })).unwrap();
    let taken = space.cli(&["turn_take", "--scene-id", scene, "--as", "claude-code"]);
    assert!(taken.status.success(), "{taken:?}");
    window.close();
    wait_for("letting go", || (turn_of(&space, scene)["holder"] == "none").then_some(()));
}

#[test]
fn no_video_begins_on_what_is_being_deleted() {
    let space = Space::new();
    space.manners(json!({ "frame_ms": 200 }));
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 2);
    for round in 0..10 {
        let scene = space.scene("ai", &recording, 1.0);
        let deleted = thread::scope(|scope| {
            // Many at once, so that the deletion falls into the middle of accepting one.
            for _ in 0..4 {
                scope.spawn(|| space.ok("ai", "export_start", json!({ "scene_ids": vec![&scene; 6] })));
            }
            thread::sleep(std::time::Duration::from_millis(10 + round * 3));
            if round % 2 == 0 {
                game.tool("recording_delete", json!({ "recording_id": recording })).unwrap()
            } else {
                game.tool("scene_delete", json!({ "scene_id": scene })).unwrap()
            }
        });
        let left = space.ok("ai", "export_status", json!({}));
        assert_eq!(left["items"], json!([]), "round {round}");
        restore(&space, &deleted);
    }
}

/// How many states to jump to a recording of so many seconds has when all are there: one at the start, and one for every
/// thirty seconds.
fn all_starts(seconds: u64) -> usize {
    (seconds as usize - 1) / 30 + 1
}

fn has_hidden_game(space: &Space) -> bool {
    let status = space.ok("watcher", "status", json!({}));
    !status["background_games"]["games"].as_array().unwrap().is_empty()
}

#[test]
fn every_recording_gets_its_restart_points_when_a_hidden_game_is_there() {
    let space = Space::new();
    // Things go wrong at first.
    space.manners(json!({ "no_points": 2 }));
    space.start();
    let game = space.game();
    let long = [100, 400].map(|seconds| (space.record(&game, "old", seconds), seconds));
    let never = space.record(&game, "broken", 100);
    space.manners(json!({ "no_points": 2, "no_points_of": never }));
    space.kill();
    // They are from an earlier core, and nobody looks at them.
    space.start();
    let game = space.game();
    let new = space.record(&game, "new", 70);
    thread::sleep(std::time::Duration::from_millis(1500));
    assert!(!has_hidden_game(&space), "no game is started for it");
    assert_eq!(game.starts(&long[0].0), [0]);
    let scene = space.scene("ai", &new, 1.0);
    space.ok("ai", "preview_frames", json!({ "scene_id": scene, "t": [0] }));
    for (recording, seconds) in [&long[0], &long[1], &(new, 70)] {
        wait_for("all restart points", || {
            (game.starts(recording).len() == all_starts(*seconds)).then_some(())
        });
    }
    // One that never works is given up, and the log says so.
    let tries = || space.log().matches(&format!("restart points of {never}")).count();
    wait_for("giving up", || space.log().contains("no more tries").then_some(()));
    let tried = tries();
    assert!((3..=5).contains(&tried), "{}", space.log());
    // The next recording does not wait for another preview.
    let next = space.record(&game, "next", 100);
    wait_for("its restart points", || (game.starts(&next).len() == all_starts(100)).then_some(()));
    assert_eq!((tries(), game.starts(&never)), (tried, vec![0]));
    let asked = game.heard.lock().unwrap().iter().any(|one| matches!(one, ToGame::MakeRestartPoints { .. }));
    assert!(!asked, "the user's game never does this");
}

#[test]
fn the_users_game_makes_restart_points_by_the_way() {
    let space = Space::new();
    space.start();
    let game = space.game();
    let started = space.ok("ai", "recording_start", json!({}));
    let id = started["recording_id"].as_str().unwrap().to_owned();
    // The state of tick 600 arrives five seconds after it. In the middle of a second there is no place for one.
    game.play_seconds(35);
    game.point(600);
    game.point(610);
    game.play_seconds(35);
    game.point(1200);
    // Nobody needs one while nothing goes on.
    space.ok("ai", "recording_pause", json!({}));
    game.point(1300);
    space.ok("ai", "recording_resume", json!({}));
    game.play_seconds(75);
    assert_eq!(space.ok("ai", "recording_stop", json!({}))["state"], "finished");
    wait_for("the end", || {
        (space.ok("ai", "recording_info", json!({ "recording_id": id }))["state"] == "finished").then_some(())
    });
    assert_eq!(game.starts(&id), [0, 600, 1200, 1400]);

    // Later somebody plays it, and the game comes by where one is missing.
    assert_eq!(game.keep_point(&id, 2000), Ok(json!({})));
    assert_eq!(game.starts(&id), [0, 600, 1200, 1400, 2000]);
    for wrong in [2000, 2010, 99_999_999] {
        assert_eq!(code(&game.keep_point(&id, wrong).unwrap_err()), "internal", "{wrong}");
    }
    let gone = "00000000-0000-4000-8000-000000000009";
    assert_eq!(code(&game.keep_point(gone, 600).unwrap_err()), "not_found");
    assert_eq!(game.starts(&id), [0, 600, 1200, 1400, 2000]);
    assert!(!has_hidden_game(&space), "nobody started a game for it");

    // A hidden game adds only what is missing, although it would have chosen other ticks.
    let scene = space.scene("ai", &id, 1.0);
    space.ok("ai", "preview_frames", json!({ "scene_id": scene, "t": [0] }));
    wait_for("the rest", || (game.starts(&id).len() > 5).then_some(()));
    thread::sleep(std::time::Duration::from_secs(2));
    assert_eq!(game.starts(&id), [0, 600, 1200, 1400, 2000, 2600]);
}

#[test]
fn restart_points_hold_up_nobody_and_do_not_keep_the_core() {
    let space = Space::with("core_idle_seconds = 4");
    space.manners(json!({ "point_ms": 600 }));
    space.start();
    let game = space.game();
    let recordings = [600, 600, 600].map(|seconds| space.record(&game, "a", seconds));
    let small = space.record(&game, "b", 5);
    let scene = space.scene("ai", &small, 1.0);
    let look = || space.ok("ai", "preview_frames", json!({ "scene_id": scene, "t": [0] }));
    look();
    let made = |game: &PretendGame| recordings.iter().map(|one| game.starts(one).len()).sum::<usize>();
    wait_for("the first points", || (made(&game) > recordings.len()).then_some(()));
    // All of them take more than thirty seconds, and an AI gets its picture in between.
    let begun = std::time::Instant::now();
    look();
    assert!(begun.elapsed().as_secs() < 8, "{:?}", begun.elapsed());
    space.ok("ai", "turn_release", json!({ "scene_id": scene }));
    let all = recordings.len() * all_starts(600);
    assert!(made(&game) < all);
    // The person leaves. Nobody waits for the rest, so the core and the hidden game go too.
    game.leave();
    let left = std::time::Instant::now();
    space.wait_until_gone();
    assert!(left.elapsed().as_secs() < 20, "{:?}", left.elapsed());
    // The next one goes on.
    space.manners(json!({}));
    space.start();
    let game = space.game();
    let before = made(&game);
    assert!((recordings.len() + 1..all).contains(&before), "{before} of {all}");
    look();
    wait_for("the rest", || (made(&game) == all).then_some(()));
}

#[test]
fn restart_points_wait_while_a_person_records_or_is_at_a_scene() {
    let space = Space::new();
    space.manners(json!({ "point_ms": 100 }));
    space.start();
    let game = space.game();
    let long = space.record(&game, "a", 1200);
    let small = space.record(&game, "b", 5);
    let scene = space.scene("ai", &small, 1.0);
    let made = || game.starts(&long).len();
    space.ok("ai", "preview_frames", json!({ "scene_id": scene, "t": [0] }));
    let goes_on = |what: &str| {
        let before = made();
        wait_for(what, || (made() > before).then_some(()));
    };
    let rests = |what: &str| {
        // What is under way comes to its end.
        thread::sleep(std::time::Duration::from_millis(1200));
        let before = made();
        assert!(before < all_starts(1200), "{what}: there is nothing left to make");
        thread::sleep(std::time::Duration::from_millis(2500));
        assert_eq!(made(), before, "{what}");
    };
    goes_on("the first points");
    space.ok("ai", "recording_start", json!({ "name": "c" }));
    game.play_seconds(2);
    rests("while a person records");
    space.ok("ai", "recording_stop", json!({}));
    goes_on("points after the recording");
    game.state(Place::Replay, small.parse().ok(), scene.parse().ok());
    rests("while a person is at a scene");
    game.state(Place::World, None, None);
    goes_on("points after the person left the scene");
}

#[test]
fn a_video_whose_game_breaks_in_opengl_is_finished_and_says_that_its_look_changed() {
    let space = Space::new();
    space.manners(json!({ "frame_ms": 5, "opengl_breaks_at": 40 }));
    space.start();
    let game = space.game();
    let mut profile = space.profile();
    profile.game_args.extend(["--graphicsBackend", "OPENGL"].map(str::to_owned));
    profile.started_at = 2;
    game.send(&teseract_link::ToCore::LaunchProfile { profile }, Vec::new());
    game.tool("status", json!({})).unwrap();
    let recording = space.record(&game, "a", 4);
    let scene = space.scene("ai", &recording, 3.0);
    let job = space.export("ai", &scene);
    // The second game comes by itself. If it still draws like the first one, it breaks in the same way at once. If the core
    // knows by then what ended the first one, it draws in the other way.
    let ended = wait_for("the end of the first try", || {
        let now = space.job(&job);
        matches!(now["state"].as_str(), Some("failed" | "done")).then_some(now)
    });
    if ended["state"] == "failed" {
        assert!(ended["frames_done"].as_u64().unwrap() > 0 && ended.get("note").is_none(), "{ended}");
        space.ok("ai", "export_resume", json!({ "job_id": job }));
    }
    let done = space.wait_job(&job, "done");
    let note = done["note"].as_str().unwrap();
    assert!(note.contains("OpenGL") && note.contains("Vulkan"), "{done}");
    // The next one is drawn in one go.
    let next = space.export("ai", &scene);
    assert!(space.wait_job(&next, "done").get("note").is_none());
}

/// Another program needs the memory. Nobody has to ask for the video again when there is room.
#[test]
fn a_video_waits_until_there_is_memory_and_goes_on_by_itself() {
    let space = Space::new();
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 4);
    let scene = space.scene("ai", &recording, 1.0);
    let all = SystemMemory.measure().unwrap().all as f64 / f64::from(1 << 30);
    let needs = |gb: f64| space.ok("ai", "settings_set", json!({ "key": "worker_memory_gb", "value": gb }));
    // It would wait for ever for more than there is.
    needs(all + 1.0);
    let failed = space.wait_job(&space.export("ai", &scene), "failed");
    assert_eq!(code(&failed["error"]), "not_enough_memory");
    // As much as may be waited for. The system and the tests need more than the rest.
    let most = ((all - 2.0) * 100.0).floor() / 100.0;
    needs(most);
    let job = space.export("ai", &scene);
    let waits = wait_for("the reason", || {
        let now = space.job(&job);
        now.get("note").is_some().then_some(now)
    });
    assert_eq!((&waits["state"], &waits["error"]), (&json!("queued"), &Value::Null), "{waits}");
    let note = waits["note"].as_str().unwrap();
    assert!(note.contains("Not enough memory") && note.contains("(worker_memory_gb)"), "{waits}");
    // The person reads it, too.
    let told = |job: &teseract_core::ExportJob| job.note.as_ref().is_some_and(|note| note.contains("memory"));
    wait_for("the news in the editor", || {
        let heard = game.heard.lock().unwrap();
        heard.iter().any(|one| matches!(one, ToGame::ExportChanged { job } if told(job))).then_some(())
    });
    // Whoever waits for a picture hears at once that there will be none.
    let look = json!({ "scene_id": scene, "t": [0] });
    assert_eq!(space.fails("ai", "preview_frames", look), "not_enough_memory");
    needs(0.05);
    assert!(space.wait_job(&job, "done").get("note").is_none());
}

/// The recording needs more than a hidden game may use. That is said once, with what to set.
#[test]
fn a_game_with_too_little_memory_says_what_to_set() {
    let space = Space::new();
    space.manners(json!({ "no_memory": true }));
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 4);
    let scene = space.scene("ai", &recording, 1.0);
    let tells = |error: &Value| {
        assert_eq!(code(error), "not_enough_memory", "{error}");
        assert!(error["hint"].as_str().unwrap().contains("(worker_memory_gb) to 1"), "{error}");
    };
    let look = json!({ "scene_id": scene, "t": [0] });
    let (_, error) = space.api_as("ai", "preview_frames", look);
    tells(&error);
    let job = space.wait_job(&space.export("ai", &scene), "failed");
    tells(&job["error"]);
}

/// The person's own game has its memory from the launcher. The setting for hidden games would not help.
#[test]
fn the_users_game_without_memory_is_told_about_the_launcher() {
    let space = Space::new();
    space.start();
    let manners = Manners { no_memory: true, ..Manners::default() };
    let game = PretendGame::connect(&space.data, ClientRole::Main, ClientId::random(), manners).unwrap();
    space.introduce(&game);
    let recording = space.record(&game, "a", 4);
    let scene = space.scene("ai", &recording, 1.0);
    space.ok("ai", "turn_release", json!({ "scene_id": scene }));
    let started = game.tool("export_start", json!({ "scene_ids": [scene] })).unwrap();
    let failed = space.wait_job(started["items"][0]["job_id"].as_str().unwrap(), "failed");
    let error = &failed["error"];
    assert_eq!(code(error), "export_failed", "{error}");
    let words = format!("{} {}", error["message"], error["hint"]);
    assert!(words.contains("launcher") && !words.contains("worker_memory_gb"), "{words}");
}

/// What only the editor asks for, and how it is answered.
#[test]
fn the_editor_can_undo_all_of_it_and_hears_its_own_language() {
    let space = Space::new();
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 3);
    let scene = game.tool("scene_create", json!({ "recording_id": recording })).unwrap();
    let scene = scene["id"].as_str().unwrap().to_owned();
    let with = json!({ "scene_id": scene, "kind": "fov", "keyframes": [{ "t": 0, "value": 50 }, { "t": 1, "value": 60 }] });
    let made = game.tool("track_add_with_keyframes", with.clone()).unwrap();
    assert_eq!(made["keyframe_ids"].as_array().unwrap().len(), 2, "{made}");
    let half = json!({ "scene_id": scene, "track_id": made["track_id"], "t": 0.5 });
    let half_way = game.tool("keyframe_add", half.clone()).unwrap();
    let now = game.tool("scene_get", json!({ "scene_id": scene })).unwrap();
    let key = &now["tracks"][0]["keyframes"][1];
    assert_eq!((&key["id"], &key["t"], &key["value"]), (&half_way["keyframe_id"], &json!(0.5), &json!(55.0)));
    game.tool("undo", json!({ "scene_id": scene })).unwrap();
    // An AI does not even hear of it.
    space.ok("ai", "turn_release", json!({ "scene_id": scene }));
    assert_eq!(space.fails("ai", "keyframe_add", half), "not_found");
    assert_eq!(space.fails("ai", "track_add_with_keyframes", with), "not_found");

    let rename =
        |i: usize| json!({ "scene_id": scene, "track_id": made["track_id"], "name": format!("name {i}") });
    (0..120).for_each(|i| drop(game.tool("track_update", rename(i)).unwrap()));
    let look = || game.tool("scene_get", json!({ "scene_id": scene })).unwrap();
    let is_done = |scene: &Value| -> Vec<bool> {
        scene["history"].as_array().unwrap().iter().map(|step| step["undone"] == false).collect()
    };
    // Wherever somebody is in the history, the next steps on both sides are there.
    for round in 0..121 {
        let done = is_done(&look());
        assert!(done.contains(&true), "round {round}");
        assert_eq!(done.contains(&false), round > 0, "round {round}");
        game.tool("undo", json!({ "scene_id": scene })).unwrap();
    }
    let now = look();
    assert!(!is_done(&now).contains(&true));
    assert_eq!((now["tracks"].as_array().unwrap().len(), &now["history_count"]), (0, &json!(121)));
    for _ in 0..121 {
        assert!(is_done(&look()).contains(&false));
        game.tool("redo", json!({ "scene_id": scene })).unwrap();
    }
    let gone = json!({ "scene_id": scene, "keyframe_ids": made["keyframe_ids"] });
    game.tool("keyframes_remove_bulk", gone.clone()).unwrap();
    assert_eq!(look()["history_count"], 122);

    // What it hears is in the language of the game, unless the settings name one.
    let ids = (recording.parse().ok(), scene.parse().ok());
    let says = |language: &str| {
        game.state_in(Place::Replay, ids.0, ids.1, language);
        let error = game.tool("keyframes_remove_bulk", gone.clone()).unwrap_err();
        error["message"].as_str().unwrap().to_owned()
    };
    assert_eq!(says("ko_kr"), "This keyframe is not there any more.");
    space.ok("ai", "settings_set", json!({ "key": "language", "value": "auto" }));
    assert_eq!(says("ko_kr"), "키프레임을 찾지 못했어요.");
    assert_eq!(says("en_us"), "This keyframe is not there any more.");
}

/// What a person reads about videos and names, where an AI reads names of tools.
#[test]
fn a_person_reads_no_names_of_tools_about_videos() {
    let space = Space::new();
    space.start();
    space.ok("ai", "settings_set", json!({ "key": "language", "value": "auto" }));
    let game = space.game();
    let recording = space.record(&game, "a", 3);
    game.state_in(Place::Replay, recording.parse().ok(), None, "ko_kr");
    game.tool("status", json!({})).unwrap();
    // Whoever makes it, a new scene has a name in the language of the player.
    let scene = space.ok("ai", "scene_create", json!({ "recording_id": recording }));
    assert_eq!(scene["name"], "장면 1");
    let asked = json!({ "scene_ids": [scene["id"]] });
    let words = |answer: &Value| {
        let error = &answer["items"][0]["error"];
        assert_eq!(error["error"], "invalid_argument", "{answer}");
        format!("{} {}", error["message"].as_str().unwrap(), error["hint"].as_str().unwrap())
    };
    let theirs = words(&game.tool("export_start", asked.clone()).unwrap());
    assert!(theirs.contains("키프레임") && !theirs.contains('_'), "{theirs}");
    assert!(words(&space.ok("ai", "export_start", asked)).contains("scene_set_range"));

    // A video that ended badly.
    let scene = space.scene("ai", &recording, 2.0);
    let job = game.tool("export_start", json!({ "scene_ids": [scene] })).unwrap();
    let job = job["items"][0]["job_id"].as_str().unwrap().to_owned();
    let order = game.wait_for("the order", |message| match message {
        ToGame::ExportBegin { order, .. } => Some(order.clone()),
        _ => None,
    });
    let fault = teseract_link::GameFault {
        error: teseract_core::ErrorCode::ExportFailed,
        detail: Some("recording_closed".to_owned()),
    };
    let broken = teseract_link::ToCore::ExportState {
        job_id: order.job_id,
        generation: order.ring.generation,
        state: teseract_link::ExportGameState::Failed,
        next_frame: 0,
        error: Some(fault),
        without: Vec::new(),
    };
    game.send(&broken, Vec::new());
    let failed = space.wait_job(&job, "failed");
    assert!(failed["error"]["hint"].as_str().unwrap().contains("export_resume"), "{failed}");
    let theirs = game.tool("export_status", json!({ "job_id": job })).unwrap();
    assert!(!theirs["error"]["hint"].as_str().unwrap().contains("export_"), "{}", theirs["error"]);
    let told = wait_for("the news", || {
        game.heard.lock().unwrap().iter().rev().find_map(|message| match message {
            ToGame::ExportChanged { job } => job.error.clone(),
            _ => None,
        })
    });
    assert!(!told.hint.contains("export_"), "{told:?}");

    // In the language of the game, whatever that of the core is, and with the name of the scene.
    let in_korean = |text: &str| text.chars().any(|letter| ('가'..='힣').contains(&letter));
    let message = |job: &Value| job["error"]["message"].as_str().unwrap().to_owned();
    assert!(in_korean(&told.message), "{told:?}");
    assert!(in_korean(&message(&theirs)), "{theirs}");
    assert_eq!(theirs["name"], space.ok("ai", "scene_get", json!({ "scene_id": scene }))["name"]);
    game.state_in(Place::Replay, recording.parse().ok(), None, "en_us");
    let listed = game.tool("exports_list", json!({})).unwrap();
    assert!(!in_korean(&message(&listed["items"][0])), "{listed}");
}

/// The problems in the status, as the editor gets them.
fn problems(game: &PretendGame) -> Vec<Value> {
    game.tool("status", json!({})).unwrap()["problems"].as_array().unwrap().clone()
}

#[test]
fn recordings_on_a_disk_that_was_given_up_are_not_forgotten() {
    let space = Space::new();
    space.start();
    let game = space.game();
    space.record(&game, "a", 2);
    let (away, gone) = (space.path().join("disk"), space.path().join("gone"));
    space.ok("ai", "settings_set", json!({ "key": "recordings_dir", "value": away }));
    std::fs::rename(&away, &gone).unwrap();

    // As long as nobody gives it up, the status says which disk is missing.
    let words = |problem: &Value| {
        let text = format!("{} {}", problem["message"].as_str().unwrap(), problem["hint"].as_str().unwrap());
        assert!(!text.contains("recordings_dir"), "{text}");
        text
    };
    let missing = problems(&game);
    assert_eq!(missing.len(), 1, "{missing:?}");
    assert!(words(&missing[0]).contains(away.to_str().unwrap()));

    game.tool("settings_set", json!({ "key": "recordings_dir", "value": null })).unwrap();
    assert_eq!(space.ok("ai", "recordings_list", json!({}))["items"], json!([]));
    let away_now = problems(&game);
    assert_eq!(away_now.len(), 1, "{away_now:?}");
    assert_eq!(away_now[0]["setting"], "recordings_dir");
    assert!(words(&away_now[0]).contains(away.to_str().unwrap()));

    assert_eq!(away_now[0]["there"], false);
    std::fs::rename(&gone, &away).unwrap();
    assert_eq!(problems(&game)[0]["there"], true);
    game.tool("settings_set", json!({ "key": "recordings_dir", "value": away })).unwrap();
    assert_eq!(problems(&game), [] as [Value; 0]);
    assert_eq!(space.ok("ai", "recordings_list", json!({}))["items"].as_array().unwrap().len(), 1);
}

#[test]
fn an_ffmpeg_that_is_none_is_refused_when_it_is_chosen() {
    let space = Space::new();
    space.start();
    let before = space.ok("ai", "settings_get", json!({}))["ffmpeg_path"].clone();
    let file = |name: &str, content: &[u8]| {
        let path = space.path().join(name);
        std::fs::write(&path, content).unwrap();
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            std::fs::set_permissions(&path, std::fs::Permissions::from_mode(0o755)).unwrap();
        }
        path
    };
    let refused = |path: &std::path::Path| {
        let (_, error) = space.api_as("ai", "settings_set", json!({ "key": "ffmpeg_path", "value": path }));
        assert_eq!(error["error"], "invalid_argument", "{error}");
        assert_eq!(space.ok("ai", "settings_get", json!({}))["ffmpeg_path"], before, "the old one stays");
        format!("{} {}", error["message"].as_str().unwrap(), error["hint"].as_str().unwrap())
    };
    assert!(refused(&space.path().join("nowhere")).contains("no such file"));
    assert!(refused(space.path()).contains("a folder"));
    assert!(refused(&file("ffmpeg.zip", b"PK\x03\x04 and more")).contains("Unpack"));
    assert!(refused(&file("ffmpeg.txt", b"hello")).contains("not ffmpeg"));
    // Another program, which works well.
    assert!(refused(std::path::Path::new(env!("CARGO_BIN_EXE_teseract"))).contains("not ffmpeg"));
    let good = space.path().join(format!("mine{}", std::env::consts::EXE_SUFFIX));
    std::fs::copy(before.as_str().unwrap(), &good).unwrap();
    // Reading a pipe would never end, and a device is no program.
    #[cfg(unix)]
    {
        let pipe = space.path().join("pipe");
        assert!(std::process::Command::new("mkfifo").arg(&pipe).status().unwrap().success());
        for odd in [&pipe, std::path::Path::new("/dev/null")] {
            assert!(refused(odd).contains("not a file"));
        }
    }
    // The same good file, but as another computer would give it. Not even looked at.
    #[cfg(windows)]
    {
        let local = good.display().to_string().replacen(':', "$", 1);
        for start in [r"\\localhost\", r"\\?\UNC\localhost\", "//localhost/", r"\\.\UNC\localhost\"] {
            assert!(refused(std::path::Path::new(&format!("{start}{local}"))).contains("this computer"));
        }
        for key in ["recordings_dir", "exports_dir"] {
            let away = format!(r"\\localhost\{}\away", local.rsplit_once('\\').unwrap().0);
            let (_, error) = space.api_as("ai", "settings_set", json!({ "key": key, "value": away }));
            assert_eq!(error["error"], "invalid_argument", "{error}");
            assert!(error["message"].as_str().unwrap().contains("this computer"), "{error}");
        }
        assert!(!space.path().join("away").exists());
    }
    space.ok("ai", "settings_set", json!({ "key": "ffmpeg_path", "value": good }));
    space.ok("ai", "settings_set", json!({ "key": "ffmpeg_path", "value": null }));
}

#[test]
fn the_editor_knows_the_quality_that_comes_by_itself() {
    let space = Space::new();
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 2);
    let scene = space.ok("ai", "scene_create", json!({ "recording_id": recording }))["id"].clone();
    let auto = || game.tool("scene_get", json!({ "scene_id": scene })).unwrap()["automatic_mbps"].clone();
    assert_eq!(auto(), 40.0);
    space.ok("ai", "turn_take", json!({ "scene_id": scene }));
    let large = json!({ "scene_id": scene, "settings": { "width": 3840, "height": 2160 } });
    space.ok("ai", "scene_set_export_settings", large);
    assert_eq!(auto(), 160.0);
}

/// One move of the hand that touches several tracks: a camera with a tilt, while there is no track for the tilt yet.
#[test]
fn the_editor_puts_a_camera_and_its_tilt_down_at_once() {
    let space = Space::new();
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 3);
    let scene = game.tool("scene_create", json!({ "recording_id": recording })).unwrap()["id"].clone();
    let see = || game.tool("scene_get", json!({ "scene_id": scene })).unwrap();
    let camera = json!({ "pos": [1, 70, 2], "yaw": 10, "pitch": 20 });
    let first = json!({ "scene_id": scene, "tracks": [
        { "kind": "camera", "name": "Main", "keyframes": [{ "t": 1, "value": camera }] },
        { "kind": "roll", "color": "#ff0000", "keyframes": [{ "t": 1, "value": 15 }] },
    ] });
    let made = game.tool("tracks_put", first.clone()).unwrap()["tracks"].clone();
    let now = see();
    assert_eq!(now["tracks"][0]["name"], "Main");
    assert_eq!(now["tracks"][1]["color"], "#ff0000");
    for track in 0..2 {
        assert_eq!(now["tracks"][track]["id"], made[track]["track_id"]);
        assert_eq!(now["tracks"][track]["keyframes"][0]["id"], made[track]["keyframe_ids"][0]);
    }
    assert_eq!(now["history_count"], 1);
    // The next one goes to the tracks that are there now.
    let next = json!({ "scene_id": scene, "tracks": [
        { "track_id": made[0]["track_id"], "keyframes": [{ "t": 2, "value": camera }] },
        { "track_id": made[1]["track_id"], "keyframes": [{ "t": 2, "value": -5 }] },
    ] });
    game.tool("tracks_put", next.clone()).unwrap();
    assert_eq!(see()["history_count"], 2);
    game.tool("undo", json!({ "scene_id": scene })).unwrap();
    assert_eq!(see()["tracks"], now["tracks"]);

    // The tilt of the first view stays, though a later one is put down with another tilt.
    let later = json!({ "scene_id": scene, "tracks": [
        { "track_id": made[1]["track_id"], "keyframes": [{ "t": 9, "value": 30 }], "stays_until": 5, "holds": true, "stays_from": 12 },
    ] });
    game.tool("tracks_put", later).unwrap();
    let rolls = see()["tracks"][1]["keyframes"].clone();
    let rolls: Vec<_> = rolls
        .as_array()
        .unwrap()
        .iter()
        .map(|k| (k["t"].as_f64().unwrap(), k["value"].as_f64().unwrap()))
        .collect();
    assert_eq!(rolls, [(1.0, 15.0), (5.0, 15.0), (9.0, 30.0), (12.0, 15.0)]);
    game.tool("undo", json!({ "scene_id": scene })).unwrap();

    // Whatever is wrong with the second one, the first is not there either, and the text says which it is.
    let ids = "00000000-0000-4000-8000-000000000000";
    for (bad, says) in [
        (json!({ "keyframes": [{ "t": 1, "value": 1 }] }), "Track 2: "),
        (json!({ "track_id": ids, "kind": "fov", "keyframes": [{ "t": 1, "value": 1 }] }), "Track 2: "),
        (json!({ "kind": "fov" }), "Track 2: "),
        (json!({ "kind": "fov", "keyframes": [{ "t": -1, "value": 1 }] }), "Track 2: Keyframe 1: "),
        (json!({ "kind": "orbit", "keyframes": [{ "t": 1, "value": 1 }] }), ""),
        (json!({ "kind": "speed", "keyframes": [{ "t": 1, "value": -1 }] }), ""),
        (json!({ "track_id": ids, "keyframes": [{ "t": 1, "value": 1 }] }), ""),
    ] {
        let mut both = first.clone();
        both["tracks"][1] = bad;
        let error = game.tool("tracks_put", both).unwrap_err();
        assert!(["invalid_argument", "not_found"].contains(&code(&error)), "{error}");
        assert!(error["message"].as_str().unwrap().starts_with(says), "{error}");
        assert_eq!(see()["tracks"], now["tracks"]);
    }
    // An AI has the scene: the person takes it back by working on it, and the AI cannot go on.
    game.tool("turn_release", json!({ "scene_id": scene })).unwrap();
    space.ok("ai", "turn_take", json!({ "scene_id": scene }));
    game.tool("tracks_put", next).unwrap();
    assert_eq!(see()["turn"]["holder"], "human");
    assert_eq!(space.fails("ai", "scene_rename", json!({ "scene_id": scene, "name": "x" })), "taken_over");
    assert_eq!(space.fails("ai", "tracks_put", first), "not_found");
}

/// Whoever recorded can be the hero too, and what a scene says already can be taken back.
#[test]
fn hiding_knows_who_is_in_the_recording() {
    let space = Space::new();
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 3);
    let scene = space.scene("ai", &recording, 1.0);
    let now = space.ok("ai", "summary_at", json!({ "recording_id": recording, "tick": 10 }));
    let set = |visible: Value| json!({ "scene_id": scene, "visible": visible });
    let recorder = now["recorder"]["uuid"].as_str().unwrap();
    let entity = now["entities"][0]["uuid"].as_str().unwrap();
    let answer = space.ok("ai", "scene_set_visible", set(json!({ "players": false, recorder: true })));
    assert_eq!(answer, set(json!({ "players": false, recorder: true })));
    space.ok("ai", "scene_set_visible", set(json!({ format!("nametag:{entity}"): true })));
    let stranger = "nametag:00000000-0000-4000-8000-000000000000";
    let error = space.fails("ai", "scene_set_visible", set(json!({ "blocks": false, stranger: true })));
    assert_eq!(error, "not_found");
    assert_eq!(
        space.ok("ai", "scene_get", json!({ "scene_id": scene }))["visible"].as_object().unwrap().len(),
        3
    );
}

/// A picture that lacks something says so, at the picture and in words, together with what the game cannot show.
#[test]
fn a_preview_says_what_is_missing_on_it() {
    let space = Space::new();
    space.manners(json!({ "without": ["fog"], "land_from": 12 }));
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 3);
    let scene = space.scene("ai", &recording, 2.0);
    let ask = |t: Value| space.ok("ai", "preview_frames", json!({ "scene_id": scene, "t": t }));
    let answer = ask(json!([0, 0.5, 1]));
    let note = answer["note"].as_str().unwrap();
    assert!(
        note.contains("at 0, 0.5 s") && note.contains("tick 12") && note.contains("0.6 s of the scene"),
        "{note}"
    );
    assert!(note.contains("fog"), "both are in one note: {note}");
    assert_eq!(answer["items"][0].get("incomplete"), None, "it is complete, the recording is not: {answer}");
    let later = ask(json!([1]));
    assert!(!later["note"].as_str().unwrap().contains("land"), "{later}");
}

#[test]
fn a_preview_that_gave_up_says_so() {
    let space = Space::new();
    space.manners(json!({ "incomplete": true }));
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 3);
    let scene = space.scene("ai", &recording, 2.0);
    let answer = space.ok("ai", "preview_frames", json!({ "scene_id": scene, "t": [0.5, 1] }));
    assert!(answer["items"].as_array().unwrap().iter().all(|one| one["incomplete"] == true), "{answer}");
    let note = answer["note"].as_str().unwrap();
    assert!(note.contains("at 0.5, 1 s") && note.contains("30 seconds"), "{note}");
}

fn refused(space: &Space, tool: &str, args: Value) -> Value {
    let (status, body) = space.api_as("ai", tool, args.clone());
    assert_ne!(status, 200, "{tool} {args}: {body}");
    body
}

/// Looking around needs no scene and no turn, leaves no trace in the scenes there are, and gives numbers for keyframes.
#[test]
fn an_ai_looks_around_without_a_scene() {
    let space = Space::new();
    space.manners(json!({ "land_from": 12 }));
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 5);
    let ask =
        |views: Value| space.ok("ai", "scout_frames", json!({ "recording_id": recording, "views": views }));
    let answer = ask(json!([
        { "tick": 50, "pos": [0, 64, 0], "look_at": [-10, 64, 0] },
        { "tick": 3, "pos": [1, 70, 2], "yaw": 10, "pitch": 20, "fov": 40 },
    ]));
    let items = answer["items"].as_array().unwrap();
    let first = &items[0];
    assert_eq!(
        (&first["tick"], &first["yaw"], &first["pitch"], &first["fov"]),
        (&json!(50), &json!(90.0), &json!(0.0), &json!(70.0))
    );
    assert_eq!(items[1]["pos"], json!([1.0, 70.0, 2.0]));
    assert!(items.iter().all(|one| one["png"].is_string()), "{answer}");
    let note = answer["note"].as_str().unwrap();
    assert!(note.contains("at tick 3.") && !note.contains("scene"), "{note}");
    let scenes = space.ok("ai", "scenes_list", json!({ "recording_id": recording }));
    assert_eq!(scenes["items"], json!([]));

    let wrong = |view: Value| {
        let args = json!({ "recording_id": recording, "views": [{ "tick": 0, "pos": [0, 0, 0], "yaw": 0, "pitch": 0 }, view] });
        let error = refused(&space, "scout_frames", args);
        assert_eq!(error["error"], "invalid_argument", "{error}");
        assert!(error["message"].as_str().unwrap().starts_with("View 2: "), "{error}");
    };
    wrong(json!({ "tick": 0, "pos": [0, 0, 0] }));
    wrong(json!({ "tick": 0, "pos": [0, 0, 0], "yaw": 1 }));
    wrong(json!({ "tick": 0, "pos": [0, 0, 0], "yaw": 1, "pitch": 1, "look_at": [1, 1, 1] }));
    wrong(json!({ "tick": 0, "pos": [0, 0, 0], "look_at": [0, 0, 0] }));
    wrong(json!({ "tick": 0, "pos": [0, 0], "look_at": [0, 0, 1] }));
    wrong(json!({ "tick": 0, "pos": [0, 1e9, 0], "look_at": [0, 0, 1] }));
    wrong(json!({ "tick": 0, "pos": [0, 0, 0], "yaw": 1, "pitch": 1, "fov": 171 }));
    wrong(json!({ "tick": 100, "pos": [0, 0, 0], "yaw": 1, "pitch": 1 }));
    let many = vec![json!({ "tick": 0, "pos": [0, 0, 0], "yaw": 1, "pitch": 1 }); 33];
    let args = json!({ "recording_id": recording, "views": many });
    assert_eq!(refused(&space, "scout_frames", args)["error"], "invalid_argument");
}

#[test]
fn an_ai_asks_what_is_in_the_way() {
    let space = Space::new();
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 5);
    let pig = common::game::PIG;
    let args = |checks: Value| json!({ "recording_id": recording, "checks": checks });
    let checks = args(json!([
        { "tick": 90, "from": [0, 64, 0], "to": [10, 64, 0] },
        { "tick": 60, "from": [0, 70, 0], "to_uuid": pig },
        { "tick": 90, "from": [5.5, 64, 0] },
        { "tick": 0, "from": [90, 64, 0], "to": [120, 64, 0] },
    ]));
    let answer = space.ok("ai", "scout_sight", checks);
    let items = answer["items"].as_array().unwrap();
    // In the order of the questions, although the game went through the ticks in its own.
    assert_eq!(items.iter().map(|one| one["tick"].as_u64().unwrap()).collect::<Vec<_>>(), [90, 60, 90, 0]);
    assert_eq!((&items[0]["clear"], &items[0]["distance"]), (&json!(false), &json!(10.0)));
    assert_eq!(
        (&items[0]["obstacle"]["kind"], &items[0]["obstacle"]["distance"]),
        (&json!("leaves"), &json!(4.0))
    );
    assert_eq!(items[0]["first_solid"]["pos"], json!([5, 64, 0]));
    assert_eq!((&items[1]["clear"], &items[1]["to"]), (&json!(true), &json!([1.0, 64.75, 10.0])));
    assert_eq!((&items[1]["obstacle"], &items[1]["inside"]), (&Value::Null, &Value::Null));
    assert_eq!(items[2]["inside"]["block"], "minecraft:stone");
    assert_eq!(items[2].get("clear"), None, "nothing was to be seen: {answer}");
    assert_eq!((&items[3]["clear"], &items[3]["no_land_at"]), (&json!(false), &json!([100, 64, 0])));

    let wrong = |check: Value| refused(&space, "scout_sight", args(json!([check])));
    assert_eq!(wrong(json!({ "tick": 5, "from": [0, 64, 0], "to_uuid": pig }))["error"], "invalid_argument");
    assert_eq!(wrong(json!({ "tick": 5, "from": [0, 64, 0], "to_uuid": recording }))["error"], "not_found");
    assert_eq!(
        wrong(json!({ "tick": 5, "from": [0, 64, 0], "to": [0, 64, 2000] }))["error"],
        "invalid_argument"
    );
    let ticks: Vec<_> = (0..33).map(|tick| json!({ "tick": tick, "from": [0, 64, 0] })).collect();
    assert_eq!(refused(&space, "scout_sight", args(json!(ticks)))["error"], "invalid_argument");
}

/// What was asked for about the summary: who came near, and which blocks changed, in pages.
#[test]
fn an_ai_finds_out_who_was_near_and_what_was_built() {
    let space = Space::new();
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 130);
    let near = |more: Value| {
        let mut args = json!({ "recording_id": recording, "from_tick": 0, "to_tick": 99 });
        args.as_object_mut().unwrap().extend(more.as_object().unwrap().clone());
        space.ok("ai", "summary_entities_in_range", args)["items"].as_array().unwrap().clone()
    };
    assert_eq!(near(json!({})).len(), 2);
    assert_eq!(near(json!({}))[0].get("nearest"), None);
    let found = near(json!({ "radius": 10.5 }));
    assert_eq!(found.len(), 1, "the one who recorded is not near themselves: {found:?}");
    assert_eq!(found[0]["nearest"], json!({ "distance": 10.0, "tick": 40 }));
    assert_eq!(near(json!({ "radius": 9.5 })).len(), 0);

    let blocks = |cursor: Value| {
        let args = json!({
            "recording_id": recording, "from_tick": 0, "to_tick": 9999, "near": [1.5, 64.5, 1.5], "radius": 1, "cursor": cursor,
        });
        space.ok("ai", "summary_block_changes", args)
    };
    let first = blocks(Value::Null);
    assert_eq!(
        first["items"][1],
        json!({ "tick": 20, "dimension": "minecraft:overworld", "pos": [1, 64, 1], "block": "minecraft:stone", "before": "minecraft:stone" })
    );
    assert_eq!(first["items"][0].get("before"), None);
    let second = blocks(first["next_cursor"].clone());
    assert_eq!(
        (first["items"].as_array().unwrap().len(), second["items"].as_array().unwrap().len()),
        (100, 30)
    );
    assert_eq!((&second["items"][0]["tick"], &second["next_cursor"]), (&json!(2000), &Value::Null));
}

/// Everything a scene says about its look gets to whoever draws it, what a game cannot show comes back in words, and a
/// scene that says nothing is told as before there was such a thing.
#[test]
fn the_look_of_a_scene_gets_to_the_game_and_back() {
    use teseract_link::{CameraSource, LookHead, ToCore};
    let space = Space::new();
    space.manners(json!({ "without": ["fog", "block:minecraft:grss"] }));
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 3);
    let plain = space.scene("ai", &recording, 0.5);
    let scene = space.scene("ai", &recording, 0.5);
    let visible = json!({ "players": false, "block:minecraft:grss": false });
    space.ok("ai", "scene_set_visible", json!({ "scene_id": scene, "visible": visible }));
    let chat = json!({ "scene_id": scene, "settings": { "show_chat": true } });
    space.ok("ai", "scene_set_export_settings", chat);
    let mut tracks = Vec::new();
    for (kind, value) in [("fog", json!({ "start": 1, "end": 9 })), ("night_vision", json!(0.5))] {
        let track = space.ok("ai", "track_add", json!({ "scene_id": scene, "kind": kind }));
        tracks.push(track["track_id"].as_str().unwrap().parse().unwrap());
        let key = json!({ "scene_id": scene, "track_id": track["track_id"], "t": 0, "value": value });
        space.ok("ai", "keyframe_set", key);
    }

    let asked = |scene: &str, watch: u64, only: Option<Vec<_>>, draft: Option<Vec<Value>>| {
        let of = CameraSource::SceneId(scene.parse().unwrap());
        game.send(
            &ToCore::CameraWatch { watch, range: 1, of, start: 0.0, fps: 30.0, count: 3, only, draft },
            Vec::new(),
        );
        game.wait_for("the cameras", |message| match message {
            ToGame::CameraFrames { watch: w, .. } if *w == watch => Some(message.clone()),
            _ => None,
        })
    };
    let alone = |scene: &str, watch: u64, only: Option<Vec<_>>| asked(scene, watch, only, None);
    let heard = |scene: &str, watch: u64| alone(scene, watch, None);
    let ToGame::CameraFrames { look, falls, .. } = heard(&scene, 1) else { panic!() };
    assert_eq!(LookHead { look, falls }.frame_bytes(), 72 + 3 * 8);
    // Somebody looks at one track alone, or at none. The scene keeps both for everybody else.
    for (watch, only, numbers) in [(11, vec![tracks[0]], 2), (12, vec![tracks[1]], 1), (13, vec![], 0)] {
        let ToGame::CameraFrames { look, falls, .. } = alone(&scene, watch, Some(only)) else { panic!() };
        assert_eq!(LookHead { look, falls }.frame_bytes(), 72 + numbers * 8);
    }
    // Somebody drags a keyframe that nobody else has. One that cannot be is as if nobody dragged anything.
    let rain = space.ok("ai", "track_add", json!({ "scene_id": scene, "kind": "weather" }));
    let steps = space.ok("ai", "scene_get", json!({ "scene_id": scene }))["history"].clone();
    let rain = json!({ "track_id": rain["track_id"], "t": 0, "value": { "rain": 1, "thunder": 0 } });
    let wrong = json!({ "track_id": tracks[0], "t": 0, "value": 5 });
    for (watch, draft, numbers) in [(14, rain, 5), (15, wrong, 3)] {
        let ToGame::CameraFrames { look, falls, .. } = asked(&scene, watch, None, Some(vec![draft])) else {
            panic!()
        };
        assert_eq!(LookHead { look, falls }.frame_bytes(), 72 + numbers * 8);
    }
    let now = space.ok("ai", "scene_get", json!({ "scene_id": scene }));
    assert_eq!(now["history"], steps);
    let names = |message: &ToGame| {
        let head = serde_json::to_value(message).unwrap();
        head.as_object().unwrap().keys().cloned().collect::<std::collections::BTreeSet<_>>()
    };
    let old = ["type", "watch", "range", "revision", "first", "count"].map(str::to_owned).into();
    assert_eq!(names(&heard(&plain, 2)), old);

    let ask = |scene: &str| space.ok("ai", "preview_frames", json!({ "scene_id": scene, "t": [0] }));
    let note = ask(&scene)["note"].as_str().unwrap().to_owned();
    assert!(note.contains("minecraft:grss"), "{note}");
    let job = space.export("ai", &scene);
    let done = space.wait_job(&job, "done");
    assert!(done["note"].as_str().unwrap().contains("minecraft:grss"), "{done}");

    // The person's own game draws what the person asks for, and hears the order here.
    for id in [&scene, &plain] {
        game.tool("export_start", json!({ "scene_ids": [id] })).unwrap();
        let order = game.wait_for("the order", |message| match message {
            ToGame::ExportBegin { order, .. } if order.visible.is_empty() == (id == &plain) => {
                Some(serde_json::to_value(order).unwrap())
            }
            _ => None,
        });
        assert_eq!(order.get("visible"), (id == &scene).then_some(&visible));
        assert_eq!(order["settings"]["show_chat"], id == &scene);
    }
}
