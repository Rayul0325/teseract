//! Scenes with their tracks, turn and history. Each is one file, replaced as a whole.

use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};
use teseract_core::{Error, Item, RecordingId, Scene, SceneId, Timestamp, Turn, TurnHolder};

use crate::files::{self, Access, failed};
use crate::folder::{too_new, write_json};
use crate::places::Part;
use crate::recordings::{no_recording, recording_folders};
use crate::{Listing, Shared, Store, lock};

const SCENE_FORMAT_VERSION: u32 = 1;

#[derive(Serialize, Deserialize)]
struct SceneFile<S> {
    format_version: u32,
    scene: S,
}

pub(crate) fn scene_path(recording: &Path, id: SceneId) -> PathBuf {
    recording.join("scenes").join(format!("{id}.json"))
}

pub(crate) fn read_scene(path: &Path) -> Result<Option<Scene>, Error> {
    let Some(bytes) = files::read(path)? else { return Ok(None) };
    let wrong = |error: serde_json::Error| Error::internal(format!("{}: {error}", path.display()));
    let file: SceneFile<&serde_json::value::RawValue> = serde_json::from_slice(&bytes).map_err(wrong)?;
    if file.format_version > SCENE_FORMAT_VERSION {
        return Err(too_new(files::name_of(path)));
    }
    serde_json::from_str(file.scene.get()).map(Some).map_err(wrong)
}

/// Takes a scene in the trash from whoever had it. The core that remembers who that was may be long gone, and nobody should
/// have to wait for somebody who does not know that it is back.
///
/// If that is not possible, such as on a full disk, it comes back all the same: a turn ends by itself some time.
pub(crate) fn free_scene(path: &Path) {
    if let Ok(Some(mut scene)) = read_scene(path)
        && (scene.turn.holder != TurnHolder::None || scene.turn.taken_back)
    {
        scene.turn = Turn::free(Timestamp::now());
        let file = SceneFile { format_version: SCENE_FORMAT_VERSION, scene };
        let _ = write_json(path, &file, Access::Normal);
    }
}

fn no_scene(id: SceneId) -> Error {
    Error::NotFound { what: Item::Scene, id: id.to_string() }
}

impl Shared {
    /// The recording folder that has this scene.
    pub(crate) fn folder_of_scene(&self, id: SceneId) -> Result<PathBuf, Error> {
        let folders = recording_folders(&self.places().reach(Part::Recordings)?)?;
        folders.into_iter().find(|folder| scene_path(folder, id).exists()).ok_or_else(|| no_scene(id))
    }

    /// Writes a scene. `new` says whether it must be there already or must not. If its history is longer than
    /// the setting allows, the oldest steps are left out; but not while the settings have mistakes in them.
    fn write_scene(&self, scene: &Scene, new: bool) -> Result<(), Error> {
        // Only a limit the user surely chose takes something away. While the settings cannot be read, nobody knows.
        let limit = match self.folder().read_settings() {
            Ok(loaded) if loaded.problems.is_empty() => loaded.settings.advanced.history_limit as usize,
            _ => usize::MAX,
        };
        let extra = scene.history.len().saturating_sub(limit);
        let shortened =
            (extra > 0).then(|| Scene { history: scene.history[extra..].to_vec(), ..scene.clone() });
        let scene = shortened.as_ref().unwrap_or(scene);
        let _change = lock(&self.change);
        let folder = self.places().reach(Part::Recordings)?.join(scene.recording_id.to_string());
        if !folder.exists() {
            return Err(if new { no_recording(scene.recording_id) } else { no_scene(scene.id) });
        }
        let path = scene_path(&folder, scene.id);
        match (new, path.exists()) {
            (true, true) => return Err(Error::internal("a scene with this id is already there")),
            (false, false) => return Err(no_scene(scene.id)),
            _ => {}
        }
        write_json(&path, &SceneFile { format_version: SCENE_FORMAT_VERSION, scene }, Access::Normal)
    }
}

impl Store {
    /// Saves a scene that is not there yet: a new one or a copy.
    pub fn create_scene(&self, scene: &Scene) -> Result<(), Error> {
        self.shared.write_scene(scene, true)
    }

    /// Saves everything about a scene, with no more steps of its history than `history_limit`. After a crash there is the scene from before or the one after, whole.
    /// Fails with `not_found` if it was deleted meanwhile, so that a late save does not bring it back.
    pub fn save_scene(&self, scene: &Scene) -> Result<(), Error> {
        self.shared.write_scene(scene, false)
    }

    /// One scene, with its history.
    pub fn scene(&self, id: SceneId) -> Result<Scene, Error> {
        let folder = self.shared.folder_of_scene(id)?;
        read_scene(&scene_path(&folder, id))?.ok_or_else(|| no_scene(id))
    }

    /// The scenes of a recording, by name.
    pub fn scenes(&self, recording: RecordingId) -> Result<Listing<Scene>, Error> {
        let folder = self.shared.places().reach(Part::Recordings)?.join(recording.to_string());
        if !folder.exists() {
            return Err(no_recording(recording));
        }
        let folder = folder.join("scenes");
        let mut found = Listing::default();
        for path in files::entries(&folder).map_err(failed(&folder))? {
            let is_scene =
                |name: &str| name.strip_suffix(".json").is_some_and(|id| id.parse::<SceneId>().is_ok());
            if !is_scene(files::name_of(&path)) {
                continue;
            }
            match read_scene(&path) {
                Ok(scene) => found.items.extend(scene),
                Err(error) => found.problems.push(error),
            }
        }
        found.items.sort_by(|a, b| a.name.cmp(&b.name).then(a.id.cmp(&b.id)));
        Ok(found)
    }
}
