//! Mac and Linux, without `unsafe`.
//!
//! These systems have no way to tie the life of a program to another one that works on both. So every game gets
//! two guards: tiny shells that sleep while they read from pipes only the core holds. However the core ends, the
//! system closes the pipes, the guards wake up and end the game with everything it started. The core ends a game the
//! same way, by closing the pipes.
//!
//! Why two:
//!
//! - One belongs to the group of the game. As long as it is there, the system gives the number of the group to nobody
//!   else, so the guards never hit a stranger, even if the game itself is long gone.
//! - On a Mac a program that is being started in the very moment its group is ended can slip through. So the other
//!   guard stays outside and ends the group again until nobody is left in it.
//!
//! The guards are plain shells and not parts of the Teseract program, so ending all programs with that name does
//! not end the guards too.

use std::fs;
use std::io::{self, PipeReader, PipeWriter, Write, pipe};
use std::os::unix::process::{CommandExt, ExitStatusExt};
use std::path::Path;
use std::process::{Child, Command, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Mutex, PoisonError};

use teseract_core::start;

use super::Start;
use crate::plan::Measured;

/// The guard outside. It is told the number of the group first. If the core ends before that, the game never starts.
const OUTSIDE: &str = r#"
trap '' HUP INT TERM
read -r group || exit 0
read -r _
tries=0
while kill -s KILL -- "-$group" && [ $tries -lt 100 ]; do
  tries=$((tries + 1))
  sleep 0.02 || sleep 1
done
"#;

/// The shell waits for the word of the core, starts the guard inside, and then becomes the game itself, so the game has
/// the process id the core knows.
///
/// - Descriptor 3 is the pipe. Only the guard keeps it.
/// - `$$` is the number of the group.
/// - The guard ignores the polite ways to be ended.
/// - `nice`: the user's own game and other programs go first.
const GAME: &str = r#"
read -r _ || exit 1
exec 3<&0 </dev/null
(
  trap '' HUP INT TERM
  exec >/dev/null 2>&1
  read -r _ <&3
  kill -s KILL -- "-$$"
) &
exec 3<&-
command -v nice >/dev/null && exec nice -n 10 "$@"
exec "$@"
"#;

/// A running game.
pub(crate) struct Process {
    /// Closing them ends the game.
    leashes: Mutex<Vec<PipeWriter>>,
    /// The guard outside, and the game.
    children: Mutex<Option<(Child, Child)>>,
    group: u32,
    ended: AtomicBool,
}

impl Process {
    /// Starts it, and gives what it prints.
    pub(crate) fn start(start: &Start<'_>) -> io::Result<(Self, PipeReader)> {
        Self::start_with("/bin/sh", start)
    }

    fn start_with(shell: &str, start: &Start<'_>) -> io::Result<(Self, PipeReader)> {
        // Two games with each other's pipes would keep each other alive when the core is gone.
        let turn = start::turn();
        let (hold, mut outside) = pipe()?;
        let mut guard = turn.spawn(
            Command::new(shell)
                .args(["-c", OUTSIDE, "teseract-guard"])
                .stdin(hold)
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .process_group(0),
        )?;
        let (output, print) = pipe()?;
        let (hold, mut inside) = pipe()?;
        let mut command = Command::new(shell);
        command
            .args(["-c", GAME, "teseract-worker"])
            .arg(start.program)
            .arg(start.argument)
            .current_dir(start.folder)
            .stdin(hold)
            .stdout(print.try_clone()?)
            .stderr(print)
            // A group of its own: Ctrl+C in the terminal of the core is not for the game.
            .process_group(0);
        for name in &start.unset {
            command.env_remove(name);
        }
        let game = match turn.spawn(&mut command) {
            Ok(game) => game,
            Err(error) => {
                drop(outside);
                let _ = guard.wait();
                return Err(error);
            }
        };
        drop(turn);
        let group = game.id();
        // First the guard, then the game. If one of them cannot be told, everything ends below.
        let told = writeln!(outside, "{group}").and_then(|()| writeln!(inside, "go"));
        let process = Self {
            leashes: Mutex::new(vec![inside, outside]),
            children: Mutex::new(Some((guard, game))),
            group,
            ended: AtomicBool::new(false),
        };
        if let Err(error) = told {
            process.kill();
            process.wait();
            return Err(error);
        }
        Ok((process, output))
    }

    /// Ends it at once, with everything it started.
    pub(crate) fn kill(&self) {
        let leashes = std::mem::take(&mut *self.leashes.lock().unwrap_or_else(PoisonError::into_inner));
        if leashes.is_empty() {
            return;
        }
        drop(leashes);
        if !self.ended.load(Ordering::SeqCst) {
            // In case somebody ended the guards.
            let group = format!("-{}", self.group);
            let _ = start::output(Command::new("/bin/kill").args(["-KILL", "--", &group]));
        }
    }

    /// Waits until it has ended with everything it started, and gives its exit code. Only one thread may call it,
    /// once.
    pub(crate) fn wait(&self) -> Option<i32> {
        let children = self.children.lock().unwrap_or_else(PoisonError::into_inner).take();
        let (mut guard, mut game) = children?;
        let status = game.wait().ok();
        self.ended.store(true, Ordering::SeqCst);
        self.kill();
        // It ends when nobody is left.
        let _ = guard.wait();
        status.and_then(|status| status.code().or_else(|| status.signal().map(|signal| 128 + signal)))
    }
}

/// Whether a program with this exit code broke by itself. Not if it ended in peace, and not if somebody ended it: the user,
/// the system for want of memory, or the core. Java passes on the polite signals as exit codes.
pub(crate) const fn is_crash(code: i32) -> bool {
    const HANG_UP: i32 = 128 + 1;
    const INTERRUPT: i32 = 128 + 2;
    const QUIT: i32 = 128 + 3;
    const KILL: i32 = 128 + 9;
    const TERMINATE: i32 = 128 + 15;
    !matches!(code, 0 | HANG_UP | INTERRUPT | QUIT | KILL | TERMINATE)
}

/// Java on a Mac always reads UTF-8. On Linux it reads what the user's game read, as the settings are the same.
pub(crate) fn encode(text: &str) -> io::Result<Vec<u8>> {
    Ok(text.as_bytes().to_vec())
}

/// Memory a new program can have without pushing others to the disk.
pub(crate) fn memory() -> Option<Measured> {
    if cfg!(target_os = "macos") {
        // The second number is what Activity Monitor shows as memory pressure, from 0 to 100 percent free.
        let mut ask = Command::new("/usr/sbin/sysctl");
        let answer = start::output(ask.args(["-n", "hw.memsize", "kern.memorystatus_level"])).ok()?;
        let text = String::from_utf8(answer.stdout).ok()?;
        let mut numbers = text.split_whitespace().map(str::parse::<u64>);
        let (all, percent) = (numbers.next()?.ok()?, numbers.next()?.ok()?);
        return Some(Measured { free: all / 100 * percent.min(100), all });
    }
    let text = fs::read_to_string(Path::new("/proc/meminfo")).ok()?;
    let read = |name| {
        let line = text.lines().find_map(|line| line.strip_prefix(name))?;
        Some(line.trim().trim_end_matches("kB").trim().parse::<u64>().ok()? << 10)
    };
    Some(Measured { free: read("MemAvailable:")?, all: read("MemTotal:")? })
}

#[cfg(test)]
mod tests {
    use std::collections::VecDeque;
    use std::io::Read;
    use std::sync::atomic::AtomicU32;
    use std::time::{Duration, Instant};

    use super::*;

    /// Linux has other shells behind `/bin/sh` than the Mac.
    #[test]
    fn every_shell_guards_the_game() {
        let folder = tempfile::tempdir().unwrap();
        let script = "echo game $$; echo nice $(ps -o nice= -p $$); sleep 1000 & sleep 1000";
        fs::write(folder.path().join("script"), script).unwrap();
        let mut shells = 0;
        for shell in ["/bin/sh", "/bin/dash", "/bin/bash", "/bin/zsh", "/bin/ksh"] {
            if !Path::new(shell).exists() {
                continue;
            }
            shells += 1;
            let start = Start {
                program: Path::new("/bin/sh"),
                argument: "script",
                folder: folder.path(),
                unset: Vec::new(),
            };
            let (process, mut output) = Process::start_with(shell, &start).unwrap();
            let mut said = String::new();
            // A shell may say something of its own first: zsh does if it cannot lower the priority of its guard any further.
            let answer = |said: &str, to: &str| {
                let whole = said.rfind('\n').map_or("", |end| &said[..end]);
                whole.lines().find_map(|line| line.strip_prefix(to)).map(|answer| answer.trim().to_owned())
            };
            while answer(&said, "nice ").is_none() {
                let mut byte = [0];
                assert_eq!(output.read(&mut byte).unwrap(), 1, "{shell}: {said}");
                said.push(byte[0] as char);
            }
            // The game is the program the core knows, and lets others go first.
            assert_eq!(answer(&said, "game "), Some(process.group.to_string()), "{shell}: {said}");
            assert!(answer(&said, "nice ").unwrap().parse::<i32>().unwrap() >= 10, "{shell}: {said}");
            // Only the pipes are closed here, as if the core were gone.
            process.leashes.lock().unwrap().clear();
            assert_eq!(process.wait(), Some(137), "{shell}");
            // The output ends only when the last program that could print is gone.
            assert_eq!(output.read(&mut [0]).unwrap(), 0, "{shell}");
        }
        assert!(shells >= 2);
    }

    /// Programs that start others all the time are the hardest to end completely.
    #[test]
    fn nobody_slips_through() {
        let folder = tempfile::tempdir().unwrap();
        fs::write(folder.path().join("script"), "while :; do sleep 1000 & sleep 0.01; done").unwrap();
        for round in 0..40_u64 {
            let start = Start {
                program: Path::new("/bin/sh"),
                argument: "script",
                folder: folder.path(),
                unset: Vec::new(),
            };
            let (process, mut output) = Process::start(&start).unwrap();
            std::thread::sleep(std::time::Duration::from_millis(round * 3 % 50));
            process.leashes.lock().unwrap().clear();
            process.wait();
            let mut rest = Vec::new();
            output.read_to_end(&mut rest).unwrap();
        }
    }

    /// Two games that each hold the end of the other's pipe would both outlive the core.
    #[test]
    fn a_program_that_starts_gets_no_pipe_of_another() {
        // Alone in a program of its own: other tests start programs without waiting for their turn.
        const ALONE: &str = "TESERACT_TEST_ALONE";
        if std::env::var_os(ALONE).is_none() {
            let test = "sys::unix::tests::a_program_that_starts_gets_no_pipe_of_another";
            let mut alone = Command::new(std::env::current_exe().unwrap());
            assert!(alone.args([test, "--exact"]).env(ALONE, "1").status().unwrap().success());
            return;
        }
        let folder = tempfile::tempdir().unwrap();
        fs::write(folder.path().join("script"), "sleep 0.6").unwrap();
        let until = Instant::now() + Duration::from_secs(5);
        let passed_on = AtomicU32::new(0);
        std::thread::scope(|scope| {
            for _ in 0..4 {
                scope.spawn(|| {
                    let mut running = VecDeque::new();
                    while Instant::now() < until {
                        let start = Start {
                            program: Path::new("/bin/sh"),
                            argument: "script",
                            folder: folder.path(),
                            unset: Vec::new(),
                        };
                        running.push_back(Process::start(&start).unwrap().0);
                        // Few at once: all tests together may open only 256 files on a Mac.
                        if running.len() > 3 {
                            running.pop_front().unwrap().wait();
                        }
                    }
                    for process in &running {
                        process.wait();
                    }
                });
                for _ in 0..2 {
                    scope.spawn(|| {
                        while Instant::now() < until {
                            let (mut from, to) = one_pipe();
                            drop(to);
                            // It ends at once, unless a program that just started has the other end too.
                            let closed = Instant::now();
                            assert_eq!(from.read(&mut [0]).unwrap(), 0);
                            if closed.elapsed() > Duration::from_millis(300) {
                                passed_on.fetch_add(1, Ordering::SeqCst);
                            }
                        }
                    });
                }
            }
        });
        assert_eq!(passed_on.load(Ordering::SeqCst), 0);
    }

    /// Made as `start` makes its own.
    fn one_pipe() -> (PipeReader, PipeWriter) {
        let _turn = start::turn();
        pipe().unwrap()
    }
}
