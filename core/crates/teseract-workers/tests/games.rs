//! Real programs: starting, working, breaking and ending.
#![allow(clippy::unwrap_used, clippy::panic, clippy::print_stdout)]

mod common;

use std::fs;
use std::path::Path;
use std::sync::atomic::{AtomicU32, Ordering};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

use common::*;
use serde_json::{Value, json};
use teseract_core::{BusyReason, ClientId, ClientRole, Error, Language, RecordingId, Settings, WorkerState};
use teseract_link::{GameLink, Graphics, LinkPlace, ToCore};
use teseract_workers::*;

fn no_one() -> Arc<dyn Holder> {
    Arc::new(())
}

#[test]
fn draws_in_a_game_of_its_own_and_uses_it_again() {
    let user = User::new(json!({"says": "hello from the game"}));
    let core = Core::with(&user, limits());
    assert!(core.workers.view(Language::En).games.is_empty() && !core.workers.is_working());
    let recording = RecordingId::random();
    let first = core.preview("claude-code", recording).unwrap();
    // It stays, with the recording open.
    let view = wait_for("the game to be idle", || {
        let view = core.workers.view(Language::En);
        (view.games[0].state == WorkerState::Ready).then_some(view)
    });
    let game = &view.games[0];
    assert_eq!((game.client_id, game.number, game.open_recording), (first, 1, Some(recording)));
    assert!(game.closes_in_seconds.unwrap() <= 20 && game.working_for.is_none());
    assert_eq!(game.mc_version, "26.4.1");

    let lease = core.workers.ask(ask(Work::Export, "b", recording), no_one()).unwrap().wait().unwrap();
    assert_eq!((lease.game(), lease.open_recording()), (first, Some(recording)));
    let view = core.workers.view(Language::En);
    assert_eq!(
        (view.games[0].state, view.games[0].working_for.as_deref()),
        (WorkerState::Busy, Some("ai:b"))
    );
    assert!(core.workers.is_working());
    drop(lease);
    assert!(!core.workers.is_working());

    // What it was started with.
    let reports = user.reports();
    assert_eq!(reports.len(), 1);
    let args: Vec<&str> =
        reports[0]["args"].as_array().unwrap().iter().map(|arg| arg.as_str().unwrap()).collect();
    let after = |name: &str| args[args.iter().position(|arg| *arg == name).unwrap() + 1];
    assert!(args.contains(&"-Xmx1024m") && !args.contains(&"-Xmx8G"));
    let workers = user.data().join("workers");
    assert_eq!(
        (Path::new(after("--gameDir")), Path::new(after("--assetsDir"))),
        (&*workers.join("1"), &*workers.join("assets"))
    );
    assert_eq!(after("--accessToken"), "none");
    assert!(args.contains(&"-Dsome.log=logs") && args.contains(&"-Djna.tmpdir=natives"));
    let folder = user.data().join("workers/1");
    assert_eq!(
        fs::canonicalize(reports[0]["folder"].as_str().unwrap()).unwrap(),
        fs::canonicalize(&folder).unwrap()
    );
    assert!(fs::read_to_string(user.data().join("workers/1.log")).unwrap().contains("hello from the game"));
    core.stop();
    assert_eq!(user.running(), 0);
}

#[test]
fn nothing_in_the_folder_of_the_user_changes() {
    let user = User::new(json!({}));
    let before = everything(&user.game);
    let folder = user.data().join("workers/1");
    for round in 0..3 {
        let core = Core::with(&user, limits());
        core.preview("a", RecordingId::random()).unwrap();
        // The game changed everything it has, in its own folder.
        assert_eq!(fs::read_to_string(folder.join("options.txt")).unwrap(), "rewritten:true\n");
        assert_eq!(fs::read_to_string(folder.join("mods/sodium.jar")).unwrap(), "rewritten by a mod");
        assert!(folder.join("config/added by a mod.txt").exists() && folder.join("saves").exists());
        assert!(!folder.join("shaderpacks/going.old").exists());
        // Not everything comes along.
        for left_out in
            ["config/accounts.json", "mods/notes.txt", "saves/World", "launcher_accounts.json", "bin"]
        {
            assert!(!folder.join(left_out).exists(), "{left_out}");
        }
        core.stop();
        assert_eq!(everything(&user.game), before, "round {round}");
    }

    // Each start begins with what the user has now, not with what the last game left behind.
    write(&user.game.join("config/iris.properties"), "shaderPack=other.zip\n");
    write(
        &user.game.join("config/pretend.json"),
        &json!({"out": user.out, "do": ["crash at start"]}).to_string(),
    );
    let core = Core::with(&user, limits());
    let shared = user.data().join("workers/assets");
    fs::write(folder.join("leftover"), "x").unwrap();
    // Kept from the start until the pretend game writes over it: look at copies the game cannot know.
    core.preview("a", RecordingId::random()).unwrap_err();
    assert!(!folder.join("leftover").exists());
    assert!(shared.join("skins/added by a mod.txt").exists());
    core.stop();
}

#[test]
fn the_folder_is_ready_before_the_game_starts() {
    let user = User::new(json!({}));
    // A game that cannot start touches nothing, so everything is as it was prepared.
    let mut told = user.told();
    told.java = user.game.join("libraries/c.jar");
    let core = Core::start(&user.data(), limits());
    core.workers.remember(&hello(ClientRole::Main, "26.4.1"), told).unwrap();
    let error = core.preview("a", RecordingId::random()).unwrap_err();
    assert!(matches!(error, Error::WorkerFailed { .. } | Error::Internal { .. }), "{error:?}");
    let folder = user.data().join("workers/1");
    for name in [
        "mods/sodium.jar",
        "config/iris.properties",
        "config/deep/settings.json",
        "shaderpacks/팩.zip.txt",
        "resourcepacks/pack/pack.mcmeta",
    ] {
        assert_eq!(fs::read(folder.join(name)).unwrap(), fs::read(user.game.join(name)).unwrap(), "{name}");
    }
    let options = fs::read_to_string(folder.join("options.txt")).unwrap();
    assert!(options.contains("renderDistance:12\n") && options.contains("fullscreen:false\n"));
    assert!(options.contains("soundCategory_master:0.0\n") && !options.contains("example.org"));
    let assets = user.data().join("workers/assets");
    assert_eq!(fs::read_to_string(assets.join(object("one"))).unwrap(), "one");
    assert!(assets.join("indexes/31.json").exists());
    core.stop();
}

#[test]
fn a_game_that_breaks_once_is_replaced_and_the_work_goes_on() {
    let short = WorkerLimits {
        start_silence: Duration::from_secs(5),
        work_silence: Duration::from_secs(5),
        ..limits()
    };
    let cases = [
        "crash at start",
        "crash when connected",
        "crash at work",
        "cut the link",
        "hang at start",
        "hang at work with child",
        "crash at work with child",
    ];
    // Side by side, since the ones that hang take their time.
    thread::scope(|scope| {
        for broken in cases {
            let short = short.clone();
            scope.spawn(move || {
                let user = User::new(json!({"do": [broken, "good"]}));
                let core = Core::with(&user, short);
                let id = core.preview("a", RecordingId::random());
                assert!(id.is_ok(), "{broken}: {id:?}");
                assert_eq!(user.starts(), 2, "{broken}");
                wait_for("the broken game to be gone", || (user.running() == 1).then_some(()));
                core.stop();
                assert_eq!(user.running(), 0, "{broken}");
            });
        }
    });
}

#[test]
fn a_game_that_always_breaks_is_reported_and_not_started_again_and_again() {
    let short = WorkerLimits {
        start_silence: Duration::from_secs(5),
        work_silence: Duration::from_secs(5),
        ..limits()
    };
    thread::scope(|scope| {
        for broken in ["crash at start", "crash at work", "hang at start", "cut the link", "crash when ready"]
        {
            let short = short.clone();
            scope.spawn(move || {
                let user = User::new(json!({"do": [broken]}));
                let core = Core::with(&user, short);
                for _ in 0..5 {
                    let error = core.preview("a", RecordingId::random()).unwrap_err();
                    assert!(matches!(error, Error::WorkerFailed { .. }), "{broken}: {error:?}");
                }
                let starts = user.starts();
                assert!((2..=3).contains(&starts) || broken == "crash when ready", "{broken}: {starts}");
                assert!(starts <= 12, "{broken}: {starts}");
                core.stop();
                assert_eq!(user.running(), 0, "{broken}");
            });
        }
    });
}

#[test]
fn idle_games_close_and_stubborn_ones_are_ended() {
    let user = User::new(json!({"do": ["good", "never closes with child"]}));
    let core = Core::with(&user, WorkerLimits { idle: Duration::from_millis(500), ..limits() });
    for round in 0..2 {
        core.preview("a", RecordingId::random()).unwrap();
        // The second time there is also the program the game started.
        wait_for("the game", || (user.running() > round).then_some(()));
        wait_for("the game to close", || (user.running() == 0).then_some(()));
        wait_for("the list to be empty", || core.workers.view(Language::En).games.is_empty().then_some(()));
    }
    // The first one said goodbye.
    let said = core.glue.said.lock().unwrap();
    assert_eq!(said.iter().filter(|(_, said)| matches!(said, ToCore::Goodbye { .. })).count(), 1);
    drop(said);
    core.stop();
}

/// Whoever waits for a picture hears at once that the game is lost. The game still has its time to close.
#[test]
fn a_game_whose_link_ends_closes_by_itself() {
    let user = User::new(json!({"do": ["loses the link at work, closes slowly"]}));
    let core = Core::with(&user, WorkerLimits { tries: 1, close: Duration::from_secs(20), ..limits() });
    let lease =
        core.workers.ask(ask(Work::Preview, "a", RecordingId::random()), no_one()).unwrap().wait().unwrap();
    assert!(core.draw(&lease, RecordingId::random(), 1).is_err());
    wait_for("the news", || lease.check().is_err().then_some(()));
    assert_eq!(user.closed(), 0, "nobody waits until it has closed");
    drop(lease);
    assert_eq!(core.workers.view(Language::En).games.len(), 1, "it counts until it is gone");
    wait_for("the game to close", || core.workers.view(Language::En).games.is_empty().then_some(()));
    assert_eq!((user.closed(), user.running(), core.workers.ended_by_force()), (1, 0, 0));
    core.stop();
}

/// It was asked and does not listen.
#[test]
fn only_a_deaf_game_is_ended_by_force() {
    let user = User::new(json!({"do": ["hang at work with child"]}));
    let short = Duration::from_secs(1);
    let close = Duration::from_secs(4);
    let core = Core::with(&user, WorkerLimits { tries: 1, work_silence: short, close, ..limits() });
    let began = Instant::now();
    assert!(core.preview("a", RecordingId::random()).is_err());
    // Whoever waited has heard it, and the game still has its time.
    assert_eq!(core.workers.ended_by_force(), 0, "after {:?}", began.elapsed());
    assert_eq!(core.workers.view(Language::En).games.len(), 1, "after {:?}", began.elapsed());
    wait_for("the game to end", || core.workers.view(Language::En).games.is_empty().then_some(()));
    assert_eq!((user.closed(), user.running(), core.workers.ended_by_force()), (0, 0, 1));
    let log = std::fs::read_to_string(user.data().join("workers/1.log")).unwrap();
    assert!(log.lines().last().unwrap().starts_with("The game ended by force with "), "{log}");
    core.stop();
}

/// The core begins to end just before the videos hear that they stop. One that asks in between has not failed.
#[test]
fn a_video_that_asks_while_the_core_begins_to_end_only_waits() {
    let user = User::new(json!({}));
    let core = Core::with(&user, limits());
    core.workers.leave();
    let video = core.workers.ask(ask(Work::Export, "a", RecordingId::random()), no_one()).unwrap();
    assert!(video.wait_for(Duration::from_millis(300)).is_none());
    assert!(core.workers.ask(ask(Work::Preview, "a", RecordingId::random()), no_one()).is_err());
    drop(video);
    assert_eq!(user.starts(), 0, "no game begins any more");
    core.stop();
}

#[test]
fn stopping_ends_everything_at_once_and_tells_who_waits() {
    let user = User::new(json!({"do": ["never closes with child", "hang at start with child"]}));
    let core = Core::with(&user, WorkerLimits { most: 2, ..limits() });
    let lease =
        core.workers.ask(ask(Work::Export, "a", RecordingId::random()), no_one()).unwrap().wait().unwrap();
    let waits = core.workers.ask(ask(Work::Export, "b", RecordingId::random()), no_one()).unwrap();
    wait_for("both games", || (user.running() == 4).then_some(()));
    let began = Instant::now();
    core.workers.stop();
    assert!(began.elapsed() < Duration::from_secs(5), "{:?}", began.elapsed());
    assert_eq!(user.running(), 0);
    assert!(lease.check().is_err());
    assert!(matches!(waits.wait(), Err(Error::ExportFailed { .. })));
    assert!(core.workers.ask(ask(Work::Preview, "a", RecordingId::random()), no_one()).is_err());
    drop(lease);
    core.stop();
}

#[test]
fn dropping_everything_ends_the_games_too() {
    let user = User::new(json!({"do": ["never closes with child"]}));
    let core = Core::with(&user, limits());
    core.preview("a", RecordingId::random()).unwrap();
    wait_for("the game and its program", || (user.running() == 2).then_some(()));
    let workers = core.workers.clone();
    drop(core);
    drop(workers);
    wait_for("the games to end", || (user.running() == 0).then_some(()));
}

#[test]
fn after_the_end_nothing_holds_the_folder() {
    struct Kept(Arc<()>);
    impl KeepProfiles for Kept {
        fn load(&self) -> Result<Option<serde_json::Value>, Error> {
            Ok((Arc::strong_count(&self.0) == 0).then_some(serde_json::Value::Null))
        }
        fn save(&self, _: &GameProfiles) -> Result<(), Error> {
            Ok(())
        }
    }
    let space = tempfile::tempdir().unwrap();
    let folder = teseract_store::DataFolder::at(space.path());
    let kept = Arc::new(());
    let workers = Workers::with_limits(&folder, limits(), SystemMemory, Kept(Arc::clone(&kept))).unwrap();
    assert_eq!(Arc::strong_count(&kept), 2);
    workers.stop();
    assert_eq!(Arc::strong_count(&kept), 1);
}

#[test]
fn many_requests_share_the_games() {
    let user = User::new(json!({"draw_ms": 5}));
    let core = Core::with(&user, WorkerLimits { most: 3, ..limits() });
    let at_once = AtomicU32::new(0);
    let most = AtomicU32::new(0);
    let games: Mutex<Vec<ClientId>> = Mutex::default();
    thread::scope(|scope| {
        for n in 0..40 {
            let (core, at_once, most, games) = (&core, &at_once, &most, &games);
            scope.spawn(move || {
                let work = if n % 4 == 0 { Work::Export } else { Work::Preview };
                let recording = RecordingId::random();
                let ask = ask(work, &format!("ai-{}", n % 5), recording);
                core.workers
                    .with_game(&ask, &no_one(), |lease| {
                        most.fetch_max(at_once.fetch_add(1, Ordering::SeqCst) + 1, Ordering::SeqCst);
                        let result = core.draw(lease, recording, 3);
                        at_once.fetch_sub(1, Ordering::SeqCst);
                        games.lock().unwrap().push(lease.game());
                        result
                    })
                    .unwrap();
            });
        }
    });
    let mut games = games.into_inner().unwrap();
    assert_eq!(games.len(), 40);
    games.sort();
    games.dedup();
    assert!(games.len() <= 3 && most.load(Ordering::SeqCst) <= 3);
    let starts = user.starts();
    assert!((games.len()..=3).contains(&starts), "{starts} starts, {} games worked", games.len());
    core.stop();
}

#[test]
fn a_preview_does_not_wait_forever_and_leaving_the_line_is_fine() {
    let user = User::new(json!({}));
    let core = Core::with(&user, WorkerLimits { preview_wait: Duration::from_millis(300), ..limits() });
    let recording = RecordingId::random();
    let lease = core.workers.ask(ask(Work::Export, "a", recording), no_one()).unwrap().wait().unwrap();
    let error = core.preview("b", recording).unwrap_err();
    assert_eq!(error, Error::ClientBusy(BusyReason::WorkersBusy));

    let waits = core.workers.ask(ask(Work::Export, "b", recording), no_one()).unwrap();
    assert!(waits.wait_for(Duration::from_millis(50)).is_none());
    assert_eq!(core.workers.view(Language::En).waiting_exports, 1);
    drop(waits);
    assert_eq!(core.workers.view(Language::En).waiting_exports, 0);
    // A turn that comes while nobody looks goes back too.
    let unseen = core.workers.ask(ask(Work::Export, "b", recording), no_one()).unwrap();
    drop(lease);
    wait_for("the turn", || (core.workers.view(Language::En).waiting_exports == 0).then_some(()));
    drop(unseen);
    core.preview("b", recording).unwrap();
    core.stop();
}

#[test]
fn a_paused_video_is_asked_for_its_game() {
    struct Video(Mutex<Option<Lease>>, AtomicU32);
    impl Holder for Video {
        fn wanted(&self) {
            self.1.fetch_add(1, Ordering::SeqCst);
            // The real one sends `export_cancel` first and waits for `cancelled`, on another thread.
            let lease = self.0.lock().unwrap().take();
            drop(lease);
        }
    }
    let user = User::new(json!({}));
    let core = Core::with(&user, limits());
    let video = Arc::new(Video(Mutex::new(None), AtomicU32::new(0)));
    let holder = Arc::clone(&video) as Arc<dyn Holder>;
    let lease =
        core.workers.ask(ask(Work::Export, "a", RecordingId::random()), holder).unwrap().wait().unwrap();
    lease.rest(true);
    let game = lease.game();
    *video.0.lock().unwrap() = Some(lease);
    assert_eq!(core.preview("b", RecordingId::random()), Ok(game));
    assert_eq!(video.1.load(Ordering::SeqCst), 1);
    core.stop();
}

#[test]
fn who_has_a_game_that_dies_hears_about_it() {
    struct Video(Mutex<Vec<Error>>);
    impl Holder for Video {
        fn lost(&self, _: ClientId, why: &Error) {
            self.0.lock().unwrap().push(why.clone());
        }
    }
    let user = User::new(json!({"do": ["crash at work"]}));
    let core = Core::with(&user, limits());
    let video = Arc::new(Video(Mutex::default()));
    let recording = RecordingId::random();
    let holder = Arc::clone(&video) as Arc<dyn Holder>;
    let lease = core.workers.ask(ask(Work::Export, "a", recording), holder).unwrap().wait().unwrap();
    core.draw(&lease, recording, 1).unwrap_err();
    // The lease knows at once, and `lost` comes a moment later.
    assert!(matches!(lease.check(), Err(Error::ExportFailed { .. })));
    let why = wait_for("the news", || video.0.lock().unwrap().first().cloned());
    assert!(matches!(why, Error::ExportFailed { .. }));
    assert_eq!(lease.check(), Err(why));
    drop(lease);
    core.stop();
}

#[test]
fn memory_decides_whether_a_game_starts() {
    let user = User::new(json!({}));
    let core = Core::with(&user, limits());
    core.memory.0.store(gb(3.9), Ordering::SeqCst);
    let error = core.preview("a", RecordingId::random()).unwrap_err();
    let Error::NotEnoughMemory { needed_gb, free_gb } = error else { panic!("{error:?}") };
    assert!((needed_gb - 4.0).abs() < 0.01 && (free_gb - 3.9).abs() < 0.01);
    assert_eq!(user.starts(), 0);
    core.memory.0.store(gb(4.0), Ordering::SeqCst);
    core.preview("a", RecordingId::random()).unwrap();
    core.stop();
}

/// Something else starts, and that takes long. Whoever asks how things are, and every game that connects, waits for nobody.
#[test]
fn a_slow_start_of_another_program_holds_up_nobody() {
    let user = User::new(json!({}));
    let core = Arc::new(Core::with(&user, limits()));
    let turn = teseract_core::start::turn();
    // This thread has the turn, and may take none of the other locks.
    let on_another = |what: &'static str, work: Box<dyn FnOnce(&Core) + Send>| {
        let (core, (done, wait)) = (Arc::clone(&core), std::sync::mpsc::channel());
        thread::spawn(move || {
            work(&core);
            let _ = done.send(());
        });
        wait.recv_timeout(Duration::from_secs(5)).unwrap_or_else(|_| panic!("{what} waits"));
    };
    let asked: Arc<Mutex<Option<Ticket>>> = Arc::default();
    let put = Arc::clone(&asked);
    on_another(
        "asking",
        Box::new(move |core| {
            let ticket = core.workers.ask(ask(Work::Preview, "a", RecordingId::random()), no_one());
            *put.lock().unwrap() = Some(ticket.unwrap());
        }),
    );
    let folder = user.data().join("workers/1");
    wait_for("the game to be about to start", || folder.join("options.txt").exists().then_some(()));
    thread::sleep(Duration::from_millis(500));
    on_another("status", Box::new(|core| drop(core.workers.view(Language::En))));
    assert_eq!(user.starts(), 0);
    // The core closes before the game has begun. It never runs, or ends at once.
    on_another(
        "closing",
        Box::new(|core| {
            core.workers.stop_until(Instant::now());
        }),
    );
    drop(turn);
    wait_for("the end", || core.workers.view(Language::En).games.is_empty().then_some(()));
    thread::sleep(Duration::from_millis(500));
    assert_eq!(user.running(), 0);
}

/// The next game would have no more memory, so nobody waits for a second one, and what to set is said.
#[test]
fn a_game_whose_memory_is_full_is_not_started_again_and_again() {
    let user = User::new(json!({"do": ["memory full at work"]}));
    let core = Core::with(&user, limits());
    let full = Error::WorkerMemoryFull { has_gb: 4.0, needs_gb: 6.0 };
    assert_eq!(core.preview("a", RecordingId::random()), Err(full.clone()));
    assert_eq!(user.starts(), 1);
    for _ in 0..4 {
        assert_eq!(core.preview("a", RecordingId::random()), Err(full.clone()));
    }
    assert_eq!(user.starts(), 2);
    // Whoever does what it says does not have to wait.
    let settings = Settings { worker_memory_gb: 6.0, ..Settings::default() };
    core.workers.set_settings(&settings);
    assert_eq!(
        core.preview("a", RecordingId::random()),
        Err(Error::WorkerMemoryFull { has_gb: 6.0, needs_gb: 9.0 })
    );
    assert_eq!(user.starts(), 3);
    core.stop();
}

#[test]
fn a_stranger_is_not_taken_for_a_background_game() {
    let user = User::new(json!({}));
    let core = Core::with(&user, limits());
    let ours = core.preview("a", RecordingId::random()).unwrap();
    // One with an id nobody gave out. The core closes the link.
    let place = LinkPlace::new(&user.data());
    let stranger = GameLink::connect(&place, &hello(ClientRole::Worker, "26.4.1"), LONG);
    assert!(stranger.is_err() || stranger.is_ok_and(|(link, _)| link.receive().is_err()));
    // The user's game with the id of a background game does not become one either.
    let games = core.workers.view(Language::En).games;
    assert_eq!((games.len(), games[0].client_id), (1, ours));
    core.stop();
}

#[test]
fn a_full_or_blocked_folder_is_reported() {
    let user = User::new(json!({}));
    let core = Core::with(&user, limits());
    fs::remove_dir_all(user.data().join("workers")).unwrap();
    fs::write(user.data().join("workers"), "a file in the way").unwrap();
    // It is ours, so it is put right.
    core.preview("a", RecordingId::random()).unwrap();
    core.stop();
}

#[test]
fn mods_that_do_not_fit_are_reported_at_once() {
    let user = User::new(json!({"do": ["mods do not fit", "good"]}));
    let core = Core::with(&user, limits());
    let holder = no_one();
    let began = Instant::now();
    let error = core.preview("a", RecordingId::random()).unwrap_err();
    assert!(began.elapsed() < Duration::from_secs(5));
    let Error::WorkerFailed { problem } = &error else { panic!("{error:?}") };
    assert!(problem.ko.contains("모드") && problem.en.contains("do not fit together"));
    // Another try would say the same, so there is none, and the next one hears the same words.
    let video = core.workers.ask(ask(Work::Export, "b", RecordingId::random()), holder).unwrap().wait();
    assert_eq!(video.unwrap_err(), Error::ExportFailed { problem: problem.clone() });
    assert_eq!(user.starts(), 1);
    // The user puts it right and starts the game.
    core.workers.remember(&hello(ClientRole::Main, "26.4.1"), user.told()).unwrap();
    core.preview("a", RecordingId::random()).unwrap();
    core.stop();
}

#[test]
fn the_report_of_a_crash_survives_the_next_start() {
    let says = format!("Setting user: {NAME}\n--accessToken {TOKEN}");
    let user = User::new(json!({"do": ["crash with a report", "good"], "says": says}));
    let core = Core::with(&user, limits());
    core.preview("a", RecordingId::random()).unwrap();
    let kept = fs::read_to_string(user.data().join("workers/1.crash.log")).unwrap();
    assert!(kept.contains("Crash Report") && kept.contains("start 0"), "{kept}");
    for secret in secrets() {
        assert!(!kept.contains(secret), "{kept}");
    }
    assert!(!user.data().join("workers/1/crash-reports").exists());
    core.stop();
}

#[test]
fn status_tells_how_a_game_really_draws() {
    for (user_draws, draws, note) in
        [("OPENGL", "vulkan", true), ("OPENGL", "opengl", false), ("VULKAN", "vulkan", false)]
    {
        let user = User::new(json!({"graphics": draws}));
        let core = Core::start(&user.data(), limits());
        let mut told = user.told();
        told.game_args.extend(["--graphicsBackend".to_owned(), user_draws.to_owned()]);
        core.workers.remember(&hello(ClientRole::Main, "26.4.1"), told).unwrap();
        core.preview("a", RecordingId::random()).unwrap();
        let game = core.workers.view(Language::Ko).games.remove(0);
        let shown = serde_json::to_value(&game).unwrap();
        assert_eq!(shown["graphics"], draws);
        assert_eq!(game.graphics_note.is_some(), note, "{user_draws} {draws}");
        assert!(!note || shown["graphics_note"].as_str().unwrap().contains("Vulkan으로 그리고 있어요"));
        core.stop();
    }
}

#[test]
fn an_idle_background_game_does_not_keep_the_core() {
    let user = User::new(json!({}));
    let core = Core::with(&user, limits());
    let open = || core.workers.keep_core_open(&core.server.as_ref().unwrap().games());
    assert!(!open());
    let recording = RecordingId::random();
    // Nobody waits for upkeep, and it may never get a game.
    let upkeep = core.workers.ask(ask(Work::Upkeep, "a", recording), no_one()).unwrap();
    assert!(!open() && core.workers.view(Language::En).games.is_empty());
    let video = core.workers.ask(ask(Work::Export, "a", recording), no_one()).unwrap();
    assert!(open(), "a video waits");
    let lease = video.wait().unwrap();
    assert!(open(), "a video is made");
    drop(lease);
    drop(upkeep.wait().unwrap());
    assert_eq!(core.server.as_ref().unwrap().games().len(), 1);
    assert!(!open(), "only an idle background game is connected");
    let (_mine, _) =
        GameLink::connect(&LinkPlace::new(&user.data()), &hello(ClientRole::Main, "26.4.1"), LONG).unwrap();
    wait_for("the game of the user", || open().then_some(()));
    core.stop();
}

/// How long the first start waits for its copies with a game of usual size. Run it by hand.
#[test]
#[ignore = "writes 900 MB"]
fn the_first_copy_of_a_real_game() {
    let user = User::new(json!({}));
    let mut objects = serde_json::Map::new();
    for n in 0..4500_u32 {
        let hash = format!("{:02x}{n:038x}", n % 256);
        let path = user.game.join("assets/objects").join(&hash[..2]).join(&hash);
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        fs::write(path, vec![n as u8; 100_000]).unwrap();
        objects.insert(n.to_string(), json!({"hash": hash, "size": 100_000}));
    }
    write(&user.game.join("assets/indexes/31.json"), &json!({"objects": objects}).to_string());
    for n in 0..60 {
        fs::write(user.game.join(format!("mods/{n}.jar")), vec![n; 5_000_000]).unwrap();
    }
    let core = Core::with(&user, limits());
    for _ in 0..2 {
        let began = Instant::now();
        core.preview("a", RecordingId::random()).unwrap();
        println!("first picture after {:?}", began.elapsed());
        core.workers.remember(&hello(ClientRole::Main, "26.4.1"), user.told()).unwrap();
        wait_for("the game to close", || core.workers.view(Language::En).games.is_empty().then_some(()));
    }
    core.stop();
}

/// A user whose game draws with OpenGL and was started at this time.
fn draws_with_opengl(user: &User, started_at: u64) -> teseract_link::LaunchProfile {
    let mut told = user.told();
    told.game_args.extend(["--graphicsBackend".to_owned(), "OPENGL".to_owned()]);
    told.started_at = started_at;
    told
}

/// How the pretend games were told to draw, in the order of their starts.
fn told_to_draw(user: &User) -> Vec<String> {
    let backend = |report: &Value| {
        let args = report["args"].as_array().unwrap();
        let at = args.iter().rposition(|arg| arg == "--graphicsBackend").unwrap();
        assert_eq!(args.iter().filter(|arg| *arg == "--graphicsBackend").count(), 1);
        args[at + 1].as_str().unwrap().to_owned()
    };
    user.reports().iter().map(backend).collect()
}

#[test]
fn after_opengl_broke_hidden_games_draw_with_vulkan() {
    thread::scope(|scope| {
        for broken in ["crash at start", "crash at work", "crash with a report", "crash when connected"] {
            scope.spawn(move || {
                let user = User::new(json!({"do": [broken, "good"]}));
                let core = Core::start(&user.data(), limits());
                let main = hello(ClientRole::Main, "26.4.1");
                core.workers.remember(&main, draws_with_opengl(&user, 1000)).unwrap();
                core.preview("a", RecordingId::random()).unwrap();
                assert_eq!(told_to_draw(&user), ["OPENGL", "VULKAN"], "{broken}");
                let game = core.workers.view(Language::Ko).games.pop().unwrap();
                assert!(game.graphics_note.unwrap().contains("OpenGL로 그리다가 꺼져서"), "{broken}");
                // The same game of the user tells it again after a break of the link, and the next core knows it too.
                core.workers.remember(&main, draws_with_opengl(&user, 1000)).unwrap();
                core.stop();
                let core = Core::start(&user.data(), limits());
                core.workers.remember(&main, draws_with_opengl(&user, 1000)).unwrap();
                core.preview("a", RecordingId::random()).unwrap();
                assert_eq!(told_to_draw(&user).last().unwrap(), "VULKAN");
                // A new start of the user's game may have fixed it.
                core.workers.remember(&main, draws_with_opengl(&user, 2000)).unwrap();
                core.preview("a", RecordingId::random()).unwrap();
                assert_eq!(told_to_draw(&user).last().unwrap(), "OPENGL");
                let games = core.workers.view(Language::Ko).games;
                assert!(
                    games
                        .iter()
                        .all(|game| game.graphics != Some(Graphics::Opengl) || game.graphics_note.is_none())
                );
                core.stop();
            });
        }
    });
}

#[test]
fn other_troubles_do_not_change_how_a_game_draws() {
    let cases = [
        // It draws with Vulkan already.
        ("crash at work", "VULKAN"),
        // The game goes on and has to be ended, or somebody ends it, such as the system for want of memory.
        ("cut the link", "OPENGL"),
        ("killed at work", "OPENGL"),
        // The mod ends it, because it cannot close the graphics device.
        ("gives up at work", "OPENGL"),
        ("killed at start", "OPENGL"),
        // It breaks after its work.
        ("crash when idle", "OPENGL"),
        ("mods do not fit", "OPENGL"),
    ];
    thread::scope(|scope| {
        for (does, draws) in cases {
            scope.spawn(move || {
                let user = User::new(json!({"do": [does, "good"]}));
                let core = Core::start(&user.data(), limits());
                let mut told = draws_with_opengl(&user, 1000);
                *told.game_args.last_mut().unwrap() = draws.to_owned();
                core.workers.remember(&hello(ClientRole::Main, "26.4.1"), told.clone()).unwrap();
                let first = core.preview("a", RecordingId::random());
                assert_eq!(first.is_ok(), does != "mods do not fit", "{does}: {first:?}");
                if does == "crash when idle" {
                    wait_for("the end of the idle one", || {
                        core.workers.view(Language::Ko).games.is_empty().then_some(())
                    });
                } else if does == "mods do not fit" {
                    // Nothing is tried again before that.
                    told.started_at = 2000;
                    core.workers.remember(&hello(ClientRole::Main, "26.4.1"), told).unwrap();
                }
                core.preview("a", RecordingId::random()).unwrap();
                let told = told_to_draw(&user);
                assert!(told.len() >= 2 && told.iter().all(|told| told == draws), "{does}: {told:?}");
                let games = core.workers.view(Language::Ko).games;
                assert!(games.iter().all(|game| game.graphics_note.is_none()), "{does}");
                core.stop();
            });
        }
    });
}

#[test]
fn a_video_that_began_with_opengl_goes_on_with_it() {
    let user = User::new(json!({"do": ["crash at work", "good"]}));
    let core = Core::start(&user.data(), limits());
    core.workers.remember(&hello(ClientRole::Main, "26.4.1"), draws_with_opengl(&user, 1000)).unwrap();
    core.preview("a", RecordingId::random()).unwrap();
    let like = Ask { graphics: Some(Graphics::Opengl), ..ask(Work::Export, "a", RecordingId::random()) };
    let lease = core.workers.ask(like, no_one()).unwrap().wait().unwrap();
    assert_eq!(core.workers.graphics_of(lease.game()), Some(Graphics::Opengl));
    drop(lease);
    core.preview("a", RecordingId::random()).unwrap();
    assert_eq!(told_to_draw(&user)[..3], ["OPENGL", "VULKAN", "OPENGL"]);
    let draws = |id| core.workers.graphics_of(id);
    assert_eq!(draws(core.preview("a", RecordingId::random()).unwrap()), Some(Graphics::Vulkan));
    core.stop();
}
