//! Measures a one-hour recording with 150 entities. Not run by default:
//! `cargo test --release -p teseract-store --test hour -- --ignored --nocapture`
#![allow(clippy::unwrap_used, clippy::panic, clippy::print_stdout)]

mod common;

use std::hint::black_box;
use std::time::{Duration, Instant};

use common::*;
use teseract_core::*;
use teseract_store::*;

const TICKS: u64 = 72_000;
const ENTITIES: usize = 150;
/// About what an experiment packed into one start state: 14 MB.
const START_SIZE: usize = 14 << 20;

/// A small generator of numbers, always the same ones.
struct Dice(u64);

impl Dice {
    fn next(&mut self) -> u64 {
        self.0 ^= self.0 << 13;
        self.0 ^= self.0 >> 7;
        self.0 ^= self.0 << 17;
        self.0
    }

    /// From 0 up to 1.
    fn part(&mut self) -> f64 {
        (self.next() >> 11) as f64 / (1u64 << 53) as f64
    }
}

/// Walks, stands and looks around as animals do: changes its mind every few seconds, and keeps the numbers a
/// game really has, with all their decimals.
struct Walker {
    entity: EntitySnapshot,
    speed: f64,
    turn: f64,
    until: u64,
}

impl Walker {
    fn new(number: usize, dice: &mut Dice) -> Self {
        let place = [dice.part() * 200.0, 64.0, dice.part() * 200.0];
        let entity = EntitySnapshot { pos: place, ..entity(number as u64, 0) };
        Self { entity, speed: 0.0, turn: 0.0, until: 0 }
    }

    fn step(&mut self, tick: u64, dice: &mut Dice) {
        if tick >= self.until {
            // Two of three stand still at any time.
            let walks = dice.next().is_multiple_of(3);
            self.speed = if walks { 0.05 + dice.part() * 0.15 } else { 0.0 };
            self.turn = if walks { dice.part() * 6.0 - 3.0 } else { 0.0 };
            self.until = tick + 20 + dice.next() % 100;
            self.entity.pitch = dice.part() * 40.0 - 20.0;
        }
        if self.speed > 0.0 {
            let e = &mut self.entity;
            e.yaw += self.turn;
            e.head_yaw = e.yaw + dice.part();
            let (sin, cos) = e.yaw.to_radians().sin_cos();
            e.pos = [e.pos[0] - sin * self.speed, e.pos[1], e.pos[2] + cos * self.speed];
        }
    }
}

/// Bytes with as much repetition as game packets have: ids and small numbers among random ones.
fn packet(dice: &mut Dice, length: usize) -> Vec<u8> {
    (0..length).map(|at| if at % 3 == 0 { dice.next() as u8 } else { (at % 7) as u8 }).collect()
}

fn times(name: &str, mut all: Vec<Duration>) {
    all.sort();
    let sum: Duration = all.iter().sum();
    let at = |part: f64| all[((all.len() - 1) as f64 * part) as usize];
    let mean = sum / all.len() as u32;
    println!(
        "{name:<44} mean {mean:>10.1?}  median {:>10.1?}  99% {:>10.1?}  most {:>10.1?}",
        at(0.5),
        at(0.99),
        at(1.0)
    );
}

fn measure<T>(count: u64, mut action: impl FnMut(u64) -> T) -> Vec<Duration> {
    let one = |n| {
        let begin = Instant::now();
        black_box(action(n));
        begin.elapsed()
    };
    (0..count).map(one).collect()
}

/// Processor time of this program so far, on systems where `ps` tells.
fn processor_seconds() -> Option<f64> {
    let id = std::process::id().to_string();
    let output = std::process::Command::new("ps").args(["-o", "time=", "-p", &id]).output().ok()?;
    let text = String::from_utf8(output.stdout).ok()?;
    text.trim()
        .rsplit(':')
        .enumerate()
        .map(|(n, part)| Some(part.parse::<f64>().ok()? * 60f64.powi(n as i32)))
        .sum()
}

#[test]
#[ignore = "takes minutes; run it in release"]
fn one_hour_with_150_entities() {
    let space = Space::new();
    let store = space.open();
    let mut dice = Dice(42);
    let mut walkers: Vec<_> = (0..ENTITIES).map(|n| Walker::new(n, &mut dice)).collect();
    let mut writer = store.create_recording(new_recording("hour")).unwrap();
    let id = writer.id();
    let start = packet(&mut dice, START_SIZE);
    let (mut raw, mut adding, mut making) = (START_SIZE as u64, Vec::new(), Duration::ZERO);
    let (begin, processor) = (Instant::now(), processor_seconds());
    step(&writer, chunk(0, ChunkKind::Start, start.clone())).unwrap();
    let (mut packets, mut own) = (Vec::new(), Vec::new());
    for now in 0..TICKS {
        let make = Instant::now();
        let mut summary = tick(now, 0);
        for walker in &mut walkers {
            walker.step(now, &mut dice);
        }
        summary.entities = walkers.iter().map(|walker| walker.entity.clone()).collect();
        // One packet for each entity that moves, and one own action.
        let moving = walkers.iter().filter(|walker| walker.speed > 0.0).count();
        packets.extend(packet(&mut dice, 12 * moving));
        own.extend(packet(&mut dice, 40));
        raw += (moving * 12 + 40) as u64;
        making += make.elapsed();

        let add = Instant::now();
        // The game sends once a second.
        if now % 20 == 19 {
            for (kind, data) in [(ChunkKind::Packet, &mut packets), (ChunkKind::OwnAction, &mut own)] {
                let body = Chunk { tick: now - 19, to_tick: now, kind, data: std::mem::take(data) };
                step(&writer, StepData::Chunk(body)).unwrap();
            }
        }
        step(&writer, StepData::Ticks(vec![(summary, changes(now))])).unwrap();
        adding.push(add.elapsed());
        // The real one writes every 5 seconds: every 100 ticks.
        if now % 100 == 99 {
            writer.flush().unwrap();
        }
    }
    let writing = begin.elapsed() - making;
    let finish = Instant::now();
    writer.finish().unwrap();
    println!("\none hour, {ENTITIES} entities, {} start state", megabytes(START_SIZE as u64));
    println!(
        "closing {:?}, all writing {writing:?}, with making the data {:?}",
        finish.elapsed(),
        begin.elapsed()
    );
    if let (Some(before), Some(after)) = (processor, processor_seconds()) {
        let share = (after - before - making.as_secs_f64()) / 3600.0 * 100.0;
        println!(
            "processor time for writing: {:.1} s = {share:.2}% of one core during the hour",
            after - before - making.as_secs_f64()
        );
    }
    times("add one tick", adding);

    let folder = store.place(Part::Recordings).join(id.to_string());
    let size = |name: &str| std::fs::metadata(folder.join(name)).unwrap().len();
    let entity_ticks = (ENTITIES as u64 * TICKS) as f64;
    println!("game.tsr {} of {} raw", megabytes(size("game.tsr")), megabytes(raw));
    println!(
        "summary.tsr {} = {:.2} bytes for each entity and tick",
        megabytes(size("summary.tsr")),
        size("summary.tsr") as f64 / entity_ticks
    );

    // A start state every 5 minutes, made after the recording.
    times(
        "add a restart point",
        measure(12, |n| store.add_restart_point(id, n * 6000, start.clone()).unwrap()),
    );
    println!("jumps.tsr {}", megabytes(size("jumps.tsr")));

    let mut any = || dice.next() % TICKS;
    times("open the summary", measure(20, |_| store.read_summary(id).unwrap()));
    let summary = store.read_summary(id).unwrap();
    let ticks: Vec<_> = (0..300).map(|_| any()).collect();
    let at = |n: u64| ticks[n as usize];
    times("summary_at, any tick", measure(300, |n| summary.at(at(n)).unwrap().unwrap()));
    times("one entity, any tick", measure(300, |n| summary.entity(uuid(n % 150), at(n)).unwrap().unwrap()));
    times(
        "one entity, one tick after another",
        measure(TICKS, |n| summary.entity(uuid(7), n).unwrap().unwrap()),
    );
    // One frame of a video at 60 fps that follows 8 entities: each value between two ticks.
    let frame = |n: u64| {
        let tick = 30_000 + n / 3;
        for tick in [tick, tick + 1] {
            black_box((summary.recorder(tick).unwrap(), summary.time_of_day(tick).unwrap()));
            (0..8).for_each(|n| drop(black_box(summary.entity(uuid(n * 7), tick).unwrap().unwrap())));
        }
    };
    times("one video frame that follows 8 entities", measure(36_000, frame));
    times("entity_spans", measure(300, |n| summary.entity_spans(uuid(n % 150))));
    times(
        "summary_entity_path, whole hour",
        measure(10, |n| summary.entity_path(uuid(n), 0, TICKS, 1).unwrap()),
    );
    times(
        "summary_entity_path, one minute",
        measure(100, |n| summary.entity_path(uuid(n), at(n), at(n) + 1200, 1).unwrap()),
    );
    times(
        "summary_entities_in_range, whole hour",
        measure(100, |_| summary.entities_in_range(0, TICKS).unwrap()),
    );
    times("who came near, whole hour", measure(5, |_| summary.entities_near(0, TICKS, None).unwrap()));
    times(
        "block changes with what was there, whole hour",
        measure(5, |_| summary.block_history(0, TICKS, &[0], |_| true).unwrap()),
    );
    for n in 0..200 {
        store.add_marker(id, marker(at(n), Some("x"))).unwrap();
    }
    times("markers_list, 200 markers", measure(100, |_| store.recording(id).unwrap().markers));
    times("open the game data", measure(20, |_| store.read_game(id).unwrap()));
    let game = store.read_game(id).unwrap();
    times("find and read a start state", measure(40, |n| game.best_start(at(n)).unwrap().unwrap()));
    times("find a start state", measure(300, |_| game.starts()));
    times("ticks of all chunks", measure(100, |_| game.ranges().unwrap()));
    times("ticks where a restart point may be", measure(100, |_| game.restart_ticks().unwrap()));
    times("read the next chunks", measure(300, |n| game.chunks_from(at(n) / 10).unwrap()));

    // A long scene.
    let mut mine = scene(id, "s");
    let step = |n: u64| HistoryEntry {
        by: Actor::Human,
        at: Timestamp::now(),
        turn_id: TurnId::random(),
        action: "keyframe_set".into(),
        undone: false,
        change: serde_json::json!({"number": n, "changes": [{"part": "keyframe", "track_id": TrackId::random(),
            "keyframe_id": KeyframeId::random(), "before": null,
            "after": {"id": KeyframeId::random(), "t": 1.25, "value": {"pos": [0.1, 0.2, 0.3], "yaw": 1.5, "pitch": 2.5}}}]}),
    };
    mine.history = (0..500).map(step).collect();
    store.create_scene(&mine).unwrap();
    times("save a scene with 500 steps", measure(50, |_| store.save_scene(&mine).unwrap()));

    // Cut short: what the next start has to do.
    let info = std::fs::read_to_string(folder.join("info.json")).unwrap();
    std::fs::write(folder.join("info.json"), info.replace("finished", "recording")).unwrap();
    times("recover the whole hour", measure(1, |_| store.recover_recording(id).unwrap()));
}

fn megabytes(bytes: u64) -> String {
    format!("{:.1} MB", bytes as f64 / 1e6)
}
