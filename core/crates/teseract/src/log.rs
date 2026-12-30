//! The log of the core: `logs/core.log`, for whoever looks for the cause of a problem.
//!
//! Small and without secrets: it names tools, codes, ids and files, never the arguments of a call, a key or login data.

use std::fs::{self, File, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};

use teseract_core::Timestamp;
use teseract_core::order::{Ordered, Rank};

/// A full log becomes `core.old.log`, so there are never more than two of them.
const LARGEST: u64 = 1 << 20;
/// Longer lines are cut. Nobody reads them, and they push out what matters.
const LONGEST_LINE: usize = 2000;

/// Where the log is in this Teseract folder.
pub(crate) fn path(data: &Path) -> PathBuf {
    data.join("logs").join("core.log")
}

/// The log of a running core. Without a place to write, it does nothing: a full disk is no reason to stop.
pub(crate) struct Log {
    path: PathBuf,
    file: Ordered<Option<(File, u64)>>,
}

impl Log {
    pub(crate) fn open(data: &Path) -> Self {
        let path = path(data);
        if let Some(folder) = path.parent() {
            let _ = fs::create_dir_all(folder);
        }
        let file = append_to(&path);
        Self { path, file: Ordered::new(Rank::Log, file) }
    }

    pub(crate) fn line(&self, text: impl std::fmt::Display) {
        let text: String = text
            .to_string()
            .chars()
            .take(LONGEST_LINE)
            .map(|letter| if letter.is_control() { ' ' } else { letter })
            .collect();
        let line = format!("{} {text}\n", Timestamp::now());
        let mut file = self.file.lock();
        if file.as_ref().is_some_and(|(_, size)| size + line.len() as u64 > LARGEST) {
            // Closed first: Windows does not rename an open file.
            *file = None;
            let _ = fs::rename(&self.path, self.path.with_extension("old.log"));
        }
        if file.is_none() {
            *file = append_to(&self.path);
        }
        if let Some((open, size)) = &mut *file {
            if open.write_all(line.as_bytes()).is_ok() {
                *size += line.len() as u64;
            } else {
                *file = None;
            }
        }
    }
}

fn append_to(path: &Path) -> Option<(File, u64)> {
    let file = OpenOptions::new().create(true).append(true).open(path).ok()?;
    let size = file.metadata().ok()?.len();
    Some((file, size))
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;

    #[test]
    fn it_stays_small() {
        let folder = tempfile::tempdir().unwrap();
        let log = Log::open(folder.path());
        for number in 0..1200 {
            log.line(format!("line {number}\n{}", "x".repeat(3000)));
        }
        let files: Vec<_> = fs::read_dir(folder.path().join("logs")).unwrap().map(|e| e.unwrap()).collect();
        assert_eq!(files.len(), 2);
        assert!(files.iter().all(|file| file.metadata().unwrap().len() <= LARGEST));
        let text = fs::read_to_string(path(folder.path())).unwrap();
        assert!(text.lines().last().unwrap().contains("line 1199 xxx"));
        assert!(text.lines().all(|line| line.starts_with("20") && line.len() < 2100));
    }
}
