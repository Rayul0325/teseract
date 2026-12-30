//! Knowing a finished file again. The user may put another file in its place, and files get new names when two folders
//! are joined. A job deletes only what is surely its own.

use std::fs::{self, File};
use std::io::{self, Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

use crate::parts::picture_name;

/// The size and a hash of a few places. A video can have many gigabytes, and the places are enough: the
/// index at its beginning lists the size of every frame, and each PNG ends with a check value of its content.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub(crate) struct Print {
    bytes: u64,
    hash: String,
}

/// How much is read at each place of a large file.
const PLACE: u64 = 1 << 18;
/// The check value of the last piece of content, and the piece that ends every PNG.
const PNG_END: u64 = 16;

impl Print {
    /// Of one file.
    pub(crate) fn of_file(path: &Path) -> io::Result<Self> {
        let (mut file, mut hash) = (File::open(path)?, Sha256::new());
        let bytes = file.metadata()?.len();
        for at in [0, bytes / 2, bytes.saturating_sub(PLACE)] {
            add(&mut file, at, PLACE, &mut hash)?;
        }
        Ok(Self::new(bytes, hash))
    }

    /// Of all pictures of a sequence. Other files in the folder do not matter.
    pub(crate) fn of_pictures(folder: &Path, count: u64) -> io::Result<Self> {
        let (mut bytes, mut hash) = (0, Sha256::new());
        for frame in 0..count {
            let mut file = File::open(folder.join(picture_name(frame)))?;
            let size = file.metadata()?.len();
            bytes += size;
            hash.update(size.to_le_bytes());
            add(&mut file, size.saturating_sub(PNG_END), PNG_END, &mut hash)?;
        }
        Ok(Self::new(bytes, hash))
    }

    fn new(bytes: u64, hash: Sha256) -> Self {
        Self { bytes, hash: hash.finalize().iter().map(|byte| format!("{byte:02x}")).collect() }
    }
}

fn add(file: &mut File, at: u64, length: u64, hash: &mut Sha256) -> io::Result<()> {
    file.seek(SeekFrom::Start(at))?;
    let mut place = Vec::new();
    file.take(length).read_to_end(&mut place)?;
    hash.update(&place);
    Ok(())
}

/// What of a finished video is there.
#[derive(Debug, Default)]
pub(crate) struct Found {
    /// Surely made by the job. For pictures the whole folder, or only the pictures if the user has put something
    /// else into it.
    pub(crate) ours: Vec<PathBuf>,
    /// Has the right name, but is or may be something else.
    pub(crate) others: Vec<PathBuf>,
}

/// Looks for finished files. `paths` and `prints` belong together; `pictures` is how many there are in a folder.
pub(crate) fn find(paths: &[PathBuf], prints: &[Print], pictures: u64) -> Found {
    let mut found = Found::default();
    for (at, path) in paths.iter().enumerate() {
        let Ok(data) = fs::symlink_metadata(path) else { continue };
        let now = match data.is_dir() {
            true => Print::of_pictures(path, pictures),
            false => Print::of_file(path),
        };
        if !now.is_ok_and(|now| prints.get(at) == Some(&now)) {
            found.others.push(path.clone());
        } else if data.is_dir() && has_more(path, pictures) {
            found.ours.extend((0..pictures).map(|frame| path.join(picture_name(frame))));
        } else {
            found.ours.push(path.clone());
        }
    }
    found
}

/// Whether anything else than the pictures is in the folder, apart from what systems put into folders by themselves.
fn has_more(folder: &Path, pictures: u64) -> bool {
    const CLUTTER: [&str; 4] = [".DS_Store", "desktop.ini", "Thumbs.db", ".localized"];
    let Ok(entries) = fs::read_dir(folder) else { return true };
    let names = entries.map(|entry| entry.map(|entry| entry.file_name()));
    let others =
        names.filter(|name| !name.as_ref().is_ok_and(|name| CLUTTER.iter().any(|clutter| name == clutter)));
    others.count() as u64 != pictures
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_file_is_known_again_and_every_other_is_not() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("a.mp4");
        let video: Vec<u8> =
            (0..3_000_000_u32).map(|at| (at.wrapping_mul(2_654_435_761) >> 24) as u8).collect();
        fs::write(&path, &video).unwrap();
        let print = Print::of_file(&path).unwrap();
        let known = |bytes: &[u8]| {
            fs::write(&path, bytes).unwrap();
            find(std::slice::from_ref(&path), std::slice::from_ref(&print), 0).ours.len() == 1
        };
        assert!(known(&video));
        for at in [0, 1_500_001, 2_999_999] {
            let mut other = video.clone();
            other[at] ^= 1;
            assert!(!known(&other), "{at}");
        }
        assert!(!known(&video[..2_999_999]) && !known(b""));
        let paths = [path];
        assert_eq!(find(&paths, &[], 0).others, paths);
        fs::remove_file(&paths[0]).unwrap();
        let found = find(&paths, &[print], 0);
        assert!(found.ours.is_empty() && found.others.is_empty());
    }
}
