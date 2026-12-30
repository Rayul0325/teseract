//! A pretend core for the tests of the mod. Never shipped.
//!
//! It lets games in like the real one, keeps recordings on the disk so that it can be killed and started
//! again, writes down everything it hears, and otherwise does what a script says.
//! `examples-shared/README.md` explains the options, the script and the files.

use std::collections::HashMap;
use std::fs::{self, File, OpenOptions};
use std::io::{BufReader, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use std::process::exit;
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::thread;
use std::time::{Duration, Instant};

use serde::Deserialize;
use serde_json::{Map, Value, json};
use teseract_core::{Error, Language, RecordingId, RecordingState, Timestamp};
use teseract_link::*;

const USAGE: i32 = 2;
const ALREADY_RUNNING: i32 = 3;
const DIED: i32 = 9;

/// `--name value` or the environment variable `TESERACT_STAND_IN_NAME`. Other options are ignored, because the mod
/// starts this program as if it were the real one.
fn option(name: &str) -> Option<String> {
    let mut args = std::env::args().skip_while(|arg| arg.strip_prefix("--") != Some(name));
    args.next()
        .and_then(|_| args.next())
        .or_else(|| std::env::var(format!("TESERACT_STAND_IN_{}", name.to_uppercase())).ok())
}

fn main() {
    let (Some(data), Some(out)) = (option("data"), option("out")) else {
        let _ = writeln!(std::io::stderr(), "needs --data <folder> --out <folder>");
        exit(USAGE);
    };
    match run(Path::new(&data), PathBuf::from(out)) {
        Ok(()) => {}
        Err(LinkError::AlreadyRunning) => exit(ALREADY_RUNNING),
        Err(error) => {
            let _ = writeln!(std::io::stderr(), "{error}");
            exit(1);
        }
    }
}

fn run(data: &Path, out: PathBuf) -> Result<(), LinkError> {
    fs::create_dir_all(&out)?;
    let claim = LinkPlace::new(data).claim()?;
    let bad = |error: serde_json::Error| LinkError::BadMessage(format!("the script: {error}"));
    let script = match option("script") {
        Some(path) => serde_json::from_slice(&fs::read(path)?).map_err(bad)?,
        None => Script::default(),
    };
    let options = ServerOptions {
        protocols: script.protocol_min.unwrap_or(OLDEST_PROTOCOL)
            ..=script.protocol_max.unwrap_or(teseract_core::LINK_PROTOCOL_VERSION),
        reconnect_wait_seconds: script.reconnect_wait_seconds.unwrap_or(60),
        ..ServerOptions::new(script.version.clone().unwrap_or_else(|| "0.1.0".to_owned()))
    };
    let wait = Duration::from_secs(options.reconnect_wait_seconds.into());
    let core = Arc::new(StandIn::new(script, out)?);
    core.note("started", None, Value::Null, &[]);
    let _server = Server::start(claim, options, Arc::clone(&core) as Arc<dyn Handler>)?;
    // A test program may look at a file now and then; the real core never does.
    let mut done = 0;
    loop {
        thread::sleep(Duration::from_millis(20));
        core.close_overdue(wait);
        let text = fs::read_to_string(core.out.join("control.jsonl")).unwrap_or_default();
        // Only whole lines: the last one may still be growing.
        let lines: Vec<&str> = text.split_inclusive('\n').filter(|line| line.ends_with('\n')).collect();
        for line in lines.iter().skip(done) {
            match serde_json::from_str::<Action>(line) {
                Ok(Action::Stop) => {
                    core.note("stopped", None, Value::Null, &[]);
                    return Ok(());
                }
                Ok(action) => {
                    for game in core.games() {
                        core.act(&game, &action, None);
                    }
                    // Dying works without a game too.
                    if let Action::Die = action {
                        core.die();
                    }
                }
                Err(error) => core.note("bad_control", None, json!(error.to_string()), &[]),
            }
        }
        done = done.max(lines.len());
    }
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default, deny_unknown_fields)]
struct Script {
    version: Option<String>,
    protocol_min: Option<u32>,
    protocol_max: Option<u32>,
    /// What to answer when a newer mod asks whether there is work to do.
    busy: bool,
    reconnect_wait_seconds: Option<u32>,
    /// Acknowledge recordings after this many steps.
    ack_every: Option<u64>,
    rules: Vec<Rule>,
}

/// When a message of kind `on` arrives whose fields are as in `where`, do the actions, at most `times` times.
#[derive(Debug, Clone, Deserialize)]
#[serde(deny_unknown_fields)]
struct Rule {
    /// The `type` of a message, or `connected`.
    on: String,
    #[serde(default, rename = "where")]
    fields: Map<String, Value>,
    #[serde(default)]
    times: Option<u64>,
    #[serde(rename = "do")]
    actions: Vec<Action>,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "snake_case")]
enum Action {
    /// Sends any head, also of kinds that do not exist yet. `body` is hex.
    Send {
        head: Value,
        #[serde(default)]
        body: String,
    },
    /// Sends a request and writes down the answer. The `id` is made up here, so leave it out.
    Ask {
        head: Map<String, Value>,
        #[serde(default)]
        body: String,
    },
    /// Answers the message that set off the rule.
    Reply(Value),
    /// The same with an error.
    ReplyError(Value),
    WaitMs(u64),
    /// Cuts the link without a word.
    Cut,
    /// Ends the program at once, as if it had been killed.
    Die,
    /// Ends the program in the normal way. Only in `control.jsonl`.
    Stop,
}

struct StandIn {
    script: Script,
    out: PathBuf,
    received: Arc<Mutex<File>>,
    state: Mutex<State>,
}

struct State {
    games: Vec<Arc<Game>>,
    inbox: Inbox,
    files: HashMap<RecordingId, File>,
    /// How often each rule was used, also before the program was started again.
    used: HashMap<usize, u64>,
}

impl StandIn {
    fn new(script: Script, out: PathBuf) -> Result<Self, LinkError> {
        let received = OpenOptions::new().create(true).append(true).open(out.join("received.jsonl"))?;
        let used = fs::read(out.join("used-rules.json"))
            .ok()
            .and_then(|text| serde_json::from_slice(&text).ok())
            .unwrap_or_default();
        let mut inbox = Inbox::default();
        let mut files = HashMap::new();
        for entry in fs::read_dir(&out)?.flatten() {
            let path = entry.path();
            let id = path.file_name().and_then(|name| name.to_str()).and_then(|name| {
                name.strip_prefix("recording-")?.strip_suffix(".steps")?.parse::<RecordingId>().ok()
            });
            let Some(id) = id else { continue };
            let (steps, good_bytes, ended) = read_steps(&path)?;
            let mut file = OpenOptions::new().write(true).open(&path)?;
            // The last step may be half written.
            file.set_len(good_bytes)?;
            file.seek(SeekFrom::End(0))?;
            if !ended {
                inbox.restore(id, steps, Instant::now());
                files.insert(id, file);
            }
        }
        let state = State { games: Vec::new(), inbox, files, used };
        Ok(Self { script, out, received: Arc::new(Mutex::new(received)), state: Mutex::new(state) })
    }

    fn state(&self) -> MutexGuard<'_, State> {
        self.state.lock().unwrap_or_else(PoisonError::into_inner)
    }

    fn games(&self) -> Vec<Arc<Game>> {
        self.state().games.clone()
    }

    fn recording_file(&self, id: RecordingId) -> PathBuf {
        self.out.join(format!("recording-{id}.steps"))
    }

    fn note(&self, what: &str, game: Option<&Game>, head: Value, body: &[u8]) {
        write_line(&self.received(), what, game, &head, body);
    }

    fn received(&self) -> Arc<Mutex<File>> {
        Arc::clone(&self.received)
    }

    fn die(&self) -> ! {
        self.note("died", None, Value::Null, &[]);
        exit(DIED);
    }

    fn close_overdue(&self, wait: Duration) {
        let overdue = self.state().inbox.overdue(Instant::now(), wait);
        self.recover(&overdue, None);
    }

    /// These recordings end without their last step. What came before is kept.
    fn recover(&self, recordings: &[RecordingId], game: Option<&Game>) {
        for id in recordings {
            self.state().files.remove(id);
            // Marks the file as ended for the next start.
            let _ = fs::write(self.out.join(format!("recording-{id}.recovered")), b"");
            self.note("recovered", game, json!({ "recording_id": id }), &[]);
            if let Some(game) = game {
                let _ = game.send(&self.ended(*id), Vec::new());
            }
        }
    }

    fn run_rules(&self, game: &Arc<Game>, kind: &str, head: &Value) -> bool {
        let mut answered = false;
        for (number, rule) in self.script.rules.iter().enumerate() {
            let fits =
                rule.on == kind && rule.fields.iter().all(|(name, value)| head.get(name) == Some(value));
            if !fits {
                continue;
            }
            {
                let mut state = self.state();
                let used = state.used.entry(number).or_default();
                if rule.times.is_some_and(|times| *used >= times) {
                    continue;
                }
                *used += 1;
                let text = serde_json::to_vec(&state.used).unwrap_or_default();
                let _ = fs::write(self.out.join("used-rules.json"), text);
            }
            for action in &rule.actions {
                answered |= matches!(action, Action::Reply(_) | Action::ReplyError(_));
                self.act(game, action, head.get("id"));
            }
        }
        answered
    }

    /// Everything here is as strict as in the real core: the message must exist and be allowed for this game.
    fn ask(&self, game: &Arc<Game>, head: &Map<String, Value>, body: &str) {
        let kind = head.get("type").cloned().unwrap_or_default();
        let read = |id: u64| {
            let mut head = head.clone();
            head.insert("id".to_owned(), id.into());
            serde_json::from_value::<ToGame>(Value::Object(head))
        };
        if let Err(error) = read(0) {
            return self.note("bad_control", Some(game), json!(error.to_string()), &[]);
        }
        // It was readable a moment ago, so the other message is never sent.
        let make = |id| read(id).unwrap_or(ToGame::Cancel { request: 0 });
        let pending = match game.request(make, from_hex(body).unwrap_or_default()) {
            Ok(pending) => pending,
            Err(error) => return self.note("bad_control", Some(game), json!(error.to_string()), &[]),
        };
        let number = pending.id();
        let (out, game) = (self.received(), Arc::clone(game));
        thread::spawn(move || {
            let answer = pending.wait(Duration::from_secs(600));
            let (outcome, body) = match answer {
                Ok((Outcome::Result(value), body)) => (json!({ "result": value }), body),
                Ok((Outcome::Error(value), body)) => (json!({ "error": value }), body),
                Err(error) => (json!({ "none": error.to_string() }), Vec::new()),
            };
            let mut head = json!({ "to": kind, "id": number });
            if let (Some(head), Value::Object(outcome)) = (head.as_object_mut(), outcome) {
                head.extend(outcome);
            }
            write_line(&out, "answer", Some(&game), &head, &body);
        });
    }

    fn act(&self, game: &Arc<Game>, action: &Action, id: Option<&Value>) {
        let send = |head: Value, body: Vec<u8>| {
            let _ = game.link().send_head(head.to_string().into_bytes(), body);
        };
        match action {
            Action::Send { head, body } => send(head.clone(), from_hex(body).unwrap_or_default()),
            Action::Ask { head, body } => self.ask(game, head, body),
            Action::Reply(value) => send(json!({ "type": "reply", "id": id, "result": value }), Vec::new()),
            Action::ReplyError(value) => {
                send(json!({ "type": "reply", "id": id, "error": value }), Vec::new());
            }
            Action::WaitMs(ms) => thread::sleep(Duration::from_millis(*ms)),
            Action::Cut => game.link().close(),
            Action::Die => self.die(),
            Action::Stop => {}
        }
    }

    /// Keeps one step of a recording like the real core: on the disk first, then the acknowledgement.
    fn keep(&self, game: &Game, message: ToCore, body: Vec<u8>) -> Result<Option<ToGame>, LinkError> {
        let ToCore::Recording { recording_id, seq, event } = message else { return Ok(None) };
        let mut state = self.state();
        let known = self.recording_file(recording_id).exists();
        if known && !state.files.contains_key(&recording_id) && state.inbox.next(recording_id).is_none() {
            // It ended before this program was started.
            return Ok(matches!(event, RecordingEvent::Started { .. }).then(|| self.ended(recording_id)));
        }
        let (event, body) = match state.inbox.arrived(game.id(), recording_id, seq, event, body) {
            Arrival::New(event, body) => (event, body),
            Arrival::Piece | Arrival::Duplicate => return Ok(None),
            Arrival::Gap(ack) => return Ok(Some(ack.into())),
            Arrival::GiveUp => {
                drop(state);
                self.recover(&[recording_id], Some(game));
                return Ok(None);
            }
            Arrival::Unknown => return Ok(Some(self.ended(recording_id))),
        };
        if let RecordingEvent::Started { .. } = event {
            let path = self.recording_file(recording_id);
            state.files.insert(recording_id, File::create_new(path)?);
        }
        let last = event.is_last();
        let step = ToCore::Recording { recording_id, seq, event };
        if let Some(file) = state.files.get_mut(&recording_id) {
            write_step(file, &step, &body)?;
        }
        if last {
            state.files.remove(&recording_id);
            return Ok(state.inbox.closed(recording_id).map(ToGame::from));
        }
        if (seq + 1).is_multiple_of(self.script.ack_every.unwrap_or(1).max(1)) {
            return Ok(state.inbox.saved(recording_id, seq + 1).map(ToGame::from));
        }
        Ok(None)
    }

    fn ended(&self, id: RecordingId) -> ToGame {
        let state = match last_event(&self.recording_file(id)) {
            Some(event) if event.is_last() => event.new_state().unwrap_or(RecordingState::Recovered),
            _ => RecordingState::Recovered,
        };
        Inbox::ended(id, state)
    }
}

impl Handler for StandIn {
    fn busy(&self) -> bool {
        self.script.busy
    }

    fn give_way(&self) {
        self.note("gave_way", None, Value::Null, &[]);
        exit(0);
    }

    fn connected(&self, game: &Arc<Game>) {
        self.state().games.push(Arc::clone(game));
        let hello = serde_json::to_value(game.hello()).unwrap_or_default();
        self.note("connected", Some(game), hello.clone(), &[]);
        self.run_rules(game, "connected", &hello);
    }

    fn message(&self, game: &Arc<Game>, message: ToCore, body: Vec<u8>) {
        let head = serde_json::to_value(&message).unwrap_or_default();
        self.note("message", Some(game), head.clone(), &body);
        let answer = match &message {
            ToCore::Recording { .. } => self.keep(game, message.clone(), body).unwrap_or_else(|error| {
                self.note("failed", Some(game), json!(error.to_string()), &[]);
                None
            }),
            ToCore::RecordingContinue { recording_id } => {
                let how = self.state().inbox.continues(game.id(), *recording_id);
                Some(match how {
                    Continue::From(ack) => ack.into(),
                    Continue::Unknown if !self.recording_file(*recording_id).exists() => {
                        Inbox::from_the_start(*recording_id).into()
                    }
                    Continue::Ended | Continue::Unknown => self.ended(*recording_id),
                })
            }
            ToCore::Goodbye { .. } => {
                let left = self.state().inbox.left(game.id());
                self.recover(&left, None);
                None
            }
            _ => None,
        };
        if let Some(answer) = answer {
            let _ = game.send(&answer, Vec::new());
        }
        let answered = self.run_rules(game, message.kind(), &head);
        if answered {
            return;
        }
        // Nobody should wait forever for something the script does not mention.
        let error = match &message {
            ToCore::ToolCall { tool, .. } if teseract_core::tool(tool).is_some() => None,
            ToCore::ToolCall { tool, .. } => {
                Some(Error::NotFound { what: teseract_core::Item::Tool, id: tool.clone() })
            }
            ToCore::ReplayOpen { recording_id, .. } => {
                Some(Error::NotFound { what: teseract_core::Item::Recording, id: recording_id.to_string() })
            }
            ToCore::ThumbnailsGet { .. } => {
                self.act(game, &Action::Reply(json!({ "count": 0 })), head.get("id"));
                return;
            }
            _ => return,
        };
        let action = match error {
            None => Action::Reply(json!({})),
            Some(error) => Action::ReplyError(json!(error.body(Language::Ko))),
        };
        self.act(game, &action, head.get("id"));
    }

    fn bad_message(&self, game: &Arc<Game>, bad: &BadMessage) {
        let head = json!({ "type": bad.kind, "recording_id": bad.recording_id, "problem": bad.problem });
        self.note("bad_message", Some(game), head, &[]);
        let ended = self.state().inbox.bad_message(game.id(), bad);
        self.recover(&ended, Some(game));
    }

    fn gone(&self, game: &Arc<Game>) {
        self.note("gone", Some(game), Value::Null, &[]);
        let mut state = self.state();
        state.games.retain(|other| !Arc::ptr_eq(other, game));
        state.inbox.link_lost(game.id(), Instant::now());
    }
}

/// Complete steps can be larger than one message.
const STEP_LIMITS: Limits = Limits { head: MAX_HEAD, body: MAX_STEP as u32 };

/// The same form as on the wire.
fn write_step(file: &mut File, step: &ToCore, body: &[u8]) -> Result<(), LinkError> {
    let head = serde_json::to_vec(step).map_err(|error| LinkError::BadMessage(error.to_string()))?;
    file.write_all(&(head.len() as u32).to_le_bytes())?;
    file.write_all(&(body.len() as u32).to_le_bytes())?;
    file.write_all(&head)?;
    Ok(file.write_all(body)?)
}

/// The number of the next step, how many bytes the complete ones take, and whether the recording ended.
fn read_steps(path: &Path) -> Result<(u64, u64, bool), LinkError> {
    let mut from = BufReader::new(File::open(path)?);
    let (mut next, mut bytes) = (0, 0);
    while let Ok(Some((head, body))) = read_frame(&mut from, STEP_LIMITS) {
        if let Ok(ToCore::Recording { seq, .. }) = serde_json::from_slice(&head) {
            next = seq + 1;
        }
        bytes += 8 + head.len() as u64 + body.len() as u64;
    }
    let ended =
        last_event(path).is_some_and(|event| event.is_last()) || path.with_extension("recovered").exists();
    Ok((next, bytes, ended))
}

fn last_event(path: &Path) -> Option<RecordingEvent> {
    let mut from = BufReader::new(File::open(path).ok()?);
    let mut last = None;
    while let Ok(Some((head, _))) = read_frame(&mut from, STEP_LIMITS) {
        last = Some(head);
    }
    match serde_json::from_slice(&last?).ok()? {
        ToCore::Recording { event, .. } => Some(event),
        _ => None,
    }
}

fn write_line(to: &Mutex<File>, what: &str, game: Option<&Game>, head: &Value, body: &[u8]) {
    let line = json!({
        "at": Timestamp::now(), "what": what, "client_id": game.map(Game::id), "role": game.map(Game::role),
        "head": head, "body_bytes": body.len(),
        "body": if body.len() <= 65536 { Value::String(to_hex(body)) } else { Value::Null },
    });
    // In one go, so that a kill rarely leaves half a line.
    let _ = to.lock().unwrap_or_else(PoisonError::into_inner).write_all(format!("{line}\n").as_bytes());
}

fn to_hex(bytes: &[u8]) -> String {
    use std::fmt::Write as _;
    bytes.iter().fold(String::with_capacity(bytes.len() * 2), |mut text, byte| {
        let _ = write!(text, "{byte:02x}");
        text
    })
}

fn from_hex(text: &str) -> Option<Vec<u8>> {
    let digits: Option<Vec<u8>> =
        text.chars().map(|digit| digit.to_digit(16).and_then(|digit| u8::try_from(digit).ok())).collect();
    Some(digits?.as_chunks().0.iter().map(|[high, low]| high << 4 | low).collect())
}
