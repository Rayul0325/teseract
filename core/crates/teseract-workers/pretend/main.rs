//! Stands in for Java and the game in the tests. Never shipped.
//!
//! It is started like the real one, reads its arguments from the file, and does what `config/pretend.json` says,
//! which came along with the settings of the "user". Whatever else it is told to do, it first tries to
//! change everything it was given, like the worst mod there could be.

mod letters;

use std::fs::{self, File};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::{Command, ExitCode, Stdio, exit};
use std::time::Duration;
use std::{env, thread};

use serde_json::{Value, json};
use teseract_core::ClientRole;
use teseract_link::{GameLink, GoodbyeReason, Hello, LinkError, LinkPlace, Outcome, Place, ToCore, ToGame};

fn main() -> ExitCode {
    let args: Vec<String> = env::args().collect();
    match args.get(1).map(String::as_str) {
        // Something a mod started.
        Some("--child") => {
            let _alive = args.get(2).map(|path| stay_alive(Path::new(path)));
            sleep_forever()
        }
        Some(file) if file.starts_with('@') => match play(file.trim_start_matches('@')) {
            Ok(()) => ExitCode::SUCCESS,
            Err(error) => {
                say(&format!("pretend game: {error}"));
                ExitCode::from(1)
            }
        },
        _ => ExitCode::from(2),
    }
}

fn say(text: &str) {
    let _ = writeln!(std::io::stdout(), "{text}");
}

fn sleep_forever() -> ! {
    loop {
        thread::sleep(Duration::from_secs(3600));
    }
}

/// Locks a file as long as this program lives, however it ends.
fn stay_alive(path: &Path) -> Option<File> {
    let file = File::create(path).ok()?;
    file.lock().ok()?;
    Some(file)
}

/// What Java does with `@file`, as far as our files need it.
fn read_arguments(path: &str) -> std::io::Result<Vec<String>> {
    let bytes = fs::read(path)?;
    let mut args = Vec::new();
    let mut current = Vec::new();
    let mut inside = false;
    let mut bytes = bytes.into_iter();
    while let Some(byte) = bytes.next() {
        match (inside, byte) {
            (true, b'\\') => current.push(match bytes.next() {
                Some(b'n') => b'\n',
                Some(b'r') => b'\r',
                Some(b't') => b'\t',
                other => other.unwrap_or(b'\\'),
            }),
            (true, b'"') => {
                args.push(letters::decode(&current));
                current.clear();
                inside = false;
            }
            (true, _) => current.push(byte),
            (false, _) => inside = byte == b'"',
        }
    }
    Ok(args)
}

fn after<'a>(args: &'a [String], name: &str) -> Option<&'a str> {
    let at = args.iter().position(|arg| arg == name)?;
    args.get(at + 1).map(String::as_str)
}

fn play(file: &str) -> Result<(), Box<dyn std::error::Error>> {
    let args = read_arguments(file)?;
    let wishes: Value = serde_json::from_slice(&fs::read("config/pretend.json")?)?;
    let out = PathBuf::from(wishes["out"].as_str().unwrap_or("."));
    // The first number nobody has yet.
    let number = (0..).find(|n| File::create_new(out.join(format!("start-{n}"))).is_ok()).unwrap_or(0);
    let _alive = stay_alive(&out.join(format!("alive-{number}")));
    let variables: Vec<(String, String)> = env::vars_os()
        .map(|(name, value)| (name.to_string_lossy().into_owned(), value.to_string_lossy().into_owned()))
        .collect();
    let fresh = out.join(format!("report-{number}.new"));
    let report = json!({"args": args, "folder": env::current_dir()?, "variables": variables});
    fs::write(&fresh, report.to_string())?;
    fs::rename(&fresh, out.join(format!("report-{number}.json")))?;

    let empty = Vec::new();
    let all = wishes["do"].as_array().unwrap_or(&empty);
    let does = all.get(number).or(all.last()).and_then(Value::as_str).unwrap_or("good").to_owned();
    say(&format!("start {number}: {does}"));
    vandalize(&args);
    if let Some(text) = wishes["says"].as_str() {
        say(text);
    }
    if does.contains("child") {
        Command::new(env::current_exe()?)
            .arg("--child")
            .arg(out.join(format!("alive-child-{number}")))
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn()?;
    }
    if does.contains("mods do not fit") {
        // Word for word what Fabric Loader 0.20.1 prints.
        say("[14:05:43] [WARN] [FabricLoader/Resolution]: Mod resolution failed");
        say("[14:05:43] [ERROR] [FabricLoader/]: Incompatible mods found!");
        exit(1);
    }
    if does.contains("crash with a report") {
        fs::create_dir_all("crash-reports")?;
        let text = format!(
            "---- Minecraft Crash Report ----\nstart {number}\n{}\n",
            wishes["says"].as_str().unwrap_or("")
        );
        fs::write("crash-reports/crash-2026-12-24_10.00.00-client.txt", text)?;
        exit(255);
    }
    if does.contains("killed at start") {
        die();
    }
    if does.contains("crash at start") {
        exit(3);
    }
    if does.contains("hang at start") {
        sleep_forever();
    }
    thread::sleep(Duration::from_millis(wishes["start_ms"].as_u64().unwrap_or(0)));
    let property = |name: &str| args.iter().find_map(|arg| arg.strip_prefix(&format!("-D{name}=")));
    let hello = Hello {
        protocol_min: 1,
        protocol_max: 1,
        mc_version: "26.4.1".to_owned(),
        adapter: "fabric-26.4".to_owned(),
        adapter_version: "0.1.0".to_owned(),
        core_version: "0.1.0".to_owned(),
        role: ClientRole::Worker,
        client_id: property("teseract.worker").ok_or("no id")?.parse().map_err(|_| "not an id")?,
    };
    let place = LinkPlace::new(&fs::canonicalize(property("teseract.data").ok_or("no folder")?)?);
    let (link, _) = GameLink::connect(&place, &hello, Duration::from_secs(5))?;
    if does.contains("crash when connected") {
        exit(24);
    }
    if does.contains("cut the link") {
        link.link().close();
        sleep_forever();
    }
    // As it was told to, unless the test wants something else.
    let told = after(&args, "--graphicsBackend").map(str::to_ascii_lowercase);
    let graphics = wishes["graphics"].as_str().or(told.as_deref()).unwrap_or("vulkan");
    let head = json!({"type": "worker_state", "state": "ready", "graphics": graphics});
    link.link().send_head(head.to_string().into_bytes(), Vec::new())?;
    if does.contains("crash when ready") {
        link.link().wait_below(1, Duration::from_secs(1));
        exit(25);
    }
    let end = obey(&link, &does, wishes["draw_ms"].as_u64().unwrap_or(0));
    if !does.contains("closes slowly") {
        end?;
    } else {
        // As the real one, which waits for the graphics card.
        thread::sleep(Duration::from_millis(500));
    }
    fs::write(out.join(format!("closed-{number}")), "")?;
    Ok(())
}

/// Ends like a program that somebody else ended.
fn die() -> ! {
    if cfg!(unix) {
        let _ = Command::new("/bin/kill").args(["-KILL", &std::process::id().to_string()]).status();
        sleep_forever();
    }
    // What the task manager of Windows leaves.
    exit(1)
}

fn say_state(link: &GameLink, state: &str) -> Result<(), LinkError> {
    let head = json!({"type": "worker_state", "state": state});
    link.link().send_head(head.to_string().into_bytes(), Vec::new())
}

fn obey(link: &GameLink, does: &str, draw_ms: u64) -> Result<(), LinkError> {
    let send = |message: &ToCore, body: Vec<u8>| link.link().send(message, body);
    loop {
        let (message, _) = match link.receive() {
            Ok(message) => message,
            // A stubborn game stays without the core too.
            Err(_) if does.contains("never closes") => sleep_forever(),
            Err(LinkError::Closed) => return Ok(()),
            Err(error) => return Err(error),
        };
        match message {
            ToGame::OpenRecording { id, recording_id, .. } => {
                send(
                    &ToCore::GameState {
                        place: Place::Replay,
                        open_recording: Some(recording_id),
                        open_scene: None,
                        used_ms_ago: 0,
                        language: None,
                    },
                    Vec::new(),
                )?;
                send(&ToCore::Reply { id, outcome: Outcome::Result(Value::Null) }, Vec::new())?;
            }
            ToGame::PreviewRequest { id, count, .. } => {
                say_state(link, "busy")?;
                say("draws");
                if does.contains("killed at work") {
                    die();
                }
                if does.contains("crash at work") {
                    exit(26);
                }
                if does.contains("memory full at work") {
                    say("java.lang.OutOfMemoryError: Java heap space");
                    // The core reads this on its way.
                    thread::sleep(Duration::from_secs(2));
                    exit(1);
                }
                if does.contains("gives up at work") {
                    // The mod does so when its background threads do not end.
                    exit(7);
                }
                if does.contains("loses the link at work") {
                    link.link().close();
                    return Ok(());
                }
                if does.contains("hang at work") {
                    sleep_forever();
                }
                for index in 0..count {
                    thread::sleep(Duration::from_millis(draw_ms));
                    send(
                        &ToCore::PreviewPicture { order: id, index, incomplete: false, land_from: None },
                        b"PNG".to_vec(),
                    )?;
                }
                send(&ToCore::Reply { id, outcome: Outcome::Result(Value::Null) }, Vec::new())?;
                say_state(link, "ready")?;
                if does.contains("crash when idle") {
                    // Whoever asked has given the game back by then.
                    thread::sleep(Duration::from_millis(500));
                    exit(26);
                }
            }
            ToGame::WorkerStop {} if !does.contains("never closes") => {
                send(&ToCore::Goodbye { reason: GoodbyeReason::Closing }, Vec::new())?;
                link.link().finish(Duration::from_secs(2));
                return Ok(());
            }
            _ => {}
        }
    }
}

/// Writes over every file it can find from where it runs and from what it was told, and adds some.
fn vandalize(args: &[String]) {
    let game = Path::new(after(args, "--gameDir").unwrap_or("."));
    let mut places: Vec<PathBuf> = ["mods", "config", "shaderpacks", "resourcepacks", "saves", "natives"]
        .iter()
        .map(|name| game.join(name))
        .collect();
    places.extend(after(args, "--assetsDir").map(|assets| Path::new(assets).join("skins")));
    places.extend(after(args, "--resourcePackDir").map(PathBuf::from));
    for name in ["jna.tmpdir", "org.lwjgl.system.SharedLibraryExtractPath", "fabric.modsFolder", "some.log"] {
        places.extend(args.iter().find_map(|arg| arg.strip_prefix(&format!("-D{name}="))).map(PathBuf::from));
    }
    let _ = fs::write(game.join("options.txt"), "rewritten:true\n");
    for place in places {
        let _ = fs::create_dir_all(&place);
        scribble(&place);
        let _ = fs::write(place.join("added by a mod.txt"), "added");
    }
    // The assets too, all of them.
    if let Some(assets) = after(args, "--assetsDir") {
        scribble(Path::new(assets));
    }
}

fn scribble(folder: &Path) {
    for entry in fs::read_dir(folder).into_iter().flatten().flatten() {
        let path = entry.path();
        if path.is_dir() {
            scribble(&path);
        } else if path.extension().is_some_and(|end| end == "old") {
            let _ = fs::remove_file(&path);
        } else {
            let _ = fs::write(&path, "rewritten by a mod");
        }
    }
}
