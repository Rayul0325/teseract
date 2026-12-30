//! Stands in for Java and Minecraft in the tests and when trying the program by hand. Never shipped.
//!
//! - Started like the real game, as `java @file`: a hidden game that draws. `config/pretend.json` in its folder, which
//!   comes from the folder of the user's game, can say `{"frame_ms": 20, "preview_ms": 5, "log": "<folder>"}`.
//! - `teseract-pretend-minecraft play <data folder> <game folder>`: the user's game, for trying things by hand. It
//!   connects, says how it was started, records ten seconds by itself if there is no recording yet, and stays until the
//!   core ends.
#![allow(clippy::unwrap_used, clippy::expect_used, clippy::print_stdout)]

mod game;
#[path = "../../teseract-workers/pretend/letters.rs"]
mod letters;

use std::fs;
use std::path::{Path, PathBuf};
use std::process::ExitCode;
use std::sync::Arc;
use std::thread;
use std::time::{Duration, Instant};

use game::{Manners, PretendGame};
use serde_json::Value;
use teseract_core::{Actor, ClientId, ClientRole};
use teseract_link::{LaunchProfile, LinkError, Place, RecordAction, ToCore};

fn main() -> ExitCode {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let words: Vec<&str> = args.iter().map(String::as_str).collect();
    let result = match words.as_slice() {
        [file] if file.starts_with('@') => hidden(file.trim_start_matches('@')),
        ["play", data, folder] => play(Path::new(data), Path::new(folder)),
        _ => return ExitCode::from(2),
    };
    match result {
        Ok(()) => ExitCode::SUCCESS,
        Err(error) => {
            println!("pretend game: {error}");
            ExitCode::FAILURE
        }
    }
}

fn hidden(file: &str) -> Result<(), LinkError> {
    let text = letters::decode(&fs::read(file)?);
    let property = |name: &str| {
        let start = text.find(&format!("-D{name}="))? + name.len() + 3;
        // Every argument stands in quotation marks, with backslashes doubled.
        Some(text.get(start..)?.split('"').next()?.replace("\\\\", "\\"))
    };
    let id: ClientId = property("teseract.worker").and_then(|id| id.parse().ok()).expect("an id");
    let data = PathBuf::from(property("teseract.data").expect("a data folder"));
    let data = fs::canonicalize(&data).unwrap_or(data);
    let wishes: Value = fs::read("config/pretend.json")
        .ok()
        .and_then(|text| serde_json::from_slice(&text).ok())
        .unwrap_or_default();
    let number = |name: &str| wishes[name].as_u64().unwrap_or(0);
    let manners = Manners {
        frame_ms: number("frame_ms"),
        preview_ms: number("preview_ms"),
        point_ms: number("point_ms"),
        no_points: number("no_points"),
        opengl: text.contains("\"--graphicsBackend\"\n\"OPENGL\""),
        opengl_breaks_at: wishes["opengl_breaks_at"].as_u64(),
        deaf: wishes["deaf"] == true,
        no_memory: wishes["no_memory"] == true,
        import_ms: number("import_ms"),
        import_fails: wishes["import_fails"].as_bool().unwrap_or_default(),
        import_breaks: wishes["import_breaks"].as_bool().unwrap_or_default(),
        without: serde_json::from_value(wishes["without"].clone()).unwrap_or_default(),
        incomplete: wishes["incomplete"] == true,
        land_from: wishes["land_from"].as_u64(),
        no_points_of: wishes["no_points_of"].as_str().and_then(|id| id.parse().ok()),
    };
    // A real one takes many seconds to come. This one is there at once, maybe before a core that has just started listens.
    let until = Instant::now() + Duration::from_secs(5);
    let game = loop {
        match PretendGame::connect(&data, ClientRole::Worker, id, manners.clone()) {
            Err(LinkError::NoCore) if Instant::now() < until => thread::sleep(Duration::from_millis(5)),
            result => break result?,
        }
    };
    game.send(&ToCore::WorkerState { state: teseract_core::WorkerState::Ready, graphics: None }, Vec::new());
    game.wait_until_closed();
    if let Some(folder) = wishes["log"].as_str() {
        let heard: Vec<_> = game.heard.lock().unwrap().iter().map(|message| format!("{message:?}")).collect();
        let _ = fs::write(Path::new(folder).join(format!("hidden-{id}.txt")), heard.join("\n"));
    }
    Ok(())
}

/// How this program is started, as the mod would say it.
fn profile(folder: &Path) -> LaunchProfile {
    LaunchProfile {
        java: std::env::current_exe().unwrap(),
        class_path: vec![std::env::current_exe().unwrap()],
        main_class: "pretend.Main".to_owned(),
        game_args: vec!["--version".to_owned(), "26.4.1".to_owned()],
        game_dir: folder.to_path_buf(),
        started_at: 1,
        ..LaunchProfile::default()
    }
}

fn play(data: &Path, folder: &Path) -> Result<(), LinkError> {
    fs::create_dir_all(folder)?;
    let game: Arc<PretendGame> =
        PretendGame::connect(data, ClientRole::Main, ClientId::random(), Manners::default())?;
    game.send(&ToCore::LaunchProfile { profile: profile(folder) }, Vec::new());
    game.state(Place::World, None, None);
    let there = game.tool("recordings_list", Value::Null).unwrap();
    if there["items"].as_array().is_some_and(Vec::is_empty) {
        let name = Some("Pig walk".to_owned());
        game.control(RecordAction::Start, &Actor::Human, name, None, None).unwrap();
        game.play_seconds(10);
        game.control(RecordAction::Stop, &Actor::Human, None, None, None).unwrap();
    }
    println!("the pretend game is connected");
    // Time goes on in the world while an AI records.
    while !game.is_closed() {
        std::thread::sleep(Duration::from_secs(1));
        game.play_if_recording();
    }
    Ok(())
}
