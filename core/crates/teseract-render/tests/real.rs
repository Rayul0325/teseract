//! With the real ffmpeg. Not run by default, because these need the internet or a graphics card. To run all:
//!
//! ```text
//! cargo test --release -p teseract-render --test real -- --ignored --nocapture --test-threads 2
//! ```
//!
//! The first one downloads the ffmpeg that Teseract would download, and the others use it. `TESERACT_FFMPEG` names a
//! folder with another one.
#![allow(clippy::unwrap_used, clippy::panic, clippy::print_stdout)]

mod common;

use std::fs;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::Mutex;
use std::sync::atomic::Ordering;
use std::thread;
use std::time::{Duration, Instant};

use common::*;
use serde_json::json;
use teseract_core::ExportState::*;
use teseract_core::*;
use teseract_render::{Build, Curl};

const WIDTH: u32 = 320;
const HEIGHT: u32 = 180;

/// Downloads ffmpeg the way the program does, by asking for a video on a computer that has none.
fn download() -> PathBuf {
    let mut space = Space::with_ffmpeg(None);
    space.build = Build::for_this_computer();
    let begun = Instant::now();
    let core = space.open_with(Box::new(Curl), &[]);
    let id = space.start(&core, &ai(), space.scene_with(0.5, json!({"width": WIDTH, "height": HEIGHT})));
    wait_for_long(&space, &core, id);
    let news = space.news.lock().unwrap();
    let total = space.build.as_ref().unwrap().size;
    assert_eq!(news.getting.last(), Some(&(total, total)));
    println!("downloaded and used after {:.1} s, {} news", begun.elapsed().as_secs_f64(), news.getting.len());
    let kept = Path::new(env!("CARGO_TARGET_TMPDIR")).join("ffmpeg");
    fs::create_dir_all(&kept).unwrap();
    let ours = fs::read_dir(space.path().join("Teseract/bin")).unwrap().next().unwrap().unwrap().path();
    fs::copy(ours, kept.join(format!("ffmpeg{}", std::env::consts::EXE_SUFFIX))).unwrap();
    kept
}

/// The folder with the ffmpeg for these tests.
fn ffmpeg() -> PathBuf {
    static GETTING: Mutex<()> = Mutex::new(());
    let _one = GETTING.lock().unwrap();
    if let Some(folder) = std::env::var_os("TESERACT_FFMPEG") {
        return folder.into();
    }
    let kept = Path::new(env!("CARGO_TARGET_TMPDIR")).join("ffmpeg");
    let there = kept.join(format!("ffmpeg{}", std::env::consts::EXE_SUFFIX)).exists();
    if there { kept } else { download() }
}

fn wait_for_long(space: &Space, core: &Core, id: JobId) -> ExportJob {
    let begun = Instant::now();
    loop {
        let job = core.job(id);
        match job.state {
            Done => return job,
            Failed | Cancelled => panic!("{job:?}\n{}", space.log()),
            _ => assert!(begun.elapsed() < Duration::from_secs(500), "{job:?}"),
        }
        thread::sleep(Duration::from_millis(20));
    }
}

/// Runs ffmpeg and returns what it wrote and what it said.
fn ask(arguments: &[&str], file: &Path) -> (Vec<u8>, String) {
    let program = ffmpeg().join("ffmpeg");
    let mut command = Command::new(program);
    command.args(["-hide_banner", "-nostats", "-i"]).arg(file).args(arguments).stdin(Stdio::null());
    let output = command.output().unwrap();
    (output.stdout, String::from_utf8_lossy(&output.stderr).into_owned())
}

/// Every frame of the video by its number, its time, its color, and the description of the file.
fn check_video(file: &Path, frames: u64, fps: f64, format: &str) {
    let (width, height) = (WIDTH as usize, HEIGHT as usize);
    let (raw, words) = ask(&["-map", "0:v", "-f", "rawvideo", "-pix_fmt", "yuv420p", "-"], file);
    let size = width * height * 3 / 2;
    assert_eq!(raw.len() % size, 0);
    let numbers: Vec<_> = raw.chunks(size).map(|frame| number_in(frame, width, height, 1)).collect();
    assert_eq!(numbers, (0..frames).collect::<Vec<_>>(), "{words}");
    let kind = if format == "mp4_h264" { "Video: h264 (High) (avc1" } else { "Video: hevc (Main) (hvc1" };
    assert!(words.contains(kind), "{words}");
    assert!(words.contains("yuv420p(tv, bt709"), "{words}");

    // Red on the left, blue on the right, below the number: the picture is upright and the colors are right.
    let last = &raw[raw.len() - size..];
    let at = |x: usize, y: usize| {
        let color = width * height + (y / 2) * (width / 2) + x / 2;
        [last[y * width + x], last[color], last[color + width * height / 4]].map(f64::from)
    };
    for (x, rgb) in [(width / 4, [200.0, 30.0, 30.0]), (width * 3 / 4, [30.0, 30.0, 200.0])] {
        let [red, green, blue] = rgb.map(|value| value / 255.0);
        let bright = 0.2126 * red + 0.7152 * green + 0.0722 * blue;
        let want = [
            16.0 + 219.0 * bright,
            128.0 + 224.0 * (blue - bright) / 1.8556,
            128.0 + 224.0 * (red - bright) / 1.5748,
        ];
        let got = at(x, height * 5 / 8);
        assert!(got.iter().zip(want).all(|(got, want)| (got - want).abs() < 4.0), "{got:?} {want:?}");
    }

    // Each frame begins exactly where the one before ends.
    let (list, _) = ask(&["-map", "0:v", "-c", "copy", "-f", "framecrc", "-"], file);
    let list = String::from_utf8(list).unwrap();
    let base = list.lines().find_map(|line| line.strip_prefix("#tb 0: 1/")).unwrap();
    let base: f64 = base.trim().parse().unwrap();
    let (mut times, mut order): (Vec<u64>, Vec<i64>) = Default::default();
    for line in list.lines().filter(|line| !line.starts_with('#')) {
        let field = |at: usize| line.split(',').nth(at).unwrap().trim().parse::<u64>().unwrap();
        times.push(field(2));
        order.push(line.split(',').nth(1).unwrap().trim().parse().unwrap());
        assert!((field(3) as f64 - base / fps).abs() < 1e-3, "{line}");
    }
    times.sort_unstable();
    for (frame, time) in times.iter().enumerate() {
        assert!((*time as f64 - frame as f64 * base / fps).abs() < 1e-3, "frame {frame} at {time}/{base}");
    }

    // The times for decoding are even too: programs take the frame rate from them.
    let steps: Vec<_> = order.windows(2).map(|pair| pair[1] - pair[0]).collect();
    assert!(steps.iter().all(|step| (*step as f64 - base / fps).abs() < 1e-3), "uneven at {base}: {order:?}");

    // The index is at the front.
    let bytes = fs::read(file).unwrap();
    let find = |name: &[u8]| bytes.windows(4).position(|four| four == name).unwrap();
    assert!(find(b"moov") < find(b"mdat"));
}

/// The decoded sound, and a check that it is as long as the video and nowhere shifted.
fn check_sound(file: &Path, frames: u64, fps: f64) -> Vec<u8> {
    let (raw, words) = ask(&["-map", "0:a", "-f", "f32le", "-"], file);
    assert!(words.contains("Audio: aac (LC) (mp4a / 0x6134706D), 48000 Hz, stereo"), "{words}");
    let samples = (frames as f64 * 48_000.0 / fps + 0.5).floor() as usize;
    let heard: Vec<_> = raw
        .as_chunks::<8>()
        .0
        .iter()
        .map(|both| f32::from_le_bytes([both[0], both[1], both[2], both[3]]))
        .collect();
    assert_eq!(heard.len(), samples, "samples");
    // Clicks and tones fit best when nothing is moved, in every quarter second.
    let step = 12_000;
    for from in (0..samples.saturating_sub(step + 16)).step_by(step).filter(|from| *from > 0) {
        let miss = |shift: i64| -> f64 {
            (from..from + step)
                .map(|at| f64::from(heard[(at as i64 + shift) as usize] - sample(at as u64)[0]).powi(2))
                .sum()
        };
        let best = (-8..=8).min_by(|a, b| miss(*a).total_cmp(&miss(*b))).unwrap();
        assert_eq!(best, 0, "shifted at sample {from}");
        assert!(miss(0) / (step as f64) < 1e-3, "noise at {from}: {}", miss(0) / step as f64);
    }
    raw
}

fn space(card: bool) -> Space {
    let mut space = Space::with_ffmpeg(Some(ffmpeg()));
    space.graphics_card = card;
    space
}

fn encoders(space: &Space) -> Vec<String> {
    let log = space.log();
    let found = log.lines().filter_map(|line| line.split("pictures with ").nth(1)?.split(',').next());
    found.map(str::to_owned).collect()
}

/// Ends every ffmpeg this program has started.
#[cfg(unix)]
fn kill_encoders() {
    Command::new("pkill").args(["-9", "-P", &std::process::id().to_string(), "ffmpeg"]).status().unwrap();
}

/// Ends every ffmpeg this program has started.
#[cfg(windows)]
#[allow(unsafe_code)]
fn kill_encoders() {
    use std::os::windows::io::{AsRawHandle, FromRawHandle, OwnedHandle};
    use windows_sys::Win32::System::Diagnostics::ToolHelp::{
        CreateToolhelp32Snapshot, PROCESSENTRY32W, Process32FirstW, Process32NextW, TH32CS_SNAPPROCESS,
    };
    // SAFETY: no pointers are passed, and the handle belongs to nobody else.
    let all = unsafe { OwnedHandle::from_raw_handle(CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0)) };
    let mut one = PROCESSENTRY32W { dwSize: size_of::<PROCESSENTRY32W>() as u32, ..Default::default() };
    // SAFETY: the open list, and an entry that says how large it is.
    let mut more = unsafe { Process32FirstW(all.as_raw_handle(), &raw mut one) };
    while more != 0 {
        let name = String::from_utf16_lossy(&one.szExeFile);
        if one.th32ParentProcessID == std::process::id() && name.starts_with("ffmpeg.exe\0") {
            Command::new("taskkill").args(["/F", "/PID", &one.th32ProcessID.to_string()]).status().unwrap();
        }
        // SAFETY: as above.
        more = unsafe { Process32NextW(all.as_raw_handle(), &raw mut one) };
    }
}

/// One go against many: paused, ended by a crash, and with an encoder that was killed.
fn compare(card: bool, format: &str, fps: f64, frames: u64) {
    let settings = json!({"format": format, "fps": fps, "width": WIDTH, "height": HEIGHT});
    let mut whole = space(card);
    let core = whole.open();
    let scene = whole.scene_with(frames as f64 / fps, settings.clone());
    let job = wait_for_long(&whole, &core, whole.start(&core, &ai(), scene));
    let in_one_go = &job.output_paths[0];
    let mut broken = space(card);
    broken.world.slow.store(4, Ordering::SeqCst);
    let core = broken.open();
    // Each end comes in the middle of drawing or, if it comes late, a little further on.
    let part = |part: f64| (frames as f64 * part) as u64 + 1;
    broken.world.hold(part(0.05));
    let id = broken.start(&core, &ai(), broken.scene_with(frames as f64 / fps, settings));
    let mut paused = 0;
    for at in [0.01, 0.2, 0.25, 0.45] {
        broken.world.hold(part(at + 0.04));
        core.wait_frames(id, part(at));
        core.exports.pause(id).unwrap();
        core.wait_quiet();
        paused = core.job(id).frames_done;
        core.exports.resume(id, &ai()).unwrap();
    }
    broken.world.hold(part(0.7));
    core.wait_frames(id, part(0.6));
    let mut after = broken.after_a_crash();
    drop(core);
    let core = after.open();
    assert_eq!(core.state(id), Failed);
    let kept = core.job(id).frames_done;
    assert!(kept >= paused && paused >= part(0.45), "{kept} of {paused}");
    core.exports.resume(id, &ai()).unwrap();
    let job = wait_for_long(&after, &core, id);
    let in_pieces = &job.output_paths[0];
    let size = |path: &Path| fs::metadata(path).unwrap().len();
    println!(
        "{format} at {fps} with {:?}: {} bytes in one go, {} in pieces, {kept} of {frames} kept after a crash",
        encoders(&after),
        size(in_one_go),
        size(in_pieces)
    );
    assert!(!after.log().contains("by another encoder"), "joined as it is");
    for file in [in_one_go, in_pieces] {
        check_video(file, frames, fps, format);
    }
    let sounds = [in_one_go, in_pieces].map(|file| check_sound(file, frames, fps));
    assert!(sounds[0] == sounds[1], "the sound is the same to the last bit");
    // To open it in other programs.
    if let Some(keep) = std::env::var_os("TESERACT_KEEP") {
        let name = format!("{format}-{}-{}.mp4", fps.round(), if card { "card" } else { "processor" });
        fs::copy(in_pieces, Path::new(&keep).join(name)).unwrap();
    }
}

#[test]
#[ignore = "needs the internet"]
fn a_the_download_works() {
    download();
}

#[test]
#[ignore = "needs ffmpeg"]
fn h264_by_the_processor() {
    compare(false, "mp4_h264", 60.0, 300);
    compare(false, "mp4_h264", 59.94, 200);
    compare(false, "mp4_h264", 24_000.0 / 1001.0, 100);
    compare(false, "mp4_h264", 7.0, 40);
}

#[test]
#[ignore = "needs ffmpeg"]
fn h265_by_the_processor() {
    compare(false, "mp4_h265", 60.0, 300);
    compare(false, "mp4_h265", 24_000.0 / 1001.0, 100);
    compare(false, "mp4_h265", 7.0, 40);
}

#[test]
#[ignore = "needs a graphics card"]
fn h264_by_the_card() {
    compare(true, "mp4_h264", 60.0, 300);
    compare(true, "mp4_h264", 24_000.0 / 1001.0, 100);
    compare(true, "mp4_h264", 7.0, 40);
}

#[test]
#[ignore = "needs a graphics card"]
fn h265_by_the_card() {
    compare(true, "mp4_h265", 60.0, 300);
    compare(true, "mp4_h265", 59.94, 200);
}

/// PNG loses nothing, so every pixel must be the same.
#[test]
#[ignore = "needs ffmpeg"]
fn pictures_are_exact() {
    let mut space = space(true);
    space.world.slow.store(4, Ordering::SeqCst);
    let core = space.open();
    let settings = json!({"format": "png_sequence", "width": WIDTH, "height": HEIGHT});
    let id = space.start(&core, &ai(), space.scene_with(2.0, settings));
    for frames in [20, 70] {
        space.world.hold(frames + 10);
        core.wait_frames(id, frames);
        core.exports.pause(id).unwrap();
        core.wait_quiet();
        core.exports.resume(id, &ai()).unwrap();
    }
    space.world.go_on();
    let job = wait_for_long(&space, &core, id);
    let folder = &job.output_paths[0];
    assert_eq!(fs::read_dir(folder).unwrap().count(), 120);
    for frame in 0..120 {
        let file = folder.join(format!("{frame:06}.png"));
        let (raw, _) = ask(&["-f", "rawvideo", "-pix_fmt", "rgb24", "-"], &file);
        let pixels = picture(frame, WIDTH as usize, HEIGHT as usize, false);
        let expected: Vec<u8> = pixels.as_chunks::<4>().0.iter().flat_map(|p| [p[0], p[1], p[2]]).collect();
        assert!(raw == expected, "picture {frame}");
    }
    let expected = |side: f32| (f64::from(side) * 32_768.0).round() as i16;
    let expected: Vec<_> = whole_sound(120).into_iter().map(|sample| sample.map(expected)).collect();
    assert!(read_wav(&job.output_paths[1]) == expected);
}

/// The encoder is killed. The next one goes on at once, nobody has to do anything, and the first part is encoded
/// once more to fit the rest.
#[test]
#[ignore = "needs a graphics card"]
fn a_killed_encoder_costs_no_frame() {
    let mut space = space(true);
    space.world.slow.store(6, Ordering::SeqCst);
    let core = space.open();
    let settings = json!({"width": WIDTH, "height": HEIGHT});
    space.world.hold(200);
    let id = space.start(&core, &ai(), space.scene_with(5.0, settings));
    core.wait_frames(id, 100);
    kill_encoders();
    space.world.go_on();
    let job = wait_for_long(&space, &core, id);
    core.wait_quiet();
    let used = encoders(&space);
    println!("killed once: {used:?}");
    assert!(used.len() == 2 && used[0] != used[1]);
    assert!(space.log().contains("by another encoder"));
    check_video(&job.output_paths[0], 300, 60.0, "mp4_h264");
    check_sound(&job.output_paths[0], 300, 60.0);
}

/// Sizes no encoder likes. Whatever comes out, it is a video or a clear answer.
#[test]
#[ignore = "needs ffmpeg"]
fn strange_sizes_end_with_a_video_or_a_clear_answer() {
    let mut space = space(true);
    let core = space.open();
    for (width, height, format) in [
        (2, 2, "mp4_h264"),
        (2, 2, "mp4_h265"),
        (2, 2, "png_sequence"),
        (130, 98, "mp4_h264"),
        (1000, 14, "mp4_h265"),
        (5000, 200, "mp4_h264"),
    ] {
        let scene = space.scene_with(0.3, json!({"width": width, "height": height, "format": format}));
        let id = space.start(&core, &ai(), scene);
        wait_for("the end", || matches!(core.state(id), Done | Failed));
        let job = core.job(id);
        println!("{width}x{height} {format}: {}, {:?}", job.state, job.error.as_ref().map(|e| &e.message));
        if job.state == Failed {
            assert_eq!(job.error.unwrap().error, ErrorCode::Unsupported);
        }
    }
}

/// How long the core works for each picture at 1080p60. With `--release --nocapture`.
#[test]
#[ignore = "a measurement"]
fn time_1080p60() {
    for (card, format) in
        [(true, "mp4_h264"), (true, "mp4_h265"), (false, "mp4_h264"), (true, "png_sequence")]
    {
        let mut space = space(card);
        space.world.repeat.store(true, Ordering::SeqCst);
        let core = space.open();
        let settings = json!({"format": format, "width": 1920, "height": 1080});
        // The first one also tries out the encoders.
        for seconds in [0.1, if format == "png_sequence" { 2.0 } else { 10.0 }] {
            let id = space.start(&core, &ai(), space.scene_with(seconds, settings.clone()));
            let begun = Instant::now();
            let job = wait_for_long(&space, &core, id);
            let time = begun.elapsed().as_secs_f64();
            core.wait_quiet();
            let bytes: u64 = job.output_paths.iter().map(|path| fs::metadata(path).unwrap().len()).sum();
            println!("{format}: {} pictures in {time:.2} s, {bytes} bytes", job.frames_total);
        }
        println!("{}", space.log());
    }
}
