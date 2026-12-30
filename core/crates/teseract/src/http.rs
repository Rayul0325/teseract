//! The local address: `POST /v1/tools/<tool>` for scripts, `/mcp` for AI programs, and the way in for the command line
//! and `teseract mcp`.
//!
//! Only programs on this computer reach it, and only with the key of this user. Web pages are refused even with the key:
//! a browser also runs on this computer, and any page can make it send requests.
//!
//! One thread for each connection and one request for each connection. That is plenty for a few programs, and nothing is
//! left over from one request to the next. Everything a stranger can send has a limit in size and in time, and nothing of
//! the body is read before the key was right.

use std::collections::HashMap;
use std::io::{self, BufRead, BufReader, Read, Write};
use std::net::{Ipv4Addr, Shutdown, SocketAddr, TcpListener, TcpStream};
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError, Weak};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

use base64::Engine;
use base64::engine::general_purpose::STANDARD as BASE64;
use serde_json::{Map, Value, json};
use teseract_core::{Actor, AiName, Error, ErrorCode, Item, Surface, Text};
use teseract_timeline::Presence;

use crate::mcp::{self, Message, Peer};
use crate::names::Session;
use crate::service::Core;
use crate::tools::{Caller, is_slow};

pub(crate) const KEY_HEADER: &str = "X-Teseract-Key";
pub(crate) const AS_HEADER: &str = "X-Teseract-As";
/// The name a `teseract mcp` had with the core before.
pub(crate) const BEFORE_HEADER: &str = "X-Teseract-Before";
/// Where the command line calls tools. Like the API, with the tools that are only for people as well.
pub(crate) const CLI_PATH: &str = "/v1/cli/";
/// Where `teseract mcp` opens its connection.
pub(crate) const STREAM_PATH: &str = "/v1/mcp-stream";
/// The number that proves the yes of a person: see [`DataFolder::write_yes`](teseract_store::DataFolder::write_yes).
pub(crate) const YES_HEADER: &str = "X-Teseract-Yes";
/// Where the command line asks what is in the trash, for its question.
pub(crate) const HELD_PATH: &str = "/v1/trash-held";
/// Where a newer command line asks an old core to make room.
pub(crate) const REPLACE_PATH: &str = "/v1/replace";
const API_PATH: &str = "/v1/tools/";
const MCP_PATH: &str = "/mcp";
const SESSION_HEADER: &str = "Mcp-Session-Id";

const MOST_HEAD: usize = 16 << 10;
const MOST_HEADERS: usize = 64;
/// Ten thousand keyframes at once are about 3 MB.
pub(crate) const MOST_BODY: u64 = 8 << 20;
/// A whole head and a whole body have to arrive within this time.
const HEAD_TIME: Duration = Duration::from_secs(5);
const BODY_TIME: Duration = Duration::from_secs(20);
const WRITE_TIME: Duration = Duration::from_secs(30);
/// Connections at the same time, without those of `teseract mcp`.
const MOST_CONNECTIONS: usize = 64;
/// Calls of one `teseract mcp` at the same time that may wait for something.
const MOST_CALLS: usize = 32;

/// The listener and everybody who is connected.
pub(crate) struct Http {
    shared: Arc<Shared>,
    port: u16,
    accepting: Option<JoinHandle<()>>,
}

struct Shared {
    core: Weak<Core>,
    key: String,
    port: u16,
    stopping: AtomicBool,
    connections: AtomicUsize,
    /// Every `teseract mcp`.
    streams: Mutex<HashMap<Session, TcpStream>>,
}

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}

impl Http {
    /// Listens on 127.0.0.1 and nowhere else. If the port is taken, the system chooses another one.
    pub(crate) fn start(core: &Arc<Core>, port: u16) -> Result<Self, Error> {
        let listen = |port| TcpListener::bind((Ipv4Addr::LOCALHOST, port));
        let listener = listen(port).or_else(|_| listen(0)).map_err(Error::internal)?;
        let port = listener.local_addr().map_err(Error::internal)?.port();
        let shared = Arc::new(Shared {
            core: Arc::downgrade(core),
            key: core.store.key()?,
            port,
            stopping: AtomicBool::new(false),
            connections: AtomicUsize::new(0),
            streams: Mutex::default(),
        });
        let accepting = thread::Builder::new()
            .name("http".to_owned())
            .spawn({
                let shared = Arc::clone(&shared);
                move || accept_all(&listener, &shared)
            })
            .map_err(Error::internal)?;
        Ok(Self { shared, port, accepting: Some(accepting) })
    }

    pub(crate) const fn port(&self) -> u16 {
        self.port
    }

    /// Lets nobody in any more, and ends the connections of `teseract mcp`, which then look for the next core.
    /// Does not wait longer than until `until`. False if somebody is still being served then.
    pub(crate) fn stop(mut self, until: Instant) -> bool {
        self.shared.stopping.store(true, Ordering::SeqCst);
        // Wakes the thread that waits for connections.
        let address = SocketAddr::from((Ipv4Addr::LOCALHOST, self.port));
        let woken = TcpStream::connect_timeout(&address, Duration::from_secs(1)).is_ok();
        if let Some(accepting) = self.accepting.take().filter(|_| woken) {
            let _ = accepting.join();
        }
        for stream in lock(&self.shared.streams).values() {
            let _ = stream.shutdown(Shutdown::Both);
        }
        // Answers that are being written.
        while self.shared.connections.load(Ordering::SeqCst) > 0 {
            if Instant::now() >= until {
                return false;
            }
            thread::sleep(Duration::from_millis(2));
        }
        true
    }
}

fn accept_all(listener: &TcpListener, shared: &Arc<Shared>) {
    for stream in listener.incoming() {
        let stopping = shared.stopping.load(Ordering::SeqCst);
        if stopping {
            // Whoever connected in this moment hears that the core closes and asks the next one. Without an answer they
            // could not tell whether anything was done.
            let _ = listener.set_nonblocking(true);
        }
        match stream {
            Ok(stream) => {
                // On a Mac it is like the one that waits.
                let _ = stream.set_nonblocking(false);
                let_in_one(stream, shared);
            }
            Err(_) if stopping => return,
            // Such as too many open files. Trying again at once would only burn CPU.
            Err(_) => thread::sleep(Duration::from_millis(200)),
        }
    }
}

fn let_in_one(stream: TcpStream, shared: &Arc<Shared>) {
    let place = Place::take(shared);
    if shared.connections.load(Ordering::SeqCst) > MOST_CONNECTIONS {
        return;
    }
    // If no thread can be made, the connection closes, and whoever wanted something tries again.
    let _ = thread::Builder::new().name("http-call".to_owned()).spawn(move || serve(stream, place));
}

/// Counts a connection, also if its thread ends in a way nobody expected.
struct Place(Arc<Shared>);

impl Place {
    fn take(shared: &Arc<Shared>) -> Self {
        shared.connections.fetch_add(1, Ordering::SeqCst);
        Self(Arc::clone(shared))
    }
}

impl Drop for Place {
    fn drop(&mut self) {
        self.0.connections.fetch_sub(1, Ordering::SeqCst);
    }
}

/// The first lines of a request.
struct Head {
    method: String,
    path: String,
    headers: Vec<(String, String)>,
    /// What came behind them already.
    rest: Vec<u8>,
}

impl Head {
    /// The value of a header. An error if it is there twice: then two readers could see two different things.
    fn get(&self, name: &str) -> Result<Option<&str>, Refusal> {
        let mut found =
            self.headers.iter().filter(|(other, _)| other.eq_ignore_ascii_case(name)).map(|(_, value)| value);
        let first = found.next();
        if found.next().is_some() {
            return Err(Refusal::bad(&format!("{name}이 두 번 있어요."), &format!("{name} is there twice.")));
        }
        Ok(first.map(|value| value.trim()))
    }
}

/// An answer that is not the result of a tool.
struct Refusal {
    status: u16,
    error: Box<Error>,
    /// More lines for the head of the answer.
    headers: Vec<(&'static str, String)>,
}

impl Refusal {
    fn new(status: u16, error: Error) -> Self {
        Self { status, error: Box::new(error), headers: Vec::new() }
    }

    fn bad(ko: &str, en: &str) -> Self {
        Self::wrong(400, ko, en)
    }

    fn wrong(status: u16, ko: &str, en: &str) -> Self {
        let fix = Text::new(
            "POST /v1/tools/<도구>에 열쇠와 JSON 본문을 넣어 보내 주세요. 가장 쉬운 길은 teseract 명령이에요.",
            "Send POST /v1/tools/<tool> with the key and a JSON body. The easiest way is the teseract command.",
        );
        Self::new(status, Error::invalid(Text::new(ko, en), fix))
    }
}

/// What became of reading a request.
enum Broken {
    /// Nobody is there any more, or nothing sensible came in time. No answer.
    Gone,
    Refused(Refusal),
}

impl From<Refusal> for Broken {
    fn from(refusal: Refusal) -> Self {
        Self::Refused(refusal)
    }
}

/// Reads with one time limit for everything, so that nobody can hold a thread by sending a byte now and then.
struct Timed<'a> {
    stream: &'a TcpStream,
    until: Instant,
}

impl Read for Timed<'_> {
    fn read(&mut self, buffer: &mut [u8]) -> io::Result<usize> {
        let left = self.until.checked_duration_since(Instant::now()).filter(|left| !left.is_zero());
        self.stream.set_read_timeout(Some(left.ok_or(io::ErrorKind::TimedOut)?))?;
        self.stream.read(buffer)
    }
}

fn read_head(stream: &TcpStream) -> Result<Head, Broken> {
    let mut from = Timed { stream, until: Instant::now() + HEAD_TIME };
    let mut bytes = Vec::new();
    let mut piece = [0; 2048];
    loop {
        let count = match from.read(&mut piece) {
            Ok(0) => return Err(Broken::Gone),
            Ok(count) => count,
            Err(error) if error.kind() == io::ErrorKind::Interrupted => continue,
            Err(error) if matches!(error.kind(), io::ErrorKind::TimedOut | io::ErrorKind::WouldBlock) => {
                return Err(
                    Refusal::wrong(408, "요청이 너무 늦게 와요.", "The request takes too long.").into()
                );
            }
            Err(_) => return Err(Broken::Gone),
        };
        bytes.extend_from_slice(piece.get(..count).unwrap_or_default());
        let mut headers = [httparse::EMPTY_HEADER; MOST_HEADERS];
        let mut request = httparse::Request::new(&mut headers);
        match request.parse(&bytes) {
            Ok(httparse::Status::Complete(length)) => {
                let text = |bytes: &[u8]| String::from_utf8(bytes.to_vec());
                let headers: Result<Vec<_>, _> = request
                    .headers
                    .iter()
                    .map(|header| text(header.value).map(|value| (header.name.to_owned(), value)))
                    .collect();
                let headers = headers
                    .map_err(|_| Refusal::bad("머리글이 UTF-8이 아니에요.", "A header is not UTF-8."))?;
                return Ok(Head {
                    method: request.method.unwrap_or_default().to_owned(),
                    path: request.path.unwrap_or_default().to_owned(),
                    headers,
                    rest: bytes.split_off(length),
                });
            }
            Ok(httparse::Status::Partial) if bytes.len() < MOST_HEAD => {}
            Ok(httparse::Status::Partial) | Err(httparse::Error::TooManyHeaders) => {
                return Err(Refusal::wrong(431, "머리글이 너무 길어요.", "The headers are too long.").into());
            }
            Err(_) => {
                return Err(Refusal::bad("HTTP 요청이 아니에요.", "This is not an HTTP request.").into());
            }
        }
    }
}

fn read_body(stream: &TcpStream, head: &mut Head) -> Result<Vec<u8>, Broken> {
    if head.get("Transfer-Encoding")?.is_some() {
        let (ko, en) = (
            "본문을 조각으로 받지 않아요. Content-Length를 넣어 주세요.",
            "The body cannot come in chunks. Send Content-Length.",
        );
        return Err(Refusal::wrong(411, ko, en).into());
    }
    let length = match head.get("Content-Length")? {
        // There may be a body all the same, and to leave it out in silence would do something else than was asked.
        None => {
            let (ko, en) = (
                "Content-Length가 없어요. 본문이 비어 있으면 0을 넣어 주세요.",
                "Content-Length is missing. Send 0 if the body is empty.",
            );
            return Err(Refusal::wrong(411, ko, en).into());
        }
        Some(length) if !length.is_empty() && length.bytes().all(|digit| digit.is_ascii_digit()) => {
            length.parse().unwrap_or(u64::MAX)
        }
        Some(_) => {
            return Err(
                Refusal::bad("Content-Length가 수가 아니에요.", "Content-Length is not a number.").into()
            );
        }
    };
    if length > MOST_BODY {
        let megabytes = MOST_BODY >> 20;
        return Err(Refusal::wrong(
            413,
            &format!("본문이 너무 커요. {megabytes}MB까지 받아요."),
            &format!("The body is too large. The limit is {megabytes} MB."),
        )
        .into());
    }
    if head.get("Expect")?.is_some_and(|expect| expect.eq_ignore_ascii_case("100-continue")) {
        let mut to = stream;
        to.write_all(b"HTTP/1.1 100 Continue\r\n\r\n").map_err(|_| Broken::Gone)?;
    }
    let mut body = std::mem::take(&mut head.rest);
    // More than was announced would be another request, and there is only one.
    body.truncate(usize::try_from(length).unwrap_or(usize::MAX));
    let missing = length - body.len() as u64;
    let from = Timed { stream, until: Instant::now() + BODY_TIME };
    from.take(missing).read_to_end(&mut body).map_err(|error| match error.kind() {
        io::ErrorKind::TimedOut | io::ErrorKind::WouldBlock => {
            Broken::from(Refusal::wrong(408, "본문이 너무 늦게 와요.", "The body takes too long."))
        }
        _ => Broken::Gone,
    })?;
    if body.len() as u64 == length { Ok(body) } else { Err(Broken::Gone) }
}

/// Compares without telling by the time it takes how much was right.
fn is_same(a: &str, b: &str) -> bool {
    a.len() == b.len() && a.bytes().zip(b.bytes()).fold(0, |all, (a, b)| all | (a ^ b)) == 0
}

/// Only programs with the key, and no web pages. Looks at nothing else before.
fn let_in(shared: &Shared, head: &Head) -> Result<(), Refusal> {
    let refuse = |status| Err(Refusal::new(status, Error::Unauthorized));
    // A browser says for which page it asks, and programs do not. `Sec-Fetch-Site: none` is an address typed by hand.
    let from_page = head.get("Origin")?.is_some()
        || head.get("Sec-Fetch-Site")?.is_some_and(|site| !site.eq_ignore_ascii_case("none"));
    // A page can give its own name the address 127.0.0.1. Then the name is still in here.
    let host = head.get("Host")?.unwrap_or_default().to_ascii_lowercase();
    let is_us = ["127.0.0.1", "localhost"].iter().any(|name| host == format!("{name}:{}", shared.port));
    if from_page || !is_us {
        return refuse(403);
    }
    match head.get(KEY_HEADER)? {
        Some(key) if is_same(key, &shared.key) => Ok(()),
        _ => refuse(401),
    }
}

/// What goes back.
struct Reply {
    status: u16,
    headers: Vec<(&'static str, String)>,
    body: Option<Value>,
}

impl Reply {
    const fn new(status: u16, body: Value) -> Self {
        Self { status, headers: Vec::new(), body: Some(body) }
    }

    const fn empty(status: u16) -> Self {
        Self { status, headers: Vec::new(), body: None }
    }
}

const fn reason(status: u16) -> &'static str {
    match status {
        200 => "OK",
        202 => "Accepted",
        400 => "Bad Request",
        401 => "Unauthorized",
        403 => "Forbidden",
        404 => "Not Found",
        405 => "Method Not Allowed",
        408 => "Request Timeout",
        409 => "Conflict",
        410 => "Gone",
        411 => "Length Required",
        413 => "Content Too Large",
        431 => "Request Header Fields Too Large",
        503 => "Service Unavailable",
        _ => "Internal Server Error",
    }
}

fn write_reply(mut stream: &TcpStream, reply: &Reply) -> io::Result<()> {
    let body = reply.body.as_ref().map(Value::to_string).unwrap_or_default();
    let mut head = format!("HTTP/1.1 {} {}\r\n", reply.status, reason(reply.status));
    if reply.body.is_some() {
        head += "Content-Type: application/json\r\n";
    }
    for (name, value) in &reply.headers {
        head += &format!("{name}: {value}\r\n");
    }
    head += &format!(
        "Content-Length: {}\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n",
        body.len()
    );
    stream.set_write_timeout(Some(WRITE_TIME))?;
    stream.write_all(head.as_bytes())?;
    stream.write_all(body.as_bytes())
}

/// Closes so that the answer arrives. Closing while something of a refused request is still unread would throw away what
/// is on its way to the other side.
fn close(stream: &TcpStream) {
    let _ = stream.shutdown(Shutdown::Write);
    let rest = Timed { stream, until: Instant::now() + Duration::from_millis(500) };
    let _ = io::copy(&mut rest.take(1 << 20), &mut io::sink());
}

const fn status_of(code: ErrorCode) -> u16 {
    use ErrorCode as C;
    match code {
        C::NotFound => 404,
        C::InvalidArgument | C::Unsupported => 400,
        C::Unauthorized => 401,
        C::ClientBusy | C::NotEnoughMemory | C::CoreOutdated => 503,
        C::Internal | C::FfmpegUnavailable | C::ExportFailed | C::DiskFull => 500,
        _ => 409,
    }
}

fn serve(stream: TcpStream, place: Place) {
    let shared = Arc::clone(&place.0);
    let Some(core) = shared.core.upgrade() else { return };
    // Small answers should not wait for more.
    let _ = stream.set_nodelay(true);
    if core.is_closing() {
        // Nothing of the request is even read, so whoever sent it can safely ask the next core.
        let _ = write_reply(&stream, &Reply::empty(crate::client::CLOSING));
        return close(&stream);
    }
    let refused = |refusal: Refusal| Reply {
        headers: refusal.headers,
        ..Reply::new(refusal.status, json!(refusal.error.body(core.language())))
    };
    let mut head = match read_head(&stream) {
        Ok(head) => head,
        Err(Broken::Gone) => return,
        Err(Broken::Refused(refusal)) => {
            let _ = write_reply(&stream, &refused(refusal));
            return close(&stream);
        }
    };
    if let Err(refusal) = let_in(&shared, &head) {
        let _ = write_reply(&stream, &refused(refusal));
        return close(&stream);
    }
    if head.path == STREAM_PATH && head.method == "POST" {
        // It lives as long as the AI program and does not count as a call.
        drop(place);
        return run_stream(&core, &shared, stream, &head);
    }
    let reply = match answer(&core, &stream, &mut head) {
        Ok(reply) => reply,
        Err(Broken::Gone) => return,
        Err(Broken::Refused(refusal)) => refused(refusal),
    };
    let _ = write_reply(&stream, &reply);
    close(&stream);
}

fn answer(core: &Arc<Core>, stream: &TcpStream, head: &mut Head) -> Result<Reply, Broken> {
    let path = head.path.clone();
    let path = path.split('?').next().unwrap_or_default();
    let (way, tool) = match (path.strip_prefix(API_PATH), path.strip_prefix(CLI_PATH)) {
        (Some(tool), _) => (Surface::Api, tool),
        (_, Some(tool)) => (Surface::Cli, tool),
        _ if path == MCP_PATH => return answer_mcp(core, stream, head),
        _ if path == REPLACE_PATH && head.method == "POST" => return Ok(replace(core)),
        _ if path == HELD_PATH && head.method == "POST" => return Ok(held(core)),
        _ => {
            let error = Error::NotFound { what: Item::Tool, id: path.to_owned() };
            return Err(Refusal::new(404, error).into());
        }
    };
    if head.method != "POST" {
        return Err(not_post().into());
    }
    let body = read_body(stream, head)?;
    let given = if body.is_empty() {
        Value::Null
    } else {
        serde_json::from_slice(&body)
            .map_err(|_| Refusal::bad("본문이 JSON이 아니에요.", "The body is not JSON."))?
    };
    let name = head.get(AS_HEADER)?.unwrap_or(if way == Surface::Cli { "cli" } else { "api" });
    let who = Actor::Ai(AiName::new(name).map_err(|error| Refusal::new(400, error))?);
    let yes = head.get(YES_HEADER)?.filter(|_| way == Surface::Cli).map(str::to_owned);
    // Nothing was done, so whoever asks can safely ask the next core.
    let Some(_at_work) = core.begin_work() else { return Ok(Reply::empty(crate::client::CLOSING)) };
    let agreed = yes.and_then(|yes| core.store.take_yes(|right| is_same(&yes, right)));
    let caller = Caller { who, presence: Presence::Calls, way, game: None, gone: gone(stream), agreed };
    Ok(match core.call(&caller, tool, given) {
        Ok(answer) => Reply::new(200, answer.with_pictures_inside()),
        Err(error) => Reply::new(status_of(error.code()), json!(error.body(core.language()))),
    })
}

/// What is in the trash.
fn held(core: &Core) -> Reply {
    match core.store.held_in_trash() {
        Ok(held) => Reply::new(200, json!(held)),
        Err(error) => Reply::new(status_of(error.code()), json!(error.body(core.language()))),
    }
}

fn not_post() -> Refusal {
    Refusal {
        headers: vec![("Allow", "POST".to_owned())],
        ..Refusal::wrong(405, "여기는 POST로만 부를 수 있어요.", "This only takes POST.")
    }
}

/// A newer program wants its own core.
fn replace(core: &Core) -> Reply {
    let replaced = core.make_room();
    if replaced {
        core.log.line("a newer command line is here, and there is nothing to do: making room for its core");
    }
    Reply::new(200, json!({ "replaced": replaced }))
}

/// Whether the other side closed the connection without waiting for the answer.
fn gone(stream: &TcpStream) -> Arc<dyn Fn() -> bool + Send + Sync> {
    let stream = stream.try_clone();
    Arc::new(move || {
        let Ok(stream) = &stream else { return false };
        // The time limit belongs to the connection, and nobody else reads from it while the tool works.
        let _ = stream.set_read_timeout(Some(Duration::from_millis(1)));
        match stream.peek(&mut [0]) {
            Ok(count) => count == 0,
            Err(error) => !matches!(
                error.kind(),
                io::ErrorKind::TimedOut | io::ErrorKind::WouldBlock | io::ErrorKind::Interrupted
            ),
        }
    })
}

// MCP over HTTP

/// A program that talks to `/mcp`.
struct Remote<'a> {
    core: &'a Core,
    stream: &'a TcpStream,
    /// The name it gives itself in `X-Teseract-As`. Two windows of one program can tell themselves apart with it.
    chosen: Option<AiName>,
    /// An older client: what it was called when it said `initialize`.
    session: Option<AiName>,
    /// Filled in by `initialize`.
    begun: Mutex<Option<Session>>,
}

impl Peer for Remote<'_> {
    fn name(&self, program: &str) -> Result<AiName, Error> {
        match (&self.chosen, &self.session) {
            (Some(name), _) | (None, Some(name)) => Ok(name.clone()),
            (None, None) => self.core.names.of_loose(program, |name| self.core.scenes.has_one(name)),
        }
    }

    fn is_shared(&self) -> bool {
        self.chosen.is_none() && self.session.is_none()
    }

    fn presence(&self) -> Presence {
        Presence::Calls
    }

    fn gone(&self, _: &Value) -> Arc<dyn Fn() -> bool + Send + Sync> {
        gone(self.stream)
    }

    fn begin(&self, program: &str) -> Result<(), Error> {
        let (session, _) = self.core.names.begin_quiet(program, |name| self.core.scenes.has_one(name))?;
        *lock(&self.begun) = Some(session);
        Ok(())
    }

    fn begun(&self) -> Option<String> {
        self.session.as_ref().map(ToString::to_string)
    }
}

fn answer_mcp(core: &Arc<Core>, stream: &TcpStream, head: &mut Head) -> Result<Reply, Broken> {
    let session: Option<Session> = head.get(SESSION_HEADER)?.and_then(|id| id.parse().ok());
    let known = session.and_then(|session| core.names.of_quiet(session));
    match head.method.as_str() {
        "POST" => {}
        "DELETE" if session.is_some() => {
            let ended = session.and_then(|session| core.names.end_quiet(session));
            if let Some(name) = &ended {
                // Nobody else can have this name, so what it holds is free now.
                core.scenes.quiet_ended(name);
            }
            return Ok(Reply::empty(if ended.is_some() { 200 } else { 404 }));
        }
        _ => return Err(not_post().into()),
    }
    let body = read_body(stream, head)?;
    let message = match Message::read(&body) {
        Ok(message) => message,
        Err(failure) => return Ok(Reply::new(400, failure)),
    };
    let (id, method, params) = match message {
        // Nothing that is said this way changes anything here.
        Message::Notification { .. } | Message::Response => return Ok(Reply::empty(202)),
        Message::Request { id, method, params } => (id, method, params),
    };
    if let Err(failure) = check_headers(head, &id, &method, &params)? {
        return Ok(Reply::new(400, failure));
    }
    let is_modern = mcp::version_in(&params).is_some();
    if !is_modern && method != "initialize" && head.get(SESSION_HEADER)?.is_some() && known.is_none() {
        // The client begins anew with `initialize`.
        let failure = mcp::failure(Some(&id), mcp::INVALID_REQUEST, "This session is over.", None);
        return Ok(Reply::new(404, failure));
    }
    let chosen =
        head.get(AS_HEADER)?.map(AiName::new).transpose().map_err(|error| Refusal::new(400, error))?;
    let peer = Remote { core, stream, chosen, session: known, begun: Mutex::default() };
    let Some(_at_work) = core.begin_work() else { return Ok(Reply::empty(crate::client::CLOSING)) };
    let answer = mcp::answer(core, &peer, &id, &method, &params);
    let status = match answer["error"]["code"].as_i64() {
        Some(mcp::METHOD_NOT_FOUND) => 404,
        Some(mcp::UNSUPPORTED_VERSION) => 400,
        Some(mcp::INVALID_PARAMS) if mcp::is_malformed(&params, peer.session.is_some()) => 400,
        _ => 200,
    };
    let mut reply = Reply::new(status, answer);
    if let Some(session) = *lock(&peer.begun) {
        reply.headers.push((SESSION_HEADER, session.to_string()));
    }
    Ok(reply)
}

/// Clients of the present generation repeat in the headers what the body says. Both have to agree.
fn check_headers(
    head: &Head,
    id: &Value,
    method: &str,
    params: &Map<String, Value>,
) -> Result<Result<(), Value>, Refusal> {
    let version = head.get("MCP-Protocol-Version")?;
    let mismatch = |name: &str, header: Option<&str>, body: &str| {
        let said = header.map_or_else(|| "is missing".to_owned(), |header| format!("is '{header}'"));
        let text = format!("Header mismatch: {name} {said}, but the body says '{body}'");
        Ok(Err(mcp::failure(Some(id), mcp::HEADER_MISMATCH, &text, None)))
    };
    let Some(said) = mcp::version_in(params) else {
        return match version {
            // Then the fields in the body are missing, which the next step says.
            None | Some(mcp::MODERN) => Ok(Ok(())),
            Some(version) if mcp::LEGACY.contains(&version) => Ok(Ok(())),
            Some(version) => {
                let data = json!({ "supported": [mcp::MODERN], "requested": version });
                let text = "Unsupported protocol version";
                Ok(Err(mcp::failure(Some(id), mcp::UNSUPPORTED_VERSION, text, Some(data))))
            }
        };
    };
    let said = said.as_str().unwrap_or_default();
    if version != Some(said) {
        return mismatch("MCP-Protocol-Version", version, said);
    }
    let named = head.get("Mcp-Method")?;
    if named != Some(method) {
        return mismatch("Mcp-Method", named, method);
    }
    if method == "tools/call" {
        let tool = params.get("name").and_then(Value::as_str).unwrap_or_default();
        let named = head.get("Mcp-Name")?;
        if named.and_then(plain).as_deref() != Some(tool) {
            return mismatch("Mcp-Name", named, tool);
        }
    }
    Ok(Ok(()))
}

/// A header value that may be written as `=?base64?…?=`.
fn plain(value: &str) -> Option<String> {
    match value.strip_prefix("=?base64?").and_then(|rest| rest.strip_suffix("?=")) {
        Some(encoded) => String::from_utf8(BASE64.decode(encoded).ok()?).ok(),
        None => Some(value.to_owned()),
    }
}

// The connection of a `teseract mcp`

/// Whether somebody still wants the answers of a connection, and which requests were taken back.
struct Wanted {
    open: AtomicBool,
    /// Requests at work, by their id as JSON text. True once the client cancelled it.
    at_work: Mutex<HashMap<String, Arc<AtomicBool>>>,
}

struct Local {
    core: Arc<Core>,
    session: Session,
    before: Option<AiName>,
    /// Older clients: what the program is called.
    begun: Mutex<Option<String>>,
    wanted: Arc<Wanted>,
    out: Mutex<TcpStream>,
}

impl Peer for Local {
    fn name(&self, program: &str) -> Result<AiName, Error> {
        let holds = |name: &AiName| self.core.scenes.has_one(name);
        self.core.names.of_connection(self.session, program, self.before.as_ref(), holds)
    }

    fn is_shared(&self) -> bool {
        false
    }

    fn presence(&self) -> Presence {
        Presence::Connection
    }

    fn gone(&self, id: &Value) -> Arc<dyn Fn() -> bool + Send + Sync> {
        let wanted = Arc::clone(&self.wanted);
        let cancelled = lock(&wanted.at_work).get(&id.to_string()).cloned();
        Arc::new(move || {
            !wanted.open.load(Ordering::SeqCst)
                || cancelled.as_ref().is_some_and(|cancelled| cancelled.load(Ordering::SeqCst))
        })
    }

    fn begin(&self, program: &str) -> Result<(), Error> {
        *lock(&self.begun) = Some(program.to_owned());
        Ok(())
    }

    fn begun(&self) -> Option<String> {
        lock(&self.begun).clone()
    }
}

impl Local {
    fn say(&self, message: &Value) {
        let mut line = message.to_string();
        line.push('\n');
        // If the other side is gone, reading ends too.
        let _ = lock(&self.out).write_all(line.as_bytes());
    }

    fn handle(&self, id: &Value, method: &str, params: &Map<String, Value>) {
        // While the core ends, this connection ends too, and `teseract mcp` asks the next core.
        let Some(_at_work) = self.core.begin_work() else { return };
        let answer = mcp::answer(&self.core, self, id, method, params);
        let cancelled = lock(&self.wanted.at_work).remove(&id.to_string());
        // Nobody wants to hear of a request that was cancelled.
        if !cancelled.is_some_and(|cancelled| cancelled.load(Ordering::SeqCst)) {
            self.say(&answer);
        }
    }
}

/// Speaks MCP, one message in each line, until the other side closes. That is the end of the AI program, so whatever it
/// has is free again.
fn run_stream(core: &Arc<Core>, shared: &Arc<Shared>, stream: TcpStream, head: &Head) {
    let session = Session::new_v4();
    let before = head.get(BEFORE_HEADER).ok().flatten().and_then(|name| AiName::new(name).ok());
    let (Ok(out), Ok(kept)) = (stream.try_clone(), stream.try_clone()) else { return };
    let _ = stream.set_read_timeout(None);
    let _ = stream.set_write_timeout(Some(WRITE_TIME));
    if (&stream)
        .write_all(
            b"HTTP/1.1 101 Switching Protocols\r\nConnection: Upgrade\r\nUpgrade: teseract-mcp\r\n\r\n",
        )
        .is_err()
    {
        return;
    }
    core.names.connect(session);
    lock(&shared.streams).insert(session, kept);
    if shared.stopping.load(Ordering::SeqCst) {
        let _ = stream.shutdown(Shutdown::Both);
    }
    core.log.line("an AI program connected through teseract mcp");
    let wanted = Arc::new(Wanted { open: AtomicBool::new(true), at_work: Mutex::default() });
    let local = Arc::new(Local {
        core: Arc::clone(core),
        session,
        before,
        begun: Mutex::default(),
        wanted: Arc::clone(&wanted),
        out: Mutex::new(out),
    });
    let mut from = BufReader::new(io::Cursor::new(head.rest.clone()).chain(&stream));
    let calls = read_lines(&local, &mut from);
    // Nobody takes the answers any more. What waits for a game gives up, and the rest is over in a moment.
    wanted.open.store(false, Ordering::SeqCst);
    for call in calls {
        let _ = call.join();
    }
    lock(&shared.streams).remove(&session);
    let names = core.names.disconnect(session);
    for name in &names {
        core.scenes.connection_ended(name);
    }
    core.log
        .line(format!("the AI program {} is gone", names.first().map_or("without a name", AiName::as_str)));
    core.wake();
}

/// Answers line by line. Quick calls one after the other, so that they work in the order in which they were made; those
/// that may wait for something get a thread. Returns the ones that are still at work at the end.
fn read_lines(local: &Arc<Local>, from: &mut impl BufRead) -> Vec<JoinHandle<()>> {
    let mut calls: Vec<JoinHandle<()>> = Vec::new();
    let mut line = Vec::new();
    loop {
        line.clear();
        match from.by_ref().take(MOST_BODY + 1).read_until(b'\n', &mut line) {
            Ok(0) | Err(_) => return calls,
            Ok(count) if count as u64 > MOST_BODY => {
                let text = "This message is too long.";
                local.say(&mcp::failure(None, mcp::INVALID_REQUEST, text, None));
                return calls;
            }
            Ok(_) => {}
        }
        if line.trim_ascii().is_empty() {
            continue;
        }
        calls.retain(|call| !call.is_finished());
        let (id, method, params) = match Message::read(&line) {
            Ok(Message::Request { id, method, params }) => (id, method, params),
            Ok(Message::Notification { method, params }) => {
                if method == "notifications/cancelled"
                    && let Some(id) = params.get("requestId")
                    && let Some(cancelled) = lock(&local.wanted.at_work).get(&id.to_string())
                {
                    cancelled.store(true, Ordering::SeqCst);
                }
                continue;
            }
            Ok(Message::Response) => continue,
            Err(failure) => {
                local.say(&failure);
                continue;
            }
        };
        lock(&local.wanted.at_work).insert(id.to_string(), Arc::default());
        let waits = method == "tools/call" && params.get("name").and_then(Value::as_str).is_some_and(is_slow);
        if waits && calls.len() < MOST_CALLS {
            let apart = Arc::clone(local);
            let (again, name, given) = (id.clone(), method.clone(), params.clone());
            let begun = thread::Builder::new()
                .name("mcp-call".to_owned())
                .spawn(move || apart.handle(&again, &name, &given));
            if let Ok(call) = begun {
                calls.push(call);
                continue;
            }
        }
        local.handle(&id, &method, &params);
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;

    #[test]
    fn keys_and_header_values() {
        assert!(is_same("abc", "abc"));
        assert!(!is_same("abc", "abd") && !is_same("abc", "ab") && !is_same("", "a"));
        assert_eq!(plain("status").as_deref(), Some("status"));
        assert_eq!(plain("=?base64?c3RhdHVz?=").as_deref(), Some("status"));
        assert_eq!(plain("=?base64?***?="), None);
    }
}
