//! The life of the core: one for each folder, gone when nobody needs it, and nothing lost when it dies.
#![allow(clippy::unwrap_used, clippy::expect_used, clippy::panic, clippy::unit_arg, unsafe_code)]

mod common;

#[cfg(unix)]
use std::process::Command;
use std::process::Stdio;
use std::thread;
use std::time::{Duration, Instant};

use common::game::{Manners, PretendGame, hello};
use common::{Mcp, Space, wait_for};
use serde_json::{Value, json};
use teseract_core::{ClientId, ClientRole};
use teseract_link::{GoodbyeReason, LinkError, RefusedAction, ToGame};
use teseract_workers::{Memory, SystemMemory};

#[test]
fn of_many_that_start_together_one_stays() {
    let space = Space::new();
    let start = || space.command().args(["core", "--stay"]).stdin(Stdio::null()).spawn().unwrap();
    let mut all: Vec<_> = (0..5).map(|_| start()).collect();
    let mut codes = Vec::new();
    wait_for("four to leave", || {
        all.retain_mut(|one| match one.try_wait().unwrap() {
            Some(code) => {
                codes.push(code.code());
                false
            }
            None => true,
        });
        (all.len() == 1).then_some(())
    });
    assert_eq!(codes, [Some(3); 4]);
    wait_for("the one to answer", || space.is_running().then_some(()));
    assert_eq!(space.pid(), all[0].id());
    // The way the mod starts it says the same.
    let code = space.command().arg("serve").status().unwrap();
    assert_eq!(code.code(), Some(3));
    assert_eq!(space.command().args(["core", "--nonsense"]).output().unwrap().status.code(), Some(2));
    space.kill();
    all[0].wait().unwrap();
}

#[test]
fn it_stays_while_somebody_needs_it_and_then_ends() {
    let space = Space::with("core_idle_seconds = 2\nai_turn_idle_seconds = 9");
    // The first command starts it, and later ones use the same.
    let status: Value = serde_json::from_slice(&space.cli(&["status", "--json"]).stdout).unwrap();
    assert_eq!(status["you_are"], "ai:cli");
    let first = space.pid();
    let mcp = Mcp::modern(&space, "x");
    thread::sleep(Duration::from_secs(3));
    assert_eq!(space.pid(), first, "an AI program is there");
    let game = space.game();
    mcp.close();
    let recording = space.record(&game, "a", 1);
    let scene = space.scene("script", &recording, 1.0);
    // From now on a hidden game is there. When it has nothing to do, it is no reason to stay.
    space.ok("script", "preview_frames", json!({ "scene_id": scene, "t": [0] }));
    game.leave();
    let left = Instant::now();
    thread::sleep(Duration::from_millis(3000));
    assert!(space.is_running(), "a script has a scene");
    let scene = space.ok("other", "turn_status", json!({ "scene_id": scene }));
    assert_eq!(scene["holder"], "ai:script");
    space.wait_until_gone();
    assert!(left.elapsed() < Duration::from_secs(25));
    assert!(space.endpoint().is_none());
    assert!(space.log().contains("the core ends: Idle"));
}

/// What the system says about a process: its parent and its session leader or group.
#[cfg(unix)]
#[test]
fn it_belongs_to_nobody_who_started_it() {
    let space = Space::new();
    space.start();
    let facts =
        Command::new("ps").args(["-o", "ppid=,pgid=", "-p", &space.pid().to_string()]).output().unwrap();
    let facts = String::from_utf8(facts.stdout).unwrap();
    let facts: Vec<u32> = facts.split_whitespace().map(|number| number.parse().unwrap()).collect();
    let [parent, group] = facts[..] else { panic!("{facts:?}") };
    assert_eq!(group, space.pid(), "a group of its own");
    // Linux may hand it to another program that looks after the orphans of a session, such as systemd or the init of WSL.
    let nobody = if cfg!(target_os = "linux") { parent != std::process::id() } else { parent == 1 };
    assert!(nobody, "its parent is {parent}");
}

fn sign_out(space: &Space) {
    assert!(try_to_sign_out(space.pid()), "the core does not hear it");
}

/// Asks the core to end the way the system does when the user signs out. False if it is not there any more.
#[cfg(unix)]
fn try_to_sign_out(core: u32) -> bool {
    Command::new("kill").args(["-TERM", &core.to_string()]).stderr(Stdio::null()).status().unwrap().success()
}

#[cfg(windows)]
fn try_to_sign_out(core: u32) -> bool {
    use std::ptr;
    use windows_sys::Win32::UI::WindowsAndMessaging::{
        FindWindowExW, GetWindowThreadProcessId, SMTO_ABORTIFHUNG, SendMessageTimeoutW, WM_ENDSESSION,
        WM_QUERYENDSESSION,
    };
    let name: Vec<u16> = "TeseractCore".encode_utf16().chain([0]).collect();
    let mut window = ptr::null_mut();
    loop {
        // SAFETY: the text ends with a zero and lives through the call; a null window means "the first one".
        window = unsafe { FindWindowExW(ptr::null_mut(), window, name.as_ptr(), ptr::null()) };
        if window.is_null() {
            return false;
        }
        let mut owner = 0;
        // SAFETY: `owner` lives through the call.
        unsafe { GetWindowThreadProcessId(window, &raw mut owner) };
        if owner == core {
            break;
        }
    }
    let mut answer = 0;
    // SAFETY: `answer` lives through the calls, and these messages carry no pointers.
    unsafe {
        SendMessageTimeoutW(window, WM_QUERYENDSESSION, 0, 0, SMTO_ABORTIFHUNG, 5000, &raw mut answer);
        if answer != 1 {
            return false;
        }
        SendMessageTimeoutW(window, WM_ENDSESSION, 1, 0, SMTO_ABORTIFHUNG, 9000, &raw mut answer);
    }
    true
}

/// What takes too long on a computer that is busy with something else does so once or twice. What the core does wrong, it
/// does every time. Each try checks by itself that nothing is lost, and says whether nobody had to be given up.
fn at_least_once(what: impl Fn() -> Result<(), String>) {
    let tries: Vec<_> = (0..4).map_while(|_| what().err()).collect();
    assert!(tries.len() < 4, "{}", tries.join("\n---\n"));
}

#[test]
fn signing_out_ends_it_cleanly_in_the_middle_of_work() {
    at_least_once(signing_out_in_the_middle_of_work);
}

fn signing_out_in_the_middle_of_work() -> Result<(), String> {
    let space = Space::new();
    space.manners(json!({ "frame_ms": 20 }));
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 3);
    let scene = space.scene("ai", &recording, 10.0);
    let job = space.export("ai", &scene);
    wait_for("some frames", || (space.job(&job)["frames_done"].as_u64().unwrap() > 40).then_some(()));
    game.tool("recording_start", json!({ "name": "cut" })).unwrap();
    game.play_seconds(2);
    sign_out(&space);
    space.wait_until_gone();
    game.wait_for("goodbye", |message| match message {
        ToGame::Goodbye { reason } => Some(assert_eq!(*reason, GoodbyeReason::Closing)),
        _ => None,
    });
    wait_for("the last line of the log", || space.log().contains("ended after").then_some(()));
    assert!(space.endpoint().is_none());
    let log = space.log();

    // The next one finds everything: the video can go on, and so can the recording.
    space.start();
    assert_eq!(space.job(&job)["state"], "failed");
    let again = PretendGame::connect(&space.data, ClientRole::Main, game.id, Manners::default()).unwrap();
    space.introduce(&again);
    again.take_over(&game);
    again.play_seconds(1);
    let stopped = space.ok("ai", "recording_stop", json!({}));
    assert_eq!((&stopped["state"], &stopped["tick"]), (&json!("finished"), &json!(60)));
    let before = space.job(&job)["frames_done"].as_u64().unwrap();
    assert!(before > 0);
    space.ok("ai", "export_resume", json!({ "job_id": job }));
    assert_eq!(space.wait_job(&job, "done")["frames_done"], 300);
    // Everybody answered, so all of it takes far less than Windows allows.
    let given_up = ["not waiting any longer", "did not say that it let go", "ended by force"]
        .iter()
        .any(|word| log.contains(word));
    if given_up { Err(log) } else { Ok(()) }
}

/// The last news about a video may have words for the person, which are looked up while the videos are put away.
#[test]
fn a_video_with_a_note_does_not_hold_up_the_end() {
    for _ in 0..5 {
        let space = Space::new();
        space.manners(json!({ "frame_ms": 5, "without": ["fog"] }));
        space.start();
        let game = space.game();
        let recording = space.record(&game, "a", 3);
        let scene = space.scene("ai", &recording, 10.0);
        let job = space.export("ai", &scene);
        wait_for("some frames", || (space.job(&job)["frames_done"].as_u64().unwrap() > 10).then_some(()));
        let begun = Instant::now();
        sign_out(&space);
        space.wait_until_gone();
        assert!(begun.elapsed() < Duration::from_secs(15), "{:?}\n{}", begun.elapsed(), space.log());
        wait_for("the last line of the log", || space.log().contains("ended after").then_some(()));
        space.start();
        let after = space.job(&job);
        assert!(after["note"].is_string(), "nobody told what is missing, so this looks at nothing: {after}");
    }
}

/// A person records, a hidden game draws and does not hear that it should stop, and an AI waits for a picture. With
/// `ffmpeg_too`, ffmpeg does nothing any more: only a core that ends by itself ends that one. Gives the game, the video and the ticks that the core has of the recording.
fn work_that_hangs(space: &Space, ffmpeg_too: bool) -> (std::sync::Arc<PretendGame>, String, u64) {
    if ffmpeg_too {
        std::fs::write(space.path().join("tools/pretend.txt"), "hang-after 60").unwrap();
    }
    space.manners(json!({ "frame_ms": 5, "deaf": true }));
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 3);
    let scene = space.scene("ai", &recording, 10.0);
    let job = space.export("ai", &scene);
    if ffmpeg_too {
        wait_for("ffmpeg to hang", || space.path().join("tools/hangs").exists().then_some(()));
    } else {
        space.wait_job(&job, "running");
    }
    let (key, port) = (space.key(), space.port());
    thread::spawn(move || {
        let body = json!({ "scene_id": scene, "t": [0] }).to_string();
        let ask = format!(
            "POST /v1/tools/preview_frames HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\nX-Teseract-Key: {key}\r\n\
             Content-Length: {}\r\n\r\n{body}",
            body.len()
        );
        common::raw(port, ask.as_bytes())
    });
    game.tool("recording_start", json!({ "name": "cut" })).unwrap();
    game.play_seconds(2);
    // Everything said before a tool call is handled before it.
    game.tool("status", json!({})).unwrap();
    (game, job, 40)
}

#[test]
fn nothing_that_hangs_holds_up_the_end() {
    let space = Space::new();
    let (game, job, ticks) = work_that_hangs(&space, true);
    let begun = Instant::now();
    sign_out(&space);
    space.wait_until_gone();
    // Its own limits end it, long before the 40 seconds after which a core that hangs is ended.
    assert!(begun.elapsed() < Duration::from_secs(20), "{:?}", begun.elapsed());
    wait_for("the last line of the log", || space.log().contains("ended after").then_some(()));
    let log = space.log();
    assert!(log.contains("videos, not waiting any longer"), "{log}");
    // Nobody can write to a program that runs, except on a Mac.
    let ffmpeg = space.path().join(format!("tools/ffmpeg{}", std::env::consts::EXE_SUFFIX));
    wait_for("the end of ffmpeg", || std::fs::OpenOptions::new().write(true).open(&ffmpeg).ok());
    std::fs::remove_file(space.path().join("tools/pretend.txt")).unwrap();
    space.manners(json!({}));
    space.start();
    let again = PretendGame::connect(&space.data, ClientRole::Main, game.id, Manners::default()).unwrap();
    space.introduce(&again);
    again.take_over(&game);
    let stopped = space.ok("ai", "recording_stop", json!({}));
    assert_eq!((&stopped["state"], &stopped["tick"]), (&json!("finished"), &json!(ticks)));
    space.ok("ai", "export_resume", json!({ "job_id": job }));
    assert_eq!(space.wait_job(&job, "done")["frames_done"], 300);
}

/// Each hidden game may take ten seconds to close, but not when the user signs out: all are asked at once, and share the time
/// that the system gives.
#[test]
fn many_stubborn_games_do_not_hold_up_signing_out() {
    at_least_once(signing_out_beside_three_stubborn_games);
}

fn signing_out_beside_three_stubborn_games() -> Result<(), String> {
    let space = Space::new();
    // Each needs a minute for its picture, so all are at work when the user signs out.
    space.manners(json!({ "preview_ms": 60_000, "deaf": true }));
    space.start();
    space.ok("ai", "settings_set", json!({ "key": "worker_max", "value": 3 }));
    let game = space.game();
    let recording = space.record(&game, "a", 3);
    for who in ["a", "b", "c"] {
        let body = json!({ "scene_id": space.scene(who, &recording, 10.0), "t": [0] }).to_string();
        let (key, port, length) = (space.key(), space.port(), body.len());
        let ask = format!(
            "POST /v1/tools/preview_frames HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\nX-Teseract-Key: {key}\r\n\
             X-Teseract-As: {who}\r\nContent-Length: {length}\r\n\r\n{body}"
        );
        thread::spawn(move || common::raw(port, ask.as_bytes()));
    }
    wait_for("three games at work", || {
        let status = space.ok("ai", "status", json!({}));
        let games = status["background_games"]["games"].as_array().unwrap();
        (games.iter().filter(|game| game["state"] == "busy").count() == 3).then_some(())
    });
    sign_out(&space);
    space.wait_until_gone();
    wait_for("the last line of the log", || space.log().contains("ended after").then_some(()));
    let log = space.log();
    assert!(log.contains("3 hidden games did not close when asked and were ended by force"), "{log}");
    let took: u32 =
        log.rsplit("ended after ").next().and_then(|rest| rest.split(' ').next()?.parse().ok()).unwrap();
    // Windows ends a program that takes more than five seconds. Whoever waited for a picture was not waited for.
    if took < 4500 && !log.contains("clients, not waiting any longer") { Ok(()) } else { Err(log) }
}

/// The system may lose patience at any time. What counts must not wait for what hangs.
#[test]
fn signing_out_saves_the_recording_before_it_waits_for_anything() {
    at_least_once(ending_right_after_the_recording_is_saved);
}

fn ending_right_after_the_recording_is_saved() -> Result<(), String> {
    // It would not be written for a long time by itself.
    let space = Space::with("record_flush_seconds = 600\nreconnect_wait_seconds = 1");
    let (game, _, ticks) = work_that_hangs(&space, false);
    let pid = space.pid();
    thread::scope(|scope| {
        scope.spawn(|| sign_out(&space));
        wait_for("the recording to be saved", || {
            space.log().contains("recordings on the disk").then_some(())
        });
        // It ends here, whatever it still had to do. If the computer was slow, it may just have ended by itself.
        common::try_to_kill(pid);
    });
    space.wait_until_gone();
    let log = space.log();
    if log.contains("recordings on the disk, not waiting any longer") {
        return Err(log);
    }
    game.close();
    // The game does not come back either.
    space.start();
    let saved = wait_for("the recording to be recovered", || {
        let all = space.ok("ai", "recordings_list", json!({}));
        let cut = all["items"].as_array().unwrap().iter().find(|one| one["name"] == "cut").cloned();
        cut.filter(|cut| cut["state"] == "recovered")
    });
    assert_eq!(saved["duration_ticks"], ticks);
    Ok(())
}

#[test]
fn killed_in_the_middle_of_a_recording_nothing_is_missing() {
    let space = Space::with("record_flush_seconds = 1");
    space.start();
    let mut game = space.game();
    let started = game.tool("recording_start", json!({ "name": "long" })).unwrap();
    let id = started["recording_id"].clone();
    for round in 0..3 {
        game.play_seconds(3);
        // Sometimes before anything is on the disk, sometimes after.
        thread::sleep(Duration::from_millis(900 * round));
        space.kill();
        game.play_seconds(2);
        space.start();
        let again = PretendGame::connect(&space.data, ClientRole::Main, game.id, Manners::default()).unwrap();
        space.introduce(&again);
        again.take_over(&game);
        game = again;
    }
    game.tool("marker_add", json!({ "label": "end" })).unwrap();
    game.tool("recording_stop", json!({})).unwrap();
    let info = space.ok("x", "recording_info", json!({ "recording_id": id }));
    assert_eq!((&info["state"], &info["duration_ticks"]), (&json!("finished"), &json!(300)));
    assert_eq!(info["markers"].as_array().unwrap().len(), 1);
    // Every tick is there once, and so is every packet: they come back as they were sent.
    let path = json!({ "recording_id": id, "uuid": common::game::PIG, "from_tick": 0, "to_tick": 400 });
    let points = space.ok("x", "summary_entity_path", path)["points"].clone();
    let ticks: Vec<_> =
        points.as_array().unwrap().iter().map(|point| point["tick"].as_u64().unwrap()).collect();
    assert_eq!(ticks, (40..300).collect::<Vec<_>>());
    let recording = id.as_str().unwrap().parse().unwrap();
    let read =
        teseract_link::ToCore::ReplayRead { stream: 1, recording_id: recording, tick: 0, credit: 1 << 20 };
    game.send(&read, Vec::new());
    game.wait_for("the end of the replay", |message| match message {
        ToGame::StreamEnd { stream: 1, error } => Some(assert_eq!(*error, None)),
        _ => None,
    });
    let heard = game.heard.lock().unwrap();
    let packets: Vec<_> = heard
        .iter()
        .filter_map(|message| match message {
            ToGame::StreamData { item: teseract_link::StreamItem::Packets { from_tick, .. }, .. } => {
                Some(*from_tick)
            }
            _ => None,
        })
        .collect();
    assert_eq!(packets, (0..15).map(|second| second * 20).collect::<Vec<_>>());
}

#[test]
fn a_recording_whose_game_does_not_come_back_is_saved() {
    let space = Space::with("reconnect_wait_seconds = 2\nrecord_flush_seconds = 1");
    space.start();
    let game = space.game();
    let id = game.tool("recording_start", json!({ "name": "lost" })).unwrap()["recording_id"].clone();
    game.play_seconds(4);
    thread::sleep(Duration::from_millis(2500));
    // First the core dies, then the game does not come back to the next one.
    space.kill();
    space.start();
    let info = wait_for("the end", || {
        let info = space.ok("x", "recording_info", json!({ "recording_id": id }));
        (info["state"] != "recording").then_some(info)
    });
    assert_eq!((&info["state"], &info["duration_ticks"]), (&json!("recovered"), &json!(80)));
    // If it comes after all, it hears that this is over.
    let again = PretendGame::connect(&space.data, ClientRole::Main, game.id, Manners::default()).unwrap();
    let recording_id = id.as_str().unwrap().parse().unwrap();
    again.send(&teseract_link::ToCore::RecordingContinue { recording_id }, Vec::new());
    again.wait_for("the answer", |message| matches!(message, ToGame::RecordingEnded { .. }).then_some(()));
}

#[test]
fn a_recording_that_cannot_begin_is_not_silent() {
    let space = Space::new();
    space.start();
    let game = space.game();
    // As if somebody had put a file there.
    let folder = space.data.join("recordings");
    std::fs::remove_dir_all(&folder).unwrap();
    std::fs::write(&folder, "in the way").unwrap();
    let _ = game.tool("recording_start", json!({ "name": "nowhere" }));
    game.wait_for("the reason", |message| {
        matches!(message, ToGame::RecordingProblem { problem: Some(_), .. }).then_some(())
    });
    game.wait_for("the end", |message| matches!(message, ToGame::RecordingEnded { .. }).then_some(()));
}

/// Needs a small disk, made as `teseract-store/tests/other_disk.rs` says, and nobody else on it: `--test-threads=1`.
#[test]
#[ignore = "needs a small disk"]
fn a_full_disk_is_told_soon_and_nothing_is_lost() {
    let disk = std::path::PathBuf::from(std::env::var("TESERACT_SMALL_DISK").unwrap());
    let space = Space::with("record_flush_seconds = 1");
    space.start();
    let place = disk.join("recordings").to_string_lossy().into_owned();
    space.ok("x", "settings_set", json!({ "key": "recordings_dir", "value": place }));
    let game = space.game();
    let id = game.tool("recording_start", json!({ "name": "tight" })).unwrap()["recording_id"].clone();
    game.play_seconds(3);
    let filler = disk.join("filler");
    let fill = || {
        let mut file = std::fs::OpenOptions::new().create(true).append(true).open(&filler).unwrap();
        for size in [1 << 20, 1 << 12, 1] {
            while std::io::Write::write_all(&mut file, &vec![7u8; size]).is_ok() && file.sync_all().is_ok() {}
        }
    };
    let problems = |full: bool| {
        let heard = game.heard.lock().unwrap();
        heard
            .iter()
            .filter(|message| match message {
                ToGame::RecordingProblem { problem: Some(problem), .. } => {
                    full && problem.error == teseract_core::ErrorCode::DiskFull
                }
                ToGame::RecordingProblem { problem: None, .. } => !full,
                _ => false,
            })
            .count()
    };
    fill();
    game.play(2, 1 << 20);
    let since = std::time::Instant::now();
    wait_for("the word that the disk is full", || (problems(true) == 1).then_some(()));
    assert!(since.elapsed() < Duration::from_secs(8), "{:?}", since.elapsed());
    std::fs::remove_file(&filler).unwrap();
    wait_for("the word that it is over", || (problems(false) == 1).then_some(()));
    // Full again, and stopped before the core has noticed: that is not "finished" either.
    fill();
    game.play(1, 1 << 20);
    let _ = game.tool("recording_stop", json!({}));
    wait_for("the word that the end is not saved", || (problems(true) == 2).then_some(()));
    std::fs::remove_file(&filler).unwrap();
    let info = wait_for("the end", || {
        let info = space.ok("x", "recording_info", json!({ "recording_id": id }));
        (info["state"] != "recording").then_some(info)
    });
    assert_eq!((&info["state"], &info["duration_ticks"]), (&json!("finished"), &json!(120)));
    wait_for("the word that it is over again", || (problems(false) == 2).then_some(()));
}

/// Needs a small disk too. It takes over a minute: so long did the core once keep what the disk refused.
#[test]
#[ignore = "needs a small disk"]
fn what_was_stopped_on_a_full_disk_waits_as_long_as_its_game_is_there() {
    let disk = std::path::PathBuf::from(std::env::var("TESERACT_SMALL_DISK").unwrap());
    let space = Space::with("record_flush_seconds = 1");
    space.start();
    let place = disk.join("recordings").to_string_lossy().into_owned();
    space.ok("x", "settings_set", json!({ "key": "recordings_dir", "value": place }));
    let game = space.game();
    let id = game.tool("recording_start", json!({ "name": "patient" })).unwrap()["recording_id"].clone();
    game.play_seconds(2);
    let filler = disk.join("filler");
    let mut file = std::fs::File::create(&filler).unwrap();
    for size in [1 << 20, 1 << 12, 1] {
        while std::io::Write::write_all(&mut file, &vec![7u8; size]).is_ok() && file.sync_all().is_ok() {}
    }
    game.play(2, 1 << 20);
    let _ = game.tool("recording_stop", json!({}));
    let is_problem =
        |message: &ToGame| matches!(message, ToGame::RecordingProblem { problem: Some(_), .. }).then_some(());
    game.wait_for("the word that it is not saved", is_problem);
    // Only the link breaks. The game hears again what waits for room.
    let again = PretendGame::connect(&space.data, ClientRole::Main, game.id, Manners::default()).unwrap();
    space.introduce(&again);
    again.wait_for("the same word once more", is_problem);
    // As long as the game is there, nothing is thrown away.
    thread::sleep(Duration::from_secs(75));
    let heard = |state| {
        let over =
            |message: &&ToGame| matches!(message, ToGame::RecordingEnded { state: it, .. } if *it == state);
        again.heard.lock().unwrap().iter().filter(over).count()
    };
    assert_eq!(heard(teseract_core::RecordingState::Recovered), 0);
    drop(file);
    std::fs::remove_file(&filler).unwrap();
    again.wait_for("the word that it is saved", |message| {
        matches!(message, ToGame::RecordingProblem { problem: None, .. }).then_some(())
    });
    let info = space.ok("x", "recording_info", json!({ "recording_id": id }));
    assert_eq!((&info["state"], &info["duration_ticks"]), (&json!("finished"), &json!(80)));
}

#[test]
fn killed_while_drawing_the_video_can_go_on_and_the_next_one_still_waits() {
    let space = Space::new();
    space.manners(json!({ "frame_ms": 15 }));
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 3);
    let scene = space.scene("ai", &recording, 8.0);
    let (first, second) = (space.export("ai", &scene), space.export("ai", &scene));
    wait_for("some frames", || (space.job(&first)["frames_done"].as_u64().unwrap() > 70).then_some(()));
    assert_eq!(space.job(&second)["state"], "queued");
    space.kill();
    space.start();
    assert_eq!(space.job(&first)["state"], "failed");
    // Nobody has to ask again for the one that waited.
    let waits = space.job(&second);
    assert!(["queued", "running"].contains(&waits["state"].as_str().unwrap()), "{waits}\n{}", space.log());
    space.ok("ai", "export_resume", json!({ "job_id": first }));
    for job in [first, second] {
        let done = space.wait_job(&job, "done");
        assert_eq!(done["frames_done"], 240);
    }
}

#[test]
fn killed_while_a_scene_is_edited_every_change_that_was_answered_is_there() {
    let space = Space::new();
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 2);
    let scene = space.scene("ai", &recording, 1.0);
    let track = space.ok("ai", "track_add", json!({ "scene_id": scene, "kind": "fov" }))["track_id"].clone();
    let (key, port) = (space.key(), space.port());
    let (scene_, track_) = (scene.clone(), track.clone());
    let count = std::sync::Arc::new(std::sync::atomic::AtomicU64::new(0));
    let counted = std::sync::Arc::clone(&count);
    let edits = thread::spawn(move || {
        // Until the core is gone.
        for t in 0u64.. {
            let body = json!({ "scene_id": scene_, "track_id": track_, "t": t, "value": 50 }).to_string();
            let head = format!(
                "POST /v1/tools/keyframe_set HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\nX-Teseract-Key: {key}\r\n\
                 X-Teseract-As: ai\r\nContent-Length: {}\r\n\r\n{body}",
                body.len()
            );
            let Ok(mut stream) = std::net::TcpStream::connect(("127.0.0.1", port)) else { return t };
            use std::io::{Read, Write};
            let mut answer = String::new();
            let _ = stream.write_all(head.as_bytes());
            let _ = stream.read_to_string(&mut answer);
            if !answer.starts_with("HTTP/1.1 200") {
                return t;
            }
            counted.store(t, std::sync::atomic::Ordering::SeqCst);
        }
        0
    });
    wait_for("some changes", || (count.load(std::sync::atomic::Ordering::SeqCst) > 20).then_some(()));
    space.kill();
    let answered = edits.join().unwrap();
    assert!(answered > 20, "{answered}");
    space.start();
    let after = space.ok("ai", "scene_get", json!({ "scene_id": scene }));
    let there = after["tracks"][0]["keyframes"].as_array().unwrap().len() as u64;
    // The one that got no answer may be there or not.
    assert!((answered..=answered + 1).contains(&there), "{there} of {answered}");
    // A script keeps its turn: nobody can know that it is gone.
    assert_eq!(after["turn"]["holder"], "ai:ai");
}

#[test]
fn a_video_of_a_recording_in_the_trash_is_cancelled_by_the_next_core() {
    let space = Space::new();
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 6);
    let scene = space.scene("ai", &recording, 5.0);
    let job = space.export("ai", &scene);
    space.ok("ai", "export_pause", json!({ "job_id": job }));
    space.kill();
    // The core died when the recording was in the trash already, and before it could look for its videos.
    // The system frees the folder a moment after it has closed the links.
    let lock = wait_for("the folder", || teseract_store::DataFolder::at(&space.data).lock().unwrap());
    teseract_store::Store::open(lock).unwrap().trash_recording(recording.parse().unwrap()).unwrap();
    space.start();
    assert_eq!(space.job(&job)["state"], "cancelled");
}

#[test]
fn a_video_of_a_restored_recording_lives_although_the_trash_still_has_the_original() {
    let space = Space::new();
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 6);
    let scene = space.scene("ai", &recording, 5.0);
    let job = space.export("ai", &scene);
    space.ok("ai", "export_pause", json!({ "job_id": job }));
    space.kill();
    // It came back from another disk, which did not let go of the original. Renamed since, it is not the same any more.
    let item = space.data.join("trash").join(teseract_core::SceneId::random().to_string());
    let place = space.data.join("recordings").join(&recording);
    common::copy_folder(&place, &item.join("recording"));
    let about = json!({
        "id": item.file_name().unwrap().to_str(), "kind": "recording", "name": "a",
        "deleted_at": "2026-12-25T00:00:00.000Z", "recording_id": recording,
    });
    std::fs::write(item.join("item.json"), about.to_string()).unwrap();
    let info = std::fs::read_to_string(place.join("info.json")).unwrap();
    std::fs::write(place.join("info.json"), info.replacen("\"a\"", "\"b\"", 1)).unwrap();
    space.start();
    let trash = space.ok("ai", "trash_list", json!({}));
    assert_eq!(trash["items"][0]["recording_id"], recording, "{trash}");
    assert_eq!(space.ok("ai", "recording_info", json!({ "recording_id": recording }))["name"], "b");
    assert_eq!(space.job(&job)["state"], "paused");
}

#[test]
fn an_ai_program_does_not_notice_much_when_the_core_dies() {
    let space = Space::new();
    space.manners(json!({ "preview_ms": 3000 }));
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 2);
    for (mut mcp, name) in [
        (Mcp::modern(&space, "claude-code"), "ai:claude-code"),
        (Mcp::legacy(&space, "claude-code"), "ai:claude-code"),
    ] {
        let scene = mcp.tool("scene_create", json!({ "recording_id": recording })).unwrap()["id"].clone();
        mcp.tool("turn_take", json!({ "scene_id": scene })).unwrap();
        // Two calls are lost. One only reads, so the next core is asked again. The other may have done something, so
        // the AI program hears that nobody knows. This game never answers, which keeps the call open.
        let mute = teseract_link::GameLink::connect(
            &teseract_link::LinkPlace::new(&space.data),
            &hello(ClientRole::Main, ClientId::random()),
            Duration::from_secs(5),
        );
        let (mute, _) = mute.unwrap();
        let marker = json!({ "name": "marker_add", "arguments": { "client_id": mute_id(&space) } });
        let changes = mcp.send("tools/call", marker);
        let call = json!({ "name": "preview_frames", "arguments": { "scene_id": scene, "t": [0] } });
        let reads = mcp.send("tools/call", call);
        thread::sleep(Duration::from_millis(300));
        // Nobody else starts a core here, so the program does.
        space.kill();
        let answer = mcp.answer(changes);
        assert_eq!(answer["result"]["isError"], true, "{answer}");
        assert_eq!(answer["result"]["structuredContent"]["error"], "internal");
        let answer = mcp.answer(reads);
        assert_eq!(answer["result"]["isError"], false, "{answer}");
        assert!(answer["result"]["content"][1]["data"].is_string());
        drop(mute);
        let status = mcp.tool("status", json!({})).unwrap();
        assert_eq!(status["you_are"], name);
        // Its turn ended with the connection, and it can have it again.
        let turn = mcp.tool("turn_status", json!({ "scene_id": scene })).unwrap();
        assert_eq!(turn["holder"], "none");
        mcp.tool("turn_take", json!({ "scene_id": scene })).unwrap();
        mcp.close();
    }
}

/// The game that is not in a world: it never said where it is.
fn mute_id(space: &Space) -> Value {
    // It is let in a moment before the core has it on its list.
    wait_for("the mute game", || {
        let games = space.ok("x", "status", json!({}))["games"].clone();
        let is_it = |game: &&Value| game["role"] == "main" && game.get("place").is_none();
        games.as_array().unwrap().iter().find(is_it).map(|game| game["client_id"].clone())
    })
}

#[test]
fn commands_find_the_next_core_while_one_is_closing() {
    let space = Space::with("core_idle_seconds = 1");
    space.start();
    // Again and again the core is about to end or just ending when a command comes.
    let commands: Vec<_> = (0..4)
        .map(|which| {
            let data = space.data.clone();
            thread::spawn(move || {
                for round in 0..12u64 {
                    let output = std::process::Command::new(common::TESERACT)
                        .args(["settings_get", "--json"])
                        .env("TESERACT_DATA", &data)
                        .output()
                        .unwrap();
                    assert!(output.status.success(), "{output:?}");
                    thread::sleep(Duration::from_millis(850 + (which * 37 + round * 53) % 400));
                }
            })
        })
        .collect();
    // Now and then somebody ends it as well.
    for _ in 0..6 {
        thread::sleep(Duration::from_millis(1700));
        // It may end by itself in this very moment.
        if let Some(pid) = space.endpoint().and_then(|core| core["pid"].as_u64()) {
            try_to_sign_out(pid as u32);
        }
    }
    commands.into_iter().for_each(|command| command.join().unwrap());
}

#[test]
fn an_older_core_makes_room_when_it_has_nothing_to_do() {
    let space = Space::new();
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 1);
    let scene = space.scene("ai", &recording, 1.0);
    let newer = teseract_link::Hello {
        core_version: "99.0.0".to_owned(),
        ..hello(ClientRole::Main, ClientId::random())
    };
    // It has work: a scene is in somebody's hands. So the new game is let in, and hears why.
    let second = PretendGame::connect_as(&space.data, &newer, Manners::default()).unwrap();
    thread::sleep(Duration::from_millis(1500));
    assert!(space.is_running() && !second.is_closed());
    space.ok("ai", "turn_release", json!({ "scene_id": scene }));
    second.wait_for("making room", |message| match message {
        ToGame::Goodbye { reason } => Some(assert_eq!(*reason, GoodbyeReason::ReplaceCore)),
        _ => None,
    });
    space.wait_until_gone();
    // With nothing to do, it goes at once and says so.
    space.start();
    match PretendGame::connect_as(&space.data, &newer, Manners::default()) {
        Err(LinkError::Refused(refused)) => assert_eq!(refused.action, RefusedAction::StartYours),
        _ => panic!("the older core let the game in"),
    }
    space.wait_until_gone();
}

/// The video is on the disk, and the next core goes on with it.
#[test]
fn a_video_that_waits_for_memory_does_not_keep_an_older_core() {
    let space = Space::with("core_idle_seconds = 3");
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 2);
    let scene = space.scene("ai", &recording, 1.0);
    let all = SystemMemory.measure().unwrap().all as f64 / f64::from(1 << 30);
    let needs = |gb: f64| space.ok("ai", "settings_set", json!({ "key": "worker_memory_gb", "value": gb }));
    needs(((all - 2.0) * 100.0).floor() / 100.0);
    let job = space.export("ai", &scene);
    space.ok("ai", "turn_release", json!({ "scene_id": scene }));
    wait_for("the reason", || space.job(&job).get("note").is_some().then_some(()));
    // As long as nobody has a newer one, the core stays for it.
    game.leave();
    thread::sleep(Duration::from_secs(5));
    assert!(space.is_running());
    let newer = teseract_link::Hello {
        core_version: "99.0.0".to_owned(),
        ..hello(ClientRole::Main, ClientId::random())
    };
    match PretendGame::connect_as(&space.data, &newer, Manners::default()) {
        Err(LinkError::Refused(refused)) => assert_eq!(refused.action, RefusedAction::StartYours),
        _ => panic!("the older core let the game in"),
    }
    space.wait_until_gone();
    space.start();
    let _game = space.game();
    assert_eq!(space.job(&job)["state"], "queued");
    needs(0.05);
    space.wait_job(&job, "done");
}

#[test]
fn a_stale_address_leads_nobody_astray() {
    use std::io::Read;
    let space = Space::new();
    space.start();
    let (pid, port) = (space.pid(), space.port());
    space.kill();
    assert!(space.endpoint().is_some(), "it is left over");
    // Another program has the port now and writes down what it gets.
    let Ok(thief) = std::net::TcpListener::bind(("127.0.0.1", port)) else { return };
    let heard = thread::spawn(move || {
        let _ = thief.set_nonblocking(true);
        thread::sleep(Duration::from_secs(4));
        let mut all = String::new();
        while let Ok((mut stream, _)) = thief.accept() {
            let _ = stream.set_read_timeout(Some(Duration::from_millis(100)));
            let _ = stream.read_to_string(&mut all);
        }
        all
    });
    assert!(space.cli(&["status"]).status.success());
    assert_ne!(space.pid(), pid);
    assert_eq!(heard.join().unwrap(), "", "the key went to a stranger");
}

#[test]
fn work_that_begins_while_an_old_core_says_goodbye_is_not_cut_off() {
    use std::io::Write;
    use teseract_link::{HANDSHAKE_LIMITS, LinkPlace, PREAMBLE, read_frame, write_frame};
    let space = Space::new();
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 1);
    let scene = space.ok("ai", "scene_create", json!({ "recording_id": recording }))["id"].clone();
    let pid = space.pid();
    let newer = teseract_link::Hello {
        core_version: "99.0.0".to_owned(),
        ..hello(ClientRole::Main, ClientId::random())
    };
    // The new game is sent away to start its own core. Before it closes, an AI begins to work.
    let mut link = LinkPlace::new(&space.data).connect().unwrap();
    link.write_all(PREAMBLE).unwrap();
    write_frame(&mut link, &serde_json::to_vec(&newer).unwrap(), &[]).unwrap();
    let (answer, _) = read_frame(&mut link, HANDSHAKE_LIMITS).unwrap().unwrap();
    let answer: Value = serde_json::from_slice(&answer).unwrap();
    assert!(answer.to_string().contains("start_yours"), "{answer}");
    space.ok("ai", "turn_take", json!({ "scene_id": scene }));
    drop(link);
    thread::sleep(Duration::from_millis(1500));
    assert_eq!((space.is_running(), space.pid()), (true, pid), "{}", space.log());
    assert!(!game.is_closed());
    // It still makes room as soon as the work is done.
    space.ok("ai", "turn_release", json!({ "scene_id": scene }));
    space.wait_until_gone();
}

/// A file that keeps whoever reads it waiting stands in for a disk that hangs.
#[cfg(unix)]
#[test]
fn a_disk_that_hangs_holds_up_only_the_scene_on_it() {
    let space = Space::new();
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 1);
    let scene = space.ok("a", "scene_create", json!({ "recording_id": recording }))["id"].clone();
    let other = space.ok("a", "scene_create", json!({ "recording_id": recording }))["id"].clone();
    space.kill();
    space.start();
    game.wait_until_closed();
    let game = space.game();
    space.ok("b", "turn_take", json!({ "scene_id": other }));
    let file = space.data.join(format!("recordings/{recording}/scenes/{}.json", scene.as_str().unwrap()));
    let content = std::fs::read(&file).unwrap();
    std::fs::remove_file(&file).unwrap();
    assert!(std::process::Command::new("mkfifo").arg(&file).status().unwrap().success());
    thread::scope(|scope| {
        let stuck = scope.spawn(|| space.api_as("a", "scene_get", json!({ "scene_id": scene })));
        thread::sleep(Duration::from_millis(300));
        let rest = scope.spawn(|| {
            let begun = Instant::now();
            space.ok("b", "settings_get", json!({}));
            space.ok("b", "scene_rename", json!({ "scene_id": other, "name": "goes on" }));
            // A new window needs a name, a new recording needs its acknowledgements.
            let mut window = Mcp::modern(&space, "claude-code");
            window.tool("settings_get", json!({})).unwrap();
            window.close();
            space.record(&game, "b", 2);
            begun.elapsed()
        });
        let until = Instant::now() + Duration::from_secs(20);
        while !rest.is_finished() && Instant::now() < until {
            thread::sleep(Duration::from_millis(20));
        }
        let (went_on, waits) = (rest.is_finished(), !stuck.is_finished());
        // The disk answers again.
        std::fs::write(&file, &content).unwrap();
        std::fs::remove_file(&file).unwrap();
        std::fs::write(&file, &content).unwrap();
        assert!(went_on && waits, "{went_on} {waits}");
        assert!(rest.join().unwrap() < Duration::from_secs(15));
        assert_eq!(stuck.join().unwrap().0, 200);
    });
}

#[test]
fn what_the_editor_said_last_is_done_before_the_core_ends() {
    let space = Space::new();
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 1);
    let scene = space.scene("ai", &recording, 1.0);
    let track = space.ok("ai", "track_add", json!({ "scene_id": scene, "kind": "fov" }));
    let place = teseract_link::Place::Replay;
    game.state(place, recording.parse().ok(), scene.parse().ok());
    // The person takes the scene back, changes it, closes it and signs out.
    for t in 0..10 {
        let set = json!({ "scene_id": scene, "track_id": track["track_id"], "t": t, "value": 60 });
        drop(game.begin("keyframe_set", set));
    }
    game.leave();
    sign_out(&space);
    space.wait_until_gone();
    space.start();
    let after = space.ok("x", "scene_get", json!({ "scene_id": scene }));
    let mut tracks = after["tracks"].as_array().unwrap().iter();
    let changed = tracks.find(|other| other["id"] == track["track_id"]).unwrap();
    assert_eq!(changed["keyframes"].as_array().unwrap().len(), 10, "{}", space.log());
    assert_eq!(after["turn"]["holder"], "none");
}

#[cfg(unix)]
fn is_alive(pid: u32) -> bool {
    let asked = Command::new("kill").args(["-0", &pid.to_string()]).stderr(Stdio::null()).status();
    asked.unwrap().success()
}

/// Windows does not let anybody delete the folder of a running core.
#[cfg(unix)]
#[test]
fn a_core_without_its_folder_ends() {
    // When it is asked to, and by itself.
    thread::scope(|scope| {
        for (asked, records) in [(true, false), (false, false), (true, true)] {
            scope.spawn(move || {
                let space = Space::new();
                space.start();
                let game = space.game();
                if records {
                    space.ok("ai", "recording_start", json!({ "name": "a" }));
                    game.play_seconds(2);
                }
                let pid = space.pid();
                let log = std::fs::File::open(space.data.join("logs/core.log")).unwrap();
                std::fs::remove_dir_all(&space.data).unwrap();
                if records {
                    // A drive that was unplugged may come back, and what is not saved yet is only here.
                    thread::sleep(Duration::from_secs(18));
                    assert!(is_alive(pid) && !game.is_closed(), "it ended with unsaved steps");
                }
                let begun = Instant::now();
                if asked {
                    Command::new("kill").args(["-TERM", &pid.to_string()]).status().unwrap();
                }
                let limit = Duration::from_secs(if asked { 10 } else { 30 });
                while is_alive(pid) {
                    if begun.elapsed() > limit {
                        common::kill(pid);
                        panic!("it is still there, asked: {asked}");
                    }
                    thread::sleep(Duration::from_millis(50));
                }
                assert!(game.is_closed() && !space.data.exists());
                let text = std::io::read_to_string(log).unwrap();
                assert!(asked || text.contains("the folder of this core is gone"), "{text}");
            });
        }
    });
}

/// The user deletes the folder, and the game starts the next core in a new one.
#[cfg(unix)]
#[test]
fn a_core_whose_folder_belongs_to_the_next_one_leaves_that_alone() {
    let space = Space::new();
    space.start();
    let old = space.pid();
    let settings = std::fs::read(space.data.join("settings.toml")).unwrap();
    std::fs::remove_dir_all(&space.data).unwrap();
    std::fs::create_dir_all(&space.data).unwrap();
    std::fs::write(space.data.join("settings.toml"), settings).unwrap();
    space.start();
    let new = space.pid();
    assert_ne!(old, new);
    wait_for("the old core to end", || (!is_alive(old)).then_some(()));
    assert_eq!((space.pid(), space.is_running()), (new, true));
    space.game().tool("status", json!({})).unwrap();
}

/// A file that keeps whoever reads it waiting stands in for a disk that hangs. Here even the clock of the core waits.
#[cfg(unix)]
#[test]
#[ignore = "takes most of a minute"]
fn a_core_that_hangs_ends_all_the_same_when_it_is_asked() {
    let space = Space::new();
    space.start();
    let pid = space.pid();
    let settings = space.data.join("settings.toml");
    std::fs::remove_file(&settings).unwrap();
    assert!(Command::new("mkfifo").arg(&settings).status().unwrap().success());
    // Until the clock reads them.
    thread::sleep(Duration::from_secs(7));
    Command::new("kill").args(["-TERM", &pid.to_string()]).status().unwrap();
    let begun = Instant::now();
    while is_alive(pid) {
        if begun.elapsed() > Duration::from_secs(50) {
            common::kill(pid);
            panic!("it is still there");
        }
        thread::sleep(Duration::from_millis(100));
    }
    assert!(begun.elapsed() > Duration::from_secs(30), "it did not hang at all");
}

/// Asks for something that must be answered soon, also if the core hangs.
fn soon(space: &Space, what: &str, tool: &'static str) -> Value {
    let (port, key) = (space.port(), space.key());
    let (tell, answer) = std::sync::mpsc::channel();
    thread::spawn(move || {
        let head = format!(
            "POST /v1/tools/{tool} HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\nX-Teseract-Key: {key}\r\nContent-Length: 0\r\n\r\n"
        );
        let _ = tell.send(common::raw(port, head.as_bytes()));
    });
    let answer = answer.recv_timeout(Duration::from_secs(10)).unwrap_or_else(|_| panic!("{what}: no answer"));
    serde_json::from_str(answer.split_once("\r\n\r\n").unwrap().1).unwrap()
}

#[test]
fn a_game_that_crashes_while_it_records_stops_nothing_else() {
    let space = Space::with("reconnect_wait_seconds = 1");
    space.start();
    let game = space.game();
    let first = space.record(&game, "a", 40);
    let scene = space.scene("ai", &first, 1.0);
    // A hidden game is there and has nothing to do.
    space.ok("ai", "preview_frames", json!({ "scene_id": scene, "t": [0] }));
    space.ok("ai", "recording_start", json!({ "name": "cut off" }));
    game.play_seconds(35);
    game.close();
    wait_for("the end of the recording", || {
        let all = soon(&space, "the recordings", "recordings_list");
        let states: Vec<_> =
            all["items"].as_array().unwrap().iter().map(|one| one["state"].clone()).collect();
        states.contains(&json!("recovered")).then_some(())
    });
    for _ in 0..3 {
        soon(&space, "the state of the core", "status");
        thread::sleep(Duration::from_millis(300));
    }
    // The next recording goes on as usual, with its acknowledgements from the clock.
    let game = space.game();
    space.record(&game, "b", 3);
}
