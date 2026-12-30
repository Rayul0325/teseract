//! A core that writes down what it hears, and a pretend game that records.
#![allow(dead_code, clippy::unwrap_used, clippy::expect_used, clippy::panic)]

use std::path::Path;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Condvar, Mutex};
use std::thread;
use std::time::{Duration, Instant};

use teseract_core::{Actor, ClientId, ClientRole, RecordingId, Timestamp, WorldKind};
use teseract_link::*;

pub const LONG: Duration = Duration::from_secs(20);

pub fn hello(role: ClientRole) -> Hello {
    Hello {
        protocol_min: 1,
        protocol_max: 1,
        mc_version: "26.4.1".to_owned(),
        adapter: "fabric-26.4".to_owned(),
        adapter_version: "0.1.0".to_owned(),
        core_version: "0.1.0".to_owned(),
        role,
        client_id: ClientId::random(),
    }
}

/// Waits until `ready` gives something.
pub fn wait_for<T>(what: &str, mut ready: impl FnMut() -> Option<T>) -> T {
    let until = Instant::now() + LONG;
    loop {
        if let Some(value) = ready() {
            return value;
        }
        assert!(Instant::now() < until, "waited too long for {what}");
        thread::sleep(Duration::from_millis(2));
    }
}

#[derive(Debug, Clone, PartialEq)]
pub enum Heard {
    Connected(ClientId),
    Message(ClientId, ToCore, Vec<u8>),
    Bad(ClientId, BadMessage),
    Gone(ClientId),
    GaveWay,
}

type Answer = Box<dyn Fn(&Arc<Game>, &ToCore, &[u8]) + Send + Sync>;

type BadAnswer = Box<dyn Fn(&Arc<Game>, &BadMessage) + Send + Sync>;

type Door = Box<dyn Fn(&Hello) -> bool + Send + Sync>;

/// Writes everything down, and calls `answer` for each message.
#[derive(Default)]
pub struct Core {
    pub heard: Mutex<Vec<Heard>>,
    pub news: Condvar,
    pub busy: AtomicBool,
    pub answer: Option<Answer>,
    pub bad: Option<BadAnswer>,
    /// Whether a game may come in. Everybody without it.
    pub door: Option<Door>,
}

impl Core {
    pub fn answering(answer: impl Fn(&Arc<Game>, &ToCore, &[u8]) + Send + Sync + 'static) -> Arc<Self> {
        Arc::new(Self { answer: Some(Box::new(answer)), ..Self::default() })
    }

    pub fn start(self: &Arc<Self>, data: &Path) -> Server {
        self.start_with(data, ServerOptions::new("0.1.0"))
    }

    pub fn start_with(self: &Arc<Self>, data: &Path, options: ServerOptions) -> Server {
        let claim = LinkPlace::new(data).claim().unwrap();
        Server::start(claim, options, Arc::clone(self) as Arc<dyn Handler>).unwrap()
    }

    fn note(&self, heard: Heard) {
        self.heard.lock().unwrap().push(heard);
        self.news.notify_all();
    }

    pub fn wait(&self, what: &str, is_it: impl Fn(&Heard) -> bool) -> Heard {
        let mut heard = self.heard.lock().unwrap();
        let until = Instant::now() + LONG;
        loop {
            if let Some(found) = heard.iter().find(|heard| is_it(heard)) {
                return found.clone();
            }
            let left = until.checked_duration_since(Instant::now()).expect(what);
            heard = self.news.wait_timeout(heard, left).unwrap().0;
        }
    }
}

impl Handler for Core {
    fn busy(&self) -> bool {
        self.busy.load(Ordering::SeqCst)
    }

    fn give_way(&self) {
        self.note(Heard::GaveWay);
    }

    fn welcomes(&self, hello: &Hello) -> bool {
        self.door.as_ref().is_none_or(|door| door(hello))
    }

    fn connected(&self, game: &Arc<Game>) {
        self.note(Heard::Connected(game.id()));
    }

    fn message(&self, game: &Arc<Game>, message: ToCore, body: Vec<u8>) {
        if let Some(answer) = &self.answer {
            answer(game, &message, &body);
        }
        self.note(Heard::Message(game.id(), message, body));
    }

    fn bad_message(&self, game: &Arc<Game>, bad: &BadMessage) {
        if let Some(answer) = &self.bad {
            answer(game, bad);
        }
        self.note(Heard::Bad(game.id(), bad.clone()));
    }

    fn gone(&self, game: &Arc<Game>) {
        self.note(Heard::Gone(game.id()));
    }
}

pub fn connect(data: &Path, hello: &Hello) -> GameLink {
    GameLink::connect(&LinkPlace::new(data), hello, LONG).unwrap().0
}

/// A game that records, written the way the mod does it: the thread of the game only adds to the outbox, another
/// thread sends, connects again after every break, and goes on where the core says.
pub struct Recorder {
    pub outbox: Arc<Mutex<Outbox>>,
    pub links: Arc<AtomicU64>,
    pub present: Arc<Mutex<Option<Arc<Link<ToCore>>>>>,
    stop: Arc<AtomicBool>,
    thread: Option<thread::JoinHandle<()>>,
}

impl Recorder {
    pub fn start(data: &Path, hello: Hello, limit: usize) -> Self {
        let outbox = Arc::new(Mutex::new(Outbox::new(RecordingId::random(), limit)));
        let (links, stop) = (Arc::new(AtomicU64::new(0)), Arc::new(AtomicBool::new(false)));
        let present = Arc::new(Mutex::new(None));
        let place = LinkPlace::new(data);
        let thread = thread::spawn({
            let (outbox, links, stop, present) =
                (Arc::clone(&outbox), Arc::clone(&links), Arc::clone(&stop), Arc::clone(&present));
            move || {
                while !stop.load(Ordering::SeqCst) && !outbox.lock().unwrap().is_done() {
                    let Ok((game, _)) = GameLink::connect(&place, &hello, LONG) else {
                        thread::sleep(Duration::from_millis(5));
                        continue;
                    };
                    links.fetch_add(1, Ordering::SeqCst);
                    *present.lock().unwrap() = Some(Arc::clone(game.link()));
                    record(&game, &outbox, &stop);
                }
            }
        });
        Self { outbox, links, present, stop, thread: Some(thread) }
    }

    pub fn push(&self, event: RecordingEvent, body: Vec<u8>, now: u64) -> Result<(), OutboxFull> {
        self.outbox.lock().unwrap().push(event, body, now)
    }

    pub fn wait_done(&mut self) {
        wait_for("the recording to be safe", || self.outbox.lock().unwrap().is_done().then_some(()));
        self.thread.take().unwrap().join().unwrap();
    }
}

impl Drop for Recorder {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::SeqCst);
        if let Some(link) = self.present.lock().unwrap().take() {
            link.close();
        }
        if let Some(thread) = self.thread.take() {
            let _ = thread.join();
        }
    }
}

/// One link, until it breaks or everything is safe.
fn record(game: &GameLink, outbox: &Arc<Mutex<Outbox>>, stop: &AtomicBool) {
    let recording_id = outbox.lock().unwrap().recording_id();
    let link = game.link();
    let ready = AtomicBool::new(false);
    thread::scope(|scope| {
        scope.spawn(|| {
            while !stop.load(Ordering::SeqCst) && link.wait_below(1 << 20, Duration::from_millis(100)) {
                let step =
                    if ready.load(Ordering::SeqCst) { outbox.lock().unwrap().next_unsent() } else { None };
                match step {
                    Some((step, body)) => drop(link.send(&step, body)),
                    None => thread::sleep(Duration::from_millis(1)),
                }
                if link.is_closed() || outbox.lock().unwrap().is_done() {
                    break;
                }
            }
            link.close();
        });
        let _ = link.send(&ToCore::RecordingContinue { recording_id }, Vec::new());
        while let Ok((message, _)) = game.receive() {
            match message {
                ToGame::RecordingAck { next, resend, .. } => {
                    let mut outbox = outbox.lock().unwrap();
                    if ready.swap(true, Ordering::SeqCst) {
                        outbox.acked(next, resend);
                    } else {
                        outbox.reconnected(next);
                    }
                }
                ToGame::RecordingEnded { .. } => {
                    outbox.lock().unwrap().ended();
                }
                _ => {}
            }
        }
        link.close();
    });
}

pub fn started() -> RecordingEvent {
    RecordingEvent::Started {
        name: None,
        world_kind: WorldKind::Singleplayer,
        server_address: None,
        at: Timestamp::now(),
        by: Actor::Human,
    }
}

pub const fn packets(tick: u64) -> RecordingEvent {
    RecordingEvent::Packets { from_tick: tick, to_tick: tick, more: false }
}

pub const fn stopped(tick: u64) -> RecordingEvent {
    RecordingEvent::Stopped { tick, by: Actor::Human, complete: true }
}

/// Bytes that show at once if something is missing, doubled or mixed up.
pub fn body_of(number: u64, size: usize) -> Vec<u8> {
    let mut state = number.wrapping_mul(0x9e37_79b9_7f4a_7c15) | 1;
    (0..size)
        .map(|_| {
            state = state.wrapping_mul(6_364_136_223_846_793_005).wrapping_add(1_442_695_040_888_963_407);
            (state >> 56) as u8
        })
        .collect()
}
