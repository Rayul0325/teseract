//! What a review found: broken programs, slow games, power cuts, and files of the user.
#![allow(clippy::unwrap_used, clippy::panic)]

mod common;

use std::sync::atomic::Ordering;

use common::*;
use serde_json::json;
use teseract_core::ExportState::*;
use teseract_core::*;

fn assert_whole(job: &ExportJob, frames: u64) {
    assert_eq!((job.state, job.frames_done), (Done, frames), "{job:?}");
    if job.output_paths[0].is_dir() {
        assert_eq!(read_pretend_pictures(&job.output_paths[0]), (0..frames).collect::<Vec<_>>());
        let expected = |side: f32| (f64::from(side) * 32_768.0).round() as i16;
        let expected: Vec<_> = whole_sound(frames).into_iter().map(|both| both.map(expected)).collect();
        assert!(read_wav(&job.output_paths[1]) == expected, "the sound differs");
        return;
    }
    let (numbers, sound) = read_pretend(&job.output_paths[0]);
    assert_eq!(numbers, (0..frames).collect::<Vec<_>>());
    assert!(sound == whole_sound(frames), "the sound differs");
}

/// It can encode pictures, but not join them, or not the sound. The next program can.
#[test]
fn a_program_that_can_only_do_half_is_passed_over() {
    for plan in ["join-fails", "no-aac", "large-join-fails"] {
        let mut space = Space::new(plan);
        space.add_ffmpeg("");
        let core = space.open();
        let id = space.start(&core, &ai(), space.scene(90));
        assert_whole(&core.wait(id, Done), 90);
        assert_eq!(space.world.drawn.load(Ordering::SeqCst), 90, "{plan}: nothing is drawn twice");
    }
    // Without sound the missing encoder for it does not matter.
    let mut space = Space::new("no-aac");
    let core = space.open();
    let id = space.start(&core, &ai(), space.scene_with(1.0, json!({"audio": false})));
    core.wait(id, Done);
}

/// The graphics card gives up in the middle of a video. Nobody has to do anything.
#[test]
fn a_graphics_card_that_breaks_is_replaced_at_once() {
    let mut space = Space::new("card-dies-after 100");
    let core = space.open();
    let id = space.start(&core, &ai(), space.scene(300));
    assert_whole(&core.wait(id, Done), 300);
    let orders = space.world.orders.lock().unwrap().clone();
    assert!(orders.len() > 1 && orders.iter().all(|order| order.2 == id));
    assert_eq!(space.world.most.load(Ordering::SeqCst), 1, "the game was not given away in between");
}

/// The game takes longer to let go than anyone waits, and then gets the same video again.
#[test]
fn a_late_answer_of_the_last_order_does_not_end_the_next() {
    let mut space = Space::new("");
    let core = space.open();
    space.world.hold(30);
    space.world.clinging.store(true, Ordering::SeqCst);
    let id = space.start(&core, &ai(), space.scene(400));
    core.wait_frames(id, 20);
    core.exports.pause(id).unwrap();
    core.wait_quiet();
    assert_eq!(space.world.let_go.load(Ordering::SeqCst), 0, "it is still letting go");
    space.world.hold(300);
    core.exports.resume(id, &ai()).unwrap();
    core.wait_frames(id, 100);
    // The next order is in the middle of its work, and now the answer comes.
    space.world.clinging.store(false, Ordering::SeqCst);
    wait_for("the late answer", || space.world.let_go.load(Ordering::SeqCst) == 1);
    space.world.go_on();
    assert_whole(&core.wait(id, Done), 400);
    assert_eq!(space.world.orders.lock().unwrap().len(), 2);
    assert_eq!(space.world.let_go.load(Ordering::SeqCst), 1);
}

#[test]
fn nothing_unsaved_is_trusted_after_a_power_cut() {
    for (format, frames) in [("png_sequence", 260), ("mp4_h264", 200)] {
        let mut space = Space::new("");
        let core = space.open();
        space.world.hold(130);
        let id = space.start(&core, &ai(), space.scene_with(6.0, json!({ "format": format })));
        let safe = given_out(format, 130);
        wait_for("the first frames to be safe", || space.safe(id) == safe);
        space.world.hold(frames);
        wait_for("more files", || space.written(id) == given_out(format, frames));
        let ends = [false, true].map(|only_sound| space.after_a_power_cut(id, safe, only_sound));
        drop(core);
        for mut after in ends {
            let core = after.open();
            assert_eq!((core.state(id), core.job(id).frames_done), (Failed, safe));
            core.exports.resume(id, &ai()).unwrap();
            assert_whole(&core.wait(id, Done), 360);
        }
    }
}

/// A game that needs long to open a recording does not hold up a pause, a cancel or the end of the core.
#[test]
fn a_slow_start_can_be_stopped() {
    let mut space = Space::new("");
    let core = space.open();
    space.world.opening.store(true, Ordering::SeqCst);
    let id = space.start(&core, &ai(), space.scene(30));
    wait_for("the order", || !space.world.orders.lock().unwrap().is_empty());
    core.exports.pause(id).unwrap();
    space.world.opening.store(false, Ordering::SeqCst);
    core.wait_quiet();
    core.exports.resume(id, &ai()).unwrap();
    assert_whole(&core.wait(id, Done), 30);
    assert_eq!(space.world.let_go.load(Ordering::SeqCst), 1, "the first order was called off");
}

/// One program never manages the last step. The other had one bad moment, so it is the one to try again.
#[test]
fn the_other_program_gets_its_second_chance() {
    let mut space = Space::new("large-join-fails");
    space.add_ffmpeg("large-join-fails");
    let core = space.open();
    let id = space.start(&core, &ai(), space.scene(60));
    core.wait(id, Failed);
    core.wait_quiet();
    std::fs::write(space.search[1].join("pretend.txt"), "").unwrap();
    core.exports.resume(id, &ai()).unwrap();
    assert_whole(&core.wait(id, Done), 60);
    assert_eq!(space.world.drawn.load(Ordering::SeqCst), 60);
}

/// A picture cannot be saved. Going on for an hour would only make more that nobody can trust.
#[test]
fn drawing_stops_soon_after_something_cannot_be_saved() {
    let mut space = Space::new("");
    // At most 20 pictures a second: only if nobody notices for ten seconds, there are too many.
    space.world.slow.store(50, Ordering::SeqCst);
    let core = space.open();
    let id = space.start(&core, &ai(), space.scene_with(10.0, json!({"format": "png_sequence"})));
    let mut lost = 5;
    loop {
        let picture = space.unfinished(id).join(format!("pictures/{lost:06}.png"));
        wait_for("the picture", || std::fs::remove_file(&picture).is_ok());
        wait_for("the end", || core.state(id) == Failed || space.safe(id) > lost);
        if core.state(id) == Failed {
            break;
        }
        // It was saved just before it was gone. Then a later one.
        lost = space.safe(id) + 5;
    }
    core.wait(id, Failed);
    let drawn = space.world.drawn.load(Ordering::SeqCst);
    assert!(drawn < lost + 200, "{drawn} of 600 were drawn, and {lost} was lost");
    space.world.slow.store(0, Ordering::SeqCst);
    // What was surely saved is kept, and the rest is made again.
    core.exports.resume(id, &ai()).unwrap();
    assert_whole(&core.wait(id, Done), 600);
}
