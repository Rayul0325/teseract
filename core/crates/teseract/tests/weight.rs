//! How light the core is (spec 18). Takes a while and needs a quiet computer, so it runs only when asked for:
//! `cargo test --release -p teseract --test weight -- --ignored --nocapture`
#![allow(clippy::unwrap_used, clippy::expect_used, clippy::panic, clippy::print_stdout)]

mod common;

use std::thread;
use std::time::{Duration, Instant};

use common::{Mcp, Space, TESERACT};
use serde_json::json;

/// Memory in MB, and seconds of CPU time so far.
#[cfg(unix)]
fn weight(pid: u32) -> (f64, f64) {
    let out =
        std::process::Command::new("ps").args(["-o", "rss=,time=", "-p", &pid.to_string()]).output().unwrap();
    let text = String::from_utf8(out.stdout).unwrap();
    let (memory, time) = text.trim().split_once(' ').unwrap();
    let time = time.trim().split(':').fold(0.0, |all, part| all * 60.0 + part.parse::<f64>().unwrap());
    (memory.parse::<f64>().unwrap() * 1024.0 / 1e6, time)
}

/// Memory in MB, and seconds of CPU time so far.
#[cfg(windows)]
#[allow(unsafe_code)]
fn weight(pid: u32) -> (f64, f64) {
    use std::os::windows::io::{AsRawHandle, FromRawHandle, OwnedHandle};
    use windows_sys::Win32::Foundation::FILETIME;
    use windows_sys::Win32::System::ProcessStatus::{K32GetProcessMemoryInfo, PROCESS_MEMORY_COUNTERS};
    use windows_sys::Win32::System::Threading::{
        GetProcessTimes, OpenProcess, PROCESS_QUERY_LIMITED_INFORMATION,
    };
    // SAFETY: no pointers are passed.
    let process = unsafe { OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, 0, pid) };
    assert!(!process.is_null(), "the core is gone");
    // SAFETY: the handle is new and belongs to nobody else.
    let process = unsafe { OwnedHandle::from_raw_handle(process) };
    let mut memory = PROCESS_MEMORY_COUNTERS::default();
    let size = size_of::<PROCESS_MEMORY_COUNTERS>() as u32;
    // SAFETY: an open process, and room of the size that is named.
    assert_ne!(unsafe { K32GetProcessMemoryInfo(process.as_raw_handle(), &raw mut memory, size) }, 0);
    let mut times = [FILETIME::default(); 4];
    let [begun, ended, system, user] = &mut times;
    // SAFETY: an open process, and room for the four answers.
    let known = unsafe { GetProcessTimes(process.as_raw_handle(), begun, ended, system, user) };
    assert_ne!(known, 0);
    // In steps of 100 nanoseconds.
    let seconds =
        |time: FILETIME| (u64::from(time.dwHighDateTime) << 32 | u64::from(time.dwLowDateTime)) as f64 / 1e7;
    (memory.WorkingSetSize as f64 / 1e6, seconds(times[2]) + seconds(times[3]))
}

fn idle(space: &Space, what: &str) {
    thread::sleep(Duration::from_secs(3));
    let (_, before) = weight(space.pid());
    let begun = Instant::now();
    thread::sleep(Duration::from_secs(30));
    let (memory, after) = weight(space.pid());
    let share = (after - before) / begun.elapsed().as_secs_f64() * 100.0;
    println!("{what}: {memory:.1} MB, {share:.3} % CPU");
    assert!(memory < 50.0 && share < 1.0);
}

/// From nothing to the first answer.
fn start(space: &Space, what: &str) {
    let mut times: Vec<_> = (0..7)
        .map(|_| {
            if space.is_running() {
                space.kill();
            }
            let begun = Instant::now();
            assert!(space.cli(&["settings_get"]).status.success());
            begun.elapsed()
        })
        .collect();
    times.sort();
    let log = space.log();
    let ready = log.lines().rev().find(|line| line.contains("ready after")).unwrap();
    println!(
        "{what}: first answer after {:?} (middle of 7, worst {:?}); {}",
        times[3],
        times[6],
        &ready[25..]
    );
    assert!(times[3] < Duration::from_secs(1));
}

#[test]
#[ignore = "measures, and needs a quiet computer"]
fn it_is_light() {
    println!("program: {:.2} MB", std::fs::metadata(TESERACT).unwrap().len() as f64 / 1e6);
    let space = Space::new();
    start(&space, "an empty folder");
    idle(&space, "alone");
    let game = space.game();
    let recording = space.record(&game, "a", 60);
    let mut mcp = Mcp::modern(&space, "x");
    mcp.tool("status", json!({})).unwrap();
    let begun = Instant::now();
    for _ in 0..200 {
        mcp.tool("turn_status", json!({ "scene_id": "00000000-0000-4000-8000-000000000000" })).unwrap_err();
    }
    println!("one call over MCP: {:?}", begun.elapsed() / 200);
    let begun = Instant::now();
    assert!(space.cli(&["settings_get"]).status.success());
    println!("one command with a running core: {:?}", begun.elapsed());
    idle(&space, "with a game and an AI program");
    // A large library.
    let first = space.scene("x", &recording, 60.0);
    let track = space.ok("x", "track_add", json!({ "scene_id": first, "kind": "fov" }));
    let keyframes: Vec<_> =
        (0..200).map(|t| json!({ "track_id": track["track_id"], "t": t, "value": 70 })).collect();
    space.ok("x", "keyframes_set_bulk", json!({ "scene_id": first, "keyframes": keyframes }));
    for _ in 0..500 {
        space.ok("x", "scene_copy", json!({ "scene_id": first }));
    }
    drop((mcp, game));
    start(&space, "500 scenes with 200 keyframes each");
    idle(&space, "alone with 500 scenes");
}
