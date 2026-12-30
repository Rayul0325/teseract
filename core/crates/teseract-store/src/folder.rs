//! The Teseract folder: where it is, the lock that keeps a second core out, and its small files.

use std::fs::{File, OpenOptions, TryLockError};
use std::path::{Path, PathBuf};
use std::sync::{Mutex, PoisonError};
use std::time::Duration;

use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};
use teseract_core::{Error, SceneId, Text, Timestamp, TrashItemId, Uuid};

use crate::files::{self, Access, failed};
use crate::login::without_login;

/// The Teseract folder. Only knows names and small files, so a command line or an MCP bridge can use it to find
/// the running core without the lock.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DataFolder {
    root: PathBuf,
}

impl DataFolder {
    /// The one place for this user and system, whatever the launcher or the game folder.
    pub fn of_this_user() -> Result<Self, Error> {
        let place = if cfg!(windows) {
            std::env::var_os("APPDATA").map(PathBuf::from)
        } else {
            let below =
                if cfg!(target_os = "macos") { "Library/Application Support" } else { ".local/share" };
            std::env::home_dir().map(|home| home.join(below))
        };
        let name = if cfg!(any(windows, target_os = "macos")) { "Teseract" } else { "teseract" };
        match place.filter(|place| place.is_absolute()) {
            Some(place) => Ok(Self { root: place.join(name) }),
            None => Err(Error::internal("this user has no home folder")),
        }
    }

    /// A folder of your choice, for tests.
    pub fn at(root: impl Into<PathBuf>) -> Self {
        Self { root: root.into() }
    }

    /// The folder itself.
    pub fn path(&self) -> &Path {
        &self.root
    }

    /// Programs Teseract downloaded, such as ffmpeg.
    pub fn bin(&self) -> PathBuf {
        self.root.join("bin")
    }

    /// The folders of background games.
    pub fn workers(&self) -> PathBuf {
        self.root.join("workers")
    }

    pub(crate) fn join(&self, name: &str) -> PathBuf {
        self.root.join(name)
    }

    /// Keeps every other core out of this folder until the lock is dropped, which also happens when the program
    /// dies. `None` if another core has it.
    pub fn lock(&self) -> Result<Option<FolderLock>, Error> {
        let was_open = make_private_folder(&self.root).map_err(failed(&self.root))?;
        let path = self.join("lock");
        let file =
            OpenOptions::new().write(true).create(true).truncate(false).open(&path).map_err(failed(&path))?;
        match file.try_lock() {
            Ok(()) => {
                Ok(Some(FolderLock { folder: self.clone(), was_open, yes: Mutex::new(()), _file: file }))
            }
            Err(TryLockError::WouldBlock) => Ok(None),
            Err(TryLockError::Error(error)) => Err(failed(&path)(error)),
        }
    }

    /// The value of the `key` file, or `None` if no core has made one yet.
    pub fn read_key(&self) -> Result<Option<String>, Error> {
        let text =
            files::read(&self.join("key"))?.map(|bytes| String::from_utf8_lossy(&bytes).trim().to_owned());
        Ok(text.filter(|key| !key.is_empty()))
    }

    /// What the running core wrote about how to reach it. It may be left over from a core that died.
    pub fn read_endpoint<T: DeserializeOwned>(&self) -> Result<Option<T>, Error> {
        read_json(&self.join("endpoint.json"))
    }

    /// Writes down that the person at the terminal just said yes to removing these items for good, and gives the number
    /// that belongs to it. Only this user can write here, so whoever has only the key cannot do the same.
    pub fn write_yes(&self, items: &[TrashItemId]) -> Result<String, Error> {
        let yes = Yes { number: random(), at: Timestamp::now(), items: items.to_vec() };
        write_json(&self.join(YES), &yes, Access::Private)?;
        Ok(yes.number)
    }

    /// Takes a yes back that nobody used.
    pub fn remove_yes(&self) {
        let _ = files::remove(&self.join(YES));
    }
}

/// The file with the yes of a person. It is there for the moment between the answer and the deed.
const YES: &str = "yes.json";

/// How long a yes counts. The command sends it at once.
const YES_TIME: Duration = Duration::from_secs(30);

#[derive(Serialize, Deserialize)]
struct Yes {
    number: String,
    at: Timestamp,
    items: Vec<TrashItemId>,
}

/// 64 characters that nobody can guess.
fn random() -> String {
    format!("{}{}", Uuid::new_v4().simple(), Uuid::new_v4().simple())
}

/// The right to write in a Teseract folder. Only one program at a time has it.
#[derive(Debug)]
pub struct FolderLock {
    pub(crate) folder: DataFolder,
    was_open: bool,
    /// Held while a yes is taken. Only one core has this folder, so nobody else takes one.
    yes: Mutex<()>,
    /// The system lets go of the lock when this file is closed.
    _file: File,
}

impl FolderLock {
    /// Whether other users could look into the folder until now.
    pub const fn was_open(&self) -> bool {
        self.was_open
    }

    /// The value every request must carry. Made at the first call, readable only by this user.
    /// Never write it to a log.
    pub fn key(&self) -> Result<String, Error> {
        let path = self.folder.join("key");
        if let Some(key) = self.folder.read_key()? {
            if !is_private(&path) {
                files::replace(&path, key.as_bytes(), Access::Private)?;
            }
            return Ok(key);
        }
        let key = random();
        files::replace(&path, key.as_bytes(), Access::Private)?;
        Ok(key)
    }

    /// The items that the person said yes to, if there is a fresh yes with the right number. It counts once: then the file is
    /// gone. A wrong number leaves it there, or whoever has the key could take the yes away from the person.
    pub fn take_yes(&self, is_right: impl FnOnce(&str) -> bool) -> Option<Vec<TrashItemId>> {
        // Removing the file does not decide it: on a Mac, two who removed it at the same time were both told that they did.
        let _one = self.yes.lock().unwrap_or_else(PoisonError::into_inner);
        let path = self.folder.join(YES);
        let yes = read_json::<Yes>(&path).ok()?;
        let now = Timestamp::now();
        let fresh = |yes: &Yes| yes.at <= now && now.since(yes.at) <= YES_TIME && !yes.number.is_empty();
        let Some(Yes { number, items, .. }) = yes.filter(fresh) else {
            let _ = files::remove(&path);
            return None;
        };
        if !is_right(&number) {
            return None;
        }
        // What cannot be removed does not count, or it would count again. A virus scanner may hold a new file for a moment.
        files::remove(&path).ok().map(|()| items)
    }

    /// Says where this core listens.
    pub fn save_endpoint<T: Serialize>(&self, endpoint: &T) -> Result<(), Error> {
        write_json(&self.folder.join("endpoint.json"), endpoint, Access::Normal)
    }

    /// Call it when the core closes.
    pub fn remove_endpoint(&self) -> Result<(), Error> {
        let path = self.folder.join("endpoint.json");
        files::remove(&path).map_err(failed(&path))
    }

    /// How to start the game, as last saved.
    pub fn game_profiles<T: DeserializeOwned>(&self) -> Result<Option<T>, Error> {
        read_json(&self.folder.join("game-profiles.json"))
    }

    /// Remembers how to start the game, readable only by this user. Login data is left out, even if a caller
    /// forgot to: see `login.rs`.
    pub fn save_game_profiles<T: Serialize>(&self, profiles: &T) -> Result<(), Error> {
        let path = self.folder.join("game-profiles.json");
        let profiles = serde_json::to_value(profiles).map_err(|error| unreadable(&path, error))?;
        write_json(&path, &without_login(profiles), Access::Private)
    }

    /// The last preview picture of a scene, as PNG.
    pub fn thumbnail(&self, scene: SceneId) -> Result<Option<Vec<u8>>, Error> {
        files::read(&self.thumbnail_path(scene))
    }

    /// When [`Self::thumbnail`] was made. `None` if nobody can say.
    pub fn thumbnail_time(&self, scene: SceneId) -> Option<Timestamp> {
        std::fs::metadata(self.thumbnail_path(scene)).ok()?.modified().ok().map(Timestamp::from)
    }

    /// Keeps the last preview picture of a scene.
    pub fn save_thumbnail(&self, scene: SceneId, png: &[u8]) -> Result<(), Error> {
        files::replace(&self.thumbnail_path(scene), png, Access::Normal)
    }

    pub(crate) fn thumbnail_path(&self, scene: SceneId) -> PathBuf {
        self.folder.join("thumbnails").join(format!("{scene}.png"))
    }
}

/// Makes the folder, or closes one that is there. True if it was open to others and is closed now.
#[cfg(unix)]
fn make_private_folder(path: &Path) -> std::io::Result<bool> {
    use std::os::unix::fs::{DirBuilderExt, PermissionsExt};
    std::fs::DirBuilder::new().recursive(true).mode(0o700).create(path)?;
    if !is_private(path) {
        // Somebody else made it, such as an older mod. A disk that knows no modes is no reason not to start.
        let closed = std::fs::set_permissions(path, std::fs::Permissions::from_mode(0o700));
        return Ok(closed.is_ok() && is_private(path));
    }
    Ok(false)
}

/// `%APPDATA%` is already closed to other users.
#[cfg(not(unix))]
fn make_private_folder(path: &Path) -> std::io::Result<bool> {
    std::fs::create_dir_all(path).map(|()| false)
}

/// Whether the file still has the mode we gave it. Someone may have copied the folder from elsewhere.
#[cfg(unix)]
fn is_private(path: &Path) -> bool {
    use std::os::unix::fs::PermissionsExt;
    std::fs::metadata(path).is_ok_and(|data| data.permissions().mode() & 0o077 == 0)
}

/// Windows has no quick answer, so the file is written again, once for each start of the core.
#[cfg(not(unix))]
fn is_private(_: &Path) -> bool {
    false
}

/// Reads one of our JSON files. `None` if it is not there.
pub(crate) fn read_json<T: DeserializeOwned>(path: &Path) -> Result<Option<T>, Error> {
    let Some(bytes) = files::read(path)? else { return Ok(None) };
    serde_json::from_slice(&bytes).map(Some).map_err(|error| unreadable(path, error))
}

pub(crate) fn write_json<T: Serialize>(path: &Path, value: &T, access: Access) -> Result<(), Error> {
    let bytes = serde_json::to_vec(value).map_err(|error| unreadable(path, error))?;
    files::replace(path, &bytes, access)
}

fn unreadable(path: &Path, error: serde_json::Error) -> Error {
    Error::internal(format!("{}: {error}", path.display()))
}

/// Saved by a newer Teseract than this one.
pub(crate) fn too_new(name: &str) -> Error {
    Error::Unsupported {
        problem: Text::new(
            format!("더 새로운 Teseract가 만든 것이라 열 수 없어요 ({name})."),
            format!("A newer Teseract made this, so it cannot be opened ({name})."),
        ),
        fix: Text::new("Teseract를 새것으로 바꾼 뒤 다시 해 주세요.", "Update Teseract and try again."),
    }
}
