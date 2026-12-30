//! What a background game prints, kept in a small file without secrets.

use std::fs::{self, File};
use std::io::{self, BufRead, BufReader, Read, Write};
use std::path::{Path, PathBuf};

use crate::secrets::scrub;

/// The file starts again at this size. The one before is kept, so there is at most twice as much.
const LARGEST: u64 = 256 << 10;
/// A longer line is cut, and the rest of it is not kept.
const LONGEST_LINE: u64 = 4 << 10;

/// The log of a background game, next to its folder.
pub(crate) fn path(workers: &Path, number: u32) -> PathBuf {
    workers.join(format!("{number}.log"))
}

struct Log {
    path: PathBuf,
    file: File,
    size: u64,
}

impl Log {
    /// Begins a new file and keeps the last one as `<number>.old.log`.
    fn begin(path: &Path) -> io::Result<Self> {
        if path.exists() {
            fs::rename(path, path.with_extension("old.log"))?;
        }
        Ok(Self { path: path.to_owned(), file: File::create(path)?, size: 0 })
    }

    fn write(&mut self, line: &str) -> io::Result<()> {
        if self.size >= LARGEST {
            *self = Self::begin(&self.path)?;
        }
        self.file.write_all(line.as_bytes())?;
        self.file.write_all(b"\n")?;
        self.size += line.len() as u64 + 1;
        Ok(())
    }
}

/// Reads until the game ends and calls `alive` with every line. Goes on reading if the log cannot be written:
/// a game whose output nobody reads would stop.
pub(crate) fn keep(output: impl Read, path: &Path, mut alive: impl FnMut(&str)) {
    let mut log = Log::begin(path).ok();
    let mut from = BufReader::new(output);
    let mut line = Vec::new();
    loop {
        line.clear();
        match from.by_ref().take(LONGEST_LINE).read_until(b'\n', &mut line) {
            Ok(0) | Err(_) => return,
            Ok(_) => {}
        }
        if line.len() as u64 == LONGEST_LINE && !line.ends_with(b"\n") {
            // Without the last word: half a token would not look like one.
            let end = line.iter().rposition(u8::is_ascii_whitespace).unwrap_or(0);
            line.truncate(end);
            if from.skip_until(b'\n').is_err() {
                return;
            }
        }
        let text = String::from_utf8_lossy(&line);
        alive(&text);
        let clean = scrub(text.trim_end_matches(['\n', '\r']));
        if log.as_mut().is_some_and(|log| log.write(&clean).is_err()) {
            log = None;
        }
    }
}

/// Adds how the game ended, once nothing more comes from it. A game that vanishes without a word leaves only this. `how` is
/// what follows "The game ended", such as "by itself".
pub(crate) fn end(path: &Path, code: Option<i32>, how: &str) {
    if let Ok(mut file) = fs::OpenOptions::new().append(true).open(path) {
        let _ = match code {
            // Windows says what went wrong in hexadecimal numbers.
            Some(code) => writeln!(file, "The game ended {how} with {code} (0x{code:08X})."),
            None => writeln!(file, "The game ended {how}, and nobody knows with which number."),
        };
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn says_how_the_game_ended() {
        let space = tempfile::tempdir().unwrap();
        let path = path(space.path(), 1);
        keep(&b"hello\n"[..], &path, |_| {});
        end(&path, Some(0xC000_0409_u32.cast_signed()), "by itself");
        end(&path, Some(1), "by force");
        assert_eq!(
            fs::read_to_string(&path).unwrap(),
            "hello\nThe game ended by itself with -1073740791 (0xC0000409).\nThe game ended by force with 1 (0x00000001).\n"
        );
    }

    #[test]
    fn stays_small_and_keeps_the_end() {
        let space = tempfile::tempdir().unwrap();
        let path = path(space.path(), 1);
        fs::write(&path, "the last game").unwrap();
        let lines: String = (0..40_000).map(|n| format!("line {n} of the game\n")).collect();
        let mut heard = 0;
        keep(lines.as_bytes(), &path, |_| heard += 1);
        assert_eq!(heard, 40_000);
        let (now, old) =
            (fs::read_to_string(&path).unwrap(), fs::read_to_string(path.with_extension("old.log")).unwrap());
        assert!(now.ends_with("line 39999 of the game\n"));
        assert!(now.len() < 300 << 10 && old.len() < 300 << 10);
        assert_eq!(fs::read_dir(space.path()).unwrap().count(), 2);
    }

    #[test]
    fn cuts_endless_lines_and_removes_secrets() {
        let space = tempfile::tempdir().unwrap();
        let path = path(space.path(), 1);
        let text = format!("{}\n--accessToken abc\r\n\u{fffd}end without a break", "x ".repeat(1 << 20));
        keep(text.as_bytes(), &path, |_| {});
        let kept = fs::read_to_string(&path).unwrap();
        let lines: Vec<&str> = kept.lines().collect();
        assert_eq!(lines.len(), 3);
        assert!(lines[0].len() <= 4096);
        assert_eq!(lines[1..], ["--accessToken [removed]", "\u{fffd}end without a break"]);
    }
}
