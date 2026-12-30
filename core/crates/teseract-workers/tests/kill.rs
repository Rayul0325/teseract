//! Kills a core at many moments and looks for background games that are left.
#![allow(clippy::unwrap_used, clippy::panic, clippy::print_stdout)]

mod common;

use std::io::Read;
use std::process::{Child, Command, Stdio};
use std::thread;
use std::time::{Duration, Instant};

use common::*;
use serde_json::json;
use teseract_core::RecordingId;
use teseract_workers::*;

const DATA: &str = "TESERACT_TEST_DATA";
const GAME_FOLDER: &str = "TESERACT_TEST_GAME";

/// Not a test of its own: the core that is killed. It keeps two games busy.
#[test]
#[ignore = "started by the other tests of this file"]
fn child() {
    let (Some(data), Some(game)) = (std::env::var_os(DATA), std::env::var_os(GAME_FOLDER)) else { return };
    let core = Core::start(data.as_ref(), WorkerLimits { most: 2, ..patient() });
    assert!(core.workers.check("26.4.1").is_ok(), "no profile in {}", game.display());
    println!("ready");
    thread::scope(|scope| {
        for who in ["a", "b"] {
            let core = &core;
            scope.spawn(move || {
                loop {
                    core.preview(who, RecordingId::random()).unwrap();
                }
            });
        }
    });
}

/// Nobody waits for these games, so a busy computer may take its time.
fn patient() -> WorkerLimits {
    let long = Duration::from_secs(120);
    WorkerLimits { start_silence: long, work_silence: long, preview_wait: long, ..limits() }
}

fn start_core(user: &User) -> Child {
    let mut child = Command::new(std::env::current_exe().unwrap())
        .args(["child", "--exact", "--ignored", "--nocapture"])
        .env(DATA, user.data())
        .env(GAME_FOLDER, &user.game)
        .stdout(Stdio::piped())
        .spawn()
        .unwrap();
    let mut said = String::new();
    let out = child.stdout.as_mut().unwrap();
    while !said.contains("ready") {
        let mut byte = [0];
        assert_eq!(out.read(&mut byte).unwrap(), 1, "the core did not start: {said}");
        said.push(byte[0] as char);
    }
    child
}

/// Until nothing runs any more, however long the system takes to end it: programs of low priority wait for seconds on a
/// computer that is busy with others, 14 were measured. One that got away never ends, so it is still found.
fn wait_until_gone(user: &User) {
    let until = Instant::now() + Duration::from_secs(120);
    let mut quiet = 0;
    while quiet < 5 {
        quiet = if user.running() == 0 { quiet + 1 } else { 0 };
        assert!(Instant::now() < until, "{} programs are left", user.running());
        thread::sleep(Duration::from_millis(30));
    }
}

#[test]
fn no_game_is_left_when_the_core_is_killed() {
    // The worst games: they ignore everything and have started programs of their own.
    let user = User::new(json!({"do": ["never closes with child"], "start_ms": 40, "draw_ms": 10}));
    Core::with(&user, limits()).stop();
    // Killed so many milliseconds after so many games have begun. Counted from there and not from the start of the
    // core, so a slow computer comes to the same moments.
    let moments = [
        (0, 0),
        (0, 10),
        (0, 20),
        (0, 30),
        (1, 0),
        (1, 5),
        (1, 10),
        (1, 20),
        (1, 40),
        (2, 0),
        (2, 20),
        (2, 50),
        (2, 100),
        (2, 250),
        (2, 800),
    ];
    for (games, after) in moments {
        let before = user.starts();
        let mut core = start_core(&user);
        let until = Instant::now() + Duration::from_secs(120);
        while user.starts() < before + games {
            assert!(Instant::now() < until, "only {} of {games} games began", user.starts() - before);
            thread::sleep(Duration::from_millis(1));
        }
        thread::sleep(Duration::from_millis(after));
        core.kill().unwrap();
        core.wait().unwrap();
        wait_until_gone(&user);
        println!("killed {after} ms after {games} games began: {} began", user.starts() - before);
    }
    // The next core works in the same folders.
    let core = Core::start(&user.data(), patient());
    core.preview("a", RecordingId::random()).unwrap();
    core.stop();
    wait_until_gone(&user);
}

#[cfg(unix)]
#[test]
fn a_polite_end_of_the_whole_group_does_not_spare_the_games() {
    use std::os::unix::process::CommandExt;
    let user = User::new(json!({"do": ["never closes with child"]}));
    Core::with(&user, limits()).stop();
    // As if a terminal with the core in it were closed.
    let mut core = Command::new(std::env::current_exe().unwrap())
        .args(["child", "--exact", "--ignored", "--nocapture"])
        .env(DATA, user.data())
        .env(GAME_FOLDER, &user.game)
        .stdout(Stdio::null())
        .process_group(0)
        .spawn()
        .unwrap();
    wait_for("the games", || (user.running() == 4).then_some(()));
    let group = format!("-{}", core.id());
    assert!(Command::new("/bin/kill").args(["-HUP", "--", &group]).status().unwrap().success());
    core.wait().unwrap();
    wait_until_gone(&user);
}
