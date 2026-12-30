//! The Teseract program: the core that runs in the background, and the ways to reach it.
//!
//! One program does four things:
//!
//! - `teseract core` (or `serve`): the core. One for each user, started by whoever needs it first, and gone two minutes
//!   after nobody needs it any more. See [`service`].
//! - `teseract mcp`: an MCP server on the standard streams, for AI programs. See [`bridge`].
//! - `teseract <tool>`: the command line. See [`cli`].
//! - The core also listens on 127.0.0.1 for scripts (`/v1/tools/<tool>`) and for MCP over HTTP (`/mcp`). See [`http`].
//!
//! All of them, and the editor in the game, end in one function, `Core::call`, and use the one tool table of
//! `teseract-core`. So a tool has the same arguments, the same results and the same errors everywhere.
//!
//! What holds whatever happens:
//!
//! - **Nothing an AI, a script or the command line wants drawn or opened ever goes to the user's own game.** Only the
//!   controls of a recording do. [`routing`] is the one place that decides it.
//! - Only the core writes recordings, scenes, jobs and settings. The mod has a few files of its own in the same folder.
//! - The key never leaves this computer, and it is in no log and in no error.
//!
//! Everything runs on plain threads that sleep until something arrives. There are a handful of games and programs at
//! most, and that keeps the program small and its idle costs near zero.

mod agree;
mod args;
mod bridge;
mod cli;
mod client;
mod drawing;
mod endpoint;
mod games;
mod http;
mod imports;
mod log;
mod mcp;
mod names;
mod out;
mod recorder;
mod replay;
mod routing;
mod scenes;
mod service;
mod summaries;
mod sys;
mod tools;
mod upkeep;
mod watches;

use std::path::PathBuf;
use std::process::ExitCode;
use std::sync::mpsc;
use std::thread;
use std::time::Duration;

use teseract_core::{Error, Language, Settings, Text};
use teseract_store::DataFolder;

use client::{ANOTHER_RUNS, Finder};
use service::NoStart;

/// The version of the program, of the mod and of everything in between.
pub(crate) const VERSION: &str = env!("CARGO_PKG_VERSION");
/// Another Teseract folder than the usual one, for tests and for those who want two.
const DATA_VARIABLE: &str = "TESERACT_DATA";
/// A core that was asked to end and is still there after this time hangs, such as on a disk that does not answer. All
/// steps of a proper end together take less.
const LAST_RESORT: Duration = Duration::from_secs(40);
/// The options of `teseract core` make no sense.
const BAD_OPTIONS: u8 = 2;
/// The core had to be ended the hard way.
const HANGS: u8 = 4;
/// How long `teseract core` stays after the core answers. The mod looks every 50 ms whether it can connect, and must not
/// see this program end before it saw the core.
const STAY: Duration = Duration::from_millis(500);

/// The language of the texts.
pub(crate) fn language_of(settings: &Settings) -> Language {
    settings.language.resolve(sys::language().as_deref())
}

/// The whole program.
pub fn main() -> ExitCode {
    let mut words: Vec<String> = Vec::new();
    for word in std::env::args_os().skip(1) {
        // A path that is not UTF-8 cannot be a tool or an id. As a folder it would be passed on wrongly.
        words.push(word.to_string_lossy().into_owned());
    }
    let data = match take_data(&mut words) {
        Ok(data) => data,
        Err(error) => {
            let error = error.body(Settings::default().language.resolve(sys::language().as_deref()));
            out::note(&format!("{}\n{}", error.message, error.hint));
            return ExitCode::from(BAD_OPTIONS);
        }
    };
    let (first, rest) =
        words.split_first().map_or(("--help", &[][..]), |(first, rest)| (first.as_str(), rest));
    match first {
        "core" | "serve" => core(&data, rest),
        "--version" | "-V" | "version" => {
            out::line(&cli::version());
            ExitCode::SUCCESS
        }
        _ => {
            let lang = language_of(&data.read_settings().map(|loaded| loaded.settings).unwrap_or_default());
            let finder = std::env::current_exe().map(|program| Finder { data, program });
            match (first, finder) {
                ("--help" | "-h" | "help", _) => {
                    out::line(&cli::help(lang));
                    ExitCode::SUCCESS
                }
                (_, Err(error)) => {
                    out::note(&error.to_string());
                    ExitCode::FAILURE
                }
                ("mcp", Ok(finder)) => mcp_server(finder, rest, lang),
                (tool, Ok(finder)) => cli::call(&finder, tool, rest, lang),
            }
        }
    }
}

/// Takes `--data <folder>` out of the words. Without it the variable counts, and then the usual folder of this user.
fn take_data(words: &mut Vec<String>) -> Result<DataFolder, Error> {
    let mut folder = std::env::var_os(DATA_VARIABLE).filter(|folder| !folder.is_empty()).map(PathBuf::from);
    if let Some(at) = words.iter().position(|word| word == "--data" || word.starts_with("--data=")) {
        let word = words.remove(at);
        folder = match word.strip_prefix("--data=") {
            Some(path) => Some(path.into()),
            None if at < words.len() => Some(words.remove(at).into()),
            None => None,
        };
        if folder.as_ref().is_none_or(|folder| folder.as_os_str().is_empty()) {
            return Err(Error::invalid(
                Text::new("--data 뒤에 폴더가 없어요.", "There is no folder after --data."),
                Text::new("--data <폴더>처럼 써 주세요.", "Write it like --data <folder>."),
            ));
        }
    }
    match folder {
        // The core runs in another folder, so the path must not depend on this one.
        Some(folder) => std::path::absolute(folder).map(DataFolder::at).map_err(Error::internal),
        None => DataFolder::of_this_user(),
    }
}

fn mcp_server(finder: Finder, rest: &[String], lang: Language) -> ExitCode {
    if rest.iter().any(|word| word == "--help") {
        out::line(&cli::help(lang));
        return ExitCode::SUCCESS;
    }
    match bridge::run(finder, lang, std::io::stdin(), std::io::stdout()) {
        Ok(()) => ExitCode::SUCCESS,
        // The AI program is gone, and with it everybody who could read why.
        Err(_) => ExitCode::FAILURE,
    }
}

/// `teseract core`. The core has to outlive whoever starts it: a launcher may end everything it started, down to the
/// last program of a program. So this one only starts the real core, apart from everything, and leaves when that answers.
/// Its exit code is the one of the core if that does not come so far.
fn core(data: &DataFolder, rest: &[String]) -> ExitCode {
    let mut stay = false;
    for word in rest {
        match word.as_str() {
            "--stay" => stay = true,
            "--help" => {
                out::line("teseract core [--data <folder>]");
                return ExitCode::SUCCESS;
            }
            other => {
                out::note(&format!("teseract core does not know {other}"));
                return ExitCode::from(BAD_OPTIONS);
            }
        }
    }
    if stay { stay_as_core(data) } else { start_core(data) }
}

fn start_core(data: &DataFolder) -> ExitCode {
    let started = std::env::current_exe().map_err(Error::internal).and_then(|program| {
        let finder = Finder { data: data.clone(), program };
        finder.start().map(|child| (finder, child))
    });
    let (finder, mut child) = match started {
        Ok(started) => started,
        Err(error) => {
            out::note(&error.message(Language::En));
            return ExitCode::FAILURE;
        }
    };
    loop {
        match child.try_wait() {
            Ok(None) => {}
            Ok(Some(code)) => {
                let code = code.code().and_then(|code| u8::try_from(code).ok());
                return ExitCode::from(code.unwrap_or(1));
            }
            Err(_) => return ExitCode::FAILURE,
        }
        // Another core may answer while ours finds out that it is one too many. So only our own counts.
        if finder
            .data
            .read_endpoint::<endpoint::Endpoint>()
            .ok()
            .flatten()
            .is_some_and(|core| core.pid == child.id())
            && finder.find().is_some()
        {
            thread::sleep(STAY);
            return ExitCode::SUCCESS;
        }
        thread::sleep(Duration::from_millis(5));
    }
}

fn stay_as_core(data: &DataFolder) -> ExitCode {
    sys::leave_session();
    // Before any other thread. The wish to end may come before the core is ready for it.
    let (wish, wishes) = mpsc::channel::<()>();
    let end = move || {
        let _ = wish.send(());
        // Whatever hangs: somebody who asks the core to end gets it.
        let _ = thread::Builder::new().name("last-resort".to_owned()).spawn(|| {
            thread::sleep(LAST_RESORT);
            std::process::exit(i32::from(HANGS));
        });
    };
    if let Err(error) = sys::watch_for_end(end) {
        out::note(&format!("the core will not hear when the system wants it to end: {error}"));
    }
    let on_start = |end: std::sync::Arc<dyn Fn() + Send + Sync>| {
        let _ = thread::Builder::new().name("end".to_owned()).spawn(move || {
            if wishes.recv().is_ok() {
                end();
            }
        });
    };
    let result = service::run(data.path(), on_start);
    sys::said_goodbye();
    match result {
        Ok(()) => ExitCode::SUCCESS,
        Err(NoStart::AlreadyRunning) => ExitCode::from(ANOTHER_RUNS as u8),
        Err(error) => {
            // Mostly nobody sees this, but the log may be what does not work.
            out::note(&error.to_string());
            log::Log::open(data.path()).line(format!("the core cannot start: {error}"));
            ExitCode::FAILURE
        }
    }
}
