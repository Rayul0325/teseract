//! Programs are started one at a time, and nowhere else.
#![allow(clippy::unwrap_used, clippy::panic)]

use std::fs;
use std::path::{Path, PathBuf};

fn sources(folder: &Path, found: &mut Vec<PathBuf>) {
    for entry in fs::read_dir(folder).unwrap() {
        let path = entry.unwrap().path();
        if path.is_dir() {
            sources(&path, found);
        } else if path.extension().is_some_and(|end| end == "rs") {
            found.push(path);
        }
    }
}

/// The part of a file that is shipped comes before its tests.
#[test]
fn every_program_is_started_in_one_place() {
    let crates = Path::new(env!("CARGO_MANIFEST_DIR")).join("..");
    let mut files = Vec::new();
    for entry in fs::read_dir(crates).unwrap() {
        let source = entry.unwrap().path().join("src");
        if source.is_dir() {
            sources(&source, &mut files);
        }
    }
    let mut elsewhere = Vec::new();
    for file in &files {
        let text = fs::read_to_string(file).unwrap();
        let shipped = text.split("#[cfg(test)]\nmod ").next().unwrap();
        for (n, line) in shipped.lines().enumerate() {
            let starts = [".spawn()", ".output()", ".status()"].iter().any(|call| line.contains(call));
            if starts && !line.trim_start().starts_with("//") && !file.ends_with("teseract-core/src/start.rs")
            {
                elsewhere.push(format!("{}:{}: {}", file.display(), n + 1, line.trim()));
            }
        }
    }
    assert!(files.len() > 50, "looked in the wrong place");
    assert!(elsewhere.is_empty(), "use teseract_core::start:\n{}", elsewhere.join("\n"));
}

/// A program that starts while a pipe is made for another one must not get it.
#[cfg(unix)]
#[test]
fn a_program_that_starts_gets_no_pipe_of_another() {
    use std::io::{Read, pipe};
    use std::process::{Command, Stdio};
    use std::sync::atomic::{AtomicU32, Ordering};
    use std::time::{Duration, Instant};

    use teseract_core::start;

    let until = Instant::now() + Duration::from_secs(4);
    let passed_on = AtomicU32::new(0);
    std::thread::scope(|scope| {
        for _ in 0..4 {
            scope.spawn(|| {
                // Few at once: a Mac lets a program have only 256 files open.
                while Instant::now() < until {
                    let mut some: Vec<_> = (0..4)
                        .map(|_| {
                            let mut command = Command::new("/bin/sleep");
                            start::spawn(command.arg("0.6").stdin(Stdio::piped())).unwrap()
                        })
                        .collect();
                    for child in &mut some {
                        child.wait().unwrap();
                    }
                }
            });
            scope.spawn(|| {
                while Instant::now() < until {
                    let printed = start::output(Command::new("/bin/echo").arg("here")).unwrap();
                    assert_eq!(printed.stdout, b"here\n");
                }
            });
            for _ in 0..2 {
                scope.spawn(|| {
                    while Instant::now() < until {
                        let turn = start::turn();
                        let (mut from, to) = pipe().unwrap();
                        drop(turn);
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
