use super::*;

const LINE: &str = "26.4";
const OPENGL: Option<Graphics> = Some(Graphics::Opengl);
const VULKAN: Option<Graphics> = Some(Graphics::Vulkan);

fn seconds(seconds: u64) -> Duration {
    Duration::from_secs(seconds)
}

/// Plays the outside world: a clock, free memory, and games that do what the test says.
struct World {
    plan: Plan,
    now: Duration,
    /// In bytes, before any background game.
    memory: u64,
    /// All that the computer has.
    all: u64,
    /// What a game takes once it draws.
    used: HashMap<ClientId, u64>,
    done: Vec<Do>,
    wake: Option<Duration>,
}

impl World {
    fn new(most: usize, memory_gb: f64) -> Self {
        let limits = WorkerLimits { most, ..WorkerLimits::default() };
        Self {
            plan: Plan::new(limits),
            now: seconds(1000),
            memory: (memory_gb * GB) as u64,
            all: (1000.0 * GB) as u64,
            used: HashMap::new(),
            done: Vec::new(),
            wake: None,
        }
    }

    /// Steps until nothing more happens, and gives what was decided.
    fn step(&mut self) -> Vec<Do> {
        let mut all = Vec::new();
        for _ in 0..20 {
            let free = self.memory - self.used.values().sum::<u64>().min(self.memory);
            let mut step = self.plan.step(self.now, None);
            all.append(&mut step.todo);
            if step.measure {
                let again = self.plan.step(self.now, Some(Measured { free, all: self.all }));
                assert!(!again.measure);
                all.extend(again.todo);
                step.wake = again.wake;
            }
            self.wake = step.wake;
            for todo in &all {
                if let Do::Grant { id, .. } = todo {
                    self.used.insert(*id, (4.0 * GB) as u64);
                }
            }
        }
        self.done.extend(all.iter().cloned());
        all
    }

    fn pass(&mut self, time: Duration) -> Vec<Do> {
        let until = self.now + time;
        let mut all = self.step();
        // Only wakes up when the plan asked for it, as in the real program.
        while let Some(wake) = self.wake.filter(|wake| *wake <= until) {
            assert!(wake >= self.now, "a wake-up in the past");
            let stuck = wake == self.now;
            self.now = wake;
            let new = self.step();
            assert!(!(stuck && new.is_empty()), "wakes up again and again for nothing");
            all.extend(new);
        }
        self.now = until;
        all.extend(self.step());
        all
    }

    fn ask(&mut self, work: Work, who: &str) -> TicketId {
        self.ask_for(work, who, "26.4.1", RecordingId::random())
    }

    fn ask_for(&mut self, work: Work, who: &str, version: &str, recording: RecordingId) -> TicketId {
        self.ask_like(work, who, version, recording, None)
    }

    fn ask_like(
        &mut self,
        work: Work,
        who: &str,
        version: &str,
        recording: RecordingId,
        graphics: Option<Graphics>,
    ) -> TicketId {
        let who = AiName::new(who).unwrap();
        let ask = Ask { work, who, mc_version: version.to_owned(), recording, graphics, land: 0 };
        self.plan.ask(ask, VersionLine::of(version), self.now)
    }

    /// Something with a recording that has so many megabytes of land.
    fn ask_wide(&mut self, work: Work, megabytes: u64) -> TicketId {
        let who = AiName::new("a").unwrap();
        let (recording, land) = (RecordingId::random(), megabytes << 20);
        let ask = Ask { work, who, mc_version: "26.4.1".to_owned(), recording, graphics: None, land };
        self.plan.ask(ask, VersionLine::of(LINE), self.now)
    }

    fn starts(todo: &[Do]) -> Vec<ClientId> {
        todo.iter()
            .filter_map(|todo| if let Do::Start { id, .. } = todo { Some(*id) } else { None })
            .collect()
    }

    /// The one game that was started.
    fn started(&mut self) -> ClientId {
        let ids = Self::starts(&self.step());
        assert_eq!(ids.len(), 1, "{ids:?}");
        ids[0]
    }

    fn ready(&mut self, id: ClientId) -> Vec<Do> {
        assert!(self.plan.connected(id, self.now));
        self.plan.says(id, WorkerState::Ready, self.now);
        self.step()
    }

    fn give_back(&mut self, id: ClientId) -> Vec<Do> {
        self.plan.give_back(id, true, self.now);
        self.step()
    }

    fn end(&mut self, id: ClientId) -> Vec<Do> {
        self.used.remove(&id);
        let mut todo = self.plan.ended(id, self.now, false);
        self.done.extend(todo.iter().cloned());
        todo.extend(self.step());
        todo
    }

    fn state(&self, id: ClientId) -> Option<WorkerState> {
        self.plan.games().iter().find(|game| game.id == id).map(Game::state)
    }
}

fn code(todo: &[Do]) -> Vec<(TicketId, String)> {
    todo.iter()
        .filter_map(|todo| match todo {
            Do::Refuse { ticket, error } => Some((*ticket, error.code().to_string())),
            _ => None,
        })
        .collect()
}

#[test]
fn starts_when_needed_and_closes_after_five_idle_minutes() {
    let mut world = World::new(1, 16.0);
    assert_eq!(world.pass(seconds(3600)), []);
    let ticket = world.ask(Work::Preview, "a");
    let id = world.started();
    assert_eq!(world.state(id), Some(WorkerState::Starting));
    assert_eq!(world.pass(seconds(40)), []);
    assert_eq!(world.ready(id), [Do::Grant { ticket, id }]);
    assert_eq!(world.state(id), Some(WorkerState::Busy));
    world.now += seconds(30);
    assert_eq!(world.give_back(id), []);
    assert_eq!(world.state(id), Some(WorkerState::Ready));

    // Work in between starts the five minutes anew.
    assert_eq!(world.pass(seconds(299)), []);
    let again = world.ask(Work::Export, "a");
    assert_eq!(world.step(), [Do::Grant { ticket: again, id }]);
    world.give_back(id);
    assert_eq!(world.pass(seconds(299)), []);
    assert_eq!(world.pass(seconds(1)), [Do::Close { id }]);
    assert_eq!(world.state(id), Some(WorkerState::Stopping));
    // It does not listen.
    assert_eq!(world.pass(seconds(9)), []);
    assert_eq!(world.pass(seconds(1)), [Do::Kill { id }]);
    assert_eq!(world.pass(seconds(3600)), []);
    assert_eq!(world.end(id), []);
    assert!(world.plan.games().is_empty() && world.plan.next_wake(world.now).is_none());
}

#[test]
fn memory_short_exactly_enough_and_freed() {
    let mut world = World::new(3, 3.99);
    let ticket = world.ask(Work::Preview, "a");
    let todo = world.step();
    assert_eq!(code(&todo), [(ticket, "not_enough_memory".to_owned())]);
    let [Do::Refuse { error: Error::NotEnoughMemory { needed_gb, free_gb }, .. }] = &todo[..] else {
        panic!("{todo:?}")
    };
    assert!((*needed_gb - 4.0).abs() < 1e-9 && (*free_gb - 3.99).abs() < 1e-6);

    world.memory = (4.0 * GB) as u64;
    world.ask(Work::Export, "a");
    let first = world.started();
    // The second does not fit, but the first will do its work too.
    world.ask(Work::Export, "a");
    assert_eq!(world.step(), []);
    world.ready(first);
    assert_eq!(world.pass(seconds(100)), []);

    // What a game that just began will take is kept for it.
    let mut fresh = World::new(3, 8.0);
    fresh.ask(Work::Export, "a");
    let id = fresh.started();
    fresh.ready(id);
    fresh.used.clear();
    fresh.memory = (7.0 * GB) as u64;
    fresh.ask(Work::Export, "a");
    assert_eq!(fresh.step(), []);

    // Somebody closed a browser: 4 GB more are free.
    // It is noticed without anything else happening.
    world.memory = (8.0 * GB) as u64;
    let todo = world.pass(seconds(10));
    assert!(matches!(&todo[..], [Do::Start { id, .. }] if *id != first), "{todo:?}");
    let numbers: Vec<_> = world.plan.games().iter().map(|game| game.number).collect();
    assert_eq!(numbers, [1, 2]);
}

/// Another program takes the memory for a moment. Nobody should have to ask for the video again.
#[test]
fn a_video_waits_until_there_is_memory() {
    let mut world = World::new(1, 2.25);
    let video = world.ask(Work::Export, "a");
    let short = |free_gb| Some(Error::NotEnoughMemory { needed_gb: 4.0, free_gb });
    assert_eq!(world.step(), [Do::Short { ticket: video, why: short(2.2) }]);
    // Told once, not every ten seconds.
    assert_eq!(world.pass(seconds(3600)), []);
    world.memory = (3.5 * GB) as u64;
    assert_eq!(world.pass(seconds(10)), [Do::Short { ticket: video, why: short(3.5) }]);

    // Whoever waits for a picture right now hears about it, and the video keeps its place.
    let preview = world.ask(Work::Preview, "b");
    assert_eq!(code(&world.step()), [(preview, "not_enough_memory".to_owned())]);

    world.memory = (4.0 * GB) as u64;
    let todo = world.pass(seconds(10));
    let [Do::Start { id, .. }, Do::Short { why: None, .. }] = todo[..] else { panic!("{todo:?}") };
    assert_eq!(world.ready(id), [Do::Grant { ticket: video, id }]);
}

/// More than the computer has will never be free, however long the video waits.
#[test]
fn a_video_does_not_wait_for_what_will_never_be() {
    let mut world = World::new(1, 3.0);
    world.all = (3.9 * GB) as u64;
    let video = world.ask(Work::Export, "a");
    assert_eq!(code(&world.step()), [(video, "not_enough_memory".to_owned())]);
}

/// Whatever else runs takes some of the memory, so a video could wait for all of it for ever.
#[test]
fn a_video_waits_only_for_what_can_be_and_not_for_ever() {
    let mut world = World::new(1, 3.0);
    world.all = (8.0 * GB) as u64;
    let wide = world.ask_wide(Work::Export, 170);
    assert_eq!(code(&world.step()), [(wide, "not_enough_memory".to_owned())]);

    let video = world.ask(Work::Export, "a");
    assert!(matches!(world.step()[..], [Do::Short { why: Some(_), .. }]));
    assert_eq!(world.pass(seconds(7190)), []);
    assert_eq!(code(&world.pass(seconds(20))), [(video, "not_enough_memory".to_owned())]);
    assert_eq!(world.plan.next_wake(world.now), None);
}

/// The usual pictures of an AI in between, while a wide video waits: they all come from the same game.
#[test]
fn an_idle_game_is_closed_only_if_the_larger_one_fits_then() {
    let mut world = World::new(1, 6.0);
    let first = world.ask(Work::Preview, "a");
    let small = world.started();
    assert_eq!(world.ready(small), [Do::Grant { ticket: first, id: small }]);
    let video = world.ask_wide(Work::Export, 170);
    assert_eq!(world.step(), []);
    world.pass(seconds(60));
    assert!(matches!(world.give_back(small)[..], [Do::Short { ticket, why: Some(_) }] if ticket == video));
    for _ in 0..3 {
        let next = world.ask(Work::Preview, "a");
        assert_eq!(world.step(), [Do::Grant { ticket: next, id: small }]);
        assert_eq!(world.pass(seconds(10)), []);
        assert_eq!(world.give_back(small), []);
    }
    // Pictures of the wide recording cannot be drawn either, and that is said at once.
    let wide = world.ask_wide(Work::Preview, 170);
    assert_eq!(code(&world.step()), [(wide, "not_enough_memory".to_owned())]);

    // Somebody closed a browser.
    world.memory = (9.0 * GB) as u64;
    world.now += seconds(10);
    assert_eq!(world.step(), [Do::Close { id: small }, Do::Short { ticket: video, why: None }]);
    let large = World::starts(&world.end(small))[0];
    assert_eq!(world.ready(large), [Do::Grant { ticket: video, id: large }]);
}

/// In between, a small game draws pictures now and then and closes when nobody needs it. That is no news for the video.
#[test]
fn the_time_of_a_waiting_video_does_not_begin_anew() {
    let mut world = World::new(1, 6.0);
    let video = world.ask_wide(Work::Export, 170);
    assert!(matches!(world.step()[..], [Do::Short { why: Some(_), .. }]));
    let since = world.now;
    let mut refused = Vec::new();
    while refused.is_empty() && world.now < since + seconds(3 * 3600) {
        world.ask(Work::Preview, "a");
        let small = world.started();
        world.ready(small);
        world.pass(seconds(40));
        world.give_back(small);
        // Five minutes without work, and a moment to close.
        let mut todo = world.pass(seconds(305));
        assert!(todo.contains(&Do::Close { id: small }));
        todo.extend(world.end(small));
        todo.extend(world.pass(seconds(300)));
        refused = code(&todo);
    }
    assert_eq!(refused, [(video, "not_enough_memory".to_owned())]);
    let waited = world.now - since;
    assert!((seconds(7200)..seconds(7200 + 700)).contains(&waited), "{waited:?}");
    // It was told why once for each amount of free memory, and never that this is over.
    assert!(!world.done.iter().any(|todo| matches!(todo, Do::Short { why: None, .. })));
}

/// 28, 100 and 170 MB are 12, 24 and 32 chunks around the player.
#[test]
fn a_wide_view_gets_more_memory() {
    for (land, needs, java) in [(28, 4.0, 1024), (100, 5.0, 1280), (170, 6.5, 1664)] {
        let mut world = World::new(1, needs - 0.1);
        world.ask_wide(Work::Preview, land);
        let todo = world.step();
        let [Do::Refuse { error: Error::NotEnoughMemory { needed_gb, .. }, .. }] = &todo[..] else {
            panic!("{todo:?}")
        };
        assert!((needed_gb - needs).abs() < 1e-9, "{land}: {needed_gb}");
        world.memory = (needs * GB) as u64;
        world.ask_wide(Work::Preview, land);
        let todo = world.step();
        let [Do::Start { heap_mb, .. }] = todo[..] else { panic!("{todo:?}") };
        assert_eq!(heap_mb, java);
    }
}

/// Restart points were too much for it, but it goes on. What breaks it later is something else.
#[test]
fn a_full_memory_is_the_reason_only_for_what_comes_right_after_it() {
    let mut world = World::new(1, 16.0);
    world.ask(Work::Preview, "a");
    let id = world.started();
    world.ready(id);
    world.plan.memory_is_full(id);
    world.give_back(id);
    world.ask(Work::Preview, "a");
    world.step();
    let todo = world.plan.link_ended(id, world.now);
    assert!(matches!(&todo[..], [Do::Lost { error: Error::WorkerFailed { .. }, .. }, ..]), "{todo:?}");
}

#[test]
fn a_game_that_is_too_small_for_a_recording_makes_room_for_a_larger_one() {
    let mut world = World::new(1, 16.0);
    world.ask(Work::Preview, "a");
    let small = world.started();
    world.ready(small);
    world.give_back(small);
    // Nobody waits for restart points, so they do not end a game that others may need.
    let points = world.ask_wide(Work::Upkeep, 170);
    assert_eq!(world.pass(seconds(10)), []);
    world.plan.leave(points);
    let wide = world.ask_wide(Work::Export, 170);
    assert_eq!(world.step(), [Do::Close { id: small }]);
    let large = World::starts(&world.end(small))[0];
    assert_eq!(world.ready(large), [Do::Grant { ticket: wide, id: large }]);
    world.give_back(large);
    // The large one is good for everything.
    let next = world.ask(Work::Preview, "a");
    assert_eq!(world.step(), [Do::Grant { ticket: next, id: large }]);
}

#[test]
fn games_that_are_starting_have_their_memory_kept_for_them() {
    let mut world = World::new(9, 13.0);
    for _ in 0..9 {
        world.ask(Work::Export, "a");
    }
    // Nothing is used yet, but three times 4 GB are promised.
    assert_eq!(World::starts(&world.step()).len(), 3);
    assert_eq!(world.plan.games().len(), 3);
}

#[test]
fn never_more_than_the_setting_says() {
    let mut world = World::new(2, 1000.0);
    for who in ["a", "b", "c", "d"] {
        world.ask(Work::Preview, who);
    }
    let ids = World::starts(&world.step());
    assert_eq!(ids.len(), 2);
    // Only one is needed for one request.
    let mut world = World::new(2, 1000.0);
    world.ask(Work::Preview, "a");
    assert_eq!(World::starts(&world.step()).len(), 1);

    // The user lowers the number: the games finish their work first.
    let mut world = World::new(2, 1000.0);
    world.ask(Work::Export, "a");
    world.ask(Work::Export, "a");
    let ids = World::starts(&world.step());
    for id in &ids {
        world.ready(*id);
    }
    world.plan.limits.most = 1;
    assert_eq!(world.step(), []);
    assert_eq!(world.give_back(ids[0]), [Do::Close { id: ids[0] }]);
    world.end(ids[0]);
    assert_eq!(world.give_back(ids[1]), []);
}

#[test]
fn previews_go_first_but_cut_nothing_off() {
    let mut world = World::new(1, 16.0);
    let first = world.ask(Work::Export, "a");
    let id = world.started();
    let (upkeep, second) = (world.ask(Work::Upkeep, "a"), world.ask(Work::Export, "a"));
    assert_eq!(world.ready(id), [Do::Grant { ticket: first, id }]);
    let preview = world.ask(Work::Preview, "b");
    assert_eq!(world.pass(seconds(10)), []);
    for next in [preview, second, upkeep] {
        assert_eq!(world.give_back(id), [Do::Grant { ticket: next, id }]);
    }
}

#[test]
fn everybody_gets_a_turn() {
    let mut world = World::new(1, 16.0);
    let a: Vec<_> = (0..5).map(|_| world.ask(Work::Export, "a")).collect();
    let id = world.started();
    let b: Vec<_> = (0..2).map(|_| world.ask(Work::Export, "b")).collect();
    let c = world.ask(Work::Export, "c");
    let mut order = Vec::new();
    let mut todo = world.ready(id);
    while let [Do::Grant { ticket, .. }] = todo[..] {
        order.push(ticket);
        todo = world.give_back(id);
    }
    assert_eq!(order, [a[0], b[0], c, a[1], b[1], a[2], a[3], a[4]]);
}

#[test]
fn a_preview_waits_thirty_seconds_without_the_start() {
    let mut world = World::new(1, 16.0);
    world.ask(Work::Export, "a");
    let id = world.started();
    let early = world.ask(Work::Preview, "b");
    // A long start counts for nobody.
    for _ in 0..5 {
        assert_eq!(world.pass(seconds(100)), []);
        world.plan.heard(id, world.now);
    }
    let todo = world.ready(id);
    assert_eq!(todo, [Do::Grant { ticket: early, id }]);
    let late = world.ask(Work::Preview, "c");
    assert_eq!(world.pass(seconds(29)), []);
    let todo = world.pass(seconds(1));
    assert_eq!(todo, [Do::Refuse { ticket: late, error: Error::ClientBusy(BusyReason::WorkersBusy) }]);
    // The export has no such limit.
    world.plan.heard(id, world.now);
    assert_eq!(world.pass(seconds(100)), []);
    // Leaving the line works once.
    let gone = world.ask(Work::Preview, "c");
    assert!(world.plan.leave(gone) && !world.plan.leave(gone));
    assert!(matches!(world.give_back(id)[..], [Do::Grant { .. }]));
}

#[test]
fn the_game_with_the_recording_open_is_preferred() {
    let mut world = World::new(2, 1000.0);
    let (one, two) = (RecordingId::random(), RecordingId::random());
    world.ask_for(Work::Preview, "a", "26.4.1", one);
    world.ask_for(Work::Preview, "b", "26.4.1", two);
    let ids = World::starts(&world.step());
    for (id, recording) in ids.iter().zip([one, two]) {
        world.ready(*id);
        world.plan.opened(*id, Some(recording));
    }
    for id in &ids {
        world.give_back(*id);
    }
    let ticket = world.ask_for(Work::Preview, "a", "26.4.2", two);
    assert_eq!(world.step(), [Do::Grant { ticket, id: ids[1] }]);
    world.give_back(ids[1]);
    // Somebody with another recording leaves that game to the one who waits for it.
    let other = world.ask(Work::Preview, "c");
    let same = world.ask_for(Work::Preview, "d", "26.4.1", one);
    assert_eq!(
        world.step(),
        [Do::Grant { ticket: other, id: ids[1] }, Do::Grant { ticket: same, id: ids[0] }]
    );
}

#[test]
fn a_game_that_breaks_at_the_start_is_replaced_once() {
    for silent in [false, true] {
        let mut world = World::new(1, 16.0);
        let tickets = [world.ask(Work::Preview, "a"), world.ask(Work::Export, "b")];
        let mut id = world.started();
        for round in 0..2 {
            let todo = if silent {
                assert_eq!(world.pass(seconds(119)), []);
                let todo = world.pass(seconds(1));
                assert!(todo.contains(&Do::Kill { id }), "{todo:?}");
                [todo, world.end(id)].concat()
            } else {
                world.end(id)
            };
            match (round, World::starts(&todo)[..].first()) {
                (0, Some(next)) => id = *next,
                (1, None) => {
                    let told = code(&todo);
                    assert_eq!(told, [(tickets[0], "internal".into()), (tickets[1], "export_failed".into())]);
                }
                other => panic!("{other:?}"),
            }
        }
        // For a minute nothing starts, whoever asks how often.
        for _ in 0..50 {
            world.ask(Work::Preview, "a");
            let todo = world.pass(seconds(1));
            assert_eq!((World::starts(&todo).len(), code(&todo).len()), (0, 1));
        }
        // The user starts the game again, or a minute passes.
        if silent {
            world.plan.new_profile(&VersionLine::of(LINE));
        } else {
            world.pass(seconds(11));
        }
        world.ask(Work::Preview, "a");
        world.started();
    }
}

#[test]
fn an_endless_start_ends_even_if_it_prints_all_the_time() {
    let mut world = World::new(1, 16.0);
    world.ask(Work::Export, "a");
    let id = world.started();
    for _ in 0..599 {
        assert_eq!(world.pass(seconds(1)), []);
        world.plan.heard(id, world.now);
    }
    assert_eq!(world.pass(seconds(1)), [Do::Kill { id }]);
}

#[test]
fn a_game_that_breaks_at_work_is_reported_and_not_started_forever() {
    let mut world = World::new(1, 16.0);
    world.ask(Work::Export, "a");
    let id = world.started();
    world.ready(id);
    let waits = world.ask(Work::Preview, "b");
    let todo = world.end(id);
    let [Do::Lost { id: lost, error: Error::ExportFailed { .. } }, Do::Start { id: next, .. }] = &todo[..]
    else {
        panic!("{todo:?}")
    };
    assert_eq!(*lost, id);
    let next = *next;
    assert_eq!(world.ready(next), [Do::Grant { ticket: waits, id: next }]);
    // This one stops answering.
    assert_eq!(world.pass(seconds(119)), []);
    let todo = world.pass(seconds(1));
    assert!(
        matches!(&todo[..], [Do::Lost { error: Error::WorkerFailed { .. }, .. }, Do::Close { .. }]),
        "{todo:?}"
    );
    let refused = world.ask(Work::Preview, "b");
    assert_eq!(code(&world.step()), [(refused, "internal".to_owned())]);
    world.end(next);

    // Work that went well forgets the trouble.
    let mut world = World::new(1, 16.0);
    for _ in 0..10 {
        world.ask(Work::Preview, "a");
        let id = world.started();
        world.ready(id);
        world.end(id);
        world.ask(Work::Preview, "a");
        let id = world.started();
        world.ready(id);
        world.give_back(id);
        world.plan.link_ended(id, world.now);
        world.end(id);
    }
}

#[test]
fn a_game_that_does_not_finish_cleaning_up_is_ended() {
    let mut world = World::new(1, 16.0);
    world.ask(Work::Export, "a");
    let id = world.started();
    world.ready(id);
    world.plan.says(id, WorkerState::Busy, world.now);
    let next = world.ask(Work::Export, "a");
    assert_eq!(world.give_back(id), []);
    assert_eq!(world.state(id), Some(WorkerState::Busy));
    world.pass(seconds(10));
    world.plan.says(id, WorkerState::Ready, world.now);
    assert_eq!(world.step(), [Do::Grant { ticket: next, id }]);
    world.plan.says(id, WorkerState::Busy, world.now);
    world.give_back(id);
    assert_eq!(world.pass(seconds(30)), [Do::Close { id }]);
    assert_eq!(world.pass(seconds(10)), [Do::Kill { id }]);
}

#[test]
fn a_paused_video_gives_its_game_away_when_somebody_needs_it() {
    let mut world = World::new(1, 16.0);
    world.ask(Work::Export, "a");
    let id = world.started();
    world.ready(id);
    world.plan.rest(id, true, world.now);
    // Silence is fine while it rests.
    assert_eq!(world.pass(seconds(200)), []);
    let ticket = world.ask(Work::Preview, "b");
    assert_eq!(world.step(), [Do::Wanted { id }]);
    assert_eq!(world.pass(seconds(1)), []);
    assert_eq!(world.give_back(id), [Do::Grant { ticket, id }]);
    world.give_back(id);

    // Nobody needs it, but it does not stay forever.
    world.ask(Work::Export, "a");
    world.step();
    world.plan.rest(id, true, world.now);
    assert_eq!(world.pass(seconds(299)), []);
    world.plan.rest(id, false, world.now);
    assert_eq!(world.pass(seconds(100)), []);
    world.plan.rest(id, true, world.now);
    assert_eq!(world.pass(seconds(300)), [Do::Wanted { id }]);
    assert_eq!(world.give_back(id), [Do::Close { id }]);

    // One resting game serves one request, not all of them.
    let mut world = World::new(3, 1000.0);
    world.ask(Work::Export, "a");
    let id = world.started();
    world.ready(id);
    world.plan.rest(id, true, world.now);
    world.ask(Work::Export, "a");
    world.ask(Work::Export, "a");
    let todo = world.step();
    assert!(matches!(&todo[..], [Do::Wanted { .. }, Do::Start { .. }]), "{todo:?}");
}

#[test]
fn an_idle_game_of_another_version_makes_room() {
    // Once because of the number, once because of the memory.
    for (most, memory) in [(1, 1000.0), (5, 7.0)] {
        let mut world = World::new(most, memory);
        world.ask(Work::Preview, "a");
        let old = world.started();
        world.ready(old);
        let ticket = world.ask_for(Work::Export, "b", "27.1", RecordingId::random());
        // Not while it works.
        assert_eq!(world.pass(seconds(5)), []);
        assert_eq!(world.give_back(old), [Do::Close { id: old }]);
        let todo = world.end(old);
        let new = World::starts(&todo)[0];
        assert_eq!(world.ready(new), [Do::Grant { ticket, id: new }]);
    }
}

#[test]
fn a_new_start_of_the_users_game_replaces_the_games() {
    let mut world = World::new(1, 16.0);
    world.ask(Work::Preview, "a");
    let id = world.started();
    world.ready(id);
    world.plan.new_profile(&VersionLine::of("27.1"));
    world.plan.new_profile(&VersionLine::of(LINE));
    // It finishes its work, but gets no more.
    world.ask(Work::Preview, "a");
    assert_eq!(world.step(), []);
    assert_eq!(world.give_back(id), [Do::Close { id }]);
    // One that is still loading has nothing on the graphics card before it is welcome. From then on it is asked.
    let early = World::starts(&world.end(id))[0];
    world.plan.new_profile(&VersionLine::of(LINE));
    assert_eq!(world.step(), [Do::Kill { id: early }]);
    assert!(!world.plan.welcomes(early), "it must not begin to draw now");
    let late = World::starts(&world.end(early))[0];
    assert!(world.plan.welcomes(late));
    world.plan.new_profile(&VersionLine::of(LINE));
    assert_eq!(world.step(), [Do::Close { id: late }]);
    assert!(!world.plan.connected(late, world.now), "it hears that by the end of its link");
    assert_eq!(world.pass(seconds(10)), [Do::Kill { id: late }]);
}

#[test]
fn only_a_game_that_was_started_here_may_connect() {
    let mut world = World::new(1, 16.0);
    world.ask(Work::Preview, "a");
    let id = world.started();
    assert!(!world.plan.connected(ClientId::random(), world.now));
    // Says something before it is in.
    world.plan.says(id, WorkerState::Ready, world.now);
    assert_eq!(world.state(id), Some(WorkerState::Starting));
    assert!(world.plan.connected(id, world.now));
    assert!(!world.plan.connected(id, world.now), "twice with the same id");
    world.plan.link_ended(id, world.now);
    assert!(!world.plan.connected(id, world.now), "after its link broke");
    world.end(id);
    assert!(!world.plan.connected(id, world.now), "after it ended");
}

#[test]
fn closing_the_core_tells_everybody_and_starts_nothing() {
    let mut world = World::new(1, 16.0);
    world.ask(Work::Export, "a");
    let id = world.started();
    world.ready(id);
    let waits = world.ask(Work::Preview, "b");
    let todo = world.plan.close_all(world.now);
    assert_eq!(code(&todo), [(waits, "internal".to_owned())]);
    assert!(matches!(&todo[1..], [Do::Lost { .. }, Do::Close { .. }]), "{todo:?}");
    assert_eq!(world.pass(seconds(10)), [Do::Kill { id }]);
    assert_eq!(world.end(id), []);
}

/// Whatever happens to a game that may be drawing, force comes only after it had its time. Whoever had it hears of it at once,
/// and its memory and its place count as taken until it is gone.
#[test]
fn a_game_that_may_be_drawing_has_time_to_close() {
    for how in ["link", "hangs", "core"] {
        let mut world = World::new(1, 16.0);
        world.ask(Work::Export, "a");
        let id = world.started();
        world.ready(id);
        let todo = match how {
            "link" => world.plan.link_ended(id, world.now),
            "hangs" => world.pass(seconds(120)),
            _ => world.plan.close_all(world.now),
        };
        assert!(matches!(&todo[..], [Do::Lost { .. }, Do::Close { .. }]), "{how}: {todo:?}");
        if how != "core" {
            world.ask(Work::Export, "b");
        }
        // Its link ends while it closes, as always. That is no reason to hurry.
        assert_eq!(world.plan.link_ended(id, world.now), [], "{how}");
        assert_eq!(world.pass(seconds(9)), [], "{how}: no force, and no other game beside it");
        assert_eq!(world.pass(seconds(1)), [Do::Kill { id }], "{how}");
        assert_eq!(World::starts(&world.end(id)).len(), usize::from(how != "core"), "{how}");
    }
    // One that never was welcome has nothing on the graphics card, and nobody could ask it.
    let mut world = World::new(1, 16.0);
    world.ask(Work::Export, "a");
    let id = world.started();
    assert_eq!(world.plan.close_all(world.now).last(), Some(&Do::Kill { id }));
}

#[test]
fn a_core_that_begins_to_end_asks_every_game_as_soon_as_it_can() {
    let mut world = World::new(3, 100.0);
    let mut games = Vec::new();
    for work in [Work::Preview, Work::Export, Work::Preview] {
        world.ask(work, "a");
        games.push(world.started());
        world.ready(games[games.len() - 1]);
    }
    world.give_back(games[2]);
    let waits =
        [Work::Preview, Work::Export].map(|work| world.ask_for(work, "b", "27.1", RecordingId::random()));
    let todo = world.plan.begin_to_end(world.now);
    // One draws a picture and one does nothing. The video still has its game, and stands in the line as long as it wants.
    assert_eq!(code(&todo), [(waits[0], "internal".to_owned())]);
    assert!(
        matches!(&todo[1..], [Do::Lost { id: a, .. }, Do::Close { id: b }, Do::Close { id: c }] if (a, b, c) == (&games[0], &games[0], &games[2])),
        "{todo:?}"
    );
    assert_eq!(world.pass(seconds(1)), [], "nothing new begins");
    assert_eq!(world.give_back(games[1]), [Do::Close { id: games[1] }]);
}

#[test]
fn a_start_that_cannot_work_is_not_repeated() {
    let mut world = World::new(1, 16.0);
    let tickets = [world.ask(Work::Export, "a"), world.ask(Work::Preview, "b")];
    let id = world.started();
    let error = Error::DiskFull { folder: "x".to_owned() };
    let todo = world.plan.not_started(id, &error, world.now);
    assert_eq!(todo, tickets.map(|ticket| Do::Refuse { ticket, error: error.clone() }));
    assert_eq!(world.pass(seconds(100)), []);
    // The user made room. No need to wait a minute.
    world.ask(Work::Export, "a");
    world.started();
}

/// Random days. Whatever happens, the promises of the spec hold.
#[test]
fn promises_hold_in_random_order() {
    use proptest::prelude::*;
    proptest!(ProptestConfig::with_cases(100), |(
        most in 1_usize..4,
        memory in 3.0_f64..20.0,
        events in prop::collection::vec((0_u8..15, 0_usize..5, 0_u64..90), 1..150),
    )| {
        let mut world = World::new(most, memory);
        let mut open: HashSet<TicketId> = HashSet::new();
        let mut held: HashMap<ClientId, TicketId> = HashMap::new();
        let mut alive: HashSet<ClientId> = HashSet::new();
        let mut now_dying: HashSet<ClientId> = HashSet::new();
        for (what, which, time) in events {
            let games: Vec<ClientId> = world.plan.games().iter().map(|game| game.id).collect();
            let game = games.get(which % games.len().max(1)).copied();
            let before = world.done.len();
            match (what, game) {
                (0..=2, _) => {
                    let work = [Work::Preview, Work::Export, Work::Upkeep][usize::from(what)];
                    let version = if which == 4 { "27.1" } else { "26.4.1" };
                    let like = if work == Work::Export { [None, OPENGL, VULKAN][time as usize % 3] } else { None };
                    let who = ["a", "b", "c"][which % 3];
                    open.insert(world.ask_like(work, who, version, RecordingId::random(), like));
                }
                (3..=5, _) => { world.pass(seconds(time)); }
                (6, Some(id)) => { world.plan.connected(id, world.now); }
                (7, Some(id)) => world.plan.says(id, WorkerState::Ready, world.now),
                (8, Some(id)) => world.plan.says(id, WorkerState::Busy, world.now),
                (9, Some(id)) => { world.used.remove(&id); let todo = world.plan.ended(id, world.now, time % 2 == 0); world.done.extend(todo); alive.remove(&id); now_dying.remove(&id); }
                (10, Some(id)) => { let todo = world.plan.link_ended(id, world.now); world.done.extend(todo); }
                (11, Some(id)) => { held.remove(&id); world.plan.give_back(id, time % 3 != 0, world.now); }
                (12, Some(id)) => world.plan.rest(id, time % 2 == 0, world.now),
                (13, _) => world.plan.new_profile(&VersionLine::of(LINE)),
                (14, Some(id)) => world.plan.draws(id, [None, OPENGL, VULKAN][time as usize % 3]),
                _ => {}
            }
            world.step();
            for todo in &world.done[before..] {
                match todo {
                    Do::Start { id, .. } => {
                        prop_assert!(alive.insert(*id));
                        prop_assert!(alive.len() <= most, "more games than allowed");
                        prop_assert!((alive.len() as f64) * 4.0 <= memory, "more games than memory");
                    }
                    Do::Grant { ticket, id } => {
                        prop_assert!(open.remove(ticket), "a second answer");
                        prop_assert!(alive.contains(id) && !now_dying.contains(id));
                        prop_assert!(held.insert(*id, *ticket).is_none(), "two at one game");
                    }
                    Do::Refuse { ticket, .. } => prop_assert!(open.remove(ticket), "a second answer"),
                    Do::Short { ticket, .. } => prop_assert!(open.contains(ticket), "news for nobody"),
                    Do::GiveUpOpengl { .. } => {}
                    Do::Lost { id, .. } => prop_assert!(held.remove(id).is_some()),
                    Do::Wanted { id } => prop_assert!(held.contains_key(id)),
                    Do::Close { id } | Do::Kill { id } => {
                        prop_assert!(!held.contains_key(id), "a running work was cut off");
                        now_dying.insert(*id);
                    }
                }
            }
        }
        // Nobody waits forever: if there is memory for one game and every game now dies when asked, all get an answer.
        world.memory = world.memory.max((4.0 * GB) as u64);
        for _ in 0..400 {
            let dying: Vec<ClientId> = now_dying.drain().collect();
            for id in dying { world.used.remove(&id); world.plan.ended(id, world.now, true); }
            for id in held.drain().map(|(id, _)| id).collect::<Vec<_>>() { world.plan.give_back(id, false, world.now); }
            let before = world.done.len();
            world.pass(seconds(20));
            for todo in &world.done[before..] {
                match todo {
                    Do::Grant { ticket, id } => { open.remove(ticket); held.insert(*id, *ticket); }
                    Do::Refuse { ticket, .. } => { open.remove(ticket); }
                    Do::Lost { id, .. } => { held.remove(id); }
                    Do::Close { id } | Do::Kill { id } => { now_dying.insert(*id); }
                    _ => {}
                }
            }
            if world.plan.waiting().all(|ask| ask.work == Work::Upkeep) && world.plan.games().is_empty() { break; }
        }
        prop_assert!(world.plan.waiting().all(|ask| ask.work == Work::Upkeep), "{:?}", world.plan);
        prop_assert!(world.plan.games().is_empty(), "{:?}", world.plan);
    });
}

/// A game that draws with OpenGL and is about to draw something, or is only loading.
fn with_opengl(world: &mut World, is_loading: bool) -> ClientId {
    world.ask(Work::Export, "a");
    let id = world.started();
    world.plan.draws(id, OPENGL);
    if !is_loading {
        world.ready(id);
    }
    id
}

fn gives_up(todo: &[Do]) -> bool {
    todo.contains(&Do::GiveUpOpengl { line: VersionLine::of(LINE) })
}

#[test]
fn opengl_is_given_up_only_when_a_game_crashed_at_work() {
    for (is_loading, link_first) in [(false, false), (false, true), (true, false)] {
        let mut world = World::new(1, 100.0);
        let id = with_opengl(&mut world, is_loading);
        world.ask(Work::Export, "b");
        if link_first {
            world.plan.link_ended(id, world.now);
            assert_eq!(World::starts(&world.step()), [], "how the next one draws is not known yet");
        }
        assert!(gives_up(&world.plan.ended(id, world.now, true)));
        // Those that draw with Vulkan have all their tries.
        let mut next = world.started();
        for tries_left in [true, false] {
            world.plan.draws(next, VULKAN);
            world.ready(next);
            assert!(!gives_up(&world.plan.ended(next, world.now, true)));
            world.ask(Work::Export, "c");
            let started = World::starts(&world.step());
            assert_eq!(started.len(), usize::from(tries_left));
            next = started.first().copied().unwrap_or(next);
        }
    }
    // Somebody ended it, or it hung and was ended here. Then it is a trouble like any other.
    let mut world = World::new(1, 100.0);
    let id = with_opengl(&mut world, false);
    assert!(!gives_up(&world.plan.ended(id, world.now, false)));
    let id = with_opengl(&mut world, false);
    let todo = world.pass(seconds(120));
    assert!(todo.contains(&Do::Close { id }), "{todo:?}");
    assert!(!gives_up(&world.plan.ended(id, world.now, true)));
    world.ask(Work::Export, "a");
    assert_eq!(World::starts(&world.step()), [], "two troubles in a row");

    // The system took the memory of one that had nothing to do, or that only waited for a paused video.
    for rests in [false, true] {
        let mut world = World::new(1, 100.0);
        let id = with_opengl(&mut world, false);
        if rests {
            world.plan.rest(id, true, world.now);
        } else {
            world.give_back(id);
        }
        assert!(!gives_up(&world.plan.ended(id, world.now, true)));
    }
}

#[test]
fn a_video_goes_on_in_the_way_it_began() {
    let mut world = World::new(1, 100.0);
    let line = VersionLine::of(LINE);
    world.plan.usually_draws(&line, VULKAN);
    let ask = |world: &mut World, graphics| {
        world.ask_like(Work::Export, "a", "26.4.1", RecordingId::random(), graphics)
    };
    // The usual one is good for whoever wants just that.
    let ticket = ask(&mut world, VULKAN);
    let usual = world.started();
    world.plan.draws(usual, VULKAN);
    assert_eq!(world.ready(usual), [Do::Grant { ticket, id: usual }]);
    // A video that began with OpenGL needs another one, for which the idle one leaves its place.
    let ticket = ask(&mut world, OPENGL);
    assert_eq!(world.give_back(usual), [Do::Close { id: usual }]);
    let todo = world.end(usual);
    let [Do::Start { id: special, graphics: OPENGL, .. }] = todo[..] else { panic!("{todo:?}") };
    // If it cannot draw like that, nothing better will come, so it is given out all the same.
    world.plan.draws(special, VULKAN);
    assert_eq!(world.ready(special), [Do::Grant { ticket, id: special }]);
    // Nobody else gets it. It is not the reason to change how the others draw either.
    let other = world.ask(Work::Preview, "b");
    assert_eq!(world.give_back(special), [Do::Close { id: special }]);
    let todo = world.end(special);
    let [Do::Start { id, graphics: None, .. }] = todo[..] else { panic!("{todo:?}") };
    assert_eq!(world.ready(id), [Do::Grant { ticket: other, id }]);
}
