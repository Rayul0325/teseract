//! The core's side: letting games in and passing on what they say.

use std::collections::HashMap;
use std::io::{BufReader, Read};
use std::ops::RangeInclusive;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{Arc, Condvar, Mutex, PoisonError};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

use teseract_core::{ClientId, ClientRole, Language};

use crate::link::Received;
use crate::{
    BadMessage, Claim, CoreSide, Decision, GoodbyeReason, HANDSHAKE_LIMITS, Hello, Link, LinkError, Listener,
    OutStream, PREAMBLE, Pending, Stream, ToCore, ToGame, ToGameHandshake, decide, lock, read_frame,
    write_frame,
};

/// How long a new connection may take to say who it is.
const HANDSHAKE_TIME: Duration = Duration::from_secs(5);
/// How long a refused game may take to read why.
const LAST_WORDS_TIME: Duration = Duration::from_secs(1);
/// How long a call of the handler may still take when everything ends.
const HANDLER_TIME: Duration = Duration::from_secs(5);
/// Far more connections than games on one computer.
const MOST_CONNECTIONS: usize = 64;

/// What the core program does with its games. Every game has its own thread that calls these, one call after the
/// other for the same game. While a call runs, nothing more is read from that game: a slow core slows only
/// that link, and the game keeps what it cannot send. Work that takes long belongs on another thread.
pub trait Handler: Send + Sync + 'static {
    /// Whether the core has anything to finish: other games, exports, turns. Asked when a newer mod arrives.
    fn busy(&self) -> bool;

    /// A newer mod wants its own core and there is nothing to do: stop the server and end the program.
    /// Stop it on another thread, since [`Server::stop`] waits for this call.
    fn give_way(&self);

    /// A game is about to hear `welcome`, before [`Handler::connected`]. False closes the connection without a word. Must not wait.
    fn welcomes(&self, _hello: &Hello) -> bool {
        true
    }

    /// A game is there. If it was there before, `gone` was called first.
    fn connected(&self, game: &Arc<Game>);

    /// It says something. After `goodbye` nothing more comes and the link ends by itself; end what it was still
    /// recording with [`crate::Inbox::left`].
    fn message(&self, game: &Arc<Game>, message: ToCore, body: Vec<u8>);

    /// It said something that cannot be read, or that its role may not say. A request was answered already.
    /// Give every one of them to [`crate::Inbox::bad_message`]: it may have been a step of a recording, which then
    /// ends here.
    fn bad_message(&self, game: &Arc<Game>, bad: &BadMessage);

    /// The link to it ended. Nothing more comes from this [`Game`].
    fn gone(&self, game: &Arc<Game>);
}

/// One connected game.
pub struct Game {
    hello: Hello,
    protocol: u32,
    link: Arc<Link<ToGame>>,
}

impl Game {
    /// Who it is.
    pub const fn hello(&self) -> &Hello {
        &self.hello
    }

    /// Its id.
    pub const fn id(&self) -> ClientId {
        self.hello.client_id
    }

    /// The user's game or a background one.
    pub const fn role(&self) -> ClientRole {
        self.hello.role
    }

    /// The protocol version both use. Do not send kinds of messages that came later.
    pub const fn protocol(&self) -> u32 {
        self.protocol
    }

    /// Queues a message, without waiting. Refuses what a game of this role must never get, such as anything an AI
    /// wants drawn or opened in the user's game. See [`ToGame::fits_role`].
    pub fn send(&self, message: &ToGame, body: Vec<u8>) -> Result<(), LinkError> {
        self.check(message)?;
        self.link.send(message, body)
    }

    /// Queues a request. See [`Game::send`].
    pub fn request(&self, make: impl FnOnce(u64) -> ToGame, body: Vec<u8>) -> Result<Pending, LinkError> {
        let checked = |id| {
            let message = make(id);
            self.check(&message).map(|()| message)
        };
        self.link.request_if(checked, body)
    }

    fn check(&self, message: &ToGame) -> Result<(), LinkError> {
        if message.fits_role(self.role()) {
            return Ok(());
        }
        let kind = crate::LinkMessage::kind(message);
        Err(LinkError::BadMessage(format!("{kind} is not for a {} game", self.role())))
    }

    /// Begins the stream the game asked for with `replay_read` or `pack_read`. The credit in those messages, and
    /// what came after them, is counted already.
    pub fn open_stream(&self, stream: u64) -> OutStream {
        self.link.open_stream(stream)
    }

    /// The link itself.
    pub const fn link(&self) -> &Arc<Link<ToGame>> {
        &self.link
    }
}

/// How the server presents itself.
#[derive(Debug, Clone)]
pub struct ServerOptions {
    /// The version of this core.
    pub version: String,
    /// The language of refusals.
    pub language: Language,
    /// [`teseract_core::Advanced::reconnect_wait_seconds`]
    pub reconnect_wait_seconds: u32,
    /// The protocol versions to accept. Only tests change it.
    pub protocols: RangeInclusive<u32>,
}

impl ServerOptions {
    /// The usual values.
    pub fn new(version: impl Into<String>) -> Self {
        let CoreSide { version, protocols, busy: _, language, reconnect_wait_seconds } =
            CoreSide::new(version);
        Self { version, language, reconnect_wait_seconds, protocols }
    }
}

struct Shared {
    options: ServerOptions,
    handler: Arc<dyn Handler>,
    games: Mutex<HashMap<ClientId, Arc<Game>>>,
    /// Told whenever a connection ends.
    ended: Condvar,
    connections: AtomicUsize,
    stopping: AtomicBool,
}

/// Lets games in until it is stopped or dropped.
pub struct Server {
    shared: Arc<Shared>,
    listener: Option<Arc<Listener>>,
    accepting: Option<JoinHandle<()>>,
}

impl Server {
    /// Starts to listen for the folder that was claimed.
    pub fn start(claim: Claim, options: ServerOptions, handler: Arc<dyn Handler>) -> Result<Self, LinkError> {
        let listener = Arc::new(Listener::bind(claim)?);
        let shared = Arc::new(Shared {
            options,
            handler,
            games: Mutex::default(),
            ended: Condvar::new(),
            connections: AtomicUsize::new(0),
            stopping: AtomicBool::new(false),
        });
        let accepting = thread::Builder::new().name("link-accept".to_owned()).spawn({
            let (listener, shared) = (Arc::clone(&listener), Arc::clone(&shared));
            move || accept_all(&listener, &shared)
        })?;
        Ok(Self { shared, listener: Some(listener), accepting: Some(accepting) })
    }

    /// The games that are connected now.
    pub fn games(&self) -> Vec<Arc<Game>> {
        lock(&self.shared.games).values().cloned().collect()
    }

    /// Says goodbye to every game, waits until all links have ended, and frees the folder for the next core.
    /// Never call it from a [`Handler`] call.
    pub fn stop(self, reason: GoodbyeReason) {
        self.stop_until(reason, Instant::now() + LAST_WORDS_TIME + HANDLER_TIME);
    }

    /// The same, but waits for nobody any more at this moment.
    pub fn stop_until(mut self, reason: GoodbyeReason, until: Instant) {
        self.end(Some(reason), until);
    }

    fn end(&mut self, reason: Option<GoodbyeReason>, until: Instant) {
        let Some(listener) = self.listener.take() else { return };
        self.shared.stopping.store(true, Ordering::SeqCst);
        listener.stop();
        if let Some(accepting) = self.accepting.take() {
            let _ = accepting.join();
        }
        let games = self.games();
        if let Some(reason) = reason {
            for game in &games {
                let _ = game.send(&ToGame::Goodbye { reason }, Vec::new());
            }
        }
        let spoken = until.min(Instant::now() + LAST_WORDS_TIME);
        for game in &games {
            if reason.is_some() {
                // What the games sent up to now is still taken in.
                game.link.wait_below(1, spoken.saturating_duration_since(Instant::now()));
                game.link.wind_down();
            } else {
                game.link.close();
            }
        }
        // A handler call may still be running. Give it time, but do not hang for it.
        let mut games = lock(&self.shared.games);
        while self.shared.connections.load(Ordering::SeqCst) > 0
            && let Some(left) = until.checked_duration_since(Instant::now())
        {
            games = self.shared.ended.wait_timeout(games, left).unwrap_or_else(PoisonError::into_inner).0;
        }
    }
}

impl Drop for Server {
    fn drop(&mut self) {
        self.end(None, Instant::now() + HANDLER_TIME);
    }
}

fn accept_all(listener: &Listener, shared: &Arc<Shared>) {
    while !shared.stopping.load(Ordering::SeqCst) {
        match listener.accept() {
            Ok(stream) => let_in(stream, shared),
            Err(LinkError::Closed) if shared.stopping.load(Ordering::SeqCst) => return,
            // Such as too many open files. Trying again at once would only burn CPU.
            Err(_) => thread::sleep(Duration::from_millis(200)),
        }
    }
}

fn let_in(stream: Stream, shared: &Arc<Shared>) {
    let place = Seat::take(shared);
    if shared.connections.load(Ordering::SeqCst) > MOST_CONNECTIONS {
        return;
    }
    // If no thread can be made, everything is dropped and the game tries again.
    let _ = thread::Builder::new().name("link-read".to_owned()).spawn(move || {
        // Whatever goes wrong here ends this connection only.
        let _ = serve(&stream, &place.0);
        stream.close();
    });
}

/// Counts a connection, also when its thread ends in a way nobody expected.
struct Seat(Arc<Shared>);

impl Seat {
    fn take(shared: &Arc<Shared>) -> Self {
        shared.connections.fetch_add(1, Ordering::SeqCst);
        Self(Arc::clone(shared))
    }
}

impl Drop for Seat {
    fn drop(&mut self) {
        // With the lock, so that nobody who just looked misses the news.
        let games = lock(&self.0.games);
        self.0.connections.fetch_sub(1, Ordering::SeqCst);
        drop(games);
        self.0.ended.notify_all();
    }
}

fn serve(stream: &Stream, shared: &Arc<Shared>) -> Result<(), LinkError> {
    let mut from = BufReader::with_capacity(64 << 10, stream.clone());
    let hello = greet(stream, &mut from)?;
    let options = shared.options.clone();
    let core = CoreSide {
        version: options.version,
        protocols: options.protocols,
        busy: shared.handler.busy(),
        language: options.language,
        reconnect_wait_seconds: options.reconnect_wait_seconds,
    };
    let (refused, give_way) = match decide(&core, &hello) {
        Decision::Welcome(welcome) => {
            if !shared.handler.welcomes(&hello) {
                return Err(LinkError::Closed);
            }
            let protocol = welcome.protocol;
            let first = write_head(&ToGameHandshake::Welcome(welcome))?;
            stream.set_timeout(None)?;
            let link = Link::start(stream.clone(), Some(first), shared.options.language)?;
            return talk(Arc::new(Game { hello, protocol, link }), &mut from, shared);
        }
        Decision::Refuse(refused) => (refused, false),
        Decision::GiveWay(refused) => (refused, true),
    };
    let head = write_head(&ToGameHandshake::Refused(refused))?;
    write_frame(&mut stream.clone(), &head, &[])?;
    // Until the game has read it and closes.
    stream.set_timeout(Some(LAST_WORDS_TIME))?;
    let _ = from.read(&mut [0]);
    if give_way {
        shared.handler.give_way();
    }
    Ok(())
}

fn greet(stream: &Stream, from: &mut BufReader<Stream>) -> Result<Hello, LinkError> {
    stream.set_timeout(Some(HANDSHAKE_TIME))?;
    let mut preamble = [0; 8];
    from.read_exact(&mut preamble)?;
    if preamble != *PREAMBLE {
        return Err(LinkError::NotTeseract);
    }
    let (head, _) = read_frame(from, HANDSHAKE_LIMITS)?.ok_or(LinkError::Closed)?;
    serde_json::from_slice(&head).map_err(|error| LinkError::BadMessage(error.to_string()))
}

fn write_head(message: &impl serde::Serialize) -> Result<Vec<u8>, LinkError> {
    serde_json::to_vec(message).map_err(|error| LinkError::BadMessage(error.to_string()))
}

/// Takes the game off the list and tells the handler, also if a handler call died.
struct Present<'a> {
    game: Arc<Game>,
    shared: &'a Shared,
}

impl Drop for Present<'_> {
    fn drop(&mut self) {
        self.game.link.close();
        self.shared.handler.gone(&self.game);
        lock(&self.shared.games).remove(&self.game.id());
        self.shared.ended.notify_all();
    }
}

fn talk(game: Arc<Game>, from: &mut BufReader<Stream>, shared: &Arc<Shared>) -> Result<(), LinkError> {
    let mut games = lock(&shared.games);
    // The same game again: its old link is dead, even if nobody noticed yet. The old one must be over
    // completely before the new one begins, or steps of a recording would mix.
    while let Some(old) = games.get(&game.id()) {
        old.link.wind_down();
        games = shared.ended.wait(games).unwrap_or_else(PoisonError::into_inner);
    }
    if shared.stopping.load(Ordering::SeqCst) {
        game.link.close();
        return Err(LinkError::Closed);
    }
    games.insert(game.id(), Arc::clone(&game));
    drop(games);
    let present = Present { game, shared };
    let game = &present.game;
    let handler = &shared.handler;
    handler.connected(game);
    let mut left = false;
    let why = game.link.read_all::<ToCore>(from, |received| {
        match received {
            Received::Message(message, body) if message.fits_role(game.role()) => {
                match message {
                    ToCore::StreamCredit { stream, bytes } => {
                        game.link.add_credit(stream, bytes);
                        return true;
                    }
                    ToCore::StreamClose { stream } => {
                        game.link.close_stream(stream);
                        return true;
                    }
                    ToCore::ReplayRead { stream, credit, .. }
                    | ToCore::ImportRead { stream, credit, .. }
                    | ToCore::PackRead { stream, credit, .. } => {
                        game.link.expect_stream(stream, credit);
                    }
                    ToCore::Goodbye { .. } => left = true,
                    _ => {}
                }
                handler.message(game, message, body);
            }
            Received::Message(message, _) => {
                let id = if let ToCore::ToolCall { id, .. } = message { Some(id) } else { None };
                if let Some(id) = id {
                    game.link.cannot(id, false, "not for a background game");
                }
                let kind = crate::LinkMessage::kind(&message).to_owned();
                let problem = "not for this role".to_owned();
                handler.bad_message(game, &BadMessage { kind, id, recording_id: None, problem });
            }
            Received::Bad(bad) => handler.bad_message(game, &bad),
        }
        !left
    });
    if matches!(why, LinkError::TooLarge { .. } | LinkError::BadMessage(_)) {
        // The place where the next message begins is unknown, or this is not a game at all.
        let bad = BadMessage { problem: why.to_string(), ..BadMessage::default() };
        handler.bad_message(game, &bad);
        let _ = game.link.send(&ToGame::Goodbye { reason: GoodbyeReason::BadPeer }, Vec::new());
    }
    // The last answers still go out, such as the goodbye above.
    game.link.finish(LAST_WORDS_TIME);
    Err(why)
}
