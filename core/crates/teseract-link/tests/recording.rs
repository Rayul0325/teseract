//! A recording arrives once and whole, wherever the link breaks and whoever dies.
#![allow(clippy::unwrap_used, clippy::panic, clippy::expect_used)]

mod common;

use std::fs;
use std::io::BufReader;
use std::path::Path;
use std::process::{Child, Command};
use std::sync::atomic::Ordering;
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

use common::*;
use proptest::prelude::*;
use teseract_core::{Actor, ClientId, ClientRole, RecordingId, RecordingState};
use teseract_link::*;

const WAIT: Duration = Duration::from_secs(60);

/// What a core keeps on its disk and what it only has in memory. Every step is kept as its tick and body.
#[derive(Default)]
struct PretendCore {
    inbox: Inbox,
    kept: Vec<(u64, Vec<u8>)>,
    /// How many of `kept` are on the disk, and the number of the step after them.
    saved: (usize, u64),
}

/// The tests number their steps by tick.
fn tick_of(event: &RecordingEvent) -> u64 {
    match event {
        RecordingEvent::Started { .. } => 0,
        RecordingEvent::Packets { from_tick: tick, .. } | RecordingEvent::Stopped { tick, .. } => *tick,
        other => panic!("{other:?}"),
    }
}

impl PretendCore {
    fn hear(&mut self, from: ClientId, head: &[u8], body: Vec<u8>) -> Option<Ack> {
        let Ok(Decoded::Known(ToCore::Recording { recording_id, seq, event })) = Decoded::read(head) else {
            panic!("unreadable")
        };
        match self.inbox.arrived(from, recording_id, seq, event, body) {
            Arrival::New(event, body) => {
                self.kept.push((tick_of(&event), body));
                None
            }
            Arrival::Piece | Arrival::Duplicate => None,
            Arrival::Gap(ack) => Some(ack),
            other => panic!("{other:?}"),
        }
    }

    fn save(&mut self, id: RecordingId) -> Option<Ack> {
        let next = self.inbox.next(id)?;
        self.saved = (self.kept.len(), next);
        // Even a careless core never gets an answer in the middle of a body.
        let ack = self.inbox.saved(id, next + 1)?;
        assert_eq!(ack.next, next);
        Some(ack)
    }

    /// Everything that was not on the disk is lost.
    fn die(&mut self, id: RecordingId, now: Instant) {
        self.kept.truncate(self.saved.0);
        self.inbox = Inbox::default();
        if self.saved.1 > 0 {
            self.inbox.restore(id, self.saved.1, now);
        }
    }
}

#[derive(Debug, Clone)]
enum Turn {
    Push(usize),
    /// This many steps go out; the link breaks after this many bytes of them.
    Send(usize, Option<usize>),
    Save,
    /// The acknowledgement gets lost with the link.
    SaveAndBreak,
    CoreDies,
}

fn turns() -> impl Strategy<Value = Vec<Turn>> {
    let turn = prop_oneof![
        4 => (0_usize..200).prop_map(Turn::Push),
        3 => (1_usize..6).prop_map(|n| Turn::Send(n, None)),
        3 => (1_usize..6, 0_usize..900).prop_map(|(n, cut)| Turn::Send(n, Some(cut))),
        2 => Just(Turn::Save),
        1 => Just(Turn::SaveAndBreak),
        1 => Just(Turn::CoreDies),
    ];
    prop::collection::vec(turn, 0..80)
}

proptest! {
    #![proptest_config(ProptestConfig::with_cases(600))]

    /// The link is cut at any byte, in any order with saving and dying.
    #[test]
    fn nothing_is_lost_or_doubled(turns in turns()) {
        let (id, me, now) = (RecordingId::random(), ClientId::random(), Instant::now());
        let mut outbox = Outbox::new(id, usize::MAX).with_pieces_of(50);
        let mut core = PretendCore::default();
        let mut pushed = 0;
        outbox.push(started(), body_of(0, 10), 0).unwrap();
        let reconnect = |outbox: &mut Outbox, core: &mut PretendCore| {
            core.inbox.link_lost(me, now);
            let ack = match core.inbox.continues(me, id) {
                Continue::From(ack) => ack,
                Continue::Unknown => Inbox::from_the_start(id),
                Continue::Ended => panic!("ended"),
            };
            outbox.reconnected(ack.next);
        };
        for turn in turns {
            match turn {
                Turn::Push(size) => {
                    pushed += 1;
                    outbox.push(packets(pushed), body_of(pushed, size), 0).unwrap();
                }
                Turn::Send(steps, cut) => {
                    let mut wire = Vec::new();
                    for _ in 0..steps {
                        let Some((step, body)) = outbox.next_unsent() else { break };
                        write_frame(&mut wire, &serde_json::to_vec(&step).unwrap(), &body).unwrap();
                    }
                    let end = cut.unwrap_or(usize::MAX).min(wire.len());
                    let mut from = &wire[..end];
                    while let Ok(Some((head, body))) = read_frame(&mut from, LIMITS) {
                        prop_assert!(core.hear(me, &head, body).is_none(), "no gap without a break");
                    }
                    if cut.is_some() {
                        reconnect(&mut outbox, &mut core);
                    }
                }
                Turn::Save => {
                    if let Some(ack) = core.save(id) {
                        outbox.acked(ack.next, ack.resend);
                    }
                }
                Turn::SaveAndBreak => {
                    core.save(id);
                    reconnect(&mut outbox, &mut core);
                }
                Turn::CoreDies => {
                    core.die(id, now);
                    reconnect(&mut outbox, &mut core);
                }
            }
        }
        reconnect(&mut outbox, &mut core);
        while let Some((step, body)) = outbox.next_unsent() {
            core.hear(me, &serde_json::to_vec(&step).unwrap(), body);
        }
        prop_assert_eq!(core.kept.len() as u64, pushed + 1);
        for (place, (tick, body)) in core.kept.iter().enumerate() {
            prop_assert_eq!(*tick, place as u64);
            prop_assert_eq!(body, &body_of(*tick, body.len()));
        }
    }
}

/// A recording with `Started` and `steps` more, all complete.
fn begun(steps: u64) -> (Inbox, ClientId, RecordingId) {
    let (id, me) = (RecordingId::random(), ClientId::random());
    let mut inbox = Inbox::default();
    assert!(matches!(inbox.arrived(me, id, 0, started(), Vec::new()), Arrival::New(..)));
    for step in 1..=steps {
        assert!(matches!(inbox.arrived(me, id, step, packets(step), Vec::new()), Arrival::New(..)));
    }
    (inbox, me, id)
}

#[test]
fn a_gap_is_asked_for_once() {
    let (mut inbox, me, id) = begun(1);
    inbox.saved(id, 1);
    let mut hear = |seq| inbox.arrived(me, id, seq, packets(seq), Vec::new());
    assert_eq!(hear(3), Arrival::Gap(Ack { recording_id: id, next: 1, resend: true }));
    assert_eq!(hear(4), Arrival::Duplicate);
    // The game goes back to 1.
    assert_eq!(hear(1), Arrival::Duplicate);
    for seq in 2..6 {
        assert!(matches!(hear(seq), Arrival::New(..)));
    }
    assert_eq!(inbox.next(id), Some(6));
}

#[test]
fn a_step_the_game_does_not_have_ends_the_recording() {
    let (mut inbox, me, id) = begun(1);
    let mut hear = |seq| inbox.arrived(me, id, seq, packets(seq), Vec::new());
    assert!(matches!(hear(3), Arrival::Gap(_)));
    for seq in [0, 1] {
        assert_eq!(hear(seq), Arrival::Duplicate);
    }
    assert_eq!(hear(3), Arrival::GiveUp);
    // What was still on its way is ignored, and nothing waits any more.
    assert_eq!(hear(4), Arrival::Duplicate);
    assert_eq!(inbox.continues(me, id), Continue::Ended);
    assert_eq!(inbox.overdue(Instant::now() + 2 * WAIT, WAIT), []);
}

#[test]
fn an_unusable_step_ends_the_recording_and_keeps_what_came_before() {
    let bad = |kind: &str, recording_id| BadMessage {
        kind: kind.to_owned(),
        recording_id,
        ..BadMessage::default()
    };
    // With its id, without, and with a head that cannot be read at all.
    for (kind, named) in [("recording", true), ("recording", false), ("", false)] {
        let (mut inbox, me, id) = begun(5);
        let stranger = ClientId::random();
        let message = bad(kind, named.then_some(id));
        assert_eq!(inbox.bad_message(me, &bad("tool_call", None)), []);
        assert_eq!(inbox.bad_message(stranger, &message), []);
        assert_eq!(inbox.next(id), Some(6));
        assert_eq!(inbox.bad_message(me, &message), [id]);
        assert_eq!(inbox.bad_message(me, &message), [], "it is told once");
        // `stopped` was right behind it.
        assert_eq!(inbox.arrived(me, id, 7, stopped(7), Vec::new()), Arrival::Duplicate);
        assert_eq!(inbox.continues(me, id), Continue::Ended);
    }
    let (mut inbox, _, id) = begun(1);
    assert_eq!(inbox.refuse(id), Some(id));
    assert_eq!(inbox.refuse(id), None);
}

#[test]
fn a_game_that_leaves_ends_what_it_did_not_finish() {
    let (mut inbox, me, id) = begun(2);
    let other = RecordingId::random();
    let friend = ClientId::random();
    inbox.arrived(friend, other, 0, started(), Vec::new());
    assert_eq!(inbox.left(me), [id]);
    assert_eq!(inbox.left(me), []);
    assert_eq!(inbox.next(other), Some(1));
    // A finished one is not touched.
    inbox.arrived(friend, other, 1, stopped(9), Vec::new());
    assert_eq!(inbox.closed(other), Some(Ack { recording_id: other, next: 2, resend: false }));
    assert_eq!(inbox.left(friend), []);
}

/// The last step is here but still being saved on another thread. Nothing that happens meanwhile may turn a
/// complete recording into a recovered one.
#[test]
fn a_recording_whose_last_step_arrived_only_waits_for_the_disk() {
    let cancelled = RecordingEvent::Cancelled { tick: 3, by: Actor::Human };
    for last in [stopped(3), cancelled] {
        let (mut inbox, me, id) = begun(2);
        assert!(matches!(inbox.arrived(me, id, 3, last, Vec::new()), Arrival::New(..)));
        let bad = |kind: &str, recording_id| BadMessage {
            kind: kind.to_owned(),
            recording_id,
            ..BadMessage::default()
        };
        for bad in [bad("", None), bad("recording", None), bad("recording", Some(id))] {
            assert_eq!(inbox.bad_message(me, &bad), []);
        }
        // Nothing can follow, so nothing is missing either.
        for seq in [4, 9] {
            assert_eq!(inbox.arrived(me, id, seq, packets(seq), Vec::new()), Arrival::Duplicate);
        }
        assert_eq!(inbox.left(me), []);
        let now = Instant::now();
        inbox.link_lost(me, now);
        // Or the core would wake up for it again and again.
        assert_eq!(inbox.next_check(WAIT), None);
        assert_eq!(inbox.overdue(now + 2 * WAIT, WAIT), []);
        // The game may come back and ask before the disk is done.
        let ack = Ack { recording_id: id, next: 0, resend: false };
        assert_eq!(inbox.continues(me, id), Continue::From(ack));
        assert_eq!(inbox.closed(id), Some(Ack { next: 4, ..ack }));
        assert_eq!(inbox.continues(me, id), Continue::Ended);

        // Only the program itself can still give it up, for example when the disk does not take the end.
        let (mut inbox, me, id) = begun(2);
        inbox.arrived(me, id, 3, stopped(3), Vec::new());
        assert_eq!(inbox.refuse(id), Some(id));
    }
}

#[test]
fn a_body_in_pieces_is_whole_or_not_there() {
    let state = |tick, more| RecordingEvent::StartState { tick, more };
    let (mut inbox, me, id) = begun(0);
    let mut hear = |seq, event, body: &[u8]| {
        let arrival = inbox.arrived(me, id, seq, event, body.to_vec());
        (arrival, inbox.saved(id, u64::MAX).unwrap().next)
    };
    assert_eq!(hear(1, state(0, true), &[1]), (Arrival::Piece, 1));
    assert_eq!(hear(2, state(0, true), &[2]), (Arrival::Piece, 1));
    assert_eq!(hear(3, state(0, false), &[3]), (Arrival::New(state(0, false), vec![1, 2, 3]), 4));
    // The last piece never comes: the game gave up in the middle.
    assert_eq!(hear(4, state(50, true), &[4]), (Arrival::Piece, 4));
    let end = RecordingEvent::Stopped { tick: 50, by: Actor::Human, complete: false };
    assert_eq!(hear(5, end.clone(), &[]), (Arrival::New(end, Vec::new()), 6));

    // Another tick is another body, also without an end in between.
    let (mut inbox, me, id) = begun(0);
    inbox.arrived(me, id, 1, state(0, true), vec![1]);
    let next = inbox.arrived(me, id, 2, state(9, false), vec![2]);
    assert_eq!(next, Arrival::New(state(9, false), vec![2]));
}

#[test]
fn large_bodies_are_cut_without_anything_in_between() {
    let mut outbox = Outbox::new(RecordingId::random(), usize::MAX);
    let body = vec![5; 2 * PIECE + 1];
    outbox.push(RecordingEvent::StartState { tick: 7, more: false }, body, 7).unwrap();
    outbox.push(packets(7), vec![0; PIECE], 7).unwrap();
    let mut pieces = Vec::new();
    while let Some((ToCore::Recording { event, .. }, body)) = outbox.next_unsent() {
        pieces.push((event.more(), body.len()));
    }
    assert_eq!(pieces, [(true, PIECE), (true, PIECE), (false, 1), (false, PIECE)]);
}

/// The core refuses for good while `stopped` is already waiting behind the bad step.
#[test]
fn the_game_hears_that_its_recording_ended() {
    let mut outbox = Outbox::new(RecordingId::random(), usize::MAX);
    outbox.push(started(), Vec::new(), 0).unwrap();
    outbox.push(packets(1), Vec::new(), 1).unwrap();
    outbox.ended();
    assert!(outbox.is_done() && outbox.bytes() == 0);
    outbox.push(packets(2), Vec::new(), 2).unwrap();
    assert!(outbox.next_unsent().is_none());
}

#[test]
fn restart_points_lie_between_two_bodies() {
    // Packets and own actions of the same second, then one that is longer than the others.
    let ticks =
        RestartTicks::new(&[(0, 19), (0, 19), (20, 39), (20, 39), (40, 99), (40, 59), (60, 99), (100, 119)]);
    let allowed: Vec<u64> = (0..200).filter(|tick| ticks.allows(*tick)).collect();
    assert_eq!(allowed, [0, 20, 40, 100]);
    let missing = |step, has: &[u64]| ticks.missing(step, &has.iter().copied().collect());
    assert_eq!(missing(30, &[]), [40, 100]);
    assert_eq!(missing(1, &[]), [20, 40, 100]);
    // Whatever is there already counts, wherever it is.
    assert_eq!(missing(30, &[0, 40]), [100]);
    assert_eq!(missing(30, &[0, 33, 70]), [100]);
    assert_eq!(missing(30, &[0, 33, 70, 101]), [0; 0]);
    assert_eq!(missing(30, &[10, 500]), [40, 100]);
    // Something of an earlier tick comes late: going on from 20 would play 10 to 19 twice, or lose them.
    let late = RestartTicks::new(&[(0, 9), (20, 29), (10, 19), (30, 39)]);
    assert_eq!((0..50).filter(|tick| late.allows(*tick)).collect::<Vec<_>>(), [0, 30]);
    assert!(!RestartTicks::new(&[]).allows(0));

    let order = |wanted: &[u64]| RestartIntake::new(&ticks, wanted.to_vec());
    assert!(matches!(order(&[20, 50]), Err(LinkError::BadMessage(_))));
    let (mut intake, sent) = order(&[100, 20, 20]).unwrap();
    assert_eq!(sent, [20, 100]);
    assert!(intake.take(610, false, &[]).is_err());
    assert_eq!(intake.take(20, true, &[1]).unwrap(), None);
    assert!(intake.take(100, false, &[]).is_err(), "the other one is not complete");
    assert_eq!(intake.take(20, false, &[2]).unwrap(), Some((20, vec![1, 2])));
    assert!(intake.take(20, false, &[2]).is_err(), "it is here already");
    assert_eq!(intake.take(100, false, &[3]).unwrap(), Some((100, vec![3])));
    assert!(intake.is_complete() && intake.take(100, false, &[]).is_err());
}

proptest! {
    /// Whatever the ranges are: from an allowed tick on, every later tick is played whole and none twice.
    #[test]
    fn a_jump_loses_no_ticks(ranges in prop::collection::vec((0_u64..60, 0_u64..8), 0..12)) {
        let ranges: Vec<_> = ranges.into_iter().map(|(from, more)| (from, from + more)).collect();
        let ticks = RestartTicks::new(&ranges);
        for tick in 0..70 {
            let next = ranges.iter().position(|(from, _)| *from >= tick);
            let clean = next.is_some_and(|next| {
                ranges[next].0 == tick
                    && ranges[..next].iter().all(|(_, to)| *to < tick)
                    && ranges[next..].iter().all(|(from, _)| *from >= tick)
            });
            prop_assert_eq!(ticks.allows(tick), clean, "tick {} of {:?}", tick, ranges);
        }
    }
}

#[test]
fn a_full_outbox_ends_the_recording_without_a_hole() {
    let mut outbox = Outbox::new(RecordingId::random(), 10_000);
    outbox.push(started(), Vec::new(), 0).unwrap();
    let mut tick = 0;
    while outbox.push(packets(tick), vec![0; 1000], tick).is_ok() {
        tick += 1;
    }
    assert!((5..10).contains(&tick) && outbox.bytes() <= 10_000 + 256, "{tick}");
    outbox.push(packets(99), Vec::new(), 99).unwrap();
    let mut steps = Vec::new();
    while let Some((ToCore::Recording { seq, event, .. }, _)) = outbox.next_unsent() {
        steps.push((seq, event));
    }
    let (last, event) = steps.last().unwrap();
    assert_eq!(*last, tick + 1);
    assert_eq!(*event, RecordingEvent::Stopped { tick, by: Actor::Human, complete: false });
    assert_eq!(event.new_state(), Some(RecordingState::Recovered));
    assert!(!outbox.is_done());
    outbox.acked(last + 1, false);
    assert!(outbox.is_done() && outbox.bytes() == 0);
}

#[test]
fn a_recording_waits_60_seconds_for_its_game() {
    let (id, other) = (RecordingId::random(), RecordingId::random());
    let (me, stranger) = (ClientId::random(), ClientId::random());
    let start = Instant::now();
    let after = |seconds| start + Duration::from_secs(seconds);
    let mut inbox = Inbox::default();
    inbox.arrived(me, id, 0, started(), Vec::new());
    inbox.arrived(stranger, other, 0, started(), Vec::new());
    assert_eq!(inbox.next_check(WAIT), None);
    assert_eq!(inbox.overdue(after(900), WAIT), []);

    inbox.link_lost(me, start);
    // A second notice does not start the time again.
    inbox.link_lost(me, after(30));
    assert_eq!(inbox.next_check(WAIT), Some(after(60)));
    assert_eq!(inbox.overdue(after(59), WAIT), []);
    assert_eq!(inbox.continues(stranger, id), Continue::Ended);
    let from = |recording_id, next| Continue::From(Ack { recording_id, next, resend: false });
    assert_eq!(inbox.continues(me, id), from(id, 0));
    assert_eq!(inbox.overdue(after(900), WAIT), []);

    inbox.link_lost(me, after(100));
    assert_eq!(inbox.overdue(after(160), WAIT), [id]);
    assert_eq!(inbox.continues(me, id), Continue::Ended);
    assert_eq!(inbox.arrived(me, id, 1, packets(1), Vec::new()), Arrival::Duplicate);

    // After a restart of the core it waits just as long, and the game is known by the recording it has.
    let mut inbox = Inbox::default();
    assert_eq!(inbox.continues(me, id), Continue::Unknown);
    assert_eq!(inbox.arrived(me, id, 1, packets(1), Vec::new()), Arrival::Unknown);
    inbox.restore(id, 7, after(200));
    assert_eq!(inbox.overdue(after(259), WAIT), []);
    assert_eq!(inbox.continues(me, id), from(id, 7));
    assert_eq!(inbox.continues(stranger, id), Continue::Ended);
}

/// The other half of `Recorder`: keeps everything in memory and answers like the real core.
fn keeping_core(kept: &Arc<Mutex<PretendCore>>, save_every: u64) -> Arc<Core> {
    let (kept, late) = (Arc::clone(kept), Arc::clone(kept));
    Arc::new(Core {
        answer: Some(Box::new(move |game, message, body| {
            let mut core = kept.lock().unwrap();
            let answer: Option<ToGame> = match message {
                ToCore::RecordingContinue { recording_id: id } => {
                    Some(match core.inbox.continues(game.id(), *id) {
                        Continue::From(ack) => ack.into(),
                        Continue::Unknown => Inbox::from_the_start(*id).into(),
                        Continue::Ended => Inbox::ended(*id, RecordingState::Finished),
                    })
                }
                ToCore::Recording { recording_id: id, seq, event } => {
                    let gap = core.hear(game.id(), &serde_json::to_vec(message).unwrap(), body.to_vec());
                    assert_eq!(gap, None);
                    if event.is_last() {
                        core.inbox.closed(*id).map(ToGame::from)
                    } else if seq % save_every == 0 {
                        core.save(*id).map(ToGame::from)
                    } else {
                        None
                    }
                }
                ToCore::Goodbye { .. } => {
                    assert_eq!(core.inbox.left(game.id()), []);
                    None
                }
                _ => None,
            };
            if let Some(answer) = answer {
                let _ = game.send(&answer, Vec::new());
            }
        })),
        bad: Some(Box::new(move |game, bad| {
            for id in late.lock().unwrap().inbox.bad_message(game.id(), bad) {
                let _ = game.send(&Inbox::ended(id, RecordingState::Recovered), Vec::new());
            }
        })),
        ..Core::default()
    })
}

/// Real links, cut at random moments from both ends.
#[test]
fn a_cut_link_leaves_no_trace_in_the_recording() {
    let data = tempfile::tempdir().unwrap();
    let kept = Arc::<Mutex<PretendCore>>::default();
    let core = keeping_core(&kept, 7);
    let server = core.start(data.path());
    let mut recorder = Recorder::start(data.path(), hello(ClientRole::Main), usize::MAX);
    recorder.push(started(), body_of(0, 10), 0).unwrap();
    for step in 1..=600 {
        let size = body_of(step, 2).iter().map(|byte| usize::from(*byte)).product::<usize>() * 3;
        recorder.push(packets(step), body_of(step, size), step).unwrap();
        match step % 40 {
            10 => server.games().iter().for_each(|game| game.link().close()),
            30 => drop(recorder.present.lock().unwrap().as_ref().map(|link| link.close())),
            _ => thread::sleep(Duration::from_millis(1)),
        }
    }
    recorder.push(stopped(601), body_of(601, 10), 601).unwrap();
    recorder.wait_done();
    assert!(recorder.links.load(Ordering::SeqCst) > 10, "it was hardly ever cut");
    check(&kept.lock().unwrap().kept, 602);
}

/// The game quits the moment its last step is out, without waiting for an answer. A slow core writes its answers
/// into a link that is gone, and still takes in every step.
#[test]
fn the_end_of_a_recording_survives_the_game_quitting() {
    let data = tempfile::tempdir().unwrap();
    let kept = Arc::<Mutex<PretendCore>>::default();
    let inner = keeping_core(&kept, 1);
    let core = Core::answering(move |game, message, body| {
        thread::sleep(Duration::from_micros(500));
        inner.answer.as_ref().unwrap()(game, message, body);
        // More than the system keeps for a game that does not read.
        let _ = game.send(&ToGame::LibraryChanged { what: Library::Recordings }, vec![0; 100_000]);
    });
    let _server = core.start(data.path());
    let me = hello(ClientRole::Main);
    let game = connect(data.path(), &me);
    let mut outbox = Outbox::new(RecordingId::random(), usize::MAX);
    outbox.push(started(), Vec::new(), 0).unwrap();
    for tick in 1..200 {
        outbox.push(packets(tick), body_of(tick, 900), tick).unwrap();
    }
    outbox.push(stopped(200), Vec::new(), 200).unwrap();
    while let Some((step, body)) = outbox.next_unsent() {
        game.link().send(&step, body).unwrap();
    }
    game.link().finish(LONG);
    core.wait("the game to go", |heard| *heard == Heard::Gone(me.client_id));
    check(&kept.lock().unwrap().kept, 201);
}

/// A step nobody can read, with `stopped` behind it, and a last step that is broken itself.
#[test]
fn a_broken_step_does_not_leave_the_recording_open() {
    let broken = [
        (r#""event":"packets","from_tick":6"#, true),
        (r#""event":"stopped","tick":6"#, false),
        (r#""event":"from_the_future""#, true),
    ];
    for (step, more) in broken {
        let data = tempfile::tempdir().unwrap();
        let kept = Arc::<Mutex<PretendCore>>::default();
        let core = keeping_core(&kept, 1);
        let _server = core.start(data.path());
        let game = connect(data.path(), &hello(ClientRole::Main));
        let id = RecordingId::random();
        let mut outbox = Outbox::new(id, usize::MAX);
        outbox.push(started(), Vec::new(), 0).unwrap();
        for tick in 1..6 {
            outbox.push(packets(tick), body_of(tick, 90), tick).unwrap();
        }
        while let Some((step, body)) = outbox.next_unsent() {
            game.link().send(&step, body).unwrap();
        }
        let head = format!(r#"{{"type":"recording","recording_id":"{id}","seq":6,{step}}}"#);
        game.link().send_head(head.into_bytes(), Vec::new()).unwrap();
        if more {
            let last = ToCore::Recording { recording_id: id, seq: 7, event: stopped(7) };
            game.link().send(&last, Vec::new()).unwrap();
        }
        let state = loop {
            if let ToGame::RecordingEnded { recording_id, state } = game.receive().unwrap().0 {
                assert_eq!(recording_id, id);
                break state;
            }
        };
        assert_eq!(state, RecordingState::Recovered);
        check(&kept.lock().unwrap().kept, 6);
    }
}

fn check(steps: &[(u64, Vec<u8>)], expected: usize) {
    assert_eq!(steps.len(), expected);
    for (place, (seq, body)) in steps.iter().enumerate() {
        assert_eq!(*seq, place as u64);
        assert!(*body == body_of(*seq, body.len()), "step {seq} is damaged");
    }
}

struct StandIn(Child);

impl Drop for StandIn {
    fn drop(&mut self) {
        let _ = self.0.kill();
        let _ = self.0.wait();
    }
}

fn stand_in(data: &Path, out: &Path, script: &Path) -> StandIn {
    let program = Command::new(env!("CARGO_BIN_EXE_teseract-stand-in-core"))
        .arg("--data")
        .arg(data)
        .arg("--out")
        .arg(out)
        .arg("--script")
        .arg(script)
        .spawn()
        .unwrap();
    StandIn(program)
}

/// The core is killed three times while a recording runs: by its script, by the control file, by the system.
#[test]
fn a_core_that_dies_during_a_recording_loses_nothing() {
    let folder = tempfile::tempdir().unwrap();
    let (data, out, script) =
        (folder.path().join("data"), folder.path().join("out"), folder.path().join("script.json"));
    fs::write(
        &script,
        r#"{"ack_every": 5, "rules": [{"on": "recording", "where": {"seq": 40}, "times": 1, "do": ["die"]}]}"#,
    )
    .unwrap();
    let mut core = stand_in(&data, &out, &script);
    let mut recorder = Recorder::start(&data, hello(ClientRole::Main), usize::MAX);
    recorder.push(started(), body_of(0, 10), 0).unwrap();
    for step in 1..300 {
        recorder.push(packets(step), body_of(step, 3000), step).unwrap();
        thread::sleep(Duration::from_millis(1));
        if step == 60 {
            assert_eq!(core.0.wait().unwrap().code(), Some(9));
            core = stand_in(&data, &out, &script);
        }
        if step == 150 {
            wait_for("a link", || (recorder.links.load(Ordering::SeqCst) >= 2).then_some(()));
            fs::write(out.join("control.jsonl"), "\"die\"\n").unwrap();
            assert_eq!(core.0.wait().unwrap().code(), Some(9));
            fs::remove_file(out.join("control.jsonl")).unwrap();
            core = stand_in(&data, &out, &script);
        }
        if step == 220 {
            wait_for("a link", || (recorder.links.load(Ordering::SeqCst) >= 3).then_some(()));
            core.0.kill().unwrap();
            core.0.wait().unwrap();
            core = stand_in(&data, &out, &script);
        }
    }
    recorder.push(stopped(300), body_of(300, 10), 300).unwrap();
    recorder.wait_done();
    fs::write(out.join("control.jsonl"), "\"stop\"\n").unwrap();
    assert!(core.0.wait().unwrap().success());

    let id = recorder.outbox.lock().unwrap().recording_id();
    let mut file = BufReader::new(fs::File::open(out.join(format!("recording-{id}.steps"))).unwrap());
    let mut steps = Vec::new();
    while let Some((head, body)) = read_frame(&mut file, LIMITS).unwrap() {
        let Ok(Decoded::Known(ToCore::Recording { event, .. })) = Decoded::read(&head) else { panic!() };
        steps.push((tick_of(&event), body));
    }
    check(&steps, 301);
    let log = fs::read_to_string(out.join("received.jsonl")).unwrap();
    assert_eq!(log.matches("\"what\":\"died\"").count(), 2);
}

/// The stand-in ends recordings by the same rules, and puts pieces together.
#[test]
fn the_stand_in_core_ends_a_recording_honestly() {
    let folder = tempfile::tempdir().unwrap();
    let (data, out, script) =
        (folder.path().join("data"), folder.path().join("out"), folder.path().join("script.json"));
    fs::write(&script, "{}").unwrap();
    let _core = stand_in(&data, &out, &script);
    let place = LinkPlace::new(&data);
    let meet = |me: &Hello| wait_for("the core", || GameLink::connect(&place, me, LONG).ok()).0;
    let send = |game: &GameLink, outbox: &mut Outbox| {
        while let Some((step, body)) = outbox.next_unsent() {
            game.link().send(&step, body).unwrap();
        }
    };
    let ended = |game: &GameLink| loop {
        match game.receive().unwrap().0 {
            ToGame::RecordingEnded { state, .. } => break state,
            ToGame::RecordingAck { resend, .. } => assert!(!resend),
            other => panic!("{other:?}"),
        }
    };
    let me = hello(ClientRole::Main);
    let recovered = |id| out.join(format!("recording-{id}.recovered")).exists();

    // It says goodbye in the middle of a body.
    let game = meet(&me);
    let first = RecordingId::random();
    let mut outbox = Outbox::new(first, usize::MAX);
    outbox.push(started(), Vec::new(), 0).unwrap();
    outbox.push(packets(1), body_of(1, 3 * PIECE), 1).unwrap();
    send(&game, &mut outbox);
    let half = RecordingEvent::StartState { tick: 2, more: true };
    game.link().send(&ToCore::Recording { recording_id: first, seq: 4, event: half }, vec![9]).unwrap();
    game.link().send(&ToCore::Goodbye { reason: GoodbyeReason::Closing }, Vec::new()).unwrap();
    while game.receive().is_ok() {}
    wait_for("the end", || recovered(first).then_some(()));
    let bytes = fs::read(out.join(format!("recording-{first}.steps"))).unwrap();
    let mut from = bytes.as_slice();
    let mut kept = Vec::new();
    while let Some((head, body)) = read_frame(&mut from, LIMITS).unwrap() {
        let Ok(Decoded::Known(ToCore::Recording { event, .. })) = Decoded::read(&head) else { panic!() };
        kept.push((tick_of(&event), body));
    }
    assert_eq!(kept.len(), 2, "the half body is not there");
    assert!(kept[1] == (1, body_of(1, 3 * PIECE)));

    // The same game later, with a step nobody can read.
    let game = meet(&me);
    game.link().send(&ToCore::RecordingContinue { recording_id: first }, Vec::new()).unwrap();
    assert_eq!(ended(&game), RecordingState::Recovered);
    let second = RecordingId::random();
    let mut outbox = Outbox::new(second, usize::MAX);
    outbox.push(started(), Vec::new(), 0).unwrap();
    send(&game, &mut outbox);
    let broken = format!(r#"{{"type":"recording","recording_id":"{second}","seq":1,"event":"stopped"}}"#);
    game.link().send_head(broken.into_bytes(), Vec::new()).unwrap();
    assert_eq!(ended(&game), RecordingState::Recovered);
    assert!(recovered(second));
}
