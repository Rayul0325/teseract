//! Whether a file that somebody chooses is an ffmpeg.

use std::fs::{self, File};
use std::io::Read;
use std::path::Path;
use std::process::Stdio;
use std::sync::mpsc;
use std::thread;
use std::time::{Duration, Instant};

use teseract_core::{Error, Text, check_local};

use crate::process::{LOOK, Running, quiet_command};

/// A slow disk or a virus scanner can take its time with a program that was never started before.
const TIME: Duration = Duration::from_secs(15);
/// What a program has said may come a moment after its end.
const SHORT: Duration = Duration::from_secs(1);
/// How the files begin in which an ffmpeg is downloaded.
const ARCHIVES: [&[u8]; 5] = [b"PK\x03\x04", b"7z\xBC\xAF", b"\xFD7zXZ", b"\x1F\x8B", b"BZh"];

fn wrong(program: &Path, ko: &str, en: &str, fix: Text) -> Error {
    let place = program.display();
    Error::invalid(Text::new(format!("{ko} ({place})."), format!("{en} ({place}).")), fix)
}

fn choose() -> Text {
    Text::new(
        "ffmpeg 프로그램 파일을 골라 주세요. 비워 두면 알아서 찾거나 받아요.",
        "Choose the ffmpeg program itself. If this is left empty, one is found or downloaded.",
    )
}

/// Fails in plain words if this is not an ffmpeg on this computer that can be started. Takes as long as starting it does.
pub fn check_ffmpeg(program: &Path) -> Result<(), Error> {
    check_local(program)?;
    let Ok(data) = fs::metadata(program) else {
        return Err(wrong(program, "그런 파일이 없어요", "There is no such file", choose()));
    };
    if data.is_dir() {
        return Err(wrong(program, "파일이 아니라 폴더예요", "This is a folder, not a file", choose()));
    }
    if !data.is_file() {
        // Such as a pipe, from which nothing ever comes.
        return Err(wrong(program, "이것은 파일이 아니에요", "This is not a file", choose()));
    }
    // A link or a connected drive may still lead to another computer.
    if let Ok(real) = fs::canonicalize(program) {
        check_local(&real)?;
    }
    let mut begins = Vec::new();
    let read = File::open(program).and_then(|file| file.take(8).read_to_end(&mut begins));
    if read.is_ok() && ARCHIVES.iter().any(|archive| begins.starts_with(archive)) {
        let unpack = Text::new(
            "압축을 풀고, 그 안에 있는 ffmpeg 프로그램 파일을 골라 주세요.",
            "Unpack it, and choose the ffmpeg program that is in it.",
        );
        return Err(wrong(program, "압축 파일이에요", "This is a packed file", unpack));
    }
    if says_ffmpeg(program) {
        return Ok(());
    }
    Err(wrong(
        program,
        "이 파일은 ffmpeg가 아니거나 켤 수 없어요",
        "This is not ffmpeg, or it cannot be started",
        choose(),
    ))
}

/// Every ffmpeg begins with its name when it is asked for its version.
fn says_ffmpeg(program: &Path) -> bool {
    const NAME: &[u8] = b"ffmpeg version";
    let mut command = quiet_command(program);
    command.arg("-version").stdout(Stdio::piped());
    let Ok(mut running) = Running::start(&mut command) else { return false };
    let Some(out) = running.child().stdout.take() else { return false };
    let (tell, said) = mpsc::channel();
    let reader = thread::Builder::new().name("ffmpeg-version".to_owned()).spawn(move || {
        let mut words = Vec::new();
        let _ = out.take(NAME.len() as u64).read_to_end(&mut words);
        let _ = tell.send(words == NAME);
    });
    let mut until = Instant::now() + TIME;
    let mut over = false;
    while reader.is_ok() && Instant::now() < until {
        match said.recv_timeout(LOOK) {
            Ok(answer) => return answer,
            // It has ended without a word, and something that it left running holds the line.
            Err(mpsc::RecvTimeoutError::Timeout)
                if !over && matches!(running.ended(), Ok(Some(_)) | Err(_)) =>
            {
                over = true;
                until = Instant::now() + SHORT;
            }
            Err(mpsc::RecvTimeoutError::Timeout) => {}
            Err(mpsc::RecvTimeoutError::Disconnected) => return false,
        }
    }
    false
}
