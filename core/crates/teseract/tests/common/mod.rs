//! A Teseract folder of its own for each test, with the real program, a pretend game of the user and pretend hidden
//! games, and one way to call a tool through each door.
#![allow(dead_code, clippy::unwrap_used, clippy::expect_used, clippy::panic)]

#[path = "../../pretend/game.rs"]
pub mod game;

use std::fs;
use std::io::{BufRead, BufReader, Read, Write};
use std::net::TcpStream;
use std::path::{Path, PathBuf};
use std::process::{Child, ChildStdin, Command, Output, Stdio};
use std::sync::mpsc::{self, Receiver};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

use game::{Manners, PretendGame};
use serde_json::{Value, json};
use teseract_core::{ClientId, ClientRole};
use teseract_link::{LaunchProfile, LinkPlace, Place, ToCore};

pub const TESERACT: &str = env!("CARGO_BIN_EXE_teseract");
const MINECRAFT: &str = env!("CARGO_BIN_EXE_teseract-pretend-minecraft");
const FFMPEG: &str = env!("CARGO_BIN_EXE_teseract-core-pretend-ffmpeg");
pub const LONG: Duration = Duration::from_secs(40);
pub const MODERN: &str = "2026-07-28";

pub fn wait_for<T>(what: &str, mut ready: impl FnMut() -> Option<T>) -> T {
    let until = Instant::now() + LONG;
    loop {
        if let Some(value) = ready() {
            return value;
        }
        assert!(Instant::now() < until, "waited too long for {what}");
        thread::sleep(Duration::from_millis(5));
    }
}

/// A folder for one test. Its core ends with it.
pub struct Space {
    dir: tempfile::TempDir,
    pub data: PathBuf,
}

impl Space {
    pub fn new() -> Self {
        Self::with("")
    }

    /// `more` goes into the `[advanced]` part of the settings.
    pub fn with(more: &str) -> Self {
        let dir = tempfile::Builder::new().prefix("tsr ").tempdir().unwrap();
        // Letters outside of English and a space, as in the names of real people.
        let data = dir.path().join("데이터 1");
        fs::create_dir_all(&data).unwrap();
        let tools = dir.path().join("tools");
        fs::create_dir_all(&tools).unwrap();
        let ffmpeg = tools.join(format!("ffmpeg{}", std::env::consts::EXE_SUFFIX));
        fs::copy(FFMPEG, &ffmpeg).unwrap();
        let settings = format!(
            "language = \"en\"\nworker_memory_gb = 0.05\nffmpeg_path = '{}'\n\n[advanced]\nhttp_port = 0\n{more}\n",
            ffmpeg.display()
        );
        fs::write(data.join("settings.toml"), settings).unwrap();
        Self { dir, data }
    }

    pub fn path(&self) -> &Path {
        self.dir.path()
    }

    /// What the hidden games of this space do.
    pub fn manners(&self, manners: Value) {
        let config = self.path().join("minecraft/config");
        fs::create_dir_all(&config).unwrap();
        fs::write(config.join("pretend.json"), manners.to_string()).unwrap();
    }

    pub fn command(&self) -> Command {
        let mut command = Command::new(TESERACT);
        command.env("TESERACT_DATA", &self.data);
        command
    }

    /// Starts the core the way the mod does, and waits until it answers.
    pub fn start(&self) {
        let code = self.command().args(["core", "--data"]).arg(&self.data).status().unwrap();
        assert!(code.success(), "{code}, {}", self.log());
    }

    pub fn log(&self) -> String {
        fs::read_to_string(self.data.join("logs/core.log")).unwrap_or_default()
    }

    pub fn endpoint(&self) -> Option<Value> {
        serde_json::from_slice(&fs::read(self.data.join("endpoint.json")).ok()?).ok()
    }

    /// The process of the core.
    pub fn pid(&self) -> u32 {
        self.endpoint().expect("a core")["pid"].as_u64().unwrap() as u32
    }

    pub fn port(&self) -> u16 {
        self.endpoint().expect("a core")["port"].as_u64().unwrap() as u16
    }

    pub fn key(&self) -> String {
        fs::read_to_string(self.data.join("key")).unwrap().trim().to_owned()
    }

    /// Whether a core has this folder.
    pub fn is_running(&self) -> bool {
        LinkPlace::new(&self.data).connect().is_ok()
    }

    pub fn wait_until_gone(&self) {
        wait_for("the end of the core", || (!self.is_running()).then_some(()));
    }

    /// Ends the core at once, as a crash does.
    pub fn kill(&self) {
        kill(self.pid());
        self.wait_until_gone();
    }

    /// The user's game, which also says how it was started.
    pub fn game(&self) -> Arc<PretendGame> {
        let game = PretendGame::connect(&self.data, ClientRole::Main, ClientId::random(), Manners::default());
        let game = game.unwrap();
        self.introduce(&game);
        game
    }

    /// How the user's game was started.
    pub fn profile(&self) -> LaunchProfile {
        let folder = self.path().join("minecraft");
        fs::create_dir_all(&folder).unwrap();
        LaunchProfile {
            java: MINECRAFT.into(),
            class_path: vec![MINECRAFT.into()],
            main_class: "pretend.Main".to_owned(),
            game_args: vec!["--version".to_owned(), "26.4.1".to_owned()],
            game_dir: folder,
            started_at: 1,
            ..LaunchProfile::default()
        }
    }

    pub fn introduce(&self, game: &PretendGame) {
        game.send(&ToCore::LaunchProfile { profile: self.profile() }, Vec::new());
        game.state(Place::World, None, None);
        // Everything said before a tool call is handled before it.
        game.tool("settings_get", Value::Null).unwrap();
    }

    /// Uses a tool over the API, as `name`. Gives the status too.
    pub fn api_as(&self, name: &str, tool: &str, args: Value) -> (u16, Value) {
        let (status, _, body) = self.post(&format!("/v1/tools/{tool}"), &[("X-Teseract-As", name)], &args);
        (status, body)
    }

    /// The same, for calls that must work.
    pub fn ok(&self, name: &str, tool: &str, args: Value) -> Value {
        let (status, body) = self.api_as(name, tool, args.clone());
        assert_eq!(status, 200, "{tool} {args}: {body}\n{}", self.log());
        body
    }

    /// For calls that must fail. Gives the code.
    pub fn fails(&self, name: &str, tool: &str, args: Value) -> String {
        let (status, body) = self.api_as(name, tool, args.clone());
        assert_ne!(status, 200, "{tool} {args}: {body}");
        for part in ["message", "hint"] {
            assert!(body[part].as_str().is_some_and(|text| !text.is_empty()), "{body}");
        }
        body["error"].as_str().unwrap().to_owned()
    }

    /// Sends JSON with the key. Gives the status, the head and the body of the answer.
    pub fn post(&self, path: &str, headers: &[(&str, &str)], body: &Value) -> (u16, String, Value) {
        let (key, port) = (self.key(), self.port());
        let mut head = format!("POST {path} HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\nX-Teseract-Key: {key}\r\n");
        for (name, value) in headers {
            head += &format!("{name}: {value}\r\n");
        }
        let body = body.to_string();
        head += &format!("Content-Length: {}\r\n\r\n{body}", body.len());
        let answer = raw(port, head.as_bytes());
        let (head, body) = answer.split_once("\r\n\r\n").unwrap_or((&answer, ""));
        (status_in(head), head.to_owned(), serde_json::from_str(body).unwrap_or_default())
    }

    /// Runs the command line.
    pub fn cli(&self, words: &[&str]) -> Output {
        self.command().args(words).stdin(Stdio::null()).output().unwrap()
    }

    /// Records this many seconds in the user's game and returns the recording.
    pub fn record(&self, game: &PretendGame, name: &str, seconds: u64) -> String {
        let started = self.ok("recorder", "recording_start", json!({ "name": name }));
        game.play_seconds(seconds);
        let stopped = self.ok("recorder", "recording_stop", json!({}));
        assert_eq!(stopped["state"], "finished");
        started["recording_id"].as_str().unwrap().to_owned()
    }

    /// A scene with a camera that moves for `seconds`, made by `name`, who keeps the turn.
    pub fn scene(&self, name: &str, recording: &str, seconds: f64) -> String {
        let scene = self.ok(name, "scene_create", json!({ "recording_id": recording }));
        let scene = scene["id"].as_str().unwrap().to_owned();
        self.ok(name, "turn_take", json!({ "scene_id": scene }));
        let settings = json!({ "width": 64, "height": 36, "fps": 30 });
        self.ok(name, "scene_set_export_settings", json!({ "scene_id": scene, "settings": settings }));
        let track = self.ok(name, "track_add", json!({ "scene_id": scene, "kind": "camera" }));
        let at = |t: f64| {
            let value = json!({ "pos": [t, 66.0, 0.0], "yaw": 0.0, "pitch": 10.0 });
            json!({ "track_id": track["track_id"], "t": t, "value": value })
        };
        let keyframes = json!({ "scene_id": scene, "keyframes": [at(0.0), at(seconds)] });
        self.ok(name, "keyframes_set_bulk", keyframes);
        scene
    }

    /// Asks for a video and gives its job.
    pub fn export(&self, name: &str, scene: &str) -> String {
        let answer = self.ok(name, "export_start", json!({ "scene_ids": [scene] }));
        answer["items"][0]["job_id"].as_str().unwrap_or_else(|| panic!("{answer}")).to_owned()
    }

    pub fn job(&self, id: &str) -> Value {
        self.ok("watcher", "export_status", json!({ "job_id": id }))
    }

    pub fn wait_job(&self, id: &str, state: &str) -> Value {
        wait_for(&format!("the video to be {state}"), || {
            let job = self.job(id);
            assert!(job["state"] != "failed" || state == "failed", "{job}\n{}", self.log());
            (job["state"] == state).then_some(job)
        })
    }

    /// A copy of a folder whose core is gone.
    pub fn copy(&self) -> Self {
        let copy = Self::new();
        copy_folder(&self.data, &copy.data);
        // The settings name a file of the other space.
        let text = fs::read_to_string(self.data.join("settings.toml")).unwrap();
        let ours = text.replace(&*self.path().to_string_lossy(), &copy.path().to_string_lossy());
        fs::write(copy.data.join("settings.toml"), ours).unwrap();
        copy
    }
}

impl Drop for Space {
    fn drop(&mut self) {
        // Such as a lock that was taken in the wrong order: that could hang one day, also if this test went well.
        let log = self.log();
        let broke = log.lines().find(|line| line.contains("a thread panicked")).map(str::to_owned);
        self.end();
        assert!(broke.is_none() || thread::panicking(), "{}", broke.unwrap_or_default());
    }
}

impl Space {
    fn end(&self) {
        if thread::panicking() {
            use std::io::stderr;
            let _ = writeln!(stderr(), "--- the log of the core\n{}", self.log());
        }
        if self.is_running()
            && let Some(endpoint) = self.endpoint()
            && let Some(pid) = endpoint["pid"].as_u64()
        {
            // It may just have ended by itself.
            try_to_kill(pid as u32);
            let until = Instant::now() + Duration::from_secs(10);
            while self.is_running() && Instant::now() < until {
                thread::sleep(Duration::from_millis(5));
            }
        }
    }
}

pub fn copy_folder(from: &Path, to: &Path) {
    fs::create_dir_all(to).unwrap();
    for entry in fs::read_dir(from).unwrap().map(Result::unwrap) {
        let target = to.join(entry.file_name());
        // A socket is no file.
        if entry.file_name() == "link" {
            continue;
        }
        if entry.path().is_dir() {
            copy_folder(&entry.path(), &target);
        } else {
            fs::copy(entry.path(), target).unwrap();
        }
    }
}

/// Ends exactly this process, at once.
pub fn kill(pid: u32) {
    assert!(try_to_kill(pid));
}

/// The same if it is still there.
pub fn try_to_kill(pid: u32) -> bool {
    let pid = pid.to_string();
    let done = if cfg!(windows) {
        Command::new("taskkill").args(["/F", "/PID", &pid]).output()
    } else {
        Command::new("kill").args(["-KILL", &pid]).output()
    };
    done.unwrap().status.success()
}

/// Sends bytes and reads until the other side closes.
pub fn raw(port: u16, bytes: &[u8]) -> String {
    let mut stream = TcpStream::connect(("127.0.0.1", port)).unwrap();
    stream.set_read_timeout(Some(LONG)).unwrap();
    // The other side may refuse before it has read everything.
    let _ = stream.write_all(bytes);
    let mut answer = Vec::new();
    let _ = stream.read_to_end(&mut answer);
    String::from_utf8_lossy(&answer).into_owned()
}

pub fn status_in(head: &str) -> u16 {
    head.split(' ').nth(1).and_then(|status| status.parse().ok()).unwrap_or(0)
}

/// An AI program with a `teseract mcp`.
pub struct Mcp {
    child: Child,
    to: Option<ChildStdin>,
    answers: Receiver<Value>,
    early: Mutex<Vec<Value>>,
    next: Mutex<u64>,
    /// What it calls itself in every request. `None` for a client of the earlier generation.
    modern: Option<String>,
}

impl Mcp {
    fn start(space: &Space, modern: Option<String>) -> Self {
        let mut child = space
            .command()
            .arg("mcp")
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::null())
            .spawn()
            .unwrap();
        let from = BufReader::new(child.stdout.take().unwrap());
        let (tell, answers) = mpsc::channel();
        thread::spawn(move || {
            for line in from.lines().map_while(Result::ok) {
                // Anything else on this stream would break a real client.
                if tell.send(serde_json::from_str(&line).expect("one JSON message in each line")).is_err() {
                    return;
                }
            }
        });
        let to = child.stdin.take();
        Self { child, to, answers, early: Mutex::default(), next: Mutex::new(1), modern }
    }

    /// A client of the present generation.
    pub fn modern(space: &Space, name: &str) -> Self {
        Self::start(space, Some(name.to_owned()))
    }

    /// A client that says `initialize`.
    pub fn legacy(space: &Space, name: &str) -> Self {
        let mut mcp = Self::start(space, None);
        let hello = json!({
            "protocolVersion": "2025-11-25", "capabilities": {},
            "clientInfo": { "name": name, "version": "1" },
        });
        let answer = mcp.ask("initialize", hello);
        assert_eq!(answer["result"]["protocolVersion"], "2025-11-25", "{answer}");
        mcp.say(&json!({ "jsonrpc": "2.0", "method": "notifications/initialized" }));
        mcp
    }

    pub fn say(&mut self, message: &Value) {
        writeln!(self.to.as_mut().unwrap(), "{message}").unwrap();
    }

    /// Sends a request and gives its number.
    pub fn send(&mut self, method: &str, mut params: Value) -> u64 {
        let id = {
            let mut next = self.next.lock().unwrap();
            *next += 1;
            *next
        };
        if let Some(name) = &self.modern {
            params["_meta"] = meta(name);
        }
        self.say(&json!({ "jsonrpc": "2.0", "id": id, "method": method, "params": params }));
        id
    }

    /// Waits for the answer to this request.
    pub fn answer(&self, id: u64) -> Value {
        self.answer_within(id, LONG).unwrap_or_else(|| panic!("no answer to {id}"))
    }

    pub fn answer_within(&self, id: u64, time: Duration) -> Option<Value> {
        let until = Instant::now() + time;
        let mut early = self.early.lock().unwrap();
        loop {
            if let Some(at) = early.iter().position(|answer| answer["id"] == id) {
                return Some(early.remove(at));
            }
            early.push(self.answers.recv_timeout(until.saturating_duration_since(Instant::now())).ok()?);
        }
    }

    pub fn ask(&mut self, method: &str, params: Value) -> Value {
        let id = self.send(method, params);
        self.answer(id)
    }

    /// The whole result of a tool.
    pub fn result(&mut self, tool: &str, args: Value) -> Value {
        let answer = self.ask("tools/call", json!({ "name": tool, "arguments": args }));
        assert!(answer["result"].is_object(), "{answer}");
        answer["result"].clone()
    }

    /// The answer of a tool, or its error.
    pub fn tool(&mut self, tool: &str, args: Value) -> Result<Value, Value> {
        let result = self.result(tool, args);
        let value = result["structuredContent"].clone();
        let text = result["content"][0]["text"].as_str().unwrap();
        assert_eq!(serde_json::from_str::<Value>(text).unwrap(), value, "both say the same");
        if result["isError"] == true { Err(value) } else { Ok(value) }
    }

    /// Closes its side and waits for the end of the program.
    pub fn close(mut self) {
        drop(self.to.take());
        assert!(self.child.wait().unwrap().success());
    }

    /// Ends the program at once.
    pub fn kill(mut self) {
        self.child.kill().unwrap();
        self.child.wait().unwrap();
    }

    pub fn pid(&self) -> u32 {
        self.child.id()
    }
}

impl Drop for Mcp {
    fn drop(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
    }
}

/// What every request of the present generation says about itself.
pub fn meta(name: &str) -> Value {
    json!({
        "io.modelcontextprotocol/protocolVersion": MODERN,
        "io.modelcontextprotocol/clientInfo": { "name": name, "version": "1" },
        "io.modelcontextprotocol/clientCapabilities": {},
    })
}
