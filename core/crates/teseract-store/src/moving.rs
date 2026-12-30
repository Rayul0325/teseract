//! Moving recordings or exports to another folder or disk. What happens after a stop is in `places.rs`.

use std::collections::{BTreeMap, BTreeSet};
use std::fs::{self, File};
use std::io::{self, ErrorKind};
use std::path::{Path, PathBuf};
use std::sync::atomic::Ordering;
use std::time::{Duration, SystemTime};

use serde::{Deserialize, Serialize};
use teseract_core::{Error, Text, Uuid, check_local};

use crate::files::{self, Access, failed};
use crate::jobs::UNFINISHED;
use crate::places::{MARK, Moving, Part, Places, SIDE_TRASH, has_things, is_clutter, is_sign};
use crate::recordings::is_derived;
use crate::{Shared, Store, lock, try_lock};

/// The list of a move begins with this, and then comes the number of the move.
pub(crate) const LIST: &str = ".teseract-copying-";

/// What a move did.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Moved {
    /// What had to stay in the old folder.
    pub left: Vec<Left>,
    /// Exports that got a number because the new folder had others with their names: before and after.
    pub renamed: Vec<(PathBuf, PathBuf)>,
}

/// Something that a move left where it was.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Left {
    /// The recording folder, trash item or export.
    pub path: PathBuf,
    /// Why it stayed.
    pub why: WhyLeft,
}

/// Why a move left something.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum WhyLeft {
    /// The disk cannot read all of it.
    Unreadable,
    /// The new folder has the same recording, but not with the same content.
    Different,
}

/// What a file looked like when it was copied: its size and time.
pub(crate) type State = (u64, Option<SystemTime>);

pub(crate) fn state_of(data: &fs::Metadata) -> State {
    // Times before 1970 cannot be written down.
    (data.len(), data.modified().ok().filter(|time| *time >= SystemTime::UNIX_EPOCH))
}

/// A line of a list, as JSON, so that any name fits. Paths are below the old and the new folder.
#[derive(Debug, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub(crate) enum Line {
    /// A folder, or a file with its original, that is about to be made.
    Make { to: PathBuf, from: Option<PathBuf> },
    /// The last one was really made. Until then, a file of this name with something in it may be the user's.
    Made,
    /// Written before the switch: this original is wholly and unchanged in the new folder.
    Copied { from: PathBuf, to: PathBuf, state: State },
}

/// Every original on a list, with its copy and its state then.
pub(crate) type Copied = BTreeMap<PathBuf, (PathBuf, State)>;

/// The lines of a list. `None` if there is no list. A line that was not written to its end does not count.
pub(crate) fn read_list(path: &Path) -> Result<Option<Vec<Line>>, Error> {
    let Some(bytes) = files::read(path)? else { return Ok(None) };
    let lines = bytes.split(|byte| *byte == b'\n');
    Ok(Some(lines.filter_map(|line| serde_json::from_slice(line).ok()).collect()))
}

pub(crate) fn copied(lines: Vec<Line>) -> Copied {
    let copied = |line| match line {
        Line::Copied { from, to, state } => Some((from, (to, state))),
        _ => None,
    };
    lines.into_iter().filter_map(copied).collect()
}

/// Removes what a move that did not switch made in the new folder, and nothing else. Returns whether nothing is
/// left to do. `is_sure` if this program just made it all; otherwise a copy goes only if there is an original in
/// the old folder or in `place`, the present one.
pub(crate) fn take_back(moving: &Moving, place: &Path, is_sure: bool) -> bool {
    let root = &moving.to;
    if !root.is_dir() {
        // Its disk may be away.
        return false;
    }
    let list = moving.list();
    let lines = match read_list(&list) {
        Err(_) => return false,
        Ok(None) => return true,
        Ok(Some(lines)) => lines,
    };
    if !is_sure && !moving.from.is_dir() && !place.is_dir() {
        return false;
    }
    // If the new folder is what counts now, by another path, nothing in it is a leftover.
    match files::has_below(place, files::name_of(&list)) {
        Ok(true) => return true,
        Err(error) if error.kind() != ErrorKind::NotFound => return false,
        _ => {}
    }
    let mut made: Vec<(PathBuf, Option<PathBuf>, bool)> = Vec::new();
    for line in lines {
        match line {
            Line::Make { to, from } => made.push((to, from, false)),
            Line::Made => made.iter_mut().rev().take(1).for_each(|(.., was_made)| *was_made = true),
            Line::Copied { .. } => {}
        }
    }
    let is_new = made.first().is_some_and(|(to, ..)| to.as_os_str().is_empty());
    let has_original = |from: &Path| moving.from.join(from).exists() || place.join(from).exists();
    let mut is_done = true;
    for (to, from, was_made) in made.iter().skip(usize::from(is_new)).rev() {
        let path = root.join(to);
        let Ok(data) = fs::symlink_metadata(&path) else { continue };
        if data.is_dir() {
            // Not empty if someone put a file there: then it stays.
            let _ = files::remove_empty_folder(&path);
            continue;
        }
        // The mark has a name nobody else uses.
        let is_ours = files::name_of(to) == MARK
            || ((*was_made || data.len() == 0)
                && (is_sure || from.as_ref().is_some_and(|from| has_original(from))));
        if data.is_file() && is_ours {
            is_done &= files::remove(&path).is_ok();
        }
    }
    if !is_done || files::remove(&list).is_err() {
        return false;
    }
    if is_new {
        let _ = files::remove_empty_folder(root);
    }
    true
}

/// The list of everything a move makes in the new folder, in the order it is made.
struct List {
    root: PathBuf,
    file: File,
}

impl List {
    /// Begins a list. The folder itself is in it if it was not there before. Fails with [`Overlaps`] if the new
    /// folder is one of `places` by another path, or if one lies in the other.
    fn begin(moving: &Moving, places: &[PathBuf]) -> io::Result<Self> {
        let is_new = !moving.to.exists();
        files::create_folder(&moving.to)?;
        let begin = || {
            let file = files::create_new(&moving.list(), Access::Normal)?;
            let mut list = Self { root: moving.to.clone(), file };
            if is_new {
                list.make(&moving.to, None)?;
            }
            let own = moving.list();
            for place in places.iter().filter(|place| place.is_dir()) {
                // If nothing can be put into the place, nothing in it can be removed either.
                if files::has_below(place, files::name_of(&own))?
                    || files::is_within(place, &[&moving.to]).unwrap_or(false)
                {
                    return Err(io::Error::other(Overlaps));
                }
            }
            Ok(list)
        };
        begin().inspect_err(|_| {
            // Nothing else was made yet.
            let _ = files::remove(&moving.list());
            if is_new {
                let _ = files::remove_empty_folder(&moving.to);
            }
        })
    }

    fn add(&mut self, line: &Line) -> io::Result<()> {
        let mut bytes = serde_json::to_vec(line).map_err(io::Error::other)?;
        bytes.push(b'\n');
        files::write_all(&mut self.file, &bytes)
    }

    fn make(&mut self, path: &Path, from: Option<PathBuf>) -> io::Result<()> {
        let to = path.strip_prefix(&self.root).unwrap_or(path).to_path_buf();
        self.add(&Line::Make { to, from })
    }

    /// Makes a folder if there is none.
    fn folder(&mut self, path: &Path) -> io::Result<()> {
        if path.is_dir() {
            return Ok(());
        }
        self.make(path, None)?;
        files::create_one_folder(path)
    }
}

/// A file that is in the new folder.
#[derive(Debug, Clone)]
struct Copy {
    to: PathBuf,
    state: State,
    /// False if the new folder had the same one already.
    is_ours: bool,
}

/// Such files change while others are copied: names, markers, scenes, cameras. They are copied again in the last
/// round whatever their size and time say, because some disks count time in steps of two seconds.
fn is_often_saved(path: &Path) -> bool {
    path.extension().is_some_and(|ext| ext.eq_ignore_ascii_case("json"))
}

/// Smaller files are simply copied again in the second round.
const SURE_SIZE: u64 = 1 << 20;

/// One move at work. It goes thing by thing: a recording, a trash item, an export.
struct Copying<'a> {
    shared: &'a Shared,
    moving: Moving,
    list: List,
    files: BTreeMap<PathBuf, Copy>,
    /// Every folder that was gone through, the outer ones first, with its place in the copy.
    folders: Vec<(PathBuf, PathBuf)>,
    /// Where each thing goes.
    things: BTreeMap<PathBuf, PathBuf>,
    /// Things the new folder had already, with the same content.
    known: BTreeSet<PathBuf>,
    left: Vec<Left>,
    /// Bytes copied so far, and bytes in all.
    done: u64,
    total: u64,
    progress: &'a mut dyn FnMut(u64, u64),
}

impl Copying<'_> {
    /// Copies everything that the new folder does not have yet.
    fn round(&mut self) -> io::Result<()> {
        let (from, to) = (self.moving.from.clone(), self.moving.to.clone());
        let mut things = Vec::new();
        for path in files::entries(&from)? {
            if is_sign(&path) {
                continue;
            }
            // What is in these has an id as its name, which nothing else has. So it keeps it.
            let name = files::name_of(&path).to_owned();
            if name != SIDE_TRASH && !(self.moving.part == Part::Exports && name == UNFINISHED) {
                things.push(path);
                continue;
            }
            let items = files::entries(&path)?;
            if !items.is_empty() {
                self.list.folder(&to.join(&name))?;
            }
            for item in items.iter().filter(|item| !is_sign(item)) {
                let target = to.join(&name).join(item.file_name().unwrap_or_default());
                self.thing(item, &target)?;
            }
        }
        if self.moving.part == Part::Recordings {
            for path in things {
                self.thing(&path, &to.join(path.file_name().unwrap_or_default()))?;
            }
        } else {
            self.exports(things, &to)?;
        }
        files::sync_folder(&to);
        Ok(())
    }

    /// Files that belong together have the same name before the last dot. If the new folder has others with one
    /// of their names, they get a number together, as new exports do.
    fn exports(&mut self, things: Vec<PathBuf>, to: &Path) -> io::Result<()> {
        let mut groups: BTreeMap<String, Vec<PathBuf>> = BTreeMap::new();
        for path in things {
            if let Some(target) = self.things.get(&path).cloned() {
                self.thing(&path, &target)?;
            } else if is_clutter(&path) {
                self.thing(&path, &to.join(path.file_name().unwrap_or_default()))?;
            } else {
                groups.entry(split_name(&path).0).or_default().push(path);
            }
        }
        for paths in groups.into_values() {
            let mut number = 1;
            loop {
                let targets: Vec<_> = paths.iter().map(|path| to.join(numbered(path, number))).collect();
                let mut fits = true;
                for (path, target) in paths.iter().zip(&targets) {
                    fits = fits && (!is_taken(target) || (number == 1 && self.is_same(path, target)?));
                }
                if fits {
                    for (path, target) in paths.iter().zip(&targets) {
                        self.thing(path, target)?;
                    }
                    break;
                }
                number += 1;
            }
        }
        Ok(())
    }

    /// Copies one thing, or makes sure that the new folder has the same. If neither can be, it is left.
    fn thing(&mut self, path: &Path, target: &Path) -> io::Result<()> {
        if self.left.iter().any(|left| left.path == path) {
            return Ok(());
        }
        let is_new = self.things.insert(path.to_path_buf(), target.to_path_buf()).is_none();
        if is_new && is_taken(target) {
            if is_clutter(path) {
                return Ok(());
            }
            // An export has a name nobody else had, or it is the same. If someone just took the name, the whole
            // move ends, so that files that belong together stay together.
            let is_export = self.moving.part == Part::Exports && path.parent() == Some(&*self.moving.from);
            if is_export && !self.files.keys().any(|known| known.starts_with(path)) {
                return Err(io::Error::new(ErrorKind::AlreadyExists, "someone else's file has this name"));
            }
            self.known.insert(path.to_path_buf());
        }
        let result = if self.known.contains(path) {
            self.is_same(path, target)
        } else {
            self.copy(path, target, 0).map(|()| true)
        };
        let why = match result {
            Ok(true) => return Ok(()),
            Ok(false) => WhyLeft::Different,
            Err(error) if files::is_unreadable(&error) && files::still_reads(&self.moving.from) => {
                WhyLeft::Unreadable
            }
            Err(error) => return Err(error),
        };
        self.forget(path)?;
        self.left.push(Left { path: path.to_path_buf(), why });
        Ok(())
    }

    /// Removes what was copied of a thing.
    fn forget(&mut self, path: &Path) -> io::Result<()> {
        let is_part = |other: &Path| other.starts_with(path);
        let gone: Vec<_> = self.files.keys().filter(|other| is_part(other)).cloned().collect();
        for path in gone {
            if let Some(copy) = self.files.remove(&path).filter(|copy| copy.is_ours) {
                files::remove(&copy.to)?;
            }
        }
        for (_, target) in self.folders.iter().rev().filter(|(from, _)| is_part(from)) {
            let _ = files::remove_empty_folder(target);
        }
        self.folders.retain(|(from, _)| !is_part(from));
        Ok(())
    }

    /// Whether the new folder has everything of this, with the same content. Notes the files if it does.
    fn is_same(&mut self, path: &Path, target: &Path) -> io::Result<bool> {
        let data = match fs::metadata(path) {
            Ok(data) => data,
            Err(error) if error.kind() == ErrorKind::NotFound => return Ok(false),
            Err(error) => return Err(files::unreadable(path)(error)),
        };
        if data.is_dir() {
            for path in files::entries(path).map_err(files::unreadable(path))? {
                if !self.is_same(&path, &target.join(path.file_name().unwrap_or_default()))? {
                    return Ok(false);
                }
            }
            return Ok(true);
        }
        if files::is_temp(path) || is_clutter(path) || self.can_be_missing(path) {
            return Ok(true);
        }
        let state = state_of(&data);
        let Ok(there) = fs::metadata(target) else { return Ok(false) };
        if !there.is_file() || there.len() != data.len() {
            return Ok(false);
        }
        let is_known = |copy: &Copy| {
            copy.state == state && copy.to == target && state.1.is_some() && !is_often_saved(path)
        };
        if !self.files.get(path).is_some_and(is_known) {
            let same = loop {
                match files::same_content(path, target, || self.may_go_on()) {
                    Err(error) if error.kind() == ErrorKind::WouldBlock => self.wait(),
                    done => break done?,
                }
            };
            if !same {
                return Ok(false);
            }
            self.files.insert(path.to_path_buf(), Copy { to: target.to_path_buf(), state, is_ours: false });
        }
        Ok(true)
    }

    fn copy(&mut self, path: &Path, target: &Path, depth: u32) -> io::Result<()> {
        if depth > 32 {
            return Err(io::Error::other("the folders go round in a circle"));
        }
        let is_link = match fs::symlink_metadata(path) {
            Ok(data) => data.is_symlink(),
            Err(error) if error.kind() == ErrorKind::NotFound => return Ok(()),
            Err(error) => return Err(files::unreadable(path)(error)),
        };
        // A link that leads nowhere is an error: a recording may be behind it, on a disk that is not there.
        let data = match fs::metadata(path) {
            Ok(data) => data,
            Err(error) if error.kind() == ErrorKind::NotFound && !is_link => return Ok(()),
            Err(error) if is_link => return Err(io::Error::new(error.kind(), Lost(path.to_path_buf()))),
            Err(error) => return Err(files::unreadable(path)(error)),
        };
        if data.is_dir() {
            self.list.folder(target)?;
            if !self.folders.iter().any(|(known, _)| known == path) {
                self.folders.push((path.to_path_buf(), target.to_path_buf()));
            }
            for path in files::entries(path).map_err(files::unreadable(path))? {
                if !files::is_temp(&path) {
                    self.copy(&path, &target.join(path.file_name().unwrap_or_default()), depth + 1)?;
                }
            }
            files::sync_folder(target);
            return Ok(());
        }
        let state = state_of(&data);
        let known = self.files.get(path);
        if known.is_none() && target.exists() {
            if is_clutter(target) {
                return Ok(());
            }
            return Err(io::Error::new(ErrorKind::AlreadyExists, "someone else's file has this name"));
        }
        let is_sure = data.len() >= SURE_SIZE && state.1.is_some() && !is_often_saved(path);
        let is_whole = || fs::metadata(target).is_ok_and(|copy| copy.len() == data.len());
        if is_sure && known.is_some_and(|copy| copy.state == state) && is_whole() {
            return Ok(());
        }
        match self.copy_file(path, target) {
            Ok(()) => {
                self.files
                    .insert(path.to_path_buf(), Copy { to: target.to_path_buf(), state, is_ours: true });
                Ok(())
            }
            // Restart points only save time. A recording goes without them rather than not at all.
            Err(error) if files::is_unreadable(&error) && self.can_be_missing(path) => {
                self.files.remove(path);
                if files::still_reads(&self.moving.from) { Ok(()) } else { Err(error) }
            }
            // Gone from the original meanwhile, and so from the copy.
            Err(error) if error.kind() == ErrorKind::NotFound && !path.exists() => {
                self.files.remove(path);
                Ok(())
            }
            Err(error) => Err(error),
        }
    }

    fn can_be_missing(&self, path: &Path) -> bool {
        self.moving.part == Part::Recordings && is_derived(path)
    }

    fn may_go_on(&self) -> io::Result<()> {
        if self.shared.holding.load(Ordering::SeqCst) > 0 {
            Err(ErrorKind::WouldBlock.into())
        } else {
            Ok(())
        }
    }

    fn wait(&self) {
        while self.shared.holding.load(Ordering::SeqCst) > 0 {
            std::thread::sleep(Duration::from_millis(1));
        }
    }

    /// Copies one file, from the beginning again if it had to be closed in between. If the original cannot be
    /// read or is gone, no copy stays.
    fn copy_file(&mut self, from: &Path, to: &Path) -> io::Result<()> {
        let before = self.done;
        self.list.make(to, from.strip_prefix(&self.moving.from).ok().map(Path::to_path_buf))?;
        let mut is_ours = self.files.contains_key(from);
        if is_ours {
            self.list.add(&Line::Made)?;
        }
        let mut tries = 0;
        loop {
            if is_ours {
                files::remove(to)?;
            }
            let result = files::copy_file(from, to, |bytes| {
                if !std::mem::replace(&mut is_ours, true) {
                    self.list.add(&Line::Made)?;
                }
                self.done += bytes;
                (self.progress)(self.done.min(self.total), self.total);
                self.may_go_on()
            });
            match result {
                Err(error) if error.kind() == ErrorKind::WouldBlock => {}
                // It may have been saved anew while it was copied.
                Err(error) if error.kind() == ErrorKind::InvalidData && tries < 5 => tries += 1,
                Err(error) => {
                    if is_ours && (files::is_unreadable(&error) || error.kind() == ErrorKind::NotFound) {
                        files::remove(to)?;
                    }
                    return Err(error);
                }
                Ok(()) => return Ok(()),
            }
            self.done = before;
            self.wait();
        }
    }

    /// Removes from the copy what is no longer in the original. Only if the old folder is surely there.
    fn remove_gone(&mut self) -> io::Result<()> {
        let gone: Vec<PathBuf> = self.files.keys().filter(|path| !path.exists()).cloned().collect();
        for path in gone {
            if let Some(copy) = self.files.remove(&path).filter(|copy| copy.is_ours) {
                files::remove(&copy.to)?;
            }
        }
        for (_, target) in self.folders.iter().rev().filter(|(from, _)| !from.exists()) {
            // Not empty if someone put a file there: then it stays.
            let _ = files::remove_empty_folder(target);
        }
        Ok(())
    }

    /// Writes down what may go from the old folder after the switch.
    fn note_copied(&mut self) -> io::Result<()> {
        let below = |path: &Path, root: &Path| path.strip_prefix(root).unwrap_or(path).to_path_buf();
        let mut bytes = Vec::new();
        for (path, copy) in &self.files {
            let (from, to) = (below(path, &self.moving.from), below(&copy.to, &self.moving.to));
            let line = Line::Copied { from, to, state: copy.state };
            serde_json::to_writer(&mut bytes, &line).map_err(io::Error::other)?;
            bytes.push(b'\n');
        }
        files::write_all(&mut self.list.file, &bytes)?;
        files::sync(&self.list.file)
    }

    fn report(self) -> Moved {
        let is_renamed = |(path, target): &(PathBuf, PathBuf)| path.file_name() != target.file_name();
        let left = self.left;
        let things = self.things.into_iter().filter(|(path, _)| left.iter().all(|left| left.path != *path));
        Moved { renamed: things.filter(is_renamed).collect(), left }
    }
}

/// The name before the last dot, and the rest. A folder has no such rest.
fn split_name(path: &Path) -> (String, String) {
    let name = path.file_name().unwrap_or_default().to_string_lossy();
    let rest = path.extension().filter(|_| !path.is_dir()).map(|ext| format!(".{}", ext.to_string_lossy()));
    let rest = rest.unwrap_or_default();
    (name.strip_suffix(rest.as_str()).unwrap_or(&name).to_owned(), rest)
}

/// `Intro.mp4`, `Intro-2.mp4`, `Intro-3.mp4`
fn numbered(path: &Path, number: u32) -> PathBuf {
    if number == 1 {
        return path.file_name().unwrap_or_default().into();
    }
    let (name, rest) = split_name(path);
    format!("{name}-{number}{rest}").into()
}

/// Whether something has this name already. An empty folder does not count.
fn is_taken(target: &Path) -> bool {
    match fs::symlink_metadata(target) {
        Ok(data) if data.is_dir() => {
            files::entries(target).map_or(true, |inside| inside.iter().any(|path| !is_clutter(path)))
        }
        Ok(_) => true,
        Err(error) => error.kind() != ErrorKind::NotFound,
    }
}

/// The new folder overlaps one that is in use. Carried in an error.
#[derive(Debug)]
struct Overlaps;

impl std::fmt::Display for Overlaps {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("the folders overlap")
    }
}

impl std::error::Error for Overlaps {}

/// The name of a link that leads nowhere, carried in an error.
#[derive(Debug)]
struct Lost(PathBuf);

impl std::fmt::Display for Lost {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{} leads nowhere", self.0.display())
    }
}

impl std::error::Error for Lost {}

/// Says what is wrong when files cannot be copied to `target`.
fn cannot_copy(target: &Path) -> impl FnOnce(io::Error) -> Error + '_ {
    move |error| {
        if let Some(Lost(link)) = error.get_ref().and_then(|inner| inner.downcast_ref::<Lost>()) {
            return Error::FolderMissing { folder: link.display().to_string() };
        }
        if error.kind() == ErrorKind::AlreadyExists { not_empty(target) } else { failed(target)(error) }
    }
}

/// See [`Shared::hold_copying`].
pub(crate) struct Hold<'a>(&'a Shared);

impl Drop for Hold<'_> {
    fn drop(&mut self) {
        self.0.holding.fetch_sub(1, Ordering::SeqCst);
    }
}

impl Shared {
    /// Windows does not rename a folder while a file in it is open. As long as this lives, a move to another
    /// disk keeps its files closed; it lets go within a moment, and `rename` tries that long.
    pub(crate) fn hold_copying(&self) -> Hold<'_> {
        self.holding.fetch_add(1, Ordering::SeqCst);
        Hold(self)
    }
}

impl Store {
    /// Where the files of this part are now.
    pub fn place(&self, part: Part) -> PathBuf {
        self.shared.places().path(part)
    }

    /// Parts whose folder in `settings.toml` is not where the files are, because someone wrote it by hand. Call
    /// [`Store::move_part`] with the path. `None` is the place inside the Teseract folder. A part whose disk is
    /// not connected is left out: nothing gives it up by itself.
    pub fn moves_to_do(&self) -> Result<Vec<(Part, Option<PathBuf>)>, Error> {
        let places = self.shared.places();
        let wishes =
            Part::ALL.into_iter().map(|part| Ok((part, self.shared.folder().folder_wish(part.setting())?)));
        let differs = |(part, wish): (Part, Option<Option<PathBuf>>)| {
            let wish = wish?;
            (places.reach(part).is_ok() && places.outside(part) != wish.as_ref()).then_some((part, wish))
        };
        Ok(wishes.collect::<Result<Vec<_>, Error>>()?.into_iter().filter_map(differs).collect())
    }

    /// Folders in which earlier moves left something that is not in the present ones, such as a recording that the
    /// disk could not read. Choosing such a folder again brings everything together.
    pub fn left_behind(&self) -> Vec<PathBuf> {
        self.shared.places().left_behind()
    }

    /// Folders that the user went on without because their disk was not connected, and what was in them. Nothing there
    /// is lost: choosing such a folder again, with its disk, brings everything together.
    pub fn given_up(&self) -> Vec<(Part, PathBuf)> {
        self.shared.places().given_up()
    }

    /// Moves recordings or exports to another folder and writes the setting. `None` brings them back into the
    /// Teseract folder. Takes as long as copying does; `progress` gets the bytes done and the bytes in all.
    ///
    /// `progress` must not delete or restore anything. Everything else keeps working meanwhile, except that a
    /// recording or an export in progress ends the move with an error and leaves all files where they were. What
    /// the user puts into either folder meanwhile stays there.
    ///
    /// A folder that already holds Teseract's files of this kind, such as from an earlier installation, is taken
    /// over, and the files from here join those there. Nothing there is written over: exports with a name that is
    /// taken get a number, and a recording that is there with other content is left where it was. So is one that
    /// the disk cannot read. The answer tells what was left, and [`Store::left_behind`] where.
    ///
    /// If the disk with the present folder is not connected, the new one begins empty; the old one can be chosen
    /// again when its disk is back. If the move to that disk was cut short and the originals are still here, they
    /// count again.
    pub fn move_part(
        &self,
        part: Part,
        to: Option<&Path>,
        mut progress: impl FnMut(u64, u64),
    ) -> Result<Moved, Error> {
        let Some(_one_move) = try_lock(&self.shared.moving) else {
            return Err(Error::invalid(
                Text::new("이미 저장 폴더를 옮기는 중이에요.", "A folder is being moved already."),
                Text::new("다 옮겨진 뒤 다시 해 주세요.", "Try again when it is done."),
            ));
        };
        to.map_or(Ok(()), check_local)?;
        let shared = &self.shared;
        shared.folder().check_settings()?;
        let inside = shared.folder().join(part.name());
        let to = to.filter(|to| !to.as_os_str().is_empty() && *to != inside);
        let target = to.map_or_else(|| inside.clone(), Path::to_path_buf);
        let setting = || self.write_folder_setting(part, to);
        shared.repair_moves(None);
        if shared.go_back(part, &target)? {
            let place = shared.places().outside(part).cloned();
            self.write_folder_setting(part, place.as_deref())?;
        }
        let places = shared.places();
        let from = places.path(part);
        if from == target {
            return setting().map(|()| Moved::default());
        }
        check_target(&target, &from, &places, to.is_some())?;
        if !places.is_ours(&target, part) && has_things(&target).map_err(failed(&target))? {
            return Err(not_empty(&target));
        }
        let is_lost = places.reach(part).is_err();
        let moving =
            Moving { id: Uuid::new_v4(), part, from: from.clone(), to: target.clone(), switched: false };
        let list = {
            let change = lock(&shared.change);
            shared.check_idle(part, is_lost)?;
            let mut places = places;
            if is_lost {
                give_up(part, &from, &target, &mut places)?;
                shared.set_places(places);
                drop(change);
                let result = setting().map(|()| Moved::default());
                shared.repair_moves(None);
                return result;
            }
            // One to the same folder that was never begun there.
            places.file.moves.retain(|other| other.switched || other.to != target || target.is_dir());
            places.file.moves.push(moving.clone());
            places.save()?;
            shared.set_places(places.clone());
            match List::begin(&moving, &Part::ALL.map(|part| places.path(part))) {
                Ok(list) => list,
                Err(error) => {
                    places.file.moves.pop();
                    shared.set_places(places.clone());
                    places.save()?;
                    if error.get_ref().is_some_and(|inner| inner.is::<Overlaps>()) {
                        return Err(overlaps(&target));
                    }
                    return Err(cannot_write(&target, failed(&target)(error)));
                }
            }
        };
        let id = moving.id;
        let copying = Copying {
            shared,
            moving,
            list,
            files: BTreeMap::new(),
            folders: Vec::new(),
            things: BTreeMap::new(),
            known: BTreeSet::new(),
            left: Vec::new(),
            done: 0,
            total: files::size_of(&from),
            progress: &mut progress,
        };
        let moved = self.copy_and_switch(copying);
        // The setting follows before anything else: if the program stops here, the next start does the same.
        let result = moved.and_then(|moved| setting().map(|()| moved));
        shared.repair_moves(Some(id));
        result
    }

    fn copy_and_switch(&self, mut copying: Copying<'_>) -> Result<Moved, Error> {
        let shared = &self.shared;
        let Moving { id, part, from, to, .. } = copying.moving.clone();
        copying.round().map_err(cannot_copy(&to))?;

        // Nothing changes from here to the switch, so the second round catches what changed during the first.
        let _change = lock(&shared.change);
        shared.check_idle(part, false)?;
        copying.round().map_err(cannot_copy(&to))?;
        // If the old disk was pulled out meanwhile, everything on it looks deleted.
        let mut places = shared.places();
        places.reach(part)?;
        copying.remove_gone().map_err(failed(&to))?;
        places.reach(part)?;
        let mark = to.join(MARK);
        if !places.is_inside(&to) && !mark.exists() {
            copying.list.make(&mark, None).map_err(failed(&to))?;
            // Not under another name first: whatever is in it, by its name it is ours.
            let write = || {
                let mut file = files::create_new(&mark, Access::Normal)?;
                files::write_all(&mut file, part.name().as_bytes())?;
                files::sync(&file)
            };
            write().map_err(failed(&mark))?;
        }
        copying.note_copied().map_err(failed(&to))?;
        places.set_place(part, &to, Some(id));
        for moving in places.file.moves.iter_mut().filter(|moving| moving.id == id) {
            moving.switched = true;
        }
        // Until the cleaning is done, this folder may hold the only readable part of something.
        if !copying.left.is_empty() && !places.file.left.contains(&from) {
            places.file.left.push(from);
        }
        places.save()?;
        shared.set_places(places);
        Ok(copying.report())
    }

    fn write_folder_setting(&self, part: Part, to: Option<&Path>) -> Result<(), Error> {
        let _settings = lock(&self.shared.settings);
        let value = to.map(|path| path.display().to_string());
        self.shared.folder().write_setting(part.setting(), &value.into()).map(|_| ())
    }
}

/// Goes on in another folder without the files of the present one, whose disk is not there.
fn give_up(part: Part, from: &Path, target: &Path, places: &mut Places) -> Result<(), Error> {
    files::create_folder(target).map_err(|error| cannot_write(target, failed(target)(error)))?;
    if !places.is_inside(target) {
        files::replace(&target.join(MARK), part.name().as_bytes(), Access::Normal)
            .map_err(|error| cannot_write(target, error))?;
    }
    places.set_place(part, target, None);
    places.give_up(part, from.to_path_buf());
    places.save()
}

impl Shared {
    /// Puts right what earlier moves left undone, if their disks are there now. What cannot be done waits for the
    /// next time.
    pub(crate) fn repair_moves(&self, just_failed: Option<Uuid>) {
        let _change = lock(&self.change);
        let _still = self.hold_copying();
        let mut places = self.places();
        // If it cannot be written down, the next start finds the same and comes to the same end.
        let _ = places.repair(just_failed);
        self.set_places(places);
    }

    /// If the disk with this part is gone, but the originals of the move there still are, they count again. The
    /// disk is remembered as given up, unless it is the one the user wants. Returns whether that was so.
    fn go_back(&self, part: Part, target: &Path) -> Result<bool, Error> {
        let _change = lock(&self.change);
        let mut places = self.places();
        let Some(way) = places.way_back(part).cloned().filter(|way| way.to != target) else {
            return Ok(false);
        };
        self.check_idle(part, true)?;
        places.set_place(part, &way.from, None);
        places.give_up(part, way.to);
        places.save()?;
        self.set_places(places);
        Ok(true)
    }
}

impl Shared {
    /// A part in use cannot be moved. If its disk is gone, only what this core is doing right now counts.
    fn check_idle(&self, part: Part, is_lost: bool) -> Result<(), Error> {
        match part {
            Part::Recordings if is_lost => match lock(&self.active).keys().next() {
                Some(id) => Err(Error::RecordingActive { name: id.to_string() }),
                None => Ok(()),
            },
            Part::Recordings if let Some(id) = lock(&self.aside).iter().next() => {
                Err(Error::RecordingActive { name: id.to_string() })
            }
            Part::Recordings => match self.unfinished()?.first() {
                Some(info) => Err(Error::RecordingActive { name: info.name.clone() }),
                None => Ok(()),
            },
            Part::Exports if *lock(&self.exporting) > 0 => Err(Error::invalid(
                Text::new(
                    "영상을 내보내는 중이라 저장 폴더를 옮길 수 없어요.",
                    "The folder cannot be moved while something is being exported.",
                ),
                Text::new("다 내보낸 뒤 다시 해 주세요.", "Try again when the export is done."),
            )),
            Part::Exports => Ok(()),
        }
    }
}

fn bad_target(target: &Path, ko: &str, en: &str) -> Error {
    let place = target.display();
    Error::invalid(
        Text::new(format!("{ko} ({place})."), format!("{en} ({place}).")),
        Text::new("비어 있는 다른 폴더를 골라 주세요.", "Choose another folder that is empty."),
    )
}

fn overlaps(target: &Path) -> Error {
    bad_target(target, "Teseract가 이미 쓰는 폴더와 겹쳐요", "This overlaps a folder Teseract already uses")
}

/// What can be seen from the paths alone. [`List::begin`] looks closer.
fn check_target(target: &Path, from: &Path, places: &Places, outside: bool) -> Result<(), Error> {
    let bad = |ko: &str, en: &str| Err(bad_target(target, ko, en));
    if !target.is_absolute() {
        let place = target.display();
        return Err(Error::invalid(
            Text::new(
                format!("폴더의 전체 경로가 아니에요 ({place})."),
                format!("This is not the full path of a folder ({place})."),
            ),
            Text::new(
                "폴더를 직접 고르거나, 드라이브나 맨 위 폴더부터 끝까지 적어 주세요.",
                "Choose the folder, or write all of the path, from the drive or the top folder on.",
            ),
        ));
    }
    if target.exists() && !target.is_dir() {
        return bad("폴더가 아니라 파일이에요", "This is a file, not a folder");
    }
    // The nearest folder that exists decides, so that links and short names are seen through.
    let real = |path: &Path| {
        let there = path.ancestors().find(|path| path.exists()).unwrap_or(path);
        let rest = path.strip_prefix(there).unwrap_or(path);
        there.canonicalize().unwrap_or_else(|_| there.to_path_buf()).join(rest)
    };
    let (new, root) = (real(target), real(places.folder.path()));
    let others = Part::ALL.map(|part| real(&places.path(part)));
    let inside_teseract = outside && (new.starts_with(&root) || root.starts_with(&new));
    let is_used = others.iter().chain([&real(from)]).any(|old| new.starts_with(old) || old.starts_with(&new));
    if inside_teseract || is_used {
        return Err(overlaps(target));
    }
    Ok(())
}

fn not_empty(target: &Path) -> Error {
    let place = target.display();
    Error::invalid(
        Text::new(
            format!("이 폴더에는 이미 다른 것이 있어요 ({place})."),
            format!("There is already something in this folder ({place})."),
        ),
        Text::new(
            "빈 폴더를 고르거나, 이 폴더 안에 새 폴더를 만들어 골라 주세요.",
            "Choose an empty folder, or make a new one inside it and choose that.",
        ),
    )
}

/// A folder that cannot be written is a wrong choice, not a mistake in Teseract.
fn cannot_write(target: &Path, error: Error) -> Error {
    if matches!(error, Error::DiskFull { .. }) {
        return error;
    }
    let place = target.display();
    Error::invalid(
        Text::new(
            format!("이 폴더에 파일을 만들 수 없어요 ({place})."),
            format!("Files cannot be made in this folder ({place})."),
        ),
        Text::new(
            "디스크가 연결되어 있는지 보거나, 다른 폴더를 골라 주세요.",
            "Check that the disk is connected, or choose another folder.",
        ),
    )
}
