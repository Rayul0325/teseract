//! The folder a background game runs in: `workers/<number>`, with copies of what the pictures need.

use std::ffi::OsStr;
use std::fs;
use std::io;
use std::path::{Path, PathBuf};
use std::sync::{Mutex, PoisonError};
use std::time::Duration;

use serde::Deserialize;
use teseract_core::Error;

use crate::copy::{Alive, copy_named, make_real_folder, mirror, remove_others};
use crate::options;
use crate::profile::GameProfile;
use crate::secrets::is_secret_file;
use crate::{crash, mods};

/// Folders of the user's game that are copied.
const COPIED: &[&str] = &["mods", "config", "shaderpacks", "resourcepacks"];

fn is_jar(name: &str) -> bool {
    Path::new(name).extension().is_some_and(|end| end.eq_ignore_ascii_case("jar"))
}

/// Libraries that Java unpacks at the start. Inside the folder of the game.
pub(crate) const NATIVES: &str = "natives";
/// The file with everything Java is told at the start. Inside the folder of the game.
pub(crate) const ARGUMENTS: &str = "start.args";
/// Sounds, languages and the like, for all background games. Next to their folders.
pub(crate) const ASSETS: &str = "assets";

/// All background games share one copy of the assets. Only one of them fills it at a time.
static ASSETS_LOCK: Mutex<()> = Mutex::new(());

/// Where the folder of a background game is.
pub(crate) fn place(workers: &Path, number: u32) -> PathBuf {
    workers.join(number.to_string())
}

/// Makes the folder ready for a start. The first time takes a while, later only what changed is copied.
/// Nothing in the user's folders is changed, and nothing in here leads back to them.
pub(crate) fn prepare(
    workers: &Path,
    number: u32,
    profile: &GameProfile,
    alive: Alive<'_>,
) -> Result<PathBuf, Error> {
    let folder = place(workers, number);
    crash::keep(workers, number);
    let mut tries = 0;
    loop {
        match fill(workers, &folder, profile, alive) {
            Ok(()) => return Ok(folder),
            // On Windows files stay open for a moment after a program was ended, such as the last game of a core that
            // was killed, and while a virus scanner looks at them.
            Err(error) if cfg!(windows) && error.kind() != io::ErrorKind::StorageFull && tries < 20 => {
                tries += 1;
                std::thread::sleep(Duration::from_millis(250));
            }
            Err(error) => return Err(failed(&folder, &error)),
        }
    }
}

pub(crate) fn failed(folder: &Path, error: &io::Error) -> Error {
    if error.kind() == io::ErrorKind::StorageFull {
        return Error::DiskFull { folder: folder.display().to_string() };
    }
    Error::internal(format!("{}: {error}", folder.display()))
}

fn fill(workers: &Path, folder: &Path, profile: &GameProfile, alive: Alive<'_>) -> io::Result<()> {
    make_real_folder(workers)?;
    make_real_folder(folder)?;
    // Worlds, logs and whatever else the last game left behind.
    let keep = COPIED.iter().copied().chain([NATIVES]).map(Into::into).collect();
    remove_others(folder, &keep)?;
    make_real_folder(&folder.join(NATIVES))?;
    let left_out = mods::left_out(&source(profile, "mods"));
    for name in COPIED {
        let wanted = |file: &str, is_folder: bool| match *name {
            "mods" => is_folder || (is_jar(file) && !left_out.contains(OsStr::new(file))),
            "config" => !is_secret_file(file),
            _ => true,
        };
        mirror(&source(profile, name), &folder.join(name), &wanted, alive)?;
    }
    let user = fs::read(profile.game_dir.join("options.txt")).ok();
    let user = user.as_deref().map(String::from_utf8_lossy);
    fs::write(folder.join("options.txt"), options::adjust(user.as_deref()))?;
    copy_assets(workers, profile, alive)
}

/// Usually `<game folder>/<name>`, but the user may have named another place at the start.
fn source(profile: &GameProfile, name: &str) -> PathBuf {
    let elsewhere = match name {
        "mods" => profile.jvm_args.iter().rev().find_map(|arg| arg.strip_prefix(MODS_FOLDER)),
        "resourcepacks" => profile.game_option(RESOURCE_PACKS),
        _ => None,
    };
    profile.game_dir.join(elsewhere.unwrap_or(name))
}

/// Options that name a folder of the user. Their contents are copied, and the options left out.
pub(crate) const MODS_FOLDER: &str = "-Dfabric.modsFolder=";
pub(crate) const RESOURCE_PACKS: &str = "--resourcePackDir";
pub(crate) const ASSETS_FOLDER: &str = "--assetsDir";
const ASSET_INDEX: &str = "--assetIndex";

/// The list of assets of one version. The names of the files are the hashes of what is in them.
#[derive(Deserialize)]
struct AssetIndex {
    objects: std::collections::HashMap<String, Asset>,
}

#[derive(Deserialize)]
struct Asset {
    hash: String,
    size: u64,
}

/// The game keeps pictures of players next to the assets, so it gets a copy of these too. One for all
/// background games and versions: equal files have equal names.
fn copy_assets(workers: &Path, profile: &GameProfile, alive: Alive<'_>) -> io::Result<()> {
    let to = workers.join(ASSETS);
    make_real_folder(&to)?;
    let from = profile.game_dir.join(profile.game_option(ASSETS_FOLDER).unwrap_or(ASSETS));
    let Some(name) = profile.game_option(ASSET_INDEX).filter(|name| is_plain_name(name)) else {
        return Ok(());
    };
    let name = format!("{name}.json");
    // Without it the game starts, but has no sounds. Starting the user's game once more puts it right.
    let Ok(text) = fs::read(from.join("indexes").join(&name)) else { return Ok(()) };
    let Ok(index) = serde_json::from_slice::<AssetIndex>(&text) else { return Ok(()) };
    let files: Vec<_> = index
        .objects
        .values()
        .filter(|asset| asset.hash.len() == 40 && asset.hash.bytes().all(|b| b.is_ascii_hexdigit()))
        .filter_map(|asset| {
            let path = Path::new("objects").join(asset.hash.get(..2)?).join(&asset.hash);
            Some((from.join(&path), to.join(&path), asset.size))
        })
        .collect();
    let _only = ASSETS_LOCK.lock().unwrap_or_else(PoisonError::into_inner);
    make_real_folder(&to.join("objects"))?;
    make_real_folder(&to.join("indexes"))?;
    copy_named(&files, alive)?;
    let index = to.join("indexes").join(name);
    crate::copy::remove(&index)?;
    fs::write(index, text)
}

/// A name for one file, not a way to another folder.
fn is_plain_name(name: &str) -> bool {
    !name.is_empty() && !name.starts_with('.') && !name.contains(['/', '\\', ':'])
}
