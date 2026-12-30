//! Every change of turn, allowed and refused.
#![allow(clippy::unwrap_used, clippy::panic)]

mod common;

use common::*;
use proptest::prelude::*;
use teseract_core::*;
use teseract_timeline::*;

const HUMAN: Actor = Actor::Human;

/// One scene and the people around it.
struct Seat {
    turn: Turn,
    activity: Activity,
}

fn id(number: u64) -> TurnId {
    TurnId(Uuid::from_u128(number.into()))
}

impl Seat {
    fn new() -> Self {
        Self { turn: Turn::free(at(0)), activity: Activity::new(at(0)) }
    }

    /// The id of a new turn is the second it began.
    fn take(&mut self, who: &Actor, now: u64) -> Result<Option<ExportCue>, Error> {
        self.take_as(who, Presence::Calls, now)
    }

    fn take_as(&mut self, who: &Actor, presence: Presence, now: u64) -> Result<Option<ExportCue>, Error> {
        take_turn(&mut self.turn, &mut self.activity, who, presence, id(now), IDLE, at(now))
    }

    fn edit(&mut self, who: &Actor, now: u64) -> Result<Option<ExportCue>, Error> {
        let (stamp, cue) = begin_edit(&mut self.turn, &mut self.activity, who, id(now), IDLE, at(now))?;
        assert_eq!((stamp.by(), stamp.at(), Some(stamp.turn_id())), (who, at(now), self.turn.turn_id));
        Ok(cue)
    }

    fn release(&mut self, who: &Actor, now: u64) -> Option<ExportCue> {
        release_turn(&mut self.turn, who, at(now))
    }

    fn expire(&mut self, now: u64) -> Option<ExportCue> {
        expire_turn(&mut self.turn, &self.activity, IDLE, at(now))
    }

    fn export(&self, who: &Actor, now: u64) -> Result<(), Error> {
        check_export(&self.turn, &self.activity, who, IDLE, at(now))
    }

    fn called(&mut self, name: &str, now: u64) {
        ai_called(&self.turn, &mut self.activity, &AiName::new(name).unwrap(), IDLE, at(now));
    }

    fn is(&self, holder: &str, turn_id: Option<u64>, since: u64, taken_back: bool) {
        let want = Turn {
            turn_id: turn_id.map(id),
            holder: holder.parse().unwrap(),
            since: at(since),
            taken_back,
            connected: self.turn.connected,
        };
        assert_eq!(self.turn, want);
    }
}

#[test]
fn an_ai_takes_a_free_scene_and_one_a_person_works_on() {
    let mut seat = Seat::new();
    assert_eq!(seat.take(&ai("a"), 1), Ok(None));
    seat.is("ai:a", Some(1), 1, false);
    assert_eq!(seat.release(&ai("a"), 2), None);
    seat.is("none", None, 2, false);

    assert_eq!(seat.edit(&HUMAN, 3), Ok(None));
    seat.is("human", Some(3), 3, false);
    assert_eq!(seat.take(&ai("a"), 4), Ok(None));
    seat.is("ai:a", Some(4), 4, false);
}

#[test]
fn asking_again_keeps_the_turn() {
    let mut seat = Seat::new();
    seat.take(&ai("a"), 1).unwrap();
    assert_eq!(seat.take(&ai("a"), 5), Ok(None));
    assert_eq!(seat.edit(&ai("a"), 6), Ok(None));
    seat.is("ai:a", Some(1), 1, false);
    // Pressing the button or changing something more does not end the take-back.
    assert_eq!(seat.take(&HUMAN, 7), Ok(Some(ExportCue::Pause)));
    assert_eq!(seat.take(&HUMAN, 8), Ok(None));
    assert_eq!(seat.edit(&HUMAN, 9), Ok(None));
    seat.is("human", Some(7), 7, true);
}

#[test]
fn a_person_takes_back_by_the_button_or_by_changing_something() {
    for by_edit in [false, true] {
        let mut seat = Seat::new();
        seat.take(&ai("a"), 1).unwrap();
        let cue = if by_edit { seat.edit(&HUMAN, 2) } else { seat.take(&HUMAN, 2) };
        assert_eq!(cue, Ok(Some(ExportCue::Pause)));
        seat.is("human", Some(2), 2, true);

        // No AI gets in, neither the one that had it nor another, and neither can start a video.
        for who in [ai("a"), ai("b")] {
            let taken_over = Error::TakenOver { since: at(2) };
            assert_eq!(seat.take(&who, 3), Err(taken_over.clone()));
            assert_eq!(seat.edit(&who, 3), Err(taken_over.clone()));
            assert_eq!(seat.export(&who, 5), Err(taken_over));
        }
        assert_eq!(seat.export(&HUMAN, 5), Ok(()));
        seat.is("human", Some(2), 2, true);

        assert_eq!(seat.release(&HUMAN, 4), Some(ExportCue::Resume));
        seat.is("none", None, 4, false);
        assert_eq!(seat.export(&ai("a"), 5), Ok(()));
        assert_eq!(seat.edit(&ai("a"), 5), Err(Error::TurnRequired));
        assert_eq!(seat.take(&ai("a"), 5), Ok(None));
    }
}

#[test]
fn videos_go_on_when_the_ai_had_already_let_go() {
    let mut seat = Seat::new();
    seat.take(&ai("a"), 1).unwrap();
    seat.release(&ai("a"), 2);
    assert_eq!(seat.edit(&HUMAN, 3), Ok(None));
    seat.is("human", Some(3), 3, false);
    assert_eq!(seat.export(&ai("a"), 5), Ok(()));
    assert_eq!(seat.edit(&ai("a"), 4), Err(Error::TurnRequired));
    assert_eq!(seat.release(&HUMAN, 5), None);
}

#[test]
fn ais_do_not_take_from_each_other() {
    let mut seat = Seat::new();
    seat.take(&ai("a"), 1).unwrap();
    let held = Error::TurnHeld { holder: AiName::new("a").unwrap() };
    assert_eq!(seat.take(&ai("b"), 2), Err(held));
    assert_eq!(seat.edit(&ai("b"), 2), Err(Error::TurnRequired));
    assert_eq!(seat.release(&ai("b"), 2), None);
    assert_eq!(seat.release(&HUMAN, 2), None);
    seat.is("ai:a", Some(1), 1, false);
}

#[test]
fn an_ai_must_take_the_turn_first() {
    let mut seat = Seat::new();
    assert_eq!(seat.edit(&ai("a"), 1), Err(Error::TurnRequired));
    seat.is("none", None, 0, false);
}

#[test]
fn idle_ais_let_go_unless_their_connection_shows_it() {
    let mut seat = Seat::new();
    seat.take(&ai("a"), 0).unwrap();
    seat.edit(&ai("a"), 100).unwrap();
    seat.expire(699);
    seat.is("ai:a", Some(0), 0, false);
    // Reading counts too.
    seat.called("a", 300);
    assert_eq!(seat.expire(899), None);
    seat.is("ai:a", Some(0), 0, false);
    assert_eq!(seat.expire(900), None);
    seat.is("none", None, 900, false);

    seat.take_as(&ai("a"), Presence::Connection, 1000).unwrap();
    seat.expire(100_000);
    seat.is("ai:a", Some(1000), 1000, false);
    // The connection ended.
    seat.release(&ai("a"), 100_001);
    seat.is("none", None, 100_001, false);
}

#[test]
fn an_idle_person_lets_go() {
    let mut seat = Seat::new();
    seat.take(&ai("a"), 1).unwrap();
    seat.edit(&HUMAN, 10).unwrap();
    seat.edit(&HUMAN, 400).unwrap();
    assert_eq!(seat.expire(999), None);
    seat.is("human", Some(10), 10, true);
    // A clock that was set back does not count as time gone by.
    assert_eq!(seat.expire(0), None);
    assert_eq!(seat.expire(1000), Some(ExportCue::Resume));
    seat.is("none", None, 1000, false);
    assert_eq!(seat.expire(5000), None);
    seat.is("none", None, 1000, false);
}

/// Nobody called `expire_turn` in any of these.
#[test]
fn a_turn_that_went_idle_is_over_by_itself() {
    // An AI that was silent for too long has to take the turn again, which is a new one.
    let mut seat = Seat::new();
    seat.take(&ai("a"), 1).unwrap();
    assert_eq!(seat.edit(&ai("a"), 701), Err(Error::TurnRequired));
    // Calling something does not bring it back.
    seat.called("a", 702);
    assert_eq!(seat.edit(&ai("a"), 703), Err(Error::TurnRequired));
    assert_eq!(seat.take(&ai("a"), 704), Ok(None));
    seat.is("ai:a", Some(704), 704, false);

    // Another AI gets the scene, and a person who changes it takes nothing back.
    assert_eq!(seat.take(&ai("b"), 1304), Ok(None));
    seat.is("ai:b", Some(1304), 1304, false);
    assert_eq!(seat.edit(&HUMAN, 1904), Ok(None));
    seat.is("human", Some(1904), 1904, false);

    // A person who took the scene back and left it: AIs may go on, and so do the videos.
    let left = || {
        let mut seat = Seat::new();
        seat.take(&ai("a"), 1).unwrap();
        seat.edit(&HUMAN, 10).unwrap();
        assert_eq!(seat.export(&ai("a"), 609), Err(Error::TakenOver { since: at(10) }));
        assert_eq!(seat.export(&ai("a"), 610), Ok(()));
        seat
    };
    let mut seat = left();
    assert_eq!(seat.take(&ai("a"), 610), Ok(Some(ExportCue::Resume)));
    seat.is("ai:a", Some(610), 610, false);
    let mut seat = left();
    assert_eq!(seat.edit(&HUMAN, 610), Ok(Some(ExportCue::Resume)));
    seat.is("human", Some(610), 610, false);
    // A refused edit leaves the news for whoever asks next.
    let mut seat = left();
    assert_eq!(seat.edit(&ai("a"), 610), Err(Error::TurnRequired));
    assert_eq!(seat.expire(611), Some(ExportCue::Resume));
}

#[test]
fn only_the_ai_that_has_the_scene_keeps_it_by_calling() {
    let mut seat = Seat::new();
    seat.take(&ai("a"), 0).unwrap();
    seat.called("b", 500);
    seat.expire(600);
    seat.is("none", None, 600, false);
}

#[test]
fn a_new_core_frees_what_a_connection_held() {
    let restart = |seat: &Seat, now| {
        let mut turn: Turn = serde_json::from_str(&serde_json::to_string(&seat.turn).unwrap()).unwrap();
        let activity = core_started(&mut turn, at(now));
        Seat { turn, activity }
    };
    let mut seat = Seat::new();
    seat.take_as(&ai("a"), Presence::Connection, 1).unwrap();
    restart(&seat, 5).is("none", None, 5, false);
    assert!(!restart(&seat, 5).turn.connected);

    // CLI, API and HTTP: the same turn goes on, with the idle time counted from the start of the core.
    let mut seat = Seat::new();
    seat.take(&ai("a"), 1).unwrap();
    let mut seat = restart(&seat, 5000);
    assert_eq!(seat.edit(&ai("a"), 5599), Ok(None));
    seat.is("ai:a", Some(1), 1, false);
    let mut seat = restart(&seat, 9000);
    seat.expire(9600);
    seat.is("none", None, 9600, false);

    // The person keeps what they took back, also on the idle clock.
    let mut seat = Seat::new();
    seat.take_as(&ai("a"), Presence::Connection, 1).unwrap();
    seat.take(&HUMAN, 2).unwrap();
    let mut seat = restart(&seat, 5000);
    seat.is("human", Some(2), 2, true);
    assert!(seat.take(&ai("a"), 5001).is_err());
    assert_eq!(seat.expire(5600), Some(ExportCue::Resume));

    // A command under the name of a connection changes nothing about it: the turn still ends with the connection.
    let mut seat = Seat::new();
    seat.take_as(&ai("a"), Presence::Connection, 1).unwrap();
    seat.take_as(&ai("a"), Presence::Calls, 2).unwrap();
    seat.is("ai:a", Some(1), 1, false);
    assert!(seat.turn.connected);
    restart(&seat, 5).is("none", None, 5, false);
    // The other way round, the connection has it from then on.
    let mut seat = Seat::new();
    seat.take_as(&ai("a"), Presence::Calls, 1).unwrap();
    seat.take_as(&ai("a"), Presence::Connection, 2).unwrap();
    assert!(seat.turn.connected);
    // The next turn begins anew.
    seat.release(&ai("a"), 3);
    seat.take_as(&ai("a"), Presence::Calls, 4).unwrap();
    assert!(!seat.turn.connected);
}

#[test]
fn the_idle_times_are_separate() {
    let long = std::time::Duration::from_secs(6000);
    let mut seat = Seat::new();
    seat.take(&HUMAN, 0).unwrap();
    expire_turn(&mut seat.turn, &seat.activity, Idle { human: long, ..IDLE }, at(700));
    seat.is("human", Some(0), 0, false);
    seat.take(&ai("a"), 700).unwrap();
    expire_turn(&mut seat.turn, &seat.activity, Idle { ai: long, ..IDLE }, at(1400));
    seat.is("ai:a", Some(700), 700, false);
}

#[test]
fn two_sessions_of_the_same_program_are_two() {
    let mut live: Vec<AiName> = Vec::new();
    let join = |program: &str, live: &mut Vec<AiName>| {
        let name = unique_name(program, |name| live.contains(name)).unwrap();
        live.push(name.clone());
        name.to_string()
    };
    assert_eq!(join("claude-code", &mut live), "claude-code");
    assert_eq!(join("claude-code", &mut live), "claude-code-2");
    assert_eq!(join("codex", &mut live), "codex");
    assert_eq!(join("claude-code", &mut live), "claude-code-3");
    // A number is free again when its session ends.
    live.remove(1);
    assert_eq!(join("claude-code", &mut live), "claude-code-2");
    assert_eq!(join("claude-code-2", &mut live), "claude-code-2-2");
    for nameless in ["", "  ", "\n"] {
        assert!(join(nameless, &mut live).starts_with("mcp"));
    }

    let mut seat = Seat::new();
    seat.take_as(&ai("claude-code"), Presence::Connection, 1).unwrap();
    assert!(matches!(seat.take(&ai("claude-code-2"), 2), Err(Error::TurnHeld { .. })));
    // CLI and API: the same name is the same one.
    let mut seat = Seat::new();
    seat.take(&ai("cli"), 1).unwrap();
    assert_eq!(seat.edit(&ai("cli"), 2), Ok(None));
}

proptest! {
    #![proptest_config(cases(2000))]

    /// Any order of events against a second description of the rules.
    #[test]
    fn any_order_of_events(events in proptest::collection::vec((0_u8..5, 0_usize..3, 1_u64..400), 1..60)) {
        let who = [HUMAN, ai("a"), ai("b")];
        let mut seat = Seat::new();
        let (mut now, mut last) = (0, 0);
        // Videos asked for by AIs are held back exactly while a person keeps a scene they took back.
        let mut paused = false;
        for (event, actor, pause) in events {
            now += pause;
            let (actor, before) = (&who[actor], seat.turn.clone());
            let idle = before.holder != TurnHolder::None && now - last >= 600;
            // What the turn is by the rules, whether or not anyone has written it down yet.
            let written = before.clone();
            let before = if idle { Turn::free(at(now)) } else { before };
            let holds = before.holder == actor.clone().into();
            let free = before.holder == TurnHolder::None;
            let human_has_it = before.holder == TurnHolder::Human;
            let human = *actor == HUMAN;
            let cue = match event {
                0 | 1 => {
                    let result = if event == 0 { seat.take(actor, now) } else { seat.edit(actor, now) };
                    let may = human || holds || event == 0 && (free || human_has_it && !before.taken_back);
                    prop_assert_eq!(result.is_ok(), may);
                    if may {
                        last = now;
                        prop_assert_eq!(&seat.turn.holder, &actor.clone().into());
                        prop_assert_eq!(seat.turn.turn_id == before.turn_id, holds);
                    } else {
                        prop_assert_eq!(&seat.turn, &written);
                        let code = result.clone().unwrap_err().code();
                        prop_assert_eq!(code, match () {
                            () if before.taken_back => ErrorCode::TakenOver,
                            () if event == 1 => ErrorCode::TurnRequired,
                            () => ErrorCode::TurnHeld,
                        });
                    }
                    result.ok().flatten()
                }
                2 => {
                    let holds = written.holder == actor.clone().into();
                    let cue = seat.release(actor, now);
                    if holds { prop_assert_eq!(&seat.turn, &Turn::free(at(now))) }
                    else { prop_assert_eq!(&seat.turn, &written) }
                    cue
                }
                _ => {
                    let cue = seat.expire(now);
                    prop_assert_eq!(seat.turn.holder == TurnHolder::None, free);
                    cue
                }
            };
            match cue {
                Some(ExportCue::Pause) => { prop_assert!(!paused); paused = true; }
                Some(ExportCue::Resume) => { prop_assert!(paused); paused = false; }
                None => {}
            }
            prop_assert_eq!(paused, seat.turn.taken_back);
            prop_assert_eq!(seat.turn.turn_id.is_some(), seat.turn.holder != TurnHolder::None);
            prop_assert!(!seat.turn.taken_back || seat.turn.holder == TurnHolder::Human);
        }
    }
}
