//! The other side in real Java. Runs when Java 25 is there (on `PATH` or in `TESERACT_JAVA`).
//! `TESERACT_LINK_DIR` names this crate's folder when the test program was copied to another computer.
#![allow(clippy::unwrap_used, clippy::panic, clippy::print_stdout, clippy::type_complexity)]

mod common;

use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::{Arc, Mutex};
use std::time::Instant;

use common::*;
use teseract_core::{Actor, ExportSettings, JobId, RecordingId};
use teseract_link::*;

fn folder() -> PathBuf {
    std::env::var_os("TESERACT_LINK_DIR").map_or_else(|| env!("CARGO_MANIFEST_DIR").into(), PathBuf::from)
}

fn java() -> Option<String> {
    let java = std::env::var("TESERACT_JAVA").unwrap_or_else(|_| "java".to_owned());
    let answer = Command::new(&java).arg("--version").output().ok()?;
    let text = String::from_utf8_lossy(&answer.stdout).into_owned();
    let version: u32 = text.split_whitespace().nth(1)?.split('.').next()?.parse().ok()?;
    (version >= 25).then_some(java)
}

/// Runs one part of `LinkCheck.java`. False if there is no Java 25 here.
fn check(part: &str, path: &Path) -> bool {
    let Some(java) = java() else {
        println!("SKIPPED: no Java 25 on this computer, {part} was not checked");
        return false;
    };
    let answer = Command::new(java)
        .args(["-Xmx1g", "-Dfile.encoding=UTF-8"])
        .arg(folder().join("java/LinkCheck.java"))
        .arg(part)
        .arg(path)
        .output()
        .unwrap();
    let (out, err) = (String::from_utf8_lossy(&answer.stdout), String::from_utf8_lossy(&answer.stderr));
    println!("{out}{err}");
    assert!(answer.status.success() && out.contains(&format!("ok {part}")), "java {part}: {out}{err}");
    true
}

/// Sends every body back.
fn echo() -> Arc<Core> {
    Core::answering(|game, message, body| {
        if let ToCore::ToolCall { id, args, .. } = message {
            assert_eq!(args["text"], "안녕");
            let reply = ToGame::Reply { id: *id, outcome: Outcome::Result(serde_json::Value::Null) };
            game.link().wait_below(8 << 20, LONG);
            let _ = game.send(&reply, body.to_vec());
        }
        if let ToCore::Goodbye { .. } = message {
            game.link().close();
        }
    })
}

#[test]
fn java_reads_and_writes_the_shared_examples() {
    check("examples", &folder().join("examples-shared"));
}

#[test]
fn java_reads_and_writes_at_the_same_time() {
    let data = tempfile::tempdir().unwrap();
    let _server = echo().start(data.path());
    check("talk", data.path());
}

#[test]
fn java_can_quit_right_after_a_recording() {
    let data = tempfile::tempdir().unwrap();
    let kept: Arc<Mutex<(Inbox, Vec<u64>)>> = Arc::default();
    let core = Core::answering({
        let kept = Arc::clone(&kept);
        move |game, message, body| {
            let ToCore::Recording { recording_id, seq, event } = message else { return };
            std::thread::sleep(std::time::Duration::from_micros(500));
            let mut kept = kept.lock().unwrap();
            let arrival = kept.0.arrived(game.id(), *recording_id, *seq, event.clone(), body.to_vec());
            assert!(matches!(arrival, Arrival::New(..)), "{arrival:?}");
            kept.1.push(*seq);
            let ack = kept.0.saved(*recording_id, seq + 1).unwrap();
            let _ = game.send(&ack.into(), Vec::new());
            // More than the system keeps for a game that does not read.
            let _ = game.send(&ToGame::LibraryChanged { what: Library::Recordings }, vec![0; 100_000]);
        }
    });
    let server = core.start(data.path());
    if check("leave", data.path()) {
        wait_for("both to go", || {
            let heard = core.heard.lock().unwrap();
            (heard.iter().filter(|heard| matches!(heard, Heard::Gone(_))).count() == 2).then_some(())
        });
        let twice: Vec<u64> = (0..=200).chain(0..=200).collect();
        assert_eq!(kept.lock().unwrap().1, twice);
    }
    drop(server);
}

/// Why the protocol names one way to open the pipe.
#[cfg(windows)]
#[test]
fn the_simple_way_to_open_a_pipe_hangs() {
    let data = tempfile::tempdir().unwrap();
    let _server = echo().start(data.path());
    check("simple", data.path());
}

/// Run with `--release --ignored --nocapture`.
#[test]
#[ignore = "a measurement"]
fn time_600_pictures_from_java() {
    let data = tempfile::tempdir().unwrap();
    let job: Arc<Mutex<Option<(FrameIntake, Vec<u8>, Option<Instant>)>>> = Arc::default();
    let core = Core::answering({
        let job = Arc::clone(&job);
        move |game, message, sound| {
            let ToCore::ExportFrame { job_id, generation, slot, frame, .. } = *message else { return };
            let mut job = job.lock().unwrap();
            let (intake, pixels, start) = job.as_mut().unwrap();
            start.get_or_insert_with(Instant::now);
            let free = intake.take((job_id, generation), slot, frame, sound, pixels).unwrap().unwrap();
            for at in (0..pixels.len()).step_by(4096) {
                let expected = (frame as u32).wrapping_mul(31).wrapping_add(at as u32).to_le_bytes();
                assert!(pixels[at..at + 4] == expected, "frame {frame} is mixed at {at}");
            }
            let _ = game.send(&free, Vec::new());
            if intake.is_complete() {
                let seconds = start.unwrap().elapsed().as_secs_f64();
                println!(
                    "600 pictures of 1920x1080 from Java to Rust: {seconds:.2} s, {:.0} a second",
                    600.0 / seconds
                );
            }
        }
    });
    let server = core.start(data.path());
    let ring = Ring::create(&data.path().join("link"), RingShape { width: 1920, height: 1080, slots: SLOTS })
        .unwrap();
    let order = ExportOrder {
        job_id: JobId::random(),
        recording_id: RecordingId::random(),
        settings: ExportSettings::default(),
        visible: std::collections::BTreeMap::new(),
        start: 0.0,
        first_frame: 0,
        frames_total: 600,
        ring: ring.info().clone(),
        sound: Some(SoundShape { rate: 48_000, channels: 2, format: SoundFormat::S16le }),
    };
    *job.lock().unwrap() = Some((FrameIntake::new(order.clone(), ring).unwrap(), Vec::new(), None));
    std::thread::scope(|scope| {
        scope.spawn(|| {
            if java().is_none() {
                return;
            }
            let game = wait_for("Java", || server.games().pop());
            game.send(&ToGame::ExportBegin { id: 1, by: Actor::Human, order }, Vec::new()).unwrap();
        });
        if check("frames", data.path()) {
            assert!(job.lock().unwrap().as_ref().unwrap().0.is_complete());
        }
    });
}
