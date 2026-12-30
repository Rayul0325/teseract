//! The trash. An item is a folder with `item.json` and the thing itself. The thing goes in and out in one step
//! (a rename), so after a crash it is either here or there. A folder without the thing is a leftover.

use std::collections::HashSet;
use std::fs;
use std::io::ErrorKind;
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};
use teseract_core::{Error, Item, RecordingId, RecordingState, SceneId, Text, Timestamp, TrashItemId};

use crate::files::{self, Access, failed};
use crate::folder::{read_json, write_json};
use crate::places::Part;
use crate::recordings::{is_unfinished, no_recording, read_info, recording_folders, write_info};
use crate::scenes::{free_scene, read_scene, scene_path};
use crate::{Listing, Shared, Store, lock};

pub(crate) const RECORDING: &str = "recording";
const SCENE: &str = "scene.json";
const FILES: &str = "files";
const ITEM: &str = "item.json";

/// What kind of thing was deleted.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum TrashKind {
    /// A recording with its scenes.
    Recording,
    /// One scene.
    Scene,
    /// Exported files that belong together.
    Export,
}

/// One thing in the trash.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct TrashItem {
    /// For `trash_restore`.
    pub id: TrashItemId,
    /// What it is.
    pub kind: TrashKind,
    /// The name people see.
    pub name: String,
    /// When it was deleted.
    pub deleted_at: Timestamp,
    /// The recording, or the recording of the scene.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub recording_id: Option<RecordingId>,
    /// The scene.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub scene_id: Option<SceneId>,
    /// Where exported files were, below the exports folder.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub files: Vec<PathBuf>,
}

impl TrashItem {
    fn new(kind: TrashKind, name: String) -> Self {
        let (id, deleted_at) = (TrashItemId::random(), Timestamp::now());
        Self { id, kind, name, deleted_at, recording_id: None, scene_id: None, files: Vec::new() }
    }
}

/// Whether some thing is still in this item folder, whatever its `item.json` says. An error if nobody can tell:
/// then nothing may be removed.
fn holds_something(folder: &Path) -> Result<bool, Error> {
    let look = || {
        Ok(files::has_name(&folder.join(RECORDING))?
            || files::has_name(&folder.join(SCENE))?
            || !files::entries(&folder.join(FILES))?.is_empty())
    };
    look().map_err(failed(folder))
}

/// What came back from the trash.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Restored {
    /// The item asked for, and before it the recording of a scene if that was in the trash too.
    pub items: Vec<TrashItem>,
    /// Exported files, where they are now. A name that was taken meanwhile got a number.
    pub files: Vec<PathBuf>,
}

/// What `trash_empty` removed for good.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
#[allow(missing_docs)]
pub struct Emptied {
    pub items: u64,
    pub bytes: u64,
    /// Items that are still there: another program uses them, or they came after the person was asked.
    pub left: u64,
}

/// What is in the trash, for the question before it is emptied. Items that cannot be read are there too.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[allow(missing_docs)]
pub struct Held {
    pub ids: Vec<TrashItemId>,
    /// How many of the items are recordings.
    pub recordings: u64,
    pub bytes: u64,
}

/// The item that an item folder is, or `None` for any other folder, such as one that is being removed for good.
fn id_of(folder: &Path) -> Option<TrashItemId> {
    files::name_of(folder).parse().ok()
}

/// Item folders, each with what its `item.json` says.
type ItemFolders = Vec<(PathBuf, Result<TrashItem, Error>)>;

/// Removes an item folder, but only if there is surely nothing in it any more.
fn discard_empty(folder: &Path) -> Result<(), Error> {
    if holds_something(folder)? { Ok(()) } else { discard(folder) }
}

/// Makes something in the trash disappear at once, and then removes what was in it.
fn discard(folder: &Path) -> Result<(), Error> {
    let temp = files::temp_in(folder.parent().unwrap_or(folder));
    files::rename(folder, &temp).and_then(|()| files::remove(&temp)).map_err(failed(folder))
}

impl Shared {
    /// Every item in every trash that can be reached, with its folder.
    fn trash_items(&self) -> Result<ItemFolders, Error> {
        let mut all = Vec::new();
        for trash in self.places().trashes() {
            for folder in files::entries(&trash).map_err(failed(&trash))? {
                if id_of(&folder).is_none() {
                    continue;
                }
                match read_json::<TrashItem>(&folder.join(ITEM)).transpose() {
                    Some(item) => all.push((folder, item)),
                    None => all.push((folder.clone(), Err(failed(&folder)(ErrorKind::NotFound.into())))),
                }
            }
        }
        Ok(all)
    }

    /// Items that cannot be read are passed over.
    fn find_trash(&self, wanted: impl Fn(&TrashItem) -> bool) -> Result<Option<(PathBuf, TrashItem)>, Error> {
        let items = self.trash_items()?.into_iter();
        let mut items = items.filter_map(|(folder, item)| Some((folder, item.ok()?)));
        Ok(items.find(|(folder, item)| wanted(item) && holds_something(folder).unwrap_or(true)))
    }

    /// One item with something in it. `None` only if it is surely not there; if it cannot be read, that is an
    /// error.
    fn trash_item(&self, id: TrashItemId) -> Result<Option<(PathBuf, TrashItem)>, Error> {
        for trash in self.places().trashes() {
            let folder = trash.join(id.to_string());
            if let Some(item) = read_json::<TrashItem>(&folder.join(ITEM))?
                && holds_something(&folder)?
            {
                return Ok(Some((folder, item)));
            }
        }
        Ok(None)
    }

    /// The same, but waits until nothing is being moved, so that an item on its way is not missed.
    fn look_in_trash(
        &self,
        wanted: impl Fn(&TrashItem) -> bool,
    ) -> Result<Option<(PathBuf, TrashItem)>, Error> {
        let _change = lock(&self.change);
        self.find_trash(wanted)
    }

    fn is_recording_there(&self, id: RecordingId) -> Result<bool, Error> {
        let _change = lock(&self.change);
        Ok(self.places().reach(Part::Recordings)?.join(id.to_string()).exists())
    }

    pub(crate) fn state_in_trash(&self, id: RecordingId) -> Result<Option<RecordingState>, Error> {
        for (folder, item) in self.trash_items()? {
            // The recording knows its id even if the item cannot be read.
            let is_it = match item {
                Ok(item) => item.kind == TrashKind::Recording && item.recording_id == Some(id),
                Err(_) => {
                    read_info(&folder.join(RECORDING)).is_ok_and(|info| info.is_some_and(|f| f.info.id == id))
                }
            };
            if is_it && let Some(file) = read_info(&folder.join(RECORDING))? {
                return Ok(Some(file.info.state));
            }
        }
        Ok(None)
    }

    /// Puts things into a new item. Each pair is where something is and its name in the item.
    fn put_in_trash(
        &self,
        part: Part,
        item: TrashItem,
        things: &[(PathBuf, PathBuf)],
    ) -> Result<TrashItem, Error> {
        let _still = self.hold_copying();
        let folder = self.places().trash_for(part).join(item.id.to_string());
        let put = || {
            files::create_folder(&folder).map_err(failed(&folder))?;
            write_json(&folder.join(ITEM), &item, Access::Normal)?;
            for (from, name) in things {
                let to = folder.join(name);
                if let Some(parent) = to.parent() {
                    files::create_folder(parent).map_err(failed(parent))?;
                }
                files::rename(from, &to).map_err(failed(from))?;
            }
            Ok(())
        };
        match put() {
            Ok(()) => Ok(item),
            Err(error) => {
                let _ = discard_empty(&folder);
                Err(error)
            }
        }
    }

    pub(crate) fn trash_recording(&self, id: RecordingId) -> Result<TrashItem, Error> {
        let _change = lock(&self.change);
        let info = self.info_file(id)?.info;
        if is_unfinished(info.state) {
            return Err(Error::RecordingActive { name: info.name });
        }
        let mut item = TrashItem::new(TrashKind::Recording, info.name);
        item.recording_id = Some(id);
        self.put_in_trash(Part::Recordings, item, &[(self.recording_folder(id), RECORDING.into())])
    }

    /// After a crash: removes leftovers, and finishes cancelling recordings.
    pub(crate) fn repair_trash(&self) -> Result<(), Error> {
        for (folder, item) in self.trash_items()? {
            let Ok(item) = item else {
                // It stopped before the item was written, so nothing was moved in yet.
                if files::entries(&folder)
                    .is_ok_and(|inside| inside.iter().all(|path| files::name_of(path).starts_with('.')))
                {
                    let _ = discard(&folder);
                }
                continue;
            };
            // It came back from another disk, and only the original was left to remove. That goes only if what is
            // there is the same, byte by byte: it may also be another one with this id, such as from a backup.
            let (name, back) = match (item.kind, item.recording_id, item.scene_id) {
                (TrashKind::Recording, Some(id), _) => (RECORDING, Some(self.recording_folder(id))),
                (TrashKind::Scene, _, Some(id)) => {
                    (SCENE, self.folder_of_scene(id).ok().map(|folder| scene_path(&folder, id)))
                }
                _ => (FILES, None),
            };
            let thing = folder.join(name);
            if back.is_some_and(|back| back.exists() && files::is_in(&thing, &back).unwrap_or(false)) {
                let _ = discard(&thing);
            }
            let _ = discard_empty(&folder);
        }
        let Ok(place) = self.places().reach(Part::Recordings) else { return Ok(()) };
        for folder in recording_folders(&place)? {
            if let Ok(Some(file)) = read_info(&folder)
                && file.info.state == RecordingState::Cancelled
            {
                // If it cannot move now, `Store::recordings` tries again.
                let _ = self.trash_recording(file.info.id);
            }
        }
        Ok(())
    }

    /// Brings one thing of an item back to the place that `to` names, and answers with that place.
    ///
    /// Both places are looked up only when nothing else can change, because the folder may just be moving to
    /// another disk. From one disk to another a thing is copied and compared first. That can take long, so
    /// nobody has to wait for it; if the places are others afterwards, it begins anew.
    fn bring_back(
        &self,
        id: TrashItemId,
        name: &Path,
        to: impl Fn(&Self, &Path) -> Result<PathBuf, Error>,
    ) -> Result<PathBuf, Error> {
        let find = || {
            let gone = || Error::NotFound { what: Item::TrashItem, id: id.to_string() };
            let thing = self.trash_item(id)?.ok_or_else(gone)?.0.join(name);
            if !files::has_name(&thing).map_err(failed(&thing))? {
                return Err(gone());
            }
            to(self, &thing).map(|target| (thing, target))
        };
        let is_free = |target: &Path| {
            // What only takes the name may go. Windows does not put a folder over an empty one.
            let _ = files::remove_if_empty(target);
            if fs::symlink_metadata(target).is_ok() {
                return Err(Error::internal(format!("{} is already there", target.display())));
            }
            Ok(())
        };
        loop {
            let (thing, target) = {
                let _change = lock(&self.change);
                let _still = self.hold_copying();
                let (thing, target) = find()?;
                is_free(&target)?;
                match files::rename_across(&thing, &target) {
                    Ok(()) => return Ok(target),
                    Err(error) if error.kind() == ErrorKind::CrossesDevices => (thing, target),
                    Err(error) => return Err(failed(&thing)(error)),
                }
            };
            let temp = files::temp_in(target.parent().unwrap_or(&target));
            let copied = if thing.is_dir() {
                files::copy_folder(&thing, &temp)
            } else {
                files::copy_file(&thing, &temp, |_| Ok(()))
            };
            let _change = lock(&self.change);
            let _still = self.hold_copying();
            let finish = || {
                let (thing_now, target_now) = find()?;
                if thing_now != thing || target_now.parent() != target.parent() {
                    let _ = files::remove_if_empty(&target_now);
                    return Ok(None);
                }
                copied.map_err(failed(&temp))?;
                is_free(&target_now)?;
                files::rename(&temp, &target_now).map_err(failed(&target_now))?;
                // It is back. If the original cannot go now, the next start finds that it is the same.
                let _ = discard(&thing);
                Ok(Some(target_now))
            };
            let result = finish();
            if !matches!(result, Ok(Some(_))) {
                let _ = files::remove(&temp);
            }
            if let Some(target) = result? {
                return Ok(target);
            }
        }
    }

    /// Removes an item if its things are all back. If something is left in it, or if nobody can tell, it stays.
    fn drop_item(&self, id: TrashItemId) {
        let _change = lock(&self.change);
        let _still = self.hold_copying();
        for trash in self.places().trashes() {
            let folder = trash.join(id.to_string());
            if folder.exists() {
                let _ = discard_empty(&folder);
            }
        }
    }

    fn restore_recording(&self, id: TrashItemId) -> Result<(), Error> {
        self.bring_back(id, Path::new(RECORDING), |shared, thing| {
            let missing = || Error::NotFound { what: Item::TrashItem, id: id.to_string() };
            let mut file = read_info(thing)?.ok_or_else(missing)?;
            if file.info.state == RecordingState::Cancelled {
                file.info.state = RecordingState::Finished;
                write_info(thing, &file)?;
            }
            files::entries(&thing.join("scenes"))
                .unwrap_or_default()
                .iter()
                .for_each(|path| free_scene(path));
            Ok(shared.places().reach(Part::Recordings)?.join(file.info.id.to_string()))
        })?;
        self.drop_item(id);
        Ok(())
    }
}

impl Store {
    /// Moves a recording with its scenes to the trash. Fails with `recording_active` until it has ended.
    pub fn trash_recording(&self, id: RecordingId) -> Result<TrashItem, Error> {
        self.shared.trash_recording(id)
    }

    /// Moves one scene to the trash.
    pub fn trash_scene(&self, id: SceneId) -> Result<TrashItem, Error> {
        let _change = lock(&self.shared.change);
        let path = scene_path(&self.shared.folder_of_scene(id)?, id);
        let scene = read_scene(&path)?.ok_or(Error::NotFound { what: Item::Scene, id: id.to_string() })?;
        let mut item = TrashItem::new(TrashKind::Scene, scene.name);
        item.recording_id = Some(scene.recording_id);
        item.scene_id = Some(id);
        self.shared.put_in_trash(Part::Recordings, item, &[(path, SCENE.into())])
    }

    /// Moves the files of one export to the trash as one item. Files that are not there any more are left out;
    /// files outside the exports folder are refused.
    pub fn trash_export(&self, name: &str, paths: &[PathBuf]) -> Result<TrashItem, Error> {
        let _change = lock(&self.shared.change);
        let place = self.shared.places().reach(Part::Exports)?;
        let mut item = TrashItem::new(TrashKind::Export, name.to_owned());
        let mut things = Vec::new();
        for path in paths {
            let below = path.strip_prefix(&place).ok().filter(|below| {
                let mut parts = below.components().peekable();
                parts.peek().is_some() && parts.all(|part| matches!(part, std::path::Component::Normal(_)))
            });
            let Some(below) = below else {
                return Err(Error::invalid(
                    Text::new(
                        format!("내보낸 파일이 있는 폴더 밖의 파일이에요 ({}).", path.display()),
                        format!("This file is outside of the exports folder ({}).", path.display()),
                    ),
                    Text::new(
                        "이 파일은 파일 관리자에서 직접 지워 주세요.",
                        "Delete this file yourself in your file manager.",
                    ),
                ));
            };
            if path.exists() {
                things.push((path.clone(), Path::new(FILES).join(item.files.len().to_string())));
                item.files.push(below.to_path_buf());
            }
        }
        if things.is_empty() {
            return Err(Error::NotFound { what: Item::ExportJob, id: name.to_owned() });
        }
        self.shared.put_in_trash(Part::Exports, item, &things)
    }

    /// What is in the trash, latest first: `trash_list`.
    pub fn trash(&self) -> Result<Listing<TrashItem>, Error> {
        let mut found = Listing::default();
        for (folder, item) in self.shared.trash_items()? {
            match item {
                Ok(item) => match holds_something(&folder) {
                    Ok(true) => found.items.push(item),
                    Ok(false) => {}
                    Err(error) => found.problems.push(error),
                },
                Err(error) => found.problems.push(error),
            }
        }
        found.items.sort_by_key(|item| std::cmp::Reverse(item.deleted_at));
        Ok(found)
    }

    /// What is in the trash. A person sees it before they empty it.
    pub fn held_in_trash(&self) -> Result<Held, Error> {
        let items = {
            // Nothing is half in or half out while this is held.
            let _change = lock(&self.shared.change);
            self.shared.trash_items()?
        };
        let mut held = Held::default();
        for (folder, item) in items {
            let Some(id) = id_of(&folder).filter(|_| holds_something(&folder).unwrap_or(true)) else {
                continue;
            };
            held.ids.push(id);
            // The folder tells it too, if the item cannot be read.
            let is_recording = match item {
                Ok(item) => item.kind == TrashKind::Recording,
                Err(_) => folder.join(RECORDING).exists(),
            };
            held.recordings += u64::from(is_recording);
            held.bytes += files::size_of(&folder);
        }
        Ok(held)
    }

    /// Brings something back: `trash_restore`. A cancelled recording comes back as a finished one. A scene brings
    /// its recording along if that is in the trash too.
    pub fn restore(&self, id: TrashItemId) -> Result<Restored, Error> {
        let missing = || Error::NotFound { what: Item::TrashItem, id: id.to_string() };
        let (_, item) = {
            let _change = lock(&self.shared.change);
            self.shared.trash_item(id)?.ok_or_else(missing)?
        };
        let mut restored = Restored::default();
        match (item.kind, item.recording_id, item.scene_id) {
            (TrashKind::Recording, ..) => self.shared.restore_recording(id)?,
            (TrashKind::Scene, Some(recording), Some(scene)) => {
                if !self.shared.is_recording_there(recording)? {
                    let is_recording = |other: &TrashItem| {
                        other.kind == TrashKind::Recording && other.recording_id == Some(recording)
                    };
                    let found = self.shared.look_in_trash(is_recording)?;
                    let (_, item) = found.ok_or_else(|| no_recording(recording))?;
                    self.shared.restore_recording(item.id)?;
                    restored.items.push(item);
                }
                self.shared.bring_back(id, Path::new(SCENE), |shared, thing| {
                    free_scene(thing);
                    let folder = shared.places().reach(Part::Recordings)?.join(recording.to_string());
                    if folder.exists() {
                        Ok(scene_path(&folder, scene))
                    } else {
                        Err(no_recording(recording))
                    }
                })?;
                self.shared.drop_item(id);
            }
            (TrashKind::Scene, ..) => return Err(missing()),
            (TrashKind::Export, ..) => {
                for (index, below) in item.files.iter().enumerate() {
                    let name = Path::new(FILES).join(index.to_string());
                    let result = self.shared.bring_back(id, &name, |shared, thing| {
                        let place = shared.places().reach(Part::Exports)?;
                        crate::exports::free_place(&place.join(below), thing.is_dir())
                    });
                    match result {
                        Ok(place) => restored.files.push(place),
                        // It is surely not there: it came back in an earlier try that was cut short.
                        Err(Error::NotFound { what: Item::TrashItem, .. }) => {}
                        Err(error) => return Err(error),
                    }
                }
                if restored.files.is_empty() {
                    return Err(missing());
                }
                self.shared.drop_item(id);
            }
        }
        restored.items.push(item);
        Ok(restored)
    }

    /// The recordings that are in the trash and nowhere else. One that came back from another disk can be in both places, if
    /// that disk did not let go of the original.
    pub fn trashed_recordings(&self) -> Result<Vec<RecordingId>, Error> {
        let mut found = Vec::new();
        for item in self.trash()?.items {
            if let (TrashKind::Recording, Some(id)) = (item.kind, item.recording_id)
                && !self.shared.is_recording_there(id)?
            {
                found.push(id);
            }
        }
        Ok(found)
    }

    /// Removes everything in the trash for good, and the resource packs and pictures that nothing needs any
    /// more. There is no way back.
    pub fn empty_trash(&self) -> Result<Emptied, Error> {
        self.empty(None)
    }

    /// The same, but only these items go, which a person has seen in [`Store::held_in_trash`]. What came later stays, and
    /// what they brought back in the meantime is not touched.
    pub fn empty_trash_of(&self, shown: &[TrashItemId]) -> Result<Emptied, Error> {
        self.empty(Some(shown))
    }

    fn empty(&self, shown: Option<&[TrashItemId]>) -> Result<Emptied, Error> {
        let mut emptied = Emptied::default();
        let mut doomed = Vec::new();
        {
            let _change = lock(&self.shared.change);
            let _still = self.shared.hold_copying();
            for (folder, _) in self.shared.trash_items()? {
                let was_shown = |shown: &[TrashItemId]| id_of(&folder).is_some_and(|id| shown.contains(&id));
                if !shown.is_none_or(was_shown) {
                    emptied.left += u64::from(holds_something(&folder).unwrap_or(true));
                    continue;
                }
                let temp = files::temp_in(folder.parent().unwrap_or(&folder));
                match files::rename(&folder, &temp) {
                    Ok(()) => {
                        emptied.items += 1;
                        doomed.push(temp);
                    }
                    // One that is in use must not keep the others.
                    Err(_) => emptied.left += 1,
                }
            }
            // If a recording cannot be read now, its packs may still be needed: they stay until next time.
            let _ = self.shared.remove_unused_packs();
            let _ = self.shared.remove_unused_pictures();
        }
        for folder in doomed {
            let size = files::size_of(&folder);
            // What stays has a name that the next start removes.
            let _ = files::remove(&folder);
            emptied.bytes += size.saturating_sub(files::size_of(&folder));
        }
        Ok(emptied)
    }
}

impl Shared {
    fn remove_unused_pictures(&self) -> Result<(), Error> {
        if !self.sees_all_recordings()? {
            return Ok(());
        }
        let (mut scenes, mut recordings) = (HashSet::new(), HashSet::new());
        for folder in recording_folders(&self.places().reach(Part::Recordings)?)? {
            recordings.insert(format!("{}.png", files::name_of(&folder)));
            let inside = folder.join("scenes");
            let inside = files::entries(&inside).map_err(failed(&inside))?;
            scenes.extend(inside.iter().map(|path| files::name_of(path).replace(".json", ".png")));
        }
        // What stays in the trash can come back, and keeps its pictures.
        for (folder, item) in self.trash_items()? {
            // Nobody can tell what this one still needs.
            let Ok(item) = item else { return Ok(()) };
            recordings.extend(item.recording_id.map(|id| format!("{id}.png")));
            scenes.extend(item.scene_id.map(|id| format!("{id}.png")));
            let inside = folder.join(RECORDING).join("scenes");
            let inside = files::entries(&inside).map_err(failed(&inside))?;
            scenes.extend(inside.iter().map(|path| files::name_of(path).replace(".json", ".png")));
        }
        // The last two are made by the game: how a scene looked in the editor, and a moment of each recording.
        for (place, used) in
            [("thumbnails", &scenes), ("pictures", &scenes), ("pictures/recordings", &recordings)]
        {
            let pictures = self.folder().join(place);
            for path in files::entries(&pictures).map_err(failed(&pictures))? {
                // The game writes `<id>.png.<number>.new` first. If it was stopped in the middle, that stays.
                let name = files::name_of(&path);
                let Some((id, rest)) = name.split_once(".png") else {
                    continue;
                };
                let half = !rest.is_empty();
                if !used.contains(&format!("{id}.png")) || half && is_old(&path) {
                    let _ = files::remove(&path);
                }
            }
        }
        Ok(())
    }
}

/// Nobody is writing it any more.
fn is_old(path: &Path) -> bool {
    let changed = fs::metadata(path).and_then(|data| data.modified());
    changed.is_ok_and(|at| at.elapsed().is_ok_and(|ago| ago.as_secs() > 3600))
}

/// So that the states of a recording stay in one place: what [`Store::restore`] makes of a cancelled one.
const _: () = assert!(RecordingState::Cancelled.can_become(RecordingState::Finished));
