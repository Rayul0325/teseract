//! Real connections: several games, breaks, bad peers, slow cores, the folder.
#![allow(clippy::unwrap_used, clippy::panic, clippy::print_stdout)]

mod common;

use std::io::{Read, Write};
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::thread;
use std::time::{Duration, Instant};
use std::{fs, path::Path};

use common::*;
use serde_json::json;
use teseract_core::{Actor, AiName, ClientRole, ErrorCode, RecordingId};
use teseract_link::*;

fn state(place: Place) -> ToCore {
    ToCore::GameState { place, open_recording: None, open_scene: None, used_ms_ago: 0, language: None }
}

fn heard_state(heard: &Heard, id: teseract_core::ClientId) -> bool {
    matches!(heard, Heard::Message(from, ToCore::GameState { .. }, _) if *from == id)
}

#[test]
fn two_games_at_once_with_their_own_roles() {
    let data = tempfile::tempdir().unwrap();
    let core = Core::answering(|game, message, _| {
        if let ToCore::ToolCall { id, tool, .. } = message {
            let result = json!({ "tool": tool, "to": game.id() });
            game.send(&ToGame::Reply { id: *id, outcome: Outcome::Result(result) }, vec![1, 2]).unwrap();
        }
    });
    let server = core.start(data.path());
    let (main, worker) = (hello(ClientRole::Main), hello(ClientRole::Worker));
    let (a, b) = (connect(data.path(), &main), connect(data.path(), &worker));
    wait_for("both games", || (server.games().len() == 2).then_some(()));
    a.link().send(&state(Place::World), Vec::new()).unwrap();
    b.link().send(&state(Place::Replay), Vec::new()).unwrap();
    core.wait("a", |heard| heard_state(heard, main.client_id));
    core.wait("b", |heard| heard_state(heard, worker.client_id));

    let game = |role| server.games().into_iter().find(|game| game.role() == role).unwrap();
    let (user, hidden) = (game(ClientRole::Main), game(ClientRole::Worker));
    assert_eq!((user.id(), hidden.id()), (main.client_id, worker.client_id));

    // What is for one game does not reach the other, and the user's game never gets a worker's orders.
    assert!(matches!(user.send(&ToGame::WorkerStop {}, Vec::new()), Err(LinkError::BadMessage(_))));
    hidden.send(&ToGame::WorkerStop {}, Vec::new()).unwrap();
    user.send(&ToGame::LibraryChanged { what: Library::Scenes }, Vec::new()).unwrap();
    assert_eq!(b.receive().unwrap().0, ToGame::WorkerStop {});
    assert_eq!(a.receive().unwrap().0, ToGame::LibraryChanged { what: Library::Scenes });
    let wrong = user.request(
        |id| ToGame::PreviewRequest {
            id,
            recording_id: RecordingId::random(),
            count: 1,
            width: 640,
            height: 360,
            show_hud: false,
            show_hand: false,
            show_nametags: false,
            show_chat: false,
            show_boss_bar: false,
            show_scoreboard: false,
            show_titles: false,
            show_action_bar: false,
            show_hotbar: false,
            visible: std::collections::BTreeMap::new(),
            eyes: Vec::new(),
            look: Vec::new(),
            falls: None,
        },
        Vec::new(),
    );
    assert!(matches!(wrong, Err(LinkError::BadMessage(_))));

    // The editor uses a tool; a background game may not.
    thread::scope(|scope| {
        for (link, may) in [(&a, true), (&b, false)] {
            let call = |id| ToCore::ToolCall { id, tool: "status".to_owned(), args: json!({}) };
            let pending = link.link().request(call, Vec::new()).unwrap();
            scope.spawn(|| while link.receive().is_ok() {});
            let (outcome, body) = pending.wait(LONG).unwrap();
            match outcome {
                Outcome::Result(result) => {
                    assert!(may);
                    assert_eq!(result["to"], json!(main.client_id));
                    assert_eq!(body, [1, 2]);
                }
                Outcome::Error(error) => {
                    assert!(!may);
                    assert_eq!(error["error"], "unsupported");
                }
            }
            link.link().close();
        }
    });
    core.wait("a to go", |heard| *heard == Heard::Gone(main.client_id));
    core.wait("b to go", |heard| *heard == Heard::Gone(worker.client_id));
}

#[test]
fn a_game_that_comes_back_replaces_its_old_link() {
    let data = tempfile::tempdir().unwrap();
    let core = Arc::new(Core::default());
    let server = core.start(data.path());
    let me = hello(ClientRole::Main);
    let old = connect(data.path(), &me);
    core.wait("the first", |heard| *heard == Heard::Connected(me.client_id));
    // Nobody noticed that the old link is dead.
    let new = connect(data.path(), &me);
    new.link().send(&state(Place::Menu), Vec::new()).unwrap();
    core.wait("the new one", |heard| heard_state(heard, me.client_id));
    let calls: Vec<_> = core
        .heard
        .lock()
        .unwrap()
        .iter()
        .filter(|heard| !heard_state(heard, me.client_id))
        .cloned()
        .collect();
    let id = me.client_id;
    assert_eq!(calls, [Heard::Connected(id), Heard::Gone(id), Heard::Connected(id)]);
    assert_eq!(server.games().len(), 1);
    assert!(matches!(old.receive(), Err(LinkError::Closed)));
}

#[test]
fn refusals_reach_the_game() {
    let data = tempfile::tempdir().unwrap();
    let core = Arc::new(Core::default());
    let place = LinkPlace::new(data.path());
    let server =
        core.start_with(data.path(), ServerOptions { protocols: 2..=3, ..ServerOptions::new("0.5.0") });
    let refused = |hello: &Hello| match GameLink::connect(&place, hello, LONG) {
        Err(LinkError::Refused(refused)) => *refused,
        Err(other) => panic!("{other}"),
        Ok(_) => panic!("it was let in"),
    };

    let old_mod = Hello { core_version: "0.1.0".to_owned(), ..hello(ClientRole::Main) };
    let answer = refused(&old_mod);
    assert_eq!((answer.action, answer.error.error), (RefusedAction::UpdateMod, ErrorCode::Unsupported));
    assert_eq!((answer.protocol_min, answer.protocol_max), (2, 3));

    let new_mod = Hello {
        core_version: "0.6.0".to_owned(),
        protocol_min: 4,
        protocol_max: 4,
        ..hello(ClientRole::Main)
    };
    core.busy.store(true, Ordering::SeqCst);
    assert_eq!(refused(&new_mod).action, RefusedAction::RetryLater);
    core.busy.store(false, Ordering::SeqCst);
    assert_eq!(refused(&new_mod).action, RefusedAction::StartYours);
    core.wait("the core to give way", |heard| *heard == Heard::GaveWay);
    assert!(!core.heard.lock().unwrap().iter().any(|heard| matches!(heard, Heard::Connected(_))));

    // The next core can start at once.
    server.stop(GoodbyeReason::ReplaceCore);
    let next =
        core.start_with(data.path(), ServerOptions { protocols: 2..=4, ..ServerOptions::new("0.6.0") });
    GameLink::connect(&place, &new_mod, LONG).unwrap();
    drop(next);
}

/// A hidden game opens the graphics card as soon as it is welcome, and is not ended at once from then on. So the core must know
/// before the game does, and a game that has to end must not hear it at all.
#[test]
fn nobody_is_welcome_before_the_core_has_agreed() {
    let data = tempfile::tempdir().unwrap();
    let (late, early) = (hello(ClientRole::Worker), hello(ClientRole::Worker));
    let is_agreed = Arc::new(AtomicBool::new(false));
    let door = {
        let (is_agreed, late) = (Arc::clone(&is_agreed), late.client_id);
        move |hello: &Hello| {
            if hello.client_id == late {
                return false;
            }
            // Long enough for a welcome that did not wait for this.
            thread::sleep(Duration::from_millis(300));
            is_agreed.store(true, Ordering::SeqCst);
            true
        }
    };
    let core = Arc::new(Core { door: Some(Box::new(door)), ..Core::default() });
    let server = core.start(data.path());
    let place = LinkPlace::new(data.path());

    let why = GameLink::connect(&place, &late, LONG).err();
    assert!(why.as_ref().is_some_and(|why| !matches!(why, LinkError::Refused(_))), "not a word: {why:?}");

    let welcome = GameLink::connect(&place, &early, LONG);
    assert!(welcome.is_ok() && is_agreed.load(Ordering::SeqCst), "it was welcome before the core had agreed");
    core.wait("the one that may come in", |heard| *heard == Heard::Connected(early.client_id));
    assert!(!core.heard.lock().unwrap().contains(&Heard::Connected(late.client_id)));
    drop(server);
}

/// A game that is lost is asked to close, and nobody waits for what it was asked before.
#[test]
fn requests_can_be_given_up_while_the_link_stays() {
    let data = tempfile::tempdir().unwrap();
    let core = Arc::new(Core::default());
    let server = core.start(data.path());
    let game = connect(data.path(), &hello(ClientRole::Worker));
    let hidden = wait_for("the game", || server.games().pop());
    let ask = || {
        let by = Actor::Ai(AiName::new("test").unwrap());
        hidden.request(|id| ToGame::OpenRecording { id, recording_id: RecordingId::random(), by }, Vec::new())
    };
    let waits = ask().unwrap();
    assert!(waits.wait_for(Duration::from_millis(50)).is_none());
    hidden.link().give_up_requests();
    assert!(matches!(waits.wait_for(LONG), Some(Err(LinkError::Closed))));
    assert!(matches!(ask(), Err(LinkError::Closed)), "nor does anybody begin to wait");
    // It still hears that it should close.
    hidden.send(&ToGame::WorkerStop {}, Vec::new()).unwrap();
    wait_for("the last word", || (game.receive().unwrap().0 == ToGame::WorkerStop {}).then_some(()));
}

#[test]
fn one_core_for_each_folder() {
    let data = tempfile::tempdir().unwrap();
    let place = LinkPlace::new(data.path());
    assert!(matches!(place.connect(), Err(LinkError::NoCore)));
    let server = Arc::new(Core::default()).start(data.path());
    assert!(matches!(place.claim(), Err(LinkError::AlreadyRunning)));
    let other = tempfile::tempdir().unwrap();
    let _second = Arc::new(Core::default()).start(other.path());
    connect(data.path(), &hello(ClientRole::Main));
    server.stop(GoodbyeReason::Closing);
    assert!(matches!(place.connect(), Err(LinkError::NoCore)));
    assert_eq!(place.read_address().unwrap(), None);
    drop(place.claim().unwrap());
}

#[test]
fn what_a_killed_core_left_is_no_obstacle() {
    let data = tempfile::tempdir().unwrap();
    let place = LinkPlace::new(data.path());
    let gone = if cfg!(windows) {
        r"\\.\pipe\teseract-nobody".to_owned()
    } else {
        let socket = place.dir().join("socket");
        fs::create_dir_all(place.dir()).unwrap();
        fs::write(&socket, b"").unwrap();
        socket.to_string_lossy().into_owned()
    };
    fs::create_dir_all(place.dir()).unwrap();
    fs::write(place.dir().join("address"), gone).unwrap();
    fs::write(place.dir().join("lock"), b"").unwrap();
    fs::write(place.dir().join("old.frames"), b"").unwrap();
    assert!(place.connect().is_err());
    let _server = Arc::new(Core::default()).start(data.path());
    connect(data.path(), &hello(ClientRole::Main));
    assert!(!place.dir().join("old.frames").exists());
}

#[cfg(unix)]
#[test]
fn only_this_user_can_get_in() {
    use std::os::unix::fs::PermissionsExt;
    let data = tempfile::tempdir().unwrap();
    fs::create_dir(data.path().join("link")).unwrap();
    fs::set_permissions(data.path().join("link"), fs::Permissions::from_mode(0o777)).unwrap();
    let _server = Arc::new(Core::default()).start(data.path());
    let ring = Ring::create(&data.path().join("link"), RingShape { width: 2, height: 2, slots: 1 }).unwrap();
    let mode = |path: &Path| fs::metadata(path).unwrap().permissions().mode() & 0o777;
    assert_eq!(mode(&data.path().join("link")), 0o700);
    assert_eq!(mode(&data.path().join("link/socket")), 0o600);
    assert_eq!(mode(&ring.info().path), 0o600);
}

/// Asks Windows itself who may open the pipe: this account, and no other entry.
#[cfg(windows)]
#[test]
fn only_this_user_can_get_in() {
    let data = tempfile::tempdir().unwrap();
    let _server = Arc::new(Core::default()).start(data.path());
    let pipe = LinkPlace::new(data.path()).read_address().unwrap().unwrap();
    // Such as "pc\name","S-1-5-21-..."
    let me = std::process::Command::new("whoami").args(["/user", "/fo", "csv", "/nh"]).output().unwrap();
    let me = String::from_utf8_lossy(&me.stdout).trim().rsplit(',').next().unwrap().replace('"', "");
    assert!(me.starts_with("S-1-"), "{me}");
    assert_eq!(windows::who_may_enter(&pipe), [me]);
}

#[cfg(windows)]
#[allow(unsafe_code)]
mod windows {
    use std::fs::OpenOptions;
    use std::os::windows::io::AsRawHandle;
    use std::ptr::null_mut;

    use windows_sys::Win32::Foundation::LocalFree;
    use windows_sys::Win32::Security::Authorization::{
        ConvertSidToStringSidW, GetSecurityInfo, SE_KERNEL_OBJECT,
    };
    use windows_sys::Win32::Security::{ACCESS_ALLOWED_ACE, ACL, DACL_SECURITY_INFORMATION, GetAce};

    /// The accounts in the list of the pipe. Every entry has to allow something: one that forbids fails here.
    pub fn who_may_enter(pipe: &str) -> Vec<String> {
        let pipe = OpenOptions::new().read(true).write(true).open(pipe).unwrap();
        let (mut list, mut all): (*mut ACL, _) = (null_mut(), null_mut());
        // SAFETY: an open pipe, and room for the two answers. `list` points into `all`, which is freed at the end.
        let failed = unsafe {
            GetSecurityInfo(
                pipe.as_raw_handle(),
                SE_KERNEL_OBJECT,
                DACL_SECURITY_INFORMATION,
                null_mut(),
                null_mut(),
                &raw mut list,
                null_mut(),
                &raw mut all,
            )
        };
        assert_eq!(failed, 0);
        assert!(!list.is_null(), "a pipe without a list is open for everybody");
        // SAFETY: Windows gave this list, and it is not null.
        let count = u32::from(unsafe { (*list).AceCount });
        let names = (0..count).map(|at| {
            let mut entry = null_mut();
            // SAFETY: the list from above and room for the answer.
            assert_ne!(unsafe { GetAce(list, at, &raw mut entry) }, 0);
            let entry = entry.cast::<ACCESS_ALLOWED_ACE>();
            // SAFETY: every kind of entry begins with this header.
            assert_eq!(unsafe { (*entry).Header.AceType }, 0, "an entry that does not allow something");
            let mut name = null_mut();
            // SAFETY: in an entry of this kind the account begins at `SidStart`. The text ends with a zero.
            unsafe {
                assert_ne!(ConvertSidToStringSidW((&raw mut (*entry).SidStart).cast(), &raw mut name), 0);
                let length = (0..).take_while(|at| *name.add(*at) != 0).count();
                let text = String::from_utf16_lossy(std::slice::from_raw_parts(name, length));
                LocalFree(name.cast());
                text
            }
        });
        let names = names.collect();
        // SAFETY: from `GetSecurityInfo`, and not used any more.
        unsafe { LocalFree(all) };
        names
    }
}

/// A folder with a very long name still works: socket names have little room.
#[test]
fn a_long_folder_name_works() {
    let data = tempfile::tempdir().unwrap();
    let long = data.path().join("a".repeat(90)).join("마인크래프트");
    let server = Arc::new(Core::default()).start(&long);
    connect(&long, &hello(ClientRole::Main));
    let address = LinkPlace::new(&long).read_address().unwrap().unwrap();
    drop(server);
    assert!(cfg!(windows) || !Path::new(&address).parent().unwrap().exists());
}

#[test]
fn bad_peers_hurt_nobody_else() {
    let data = tempfile::tempdir().unwrap();
    let core = Arc::new(Core::default());
    let server = core.start(data.path());
    let place = LinkPlace::new(data.path());
    let good = hello(ClientRole::Main);
    let game = connect(data.path(), &good);

    let first_words = |rest: &[u8]| {
        let mut stream = place.connect().unwrap();
        stream.write_all(rest).unwrap();
        stream
    };
    let mut greeting = PREAMBLE.to_vec();
    write_frame(&mut greeting, &serde_json::to_vec(&hello(ClientRole::Worker)).unwrap(), &[]).unwrap();
    let after_greeting = |rest: &[u8]| [&greeting, rest].concat();
    let huge = [0xff; 8];
    let mut no_type = Vec::new();
    write_frame(&mut no_type, b"{\"nonsense\": true}", &[]).unwrap();
    let cases = [
        b"GET / HTTP/1.1\r\n\r\n".to_vec(),
        [PREAMBLE.as_slice(), &huge].concat(),
        [PREAMBLE.as_slice(), &no_type].concat(),
        after_greeting(&huge),
        after_greeting(&no_type),
        after_greeting(&body_of(5, 5000)),
    ];
    for bytes in cases {
        let mut stream = first_words(&bytes);
        stream.set_timeout(Some(LONG)).unwrap();
        // It is thrown out. Whatever came before (a welcome, a goodbye) is whole.
        let mut rest = Vec::new();
        let _ = stream.read_to_end(&mut rest);
        let mut rest = rest.as_slice();
        while let Ok(Some(_)) = read_frame(&mut rest, LIMITS) {}
        assert!(rest.is_empty());
    }
    game.link().send(&state(Place::Menu), Vec::new()).unwrap();
    core.wait("the good game", |heard| heard_state(heard, good.client_id));
    wait_for("the others to be gone", || (server.games().len() == 1).then_some(()));
}

#[test]
fn a_broken_message_is_answered_and_the_link_goes_on() {
    let data = tempfile::tempdir().unwrap();
    let core = Arc::new(Core::default());
    let _server = core.start(data.path());
    let me = hello(ClientRole::Main);
    let mut stream = LinkPlace::new(data.path()).connect().unwrap();
    stream.set_timeout(Some(LONG)).unwrap();
    stream.write_all(PREAMBLE).unwrap();
    let state = serde_json::to_value(state(Place::Menu)).unwrap();
    for head in [
        serde_json::to_value(&me).unwrap(),
        json!({"type": "tool_call", "id": 5}),
        json!({"type": "from_the_future", "id": 6}),
        json!({"type": "from_the_future"}),
        json!({"type": "worker_state", "state": "busy"}),
        state,
    ] {
        write_frame(&mut stream, head.to_string().as_bytes(), &[]).unwrap();
    }
    let mut answers = Vec::new();
    while answers.len() < 2 {
        let (head, _) = read_frame(&mut stream, LIMITS).unwrap().unwrap();
        if let Ok(Decoded::Known(ToGame::Reply { id, outcome: Outcome::Error(error) })) = Decoded::read(&head)
        {
            answers.push((id, error.error));
        }
    }
    assert_eq!(answers, [(5, ErrorCode::Internal), (6, ErrorCode::Unsupported)]);
    core.wait("the rest", |heard| heard_state(heard, me.client_id));
    let bad: Vec<_> =
        core.heard.lock().unwrap().iter().filter(|h| matches!(h, Heard::Bad(..))).cloned().collect();
    let kinds: Vec<_> =
        bad.iter().map(|bad| if let Heard::Bad(_, bad) = bad { &bad.kind } else { "" }).collect();
    assert_eq!(kinds, ["tool_call", "worker_state"]);
}

/// The thread of the game adds a step every tick while the core does not read at all.
#[test]
fn a_slow_core_never_makes_the_game_wait() {
    let data = tempfile::tempdir().unwrap();
    let stuck = Arc::new(AtomicBool::new(true));
    let core = Core::answering({
        let stuck = Arc::clone(&stuck);
        move |game, message, _| {
            while stuck.load(Ordering::SeqCst) {
                thread::sleep(Duration::from_millis(5));
            }
            if let ToCore::RecordingContinue { recording_id } = message {
                game.send(&Inbox::from_the_start(*recording_id).into(), Vec::new()).unwrap();
            }
            if let ToCore::Recording { recording_id, seq, .. } = message {
                let ack = Ack { recording_id: *recording_id, next: seq + 1, resend: false }.into();
                game.send(&ack, Vec::new()).unwrap();
            }
        }
    });
    let _server = core.start(data.path());
    let mut recorder = Recorder::start(data.path(), hello(ClientRole::Main), 256 << 20);
    let mut times = Vec::new();
    recorder.push(started(), Vec::new(), 0).unwrap();
    for tick in 0..400 {
        let body = body_of(tick, 100_000);
        let start = Instant::now();
        recorder.push(packets(tick), body, tick).unwrap();
        times.push(start.elapsed());
    }
    recorder.push(stopped(400), Vec::new(), 400).unwrap();
    assert!(recorder.outbox.lock().unwrap().bytes() > 40_000_000, "the core was not slow");
    // Getting here at all means that nothing waited for the core. A tick has 50 ms. The slowest ones only show
    // how busy the test computer is, so the middle one counts.
    times.sort();
    assert!(
        times[200] < Duration::from_millis(2),
        "a step takes {:?}, the slowest {:?}",
        times[200],
        times[399]
    );
    stuck.store(false, Ordering::SeqCst);
    recorder.wait_done();
}

#[test]
fn a_game_that_hangs_is_dropped_and_the_core_does_not_wait() {
    let data = tempfile::tempdir().unwrap();
    let core = Arc::new(Core::default());
    let server = core.start(data.path());
    let me = hello(ClientRole::Main);
    // It never reads.
    let _game = connect(data.path(), &me);
    let game = wait_for("the game", || server.games().pop());
    let note = ToGame::Thumbnail { scene_id: teseract_core::SceneId::random(), by: None, at: None };
    let start = Instant::now();
    let sent = (0..200).take_while(|_| game.send(&note, vec![0; 1 << 20]).is_ok()).count();
    assert!((60..80).contains(&sent), "{sent}");
    assert!(start.elapsed() < Duration::from_secs(5));
    core.wait("it to be dropped", |heard| *heard == Heard::Gone(me.client_id));
}

#[test]
fn waiting_for_an_answer_ends_with_the_link() {
    let data = tempfile::tempdir().unwrap();
    let server = Arc::new(Core::default()).start(data.path());
    let game = connect(data.path(), &hello(ClientRole::Main));
    let user = wait_for("the game", || server.games().pop());
    let ask = || {
        let request = |id| ToGame::CloseRecording { id, by: teseract_core::Actor::Human };
        user.request(request, Vec::new()).unwrap()
    };
    assert!(matches!(ask().wait(Duration::from_millis(30)), Err(LinkError::TimedOut)));
    let pending = ask();
    game.link().close();
    assert!(matches!(pending.wait(LONG), Err(LinkError::Closed)));
}

#[test]
fn a_recording_is_streamed_only_as_fast_as_the_game_takes_it() {
    let data = tempfile::tempdir().unwrap();
    let sent = Arc::new(AtomicU64::new(0));
    let core = Core::answering({
        let sent = Arc::clone(&sent);
        move |game, message, _| {
            let ToCore::ReplayRead { stream, tick, .. } = *message else { return };
            let out = game.open_stream(stream);
            let sent = Arc::clone(&sent);
            thread::spawn(move || {
                // The best start before the tick, then everything after it.
                let start = tick / 100 * 100;
                assert!(out.send(&StreamItem::StartState { tick: start }, &body_of(start, 3_000_000)));
                for tick in start..start + 50 {
                    let item = StreamItem::Packets { from_tick: tick, to_tick: tick };
                    if !out.send(&item, &body_of(tick, 200_000)) {
                        return;
                    }
                    sent.fetch_add(200_000, Ordering::SeqCst);
                }
                out.end(None);
            });
        }
    });
    let _server = core.start(data.path());
    let game = connect(data.path(), &hello(ClientRole::Main));
    let read = |stream, tick, credit| {
        let recording_id = RecordingId::random();
        game.link().send(&ToCore::ReplayRead { stream, recording_id, tick, credit }, Vec::new()).unwrap();
    };
    read(1, 250, 4_000_000);
    let mut state = Vec::new();
    loop {
        let (message, body) = game.receive().unwrap();
        let ToGame::StreamData { stream: 1, item: StreamItem::StartState { tick: 200 }, more } = message
        else {
            panic!("{message:?}")
        };
        state.extend(body);
        if !more {
            break;
        }
    }
    assert!(state == body_of(200, 3_000_000));
    // About 1 MB of credit is left: 5 or 6 more steps, then silence.
    thread::sleep(Duration::from_millis(200));
    let first = sent.load(Ordering::SeqCst);
    assert!((1_000_000..=1_200_000).contains(&first), "{first}");
    game.link().send(&ToCore::StreamCredit { stream: 1, bytes: 1_000_000 }, Vec::new()).unwrap();
    wait_for("more", || (sent.load(Ordering::SeqCst) >= first + 800_000).then_some(()));

    // A jump: the old stream ends, a new one begins.
    game.link().send(&ToCore::StreamClose { stream: 1 }, Vec::new()).unwrap();
    read(2, 30, u64::MAX);
    let mut ticks = Vec::new();
    loop {
        match game.receive().unwrap().0 {
            ToGame::StreamData { stream: 2, item: StreamItem::Packets { from_tick, .. }, .. } => {
                ticks.push(from_tick);
            }
            ToGame::StreamEnd { stream, error } => {
                assert_eq!((stream, error), (2, None));
                break;
            }
            _ => {}
        }
    }
    assert_eq!(ticks, (0..50).collect::<Vec<_>>());
}

#[test]
fn endless_credit_does_not_drop_a_slow_game() {
    let data = tempfile::tempdir().unwrap();
    let core = Core::answering(|game, message, _| {
        let ToCore::PackRead { stream, .. } = *message else { return };
        let out = game.open_stream(stream);
        thread::spawn(move || {
            assert!(out.send(&StreamItem::Pack { offset: 0 }, &vec![7; 100 << 20]));
            out.end(None);
        });
    });
    let _server = core.start(data.path());
    let game = connect(data.path(), &hello(ClientRole::Main));
    let read = ToCore::PackRead { stream: 1, sha256: String::new(), credit: u64::MAX };
    game.link().send(&read, Vec::new()).unwrap();
    thread::sleep(Duration::from_millis(500));
    let mut bytes = 0;
    while let (ToGame::StreamData { .. }, body) = game.receive().unwrap() {
        bytes += body.len();
    }
    assert_eq!(bytes, 100 << 20);
}

/// The game may close a stream, or give credit, before the program gets around to opening it.
#[test]
fn what_comes_before_a_stream_is_opened_counts() {
    let data = tempfile::tempdir().unwrap();
    let core = Arc::new(Core::default());
    let server = core.start(data.path());
    let game = connect(data.path(), &hello(ClientRole::Main));
    let read = |stream| ToCore::PackRead { stream, sha256: String::new(), credit: 1 };
    let say = |message: &ToCore| game.link().send(message, Vec::new()).unwrap();
    say(&read(1));
    say(&ToCore::StreamClose { stream: 1 });
    say(&read(2));
    say(&ToCore::StreamCredit { stream: 2, bytes: 3_000_000 });
    say(&state(Place::Menu));
    core.wait("all of it", |heard| matches!(heard, Heard::Message(_, ToCore::GameState { .. }, _)));
    let user = server.games().pop().unwrap();
    let item = StreamItem::Pack { offset: 0 };
    assert!(!user.open_stream(1).send(&item, &[1]), "it was closed");
    assert!(!user.open_stream(7).send(&item, &[1]), "nobody asked for it");
    // More than the first credit alone allows.
    let (sender, done) = std::sync::mpsc::channel();
    thread::spawn(move || {
        let out = user.open_stream(2);
        sender.send(out.send(&item, &vec![0; 2 << 20])).unwrap();
        out.end(None);
    });
    assert!(done.recv_timeout(LONG).unwrap());
    let mut streams = Vec::new();
    loop {
        match game.receive().unwrap().0 {
            ToGame::StreamData { stream, .. } => streams.push(stream),
            ToGame::StreamEnd { stream, .. } => break assert_eq!(stream, 2),
            other => panic!("{other:?}"),
        }
    }
    assert_eq!(streams, [2, 2]);
}

/// A message without sense ends the link, but the program hears of it first and can end the recording.
#[test]
fn a_message_that_cannot_be_read_at_all_is_reported() {
    let data = tempfile::tempdir().unwrap();
    let core = Arc::new(Core::default());
    let _server = core.start(data.path());
    for junk in [b"no JSON".as_slice(), b"{\"seq\": 4}"] {
        let me = hello(ClientRole::Main);
        let game = connect(data.path(), &me);
        game.link().send_head(junk.to_vec(), Vec::new()).unwrap();
        assert_eq!(game.receive().unwrap().0, ToGame::Goodbye { reason: GoodbyeReason::BadPeer });
        core.wait("it to go", |heard| *heard == Heard::Gone(me.client_id));
        let heard = core.heard.lock().unwrap();
        let bad = |heard: &Heard| matches!(heard, Heard::Bad(id, bad) if *id == me.client_id && bad.kind.is_empty());
        assert!(heard.iter().any(bad));
    }
}

#[test]
fn an_ai_cannot_reach_the_users_game_through_the_server() {
    let data = tempfile::tempdir().unwrap();
    let server = Arc::new(Core::default()).start(data.path());
    let game = connect(data.path(), &hello(ClientRole::Main));
    let user = wait_for("the game", || server.games().pop());
    let open = |by: &str| {
        let by = by.parse().unwrap();
        user.request(|id| ToGame::OpenRecording { id, recording_id: RecordingId::random(), by }, Vec::new())
    };
    assert!(matches!(open("ai:claude-code"), Err(LinkError::BadMessage(_))));
    let _pending = open("human").unwrap();
    // The refused one left no trace.
    match game.receive().unwrap().0 {
        ToGame::OpenRecording { by, .. } => assert_eq!(by.to_string(), "human"),
        other => panic!("{other:?}"),
    }
}

#[test]
fn stopping_says_goodbye() {
    let data = tempfile::tempdir().unwrap();
    let core = Arc::new(Core::default());
    let server = core.start(data.path());
    let game = connect(data.path(), &hello(ClientRole::Main));
    wait_for("the game", || server.games().pop());
    server.stop(GoodbyeReason::ReplaceCore);
    assert_eq!(game.receive().unwrap().0, ToGame::Goodbye { reason: GoodbyeReason::ReplaceCore });
    assert!(matches!(game.receive(), Err(LinkError::Closed)));
}

/// Games look for the core all the time while it starts.
#[test]
fn a_core_can_start_while_games_are_looking_for_it() {
    let data = tempfile::tempdir().unwrap();
    let place = LinkPlace::new(data.path());
    let stop = AtomicBool::new(false);
    thread::scope(|scope| {
        for _ in 0..4 {
            scope.spawn(|| {
                while !stop.load(Ordering::SeqCst) {
                    let _ = GameLink::connect(&place, &hello(ClientRole::Main), LONG);
                }
            });
            scope.spawn(|| {
                while !stop.load(Ordering::SeqCst) {
                    let _ = place.read_address();
                }
            });
        }
        for _ in 0..30 {
            // A killed core leaves its address, which the next one replaces while someone reads it.
            let _ = fs::write(place.dir().join("address"), "nobody-is-here");
            let server = Arc::new(Core::default()).start(data.path());
            connect(data.path(), &hello(ClientRole::Main));
            server.stop(GoodbyeReason::Closing);
        }
        stop.store(true, Ordering::SeqCst);
    });
}

#[test]
fn many_short_links_leave_nothing_behind() {
    let data = tempfile::tempdir().unwrap();
    let core = Arc::new(Core::default());
    let server = core.start(data.path());
    for _ in 0..200 {
        connect(data.path(), &hello(ClientRole::Main));
    }
    wait_for("all to go", || server.games().is_empty().then_some(()));
    let heard = core.heard.lock().unwrap();
    let count = |is_it: fn(&Heard) -> bool| heard.iter().filter(|heard| is_it(heard)).count();
    let came = count(|heard| matches!(heard, Heard::Connected(_)));
    assert_eq!(came, count(|heard| matches!(heard, Heard::Gone(_))));
}

/// Two games are connected and nothing happens. Run with `--release --ignored --nocapture`.
#[cfg(unix)]
#[test]
#[ignore = "a measurement"]
fn idle_costs_nothing() {
    let data = tempfile::tempdir().unwrap();
    let server = Arc::new(Core::default()).start(data.path());
    let _games = [ClientRole::Main, ClientRole::Worker].map(|role| connect(data.path(), &hello(role)));
    wait_for("both games", || (server.games().len() == 2).then_some(()));
    let used = || {
        let id = std::process::id().to_string();
        let answer = std::process::Command::new("ps").args(["-o", "time=,rss=", "-p", &id]).output().unwrap();
        String::from_utf8(answer.stdout).unwrap().trim().to_owned()
    };
    let before = used();
    thread::sleep(Duration::from_secs(20));
    println!("CPU time and memory (KB) before: {before}, after 20 s: {}", used());
}

/// The game quits right after its last step, and the core notices while writing an answer. What the game had
/// sent is still there and must be handled.
#[test]
fn what_arrived_before_the_game_left_is_handled() {
    for says_goodbye in [true, false] {
        let data = tempfile::tempdir().unwrap();
        let core = Core::answering(|game, message, _| {
            if let ToCore::GameState { .. } = message {
                thread::sleep(Duration::from_millis(2));
                let note = ToGame::LibraryChanged { what: Library::Scenes };
                let _ = game.send(&note, vec![0; 200_000]);
            }
        });
        let _server = core.start(data.path());
        let me = hello(ClientRole::Main);
        let mut stream = LinkPlace::new(data.path()).connect().unwrap();
        stream.write_all(PREAMBLE).unwrap();
        write_frame(&mut stream, &serde_json::to_vec(&me).unwrap(), &[]).unwrap();
        for _ in 0..100 {
            write_frame(&mut stream, &serde_json::to_vec(&state(Place::Menu)).unwrap(), &[]).unwrap();
        }
        if says_goodbye {
            write_frame(&mut stream, br#"{"type":"goodbye","reason":"closing"}"#, &[]).unwrap();
        }
        drop(stream);
        core.wait("it to go", |heard| *heard == Heard::Gone(me.client_id));
        let heard = core.heard.lock().unwrap();
        assert_eq!(heard.iter().filter(|heard| heard_state(heard, me.client_id)).count(), 100);
        assert_eq!(
            heard.iter().any(|h| matches!(h, Heard::Message(_, ToCore::Goodbye { .. }, _))),
            says_goodbye
        );
    }
}

/// Everything a game says can be there before the core has even looked at the connection.
#[test]
fn a_very_short_visit_is_heard() {
    let data = tempfile::tempdir().unwrap();
    let core = Arc::new(Core::default());
    let _server = core.start(data.path());
    let place = LinkPlace::new(data.path());
    // Fewer than the 64 connections the core takes at once: on a busy computer all of them can be open together.
    let visitors: Vec<_> = (0..50).map(|_| hello(ClientRole::Main)).collect();
    for me in &visitors {
        let mut bytes = PREAMBLE.to_vec();
        write_frame(&mut bytes, &serde_json::to_vec(me).unwrap(), &[]).unwrap();
        write_frame(&mut bytes, &serde_json::to_vec(&state(Place::Menu)).unwrap(), &[]).unwrap();
        place.connect().unwrap().write_all(&bytes).unwrap();
    }
    for me in &visitors {
        core.wait("a visitor", |heard| heard_state(heard, me.client_id));
    }
}

/// Windows does not let anybody delete the folder of a running core.
#[cfg(unix)]
#[test]
fn a_server_stops_although_its_folder_is_gone() {
    for made_again in [false, true] {
        let space = tempfile::tempdir().unwrap();
        let data = space.path().join("data");
        let server = Arc::new(Core::default()).start(&data);
        let game = connect(&data, &hello(ClientRole::Main));
        std::fs::remove_dir_all(&data).unwrap();
        // The next core has the same place. What is there now belongs to that one.
        let next = made_again.then(|| Arc::new(Core::default()).start(&data));
        let (done, is_done) = std::sync::mpsc::channel();
        std::thread::spawn(move || {
            server.stop(GoodbyeReason::Closing);
            done.send(()).unwrap();
        });
        is_done.recv_timeout(Duration::from_secs(20)).expect("the server waits forever");
        drop(game);
        if let Some(next) = next {
            drop(connect(&data, &hello(ClientRole::Main)));
            next.stop(GoodbyeReason::Closing);
            assert!(LinkPlace::new(&data).connect().is_err());
        }
    }
}
