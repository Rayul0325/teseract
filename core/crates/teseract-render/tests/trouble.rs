//! What can go wrong outside of the games: ffmpeg, the internet, the disk, and the core itself.
#![allow(clippy::unwrap_used, clippy::panic, clippy::print_stdout)]

mod common;

use std::fs;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::thread;
use std::time::{Duration, Instant};

use common::*;
use serde_json::json;
use sha2::{Digest, Sha256};
use teseract_core::ExportState::*;
use teseract_core::*;
use teseract_render::{Build, Deleted, Fetch, Stop};
use teseract_store::Part;

fn assert_whole(job: &ExportJob, frames: u64) {
    assert_eq!((job.state, job.frames_done), (Done, frames), "{job:?}");
    if job.output_paths[0].is_dir() {
        assert_eq!(read_pretend_pictures(&job.output_paths[0]), (0..frames).collect::<Vec<_>>());
        assert_eq!(read_wav(&job.output_paths[1]).len() as u64, frames * 800);
        return;
    }
    let (numbers, sound) = read_pretend(&job.output_paths[0]);
    assert_eq!(numbers, (0..frames).collect::<Vec<_>>());
    assert!(sound == whole_sound(frames), "the sound differs");
}

// The encoder

#[test]
fn an_encoder_that_dies_or_hangs_costs_a_second() {
    let ends = |space: &mut Space| {
        let core = space.open();
        let id = space.start(&core, &ai(), space.scene(200));
        let job = core.wait(id, Failed);
        assert_eq!(job.error.as_ref().unwrap().error, ErrorCode::ExportFailed);
        assert_eq!(space.world.drawing.load(Ordering::SeqCst), 0);
        (core, job)
    };
    let mut died = Space::new("die-after 100\nno-cards");
    let (core, job) = ends(&mut died);
    assert_eq!(job.frames_done, 60, "whole seconds are kept");
    died.plan("");
    core.exports.resume(job.id, &ai()).unwrap();
    assert_whole(&core.wait(job.id, Done), 200);

    let (mut hung, job) = until_silent(|patience| {
        let mut space = Space::new("hang-after 100\nno-cards");
        space.patience = patience;
        let (_, job) = ends(&mut space);
        let hangs = space.pretend_ffmpeg().with_file_name("hangs").exists();
        ((space, job), hangs)
    });
    assert_eq!(job.frames_done, 60, "whole seconds are kept");
    hung.plan("");
    hung.patience = died.patience;
    let core = hung.open();
    core.exports.resume(job.id, &ai()).unwrap();
    assert_whole(&core.wait(job.id, Done), 200);
}

/// The worst kind of encoder: it says that all went well.
#[test]
fn an_encoder_that_loses_pictures_is_not_believed() {
    for format in ["mp4_h264", "png_sequence"] {
        let mut space = Space::new("");
        space.world.slow.store(2, Ordering::SeqCst);
        let core = space.open();
        space.world.hold(110);
        let id = space.start(&core, &ai(), space.scene_with(3.0, json!({ "format": format })));
        core.wait_frames(id, 70);
        core.exports.pause(id).unwrap();
        core.wait_quiet();
        let good = core.job(id).frames_done;
        space.plan("loses 20");
        space.world.go_on();
        core.exports.resume(id, &ai()).unwrap();
        assert_eq!(core.wait(id, Failed).error.unwrap().error, ErrorCode::ExportFailed);
        assert_eq!(core.job(id).frames_done, good, "only what came before counts");
        space.plan("join-loses");
        core.exports.resume(id, &ai()).unwrap();
        if format == "mp4_h264" {
            assert_eq!(core.wait(id, Failed).frames_done, 180);
            space.plan("");
            core.exports.resume(id, &ai()).unwrap();
        }
        assert_whole(&core.wait(id, Done), 180);
    }
}

#[test]
fn parts_of_different_encoders_become_one_video() {
    let mut space = Space::new("card-dies-after 70");
    let core = space.open();
    let id = space.start(&core, &ai(), space.scene(250));
    let job = core.wait(id, Done);
    core.wait_quiet();
    let log = space.log();
    let used: Vec<_> = log.lines().filter_map(|line| line.split("pictures with ").nth(1)).collect();
    let used: Vec<_> = used.iter().map(|rest| rest.split(',').next().unwrap()).collect();
    assert!(used.len() > 1 && used.last() == Some(&"libx264"), "{used:?}");
    // The parts do not fit together, so some pictures are encoded once more. None is drawn again.
    assert_whole(&job, 250);
    let file = fs::read(&job.output_paths[0]).unwrap();
    let holds = |name: &str| file.windows(name.len()).any(|bytes| bytes == name.as_bytes());
    assert!(holds("libx264") && !holds(used[0]));
}

/// There is only one encoder for pictures, and only one of each kind without a graphics card.
#[test]
fn the_last_encoder_is_never_given_up() {
    for (format, plan) in [("png_sequence", "die-after 30"), ("mp4_h264", "die-after 70\nno-cards")] {
        let mut space = Space::new(plan);
        let core = space.open();
        let id = space.start(&core, &ai(), space.scene_with(5.0, json!({ "format": format })));
        for _ in 0..4 {
            core.wait(id, Failed);
            core.wait_quiet();
            assert_eq!(core.exports.resume(id, &ai()).unwrap().state, Queued);
        }
        space.plan("");
        wait_for("the end", || {
            if core.state(id) == Failed {
                core.exports.resume(id, &ai()).unwrap();
            }
            core.state(id) == Done
        });
        assert_whole(&core.job(id), 300);
    }
}

#[test]
fn without_a_graphics_card_the_processor_does_it() {
    let mut space = Space::new("no-cards");
    let core = space.open();
    for (format, name) in [("mp4_h264", "libx264"), ("mp4_h265", "libx265")] {
        let id = space.start(&core, &ai(), space.scene_with(0.5, json!({ "format": format })));
        assert_whole(&core.wait(id, Done), 30);
        core.wait_quiet();
        wait_for(name, || space.log().contains(&format!("pictures with {name}")));
    }
}

#[test]
fn if_joining_fails_nothing_is_drawn_again() {
    let mut space = Space::new("large-join-fails");
    let core = space.open();
    let id = space.start(&core, &ai(), space.scene(90));
    let job = core.wait(id, Failed);
    assert_eq!((job.frames_done, job.error.unwrap().error), (90, ErrorCode::ExportFailed));
    space.plan("");
    // No game is needed for the rest.
    space.world.workers.store(0, Ordering::SeqCst);
    *space.world.refuse.lock().unwrap() = Some(Error::NoGameProfile);
    core.exports.resume(id, &ai()).unwrap();
    assert_whole(&core.wait(id, Done), 90);
    assert_eq!(space.world.drawn.load(Ordering::SeqCst), 90);
}

// Finding and getting ffmpeg

/// Gives a file from this computer, as the internet would.
struct FromHere {
    archive: PathBuf,
    count: Arc<AtomicUsize>,
    /// The second half comes only after this is set.
    rest: Arc<AtomicBool>,
}

impl FromHere {
    fn new(archive: &Path, count: &Arc<AtomicUsize>) -> Box<Self> {
        Box::new(Self {
            archive: archive.to_path_buf(),
            count: Arc::clone(count),
            rest: Arc::new(true.into()),
        })
    }
}

impl Fetch for FromHere {
    fn fetch(&self, _: &str, _: u64, to: &Path, stop: &Stop) -> Result<(), String> {
        self.count.fetch_add(1, Ordering::SeqCst);
        let bytes = fs::read(&self.archive).map_err(|error| error.to_string())?;
        let half = bytes.len() / 2;
        fs::write(to, &bytes[..half]).unwrap();
        while !self.rest.load(Ordering::SeqCst) {
            if stop.asked() {
                return Err("stopped".to_owned());
            }
            thread::sleep(Duration::from_millis(5));
        }
        fs::write(to, bytes).unwrap();
        Ok(())
    }
}

/// An archive with the pretend ffmpeg inside, and a computer that has none.
fn to_get(space: &mut Space) -> (PathBuf, Build) {
    let place = space.path().join("internet");
    fs::create_dir_all(place.join("build/bin")).unwrap();
    let program = format!("build/bin/ffmpeg{}", std::env::consts::EXE_SUFFIX);
    fs::copy(env!("CARGO_BIN_EXE_teseract-pretend-ffmpeg"), place.join(&program)).unwrap();
    let archive = place.join("archive.tar");
    let made =
        Command::new("tar").current_dir(&place).args(["-cf", "archive.tar", "build"]).status().unwrap();
    assert!(made.success());
    let bytes = fs::read(&archive).unwrap();
    let build = Build {
        version: "0.1".to_owned(),
        url: "https://example.invalid/ffmpeg".to_owned(),
        sha256: Sha256::digest(&bytes).iter().map(|byte| format!("{byte:02x}")).collect(),
        size: bytes.len() as u64,
        program_size: fs::metadata(place.join(&program)).unwrap().len(),
        program,
    };
    space.search.clear();
    space.build = Some(build.clone());
    (archive, build)
}

fn in_bin(space: &Space) -> Vec<String> {
    let all = fs::read_dir(space.path().join("Teseract/bin")).unwrap();
    all.map(|entry| entry.unwrap().file_name().into_string().unwrap()).collect()
}

#[test]
fn ffmpeg_is_downloaded_once() {
    let mut space = Space::with_ffmpeg(None);
    let (archive, build) = to_get(&mut space);
    space.world.workers.store(2, Ordering::SeqCst);
    // Left over from a core that died while downloading.
    fs::create_dir_all(space.path().join("Teseract/bin/.tmp-ffmpeg/x")).unwrap();
    let count = Arc::new(AtomicUsize::new(0));
    let rest = Arc::new(AtomicBool::new(false));
    let fetch = || Box::new(FromHere { rest: Arc::clone(&rest), ..*FromHere::new(&archive, &count) });
    let core = space.open_with(fetch(), &[]);
    let ids = [space.start(&core, &ai(), space.scene(30)), space.start(&core, &ai(), space.scene(30))];
    // A preview does not have to wait for the download.
    wait_for("the download", || count.load(Ordering::SeqCst) == 1);
    drop(core.exports.preview_turn(Duration::from_secs(60)).unwrap());
    let half = |(done, _): &(u64, u64)| (1..build.size).contains(done);
    wait_for("news of the first half", || space.news.lock().unwrap().getting.iter().any(half));
    assert!(ids.iter().all(|id| core.state(*id) == Queued));
    rest.store(true, Ordering::SeqCst);
    for id in ids {
        assert_whole(&core.wait(id, Done), 30);
    }
    assert_eq!(count.load(Ordering::SeqCst), 1);
    let getting = space.news.lock().unwrap().getting.clone();
    assert!(getting.is_sorted() && getting.iter().any(half));
    assert_eq!(getting.last(), Some(&(build.size, build.size)));
    drop(core);
    assert_eq!(in_bin(&space), [format!("ffmpeg-0.1{}", std::env::consts::EXE_SUFFIX)]);

    let core = space.open_with(fetch(), &[]);
    let id = space.start(&core, &ai(), space.scene(30));
    assert_whole(&core.wait(id, Done), 30);
    assert_eq!(count.load(Ordering::SeqCst), 1);
}

#[test]
fn a_download_that_fails_or_is_wrong_is_never_used() {
    for wrong in ["offline", "hash", "archive", "program"] {
        let mut space = Space::with_ffmpeg(None);
        let (archive, build) = to_get(&mut space);
        let count = Arc::new(AtomicUsize::new(0));
        let good = FromHere::new(&archive, &count);
        match wrong {
            // It would work, but it is not the one we know.
            "hash" => space.build = Some(Build { sha256: "0".repeat(64), ..build }),
            "archive" => {
                fs::write(&archive, "something else").unwrap();
                let sha256 = Sha256::digest("something else").iter().map(|b| format!("{b:02x}")).collect();
                space.build = Some(Build { sha256, ..build });
            }
            "program" => space.build = Some(Build { program: "build/other".to_owned(), ..build }),
            _ => {}
        }
        let core = space.open_with(if wrong == "offline" { Box::new(NoInternet) } else { good }, &[]);
        let id = space.start(&core, &ai(), space.scene(30));
        let error = core.wait(id, Failed).error.unwrap();
        assert_eq!(error.error, ErrorCode::FfmpegUnavailable, "{wrong}");
        assert!(error.hint.contains("ffmpeg_path"));
        assert_eq!(in_bin(&space), [] as [&str; 0]);
        assert_eq!(space.world.orders.lock().unwrap().len(), 0, "no game was bothered");
        // The user chooses one in the settings and goes on.
        let own = space.pretend_ffmpeg();
        fs::create_dir_all(own.parent().unwrap()).unwrap();
        fs::copy(env!("CARGO_BIN_EXE_teseract-pretend-ffmpeg"), &own).unwrap();
        core.store.set_setting("ffmpeg_path", &json!(own)).unwrap();
        core.exports.resume(id, &ai()).unwrap();
        assert_whole(&core.wait(id, Done), 30);
    }
}

#[test]
fn an_ffmpeg_that_cannot_do_it_is_passed_over() {
    // The one on the computer has no working encoder; ours has.
    let mut space = Space::new("no-encoder");
    let search = space.search.clone();
    let (archive, _) = to_get(&mut space);
    space.search = search;
    let count = Arc::new(AtomicUsize::new(0));
    let core = space.open_with(FromHere::new(&archive, &count), &[]);
    core.store.set_setting("ffmpeg_path", &json!(space.path().join("nowhere"))).unwrap();
    let id = space.start(&core, &ai(), space.scene(30));
    assert_whole(&core.wait(id, Done), 30);
    assert_eq!(count.load(Ordering::SeqCst), 1);
}

/// Another video gets ffmpeg from the internet, which can take many minutes. A game that waits meanwhile with full places
/// gives up in the end, and a video that was fine fails.
#[test]
fn no_game_is_held_while_another_video_downloads_ffmpeg() {
    // The one on the computer has to be tried, and cannot do it.
    let mut space = Space::new("no-encoder");
    let search = space.search.clone();
    let (archive, _) = to_get(&mut space);
    space.search = search;
    let count = Arc::new(AtomicUsize::new(0));
    let rest = Arc::new(AtomicBool::new(false));
    let fetch = Box::new(FromHere { rest: Arc::clone(&rest), ..*FromHere::new(&archive, &count) });
    let core = space.open_with(fetch, &[]);
    let first = space.start(&core, &ai(), space.scene(30));
    wait_for("the download", || count.load(Ordering::SeqCst) == 1);
    let second = space.start(&core, &ME, space.scene(30));
    let begun = |id| space.world.orders.lock().unwrap().iter().any(|order| order.2 == id);
    wait_for("the game of the second video", || begun(second));
    wait_for("both games are free again", || space.world.drawing.load(Ordering::SeqCst) == 0);
    assert_eq!((core.state(first), core.state(second)), (Running, Running), "nobody has to ask again");
    rest.store(true, Ordering::SeqCst);
    for id in [first, second] {
        assert_whole(&core.wait(id, Done), 30);
    }
    assert_eq!(count.load(Ordering::SeqCst), 1);
}

/// The first encoder hangs for a while. The game is not held for that, and the video is made all the same.
#[test]
fn no_game_is_held_by_a_slow_trial() {
    let mut space = Space::new("first-slow 1000");
    let was_slow = space.pretend_ffmpeg().with_file_name("was-slow");
    let core = space.open();
    let id = space.start(&core, &ME, space.scene(30));
    wait_for("the game is told to stop", || space.world.let_go.load(Ordering::SeqCst) == 1);
    assert!(!was_slow.exists(), "the trial was over before the game was free");
    assert_eq!(core.state(id), Running, "nobody has to ask again");
    assert_whole(&core.wait(id, Done), 30);
    let orders = space.world.orders.lock().unwrap().iter().map(|order| order.3).collect::<Vec<_>>();
    assert_eq!(orders, [0, 0]);
    // The next one knows it, and begins once.
    let next = space.start(&core, &ME, space.scene(30));
    assert_whole(&core.wait(next, Done), 30);
    assert_eq!(space.world.orders.lock().unwrap().len(), 3);
}

fn early_trials(space: &Space) -> Vec<String> {
    let news = space.news.lock().unwrap();
    news.log.iter().filter(|line| line.starts_with("ready for a video")).cloned().collect()
}

/// Somebody works on a scene, and the encoder is tried before they ask for the video.
#[test]
fn an_early_trial_is_the_only_one() {
    let mut space = Space::new("first-slow 1000");
    let was_slow = space.pretend_ffmpeg().with_file_name("was-slow");
    let core = space.open();
    let scene = space.scene(30);
    core.exports.get_ready(&space.settings(scene));
    assert!(was_slow.exists());
    core.exports.get_ready(&space.settings(scene));
    let id = space.start(&core, &ME, scene);
    assert_whole(&core.wait(id, Done), 30);
    assert_eq!(space.world.let_go.load(Ordering::SeqCst), 0, "the game had to wait");
    assert_eq!(in_bin(&space).len(), 0, "it leaves nothing behind");
    // What was logged comes in order, and the video was done after all trials.
    wait_for("the log", || space.news.lock().unwrap().log.iter().any(|line| line.contains(": done ")));
    assert_eq!(early_trials(&space).len(), 1, "once is enough");
}

/// The video is asked for while the trial goes on. It waits for that one and does not begin another.
#[test]
fn a_video_joins_an_early_trial() {
    let mut space = Space::new("first-slow 150");
    let core = space.open();
    let scene = space.scene(30);
    let settings = space.settings(scene);
    thread::scope(|scope| {
        scope.spawn(|| core.exports.get_ready(&settings));
        thread::sleep(Duration::from_millis(300));
        assert!(early_trials(&space).is_empty(), "too late to see anything");
        let id = space.start(&core, &ME, scene);
        assert_whole(&core.wait(id, Done), 30);
    });
    wait_for("the word of the early one", || early_trials(&space).len() == 1);
    // A trial has 8 pictures. If there had been two, the second one would have been quick, and the video done before the first.
    let log = space.news.lock().unwrap().log.clone();
    let at = |what: &str| log.iter().position(|line| line.contains(what));
    assert!(at("ready for a video") < at(": done "), "{log:?}");
}

/// What worked early may be broken when it counts.
#[test]
fn an_encoder_that_worked_early_is_not_trusted_blindly() {
    let mut space = Space::new("card-dies-after 10");
    let core = space.open();
    let scene = space.scene(30);
    core.exports.get_ready(&space.settings(scene));
    let id = space.start(&core, &ME, scene);
    assert_whole(&core.wait(id, Done), 30);
    // Without any that works the video says so, as if nothing had been tried.
    let mut space = Space::new("no-encoder");
    let core = space.open();
    let scene = space.scene(30);
    core.exports.get_ready(&space.settings(scene));
    let id = space.start(&core, &ME, scene);
    assert!(core.wait(id, Failed).error.is_some());
}

#[test]
fn the_core_does_not_wait_for_an_early_trial() {
    let mut space = Space::new("first-slow 3000");
    let core = space.open();
    let scene = space.scene(30);
    let settings = space.settings(scene);
    thread::scope(|scope| {
        scope.spawn(|| core.exports.get_ready(&settings));
        thread::sleep(Duration::from_millis(300));
        let begun = Instant::now();
        assert!(core.exports.stop(begun + Duration::from_secs(5)));
    });
    // The whole trial would take 24 seconds.
}

/// Someone does not want it any more, just when the game was let go.
#[test]
fn a_video_that_waits_for_its_trial_can_be_stopped() {
    for cancels in [false, true] {
        let mut space = Space::new("first-slow 1000");
        let core = space.open();
        let id = space.start(&core, &ME, space.scene(30));
        wait_for("the game is told to stop", || space.world.let_go.load(Ordering::SeqCst) == 1);
        if cancels { core.exports.cancel(id) } else { core.exports.pause(id) }.unwrap();
        core.wait_quiet();
        assert_eq!(core.state(id), if cancels { Cancelled } else { Paused });
        assert_eq!(space.world.orders.lock().unwrap().len(), 1);
        if !cancels {
            core.exports.resume(id, &ME).unwrap();
            assert_whole(&core.wait(id, Done), 30);
        }
    }
}

#[test]
fn a_download_can_be_stopped() {
    let mut space = Space::with_ffmpeg(None);
    let (archive, _) = to_get(&mut space);
    let count = Arc::new(AtomicUsize::new(0));
    let never = Arc::new(AtomicBool::new(false));
    let core = space.open_with(Box::new(FromHere { rest: never, ..*FromHere::new(&archive, &count) }), &[]);
    let id = space.start(&core, &ai(), space.scene(30));
    wait_for("the download", || count.load(Ordering::SeqCst) == 1);
    core.exports.pause(id).unwrap();
    core.wait_quiet();
    assert_eq!((core.state(id), in_bin(&space).len()), (Paused, 0));
    core.exports.resume(id, &ai()).unwrap();
    wait_for("the download", || count.load(Ordering::SeqCst) == 2);
    core.exports.cancel(id).unwrap();
    core.wait_quiet();
    assert_eq!((core.state(id), in_bin(&space).len()), (Cancelled, 0));
}

// The disk

#[test]
fn a_nearly_full_disk_stops_the_video_and_loses_nothing() {
    for format in ["mp4_h264", "png_sequence"] {
        let mut space = Space::new("");
        let core = space.open();
        space.world.hold(110);
        let scene = space.scene_with(4.0, json!({ "format": format }));
        let id = space.start(&core, &ai(), scene);
        // Nothing is written while the disk becomes full, so it is known what must be left.
        let there = given_out(format, 110);
        wait_for("the files", || space.written(id) == there);
        space.free.store(1 << 20, Ordering::SeqCst);
        space.world.go_on();
        let job = core.wait(id, Failed);
        assert_eq!(job.error.unwrap().error, ErrorCode::DiskFull);
        assert_eq!(job.frames_done, there);
        // Still full: it says so again and keeps what it has.
        let before = job.frames_done;
        core.exports.resume(id, &ai()).unwrap();
        assert_eq!(core.wait(id, Failed).error.unwrap().error, ErrorCode::DiskFull);
        assert_eq!(core.job(id).frames_done, before);
        space.free.store(u64::MAX, Ordering::SeqCst);
        core.exports.resume(id, &ai()).unwrap();
        assert_whole(&core.wait(id, Done), 240);
    }
}

#[test]
fn a_disk_too_full_for_the_finished_file_only_costs_the_last_step() {
    let mut space = Space::new("");
    let core = space.open();
    // Room for the parts, but not for the parts and the finished video.
    space.free.store((1 << 20) + 90_000, Ordering::SeqCst);
    let id = space.start(&core, &ai(), space.scene(110));
    let job = core.wait(id, Failed);
    assert_eq!((job.error.unwrap().error, job.frames_done), (ErrorCode::DiskFull, 110));
    space.free.store(u64::MAX, Ordering::SeqCst);
    core.exports.resume(id, &ai()).unwrap();
    assert_whole(&core.wait(id, Done), 110);
    assert_eq!(space.world.drawn.load(Ordering::SeqCst), 110);
}

/// A disk that is really full, and a system that does not say so before. On a Mac:
///
/// ```text
/// hdiutil create -size 40m -fs APFS -volname TeseractTest small.dmg && hdiutil attach small.dmg
/// TESERACT_SMALL_DISK=/Volumes/TeseractTest cargo test -p teseract-render --test trouble small -- --ignored
/// hdiutil detach /Volumes/TeseractTest
/// ```
#[test]
#[ignore = "needs a small disk"]
fn a_small_disk_that_is_really_full() {
    use std::io::Write;
    let disk = PathBuf::from(std::env::var("TESERACT_SMALL_DISK").unwrap());
    for format in ["mp4_h264", "png_sequence"] {
        let mut space = Space::new("");
        let core = space.open();
        core.store.set_setting("exports_dir", &json!(disk.join(format))).unwrap();
        space.world.hold(110);
        let id = space.start(&core, &ai(), space.scene_with(5.0, json!({ "format": format })));
        let folder = disk.join(format).join(".unfinished").join(id.to_string());
        wait_for("the files", || written_in(&folder) == given_out(format, 110));
        let filler = disk.join("filler");
        let mut file = fs::File::create(&filler).unwrap();
        for size in [1 << 20, 1 << 12, 1] {
            while file.write_all(&vec![7; size]).is_ok() {}
        }
        let _ = file.sync_all();
        space.world.go_on();
        let job = core.wait(id, Failed);
        assert_eq!(job.error.unwrap().error, ErrorCode::DiskFull, "{}", space.log());
        println!("{format}: {} frames kept", job.frames_done);
        assert!(job.frames_done >= 60);
        drop(file);
        fs::remove_file(&filler).unwrap();
        core.exports.resume(id, &ai()).unwrap();
        assert_whole(&core.wait(id, Done), 300);
        core.wait_quiet();
        drop(core);
        fs::remove_dir_all(disk.join(format)).unwrap();
    }
}

// The core

#[test]
fn a_core_that_closes_keeps_every_frame() {
    let mut space = Space::new("");
    space.world.slow.store(3, Ordering::SeqCst);
    let core = space.open();
    space.world.hold(150);
    let running = space.start(&core, &ai(), space.scene(200));
    let queued = space.start(&core, &ai(), space.scene(30));
    let paused = space.start(&core, &ai(), space.scene(40));
    let done = space.start(&core, &ME, space.scene(20));
    core.exports.pause(paused).unwrap();
    core.wait(done, Done);
    core.wait_frames(running, 77);
    let before = core.job(done);
    drop(core);

    let core = space.open();
    let job = core.job(running);
    assert_eq!((job.state, job.error.unwrap().error), (Failed, ErrorCode::ExportFailed));
    assert!((77..=150).contains(&job.frames_done), "{}", job.frames_done);
    assert_eq!(core.state(paused), Paused);
    assert_eq!(core.job(done), before);
    assert_whole(&core.wait(queued, Done), 30);
    core.exports.resume(running, &ai()).unwrap();
    core.exports.resume(paused, &ai()).unwrap();
    assert_whole(&core.wait(running, Done), 200);
    assert_whole(&core.wait(paused, Done), 40);
    assert_eq!(core.exports.jobs().len(), 4);
}

/// A job without a game waits, also if the core dies while the game starts.
#[test]
fn a_job_waits_until_its_game_is_there() {
    let mut space = Space::new("");
    space.world.starting.store(true, Ordering::SeqCst);
    let core = space.open();
    space.world.starting.store(true, Ordering::SeqCst);
    let ids = [(); 3].map(|()| space.start(&core, &ai(), space.scene(30)));
    wait_for("the start of the game", || !space.world.looks.lock().unwrap().is_empty());
    assert!(ids.iter().all(|id| core.state(*id) == Queued));
    let mut after = space.after_a_crash();
    // The place in the line of one that is stopped goes to the next.
    core.exports.pause(ids[0]).unwrap();
    core.exports.cancel(ids[1]).unwrap();
    space.world.starting.store(false, Ordering::SeqCst);
    assert_whole(&core.wait(ids[2], Done), 30);
    assert_eq!((core.state(ids[0]), core.state(ids[1])), (Paused, Cancelled));
    drop(core);
    let core = after.open();
    for id in ids {
        assert_whole(&core.wait(id, Done), 30);
    }
}

/// Only what surely reached the disk counts. That is all but what was made in about the last second.
#[test]
fn after_a_sudden_end_the_rest_can_be_made() {
    for (format, first, second) in [("mp4_h264", 130, 225), ("png_sequence", 130, 220), ("mp4_h265", 70, 230)]
    {
        let mut space = Space::new("");
        let core = space.open();
        space.world.hold(first);
        let id = space.start(&core, &ai(), space.scene_with(4.0, json!({ "format": format })));
        let first = given_out(format, first);
        wait_for("the first frames to be safe", || space.safe(id) == first);
        space.world.hold(second);
        wait_for("more files", || space.written(id) == given_out(format, second));
        // Now it depends on the time whether the later files are safe too, so there is also one where they are not.
        let ends = [space.after_a_crash(), space.after_a_crash()];
        ends[1].only_safe(id, first);
        drop(core);
        for mut after in ends {
            let safe = after.safe(id);
            assert!(safe >= first && after.written(id) == given_out(format, second), "{format}: {safe}");
            let core = after.open();
            let job = core.job(id);
            assert_eq!((job.state, job.frames_done), (Failed, safe), "{format}");
            core.exports.resume(id, &ai()).unwrap();
            assert_whole(&core.wait(id, Done), 240);
            assert_eq!(after.world.orders.lock().unwrap()[0].3, safe);
        }
    }
}

#[test]
fn a_scene_that_was_taken_back_stays_so_after_a_restart() {
    let mut space = Space::new("");
    space.world.workers.store(0, Ordering::SeqCst);
    let core = space.open();
    let (kept, freed) = (space.scene(30), space.scene(30));
    let ids = [kept, freed].map(|scene| space.start(&core, &ai(), scene));
    let since = Timestamp::now();
    core.exports.take_back(kept, since);
    core.exports.take_back(freed, since);
    drop(core);
    space.world.workers.store(1, Ordering::SeqCst);
    let core = space.open_with(Box::new(NoInternet), &[(kept, since)]);
    assert_whole(&core.wait(ids[1], Done), 30);
    assert_eq!((core.state(ids[0]), core.job(ids[0]).pause_reason), (Paused, Some(PauseReason::TakenOver)));
    assert_eq!(core.exports.resume(ids[0], &ai()).unwrap_err(), Error::TakenOver { since });
    core.exports.let_go(kept);
    assert_whole(&core.wait(ids[0], Done), 30);
}

#[test]
fn an_unfinished_video_moves_along_with_the_exports_folder() {
    let mut space = Space::new("");
    space.world.slow.store(3, Ordering::SeqCst);
    let core = space.open();
    space.world.hold(110);
    let id = space.start(&core, &ai(), space.scene(150));
    core.wait_frames(id, 70);
    let elsewhere = space.path().join("elsewhere");
    let move_it = || core.store.set_setting("exports_dir", &json!(elsewhere));
    assert!(move_it().is_err(), "not while it is being made");
    core.exports.pause(id).unwrap();
    core.wait_quiet();
    move_it().unwrap();
    space.world.go_on();
    core.exports.resume(id, &ai()).unwrap();
    let job = core.wait(id, Done);
    assert!(job.output_paths[0].starts_with(&elsewhere));
    assert_whole(&job, 150);
    assert_eq!(space.world.orders.lock().unwrap()[1].3 / 70, 1);
}

/// Two sets of exports become one. Files with the same names get numbers, and the jobs have to follow.
#[test]
fn jobs_find_their_files_after_two_folders_were_joined() {
    let mut other = Space::new("");
    let joined = other.path().join("joined");
    let core = other.open();
    core.store.move_part(Part::Exports, Some(&joined), |_, _| ()).unwrap();
    let theirs = other.start(&core, &ai(), other.scene(20));
    let theirs = core.wait(theirs, Done).output_paths[0].clone();
    other.world.hold(10);
    let unfinished = other.start(&core, &ai(), other.scene(20));
    core.exports.pause(unfinished).unwrap();
    core.wait_quiet();
    let before = fs::read(&theirs).unwrap();
    drop(core);

    let mut space = Space::new("");
    space.world.slow.store(3, Ordering::SeqCst);
    let core = space.open();
    let pictures = json!({"format": "png_sequence"});
    let done = space.start(&core, &ai(), space.scene(30));
    let deleted_early = space.start(&core, &ai(), space.scene(30));
    let sequence = space.start(&core, &ai(), space.scene_with(0.5, pictures.clone()));
    for id in [done, deleted_early, sequence] {
        core.wait(id, Done);
    }
    space.world.hold(110);
    let paused = [json!({}), pictures].map(|settings| {
        let id = space.start(&core, &ai(), space.scene_with(2.5, settings));
        core.wait_frames(id, 70);
        core.exports.pause(id).unwrap();
        core.wait_quiet();
        (id, core.job(id).frames_done)
    });
    let moved = core.store.move_part(Part::Exports, Some(&joined), |_, _| ()).unwrap();
    assert!(moved.left.is_empty() && !moved.renamed.is_empty(), "{moved:?}");
    // Before the jobs know: `shot.mp4` is not the file of this job any more, and it is not touched.
    let deleted = core.exports.delete(done).unwrap();
    assert_eq!(deleted, Deleted { item: None, kept: vec![theirs.clone()] });

    core.exports.files_renamed(&moved.renamed);
    assert_whole(&core.job(deleted_early), 30);
    assert_whole(&core.job(sequence), 30);
    for id in [deleted_early, sequence] {
        let paths = core.job(id).output_paths;
        let deleted = core.exports.delete(id).unwrap();
        assert!(deleted.item.is_some() && deleted.kept.is_empty());
        assert!(paths.iter().all(|path| !path.exists()));
    }
    // What was unfinished came along, and nothing of it is drawn again.
    space.world.go_on();
    for (id, frames) in paused {
        core.exports.resume(id, &ai()).unwrap();
        assert_whole(&core.wait(id, Done), 150);
        assert_eq!(space.world.orders.lock().unwrap().last().unwrap().3, frames);
    }
    assert!(fs::read(&theirs).unwrap() == before, "nothing of the others was touched");
    assert!(joined.join(".unfinished").join(unfinished.to_string()).exists());
}

// Everything at once

/// A small generator, so that a case can be run again by its number.
struct Dice(u64);

impl Dice {
    fn roll(&mut self, sides: u64) -> u64 {
        self.0 = self.0.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let mut value = self.0;
        value = (value ^ (value >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        value = (value ^ (value >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        (value ^ (value >> 31)) % sides
    }
}

fn anything_goes(seed: u64) {
    let mut dice = Dice(seed);
    let mut space = Space::new("");
    space.world.slow.store(1, Ordering::SeqCst);
    space.world.workers.store(1 + dice.roll(2) as usize, Ordering::SeqCst);
    let mut core = space.open();
    let formats = ["mp4_h264", "mp4_h265", "png_sequence"];
    let mut jobs = Vec::new();
    for _ in 0..3 {
        let frames = 20 + dice.roll(130);
        let format = formats[dice.roll(3) as usize];
        let scene = space.scene_with(frames as f64 / 60.0, json!({ "format": format }));
        let by = if dice.roll(4) == 0 { ME } else { ai() };
        jobs.push((space.start(&core, &by, scene), scene, frames));
    }
    let mut taken = Vec::new();
    for _ in 0..25 {
        thread::sleep(Duration::from_millis(dice.roll(40)));
        let (id, scene, frames) = jobs[dice.roll(3) as usize];
        let by = if dice.roll(2) == 0 { ME } else { ai() };
        let before = core.job(id);
        match dice.roll(11) {
            0 | 1 => drop(core.exports.pause(id)),
            2..=4 => {
                let result = core.exports.resume(id, &by);
                assert!(!(by == ai() && taken.contains(&scene)) || result.is_err());
            }
            5 => {
                core.exports.take_back(scene, Timestamp::now());
                taken.push(scene);
                let after = core.job(id);
                assert!(before.requested_by == ME || ![Queued, Running].contains(&after.state));
            }
            6 => {
                core.exports.let_go(scene);
                taken.retain(|other| *other != scene);
                assert_ne!(core.job(id).pause_reason, Some(PauseReason::TakenOver));
            }
            7 => {
                let at = dice.roll(frames);
                let faults = [
                    Fault::DiesAt(at),
                    Fault::DiesTwiceAt(at),
                    Fault::LosesCardAt(at),
                    Fault::FailsAt(at),
                    Fault::SkipsAt(at),
                    Fault::Refuses,
                ];
                *space.world.fault.lock().unwrap() = faults[dice.roll(6) as usize];
            }
            8 => space.plan(
                ["", "die-after 30", "no-cards", "large-join-fails", "card-dies-after 25", "no-aac"]
                    [dice.roll(6) as usize],
            ),
            9 if dice.roll(3) == 0 => drop(core.exports.cancel(id)),
            10 if dice.roll(2) == 0 => {
                let since = Timestamp::now();
                let still: Vec<_> = taken.iter().map(|scene| (*scene, since)).collect();
                if dice.roll(2) == 0 {
                    let after = space.after_a_crash();
                    let workers = space.world.workers.load(Ordering::SeqCst);
                    after.world.workers.store(workers, Ordering::SeqCst);
                    drop(core);
                    // The old ffmpeg has to stay where it is.
                    let old = std::mem::replace(&mut space, after);
                    fs::create_dir_all(space.pretend_ffmpeg().parent().unwrap()).unwrap();
                    fs::copy(old.pretend_ffmpeg(), space.pretend_ffmpeg()).unwrap();
                    space.search = vec![space.pretend_ffmpeg().parent().unwrap().to_path_buf()];
                } else {
                    drop(core);
                }
                core = space.open_with(Box::new(NoInternet), &still);
            }
            _ => {}
        }
        for (id, ..) in &jobs {
            let job = core.job(*id);
            assert!(job.state.fits_pause_reason(job.pause_reason), "{job:?}");
            assert!(job.frames_done <= job.frames_total);
            assert_eq!(job.error.is_some(), job.state == Failed, "{job:?}");
            assert_eq!(job.output_paths.is_empty(), job.state != Done);
        }
    }

    // Then everything is well again, and everything can be finished.
    space.plan("");
    for scene in taken {
        core.exports.let_go(scene);
    }
    for (id, _, frames) in jobs {
        let mut failed = 0;
        wait_for(&format!("the end of {:?}", core.job(id)), || {
            *space.world.fault.lock().unwrap() = Fault::None;
            let state = core.state(id);
            failed += u32::from(state == Failed);
            assert!(failed < 20, "{:?} never ends:\n{}", core.job(id), last_lines(&space.log()));
            match state {
                Paused | Failed => drop(core.exports.resume(id, &ai()).unwrap()),
                Done | Cancelled => return true,
                Queued | Running => {}
            }
            false
        });
        let job = core.job(id);
        if job.state == Done {
            assert_whole(&job, frames);
        }
    }
    core.wait_quiet();
    let left = space.leftovers();
    assert!(left.is_empty(), "{left:?}\n{}", space.log());
    let there = fs::read_dir(space.path().join("Teseract/exports")).unwrap().count();
    let made = core.exports.jobs().iter().map(|job| job.output_paths.len()).sum::<usize>();
    assert_eq!(there, made, "only finished videos are there");
}

fn last_lines(text: &str) -> String {
    let lines: Vec<_> = text.lines().collect();
    lines[lines.len().saturating_sub(25)..].join("\n")
}

fn many_cases(from: u64, count: u64) {
    let failed: Vec<_> = (from..from + count)
        .collect::<Vec<_>>()
        .chunks(8)
        .flat_map(|seeds| {
            let runs = seeds.iter().map(|&seed| (seed, thread::spawn(move || anything_goes(seed))));
            let runs: Vec<_> = runs.collect();
            runs.into_iter().filter_map(|(seed, run)| run.join().is_err().then_some(seed)).collect::<Vec<_>>()
        })
        .collect();
    assert!(failed.is_empty(), "these seeds failed: {failed:?}");
}

#[test]
fn whatever_happens_in_whatever_order() {
    many_cases(0, 24);
}

/// The same for longer. `TESERACT_SEED` begins elsewhere.
#[test]
#[ignore = "takes minutes"]
fn whatever_happens_many_times() {
    let from = std::env::var("TESERACT_SEED").ok().and_then(|seed| seed.parse().ok()).unwrap_or(1000);
    let count = std::env::var("TESERACT_CASES").ok().and_then(|count| count.parse().ok()).unwrap_or(400);
    many_cases(from, count);
}

#[test]
fn a_program_that_leaves_another_one_running_holds_up_nobody() {
    let folder = tempfile::tempdir().unwrap();
    let program = folder.path().join(format!("setup{}", std::env::consts::EXE_SUFFIX));
    fs::copy(env!("CARGO_BIN_EXE_teseract-pretend-ffmpeg"), &program).unwrap();
    assert!(teseract_render::check_ffmpeg(&program).is_ok());
    fs::write(folder.path().join("pretend.txt"), "leaves-one").unwrap();
    let begun = std::time::Instant::now();
    let error = teseract_render::check_ffmpeg(&program).unwrap_err();
    assert_eq!(error.code(), ErrorCode::InvalidArgument);
    // The other one runs for 20 seconds.
    assert!(begun.elapsed().as_secs() < 10, "{:?}", begun.elapsed());
    // Windows does not remove a program that runs.
    let _ = folder.keep();
}
