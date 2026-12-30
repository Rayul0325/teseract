//! Where recordings and exports are, and putting right what a move left undone. The move itself is in
//! `moving.rs`.
//!
//! `location.toml` says where they are now. A move goes: note it down, copy, compare, switch, remove the
//! originals. The switch is one replaced file, so at every moment exactly one complete set of files counts.
//!
//! Nothing is deleted on a guess. Each move keeps a list in its new folder, under its own number. A copy goes
//! only if it is on the list of a move that never switched, and its original is there. An original goes only if
//! the list of a move that did switch says that exactly this file was copied, and the copy is there. If one of
//! the two disks is away, the move stays noted until it is back.

use std::fs;
use std::io;
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};
use teseract_core::{Error, Text, Uuid};

use crate::files::{self, Access};
use crate::folder::DataFolder;
use crate::moving::{self, LIST};
use crate::recordings::is_derived;

/// A part of the Teseract folder that may live elsewhere.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Part {
    /// `recordings_dir`
    Recordings,
    /// `exports_dir`
    Exports,
}

impl Part {
    /// Both parts.
    pub const ALL: [Self; 2] = [Self::Recordings, Self::Exports];

    /// The setting that chooses its folder.
    pub const fn setting(self) -> &'static str {
        match self {
            Self::Recordings => "recordings_dir",
            Self::Exports => "exports_dir",
        }
    }

    pub(crate) const fn name(self) -> &'static str {
        match self {
            Self::Recordings => "recordings",
            Self::Exports => "exports",
        }
    }
}

/// Lies in a folder outside of the Teseract folder, with the name of the part in it. Without it the disk is not
/// there, even if an empty folder with the right name is.
pub(crate) const MARK: &str = ".teseract-folder";
/// Trash of a folder on another disk. Moving to the trash is then still one quick step.
pub(crate) const SIDE_TRASH: &str = ".trash";

/// The present places.
#[derive(Debug, Clone)]
pub(crate) struct Places {
    pub folder: DataFolder,
    pub file: LocationFile,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub(crate) struct LocationFile {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    recordings: Option<PathBuf>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    exports: Option<PathBuf>,
    /// Folders on disks that were gone when the user chose another place. If one turns up, it can be chosen again.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub given_up: Vec<PathBuf>,
    /// Those of them that held exports. The others held recordings.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    given_up_exports: Vec<PathBuf>,
    /// Folders in which a move had to leave something.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub left: Vec<PathBuf>,
    /// Parts that have a new place, but whose setting may not say so yet. The setting follows once; later the
    /// user may have changed it by hand.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub tell: Vec<Part>,
    /// Moves that are not wholly done.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub moves: Vec<Moving>,
}

/// One move.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub(crate) struct Moving {
    pub id: Uuid,
    pub part: Part,
    pub from: PathBuf,
    pub to: PathBuf,
    /// False while copying, true once the new place counts and only the originals are left to remove.
    pub switched: bool,
}

impl Moving {
    /// Where the list of this move is.
    pub(crate) fn list(&self) -> PathBuf {
        self.to.join(format!("{LIST}{}", self.id.simple()))
    }
}

impl Places {
    /// Reads `location.toml`.
    pub(crate) fn load(folder: &DataFolder) -> Result<Self, Error> {
        let path = folder.join("location.toml");
        let file = match files::read(&path)? {
            None => LocationFile::default(),
            Some(bytes) => toml_edit::de::from_slice(&bytes).map_err(|_| {
                Error::invalid(
                    Text::new(
                        format!("녹화본과 영상이 어디 있는지 적은 파일을 읽을 수 없어요 ({}).", path.display()),
                        format!("The file that says where recordings and exports are cannot be read ({}).", path.display()),
                    ),
                    Text::new(
                        "그 파일을 지우고 다시 켠 뒤, 설정에서 저장 폴더를 다시 골라 주세요. 녹화본은 그대로 있어요.",
                        "Delete that file, start again, and choose the folders again in the settings. Your recordings are still there.",
                    ),
                )
            })?,
        };
        Ok(Self { folder: folder.clone(), file })
    }

    pub(crate) fn save(&self) -> Result<(), Error> {
        let text = toml_edit::ser::to_string_pretty(&self.file).map_err(Error::internal)?;
        let text = format!(
            "# 녹화본과 내보낸 파일이 지금 있는 곳. Teseract가 씁니다. 옮기려면 설정을 바꾸세요.\n\
             # Where recordings and exports are now. Written by Teseract. To move them, change the settings.\n{text}"
        );
        files::replace(&self.folder.join("location.toml"), text.as_bytes(), Access::Normal)
    }

    pub(crate) fn outside(&self, part: Part) -> Option<&PathBuf> {
        match part {
            Part::Recordings => self.file.recordings.as_ref(),
            Part::Exports => self.file.exports.as_ref(),
        }
    }

    /// Where the files are, whether or not the disk is connected.
    pub(crate) fn path(&self, part: Part) -> PathBuf {
        self.outside(part).cloned().unwrap_or_else(|| self.folder.join(part.name()))
    }

    /// Where the files are. Fails if that disk is not connected, instead of starting an empty folder.
    pub(crate) fn reach(&self, part: Part) -> Result<PathBuf, Error> {
        let path = self.path(part);
        if self.is_reachable(&path) {
            return Ok(path);
        }
        Err(Error::FolderMissing { folder: path.display().to_string() })
    }

    /// The trash for things of this part: on the same disk.
    pub(crate) fn trash_for(&self, part: Part) -> PathBuf {
        match self.outside(part) {
            Some(path) => path.join(SIDE_TRASH),
            None => self.folder.join("trash"),
        }
    }

    /// Every trash that can be reached now.
    pub(crate) fn trashes(&self) -> Vec<PathBuf> {
        let sides = Part::ALL.iter().filter_map(|&part| Some(self.reach(part).ok()?.join(SIDE_TRASH)));
        std::iter::once(self.folder.join("trash")).chain(sides).collect()
    }

    /// Whether the disk with this folder is connected.
    pub(crate) fn is_reachable(&self, path: &Path) -> bool {
        self.is_inside(path) || path.join(MARK).exists()
    }

    /// Whether this is a place in the Teseract folder itself.
    pub(crate) fn is_inside(&self, path: &Path) -> bool {
        Part::ALL.iter().any(|part| *path == self.folder.join(part.name()))
    }

    /// Whether there may be recordings that cannot be seen now.
    pub(crate) fn has_more_elsewhere(&self) -> bool {
        !self.file.given_up.is_empty() || !self.file.left.is_empty()
    }

    /// Whether this folder has held files of this part. Then what is in it is ours.
    pub(crate) fn is_ours(&self, path: &Path, part: Part) -> bool {
        self.is_inside(path)
            || fs::read(path.join(MARK)).is_ok_and(|name| name == part.name().as_bytes())
            || self.file.given_up.iter().chain(&self.file.left).any(|known| known == path)
    }

    /// From now on, `to` is what counts, and nothing in it is a leftover any more.
    pub(crate) fn set_place(&mut self, part: Part, to: &Path, this_move: Option<Uuid>) {
        let outside = (!self.is_inside(to)).then(|| to.to_path_buf());
        match part {
            Part::Recordings => self.file.recordings = outside,
            Part::Exports => self.file.exports = outside,
        }
        if !self.file.tell.contains(&part) {
            self.file.tell.push(part);
        }
        self.forget_given_up(to);
        self.file.left.retain(|path| path != to);
        self.file.moves.retain(|moving| {
            Some(moving.id) == this_move || !(moving.from == to || (moving.to == to && !moving.switched))
        });
    }

    /// The disk with this folder is not there, and the user goes on without it.
    pub(crate) fn give_up(&mut self, part: Part, folder: PathBuf) {
        self.forget_given_up(&folder);
        if part == Part::Exports {
            self.file.given_up_exports.push(folder.clone());
        }
        self.file.given_up.push(folder);
    }

    fn forget_given_up(&mut self, folder: &Path) {
        self.file.given_up.retain(|path| path != folder);
        self.file.given_up_exports.retain(|path| path != folder);
    }

    /// Folders the user went on without, and what was in them.
    pub(crate) fn given_up(&self) -> Vec<(Part, PathBuf)> {
        let part = |path| {
            if self.file.given_up_exports.contains(path) { Part::Exports } else { Part::Recordings }
        };
        self.file.given_up.iter().map(|path| (part(path), path.clone())).collect()
    }

    /// The last move to the present folder of this part, if its disk is gone but the originals are still here.
    pub(crate) fn way_back(&self, part: Part) -> Option<&Moving> {
        let place = self.path(part);
        let has_originals = |moving: &&Moving| {
            moving.part == part
                && moving.switched
                && moving.to == place
                && self.is_reachable(&moving.from)
                && has_things(&moving.from).unwrap_or(false)
        };
        if self.is_reachable(&place) { None } else { self.file.moves.iter().rev().find(has_originals) }
    }

    /// Folders with something in them that is not in the present ones.
    pub(crate) fn left_behind(&self) -> Vec<PathBuf> {
        let mut all = self.file.left.clone();
        for from in Part::ALL.iter().filter_map(|&part| Some(&self.way_back(part)?.from)) {
            if !all.contains(from) {
                all.push(from.clone());
            }
        }
        all
    }

    /// Finishes every move that switched and takes back every one that did not, as far as the disks are there.
    /// `just_failed` is a move of this program that did not get through: all on its list is surely its own.
    ///
    /// Nothing else may change the places meanwhile.
    pub(crate) fn repair(&mut self, just_failed: Option<Uuid>) -> Result<(), Error> {
        let before = self.file.clone();
        // Whoever calls this has just done that.
        self.file.tell.clear();
        for moving in std::mem::take(&mut self.file.moves) {
            let place = self.path(moving.part);
            let is_done = match moving.switched {
                // What was to go is what counts now.
                true if place == moving.from => true,
                false if place == moving.to => true,
                true => self.finish(&moving),
                false => moving::take_back(&moving, &place, just_failed == Some(moving.id)),
            };
            if !is_done {
                self.file.moves.push(moving);
            }
        }
        self.file.left.retain(|path| !path.is_dir() || has_things(path).unwrap_or(true));
        for path in Part::ALL.map(|part| self.path(part)) {
            self.remove_old_lists(&path);
        }
        if self.file == before { Ok(()) } else { self.save() }
    }

    /// Removes the originals of a move that switched. Returns whether nothing is left to do.
    fn finish(&mut self, moving: &Moving) -> bool {
        if !self.is_reachable(&moving.to) {
            return false;
        }
        let list = moving.list();
        match moving::read_list(&list) {
            Err(_) => return false,
            // An original that is not there may be on a disk that is away.
            Ok(Some(_)) if !moving.from.is_dir() && !self.is_inside(&moving.from) => return false,
            Ok(Some(lines)) => {
                match self.is_in_use(moving) {
                    Ok(true) => return true,
                    Ok(false) => {}
                    Err(_) => return false,
                }
                let copied = moving::copied(lines);
                let is_done = Originals { moving, copied: &copied }.remove().unwrap_or(false);
                if !is_done || files::remove(&list).is_err() {
                    return false;
                }
            }
            // It goes last, so all that could go is gone.
            Ok(None) => {}
        }
        if !moving.from.is_dir() {
            return true;
        }
        files::remove_temps(&moving.from);
        match has_things(&moving.from) {
            Err(_) => return false,
            // With its mark, so that it can be chosen again.
            Ok(true) if !self.file.left.contains(&moving.from) => self.file.left.push(moving.from.clone()),
            Ok(true) => {}
            Ok(false) => self.remove_folder(&moving.from),
        }
        true
    }

    /// Whether the old folder of a move is what counts now, or is the new one itself, by another path. Then there
    /// is nothing to clean up in it. An error if nobody can tell.
    fn is_in_use(&self, moving: &Moving) -> io::Result<bool> {
        if !moving.from.is_dir() {
            return Ok(false);
        }
        // The new folder has the list, so nothing needs to be put there.
        if files::has_below(&moving.from, files::name_of(&moving.list()))? {
            return Ok(true);
        }
        let mut places: Vec<_> = Part::ALL.map(|part| self.path(part)).into();
        places.retain(|place| *place != moving.to && place.is_dir());
        for place in &places {
            if files::is_within(place, &[&moving.from])? {
                return Ok(true);
            }
        }
        let all: Vec<&Path> = places.iter().chain([&moving.to]).map(PathBuf::as_path).collect();
        files::is_within(&moving.from, &all)
    }

    /// Removes a folder in which nothing is left, and with it the mark. If a move still has its list there, or
    /// if it is in use, it stays.
    fn remove_folder(&self, folder: &Path) {
        let is_used = Part::ALL.iter().any(|&part| self.path(part) == folder);
        let has_list = |all: &[PathBuf]| all.iter().any(|path| files::name_of(path).starts_with(LIST));
        if is_used || files::entries(folder).map_or(true, |all| has_list(&all)) {
            return;
        }
        let _ = files::remove(&folder.join(MARK));
        remove_if_bare(folder);
    }

    /// Removes lists of moves that nobody knows any more, such as from an earlier installation. Only the lists:
    /// what is on them may be all there is.
    fn remove_old_lists(&self, folder: &Path) {
        for path in files::entries(folder).unwrap_or_default() {
            let id = files::name_of(&path).strip_prefix(LIST).and_then(|id| id.parse::<Uuid>().ok());
            if id.is_some_and(|id| self.file.moves.iter().all(|moving| moving.id != id)) {
                let _ = files::remove(&path);
            }
        }
    }
}

/// The originals of a move that switched, and what its list says about them.
struct Originals<'a> {
    moving: &'a Moving,
    copied: &'a moving::Copied,
}

impl Originals<'_> {
    /// Removes what was copied. False if something that may go could not be removed.
    fn remove(&self) -> io::Result<bool> {
        let mut is_done = true;
        for path in files::entries(&self.moving.from)? {
            if is_sign(&path) || is_clutter(&path) {
                continue;
            }
            if files::name_of(&path) == SIDE_TRASH {
                for item in files::entries(&path)? {
                    is_done &= self.remove_whole(&item)?;
                }
                remove_if_bare(&path);
            } else if self.moving.part == Part::Recordings {
                is_done &= self.remove_whole(&path)?;
            } else {
                is_done &= self.remove_each(&path)?;
            }
        }
        Ok(is_done)
    }

    /// A recording goes at once or not at all, so that there is never half of one.
    fn remove_whole(&self, path: &Path) -> io::Result<bool> {
        if !self.is_copied(path)? {
            return Ok(true);
        }
        let temp = files::temp_in(&self.moving.from);
        if files::rename(path, &temp).is_err() {
            return Ok(false);
        }
        // What stays has a name that the next try removes.
        Ok(files::remove(&temp).is_ok())
    }

    fn remove_each(&self, path: &Path) -> io::Result<bool> {
        if !fs::symlink_metadata(path)?.is_dir() {
            return Ok(!self.is_copied(path)? || files::remove(path).is_ok());
        }
        let mut is_done = true;
        for path in files::entries(path)? {
            is_done &= self.remove_each(&path)?;
        }
        remove_if_bare(path);
        Ok(is_done)
    }

    /// Whether everything here is what was copied then, and the copy is there.
    fn is_copied(&self, path: &Path) -> io::Result<bool> {
        let Ok(below) = path.strip_prefix(&self.moving.from) else { return Ok(false) };
        let data = fs::symlink_metadata(path)?;
        if data.is_symlink() {
            // Only the link goes, not what it leads to.
            let mut behind =
                self.copied.range(below.to_path_buf()..).take_while(|(at, _)| at.starts_with(below));
            let there = |(from, (to, _)): (&PathBuf, &(PathBuf, _))| {
                let (from, to) = (self.moving.from.join(from), self.moving.to.join(to));
                // What the link leads to stays, but the link must not go if that is all there is.
                to.is_file() && !files::is_one_file(&from, &to).unwrap_or(false)
            };
            return Ok(behind.clone().next().is_some() && behind.all(there));
        }
        if data.is_dir() {
            for path in files::entries(path)? {
                if !self.is_copied(&path)? {
                    return Ok(false);
                }
            }
            return Ok(true);
        }
        if files::is_temp(path) || is_clutter(path) || self.can_be_missing(path) {
            return Ok(true);
        }
        let Some((to, state)) = self.copied.get(below) else { return Ok(false) };
        let to = self.moving.to.join(to);
        let Ok(copy) = fs::metadata(&to) else { return Ok(false) };
        if files::is_one_file(path, &to)? {
            return Ok(false);
        }
        // Names, markers and scenes may have changed since. Everything else stays as it was made.
        let may_change =
            self.moving.part == Part::Recordings && path.extension().is_some_and(|ext| ext == "json");
        Ok(moving::state_of(&data) == *state && (may_change || copy.len() == data.len()))
    }

    fn can_be_missing(&self, path: &Path) -> bool {
        self.moving.part == Part::Recordings && is_derived(path)
    }
}

/// Whether something is in this folder besides our own signs and what systems put there.
pub(crate) fn has_things(folder: &Path) -> io::Result<bool> {
    for path in files::entries(folder)? {
        let is_thing = if files::name_of(&path) == SIDE_TRASH {
            files::entries(&path)?.iter().any(|item| !is_clutter(item))
        } else {
            !is_sign(&path) && !is_clutter(&path)
        };
        if is_thing {
            return Ok(true);
        }
    }
    Ok(false)
}

/// Names that only we use: the mark, lists and unfinished files.
pub(crate) fn is_sign(path: &Path) -> bool {
    let name = files::name_of(path);
    name == MARK || name.starts_with(LIST) || files::is_temp(path)
}

/// Removes a folder in which there is nothing but what systems put there.
pub(crate) fn remove_if_bare(folder: &Path) {
    let Ok(all) = files::entries(folder) else { return };
    if all.iter().all(|path| is_clutter(path)) {
        all.iter().for_each(|path| drop(files::remove(path)));
        let _ = files::remove_empty_folder(folder);
    }
}

/// Files that systems put into folders by themselves.
pub(crate) fn is_clutter(path: &Path) -> bool {
    matches!(files::name_of(path), ".DS_Store" | "desktop.ini" | "Thumbs.db" | ".localized")
}
