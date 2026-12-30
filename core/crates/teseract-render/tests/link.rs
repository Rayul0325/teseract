//! A whole video over the real link: how the core program connects this crate to [`teseract_link`].
#![allow(clippy::unwrap_used, clippy::panic)]

mod common;

use std::path::Path;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, Weak};
use std::thread;
use std::time::Duration;

use common::{ME, ai, picture, read_pretend, sample, wait_for, whole_sound};
use serde_json::{Value, json};
use teseract_core::ExportState::*;
use teseract_core::*;
use teseract_link::*;
use teseract_render::{DrawingGame, Exports, Games, InLine, Options, Watcher};
use teseract_store::{DataFolder, Store};

/// The rest of the core, as small as possible.
#[derive(Default)]
struct Rest {
    games: Mutex<Vec<Arc<Game>>>,
    exports: Mutex<Weak<Exports>>,
}

impl Rest {
    fn exports(&self) -> Option<Arc<Exports>> {
        self.exports.lock().unwrap().upgrade()
    }

    fn find(&self, who: DrawnBy) -> Option<Arc<Game>> {
        self.games.lock().unwrap().iter().find(|game| game.role() == who).cloned()
    }
}

impl Handler for Rest {
    fn busy(&self) -> bool {
        self.exports().is_some_and(|exports| exports.has_work())
    }

    fn give_way(&self) {}

    fn connected(&self, game: &Arc<Game>) {
        self.games.lock().unwrap().push(Arc::clone(game));
        if let Some(exports) = self.exports() {
            exports.games_changed();
        }
    }

    fn message(&self, game: &Arc<Game>, message: ToCore, body: Vec<u8>) {
        if let Some(exports) = self.exports() {
            exports.message(game.id(), &message, body);
        }
    }

    fn bad_message(&self, _: &Arc<Game>, bad: &BadMessage) {
        panic!("{bad:?}");
    }

    fn gone(&self, game: &Arc<Game>) {
        self.games.lock().unwrap().retain(|other| other.id() != game.id());
        if let Some(exports) = self.exports() {
            exports.game_gone(game.id());
        }
    }
}

struct Connected(Arc<Rest>);

impl Games for Connected {
    fn places(&self, who: DrawnBy) -> usize {
        usize::from(self.0.find(who).is_some())
    }

    fn check(&self, _: DrawnBy, _: Option<ClientId>, _: RecordingId) -> Result<(), Error> {
        Ok(())
    }

    fn get(
        &self,
        who: DrawnBy,
        _: &Actor,
        _: Option<ClientId>,
        _: RecordingId,
        _: Option<Graphics>,
        _: &InLine<'_>,
    ) -> Result<Box<dyn DrawingGame>, Error> {
        self.0.find(who).map(|game| Box::new(game) as Box<dyn DrawingGame>).ok_or(Error::NoClient)
    }
}

struct Quiet;

impl Watcher for Quiet {
    fn job_changed(&self, _: &ExportJob) {}
}

/// A game that draws what it is told, and closes before the frame `dies_at`.
fn play(data: &Path, role: ClientRole, dies_at: u64) {
    play_slowly(data, role, dies_at, Arc::default(), Arc::default());
}

/// The same, but it does not get a recording open as long as `opening` is set. Writes down what it is told.
fn play_slowly(
    data: &Path,
    role: ClientRole,
    dies_at: u64,
    opening: Arc<AtomicBool>,
    told: Arc<Mutex<Vec<&'static str>>>,
) {
    let hello = Hello {
        protocol_min: 1,
        protocol_max: 1,
        mc_version: "26.4.1".to_owned(),
        adapter: "fabric-26.4".to_owned(),
        adapter_version: "0.1.0".to_owned(),
        core_version: "0.1.0".to_owned(),
        role,
        client_id: ClientId::random(),
    };
    let (game, _) = GameLink::connect(&LinkPlace::new(data), &hello, Duration::from_secs(60)).unwrap();
    thread::spawn(move || {
        let link = game.link();
        let mut work: Option<(ExportOrder, RingWriter, u64)> = None;
        let mut last = 0;
        while let Ok((message, _)) = game.receive() {
            match message {
                ToGame::ExportBegin { id, by, order } => {
                    assert!(role == ClientRole::Worker || by == ME);
                    told.lock().unwrap().push("begin");
                    last = order.ring.generation;
                    let ring = RingWriter::open(order.ring.clone()).unwrap();
                    while opening.load(Ordering::SeqCst) {
                        thread::sleep(Duration::from_millis(2));
                    }
                    link.send(&ToCore::Reply { id, outcome: Outcome::Result(Value::Null) }, Vec::new())
                        .unwrap();
                    let next = order.first_frame;
                    work = Some((order, ring, next));
                }
                ToGame::ExportSlotFree { generation, slot, .. } => {
                    if let Some((_, ring, _)) = &mut work {
                        ring.freed(generation, slot);
                    }
                }
                ToGame::ExportCancel { job_id } => {
                    told.lock().unwrap().push("cancel");
                    let next_frame = work.take().map_or(0, |(_, _, next)| next);
                    let state = ExportGameState::Cancelled;
                    link.send(
                        &ToCore::ExportState {
                            job_id,
                            generation: last,
                            state,
                            next_frame,
                            error: None,
                            without: Vec::new(),
                        },
                        Vec::new(),
                    )
                    .unwrap();
                }
                _ => {}
            }
            let Some((order, ring, next)) = &mut work else { continue };
            let (width, height) = (order.ring.width as usize, order.ring.height as usize);
            while *next < order.frames_total {
                if *next >= dies_at {
                    // What was sent still arrives.
                    link.finish(Duration::from_secs(60));
                    return;
                }
                let Some(slot) = ring.write(*next, &picture(*next, width, height, true)).unwrap() else {
                    break;
                };
                let sound =
                    (*next * 800..(*next + 1) * 800).flat_map(sample).flat_map(f32::to_le_bytes).collect();
                let (job_id, generation) = (order.job_id, order.ring.generation);
                let frame = ToCore::ExportFrame {
                    job_id,
                    generation,
                    slot,
                    frame: *next,
                    bottom_up: true,
                    incomplete: false,
                    land_from: None,
                };
                link.send(&frame, sound).unwrap();
                *next += 1;
            }
            if *next == order.frames_total {
                let (job_id, state) = (order.job_id, ExportGameState::Done);
                let done = ToCore::ExportState {
                    job_id,
                    generation: last,
                    state,
                    next_frame: *next,
                    error: None,
                    without: Vec::new(),
                };
                link.send(&done, Vec::new()).unwrap();
                work = None;
            }
        }
    });
}

#[test]
fn a_video_over_the_link() {
    let mut space = common::Space::new("");
    let data = space.path().join("Teseract");
    let store = Store::open(DataFolder::at(&data).lock().unwrap().unwrap()).unwrap();
    let place = LinkPlace::new(&data);
    let rest = Arc::new(Rest::default());
    let options = Options { search: std::mem::take(&mut space.search), ..Options::new(place.dir(), None) };
    let server =
        Server::start(place.claim().unwrap(), ServerOptions::new("0.1.0"), Arc::clone(&rest) as _).unwrap();
    let games = Arc::new(Connected(Arc::clone(&rest)));
    let exports = Arc::new(Exports::open(store, options, games, Quiet, &[]).unwrap());
    *rest.exports.lock().unwrap() = Arc::downgrade(&exports);

    let start = |by: &Actor| {
        let scene = space.scene_with(2.5, json!({}));
        match exports.start(by, &[scene], &Value::Null, |id| space.load(id)).pop().unwrap() {
            ExportStartItem::Started { job_id, .. } => job_id,
            refused => panic!("{refused:?}"),
        }
    };
    let state = |id| exports.job(id).unwrap().state;
    let check = |id| {
        wait_for("the video", || {
            assert_ne!(state(id), Failed, "{:?}", exports.job(id));
            state(id) == Done
        });
        let (numbers, sound) = read_pretend(&exports.job(id).unwrap().output_paths[0]);
        assert_eq!(numbers, (0..150).collect::<Vec<_>>());
        assert!(sound == whole_sound(150));
    };

    // Nobody is there yet, then a background game comes, dies, and another one goes on.
    let id = start(&ai());
    thread::sleep(Duration::from_millis(50));
    assert_eq!(state(id), Queued);
    play(&data, ClientRole::Worker, 75);
    wait_for("the end of the game", || {
        rest.find(DrawnBy::Worker).is_none() && exports.job(id).unwrap().frames_done == 75
    });
    // Nobody has to ask for the rest.
    play(&data, ClientRole::Worker, u64::MAX);
    check(id);

    // The person's own game draws the person's video.
    play(&data, ClientRole::Main, u64::MAX);
    let mine = start(&ME);
    check(mine);
    assert_eq!(exports.job(mine).unwrap().drawn_by, DrawnBy::Main);
    drop(exports);
    server.stop(GoodbyeReason::Closing);
    let left = std::fs::read_dir(place.dir()).unwrap().flatten().filter(|e| e.path().extension().is_some());
    assert_eq!(left.count(), 0, "no picture file stays behind");
}

/// Closes the core and returns when it is closed, also if a message is still on its way to it.
fn close(mut exports: Arc<Exports>) {
    loop {
        match Arc::try_unwrap(exports) {
            Ok(exports) => return exports.close(),
            Err(again) => exports = again,
        }
        thread::sleep(Duration::from_millis(2));
    }
}

/// The game needs longer to open the recording than anyone waits. It must be called off, or it would draw into a
/// file that is gone and wait forever.
#[test]
fn a_game_that_opens_too_slowly_is_called_off() {
    let mut space = common::Space::new("");
    let data = space.path().join("Teseract");
    let store = Store::open(DataFolder::at(&data).lock().unwrap().unwrap()).unwrap();
    let place = LinkPlace::new(&data);
    let rest = Arc::new(Rest::default());
    let search = std::mem::take(&mut space.search);
    let open = |patience| {
        let options = Options { search: search.clone(), patience, ..Options::new(place.dir(), None) };
        let games = Arc::new(Connected(Arc::clone(&rest)));
        let exports = Arc::new(Exports::open(store.clone(), options, games, Quiet, &[]).unwrap());
        *rest.exports.lock().unwrap() = Arc::downgrade(&exports);
        exports
    };
    let server =
        Server::start(place.claim().unwrap(), ServerOptions::new("0.1.0"), Arc::clone(&rest) as _).unwrap();
    let (opening, told) = (Arc::new(AtomicBool::new(true)), Arc::new(Mutex::new(Vec::new())));
    play_slowly(&data, ClientRole::Worker, u64::MAX, Arc::clone(&opening), Arc::clone(&told));
    wait_for("the game", || rest.find(DrawnBy::Worker).is_some());

    // The game opens nothing until the core has lost its patience, so it does not matter how short that is.
    let exports = open(Duration::from_secs(1));
    let scene = space.scene(30);
    let ExportStartItem::Started { job_id, .. } =
        exports.start(&ai(), &[scene], &Value::Null, |id| space.load(id)).pop().unwrap()
    else {
        panic!("refused")
    };
    wait_for("the end of patience", || exports.job(job_id).unwrap().state == Failed);
    close(exports);
    opening.store(false, Ordering::SeqCst);
    wait_for("the call", || *told.lock().unwrap() == ["begin", "cancel"]);

    // Someone pauses while the game is still opening: that does not have to wait for the game, nor for the end of a
    // patience that lasts longer than this test may.
    opening.store(true, Ordering::SeqCst);
    let exports = open(Duration::from_secs(3600));
    exports.resume(job_id, &ai()).unwrap();
    wait_for("the next order", || told.lock().unwrap().len() == 3);
    let closing = thread::spawn(move || {
        exports.pause(job_id).unwrap();
        close(exports);
    });
    wait_for("the end of the core", || closing.is_finished());
    closing.join().unwrap();
    opening.store(false, Ordering::SeqCst);
    wait_for("the call", || *told.lock().unwrap() == ["begin", "cancel", "begin", "cancel"]);

    // The game is as good as new.
    let exports = open(Duration::from_secs(60));
    exports.resume(job_id, &ai()).unwrap();
    wait_for("the video", || {
        assert_ne!(exports.job(job_id).unwrap().state, Failed, "{:?}", exports.job(job_id));
        exports.job(job_id).unwrap().state == Done
    });
    assert_eq!(read_pretend(&exports.job(job_id).unwrap().output_paths[0]).0, (0..30).collect::<Vec<_>>());
    close(exports);
    server.stop(GoodbyeReason::Closing);
}
