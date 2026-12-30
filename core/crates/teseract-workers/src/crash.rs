//! What Java or the game wrote when it crashed. It lies in the folder of the game, which is made new for the next
//! start, so it is put next to it before.

use std::fs;
use std::io::Read;
use std::path::{Path, PathBuf};

use crate::copy::remove;
use crate::secrets::scrub;

/// Where Java describes its own crashes. Inside the folder of the game.
pub(crate) const JAVA_CRASH: &str = "java-crash.log";
const LARGEST: u64 = 1 << 20;

/// The last crash of a background game with this number.
pub(crate) fn path(workers: &Path, number: u32) -> PathBuf {
    workers.join(format!("{number}.crash.log"))
}

/// Moves the reports out of the folder of the game, without secrets. If there are none, the last ones stay. Gives whether
/// there was one.
pub(crate) fn keep(workers: &Path, number: u32) -> bool {
    let folder = crate::folder::place(workers, number);
    let reports = folder.join("crash-reports");
    let mut found: Vec<PathBuf> = Vec::new();
    if fs::symlink_metadata(&reports).is_ok_and(|data| data.is_dir()) {
        found.extend(fs::read_dir(&reports).into_iter().flatten().flatten().map(|entry| entry.path()));
    }
    // Their names begin with the date.
    found.sort();
    found.push(folder.join(JAVA_CRASH));
    let mut text = String::new();
    for path in found {
        // Never what a link leads to.
        if !fs::symlink_metadata(&path).is_ok_and(|data| data.is_file()) {
            continue;
        }
        let mut bytes = Vec::new();
        if fs::File::open(&path).and_then(|file| file.take(LARGEST).read_to_end(&mut bytes)).is_ok() {
            for line in String::from_utf8_lossy(&bytes).lines() {
                text.push_str(&scrub(line));
                text.push('\n');
            }
        }
        let _ = remove(&path);
    }
    if !text.is_empty() {
        let _ = fs::write(self::path(workers, number), &text);
    }
    !text.is_empty()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_last_crash_is_kept_without_secrets() {
        let space = tempfile::tempdir().unwrap();
        let reports = space.path().join("1/crash-reports");
        fs::create_dir_all(&reports).unwrap();
        assert!(!keep(space.path(), 1));
        assert!(!path(space.path(), 1).exists());
        fs::write(reports.join("crash-2026-12-24_10.txt"), "---- Minecraft ----\n--accessToken abc\n")
            .unwrap();
        fs::write(space.path().join("1").join(JAVA_CRASH), "# SIGSEGV\n").unwrap();
        assert!(keep(space.path(), 1));
        let kept = "---- Minecraft ----\n--accessToken [removed]\n# SIGSEGV\n";
        assert_eq!(fs::read_to_string(path(space.path(), 1)).unwrap(), kept);
        // Nothing new.
        assert!(!keep(space.path(), 1));
        assert_eq!(fs::read_to_string(path(space.path(), 1)).unwrap(), kept);
    }
}
