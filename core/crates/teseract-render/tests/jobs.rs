//! Jobs from the request to the finished file, with pretend games and a pretend ffmpeg.
#![allow(clippy::unwrap_used, clippy::panic)]

mod common;

use std::fs;
use std::sync::atomic::Ordering;
use std::thread;
use std::time::{Duration, Instant};

use common::*;
use serde_json::{Value, json};
use teseract_core::ExportState::*;
use teseract_core::*;
use teseract_render::Deleted;

/// The finished video has exactly these frames, in order, and their sound.
fn assert_whole(job: &ExportJob, frames: u64) {
    assert_eq!((job.state, job.frames_done, job.progress), (Done, frames, 1.0));
    assert_eq!((&job.error, job.pause_reason), (&None, None));
    let (numbers, sound) = read_pretend(&job.output_paths[0]);
    assert_eq!(numbers, (0..frames).collect::<Vec<_>>());
    assert!(sound == whole_sound(frames), "the sound differs");
}

fn name(job: &ExportJob, at: usize) -> String {
    job.output_paths[at].file_name().unwrap().to_str().unwrap().to_owned()
}

#[test]
fn every_format_has_every_frame_and_its_sound() {
    let mut space = Space::new("");
    let core = space.open();
    for format in ["mp4_h264", "mp4_h265"] {
        let scene = space.scene_with(2.5, json!({ "format": format }));
        let id = space.start(&core, &ai(), scene);
        let job = core.wait(id, Done);
        assert_whole(&job, 150);
        assert_eq!(job.drawn_by, DrawnBy::Worker);
    }
    let scene = space.scene_with(1.0, json!({"audio": false}));
    let id = space.start(&core, &ai(), scene);
    let job = core.wait(id, Done);
    let (numbers, sound) = read_pretend(&job.output_paths[0]);
    assert_eq!((numbers.len(), sound.len(), name(&job, 0).as_str()), (60, 0, "shot-3.mp4"));

    let scene = space.scene_with(1.5, json!({"format": "png_sequence"}));
    let id = space.start(&core, &ai(), scene);
    let job = core.wait(id, Done);
    assert_eq!((name(&job, 0).as_str(), name(&job, 1).as_str()), ("shot", "shot.wav"));
    assert_eq!(read_pretend_pictures(&job.output_paths[0]), (0..90).collect::<Vec<_>>());
    let expected = |side: f32| (f64::from(side) * 32_768.0).round() as i16;
    let expected: Vec<_> = whole_sound(90).into_iter().map(|sample| sample.map(expected)).collect();
    assert!(read_wav(&job.output_paths[1]) == expected);
    let silent = space.scene_with(0.5, json!({"format": "png_sequence", "audio": false}));
    let id = space.start(&core, &ai(), silent);
    assert_eq!(core.wait(id, Done).output_paths.len(), 1);
    core.wait_quiet();
    assert_eq!(space.leftovers(), [] as [std::path::PathBuf; 0]);
}

#[test]
fn a_paused_video_is_the_same_as_one_made_in_one_go() {
    for format in ["mp4_h264", "mp4_h265", "png_sequence"] {
        let mut space = Space::new("");
        space.world.slow.store(3, Ordering::SeqCst);
        let core = space.open();
        space.world.hold(1);
        let id = space.start(&core, &ai(), space.scene_with(200.0 / 60.0, json!({ "format": format })));
        for (pauses, frames) in [(1, 1), (2, 40), (3, 95), (4, 160)] {
            // It is in the middle of drawing or, if the pause comes late, waits a little further on.
            space.world.hold(frames + 10);
            core.wait_frames(id, frames);
            let job = core.exports.pause(id).unwrap();
            assert_eq!((job.state, job.pause_reason), (Paused, Some(PauseReason::Requested)));
            assert_eq!(job.output_paths.len(), 0);
            core.wait_quiet();
            let kept = core.job(id).frames_done;
            assert!((frames..=frames + 10).contains(&kept), "{kept} of {frames} are left");
            assert_eq!(space.world.drawing.load(Ordering::SeqCst), 0, "the game is free");
            wait_for("the game to let go", || space.world.let_go.load(Ordering::SeqCst) == pauses);
            let job = core.exports.resume(id, &ai()).unwrap();
            assert_eq!(job.pause_reason, None);
            wait_for("the next order", || space.world.orders.lock().unwrap().last().unwrap().3 == kept);
        }
        space.world.go_on();
        let job = core.wait(id, Done);
        if format == "png_sequence" {
            assert_eq!(read_pretend_pictures(&job.output_paths[0]), (0..200).collect::<Vec<_>>());
            assert_eq!(read_wav(&job.output_paths[1]).len(), 160_000);
        } else {
            assert_whole(&job, 200);
        }
        // No picture was drawn twice, except for those on the way when it stopped.
        let drawn = space.world.drawn.load(Ordering::SeqCst);
        assert!((200..=200 + 4 * 4).contains(&drawn), "{drawn}");
        core.wait_quiet();
        assert!(space.leftovers().is_empty());
    }
}

#[test]
fn sound_stays_in_place_at_odd_frame_rates() {
    let mut space = Space::new("");
    space.world.slow.store(2, Ordering::SeqCst);
    let core = space.open();
    for (fps, frames) in [(59.94, 150_u64), (24_000.0 / 1001.0, 60), (7.0, 18)] {
        let scene = space.scene_with(frames as f64 / fps, json!({ "fps": fps }));
        space.world.hold(frames / 2);
        let id = space.start(&core, &ai(), scene);
        core.wait_frames(id, frames / 3);
        core.exports.pause(id).unwrap();
        core.wait_quiet();
        space.world.go_on();
        core.exports.resume(id, &ai()).unwrap();
        let job = core.wait(id, Done);
        let (numbers, sound) = read_pretend(&job.output_paths[0]);
        assert_eq!(numbers.len() as u64, frames);
        let samples = (frames as f64 * 48_000.0 / fps + 0.5).floor() as u64;
        assert!(sound == (0..samples).map(sample).collect::<Vec<_>>(), "{fps}");
    }
}

#[test]
fn changes_that_make_no_sense_are_refused() {
    let mut space = Space::new("");
    space.world.workers.store(0, Ordering::SeqCst);
    let core = space.open();
    let exports = &core.exports;
    let start = || space.start(&core, &ai(), space.scene(30));
    let refused = |result: Result<ExportJob, Error>| {
        assert_eq!(result.unwrap_err().code(), ErrorCode::InvalidArgument);
    };

    let id = start();
    assert_eq!(core.state(id), Queued);
    // Asking for what is already so changes nothing.
    assert_eq!(exports.resume(id, &ai()).unwrap().state, Queued);
    assert_eq!(exports.pause(id).unwrap().state, Paused);
    assert_eq!(exports.pause(id).unwrap().state, Paused);
    assert_eq!(exports.cancel(id).unwrap().state, Cancelled);
    assert_eq!(exports.cancel(id).unwrap().state, Cancelled);
    refused(exports.pause(id));
    refused(exports.resume(id, &ME));

    let id = start();
    *space.world.fault.lock().unwrap() = Fault::Refuses;
    space.world.workers.store(1, Ordering::SeqCst);
    exports.games_changed();
    let job = core.wait(id, Failed);
    assert_eq!(job.error.unwrap().error, ErrorCode::VersionMismatch);
    refused(exports.pause(id));
    exports.resume(id, &ai()).unwrap();
    assert_whole(&core.wait(id, Done), 30);
    refused(exports.pause(id));
    refused(exports.resume(id, &ai()));
    refused(exports.cancel(id));

    let nobody = JobId::random();
    for result in
        [exports.pause(nobody), exports.resume(nobody, &ME), exports.cancel(nobody), exports.job(nobody)]
    {
        assert_eq!(result.unwrap_err().code(), ErrorCode::NotFound);
    }
    assert!(exports.delete(nobody).is_err() && exports.snapshot(nobody).is_err());
}

#[test]
fn a_person_who_takes_the_scene_back_stops_the_videos_of_ais() {
    let mut space = Space::new("");
    space.world.slow.store(3, Ordering::SeqCst);
    let core = space.open();
    let exports = &core.exports;
    let (scene, other) = (space.scene(120), space.scene(60));
    space.world.hold(60);
    let running = space.start(&core, &ai(), scene);
    let queued = space.start(&core, &ai(), scene);
    let requested = space.start(&core, &ai(), scene);
    let elsewhere = space.start(&core, &ai(), other);
    let mine = space.start(&core, &ME, scene);
    exports.pause(requested).unwrap();
    core.wait_frames(running, 20);

    let since = Timestamp::now();
    exports.take_back(scene, since);
    for id in [running, queued] {
        assert_eq!((core.state(id), core.job(id).pause_reason), (Paused, Some(PauseReason::TakenOver)));
    }
    assert_eq!(core.job(requested).pause_reason, Some(PauseReason::Requested));
    space.world.go_on();
    // An AI can neither begin nor go on, but the same scene is fine for the person, and another one for the AI.
    let error = space.start_with(&core, &ai(), scene, Value::Null).unwrap_err();
    assert_eq!(error.error, ErrorCode::TakenOver);
    for id in [running, requested] {
        assert_eq!(exports.resume(id, &ai()).unwrap_err(), Error::TakenOver { since });
    }
    assert_whole(&core.wait(mine, Done), 120);
    assert_whole(&core.wait(elsewhere, Done), 60);
    // The person can let one go on without giving up the scene.
    exports.resume(queued, &ME).unwrap();
    assert_whole(&core.wait(queued, Done), 120);
    assert_eq!(core.job(running).pause_reason, Some(PauseReason::TakenOver));

    exports.let_go(scene);
    assert_whole(&core.wait(running, Done), 120);
    core.wait_quiet();
    assert_eq!(core.job(requested).pause_reason, Some(PauseReason::Requested));
    exports.resume(requested, &ai()).unwrap();
    assert_whole(&core.wait(requested, Done), 120);
}

/// Whoever pauses a video that waits for the person wants it to stay paused.
#[test]
fn a_scene_that_comes_back_from_the_trash_is_not_taken_any_more() {
    let mut space = Space::new("");
    let core = space.open();
    for whole_recording in [false, true] {
        let scenes = [space.scene(30), space.scene(30)];
        scenes.iter().for_each(|scene| core.exports.take_back(*scene, Timestamp::now()));
        if whole_recording {
            let recording = space.load(scenes[0]).unwrap().recording_id;
            core.exports.recording_deleted(recording, &scenes[..1]);
        } else {
            core.exports.scene_deleted(scenes[0]);
        }
        let started = core.exports.start(&ai(), &scenes, &Value::Null, |id| space.load(id));
        assert!(matches!(started[0], ExportStartItem::Started { .. }), "{started:?}");
        let ExportStartItem::Refused { error, .. } = &started[1] else { panic!("{started:?}") };
        assert_eq!(error.error, ErrorCode::TakenOver, "the other one was not deleted");
    }
}

#[test]
fn a_requested_pause_counts_more_than_a_taken_scene() {
    let mut space = Space::new("");
    space.world.workers.store(0, Ordering::SeqCst);
    let core = space.open();
    let scene = space.scene(30);
    let id = space.start(&core, &ai(), scene);
    core.exports.take_back(scene, Timestamp::now());
    core.exports.pause(id).unwrap();
    core.exports.let_go(scene);
    assert_eq!((core.state(id), core.job(id).pause_reason), (Paused, Some(PauseReason::Requested)));
}

#[test]
fn many_scenes_at_once_each_with_its_own_answer() {
    let mut space = Space::new("");
    let core = space.open();
    let good: Vec<_> = (0..4).map(|_| space.scene(30)).collect();
    let empty = space.scene(0);
    let missing = SceneId::random();
    space.world.hold(5);
    let all = [good[0], missing, good[1], empty, good[2], good[3]];
    let answers = core.exports.start(&ai(), &all, &Value::Null, |id| space.load(id));
    let mut jobs = Vec::new();
    for (scene, answer) in all.iter().zip(&answers) {
        match answer {
            ExportStartItem::Started { scene_id, job_id } => {
                assert_eq!(scene, scene_id);
                jobs.push(*job_id);
            }
            ExportStartItem::Refused { scene_id, error } => {
                assert_eq!(scene, scene_id);
                let code = if *scene == missing { ErrorCode::NotFound } else { ErrorCode::InvalidArgument };
                assert_eq!(error.error, code);
            }
        }
    }
    assert_eq!(jobs.len(), 4);
    let drawn = || space.world.orders.lock().unwrap().iter().map(|order| order.2).collect::<Vec<_>>();
    core.wait_frames(jobs[0], 5);
    assert_eq!(jobs[1..].iter().filter(|id| core.state(**id) == Queued).count(), 3);
    jobs[..2].iter().for_each(|id| space.world.let_through(*id));
    core.wait(jobs[1], Done);
    core.wait_frames(jobs[2], 5);
    assert_eq!(core.state(jobs[3]), Queued);
    // More background games: more at the same time.
    space.world.workers.store(2, Ordering::SeqCst);
    core.exports.games_changed();
    core.wait_frames(jobs[3], 5);
    space.world.go_on();
    for id in &jobs {
        assert_whole(&core.wait(*id, Done), 30);
    }
    assert_eq!(drawn(), jobs, "in the order they were asked for");
    assert_eq!(space.world.most.load(Ordering::SeqCst), 2);
}

#[test]
fn a_preview_goes_first_but_stops_nothing() {
    let mut space = Space::new("");
    space.world.slow.store(5, Ordering::SeqCst);
    let core = space.open();
    space.world.hold(5);
    let first = space.start(&core, &ai(), space.scene(60));
    let second = space.start(&core, &ai(), space.scene(30));
    core.wait_frames(first, 5);
    let (begun, limit) = (Instant::now(), Duration::from_millis(50));
    let busy = core.exports.preview_turn(limit).err().unwrap();
    assert_eq!(busy, Error::ClientBusy(BusyReason::WorkersBusy));
    // The video goes on only after this, so nobody waited for it.
    assert!((limit..space.patience / 2).contains(&begun.elapsed()), "{:?}", begun.elapsed());
    assert_eq!((core.state(first), core.job(first).frames_done), (Running, 5));

    let turn = thread::scope(|scope| {
        let preview = scope.spawn(|| core.exports.preview_turn(Duration::from_secs(180)).unwrap());
        // It asks for the places and gets in line at once. The video still needs its time after that.
        wait_for("the preview", || space.world.asked.lock().unwrap().contains(&preview.thread().id()));
        space.world.go_on();
        preview.join().unwrap()
    });
    assert_eq!(core.job(first).frames_done, 60, "the running one was not stopped");
    assert_eq!(space.world.orders.lock().unwrap().len(), 1, "the waiting one still waits");
    thread::sleep(Duration::from_millis(100));
    assert_eq!(core.state(second), Queued);
    assert_eq!(space.world.drawing.load(Ordering::SeqCst), 0);
    drop(turn);
    assert_whole(&core.wait(second, Done), 30);
    assert!(core.exports.preview_turn(Duration::ZERO).is_ok());
    core.wait(first, Done);
    core.wait_quiet();
}

#[test]
fn a_video_shows_the_scene_as_it_was() {
    let mut space = Space::new("");
    space.world.workers.store(0, Ordering::SeqCst);
    let core = space.open();
    let scene = space.scene(30);
    let id = space.start_with(&core, &ai(), scene, json!({"fps": 30})).unwrap();
    let before = space.load(scene).unwrap();
    space.scenes.lock().unwrap().get_mut(&scene).unwrap().out_point = Some(9.0);
    let snapshot = core.exports.snapshot(id).unwrap();
    assert_eq!(snapshot.scene, before);
    assert_eq!((snapshot.start, snapshot.fps, snapshot.count, snapshot.default_fov), (1.0, 30.0, 15, 70.0));
    space.world.workers.store(1, Ordering::SeqCst);
    core.exports.games_changed();
    assert_eq!(core.wait(id, Done).frames_total, 15);
    assert!(core.exports.snapshot(id).is_err());
}

#[test]
fn an_ai_never_makes_the_users_game_draw() {
    let mut space = Space::new("");
    space.world.slow.store(3, Ordering::SeqCst);
    let core = space.open();
    space.world.hold(40);
    let id = space.start(&core, &ME, space.scene(90));
    core.wait_frames(id, 20);
    core.exports.pause(id).unwrap();
    core.wait_quiet();
    space.world.go_on();
    assert_eq!(core.exports.resume(id, &ai()).unwrap().drawn_by, DrawnBy::Worker);
    let job = core.wait(id, Done);
    assert_whole(&job, 90);
    assert_eq!(job.requested_by, ME);
    let orders: Vec<_> = space.world.orders.lock().unwrap().iter().map(|o| (o.0.clone(), o.1)).collect();
    assert_eq!(orders, [(ME, DrawnBy::Main), (ME, DrawnBy::Worker)]);

    // The person's own game is gone: said at once. A video that waits for it stays in the line.
    space.world.main_here.store(false, Ordering::SeqCst);
    let error = space.start_with(&core, &ME, space.scene(30), Value::Null).unwrap_err();
    assert_eq!(error.error, ErrorCode::NoClient);
    space.world.main_here.store(true, Ordering::SeqCst);
    space.world.hold(5);
    let first = space.start(&core, &ME, space.scene(60));
    let second = space.start(&core, &ME, space.scene(30));
    core.wait_frames(first, 5);
    space.world.main_here.store(false, Ordering::SeqCst);
    space.world.go_on();
    core.wait(first, Done);
    thread::sleep(Duration::from_millis(50));
    assert_eq!(core.state(second), Queued);
    space.world.main_here.store(true, Ordering::SeqCst);
    core.exports.games_changed();
    assert_whole(&core.wait(second, Done), 30);
}

#[test]
fn refused_before_anything_is_made() {
    let mut space = Space::new("");
    let core = space.open();
    let try_with = |settings: Value| {
        let error = space.start_with(&core, &ai(), space.scene(30), settings).unwrap_err();
        assert!(!error.message.is_empty() && !error.hint.is_empty());
        error.error
    };
    for settings in [
        json!({"width": 1921}),
        json!({"height": 1079}),
        json!({"width": 0}),
        json!({"width": 40_000, "height": 40_000}),
        json!({"fps": 0}),
        json!({"fps": 1e9}),
        json!({"bitrate_mbps": -1}),
        json!({"nonsense": 1}),
    ] {
        assert_eq!(try_with(settings.clone()), ErrorCode::InvalidArgument, "{settings}");
    }
    *space.world.refuse.lock().unwrap() = Some(Error::NoGameProfile);
    assert_eq!(try_with(Value::Null), ErrorCode::NoGameProfile);
    assert!(core.exports.jobs().is_empty());
    assert_eq!(fs::read_dir(space.path().join("Teseract/exports")).unwrap().count(), 0);

    // A game that cannot be started after all.
    *space.world.refuse.lock().unwrap() = None;
    *space.world.refuse_start.lock().unwrap() = Some(Error::NotEnoughMemory { needed_gb: 4.0, free_gb: 1.0 });
    let id = space.start(&core, &ai(), space.scene(30));
    assert_eq!(core.wait(id, Failed).error.unwrap().error, ErrorCode::NotEnoughMemory);
    *space.world.refuse_start.lock().unwrap() = None;
    core.exports.resume(id, &ai()).unwrap();
    assert_whole(&core.wait(id, Done), 30);
}

/// It stays in the line, says why, and goes on by itself.
#[test]
fn a_video_waits_for_memory_and_says_so() {
    let mut space = Space::new("");
    let core = space.open();
    let short = |free_gb| Some(Error::NotEnoughMemory { needed_gb: 4.0, free_gb });
    *space.world.short.lock().unwrap() = short(1.5);
    let id = space.start(&core, &ai(), space.scene(30));
    let note = |core: &Core| core.job(id).note.unwrap_or_default();
    wait_for("the reason", || note(&core).contains("1.5"));
    assert_eq!((core.state(id), core.job(id).error), (Queued, None));
    assert!(
        note(&core).contains("4.0") && space.news.lock().unwrap().jobs.iter().any(|job| job.note.is_some())
    );
    *space.world.short.lock().unwrap() = short(3.0);
    wait_for("the new number", || note(&core).contains("3.0"));

    // It can be paused, and does not talk about memory then.
    core.exports.pause(id).unwrap();
    core.wait_quiet();
    assert_eq!((core.state(id), note(&core)), (Paused, String::new()));
    core.exports.resume(id, &ai()).unwrap();
    wait_for("the reason again", || note(&core).contains("3.0"));

    *space.world.short.lock().unwrap() = None;
    assert_whole(&core.wait(id, Done), 30);
    assert_eq!(note(&core), "");
}

/// The first one is too wide for the memory that is left. Those behind it are not.
#[test]
fn a_video_that_waits_for_memory_lets_the_others_go_first() {
    let mut space = Space::new("");
    let core = space.open();
    let wide = space.scene(30);
    *space.world.short.lock().unwrap() = Some(Error::NotEnoughMemory { needed_gb: 6.5, free_gb: 5.0 });
    let first = space.start(&core, &ai(), wide);
    wait_for("the reason", || core.job(first).note.is_some());
    let recording = core.exports.snapshot(first).unwrap().scene.recording_id;
    *space.world.short_of.lock().unwrap() = Some(recording);
    // One more of the same recording has the same trouble, and waits behind it.
    let same = space.start(&core, &ai(), wide);
    let others = [30, 40].map(|frames| (space.start(&core, &ai(), space.scene(frames)), frames));
    for (id, frames) in others {
        assert_whole(&core.wait(id, Done), frames.into());
    }
    assert_eq!((core.state(first), core.state(same)), (Queued, Queued));
    assert_eq!(space.world.most.load(Ordering::SeqCst), 1);
    let waiting = core.exports.waiting_for_memory();
    assert!(waiting.len() == 2 && waiting.contains(&first) && waiting.contains(&same));

    *space.world.short.lock().unwrap() = None;
    assert_whole(&core.wait(first, Done), 30);
    assert_whole(&core.wait(same, Done), 30);
    assert_eq!(space.world.most.load(Ordering::SeqCst), 1);
    assert!(core.exports.waiting_for_memory().is_empty());
}

#[test]
fn whatever_happens_to_the_game_the_rest_can_be_made_later() {
    let ends = |space: &mut Space, fault| {
        let core = space.open();
        *space.world.fault.lock().unwrap() = fault;
        let id = space.start(&core, &ai(), space.scene(150));
        // Whether the core was still waiting when it had everything that came before the fault.
        let mut had_all = false;
        wait_for("the end", || {
            let job = core.job(id);
            had_all |= (job.state, job.frames_done) == (Running, 75);
            job.state == Failed
        });
        let job = core.job(id);
        (core, job, had_all)
    };
    let check = |job: &ExportJob, text| {
        let error = job.error.as_ref().unwrap();
        assert_eq!(error.error, ErrorCode::ExportFailed);
        assert!(error.message.ends_with(text), "{}", error.message);
        assert_eq!((job.frames_done, job.output_paths.len()), (75, 0), "{text}");
    };
    let rest = |space: &Space, core: &Core, id| {
        core.exports.resume(id, &ai()).unwrap();
        assert_whole(&core.wait(id, Done), 150);
        assert_eq!(space.world.orders.lock().unwrap().last().unwrap().3, 75);
    };
    for (fault, text) in [
        (Fault::DiesTwiceAt(75), "The game that drew it closed."),
        (Fault::FailsAt(75), "The game stopped while drawing the pictures."),
        (Fault::SkipsAt(75), "The game sent pictures or sound that do not fit."),
    ] {
        let mut space = Space::new("");
        let (core, job, _) = ends(&mut space, fault);
        check(&job, text);
        rest(&space, &core, job.id);
    }

    let (mut space, job) = until_silent(|patience| {
        let mut space = Space::new("");
        space.patience = patience;
        // A slow computer can be silent for a while too, and then the encoder may also seem to be stuck.
        let (_, job, had_all) = ends(&mut space, Fault::SilentAt(75));
        let only_the_game = had_all && !space.log().contains(" broke: ");
        ((space, job), only_the_game)
    });
    check(&job, "The game sent no picture for a long time.");
    space.patience = Duration::from_secs(60);
    let core = space.open();
    rest(&space, &core, job.id);
}

/// A shader pack in 8K can need longer for the first picture than anybody waits for a game that says nothing.
#[test]
fn a_game_that_says_that_it_is_at_work_has_all_the_time() {
    let mut space = Space::new("");
    space.patience = Duration::from_secs(2);
    let core = space.open();
    *space.world.fault.lock().unwrap() = Fault::BusyAt(5);
    let id = space.start(&core, &ai(), space.scene(30));
    assert_whole(&core.wait(id, Done), 30);
    assert_eq!(space.world.orders.lock().unwrap().len(), 1);
}

/// It started, and closed before it heard what to draw.
#[test]
fn a_game_that_vanishes_before_its_order_is_replaced_once() {
    let mut space = Space::new("");
    let core = space.open();
    *space.world.vanishing.lock().unwrap() = 1;
    let id = space.start(&core, &ai(), space.scene(30));
    assert_eq!(core.wait(id, Done).frames_done, 30);
    *space.world.vanishing.lock().unwrap() = 2;
    let id = space.start(&core, &ai(), space.scene(30));
    let error = core.wait(id, Failed).error.unwrap();
    assert!(error.message.contains("The game that drew it closed."), "{}", error.message);
}

/// The video goes on in the next game, but only once: whatever ends every game would go on for ever.
#[test]
fn a_hidden_game_that_dies_costs_nothing_the_first_time() {
    for fault in [Fault::DiesAt(75), Fault::LosesCardAt(75), Fault::DiesAt(0)] {
        let mut space = Space::new("");
        let core = space.open();
        *space.world.fault.lock().unwrap() = fault;
        let id = space.start(&core, &ai(), space.scene(150));
        assert_whole(&core.wait(id, Done), 150);
        let firsts: Vec<_> = space.world.orders.lock().unwrap().iter().map(|order| order.3).collect();
        assert_eq!(firsts, if fault == Fault::DiesAt(0) { [0, 0] } else { [0, 75] }, "{fault:?}");
        assert_eq!(space.world.spoiled.load(Ordering::SeqCst), 1, "{fault:?}");
    }
    // The game of a person has a person in it, who decides.
    let mut space = Space::new("");
    let core = space.open();
    *space.world.fault.lock().unwrap() = Fault::DiesAt(75);
    let id = space.start(&core, &Actor::Human, space.scene(150));
    assert_eq!(core.wait(id, Failed).frames_done, 75);
}

#[test]
fn a_picture_without_all_land_is_mentioned() {
    let mut space = Space::new("");
    let core = space.open();
    *space.world.fault.lock().unwrap() = Fault::MissesLandAt(90);
    let id = space.start(&core, &ai(), space.scene(150));
    let note = core.wait(id, Done).note.unwrap();
    assert!(note.contains("0:01") && note.contains("missing"), "{note}");
    let whole = space.start(&core, &ai(), space.scene(30));
    assert_eq!(core.wait(whole, Done).note, None);
}

#[test]
fn land_that_was_not_recorded_yet_is_mentioned_once() {
    let mut space = Space::new("");
    let core = space.open();
    *space.world.fault.lock().unwrap() = Fault::NoLandYetAt(70);
    let id = space.start(&core, &ai(), space.scene(150));
    let note = core.wait(id, Done).note.unwrap();
    assert!(
        note.contains("0:01") && note.contains("tick 12") && note.contains("the drawing is right"),
        "{note}"
    );
    assert_eq!(note.matches("the drawing is right").count(), 1, "{note}");
    let whole = space.start(&core, &ai(), space.scene(30));
    assert_eq!(core.wait(whole, Done).note, None);
}

#[test]
fn what_a_game_cannot_show_is_mentioned() {
    let mut space = Space::new("");
    let core = space.open();
    *space.world.fault.lock().unwrap() = Fault::LeavesOutFog;
    let id = space.start(&core, &ai(), space.scene(30));
    let note = core.wait(id, Done).note.unwrap();
    assert!(note.contains("fog") && note.contains("shader pack"), "{note}");
    let whole = space.start(&core, &ai(), space.scene(30));
    assert_eq!(core.wait(whole, Done).note, None);
}

#[test]
fn cancelled_and_deleted_videos_leave_nothing_behind() {
    let mut space = Space::new("");
    space.world.slow.store(3, Ordering::SeqCst);
    let core = space.open();
    let exports = &core.exports;
    let files = || {
        let all = fs::read_dir(space.path().join("Teseract/exports")).unwrap();
        all.map(|entry| entry.unwrap().file_name().into_string().unwrap()).collect::<Vec<_>>()
    };
    let pictures = json!({"format": "png_sequence"});
    // While it runs, while it waits, while it is paused.
    space.world.hold(100);
    let ids = [json!({}), pictures.clone(), json!({}), pictures]
        .map(|settings| space.start(&core, &ai(), space.scene_with(5.0, settings)));
    core.wait_frames(ids[0], 10);
    exports.pause(ids[2]).unwrap();
    assert_eq!(files().len(), 7, "{:?}", files());
    exports.cancel(ids[0]).unwrap();
    core.wait_frames(ids[1], 10);
    let (scene, recording) = {
        let scene = space.load(core.job(ids[1]).scene_id).unwrap();
        (scene.id, space.load(core.job(ids[2]).scene_id).unwrap().recording_id)
    };
    exports.scene_deleted(scene);
    exports.recording_deleted(recording, &[]);
    let last = core.job(ids[3]);
    assert_eq!(exports.delete(ids[3]).unwrap(), Deleted { item: None, kept: Vec::new() });
    core.wait_quiet();
    assert!([ids[0], ids[1], ids[2]].iter().all(|id| core.state(*id) == Cancelled));
    assert!(exports.job(last.id).is_err());
    wait_for("the news", || space.news.lock().unwrap().removed == [last.id]);
    assert_eq!(files(), [] as [&str; 0]);
    assert!(space.leftovers().is_empty());

    // A finished one goes to the trash and can come back.
    space.world.go_on();
    let id = space.start(&core, &ai(), space.scene(30));
    let path = core.wait(id, Done).output_paths[0].clone();
    exports.scene_deleted(core.job(id).scene_id);
    assert_eq!(core.state(id), Done);
    let item = exports.delete(id).unwrap().item.unwrap();
    assert!(!path.exists() && exports.job(id).is_err());
    core.store.restore(item.id).unwrap();
    assert_eq!(read_pretend(&path).0.len(), 30);
    assert_eq!(exports.jobs().len(), 3);
}

/// A job never deletes a file only because of its name.
#[test]
fn deleting_a_video_never_takes_a_file_of_the_user() {
    let mut space = Space::new("");
    let core = space.open();
    let exports = &core.exports;
    let folder = space.path().join("Teseract/exports");
    let make = |settings: Value| {
        let id = space.start(&core, &ai(), space.scene_with(0.5, settings));
        (id, core.wait(id, Done).output_paths)
    };
    // The user cut the video and saved it under the same name.
    let (id, paths) = make(json!({}));
    let mut cut = fs::read(&paths[0]).unwrap();
    cut.truncate(cut.len() - 1);
    fs::write(&paths[0], &cut).unwrap();
    assert_eq!(exports.delete(id).unwrap(), Deleted { item: None, kept: paths.clone() });
    assert!(fs::read(&paths[0]).unwrap() == cut && exports.job(id).is_err());

    // Something of the user lies among the pictures: only the pictures go, and they can come back.
    let pictures = json!({"format": "png_sequence"});
    let (id, paths) = make(pictures.clone());
    let mine = paths[0].join("000030.png");
    fs::write(&mine, "mine").unwrap();
    let deleted = exports.delete(id).unwrap();
    assert!(deleted.kept.is_empty() && !paths[1].exists());
    assert_eq!(fs::read_dir(&paths[0]).unwrap().count(), 1);
    core.store.restore(deleted.item.unwrap().id).unwrap();
    assert_eq!(fs::read_dir(&paths[0]).unwrap().count(), 31);
    fs::remove_file(&mine).unwrap();
    assert_eq!(read_pretend_pictures(&paths[0]), (0..30).collect::<Vec<_>>());
    fs::remove_dir_all(&paths[0]).unwrap();

    // One of the pictures was changed: nobody knows what the folder is now, so it stays. The sound goes.
    let (id, paths) = make(pictures);
    let changed = paths[0].join("000007.png");
    let mut bytes = fs::read(&changed).unwrap();
    let place = bytes.len() - 14;
    bytes[place] ^= 1;
    fs::write(&changed, bytes).unwrap();
    let deleted = exports.delete(id).unwrap();
    assert_eq!(deleted.kept, [paths[0].clone()]);
    assert!(deleted.item.is_some() && changed.exists() && !paths[1].exists());

    // While pictures are made, they are not in the exports folder yet, so nothing of the user can be mixed up.
    space.world.hold(20);
    let id =
        space.start(&core, &ai(), space.scene_with(3.0, json!({"format": "png_sequence", "audio": false})));
    core.wait_frames(id, 20);
    let is_empty =
        |path: &std::path::PathBuf| fs::read_dir(path).is_ok_and(|mut inside| inside.next().is_none());
    let mut inside = fs::read_dir(&folder).unwrap().map(|entry| entry.unwrap().path());
    let reserved = inside.find(is_empty).unwrap();
    fs::write(reserved.join("000000.png"), "mine").unwrap();
    space.world.go_on();
    let job = core.wait(id, Done);
    assert_ne!(job.output_paths[0], reserved);
    assert_eq!(read_pretend_pictures(&job.output_paths[0]).len(), 180);
    assert_eq!(fs::read(reserved.join("000000.png")).unwrap(), b"mine");
}

#[test]
fn nothing_is_ever_overwritten() {
    let mut space = Space::new("");
    space.world.workers.store(0, Ordering::SeqCst);
    let core = space.open();
    let exports = space.path().join("Teseract/exports");
    let start = || space.start(&core, &ai(), space.scene(30));
    // The user deletes the empty file of a job that waits. Its name stays promised to that job.
    let first = start();
    fs::remove_file(exports.join("shot.mp4")).unwrap();
    let second = start();
    assert!(exports.join("shot-2.mp4").exists());
    // The user puts an own file where a video was to go.
    let third = start();
    fs::write(exports.join("shot-3.mp4"), "mine").unwrap();
    let fourth = start();
    fs::write(exports.join("shot-4.mp4"), "mine too").unwrap();
    core.exports.cancel(fourth).unwrap();
    space.world.workers.store(1, Ordering::SeqCst);
    core.exports.games_changed();
    let jobs = [first, second, third].map(|id| core.wait(id, Done));
    for job in &jobs {
        assert_whole(job, 30);
    }
    assert_eq!(jobs.each_ref().map(|job| name(job, 0)), ["shot.mp4", "shot-2.mp4", "shot-5.mp4"]);
    assert_eq!(fs::read(exports.join("shot-3.mp4")).unwrap(), b"mine");
    assert_eq!(fs::read(exports.join("shot-4.mp4")).unwrap(), b"mine too");
}

#[test]
fn news_tell_how_far_it_is() {
    let mut space = Space::new("");
    space.world.slow.store(8, Ordering::SeqCst);
    let core = space.open();
    let begun = Instant::now();
    let id = space.start(&core, &ai(), space.scene(120));
    core.wait(id, Done);
    wait_for("the last news", || space.news.lock().unwrap().jobs.last().is_some_and(|job| job.state == Done));
    let quarters = begun.elapsed().as_millis() as usize / 250;
    let news = space.news.lock().unwrap();
    let states: Vec<_> = news.jobs.iter().map(|job| job.state).collect();
    assert_eq!((states[0], states[1]), (Queued, Running));
    let progress: Vec<_> = news.jobs.iter().map(|job| job.progress).collect();
    assert!(progress.is_sorted() && *progress.last().unwrap() == 1.0, "{progress:?}");
    // Drawing takes a second or more, and there is news four times a second, besides that about the state.
    let between = progress.iter().filter(|progress| (0.001..0.999).contains(*progress)).count();
    assert!(between >= 2 && progress.len() <= quarters + 6, "{} in {quarters} quarters", progress.len());
    assert!(news.log.iter().any(|line| line.contains("ms copying")));
}

#[test]
fn a_video_keeps_its_look_or_says_that_it_changed() {
    use teseract_link::Graphics::{Opengl, Vulkan};
    let mut space = Space::new("");
    let draws = |space: &Space, graphics| *space.world.graphics.lock().unwrap() = Some(graphics);
    let die_at = |space: &Space, frame| *space.world.fault.lock().unwrap() = Fault::DiesTwiceAt(frame);
    let looks = |space: &Space| std::mem::take(&mut *space.world.looks.lock().unwrap());
    draws(&space, Opengl);
    die_at(&space, 65);
    let core = space.open();
    let id = space.start(&core, &ai(), space.scene(200));
    // Whoever gives out the next game hears how the first part looks. Here it can be done, but that game breaks too.
    core.wait(id, Failed);
    assert!(core.job(id).frames_done > 0);
    assert_eq!((looks(&space), core.job(id).note), (vec![None, Some(Opengl)], None));
    // After that, a finished video is worth more than an even one. The job says what happened, also after a restart.
    draws(&space, Vulkan);
    core.exports.resume(id, &ai()).unwrap();
    let job = core.wait(id, Done);
    assert_whole(&job, 200);
    assert_eq!(looks(&space), [None]);
    let note = job.note.unwrap();
    assert!(note.contains("OpenGL") && note.contains("Vulkan"), "{note}");
    drop(core);
    let core = space.open();
    assert_eq!(core.job(id).note, Some(note));

    // Nothing was drawn before the first game broke, so there is nothing to match and nothing to say.
    draws(&space, Opengl);
    die_at(&space, 0);
    let id = space.start(&core, &ai(), space.scene(60));
    core.wait(id, Failed);
    draws(&space, Vulkan);
    core.exports.resume(id, &ai()).unwrap();
    assert_eq!(core.wait(id, Done).note, None);
    assert_eq!(looks(&space), [None, None, None]);
}
