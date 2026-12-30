//! Recordings: spec 4 and 5.
#![allow(clippy::unwrap_used, clippy::panic)]

mod common;

use std::collections::BTreeSet;
use std::fs;

use common::*;
use proptest::prelude::*;
use teseract_core::*;
use teseract_store::*;

#[test]
fn a_finished_recording_gives_back_everything() {
    let space = Space::new();
    let store = space.open();
    let info = recording(&store, "  첫 녹화  ", 130, 9);
    assert_eq!(
        (info.name.as_str(), info.state, info.duration_ticks),
        ("첫 녹화", RecordingState::Finished, 130)
    );
    assert_eq!(info.format_version, RECORDING_FORMAT_VERSION);

    // Also for a core that starts later.
    drop(store);
    let store = space.open();
    assert_eq!(store.recordings().unwrap().items, std::slice::from_ref(&info));
    assert_eq!(store.recording(info.id).unwrap(), info);
    assert_eq!(all_chunks(&store.read_game(info.id).unwrap()), expected_chunks(130));
    let summary = store.read_summary(info.id).unwrap();
    assert_eq!(summary.duration_ticks(), 130);
    check_ticks(&summary, 0..130, 9);
    assert_eq!(summary.at(130).unwrap(), None);
    let all: Vec<_> = (0..130).flat_map(changes).collect();
    assert_eq!(summary.block_changes(0, 1000).unwrap(), all);
}

#[test]
fn the_four_queries_agree_with_the_world() {
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "a", 400, 12).id;
    let summary = store.read_summary(id).unwrap();
    for n in 0..12 {
        let there: Vec<u64> = (0..400).filter(|&t| is_there(n, t)).collect();
        // Stays: where it begins and where it ends.
        let begins = there.iter().filter(|&&t| t == 0 || !is_there(n, t - 1)).copied();
        let ends = there.iter().filter(|&&t| t == 399 || !is_there(n, t + 1)).copied();
        let stays: Vec<_> = begins.zip(ends).map(|(from, to)| (from, (to < 399).then_some(to + 1))).collect();
        let spans = summary.entity_spans(uuid(n));
        assert_eq!(spans.iter().map(|s| (s.appeared_tick, s.vanished_tick)).collect::<Vec<_>>(), stays);

        for (from, to, step) in [(0, 399, 1), (13, 250, 7), (99, 101, 1), (0, 9999, 100), (398, 399, 5)] {
            let path = summary.entity_path(uuid(n), from, to, step).unwrap();
            let ticks = (from..=to.min(399)).step_by(step as usize).filter(|&t| is_there(n, t));
            let wanted: Vec<PathPoint> = ticks
                .map(|t| {
                    let EntitySnapshot { pos, yaw, pitch, head_yaw, .. } = entity(n, t);
                    PathPoint { tick: t, pos, yaw, pitch, head_yaw }
                })
                .collect();
            assert_eq!(path, wanted, "entity {n} from {from} to {to} by {step}");
        }
        for t in 0..400 {
            assert_eq!(summary.entity(uuid(n), t).unwrap(), is_there(n, t).then(|| entity(n, t)));
        }
    }
    for (from, to) in [(0, 0), (20, 25), (399, 399), (0, 399)] {
        let found: BTreeSet<_> =
            summary.entities_in_range(from, to).unwrap().iter().map(|s| s.uuid).collect();
        let wanted: BTreeSet<_> =
            (0..12).filter(|&n| (from..=to).any(|t| is_there(n, t))).map(uuid).collect();
        assert_eq!(found, wanted);
    }
    assert_eq!(summary.recorder(77).unwrap().unwrap(), tick(77, 0).recorder);
    assert_eq!(summary.time_of_day(77).unwrap(), Some(27));
    assert_eq!(code(summary.entity_path(Uuid::from_u128(5), 0, 9, 1)), ErrorCode::NotFound);
    assert_eq!(code(summary.entity_path(uuid(0), 9, 0, 1)), ErrorCode::InvalidArgument);
    assert_eq!(code(summary.entities_in_range(9, 0)), ErrorCode::InvalidArgument);
    assert_eq!(summary.entity(Uuid::from_u128(5), 0).unwrap(), None);
    // A name that changed: the snapshot has the one of its tick.
    assert_eq!(summary.entity(uuid(1), 45).unwrap().unwrap().name, "#1");
    assert_eq!(summary.entity(uuid(1), 60).unwrap().unwrap().name, "이름표");
}

/// What was there before a change is only said where it is certain: not after a pause, nor for land that was left meanwhile.
#[test]
fn a_change_knows_what_was_there_before_only_if_it_is_certain() {
    let space = Space::new();
    let store = space.open();
    let mut writer = store.create_recording(new_recording("a")).unwrap();
    add(&writer, &start_state(0));
    let id = writer.id();
    let near = [3, 64, 3];
    let far = [100, 64, 3];
    // Tick, where the recorder stands, and what a place becomes.
    let story: [(u64, f64, [i32; 3], &str); 9] = [
        (2, 0.0, near, "stone"),
        (4, 0.0, near, "air"),
        (5, 0.0, far, "dirt"),
        (6, 0.0, far, "air"),
        (8, 0.0, near, "glass"),
        (12, 200.0, near, "air"),
        (15, 0.0, near, "stone"),
        (22, 0.0, near, "air"),
        (22, 0.0, near, "dirt"),
    ];
    for now in 0..30 {
        if now == 20 {
            add(&writer, &start_state(20));
        }
        let mut row = tick(now, 0);
        let x = story.iter().rev().find(|one| one.0 <= now).map_or(0.0, |one| one.1);
        row.recorder.eye_pos = [x, 65.0, 0.0];
        row.world.dimension = "minecraft:overworld".into();
        let changes = story.iter().filter(|one| one.0 == now);
        let changes = changes.map(|one| BlockChange { tick: now, pos: one.2, block: one.3.into() }).collect();
        step(&writer, StepData::Ticks(vec![(row, changes)])).unwrap();
    }
    writer.finish().unwrap();
    let summary = store.read_summary(id).unwrap();
    let anew = store.read_game(id).unwrap().own_starts();
    assert_eq!(anew, [0, 20]);
    let known = |from, to| -> Vec<_> {
        let all = summary.block_history(from, to, &anew, |_| true).unwrap();
        all.into_iter().map(|one| (one.tick, one.block, one.before)).collect()
    };
    let before =
        |tick, block: &str, before: Option<&str>| (tick, block.to_owned(), before.map(str::to_owned));
    let all = [
        before(2, "stone", None),
        before(4, "air", Some("stone")),
        before(5, "dirt", None),
        // Too far away to be sure that the land stayed.
        before(6, "air", None),
        before(8, "glass", Some("air")),
        before(12, "air", None),
        before(15, "stone", None),
        // The pause lies between.
        before(22, "air", None),
        before(22, "dirt", Some("air")),
    ];
    assert_eq!(known(0, 1000), all);
    assert_eq!(known(4, 8), all[1..5], "what lies before the range is known all the same");
    let mut whole = summary.block_history(0, 1000, &anew, |_| true).unwrap();
    whole.retain(|one| one.pos == near);
    assert_eq!(summary.block_history(0, 1000, &anew, |pos| pos == near).unwrap(), whole);
    assert_eq!(whole.len(), 7);
    assert_eq!(code(summary.block_history(9, 0, &[], |_| true)), ErrorCode::InvalidArgument);
}

#[test]
fn who_came_near_and_when() {
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "a", 400, 12).id;
    let summary = store.read_summary(id).unwrap();
    let away = |a: Vec3, b: Vec3| a.iter().zip(b).map(|(a, b)| (a - b) * (a - b)).sum::<f64>().sqrt();
    for (from, to) in [(0, 399), (37, 171), (60, 60)] {
        for whom in [Some(uuid(0)), Some(uuid(4)), None] {
            let found = summary.entities_near(from, to, whom).unwrap();
            // The recorder of this world has no body, so the eyes count.
            let center = |t| match whom {
                None => Some(tick(t, 0).recorder.eye_pos),
                Some(one) => (0..12).find(|n| uuid(*n) == one && is_there(*n, t)).map(|n| entity(n, t).pos),
            };
            assert!(found.iter().all(|one| Some(one.span.uuid) != whom));
            let spans = summary.entities_in_range(from, to).unwrap();
            let others = spans.into_iter().filter(|span| Some(span.uuid) != whom);
            assert_eq!(
                found.iter().map(|one| one.span.clone()).collect::<Vec<_>>(),
                others.collect::<Vec<_>>()
            );
            for one in found {
                let n = (0..12).find(|n| uuid(*n) == one.span.uuid).unwrap();
                let stay =
                    one.span.appeared_tick.max(from)..one.span.vanished_tick.unwrap_or(400).min(to + 1);
                let ways = stay.filter_map(|t| center(t).map(|center| (t, away(entity(n, t).pos, center))));
                let best = ways.fold(None, |best: Option<(u64, f64)>, way| match best {
                    Some(best) if best.1 <= way.1 + 1e-9 => Some(best),
                    _ => Some(way),
                });
                let told = one.nearest.map(|nearest| nearest.distance);
                match (told, best) {
                    (Some(told), Some((_, best))) => assert!((told - best).abs() < 1e-3, "{told} {best}"),
                    (told, best) => assert_eq!((told, best), (None, None)),
                }
            }
        }
    }
    assert_eq!(code(summary.entities_near(0, 9, Some(Uuid::from_u128(5)))), ErrorCode::NotFound);
}

#[test]
fn answers_have_exactly_the_keys_of_the_spec() {
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "a", 60, 3).id;
    store.add_marker(id, marker(5, Some("점프"))).unwrap();
    let summary = store.read_summary(id).unwrap();
    let keys = |value: serde_json::Value| -> BTreeSet<String> {
        value.as_object().unwrap().keys().cloned().collect()
    };
    let set = |names: &str| -> BTreeSet<String> { names.split(' ').map(str::to_owned).collect() };
    let json = |value: &dyn erased::Json| value.json();

    let at = json(&summary.at(3).unwrap().unwrap());
    assert_eq!(keys(at.clone()), set("tick recorder world entities"));
    assert_eq!(
        keys(at["entities"][0].clone()),
        set("uuid kind type name pos yaw pitch head_yaw height eye_height")
    );
    assert_eq!(keys(at["recorder"].clone()), set("uuid eye_pos yaw pitch"));
    assert_eq!(keys(at["world"].clone()), set("dimension time_of_day weather"));
    let point = json(&summary.entity_path(uuid(0), 0, 0, 1).unwrap()[0]);
    assert_eq!(keys(point), set("tick pos yaw pitch head_yaw"));
    let span = json(&summary.entities_in_range(0, 9).unwrap()[0]);
    assert_eq!(keys(span), set("uuid kind type name appeared_tick vanished_tick"));
    let change = json(&summary.block_changes(0, 9).unwrap()[0]);
    assert_eq!(keys(change), set("tick pos block"));
    let marker = json(&store.recording(id).unwrap().markers[0]);
    assert_eq!(keys(marker), set("id tick label color"));
}

/// Lets one closure turn different types into JSON.
mod erased {
    pub trait Json {
        fn json(&self) -> serde_json::Value;
    }
    impl<T: serde::Serialize> Json for T {
        fn json(&self) -> serde_json::Value {
            serde_json::to_value(self).unwrap()
        }
    }
}

proptest! {
    #![proptest_config(ProptestConfig { cases: 24, ..ProptestConfig::default() })]

    /// Whatever numbers come in, they come back: places within half a step, the eyes and heights exactly.
    #[test]
    fn any_numbers_survive(
        ticks in prop::collection::vec(
            (prop::collection::vec((0u64..6, prop::array::uniform3(-3e7f64..3e7), -1e5f64..1e5, 0.0f64..9.0), 0..6),
             prop::array::uniform3(prop::num::f64::NORMAL)),
            1..40)
    ) {
        let space = Space::new();
        let store = space.open();
        let mut writer = store.create_recording(new_recording("a")).unwrap();
        add(&writer, &start_state(0));
        let mut wanted = Vec::new();
        for (now, (entities, eye_pos)) in ticks.into_iter().enumerate() {
            let mut summary = tick(now as u64, 0);
            summary.recorder.eye_pos = eye_pos;
            for (n, pos, angle, height) in entities {
                if summary.entities.iter().all(|e| e.uuid != uuid(n)) {
                    let base = entity(n, 0);
                    summary.entities.push(EntitySnapshot { pos, yaw: angle, head_yaw: -angle, height, ..base });
                }
            }
            summary.entities.sort_by_key(|e| e.uuid);
            add_tick(&writer, summary.clone()).unwrap();
            wanted.push(summary);
            if now % 7 == 6 {
                writer.flush().unwrap();
            }
        }
        writer.finish().unwrap();
        let reader = store.read_summary(writer.id()).unwrap();
        for want in wanted {
            let mut got = reader.at(want.tick).unwrap().unwrap();
            got.entities.sort_by_key(|e| e.uuid);
            prop_assert_eq!(&got.recorder, &want.recorder);
            prop_assert_eq!(got.entities.len(), want.entities.len());
            for (got, want) in got.entities.iter().zip(&want.entities) {
                prop_assert_eq!((got.uuid, got.height, &got.name), (want.uuid, want.height, &want.name));
                for (a, b) in got.pos.iter().zip(want.pos) {
                    prop_assert!((a - b).abs() <= 0.5 / 4096.0 + 1e-8);
                }
                prop_assert!((got.yaw - want.yaw).abs() <= 0.5 / 1024.0 + 1e-9);
                prop_assert!((got.head_yaw - want.head_yaw).abs() <= 0.5 / 1024.0 + 1e-9);
            }
        }
    }
}

#[test]
fn states_change_only_as_the_spec_allows() {
    let space = Space::new();
    let store = space.open();
    let mut writer = store.create_recording(new_recording("a")).unwrap();
    let id = writer.id();
    let state = || store.recording(id).unwrap().state;
    assert_eq!(state(), RecordingState::Recording);
    assert_eq!(
        code(writer.resume().map(|_| ()).and(step(&writer, chunk(0, ChunkKind::Packet, vec![])))),
        ErrorCode::Internal
    );
    add(&writer, &start_state(0));
    record(&writer, 0..10, 2);
    assert_eq!(writer.pause().unwrap().duration_ticks, 10);
    assert_eq!(state(), RecordingState::Paused);
    // Nothing gets in while paused, so ticks do not grow either.
    assert_eq!(code(add_tick(&writer, tick(10, 2))), ErrorCode::NotRecording);
    assert_eq!(code(step(&writer, chunk(10, ChunkKind::Packet, vec![1]))), ErrorCode::NotRecording);
    // Nobody needs a restart point, so one that comes too late does no harm.
    step(&writer, StepData::RestartPoint { tick: 5, data: vec![1] }).unwrap();
    writer.resume().unwrap();
    assert_eq!(state(), RecordingState::Recording);
    // The player may be somewhere else now.
    assert_eq!(code(step(&writer, chunk(10, ChunkKind::Packet, vec![1]))), ErrorCode::Internal);
    add(&writer, &start_state(10));
    record(&writer, 10..20, 2);
    let info = writer.finish().unwrap();
    assert_eq!((info.state, info.duration_ticks), (RecordingState::Finished, 20));
    assert_eq!(code(writer.pause()), ErrorCode::NotRecording);
    assert_eq!(code(writer.resume()), ErrorCode::NotRecording);
    assert_eq!(code(writer.recover()), ErrorCode::NotRecording);
    assert_eq!(code(add_tick(&writer, tick(20, 2))), ErrorCode::NotRecording);
    assert_eq!(code(store.continue_recording(id, 0)), ErrorCode::NotRecording);

    // From a pause to the end.
    let mut writer = store.create_recording(new_recording("b")).unwrap();
    writer.pause().unwrap();
    assert_eq!(writer.finish().unwrap().state, RecordingState::Finished);
    let mut writer = store.create_recording(new_recording("c")).unwrap();
    writer.pause().unwrap();
    assert_eq!(writer.recover().unwrap().state, RecordingState::Recovered);
}

#[test]
fn the_data_of_an_ended_recording_never_changes() {
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "a", 100, 4).id;
    let folder = store.place(Part::Recordings).join(id.to_string());
    let data = |folder| {
        let mut all = content(folder);
        all.retain(|path, _| ["game.tsr", "summary.tsr"].contains(&path.to_str().unwrap()));
        assert_eq!(all.len(), 2);
        all
    };
    let before = data(&folder);
    store.rename_recording(id, "b").unwrap();
    let marker =
        store.add_marker(id, Marker { color: "#FF8800".parse().unwrap(), ..marker(7, None) }).unwrap();
    store.update_marker(id, marker.id, Some("x".into()), None).unwrap();
    store.create_scene(&scene(id, "s")).unwrap();
    store.add_restart_point(id, 50, b"jump".to_vec()).unwrap();
    let item = store.trash_recording(id).unwrap();
    store.restore(item.id).unwrap();
    assert!(data(&folder) == before);
    let info = store.recording(id).unwrap();
    assert_eq!((info.name.as_str(), info.markers.len(), info.duration_ticks), ("b", 1, 100));
}

#[test]
fn markers_stay_in_order() {
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "a", 30, 1).id;
    let late = store.add_marker(id, marker(20, Some(" 착지 "))).unwrap();
    let early = store.add_marker(id, marker(3, None)).unwrap();
    assert_eq!(late.label.as_deref(), Some("착지"));
    assert_eq!(late.color, Color::default());
    let ids = || store.recording(id).unwrap().markers.iter().map(|m| m.id).collect::<Vec<_>>();
    assert_eq!(ids(), [early.id, late.id]);
    let changed =
        store.update_marker(id, late.id, Some(String::new()), Some("#00ff00".parse().unwrap())).unwrap();
    assert_eq!((changed.label, changed.color.as_str()), (None, "#00ff00"));
    assert_eq!(code(store.add_marker(id, marker(31, None))), ErrorCode::InvalidArgument);
    store.remove_marker(id, early.id).unwrap();
    assert_eq!(ids(), [late.id]);
    assert_eq!(code(store.remove_marker(id, early.id)), ErrorCode::NotFound);
    assert_eq!(code(store.update_marker(id, early.id, None, None)), ErrorCode::NotFound);
    assert_eq!(code(store.rename_recording(id, "  ")), ErrorCode::InvalidArgument);
    assert_eq!(code(store.rename_recording(RecordingId::random(), "x")), ErrorCode::NotFound);
}

#[test]
fn jumping_begins_at_the_nearest_state() {
    let space = Space::new();
    let store = space.open();
    let mut writer = store.create_recording(new_recording("a")).unwrap();
    let id = writer.id();
    add(&writer, &start_state(0));
    record(&writer, 0..40, 1);
    record(&writer, 40..60, 1);
    // While recording, some time after its tick.
    step(&writer, StepData::RestartPoint { tick: 40, data: b"live".to_vec() }).unwrap();
    writer.pause().unwrap();
    writer.resume().unwrap();
    add(&writer, &start_state(60));
    record(&writer, 60..100, 1);
    writer.finish().unwrap();
    // Afterwards, made by replaying. In any order.
    for at in [90, 20, 60] {
        store.add_restart_point(id, at, format!("later {at}").into_bytes()).unwrap();
    }

    let game = store.read_game(id).unwrap();
    let all = all_chunks(&game);
    assert_eq!(game.chunk_count(), all.len() as u64);
    for (tick, from, data) in [
        (0, 0, start_state(0).data),
        (19, 0, start_state(0).data),
        (20, 20, b"later 20".to_vec()),
        (39, 20, b"later 20".to_vec()),
        (40, 40, b"live".to_vec()),
        (59, 40, b"live".to_vec()),
        // After a pause the state from after the pause counts, not one from before it.
        (60, 60, start_state(60).data),
        (89, 60, start_state(60).data),
        (90, 90, b"later 90".to_vec()),
        (5000, 90, b"later 90".to_vec()),
    ] {
        let start = game.best_start(tick).unwrap().unwrap();
        assert_eq!((start.tick, &start.data), (from, &data), "to tick {tick}");
        // Going on from there leaves nothing out and repeats nothing.
        let rest = &all[start.next as usize..];
        assert_eq!(game.chunks_from(start.next).unwrap().list[0], rest[0]);
        let before = all[..start.next as usize].iter().rev().find(|c| c.kind != ChunkKind::Start);
        assert!(before.is_none_or(|c| c.tick < from) && rest[0].tick >= from);
    }
    // Playing through shows the start states but no restart points.
    assert_eq!(all.iter().filter(|c| c.kind == ChunkKind::Start).count(), 2);
    assert_eq!(game.starts().iter().map(|s| s.0).collect::<Vec<_>>(), [0, 20, 40, 60, 60, 90]);
}

/// A game makes one of the world of a moment and sends it a second later, or not at all.
#[test]
fn a_restart_point_while_recording_never_harms_the_recording() {
    let space = Space::new();
    let store = space.open();
    let mut writer = store.create_recording(new_recording("a")).unwrap();
    let id = writer.id();
    let point = |writer: &RecordingWriter, tick| {
        step(writer, StepData::RestartPoint { tick, data: format!("{tick}").into_bytes() }).unwrap();
    };
    let wide = |from: u64, to_tick| Chunk { to_tick, ..chunks(from).pop().unwrap() };
    // Before anything is there to go on with.
    point(&writer, 3);
    add(&writer, &start_state(0));
    for from in (0..100).step_by(20) {
        add(&writer, &wide(from, from + 19));
    }
    // In the middle of a chunk there is no place, whatever came before and after.
    for tick in [30, 60, 41, 59, 80, 100] {
        point(&writer, tick);
    }
    drop(writer);
    writer = store.continue_recording(id, 0).unwrap();
    add(&writer, &wide(100, 119));
    // It goes on with a chunk from before the break.
    point(&writer, 40);
    writer.finish().unwrap();
    let game = store.read_game(id).unwrap();
    let mut starts = game.starts();
    starts.sort_unstable();
    assert_eq!(starts, [(0, 1), (40, 3), (60, 4), (80, 5), (100, 6)]);
    for (tick, next) in &starts[1..] {
        let start = game.best_start(*tick).unwrap().unwrap();
        assert_eq!((start.tick, start.data, start.next), (*tick, format!("{tick}").into_bytes(), *next));
        assert_eq!(game.chunks_from(*next).unwrap().list[0].tick, *tick);
    }
    assert_eq!(game.chunk_count(), 7);
}

/// The world hardly changes from one restart point to the next.
#[test]
fn restart_points_that_are_alike_take_little_room_and_do_without_each_other() {
    const SIZE: usize = 300_000;
    let space = Space::new();
    let store = space.open();
    let world = |tick: u64| {
        let mut state = noise(7, SIZE);
        for at in 0..tick as usize / 10 {
            state[at * 997 % SIZE] ^= 0x55;
        }
        state
    };
    let mut writer = store.create_recording(new_recording("a")).unwrap();
    let id = writer.id();
    let path = store.place(Part::Recordings).join(id.to_string()).join("jumps.tsr");
    add(&writer, &Chunk { data: world(0), ..start_state(0) });
    record(&writer, 0..800, 1);
    let ticks: Vec<u64> = (1..=40).map(|number| number * 20).collect();
    // Some while it is recorded, some after a break, the others afterwards and not in their order.
    let live = |writer: &RecordingWriter, ticks: &[u64]| {
        for tick in ticks {
            step(writer, StepData::RestartPoint { tick: *tick, data: world(*tick) }).unwrap();
            writer.flush().unwrap();
        }
    };
    live(&writer, &ticks[..9]);
    drop(writer);
    writer = store.continue_recording(id, 0).unwrap();
    live(&writer, &ticks[9..20]);
    writer.finish().unwrap();
    for tick in ticks[20..30].iter().rev().chain(&ticks[30..]) {
        store.add_restart_point(id, *tick, world(*tick)).unwrap();
    }
    let reads = |tick: u64| {
        let start = store.read_game(id).unwrap().best_start(tick).unwrap().unwrap();
        assert!(start.tick == 0 || start.data == world(start.tick), "another world at {tick}");
        start.tick
    };
    for tick in &ticks {
        assert_eq!(reads(*tick), *tick);
    }
    let whole = fs::read(&path).unwrap();
    assert!(whole.len() < 4 * SIZE, "{} bytes for {} points", whole.len(), ticks.len());

    // Land that is new in a point has just come as game data, so it is not there a second time.
    let far = store.create_recording(new_recording("far")).unwrap();
    let id_far = far.id();
    add(&far, &start_state(0));
    let land = |tick: u64| noise(tick, SIZE);
    for from in (0..2000).step_by(20) {
        let new = Chunk { tick: from, to_tick: from + 19, kind: ChunkKind::Packet, data: noise(from, 9) };
        let data = if from % 100 == 0 { land(from) } else { new.data.clone() };
        add(&far, &Chunk { data, ..new });
        if from % 200 == 0 && from > 0 {
            let data = [land(from - 200), land(from - 100)].concat();
            step(&far, StepData::RestartPoint { tick: from, data }).unwrap();
            far.flush().unwrap();
        }
    }
    drop(far);
    store.continue_recording(id_far, 0).unwrap().finish().unwrap();
    let folder = store.place(Part::Recordings).join(id_far.to_string());
    let size = fs::metadata(folder.join("jumps.tsr")).unwrap().len();
    assert!(size < SIZE as u64, "{size} bytes for land that is in the recording already");
    for tick in (200..2000).step_by(200) {
        let start = store.read_game(id_far).unwrap().best_start(tick).unwrap().unwrap();
        assert_eq!((start.tick, start.data == [land(tick - 200), land(tick - 100)].concat()), (tick, true));
    }

    // One that is damaged takes at most those with it that were packed against it. Jumps begin earlier then.
    let blocks: Vec<usize> = (0..whole.len() - 4).filter(|at| whole[*at..].starts_with(b"TBLK")).collect();
    let mut lost = Vec::new();
    for at in &blocks[..20] {
        let mut broken = whole.clone();
        broken[at + 52 + 30] ^= 1;
        fs::write(&path, &broken).unwrap();
        // Of those that came in their order.
        lost.push(ticks[..20].iter().filter(|tick| reads(**tick) != **tick).count());
    }
    // The ninth is the first that stands alone. Those before it need the beginning of the recording.
    assert_eq!((lost[0], lost[8]), (8, 12));
    assert_eq!(lost.iter().filter(|count| **count == 1).count(), 10, "{lost:?}");
    assert!(lost.iter().all(|count| (1..=16).contains(count)), "{lost:?}");
    fs::write(&path, &whole).unwrap();
    let game = path.with_file_name("game.tsr");
    let good = fs::read(&game).unwrap();
    let mut broken = good.clone();
    broken[16 + 52 + 30] ^= 1;
    fs::write(&game, &broken).unwrap();
    assert_eq!((reads(0), reads(170), reads(180), reads(800)), (180, 180, 180, 800));
    fs::write(&game, &good).unwrap();
    // Without the file, the first one leans on the beginning all the same.
    fs::remove_file(&path).unwrap();
    store.add_restart_point(id, 400, world(400)).unwrap();
    assert_eq!(reads(500), 400);
    assert!(fs::metadata(&path).unwrap().len() < SIZE as u64 / 4);
    // The next one that is made goes on from what can be read.
    fs::write(&path, &whole[..blocks[3] + 100]).unwrap();
    store.add_restart_point(id, 700, world(700)).unwrap();
    assert_eq!((reads(60), reads(80), reads(790)), (60, 60, 700));
}

trait Range {
    fn range(&self) -> ChunkRange;
}
impl Range for Chunk {
    fn range(&self) -> ChunkRange {
        ChunkRange { tick: self.tick, to_tick: self.to_tick, kind: self.kind }
    }
}

#[test]
fn ranges_are_known_before_the_end_too() {
    let space = Space::new();
    let store = space.open();
    let mut writer = store.create_recording(new_recording("a")).unwrap();
    let id = writer.id();
    let wanted = |ticks| expected_chunks(ticks).iter().map(Range::range).collect::<Vec<_>>();
    let ranges = || store.read_game(id).unwrap().ranges().unwrap();
    assert_eq!(ranges(), []);
    assert!(store.read_game(id).unwrap().restart_ticks().unwrap().is_empty());
    add(&writer, &start_state(0));
    record(&writer, 0..50, 1);
    assert_eq!(ranges(), wanted(50));
    drop(writer);
    writer = store.continue_recording(id, 0).unwrap();
    record(&writer, 50..75, 1);
    writer.finish().unwrap();
    assert_eq!(ranges(), wanted(75));
    // Every tick is a boundary, and tick 0 has its start state.
    assert_eq!(store.read_game(id).unwrap().restart_ticks().unwrap(), (1..75).collect::<Vec<_>>());
}

#[test]
fn a_damaged_restart_point_is_passed_over() {
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "a", 100, 1).id;
    store.add_restart_point(id, 30, noise(1, 500)).unwrap();
    store.add_restart_point(id, 70, noise(2, 500)).unwrap();
    let path = store.place(Part::Recordings).join(id.to_string()).join("jumps.tsr");
    let mut bytes = fs::read(&path).unwrap();
    let last = bytes.len() - 20;
    bytes[last] ^= 1;
    fs::write(&path, bytes).unwrap();
    assert_eq!(store.read_game(id).unwrap().best_start(80).unwrap().unwrap().tick, 30);
    // The next one takes the place of the damaged one.
    store.add_restart_point(id, 60, noise(3, 500)).unwrap();
    assert_eq!(store.read_game(id).unwrap().best_start(80).unwrap().unwrap().tick, 60);
    fs::remove_file(&path).unwrap();
    assert_eq!(store.read_game(id).unwrap().best_start(80).unwrap().unwrap().tick, 0);
}

#[test]
fn reading_while_recording() {
    let space = Space::new();
    let store = space.open();
    let mut writer = store.create_recording(new_recording("a")).unwrap();
    let id = writer.id();
    let (mut game, mut summary) = (store.read_game(id).unwrap(), store.read_summary(id).unwrap());
    assert_eq!((game.chunk_count(), summary.duration_ticks()), (0, 0));
    assert_eq!(game.best_start(0).unwrap(), None);
    assert!(!game.refresh().unwrap() && !summary.refresh().unwrap());
    add(&writer, &start_state(0));
    record(&writer, 0..100, 5);
    assert_eq!(store.recording(id).unwrap().duration_ticks, 100);
    assert!(game.refresh().unwrap() && summary.refresh().unwrap());
    assert_eq!(all_chunks(&game), expected_chunks(100));
    check_ticks(&summary, 99..100, 5);
    assert_eq!(summary.entity_spans(uuid(0))[0].vanished_tick, None);
    // Several at once, while it goes on.
    std::thread::scope(|scope| {
        for _ in 0..3 {
            scope.spawn(|| {
                let mut game = store.read_game(id).unwrap();
                let mut seen = 0;
                while seen < expected_chunks(300).len() as u64 {
                    game.refresh().unwrap();
                    let more = game.chunks_from(seen).unwrap();
                    let wanted = expected_chunks(300);
                    assert_eq!(more.list, wanted[seen as usize..][..more.list.len()]);
                    seen = more.next();
                }
            });
        }
        record(&writer, 100..300, 5);
        writer.flush().unwrap();
    });
    writer.finish().unwrap();
    assert!(summary.refresh().unwrap());
    check_ticks(&summary, 299..300, 5);
}

#[test]
fn data_goes_to_the_disk_by_itself() {
    let space = Space::new();
    let store = space.open();
    let path = space.folder().path().join("settings.toml");
    let text = fs::read_to_string(&path).unwrap();
    assert!(text.contains("record_flush_seconds = 5"));
    fs::write(&path, text.replace("record_flush_seconds = 5", "record_flush_seconds = 1")).unwrap();
    let writer = store.create_recording(new_recording("a")).unwrap();
    add(&writer, &start_state(0));
    add_tick(&writer, tick(0, 1)).unwrap();
    assert_eq!(writer.saved(), Position::default());
    assert_eq!(writer.accepted(), Position { step: 2, chunks: 1, ticks: 1 });
    let begin = std::time::Instant::now();
    while writer.saved() != writer.accepted() {
        assert!(begin.elapsed().as_secs() < 10);
        std::thread::sleep(std::time::Duration::from_millis(20));
    }
    assert!(begin.elapsed().as_millis() > 500, "it waits for its time");
    // A lot of data does not wait.
    let begin = std::time::Instant::now();
    step(&writer, chunk(1, ChunkKind::Start, vec![7; 20 << 20])).unwrap();
    while writer.saved().chunks < 2 {
        assert!(begin.elapsed().as_millis() < 900);
        std::thread::sleep(std::time::Duration::from_millis(5));
    }
}

#[test]
fn an_interrupted_recording_goes_on_or_is_recovered() {
    let space = Space::new();
    let store = space.open();
    let writer = store.create_recording(new_recording("a")).unwrap();
    let id = writer.id();
    add(&writer, &start_state(0));
    record(&writer, 0..50, 4);
    assert!(store.interrupted_recordings().unwrap().is_empty(), "it is being written");
    assert_eq!(code(store.continue_recording(id, 0)), ErrorCode::RecordingActive);
    assert_eq!(code(store.trash_recording(id)), ErrorCode::RecordingActive);
    let accepted = writer.accepted();
    drop(writer);
    drop(store);

    let store = space.open();
    let left = store.interrupted_recordings().unwrap();
    assert_eq!(left.len(), 1);
    assert_eq!((left[0].info.id, left[0].info.duration_ticks), (id, 50));
    assert_eq!(left[0].position, Ok(accepted));
    assert_eq!(code(store.trash_recording(id)), ErrorCode::RecordingActive);
    assert_eq!(code(store.add_restart_point(id, 1, vec![])), ErrorCode::RecordingActive);
    let mut writer = store.continue_recording(id, 0).unwrap();
    assert_eq!((writer.accepted(), writer.saved()), (accepted, accepted));
    record(&writer, 50..90, 4);
    writer.finish().unwrap();
    assert_eq!(all_chunks(&store.read_game(id).unwrap()), expected_chunks(90));
    let summary = store.read_summary(id).unwrap();
    check_ticks(&summary, 0..90, 4);
    assert_eq!(summary.entity_spans(uuid(0)).len(), 1);

    let mut writer = store.create_recording(new_recording("b")).unwrap();
    let id = writer.id();
    add(&writer, &start_state(0));
    record(&writer, 0..30, 4);
    writer.pause().unwrap();
    drop(writer);
    let info = store.recover_recording(id).unwrap();
    assert_eq!((info.state, info.duration_ticks), (RecordingState::Recovered, 30));
    assert!(store.interrupted_recordings().unwrap().is_empty());

    // A paused one is still paused.
    writer = store.create_recording(new_recording("c")).unwrap();
    let id = writer.id();
    writer.pause().unwrap();
    drop(writer);
    let writer = store.continue_recording(id, 0).unwrap();
    assert_eq!(store.recording(id).unwrap().state, RecordingState::Paused);
    writer.resume().unwrap();
    add(&writer, &start_state(0));
}

/// Everything a game sends, by step, as in `docs/protocol.md` of the link.
fn game_sends(writer: &RecordingWriter, store: &Store, markers: &[Marker], from: u64, to: u64) {
    for number in from..to {
        // The link passes over what is here already before anyone acts on it. The writer does so by itself.
        if number < writer.accepted().step {
            writer.add(number, StepData::Chunk(start_state(0))).unwrap();
            continue;
        }
        let now = number / 4;
        let data = match number % 4 {
            0 if now == 0 || now == 20 => StepData::Chunk(start_state(now)),
            0 => StepData::Chunk(Chunk {
                tick: now,
                to_tick: now,
                kind: ChunkKind::Packet,
                data: noise(now, 30),
            }),
            1 => StepData::Ticks(vec![(tick(now, 3), changes(now))]),
            2 if now % 10 == 5 => {
                store.add_marker(writer.id(), markers[now as usize].clone()).unwrap();
                StepData::Nothing
            }
            2 if now == 19 => {
                writer.pause().unwrap();
                StepData::Nothing
            }
            3 if now == 19 => {
                writer.resume().unwrap();
                StepData::Nothing
            }
            _ => StepData::Chunk(Chunk {
                tick: now,
                to_tick: now,
                kind: ChunkKind::OwnAction,
                data: vec![number as u8],
            }),
        };
        writer.add(number, data).unwrap();
    }
}

#[test]
fn after_a_break_nothing_is_lost_and_nothing_is_there_twice() {
    let markers: Vec<_> = (0..40).map(|now| marker(now, None)).collect();
    let make = |store: &Store, breaks: &[(u64, bool)]| {
        let new = new_recording("a");
        let mut writer = store.create_recording(new.clone()).unwrap();
        let mut from = 0;
        for &(at, flushed) in breaks {
            game_sends(&writer, store, &markers, from, at);
            if flushed {
                writer.flush().unwrap();
                assert_eq!(writer.saved().step, at);
            }
            // What the game sends after this never gets to the disk, like in a core that dies: the files are
            // put back to what they were.
            let folder = store.place(Part::Recordings).join(new.id.to_string());
            let (saved, before) = (writer.saved(), content(&folder));
            game_sends(&writer, store, &markers, at, (at + 7).min(160));
            drop(writer);
            for (name, bytes) in before.iter().filter(|(name, _)| name.extension().unwrap() == "tsr") {
                fs::write(folder.join(name), bytes).unwrap();
            }
            assert_eq!(found(store), [(new.id, saved)]);
            // `started` comes again if nothing at all was saved.
            writer = if saved.step == 0 {
                store.create_recording(new.clone()).unwrap()
            } else {
                store.continue_recording(new.id, 0).unwrap()
            };
            assert_eq!(writer.accepted(), saved);
            // The game sends a little too much, too.
            from = saved.step.saturating_sub(3);
        }
        game_sends(&writer, store, &markers, from, 160);
        writer.finish().unwrap()
    };
    let space = Space::new();
    let store = space.open();
    let calm = make(&store, &[]);
    for breaks in [
        vec![(0, false)],
        vec![(1, false), (2, true)],
        vec![(30, true), (31, true), (100, true)],
        vec![(76, true), (77, false), (78, true), (79, true), (80, true), (81, true)],
        vec![(159, true)],
    ] {
        let info = make(&store, &breaks);
        assert_eq!((info.state, info.duration_ticks), (calm.state, calm.duration_ticks), "{breaks:?}");
        assert_eq!(info.markers, calm.markers);
        let read = |id| all_chunks(&store.read_game(id).unwrap());
        assert_eq!(read(info.id), read(calm.id));
        check_ticks(&store.read_summary(info.id).unwrap(), 0..40, 3);
        assert_eq!(store.read_summary(info.id).unwrap().block_changes(0, 99).unwrap().len(), 4 * 3);
    }
}

#[test]
fn the_store_knows_what_became_of_a_recording() {
    let space = Space::new();
    let store = space.open();
    let new = new_recording("a");
    assert_eq!(store.state_of(new.id).unwrap(), None);
    let mut writer = store.create_recording(new.clone()).unwrap();
    assert_eq!(store.recording(new.id).unwrap().created_at, new.created_at);
    assert_eq!(store.state_of(new.id).unwrap(), Some(RecordingState::Recording));
    assert_eq!(code(store.create_recording(new.clone())), ErrorCode::RecordingActive);
    writer.cancel().unwrap();
    assert_eq!(store.state_of(new.id).unwrap(), Some(RecordingState::Cancelled));
    assert_eq!(code(store.create_recording(new)), ErrorCode::NotRecording);
}

#[test]
fn a_chunk_can_cover_many_ticks() {
    let space = Space::new();
    let store = space.open();
    let mut writer = store.create_recording(new_recording("a")).unwrap();
    add(&writer, &start_state(0));
    // The game sends once a second, and the two kinds need not take turns.
    let part = |tick, to_tick, kind| Chunk { tick, to_tick, kind, data: vec![tick as u8, to_tick as u8] };
    let all = [
        part(0, 19, ChunkKind::Packet),
        part(20, 39, ChunkKind::Packet),
        part(0, 39, ChunkKind::OwnAction),
        part(40, 59, ChunkKind::Packet),
        part(40, 59, ChunkKind::OwnAction),
    ];
    all.iter().for_each(|chunk| add(&writer, chunk));
    let backwards = StepData::Chunk(part(9, 8, ChunkKind::Packet));
    assert_eq!(code(step(&writer, backwards)), ErrorCode::Internal);
    let id = writer.finish().unwrap().id;
    // Without a summary the game data says how long it is.
    assert_eq!(store.recording(id).unwrap().duration_ticks, 60);
    let read = all_chunks(&store.read_game(id).unwrap());
    assert_eq!(read[1..], all);
    let ranges = [vec![start_state(0).range()], all.iter().map(Range::range).collect()].concat();
    assert_eq!(store.read_game(id).unwrap().ranges().unwrap(), ranges);
    // Between bodies, not inside one: the own actions of 0 to 39 lie across tick 20.
    assert_eq!(store.read_game(id).unwrap().restart_ticks().unwrap(), [40]);
    for at in [10, 20, 30, 39, 45, 59] {
        assert_eq!(code(store.add_restart_point(id, at, vec![1])), ErrorCode::Internal);
    }
    for (at, next) in [(40, 4), (60, 6)] {
        store.add_restart_point(id, at, vec![1]).unwrap();
        let start = store.read_game(id).unwrap().best_start(at).unwrap().unwrap();
        assert_eq!((start.tick, start.next), (at, next));
    }
}

#[test]
fn left_out_ticks_stand_still() {
    let space = Space::new();
    let store = space.open();
    let mut writer = store.create_recording(new_recording("a")).unwrap();
    for now in [2, 3, 7] {
        add_tick(&writer, tick(now, 3)).unwrap();
    }
    writer.flush().unwrap();
    add_tick(&writer, tick(3000, 3)).unwrap();
    assert_eq!(code(add_tick(&writer, tick(3000, 3))), ErrorCode::Internal);
    let far = TickSummary { tick: u64::MAX, ..tick(0, 3) };
    assert_eq!(code(add_tick(&writer, far)), ErrorCode::Internal);
    assert_eq!(writer.finish().unwrap().duration_ticks, 3001);
    let summary = store.read_summary(writer.id()).unwrap();
    for (asked, shown) in [(0, 2), (2, 2), (3, 3), (5, 3), (7, 7), (8, 7), (2999, 7), (3000, 3000)] {
        let wanted = TickSummary { tick: asked, ..tick(shown, 3) };
        assert_eq!(sorted(summary.at(asked).unwrap().unwrap()), sorted(wanted));
    }
}

/// Cut the files at chosen places and let the store recover them. The unit tests cut at every single byte.
#[test]
fn a_cut_recording_is_recovered() {
    let space = Space::new();
    let store = space.open();
    let id = recording(&store, "a", 100, 4).id;
    store.add_restart_point(id, 40, noise(9, 400)).unwrap();
    let folder = store.place(Part::Recordings).join(id.to_string());
    let whole = content(&folder);
    let info = String::from_utf8(whole[std::path::Path::new("info.json")].clone()).unwrap();
    let info = info.replace("\"finished\"", "\"recording\"");
    let mut lengths = BTreeSet::new();
    for part in 0..=20 {
        for (name, bytes) in &whole {
            fs::write(folder.join(name), &bytes[..bytes.len() * part / 20]).unwrap();
        }
        fs::write(folder.join("info.json"), &info).unwrap();
        let recovered = store.recover_recording(id).unwrap();
        assert_eq!(recovered.state, RecordingState::Recovered);
        let game = store.read_game(id).unwrap();
        let chunks = all_chunks(&game);
        assert_eq!(chunks, expected_chunks(100)[..chunks.len()]);
        let summary = store.read_summary(id).unwrap();
        let ticks = summary.at(0).unwrap().map_or(0, |_| recovered.duration_ticks);
        check_ticks(&summary, 0..ticks, 4);
        if !chunks.is_empty() {
            assert!(game.best_start(50).unwrap().is_some());
        }
        lengths.insert(recovered.duration_ticks);
    }
    // Every write that was complete is there: 25 ticks each.
    assert_eq!(
        lengths.into_iter().filter(|length| length % 25 == 0).collect::<Vec<_>>(),
        [0, 25, 50, 75, 100]
    );
}

#[test]
fn a_pack_is_kept_once_and_as_long_as_needed() {
    let space = Space::new();
    let store = space.open();
    let (a, b) = (recording(&store, "a", 3, 1).id, recording(&store, "b", 3, 1).id);
    let (pack, hash) = (noise(3, 700_000), PACKS[2]);
    let small = "d9298a10d1b0735837dc4bd85dac641b0f3cef27a47e5d53a54f2f3f5b2fcffa";
    store.need_pack(a, hash).unwrap();
    // In parts, with a break.
    let size = pack.len() as u64;
    assert_eq!(store.next_pack_part(hash).unwrap(), Some(0));
    assert_eq!(store.add_pack_part(hash, size, 0, &pack[..300_000]).unwrap(), Some(300_000));
    drop(store);
    let store = space.open();
    assert_eq!(store.next_pack_part(hash).unwrap(), Some(300_000));
    assert_eq!(store.add_pack_part(hash, size, 0, &pack[..9]).unwrap(), Some(300_000), "passed over");
    assert_eq!(code(store.open_pack(hash)), ErrorCode::Internal);
    assert_eq!(store.add_pack_part(hash, size, 300_000, &pack[300_000..]).unwrap(), None);
    assert_eq!(store.add_pack_part(hash, size, 0, &pack).unwrap(), None);
    // Twice for the other recording, and a second pack.
    store.need_pack(b, hash).unwrap();
    store.need_pack(b, hash).unwrap();
    add_pack(&store, b, small, b"other").unwrap();
    // Something else under this name is thrown away.
    let wrong = PACKS[0];
    assert_eq!(code(store.add_pack_part(wrong, 5, 0, b"wrong")), ErrorCode::Internal);
    assert_eq!(store.next_pack_part(wrong).unwrap(), Some(0));
    assert_eq!(code(store.need_pack(a, "../key")), ErrorCode::Internal);
    let packs = || fs::read_dir(space.folder().path().join("packs")).unwrap().count();
    assert_eq!(packs(), 2);
    assert_eq!(store.packs_of(b).unwrap(), [hash, small]);
    let mut read = Vec::new();
    std::io::Read::read_to_end(&mut store.open_pack(hash).unwrap(), &mut read).unwrap();
    assert!(read == pack);
    assert_eq!(code(store.open_pack("../settings.toml")), ErrorCode::Internal);

    store.trash_recording(b).unwrap();
    assert_eq!(packs(), 2);
    store.empty_trash().unwrap();
    assert_eq!(packs(), 1, "a still needs the first one");
    store.trash_recording(a).unwrap();
    store.empty_trash().unwrap();
    assert_eq!(packs(), 0);
}

#[test]
fn a_recording_from_a_newer_teseract_is_left_alone() {
    let space = Space::new();
    let store = space.open();
    let (old, new) = (recording(&store, "old", 3, 1).id, recording(&store, "new", 3, 1).id);
    let path = store.place(Part::Recordings).join(new.to_string()).join("info.json");
    let text = fs::read_to_string(&path).unwrap();
    let text = text
        .replace("\"format_version\":1", "\"format_version\":2,\"later\":true")
        .replace("finished", "resting");
    fs::write(&path, text).unwrap();
    assert_eq!(code(store.recording(new)), ErrorCode::Unsupported);
    assert_eq!(code(store.rename_recording(new, "x")), ErrorCode::Unsupported);
    let list = store.recordings().unwrap();
    assert_eq!(list.items.iter().map(|info| info.id).collect::<Vec<_>>(), [old]);
    assert_eq!(list.problems.len(), 1);
    assert!(list.problems[0].message(Language::Ko).contains("new"));
}

/// The largest step that the link takes is still read, and a busy place with a slow disk makes several blocks of the summary.
#[test]
fn what_is_as_large_as_it_can_be_comes_back() {
    let space = Space::new();
    let store = space.open();
    let mut writer = store.create_recording(new_recording("a")).unwrap();
    let id = writer.id();
    let large = Chunk { tick: 0, to_tick: 0, kind: ChunkKind::Start, data: vec![7; 256 << 20] };
    writer.add(0, StepData::Chunk(large)).unwrap();
    writer.flush().unwrap();
    // All in one write.
    let ticks: Vec<_> = (0..700).map(|now| (tick(now, 1000), Vec::new())).collect();
    writer.add(1, StepData::Ticks(ticks)).unwrap();
    writer.finish().unwrap();
    let start = store.read_game(id).unwrap().best_start(9).unwrap().unwrap();
    assert!(start.data.len() == 256 << 20 && start.data.iter().all(|byte| *byte == 7));
    let summary = store.read_summary(id).unwrap();
    for now in [0, 300, 699] {
        assert_eq!(summary.at(now).unwrap().unwrap().entities.len(), tick(now, 1000).entities.len());
    }
    assert_eq!(summary.gaps().unwrap(), []);
}

fn from_flashback() -> ImportedFrom {
    ImportedFrom {
        format: ForeignFormat::Flashback,
        mod_version: Some("0.50.0".into()),
        mc_version: "26.4".into(),
        file_name: "my trip.zip".into(),
        sha256: "ab".repeat(32),
        at: Timestamp::now(),
        without: Vec::new(),
    }
}

/// Everything in the folder of the recordings, by name.
fn names(space: &Space) -> Vec<String> {
    let folder = space.folder().path().join("recordings");
    std::fs::read_dir(folder).unwrap().map(|one| one.unwrap().file_name().into_string().unwrap()).collect()
}

#[test]
fn an_import_is_seen_only_when_it_is_complete() {
    let space = Space::new();
    let store = space.open();
    let new = new_recording("trip");
    let id = new.id;
    let mut writer = store.begin_import(new, from_flashback()).unwrap();
    writer
        .add(0, StepData::Chunk(Chunk { tick: 0, to_tick: 0, kind: ChunkKind::Start, data: vec![1; 100] }))
        .unwrap();
    assert!(store.recordings().unwrap().items.is_empty());
    assert!(store.interrupted_recordings().unwrap().is_empty());
    // Too early.
    assert!(store.publish_import(id, Vec::new(), Vec::new()).is_err());
    // Its files are open, although it is not in the list.
    let moved = store.move_part(Part::Recordings, Some(&space.outside("other")), |_, _| ());
    assert_eq!(moved.unwrap_err().code(), ErrorCode::RecordingActive);
    writer.finish().unwrap();
    drop(writer);
    let left = vec![NotBrought { what: LeftBehind::Packets, count: 3 }];
    let marker = |tick| Marker {
        id: MarkerId::random(),
        tick,
        label: Some(" here ".to_owned()),
        color: Color::default(),
    };
    store.publish_import(id, left.clone(), vec![marker(9_999), marker(0)]).unwrap();
    let info = store.recording(id).unwrap();
    assert_eq!(info.imported_from.unwrap().without, left);
    // One behind the end is left out.
    let markers: Vec<_> = info.markers.iter().map(|one| (one.tick, one.label.as_deref())).collect();
    assert_eq!(markers, [(0, Some("here"))]);
    assert_eq!((info.state, names(&space)), (RecordingState::Finished, vec![id.to_string()]));
    assert_eq!(store.read_game(id).unwrap().starts().len(), 1);
    // From here on nothing but the trash takes it away.
    store.drop_import(id);
    assert!(store.recording(id).is_ok());
}

#[test]
fn nothing_is_left_of_an_import_that_was_not_finished() {
    let space = Space::new();
    let store = space.open();
    let new = new_recording("trip");
    let id = new.id;
    drop(store.begin_import(new, from_flashback()).unwrap());
    store.drop_import(id);
    assert_eq!((names(&space), store.recording(id).is_err()), (Vec::<String>::new(), true));
    // The core dies in the middle.
    drop(store.begin_import(new_recording("trip"), from_flashback()).unwrap());
    assert_eq!(names(&space).len(), 1);
    drop(store);
    let store = space.open();
    assert_eq!((names(&space), store.recordings().unwrap().items.len()), (Vec::<String>::new(), 0));
}
