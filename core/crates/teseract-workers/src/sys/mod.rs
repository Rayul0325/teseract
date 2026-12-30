//! What each system does in its own way: a program that never outlives the core, free memory, and the letters
//! Java understands.

use std::ffi::OsString;
use std::path::Path;

#[cfg(unix)]
mod unix;
#[cfg(unix)]
use unix as system;
#[cfg(unix)]
pub(crate) use unix::{Process, encode, memory};

#[cfg(windows)]
mod windows;
#[cfg(windows)]
use windows as system;
#[cfg(windows)]
pub(crate) use windows::{Process, encode, memory};

/// Whether a program with this exit code broke by itself. Not if it ended in peace, not if somebody ended it, and not if the mod
/// gave up: with 4 to 7 it says that the folder is a wrong one, that the game hung while it closed, that no core answered, and
/// that its background threads did not end. See section 11 of the protocol.
pub(crate) fn is_crash(code: i32) -> bool {
    !(4..=7).contains(&code) && system::is_crash(code)
}

/// A program to start.
pub(crate) struct Start<'a> {
    pub(crate) program: &'a Path,
    /// Its only argument, in plain ASCII without quotes.
    pub(crate) argument: &'a str,
    /// Where it runs.
    pub(crate) folder: &'a Path,
    /// Variables of the core it does not get.
    pub(crate) unset: Vec<OsString>,
}

#[cfg(test)]
mod tests {
    use std::fs::{self, File};
    use std::io::{Read, Write};
    use std::path::Path;
    use std::process::{Command, Stdio};
    use std::sync::Mutex;
    use std::thread;
    use std::time::{Duration, Instant};

    use super::{Process, Start};
    use crate::plan::Measured;

    const ROLE: &str = "TESERACT_TEST_SYS_ROLE";

    #[test]
    fn a_game_that_gives_up_has_not_crashed() {
        assert!((4..=7).all(|code| !super::is_crash(code)) && !super::is_crash(0));
        // Such as what an error in a graphics driver leaves.
        let broke = if cfg!(windows) { 0xC000_0005_u32.cast_signed() } else { 128 + 11 };
        assert!(super::is_crash(broke) && super::is_crash(3) && super::is_crash(8));
    }

    #[test]
    fn the_measured_memory_makes_sense() {
        let Measured { free, all } = super::memory().unwrap();
        assert!((64 << 20..=all).contains(&free) && all < 1 << 46, "{free} of {all}");
    }

    /// Not a test of its own: what the core below starts. It holds a file locked as long as it lives, and starts one
    /// more like itself.
    #[test]
    fn part_that_stays() {
        let role = std::env::var(ROLE).unwrap_or_default();
        if !["core", "child"].contains(&role.as_str()) {
            return;
        }
        let file = File::create(format!("alive-{}", teseract_core::Uuid::new_v4())).unwrap();
        file.lock().unwrap();
        // Kept until the end, as nobody waits for it.
        let _child = (role == "core").then(|| {
            Command::new(std::env::current_exe().unwrap())
                .arg("sys::tests::part_that_stays")
                .env(ROLE, "child")
                .stdin(Stdio::null())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .spawn()
                .unwrap()
        });
        // Nobody ends the ones that got away, so they end some day.
        thread::sleep(Duration::from_secs(900));
    }

    /// Not a test of its own: a core that starts programs from several threads, and says so after each.
    #[test]
    fn part_of_a_core() {
        if std::env::var(ROLE).as_deref() != Ok("core") {
            return;
        }
        let program = std::env::current_exe().unwrap();
        let all = Mutex::new(Vec::new());
        thread::scope(|scope| {
            for _ in 0..4 {
                scope.spawn(|| {
                    for _ in 0..4 {
                        let start = Start {
                            program: &program,
                            argument: "sys::tests::part_that_stays",
                            folder: Path::new("."),
                            unset: Vec::new(),
                        };
                        let started = Process::start(&start).unwrap();
                        all.lock().unwrap().push(started);
                        std::io::stdout().write_all(b"#").unwrap();
                        std::io::stdout().flush().unwrap();
                    }
                });
            }
        });
        thread::sleep(Duration::from_secs(900));
    }

    fn alive(folder: &Path) -> usize {
        let locked = |path: &Path| File::open(path).is_ok_and(|file| file.try_lock().is_err());
        fs::read_dir(folder).unwrap().filter(|entry| locked(&entry.as_ref().unwrap().path())).count()
    }

    /// The core dies while other threads of it are in the middle of a start.
    #[test]
    fn no_program_gets_away_from_a_core_that_is_killed_while_it_starts_some() {
        let rounds = std::env::var("TESERACT_TEST_ROUNDS").ok().and_then(|n| n.parse().ok()).unwrap_or(16);
        let folder = tempfile::tempdir().unwrap();
        let mut slowest = Duration::ZERO;
        let mut met = 0;
        for round in 0..rounds {
            let place = folder.path().join(round.to_string());
            fs::create_dir(&place).unwrap();
            let mut core = Command::new(std::env::current_exe().unwrap())
                .args(["sys::tests::part_of_a_core", "--exact", "--nocapture"])
                .env(ROLE, "core")
                .current_dir(&place)
                .stdout(Stdio::piped())
                .spawn()
                .unwrap();
            let mut out = core.stdout.take().unwrap();
            for _ in 0..round % 13 {
                let mut byte = [0];
                while byte != *b"#" {
                    assert_eq!(out.read(&mut byte).unwrap(), 1, "the core ended by itself");
                }
            }
            // Not always in the middle of a start: the programs need a moment to start one of their own.
            thread::sleep(Duration::from_millis([0, 0, 0, 30, 90][round % 5]));
            core.kill().unwrap();
            core.wait().unwrap();
            let began = Instant::now();
            met += alive(&place);
            while alive(&place) > 0 {
                let left = alive(&place);
                // One that got away sleeps for a quarter of an hour. One that is ending may need long on a busy computer.
                assert!(began.elapsed() < Duration::from_secs(120), "round {round}: {left} got away");
                thread::sleep(Duration::from_millis(5));
            }
            slowest = slowest.max(began.elapsed());
        }
        thread::sleep(Duration::from_millis(500));
        let later: usize = (0..rounds).map(|round| alive(&folder.path().join(round.to_string()))).sum();
        assert_eq!(later, 0, "got away and came up later");
        println!("{rounds} cores killed, {met} programs still ran just after, the slowest took {slowest:?}");
    }
}
