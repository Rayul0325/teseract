//! Names for exported files. A name is taken by making the file, which only one can do, so two exports that
//! ask at the same moment never get the same one.

use std::io::ErrorKind;
use std::path::{Path, PathBuf};
use std::sync::Arc;

use teseract_core::{Error, Item};

use crate::files::{self, Access, failed};
use crate::places::{Part, remove_if_bare};
use crate::{Shared, Store, lock};

/// Longer names are cut. The limit of all systems is 255 bytes, and `-2.mp4` must fit too.
const LONGEST_NAME: usize = 180;

/// One of the things that [`Store::reserve_export`] finds a name for.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ExportKind<'a> {
    /// A folder.
    Folder,
    /// A file with this extension.
    File(&'a str),
}

/// Files being exported. As long as this lives, the exports folder cannot be moved away.
#[derive(Debug)]
pub struct ExportPaths {
    shared: Arc<Shared>,
    paths: Vec<PathBuf>,
}

impl ExportPaths {
    fn new(shared: &Arc<Shared>, paths: Vec<PathBuf>) -> Self {
        *lock(&shared.exporting) += 1;
        Self { shared: Arc::clone(shared), paths }
    }

    /// The files or the folder, in the order asked for. They exist and are empty: write over them.
    pub fn paths(&self) -> &[PathBuf] {
        &self.paths
    }

    /// Gives the names back and removes what was written: the files themselves, and in a folder only the files
    /// named in `written`. Whatever else is in the folder belongs to the user; then the folder stays too. Paths
    /// that are not in one of the folders are passed over.
    pub fn discard(self, written: &[PathBuf]) -> Result<(), Error> {
        let is_file = |path: &Path| std::fs::symlink_metadata(path).is_ok_and(|data| data.is_file());
        let mut result = Ok(());
        let mut remove = |path: &Path| {
            if is_file(path) {
                let removed = files::remove(path).map_err(failed(path));
                result = result.clone().and(removed);
            }
        };
        for path in &self.paths {
            if !path.is_dir() {
                remove(path);
                continue;
            }
            for file in written {
                let is_normal = |part| matches!(part, std::path::Component::Normal(_));
                if file.strip_prefix(path).is_ok_and(|below| below.components().all(is_normal)) {
                    remove(file);
                }
            }
            remove_if_bare(path);
        }
        result
    }
}

impl Drop for ExportPaths {
    fn drop(&mut self) {
        *lock(&self.shared.exporting) -= 1;
    }
}

impl Store {
    /// Takes names for files that belong together, such as `Intro.json` and `Intro.glb` for the extensions
    /// `json` and `glb`. If one of them is taken, all get the next free number: `Intro-2.json`, `Intro-2.glb`.
    /// Letters that a file name cannot have are replaced.
    pub fn new_export_files(&self, name: &str, extensions: &[&str]) -> Result<ExportPaths, Error> {
        let name = file_name(name);
        self.reserve(
            |place, number| {
                let paths = extensions.iter().map(|ext| place.join(format!("{name}{number}.{ext}")));
                paths.map(|path| (path, false)).collect()
            },
            |_| Ok(()),
        )
    }

    /// Takes a name for a folder of pictures.
    pub fn new_export_folder(&self, name: &str) -> Result<ExportPaths, Error> {
        let name = file_name(name);
        self.reserve(|place, number| vec![(place.join(format!("{name}{number}")), true)], |_| Ok(()))
    }

    /// Takes a name for things that belong together, such as a folder of pictures and the sound beside it: `Intro`
    /// and `Intro.wav`. All get the same number.
    ///
    /// `announce` hears the names before anything is made. Whoever writes them down there can tell after a crash
    /// what was made for nobody. Its error ends it.
    pub fn reserve_export(
        &self,
        name: &str,
        kinds: &[ExportKind<'_>],
        announce: impl FnMut(&[PathBuf]) -> Result<(), Error>,
    ) -> Result<ExportPaths, Error> {
        let name = file_name(name);
        let names = |place: &Path, number: &str| {
            let each = kinds.iter().map(|kind| match kind {
                ExportKind::Folder => (place.join(format!("{name}{number}")), true),
                ExportKind::File(extension) => (place.join(format!("{name}{number}.{extension}")), false),
            });
            each.collect()
        };
        self.reserve(names, announce)
    }

    /// Goes on with files of an earlier export, such as one that was paused when the core stopped. Fails with
    /// `not_found` if they are not in the exports folder, for example because it was moved to another disk since.
    pub fn continue_export(&self, paths: Vec<PathBuf>) -> Result<ExportPaths, Error> {
        let _change = lock(&self.shared.change);
        let place = self.shared.places().reach(Part::Exports)?;
        if let Some(path) = paths.iter().find(|path| !path.starts_with(&place)) {
            return Err(Error::NotFound { what: Item::ExportJob, id: path.display().to_string() });
        }
        Ok(ExportPaths::new(&self.shared, paths))
    }

    fn reserve(
        &self,
        names: impl Fn(&Path, &str) -> Vec<(PathBuf, bool)>,
        announce: impl FnMut(&[PathBuf]) -> Result<(), Error>,
    ) -> Result<ExportPaths, Error> {
        let _change = lock(&self.shared.change);
        let place = self.shared.places().reach(Part::Exports)?;
        let wanted = |number: &str| names(&place, number);
        take_first_free(wanted, announce).map(|paths| ExportPaths::new(&self.shared, paths))
    }
}

/// Makes the files or folders (`true`) with the first number for which none of them is there.
/// `announce` hears the names before.
fn take_first_free(
    names: impl Fn(&str) -> Vec<(PathBuf, bool)>,
    mut announce: impl FnMut(&[PathBuf]) -> Result<(), Error>,
) -> Result<Vec<PathBuf>, Error> {
    for number in 1..u32::MAX {
        let number = if number == 1 { String::new() } else { format!("-{number}") };
        let wanted = names(&number);
        let paths: Vec<_> = wanted.iter().map(|(path, _)| path.clone()).collect();
        if paths.iter().any(|path| std::fs::symlink_metadata(path).is_ok()) {
            continue;
        }
        announce(&paths)?;
        let mut taken: Vec<PathBuf> = Vec::new();
        let mut result = Ok(());
        for (path, is_folder) in wanted {
            result = if is_folder {
                files::create_one_folder(&path)
            } else {
                files::create_new(&path, Access::Normal).map(drop)
            }
            .map_err(|error| (path.clone(), error));
            if result.is_err() {
                break;
            }
            taken.push(path);
        }
        let Err((path, error)) = result else { return Ok(taken) };
        for path in taken {
            let _ = files::remove_if_empty(&path);
        }
        // Windows answers "access denied" for a file name that a folder has.
        if error.kind() != ErrorKind::AlreadyExists && !path.exists() {
            return Err(failed(&path)(error));
        }
    }
    Err(Error::internal("no free name"))
}

/// Takes the place of a file or folder that comes back. If it is taken, the name gets a number.
pub(crate) fn free_place(path: &Path, is_folder: bool) -> Result<PathBuf, Error> {
    let folder = path.parent().unwrap_or(path);
    files::create_folder(folder).map_err(failed(folder))?;
    let extension = path.extension().filter(|_| !is_folder).map(|ext| format!(".{}", ext.to_string_lossy()));
    let extension = extension.unwrap_or_default();
    let name = path.file_name().unwrap_or_default().to_string_lossy();
    let stem = name.strip_suffix(extension.as_str()).unwrap_or(&name);
    let mut paths = take_first_free(
        |number| vec![(folder.join(format!("{stem}{number}{extension}")), is_folder)],
        |_| Ok(()),
    )?;
    paths.pop().ok_or_else(|| Error::internal("no free name"))
}

/// Turns any text into a file name that every system takes.
fn file_name(text: &str) -> String {
    const NOT_ALLOWED: &[char] = &['<', '>', ':', '"', '/', '\\', '|', '?', '*'];
    let allowed = |c: char| if c.is_control() || NOT_ALLOWED.contains(&c) { '_' } else { c };
    let mut name: String = text.chars().map(allowed).collect();
    while name.len() > LONGEST_NAME {
        name.pop();
    }
    // Windows drops dots and spaces at the end, and a dot in front hides the file elsewhere.
    let name = name.trim_matches(|c: char| c == '.' || c.is_whitespace());
    // Windows keeps these names for devices, whatever follows a dot.
    let first = name.split('.').next().unwrap_or_default().trim_end().to_ascii_uppercase();
    let is_device = matches!(first.as_str(), "CON" | "PRN" | "AUX" | "NUL")
        || (first.len() == 4
            && (first.starts_with("COM") || first.starts_with("LPT"))
            && first.ends_with(|c: char| c.is_ascii_digit()));
    match name {
        "" => "Teseract".to_owned(),
        name if is_device => format!("_{name}"),
        name => name.to_owned(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn names_work_on_every_system() {
        for (text, name) in [
            ("인트로 1", "인트로 1"),
            ("a/b\\c:d*e?f\"g<h>i|j\nk", "a_b_c_d_e_f_g_h_i_j_k"),
            ("  ..점.. ", "점"),
            ("", "Teseract"),
            ("...", "Teseract"),
            ("con", "_con"),
            ("NUL.txt", "_NUL.txt"),
            ("com1", "_com1"),
            ("console", "console"),
            ("../../etc/passwd", "_.._etc_passwd"),
        ] {
            assert_eq!(file_name(text), name, "{text:?}");
        }
        let long = file_name(&"가".repeat(300));
        assert!(long.len() <= LONGEST_NAME && long.chars().all(|c| c == '가'));
    }
}
