//! One link after the first words, the same for both sides: sending without waiting, requests and answers.

use std::collections::{HashMap, VecDeque};
use std::io::BufReader;
use std::marker::PhantomData;
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::mpsc::{Receiver, RecvTimeoutError, Sender, channel};
use std::sync::{Arc, Condvar, Mutex, PoisonError, Weak};
use std::thread;
use std::time::{Duration, Instant};

use serde_json::Value;
use teseract_core::{ErrorBody, Language};

use crate::frame::size;
use crate::{
    BadMessage, Decoded, Frame, LIMITS, LinkError, LinkMessage, MAX_BODY, MAX_HEAD, Outcome, PIECE, Stream,
    StreamItem, ToGame, lock, read_frame, write_frame,
};

/// What may wait to be sent. A peer that leaves more than this unread is taken for dead and the link closes.
pub const QUEUE_LIMIT: usize = 64 << 20;

/// A stream waits while more than this is queued.
const STREAM_QUEUE: usize = 4 << 20;

/// When a link ends and nothing arrives for this long, everything that was sent is here.
const QUIET: Duration = Duration::from_millis(500);

type Answer = (Outcome<Value>, Vec<u8>);
type Waiting = Mutex<HashMap<u64, Sender<Answer>>>;

#[derive(Default)]
struct Queue {
    messages: VecDeque<Frame>,
    /// Bytes in `messages` and in the one being written.
    bytes: usize,
    /// Nothing more is sent.
    closed: bool,
}

/// A connection on which this side says `Out`.
///
/// Sending never waits: one thread per link writes what was queued. That is what keeps a game from ever
/// waiting for the core, and the core from ever waiting for a game that hangs.
pub struct Link<Out> {
    stream: Stream,
    queue: Mutex<Queue>,
    changed: Condvar,
    /// Nothing more is read either.
    cut: AtomicBool,
    /// Bytes read after the end of sending.
    late: AtomicUsize,
    me: Weak<Self>,
    next_id: AtomicU64,
    waiting: Arc<Waiting>,
    /// See [`Link::give_up_requests`].
    answers_nothing: AtomicBool,
    streams: Mutex<HashMap<u64, Arc<Credit>>>,
    language: Language,
    says: PhantomData<fn(Out)>,
}

impl<Out: LinkMessage + 'static> Link<Out> {
    /// Takes over a connection. `first` is sent before anything else.
    pub(crate) fn start(
        stream: Stream,
        first: Option<Vec<u8>>,
        language: Language,
    ) -> Result<Arc<Self>, LinkError> {
        let link = Arc::new_cyclic(|me| Self {
            stream,
            queue: Mutex::default(),
            changed: Condvar::new(),
            cut: AtomicBool::new(false),
            late: AtomicUsize::new(0),
            me: Weak::clone(me),
            next_id: AtomicU64::new(1),
            waiting: Arc::default(),
            answers_nothing: AtomicBool::new(false),
            streams: Mutex::default(),
            language,
            says: PhantomData,
        });
        if let Some(first) = first {
            link.send_head(first, Vec::new())?;
        }
        let writer = Arc::clone(&link);
        thread::Builder::new().name("link-write".to_owned()).spawn(move || writer.write_all())?;
        Ok(link)
    }

    fn write_all(&self) {
        let mut out = self.stream.clone();
        loop {
            let (head, body) = {
                let mut queue = lock(&self.queue);
                loop {
                    if queue.closed {
                        return;
                    }
                    if let Some(message) = queue.messages.pop_front() {
                        break message;
                    }
                    queue = self.changed.wait(queue).unwrap_or_else(PoisonError::into_inner);
                }
            };
            if write_frame(&mut out, &head, &body).is_err() {
                self.wind_down();
                return;
            }
            let mut queue = lock(&self.queue);
            queue.bytes = queue.bytes.saturating_sub(head.len() + body.len());
            drop(queue);
            self.changed.notify_all();
        }
    }

    /// Queues a message. Never waits. Fails if the link is closed. If the other side stopped reading, ends the link.
    pub fn send(&self, message: &Out, body: Vec<u8>) -> Result<(), LinkError> {
        let head = serde_json::to_vec(message).map_err(|error| LinkError::BadMessage(error.to_string()))?;
        self.send_head(head, body)
    }

    /// Queues a message whose JSON head is written already.
    pub fn send_head(&self, head: Vec<u8>, body: Vec<u8>) -> Result<(), LinkError> {
        size("head", &head, MAX_HEAD)?;
        size("body", &body, MAX_BODY)?;
        let mut queue = lock(&self.queue);
        if queue.closed {
            return Err(LinkError::Closed);
        }
        let bytes = head.len() + body.len();
        if queue.bytes > 0 && queue.bytes + bytes > QUEUE_LIMIT {
            drop(queue);
            self.wind_down();
            return Err(LinkError::Closed);
        }
        queue.bytes += bytes;
        queue.messages.push_back((head, body));
        drop(queue);
        self.changed.notify_all();
        Ok(())
    }

    /// Queues a request and returns the place where the answer arrives. `make` gets the `id`.
    pub fn request(&self, make: impl FnOnce(u64) -> Out, body: Vec<u8>) -> Result<Pending, LinkError> {
        self.request_if(|id| Ok(make(id)), body)
    }

    /// The same, but nothing is sent if `make` fails.
    pub(crate) fn request_if(
        &self,
        make: impl FnOnce(u64) -> Result<Out, LinkError>,
        body: Vec<u8>,
    ) -> Result<Pending, LinkError> {
        let id = self.next_id.fetch_add(1, Ordering::Relaxed);
        let message = make(id)?;
        let (sender, answer) = channel();
        lock(&self.waiting).insert(id, sender);
        let pending = Pending { id, answer, waiting: Arc::clone(&self.waiting) };
        self.send(&message, body)?;
        // `close` empties the list. If it did so just before our entry came, nobody would ever answer.
        if self.is_closed() || self.answers_nothing.load(Ordering::SeqCst) {
            Err(LinkError::Closed)
        } else {
            Ok(pending)
        }
    }

    /// Nobody waits for an answer of the other side any more: all requests end as if the link were closed, and so do later ones.
    /// Messages still go both ways.
    pub fn give_up_requests(&self) {
        self.answers_nothing.store(true, Ordering::SeqCst);
        lock(&self.waiting).clear();
    }

    /// Answers a request of the other side.
    pub(crate) fn cannot(&self, id: u64, known: bool, problem: &str) {
        // If the link is closed, nobody waits for it.
        let _ = self.send(&Out::cannot(id, known, problem, self.language), Vec::new());
    }

    /// Waits until fewer than `bytes` are queued. False if the link closed or `time` passed.
    pub fn wait_below(&self, bytes: usize, time: Duration) -> bool {
        let until = Instant::now() + time;
        let mut queue = lock(&self.queue);
        while !queue.closed && queue.bytes >= bytes {
            let Some(left) = until.checked_duration_since(Instant::now()) else { return false };
            queue = self.changed.wait_timeout(queue, left).unwrap_or_else(PoisonError::into_inner).0;
        }
        !queue.closed
    }

    /// Ends the link at once. What is still queued is lost, and so is what arrived and was not read yet.
    pub fn close(&self) {
        self.stop_sending();
        self.cut.store(true, Ordering::SeqCst);
        self.stream.close();
        // Whoever waits for an answer learns that none will come.
        lock(&self.waiting).clear();
    }

    fn stop_sending(&self) {
        let mut queue = lock(&self.queue);
        queue.closed = true;
        queue.messages.clear();
        drop(queue);
        self.changed.notify_all();
        for (_, credit) in lock(&self.streams).drain() {
            credit.close();
        }
    }

    /// Ends the link, but first lets the reading side take in everything the other side had sent. That is
    /// how it also ends when a message cannot be written: a game that quits writes its last steps and leaves.
    /// Returns at once.
    pub fn wind_down(&self) {
        let first = !lock(&self.queue).closed;
        self.stop_sending();
        if !first {
            return;
        }
        let Some(link) = self.me.upgrade() else { return };
        let quiet = thread::Builder::new().name("link-end".to_owned()).spawn(move || link.close_when_quiet());
        if quiet.is_err() {
            self.close();
        }
    }

    /// The other side normally closes, and then reading ends by itself. This is for one that hangs or goes on
    /// talking.
    fn close_when_quiet(&self) {
        while !self.cut.load(Ordering::SeqCst) {
            let before = self.stream.reads();
            thread::sleep(QUIET);
            // Odd and unchanged: the reader has been waiting all the time, and nothing came.
            let quiet = before % 2 == 1 && before == self.stream.reads();
            if quiet || self.late.load(Ordering::SeqCst) > QUEUE_LIMIT {
                self.close();
            }
        }
    }

    /// Sends what is queued, for at most `time`, and then ends the link.
    pub fn finish(&self, time: Duration) {
        self.wait_below(1, time);
        self.close();
    }

    /// Whether it ended, at least for sending.
    pub fn is_closed(&self) -> bool {
        lock(&self.queue).closed
    }

    /// Reads messages until the link ends, and handles what needs no thought: answers, credit, and
    /// messages this version does not know. `take` gets the rest and returns false to stop.
    pub(crate) fn read_all<In: LinkMessage>(
        &self,
        from: &mut BufReader<Stream>,
        mut take: impl FnMut(Received<In>) -> bool,
    ) -> LinkError {
        loop {
            match self.read_one(from) {
                Ok(Some(received)) => {
                    if !take(received) {
                        return LinkError::Closed;
                    }
                }
                Ok(None) => {}
                Err(error) => return error,
            }
        }
    }

    /// One message, or `None` if it was handled here.
    pub(crate) fn read_one<In: LinkMessage>(
        &self,
        from: &mut BufReader<Stream>,
    ) -> Result<Option<Received<In>>, LinkError> {
        let Some((head, body)) = read_frame(from, LIMITS)? else { return Err(LinkError::Closed) };
        if self.cut.load(Ordering::SeqCst) {
            return Err(LinkError::Closed);
        }
        if self.is_closed() {
            self.late.fetch_add(head.len() + body.len(), Ordering::SeqCst);
        }
        match Decoded::<In>::read(&head)? {
            Decoded::Known(message) => match message.into_reply() {
                Ok((id, outcome)) => {
                    let waiting = lock(&self.waiting).remove(&id);
                    // Nobody waits any more if the time was up.
                    let _ = waiting.map(|waiting| waiting.send((outcome, body)));
                    Ok(None)
                }
                Err(message) => Ok(Some(Received::Message(message, body))),
            },
            Decoded::Unknown { kind, id } => {
                if let Some(id) = id {
                    self.cannot(id, false, &format!("unknown message {kind}"));
                }
                Ok(None)
            }
            Decoded::Bad(bad) => {
                match bad.id {
                    // An answer that cannot be read is no answer. Dropping the sender says so.
                    Some(id) if bad.kind == "reply" => drop(lock(&self.waiting).remove(&id)),
                    Some(id) => self.cannot(id, true, &bad.problem),
                    None => {}
                }
                Ok(Some(Received::Bad(bad)))
            }
        }
    }
}

impl Link<ToGame> {
    /// The game asked for a stream. Noted while reading, so that a `stream_credit` or `stream_close` right
    /// behind it finds it, however late the program opens it.
    pub(crate) fn expect_stream(&self, stream: u64, credit: u64) {
        if let Some(old) = lock(&self.streams).insert(stream, Arc::new(Credit::new(credit))) {
            old.close();
        }
    }

    /// Begins a stream the game asked for, with all the credit that came for it so far. If the game closed it
    /// already, nothing can be sent.
    pub fn open_stream(self: &Arc<Self>, stream: u64) -> OutStream {
        let mut streams = lock(&self.streams);
        let credit = streams.get(&stream).map(Arc::clone);
        let credit = credit.unwrap_or_else(|| {
            let closed = Arc::new(Credit::new(0));
            closed.close();
            closed
        });
        if credit.is_closed() {
            streams.remove(&stream);
        }
        drop(streams);
        if self.is_closed() {
            credit.close();
        }
        OutStream { link: Arc::clone(self), stream, credit }
    }

    pub(crate) fn add_credit(&self, stream: u64, bytes: u64) {
        if let Some(credit) = lock(&self.streams).get(&stream) {
            credit.add(bytes);
        }
    }

    pub(crate) fn close_stream(&self, stream: u64) {
        // It stays in the list until the program has opened and dropped it.
        if let Some(credit) = lock(&self.streams).get(&stream) {
            credit.close();
        }
    }
}

/// What came in.
pub(crate) enum Received<In> {
    Message(In, Vec<u8>),
    Bad(BadMessage),
}

/// An answer that is on its way.
pub struct Pending {
    id: u64,
    answer: Receiver<Answer>,
    waiting: Arc<Waiting>,
}

impl Pending {
    /// The `id` of the request: `request` in `cancel`, `order` in messages that come before the answer.
    pub const fn id(&self) -> u64 {
        self.id
    }

    /// Waits at most this long. `None` if there is no answer yet; then ask again. After an answer there is no other.
    /// Dropping it instead means that nobody waits any more.
    pub fn wait_for(&self, time: Duration) -> Option<Result<Answer, LinkError>> {
        match self.answer.recv_timeout(time) {
            Ok(answer) => Some(Ok(answer)),
            Err(RecvTimeoutError::Timeout) => None,
            Err(RecvTimeoutError::Disconnected) => Some(Err(LinkError::Closed)),
        }
    }

    /// Waits for the answer. [`LinkError::Closed`] if the link ended or the answer could not be read.
    pub fn wait(self, time: Duration) -> Result<(Outcome<Value>, Vec<u8>), LinkError> {
        self.answer.recv_timeout(time).map_err(|error| match error {
            RecvTimeoutError::Timeout => LinkError::TimedOut,
            RecvTimeoutError::Disconnected => LinkError::Closed,
        })
    }
}

impl Drop for Pending {
    fn drop(&mut self) {
        lock(&self.waiting).remove(&self.id);
    }
}

/// How much the game is still willing to receive.
struct Credit {
    /// Bytes left, and whether the stream is closed. The bytes may go below zero by one piece.
    state: Mutex<(i64, bool)>,
    changed: Condvar,
}

impl Credit {
    fn new(bytes: u64) -> Self {
        let bytes = i64::try_from(bytes).unwrap_or(i64::MAX);
        Self { state: Mutex::new((bytes, false)), changed: Condvar::new() }
    }

    fn add(&self, bytes: u64) {
        let mut state = lock(&self.state);
        state.0 = state.0.saturating_add_unsigned(bytes);
        self.changed.notify_all();
    }

    fn close(&self) {
        lock(&self.state).1 = true;
        self.changed.notify_all();
    }

    fn is_closed(&self) -> bool {
        lock(&self.state).1
    }

    /// Waits until something may be sent. False if the stream was closed.
    fn take(&self, bytes: usize) -> bool {
        let mut state = lock(&self.state);
        while state.0 <= 0 && !state.1 {
            state = self.changed.wait(state).unwrap_or_else(PoisonError::into_inner);
        }
        state.0 = state.0.saturating_sub_unsigned(bytes as u64);
        !state.1
    }
}

/// The core's end of `replay_read` and `pack_read`. Use it on a thread of its own: it waits for credit.
pub struct OutStream {
    link: Arc<Link<ToGame>>,
    stream: u64,
    credit: Arc<Credit>,
}

impl OutStream {
    /// Sends one item, cut into pieces. False if the game closed the stream or is gone: stop reading the file.
    pub fn send(&self, item: &StreamItem, bytes: &[u8]) -> bool {
        let mut pieces = bytes.chunks(PIECE).peekable();
        // An item without bytes is still an item.
        let mut piece = pieces.next().unwrap_or_default();
        loop {
            let more = pieces.peek().is_some();
            let message = ToGame::StreamData { stream: self.stream, item: item.clone(), more };
            if !self.credit.take(piece.len()) || !self.wait_for_room() {
                return false;
            }
            if self.link.send(&message, piece.to_vec()).is_err() {
                return false;
            }
            match pieces.next() {
                Some(next) => piece = next,
                None => return true,
            }
        }
    }

    /// A game may give more credit than fits into the queue. That must not look like a game that hangs, and short
    /// messages should not have to wait behind a long queue.
    fn wait_for_room(&self) -> bool {
        while !self.link.wait_below(STREAM_QUEUE, Duration::from_millis(200)) {
            if self.link.is_closed() || self.credit.is_closed() {
                return false;
            }
        }
        true
    }

    /// Everything was sent, or `error` stopped it.
    pub fn end(self, error: Option<ErrorBody>) {
        if !self.credit.is_closed() {
            let _ = self.link.send(&ToGame::StreamEnd { stream: self.stream, error }, Vec::new());
        }
    }
}

impl Drop for OutStream {
    fn drop(&mut self) {
        let mut streams = lock(&self.link.streams);
        // The game may have used the number again meanwhile.
        if streams.get(&self.stream).is_some_and(|credit| Arc::ptr_eq(credit, &self.credit)) {
            streams.remove(&self.stream);
        }
    }
}
