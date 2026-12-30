//! A small core that connects the link with the background games, and the "user" whose game it learned from.
#![allow(dead_code, clippy::unwrap_used, clippy::expect_used, clippy::panic)]

use std::collections::BTreeMap;
use std::fs::{self, File};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Condvar, Mutex};
use std::thread;
use std::time::{Duration, Instant, SystemTime};

use serde_json::{Value, json};
use teseract_core::{Actor, AiName, ClientId, ClientRole, Error, RecordingId};
use teseract_link::*;
use teseract_store::{DataFolder, Store};
use teseract_workers::*;

pub const GAME: &str = env!("CARGO_BIN_EXE_teseract-pretend-game");
pub const LONG: Duration = Duration::from_secs(30);
/// Values of a made-up login. None of them may turn up anywhere.
pub const NAME: &str = "Zzyzx_Player";
pub const PLAYER: &str = "5f1c9a3e7b2d4c6890ab12cd34ef5678";
pub const TOKEN: &str = "eyJraWQiOiJtYWRlLXVwIn0.eyJ4dWlkIjoiMjUzNTQwMCJ9.c2lnbmF0dXJlLW1hZGUtdXA";
pub const XUID: &str = "2535400987654321";
pub const CLIENT: &str = "TW96YW1iaXF1ZUNsaWVudA==";

pub fn secrets() -> [&'static str; 6] {
    [NAME, PLAYER, TOKEN, XUID, CLIENT, "5f1c9a3e-7b2d-4c68-90ab-12cd34ef5678"]
}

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

/// A folder of the test with a game of the user in it.
pub struct User {
    pub space: tempfile::TempDir,
    /// The game folder.
    pub game: PathBuf,
    /// Where pretend games say what they saw.
    pub out: PathBuf,
}

pub fn write(path: &Path, text: &str) {
    fs::create_dir_all(path.parent().unwrap()).unwrap();
    fs::write(path, text).unwrap();
}

impl User {
    pub fn new(wishes: Value) -> Self {
        let space = tempfile::Builder::new().prefix("세계 test ").tempdir().unwrap();
        let game = space.path().join("하늘 김/.minecraft");
        let out = space.path().join("out");
        fs::create_dir_all(&out).unwrap();
        for (name, text) in [
            ("mods/teseract.jar", "the mod"),
            ("mods/sodium.jar", "another mod"),
            ("mods/notes.txt", "not a mod"),
            ("config/iris.properties", "shaderPack=팩.zip\nenableShaders=true\n"),
            ("config/deep/settings.json", "{\"a\":1}"),
            ("config/accounts.json", TOKEN),
            ("shaderpacks/팩.zip", "shader"),
            ("shaderpacks/팩.zip.txt", "QUALITY=high"),
            ("shaderpacks/going.old", "a mod deletes it"),
            ("resourcepacks/pack/pack.mcmeta", "{}"),
            ("saves/World/level.dat", "never copied"),
            ("launcher_accounts.json", TOKEN),
            ("libraries/a b.jar", "library"),
            ("libraries/c.jar", "library"),
            ("assets/indexes/31.json", &index(&["one", "two"])),
            (
                "options.txt",
                "version:4903\nfullscreen:true\nrenderDistance:12\nlastServer:play.example.org\n",
            ),
        ] {
            write(&game.join(name), text);
        }
        for name in ["one", "two"] {
            write(&game.join("assets").join(object(name)), name);
        }
        let mut wishes = wishes;
        wishes["out"] = out.to_str().unwrap().into();
        write(&game.join("config/pretend.json"), &wishes.to_string());
        Self { space, game, out }
    }

    pub fn data(&self) -> PathBuf {
        self.space.path().join("Teseract 데이터")
    }

    pub fn told(&self) -> LaunchProfile {
        let inside = |name: &str| self.game.join(name).to_str().unwrap().to_owned();
        LaunchProfile {
            java: GAME.into(),
            jvm_args: vec![
                "-Xmx8G".to_owned(),
                format!("-Djna.tmpdir={}", inside("bin/natives")),
                format!("-Dsome.log={}", inside("logs")),
            ],
            class_path: vec![self.game.join("libraries/a b.jar"), self.game.join("libraries/c.jar")],
            main_class: "net.fabricmc.loader.impl.launch.knot.KnotClient".to_owned(),
            game_args: ["--version", "fabric-26.4.1", "--assetsDir", &inside("assets"), "--assetIndex", "31"]
                .map(str::to_owned)
                .into(),
            game_dir: self.game.clone(),
            started_at: 0,
            login_args_removed: 0,
        }
    }

    /// What the pretend games reported, in the order of their starts.
    pub fn reports(&self) -> Vec<Value> {
        (0..)
            .map_while(|n| fs::read(self.out.join(format!("report-{n}.json"))).ok())
            .map(|text| serde_json::from_slice(&text).unwrap())
            .collect()
    }

    /// How many pretend games were started, also those that ended before they could report.
    pub fn starts(&self) -> usize {
        (0..).take_while(|n| self.out.join(format!("start-{n}")).exists()).count()
    }

    /// How many pretend games came to their own end.
    pub fn closed(&self) -> usize {
        let names = fs::read_dir(&self.out).unwrap().map(|entry| entry.unwrap().file_name());
        names.filter(|name| name.to_str().unwrap().starts_with("closed-")).count()
    }

    /// Pretend games, and programs they started, that still run.
    pub fn running(&self) -> usize {
        fs::read_dir(&self.out)
            .unwrap()
            .map(|entry| entry.unwrap().path())
            .filter(|path| path.file_name().unwrap().to_str().unwrap().starts_with("alive-"))
            .filter(|path| File::open(path).unwrap().try_lock().is_err())
            .count()
    }
}

fn hash(name: &str) -> String {
    let sum: u64 = name.bytes().map(u64::from).sum();
    format!("{sum:040x}")
}

pub fn object(name: &str) -> String {
    let hash = hash(name);
    format!("objects/{}/{hash}", &hash[..2])
}

fn index(names: &[&str]) -> String {
    let objects: BTreeMap<_, _> =
        names.iter().map(|name| (*name, json!({"hash": hash(name), "size": name.len()}))).collect();
    json!({"objects": objects}).to_string()
}

/// Every file below a folder with its contents and the time it was changed.
pub fn everything(folder: &Path) -> BTreeMap<PathBuf, (Vec<u8>, SystemTime)> {
    let mut found = BTreeMap::new();
    for entry in fs::read_dir(folder).unwrap() {
        let path = entry.unwrap().path();
        let changed = fs::metadata(&path).unwrap().modified().unwrap();
        if path.is_dir() {
            found.insert(path.clone(), (Vec::new(), changed));
            found.extend(everything(&path));
        } else {
            found.insert(path.clone(), (fs::read(&path).unwrap(), changed));
        }
    }
    found
}

/// Free memory as the test wants it, in bytes.
#[derive(Clone)]
pub struct Free(pub Arc<AtomicU64>);

impl Memory for Free {
    fn measure(&self) -> Option<Measured> {
        Some(Measured { free: self.0.load(Ordering::SeqCst), all: 1 << 50 })
    }
}

pub fn gb(number: f64) -> u64 {
    (number * f64::from(1 << 30)) as u64
}

pub fn limits() -> WorkerLimits {
    WorkerLimits {
        idle: Duration::from_secs(20),
        start_silence: Duration::from_secs(10),
        close: Duration::from_secs(1),
        ..WorkerLimits::default()
    }
}

pub type Said = (ClientId, ToCore);

/// What the core program will do: pass on what the link hears.
pub struct Glue {
    pub workers: Workers,
    pub said: Mutex<Vec<Said>>,
    pub games: Mutex<BTreeMap<ClientId, Arc<Game>>>,
    pub news: Condvar,
}

impl Handler for Glue {
    fn busy(&self) -> bool {
        self.workers.is_working()
    }

    fn give_way(&self) {}

    fn welcomes(&self, hello: &Hello) -> bool {
        self.workers.welcomes(hello)
    }

    fn connected(&self, game: &Arc<Game>) {
        if game.role() == ClientRole::Worker
            && !self.workers.connected(game.hello(), Arc::clone(game) as Arc<dyn Channel>)
        {
            game.link().close();
            return;
        }
        self.games.lock().unwrap().insert(game.id(), Arc::clone(game));
    }

    fn message(&self, game: &Arc<Game>, message: ToCore, _: Vec<u8>) {
        match game.role() {
            ClientRole::Worker => self.workers.heard(game.id(), &message),
            ClientRole::Main => {
                if let ToCore::LaunchProfile { profile } = &message {
                    self.workers.remember(game.hello(), profile.clone()).unwrap();
                }
            }
        }
        self.said.lock().unwrap().push((game.id(), message));
        self.news.notify_all();
    }

    fn bad_message(&self, _: &Arc<Game>, _: &BadMessage) {}

    fn gone(&self, game: &Arc<Game>) {
        self.games.lock().unwrap().remove(&game.id());
        if game.role() == ClientRole::Worker {
            self.workers.gone(game.id());
        }
    }
}

pub struct Core {
    pub glue: Arc<Glue>,
    pub workers: Workers,
    pub memory: Free,
    pub store: Store,
    pub server: Option<Server>,
}

impl Core {
    pub fn start(data: &Path, limits: WorkerLimits) -> Self {
        // A program that another test starts in this moment may still have the lock of the last core.
        let lock = wait_for("the folder", || DataFolder::at(data).lock().unwrap());
        let store = Store::open(lock).unwrap();
        let memory = Free(Arc::new(AtomicU64::new(gb(100.0))));
        let workers = Workers::with_limits(store.folder(), limits, memory.clone(), store.clone()).unwrap();
        let glue = Arc::new(Glue {
            workers: workers.clone(),
            said: Mutex::default(),
            games: Mutex::default(),
            news: Condvar::new(),
        });
        let claim = LinkPlace::new(data).claim().unwrap();
        let handler = Arc::clone(&glue) as Arc<dyn Handler>;
        let server = Server::start(claim, ServerOptions::new("0.1.0"), handler).unwrap();
        Self { glue, workers, memory, store, server: Some(server) }
    }

    /// A core that heard from the game of the user.
    pub fn with(user: &User, limits: WorkerLimits) -> Self {
        let core = Self::start(&user.data(), limits);
        core.workers.remember(&hello(ClientRole::Main, "26.4.1"), user.told()).unwrap();
        core
    }

    pub fn game(&self, id: ClientId) -> Arc<Game> {
        Arc::clone(&self.glue.games.lock().unwrap()[&id])
    }

    pub fn stop(mut self) {
        self.workers.stop();
        if let Some(server) = self.server.take() {
            server.stop(GoodbyeReason::Closing);
        }
    }

    /// Draws one picture like the core program will.
    pub fn preview(&self, who: &str, recording: RecordingId) -> Result<ClientId, Error> {
        let holder: Arc<dyn Holder> = Arc::new(());
        self.workers.with_game(&ask(Work::Preview, who, recording), &holder, |lease| {
            self.draw(lease, recording, 1).map(|()| lease.game())
        })
    }

    /// Opens the recording if needed and has pictures drawn.
    pub fn draw(&self, lease: &Lease, recording: RecordingId, count: u32) -> Result<(), Error> {
        let broken = |error: LinkError| Error::internal(error);
        // The link may have ended this very moment.
        let game = self.glue.games.lock().unwrap().get(&lease.game()).cloned();
        let game = game.ok_or_else(|| Error::internal("gone"))?;
        // A game that hangs never answers, but it is ended, and that ends the link.
        let answer = |pending: Pending| match pending.wait(LONG) {
            Ok((Outcome::Result(_), _)) => Ok(()),
            other => Err(Error::internal(format!("{other:?}"))),
        };
        if lease.open_recording() != Some(recording) {
            let by = Actor::Ai(AiName::new("test").unwrap());
            let open =
                game.request(|id| ToGame::OpenRecording { id, recording_id: recording, by }, Vec::new());
            answer(open.map_err(broken)?)?;
        }
        let order = game.request(
            |id| ToGame::PreviewRequest {
                id,
                recording_id: recording,
                count,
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
        answer(order.map_err(broken)?)
    }
}

pub fn ask(work: Work, who: &str, recording: RecordingId) -> Ask {
    Ask {
        work,
        who: AiName::new(who).unwrap(),
        mc_version: "26.4.1".to_owned(),
        recording,
        graphics: None,
        land: 0,
    }
}

pub fn hello(role: ClientRole, version: &str) -> Hello {
    Hello {
        protocol_min: 1,
        protocol_max: 1,
        mc_version: version.to_owned(),
        adapter: "fabric-26.4".to_owned(),
        adapter_version: "0.1.0".to_owned(),
        core_version: "0.1.0".to_owned(),
        role,
        client_id: ClientId::random(),
    }
}
