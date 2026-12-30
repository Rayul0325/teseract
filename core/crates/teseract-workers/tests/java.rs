//! Real Java with odd folders and a class path far too long for a command of Windows. Runs when Java 25 with
//! its compiler is there (on `PATH` or in `TESERACT_JAVA`).
#![allow(clippy::unwrap_used, clippy::panic, clippy::print_stdout)]

mod common;

use std::fs;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::Arc;

use common::*;
use serde_json::json;
use teseract_core::{ClientRole, RecordingId};
use teseract_workers::*;

/// The Java program itself, not one that only passes on to it.
fn java() -> Option<PathBuf> {
    let java = std::env::var("TESERACT_JAVA").unwrap_or_else(|_| "java".to_owned());
    let answer = Command::new(java).args(["-XshowSettings:properties", "-version"]).output().ok()?;
    let text = String::from_utf8_lossy(&answer.stderr).into_owned();
    let property = |name: &str| {
        text.lines()
            .find_map(|line| line.trim().strip_prefix(name)?.trim().strip_prefix("= ").map(str::to_owned))
    };
    let version: u32 = property("java.specification.version")?.parse().ok()?;
    let program = if cfg!(windows) { "bin/java.exe" } else { "bin/java" };
    (version >= 25).then(|| Path::new(&property("java.home").unwrap()).join(program))
}

#[test]
fn real_java_understands_how_it_is_started() {
    let Some(java) = java() else {
        println!("SKIPPED: no Java 25 on this computer");
        return;
    };
    let user = User::new(json!({}));
    let classes = user.game.join("libraries/our classes 새 폴더");
    let source = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/java/Pretend.java");
    fs::create_dir_all(&classes).unwrap();
    let plain = user.space.path().join("classes");
    let compiler = java.with_file_name(if cfg!(windows) { "javac.exe" } else { "javac" });
    let made =
        Command::new(compiler).args(["-encoding", "UTF-8", "-d"]).arg(&plain).arg(source).output().unwrap();
    assert!(made.status.success(), "{}", String::from_utf8_lossy(&made.stderr));
    fs::copy(plain.join("Pretend.class"), classes.join("Pretend.class")).unwrap();

    let mut told = user.told();
    told.java = java;
    told.main_class = "Pretend".to_owned();
    told.class_path = (0..1200)
        .map(|n| {
            let jar =
                user.game.join(format!("libraries/a rather long name for a library 라이브러리 {n:04}.jar"));
            fs::write(&jar, "").unwrap();
            jar
        })
        .chain([classes])
        .collect();
    told.jvm_args.push("-Dodd=한글 \"따옴표\" and a \\ at the end\\".to_owned());
    let length: usize = told.class_path.iter().map(|entry| entry.as_os_str().len() + 1).sum();
    assert!(length > 100_000, "{length}");

    let core = Core::start(&user.data(), limits());
    core.workers.remember(&hello(ClientRole::Main, "26.4.1"), told).unwrap();
    let holder: Arc<dyn Holder> = Arc::new(());
    let _ticket = core.workers.ask(ask(Work::Export, "a", RecordingId::random()), holder).unwrap();
    let report = user.data().join("workers/1/report.txt");
    let text = wait_for("Java", || fs::read_to_string(&report).ok());
    println!("{text}");
    // Whole names, if the language of Windows has all letters of them.
    let workers = user.data().join("workers");
    let whole = format!("{}|--assetsDir|{}", workers.join("1").display(), workers.join("assets").display());
    let is_whole = text.contains(&whole);
    assert!(is_whole || cfg!(windows), "{text}");
    let folders = if is_whole { &whole } else { ".|--assetsDir|../assets" };
    let args = format!(
        "args --version|fabric-26.4.1|--assetIndex|31|--gameDir|{folders}|--accessToken|none|--offlineDeveloperMode"
    );
    for line in [
        "class path 1201 missing 0",
        "heap 1024",
        "odd 한글 \"따옴표\" and a \\ at the end\\",
        "data true",
        "below true",
        "worker 4",
        "folder true",
        &args,
    ] {
        assert!(text.lines().any(|found| found == line), "{line} missing in\n{text}");
    }
    let log = user.data().join("workers/1.log");
    wait_for("the log", || fs::read_to_string(&log).unwrap().contains("한글 출력").then_some(()));
    core.stop();
}

/// Fabric itself, with a mod that needs one that is not there. `TESERACT_FABRIC` is a class path with Fabric Loader, what it
/// needs, and Minecraft.
#[test]
fn real_fabric_opens_no_window_and_its_words_are_understood() {
    let (Some(java), Ok(class_path)) = (java(), std::env::var("TESERACT_FABRIC")) else {
        println!("SKIPPED: TESERACT_FABRIC is not set, or there is no Java 25");
        return;
    };
    let user = User::new(json!({}));
    let mods = user.game.join("mods");
    fs::remove_dir_all(&mods).unwrap();
    // A folder is as good as a jar here.
    let needy = user.space.path().join("needy");
    let about = json!({"schemaVersion": 1, "id": "needy", "version": "1", "depends": {"not_there": ">=2"}});
    write(&needy.join("fabric.mod.json"), &about.to_string());
    let mut told = user.told();
    told.java = java;
    told.class_path = std::env::split_paths(&class_path).filter(|path| path.exists()).collect();
    told.jvm_args = vec![format!("-Dfabric.addMods={}", needy.display())];
    let core = Core::start(&user.data(), limits());
    core.workers.remember(&hello(ClientRole::Main, "26.4.1"), told).unwrap();
    let error = core.preview("a", RecordingId::random()).unwrap_err();
    let log = fs::read_to_string(user.data().join("workers/1.log")).unwrap();
    println!("{log}");
    assert!(
        matches!(&error, teseract_core::Error::WorkerFailed { problem } if problem.ko.contains("모드")),
        "{error:?}"
    );
    assert!(log.contains("not_there") && !user.data().join("workers/1.old.log").exists());
    core.stop();
}
