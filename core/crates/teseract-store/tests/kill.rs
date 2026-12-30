//! Really kills a program that is writing, again and again, and looks at what is left. The unit tests stop at
//! every single step instead.
#![allow(clippy::unwrap_used, clippy::panic, clippy::print_stdout)]

mod common;

use std::io::Read;
use std::path::Path;
use std::process::{Command, Stdio};
use std::time::Duration;

use common::*;
use teseract_core::*;
use teseract_store::*;

const JOB: &str = "TESERACT_TEST_JOB";
const FOLDER: &str = "TESERACT_TEST_FOLDER";

/// Not a test of its own: what the killed program does.
#[test]
#[ignore = "started by the other tests of this file"]
fn child() {
    let (Ok(job), Ok(folder)) = (std::env::var(JOB), std::env::var(FOLDER)) else { return };
    let folder = Path::new(&folder);
    let store = Store::open(DataFolder::at(folder.join("Teseract")).lock().unwrap().unwrap()).unwrap();
    // Tells the parent to start the clock.
    println!("ready");
    match job.as_str() {
        "record" => {
            let writer = store.create_recording(new_recording("a")).unwrap();
            add(&writer, &start_state(0));
            for now in 0..u64::MAX {
                chunks(now).iter().for_each(|chunk| add(&writer, chunk));
                step(&writer, StepData::Ticks(vec![(tick(now, 5), changes(now))])).unwrap();
                if now % 10 == 9 {
                    writer.flush().unwrap();
                    println!("saved {}", now + 1);
                }
            }
        }
        "scene" => {
            let id = store.recordings().unwrap().items[0].id;
            let old = store.scenes(id).unwrap().items.remove(0);
            for n in 0..u64::MAX {
                store
                    .save_scene(&Scene { name: format!("{n}:").repeat(20_000), start_tick: n, ..old.clone() })
                    .unwrap();
            }
        }
        "move" => loop {
            store.move_part(Part::Recordings, Some(&folder.join("disk")), |_, _| ()).unwrap();
            store.move_part(Part::Recordings, None, |_, _| ()).unwrap();
        },
        "trash" => loop {
            let id = store.recordings().unwrap().items[0].id;
            let item = store.trash_recording(id).unwrap();
            store.restore(item.id).unwrap();
        },
        _ => panic!("{job}"),
    }
}

/// Starts the job, kills it after a while, and returns what it said.
fn run_and_kill(space: &Space, job: &str, after: Duration) -> String {
    let mut child = Command::new(std::env::current_exe().unwrap())
        .args(["child", "--exact", "--ignored", "--nocapture"])
        .env(JOB, job)
        .env(FOLDER, space.outside(""))
        .stdout(Stdio::piped())
        .spawn()
        .unwrap();
    let mut said = String::new();
    let mut out = child.stdout.take().unwrap();
    while !said.contains("ready") {
        let mut byte = [0];
        assert_eq!(out.read(&mut byte).unwrap(), 1, "the job did not start: {said}");
        said.push(byte[0] as char);
    }
    std::thread::sleep(after);
    child.kill().unwrap();
    child.wait().unwrap();
    out.read_to_string(&mut said).unwrap();
    said
}

fn times() -> impl Iterator<Item = Duration> {
    [3, 11, 24, 38, 57, 71, 90, 133, 210].into_iter().map(Duration::from_millis)
}

#[test]
fn killed_while_recording() {
    for after in times().chain([Duration::from_millis(600)]) {
        let space = Space::new();
        let said = run_and_kill(&space, "record", after);
        let told = said.lines().filter_map(|line| line.strip_prefix("saved ")?.parse::<u64>().ok()).max();
        let store = space.open();
        for (id, saved) in found(&store) {
            // One step for the start state, then as `record` counts.
            let steps = |ticks: u64| 1 + (0..ticks).map(|now| chunks(now).len() as u64 + 1).sum::<u64>();
            assert!(saved.ticks >= told.unwrap_or(0));
            assert!(saved.step == 0 || saved.step == steps(saved.ticks) || saved.ticks % 10 != 0);
            let info = store.recover_recording(id).unwrap();
            assert!(info.duration_ticks >= told.unwrap_or(0));
            let summary = store.read_summary(info.id).unwrap();
            // Killed between the first game data and its summary: then the length comes from the game data.
            let ticks = summary.at(0).unwrap().map_or(0, |_| info.duration_ticks);
            assert!(ticks >= told.unwrap_or(0));
            check_ticks(&summary, 0..ticks, 5);
            let read = all_chunks(&store.read_game(info.id).unwrap());
            // A little more than the ticks may be there, and a fast computer writes thousands in this time.
            assert_eq!(read, expected_chunks(info.duration_ticks + 1000)[..read.len()]);
            assert!(read.len() >= expected_chunks(ticks).len() || ticks == 0);
        }
        assert!(told.is_none() || store.recordings().unwrap().items.len() == 1);
    }
}

#[test]
fn killed_while_saving_moving_and_deleting() {
    for job in ["scene", "move", "trash"] {
        let space = Space::new();
        let store = space.open();
        let id = recording(&store, "a", 200, 5).id;
        store.create_scene(&scene(id, "s")).unwrap();
        let mine = store.scenes(id).unwrap().items.remove(0);
        drop(store);
        for after in times() {
            run_and_kill(&space, job, after);
            let store = space.open();
            for item in store.trash().unwrap().items {
                assert_eq!(job, "trash");
                store.restore(item.id).unwrap();
            }
            let list = store.recordings().unwrap();
            assert!(list.items.len() == 1 && list.problems.is_empty());
            assert_eq!(all_chunks(&store.read_game(id).unwrap()), expected_chunks(200));
            check_ticks(&store.read_summary(id).unwrap(), 0..200, 5);
            let now = store.scene(mine.id).unwrap();
            assert!(
                now == mine || (job == "scene" && now.name == format!("{}:", now.start_tick).repeat(20_000))
            );
            assert_eq!(store.moves_to_do().unwrap(), []);
            let odd =
                content(&space.outside("")).into_keys().find(|path| path.to_str().unwrap().contains(".tmp-"));
            assert_eq!(odd, None);
        }
    }
}
