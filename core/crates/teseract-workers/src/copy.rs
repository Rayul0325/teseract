//! Copies of folders of the user. The original is only ever read; everything is a real copy, because a
//! background game could write through any kind of link. Where the file system can share the data of copies
//! until one changes (Mac), it does, so they take no room.

use std::collections::HashSet;
use std::ffi::OsString;
use std::fs::{self, File, Metadata};
use std::io;
use std::path::{Path, PathBuf};
use std::time::SystemTime;

/// Which files and folders to copy, by name and by whether it is a folder.
pub(crate) type Wanted<'a> = &'a dyn Fn(&str, bool) -> bool;

/// Called for every file, so that a long copy is not taken for one that hangs.
pub(crate) type Alive<'a> = &'a (dyn Fn() + Sync);

/// Makes `to` a copy of `from`: adds and replaces what differs, and removes what the original does not have.
/// Copies from the last time are kept if size and time still fit, so this is quick after the first time.
///
/// Files the user's game holds open are left out, as are files it deletes meanwhile. A missing `from` is an empty
/// folder. Fails only if `to` cannot be written.
pub(crate) fn mirror(from: &Path, to: &Path, wanted: Wanted<'_>, alive: Alive<'_>) -> io::Result<()> {
    mirror_level(from, to, wanted, alive, &mut Vec::new())
}

/// `above` holds the real places of the folders this one is in, so that links cannot lead in a circle.
fn mirror_level(
    from: &Path,
    to: &Path,
    wanted: Wanted<'_>,
    alive: Alive<'_>,
    above: &mut Vec<PathBuf>,
) -> io::Result<()> {
    make_real_folder(to)?;
    let mut names = HashSet::new();
    let place = fs::canonicalize(from).ok().filter(|place| !above.contains(place));
    if let Some(place) = place {
        above.push(place);
        for entry in fs::read_dir(from).into_iter().flatten().flatten() {
            alive();
            let name = entry.file_name();
            // Follows links: the user may keep packs elsewhere.
            let Ok(data) = fs::metadata(entry.path()) else { continue };
            if !wanted(&name.to_string_lossy(), data.is_dir()) {
                continue;
            }
            let target = to.join(&name);
            if data.is_dir() {
                mirror_level(&entry.path(), &target, wanted, alive, above)?;
                names.insert(name);
            } else if data.is_file() && copy_if_changed(&entry.path(), &data, &target)? {
                names.insert(name);
            }
        }
        above.pop();
    }
    remove_others(to, &names)
}

/// Removes everything from `folder` that is not in `keep`. Never follows a link.
pub(crate) fn remove_others(folder: &Path, keep: &HashSet<OsString>) -> io::Result<()> {
    for entry in fs::read_dir(folder)? {
        let entry = entry?;
        if !keep.contains(&entry.file_name()) {
            remove(&entry.path())?;
        }
    }
    Ok(())
}

/// Removes a file, a link, or a folder with everything in it. The target of a link stays as it is.
pub(crate) fn remove(path: &Path) -> io::Result<()> {
    let Ok(data) = fs::symlink_metadata(path) else { return Ok(()) };
    if data.is_dir() {
        return fs::remove_dir_all(path);
    }
    make_writable(path, &data)?;
    // On Windows a link to a folder is removed like a folder.
    fs::remove_file(path).or_else(|error| fs::remove_dir(path).map_err(|_| error))
}

/// Makes sure that `path` is a folder and not a link to one, which would lead out of our own folder.
pub(crate) fn make_real_folder(path: &Path) -> io::Result<()> {
    if fs::symlink_metadata(path).is_ok_and(|data| !data.is_dir()) {
        remove(path)?;
    }
    fs::create_dir_all(path)
}

/// Whether there is a copy afterwards. False if the original cannot be read.
fn copy_if_changed(from: &Path, data: &Metadata, to: &Path) -> io::Result<bool> {
    let is_same = |of: &Metadata| {
        fs::symlink_metadata(to).is_ok_and(|copy| {
            copy.is_file() && copy.len() == of.len() && copy.modified().ok() == of.modified().ok()
        })
    };
    let mut data = data.clone();
    // The user's game may be writing the file just now. Then it is copied again.
    for _ in 0..3 {
        if is_same(&data) {
            return Ok(true);
        }
        if !copy(from, to, data.modified().ok())? {
            return Ok(false);
        }
        match fs::metadata(from) {
            Ok(now) if now.len() == data.len() && now.modified().ok() == data.modified().ok() => {
                return Ok(true);
            }
            Ok(now) => data = now,
            Err(_) => return Ok(true),
        }
    }
    Ok(true)
}

/// Copies one file and gives the copy the time of the original. False if the original cannot be read.
fn copy(from: &Path, to: &Path, time: Option<SystemTime>) -> io::Result<bool> {
    if File::open(from).is_err() {
        return Ok(false);
    }
    remove(to)?;
    match fs::copy(from, to) {
        Ok(_) => {}
        Err(error) if error.kind() == io::ErrorKind::StorageFull => return Err(error),
        Err(_) => {
            // Which side was it? A folder that takes a new file is fine, so it was the original.
            remove(to)?;
            File::create(to)?;
            remove(to)?;
            return Ok(false);
        }
    }
    // A copy of a protected file is protected too, but mods want to write their settings.
    make_writable(to, &fs::metadata(to)?)?;
    if let Some(time) = time {
        File::options().write(true).open(to)?.set_modified(time)?;
    }
    Ok(true)
}

#[cfg(unix)]
fn make_writable(path: &Path, data: &Metadata) -> io::Result<()> {
    use std::os::unix::fs::PermissionsExt;
    let mode = data.permissions().mode();
    if data.is_symlink() || mode & 0o600 == 0o600 {
        return Ok(());
    }
    fs::set_permissions(path, fs::Permissions::from_mode(mode | 0o600))
}

#[cfg(not(unix))]
#[allow(clippy::permissions_set_readonly_false)]
fn make_writable(path: &Path, data: &Metadata) -> io::Result<()> {
    let mut rights = data.permissions();
    if data.is_symlink() || !rights.readonly() {
        return Ok(());
    }
    rights.set_readonly(false);
    fs::set_permissions(path, rights)
}

/// Copies files whose name says what is in them, so a file with the right size is never copied again.
/// Several at a time: there are thousands of small ones.
pub(crate) fn copy_named(files: &[(PathBuf, PathBuf, u64)], alive: Alive<'_>) -> io::Result<()> {
    const AT_ONCE: usize = 4;
    let part = files.len().div_ceil(AT_ONCE).max(1);
    std::thread::scope(|scope| {
        let working: Vec<_> =
            files.chunks(part).map(|part| scope.spawn(move || copy_part(part, alive))).collect();
        // All of them are waited for, whatever the first one says.
        let results: Vec<io::Result<()>> = working
            .into_iter()
            .map(|thread| thread.join().unwrap_or_else(|_| Err(io::Error::other("copying stopped"))))
            .collect();
        results.into_iter().collect()
    })
}

fn copy_part(files: &[(PathBuf, PathBuf, u64)], alive: Alive<'_>) -> io::Result<()> {
    for (from, to, size) in files {
        alive();
        if fs::symlink_metadata(to).is_ok_and(|copy| copy.is_file() && copy.len() == *size) {
            continue;
        }
        if let Some(folder) = to.parent() {
            make_real_folder(folder)?;
        }
        // Under another name first: a copy that was cut off must never look finished.
        let fresh = to.with_extension("new");
        if copy(from, &fresh, None)? {
            fs::rename(&fresh, to)?;
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn all(_: &str, _: bool) -> bool {
        true
    }

    fn write(path: PathBuf, text: &str) {
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        fs::write(path, text).unwrap();
    }

    fn list(folder: &Path) -> Vec<(String, String)> {
        let mut found = Vec::new();
        for entry in fs::read_dir(folder).unwrap() {
            let path = entry.unwrap().path();
            let name = path.file_name().unwrap().to_str().unwrap().to_owned();
            if path.is_dir() {
                found.extend(list(&path).into_iter().map(|(below, text)| (format!("{name}/{below}"), text)));
            } else {
                found.push((name, fs::read_to_string(&path).unwrap()));
            }
        }
        found.sort();
        found
    }

    #[test]
    fn follows_every_change_of_the_original_and_undoes_those_of_the_game() {
        let space = tempfile::tempdir().unwrap();
        let (from, to) = (space.path().join("설정 폴더"), space.path().join("copy"));
        mirror(&from, &to, &all, &|| ()).unwrap();
        assert_eq!(list(&to), []);
        write(from.join("a.json"), "one");
        write(from.join("deep/er/b.json"), "two");
        mirror(&from, &to, &all, &|| ()).unwrap();
        assert_eq!(list(&to), list(&from));

        // The game changes a file without changing its size, adds one and removes one.
        write(to.join("a.json"), "ONE");
        write(to.join("new/c.json"), "three");
        fs::remove_file(to.join("deep/er/b.json")).unwrap();
        assert_eq!(fs::read_to_string(from.join("a.json")).unwrap(), "one");
        mirror(&from, &to, &all, &|| ()).unwrap();
        assert_eq!(list(&to), list(&from));

        // The user does the same.
        write(from.join("a.json"), "uno");
        fs::remove_dir_all(from.join("deep")).unwrap();
        write(from.join("deep"), "now a file");
        mirror(&from, &to, &all, &|| ()).unwrap();
        assert_eq!(list(&to), list(&from));
    }

    #[test]
    fn a_protected_file_can_be_changed_in_the_copy() {
        let space = tempfile::tempdir().unwrap();
        let (from, to) = (space.path().join("from"), space.path().join("to"));
        write(from.join("a"), "one");
        let mut rights = fs::metadata(from.join("a")).unwrap().permissions();
        rights.set_readonly(true);
        fs::set_permissions(from.join("a"), rights).unwrap();
        for text in ["two", "three"] {
            mirror(&from, &to, &all, &|| ()).unwrap();
            fs::write(to.join("a"), text).unwrap();
        }
        assert_eq!(fs::read_to_string(from.join("a")).unwrap(), "one");
        assert!(fs::metadata(from.join("a")).unwrap().permissions().readonly());
        // So that Windows can delete it.
        make_writable(&from.join("a"), &fs::metadata(from.join("a")).unwrap()).unwrap();
    }

    #[cfg(unix)]
    #[test]
    fn links_are_read_but_never_written_through() {
        use std::os::unix::fs::symlink;
        let space = tempfile::tempdir().unwrap();
        let (from, to, other) =
            (space.path().join("from"), space.path().join("to"), space.path().join("other"));
        write(other.join("pack.zip"), "pack");
        write(from.join("a"), "one");
        symlink(&other, from.join("packs")).unwrap();
        symlink(&from, from.join("circle")).unwrap();
        symlink("..", from.join("another")).unwrap();
        mirror(&from, &to, &all, &|| ()).unwrap();
        assert_eq!(fs::read_to_string(to.join("packs/pack.zip")).unwrap(), "pack");
        assert!(!fs::symlink_metadata(to.join("packs")).unwrap().is_symlink());

        // The game puts links to the user's folders where the copies were.
        fs::remove_dir_all(to.join("packs")).unwrap();
        symlink(&other, to.join("packs")).unwrap();
        fs::remove_file(to.join("a")).unwrap();
        symlink(from.join("a"), to.join("a")).unwrap();
        symlink(&other, to.join("extra")).unwrap();
        fs::remove_file(from.join("circle")).unwrap();
        mirror(&from, &to, &all, &|| ()).unwrap();
        assert!(!to.join("circle/a").exists());
        assert_eq!(list(&other), [("pack.zip".to_owned(), "pack".to_owned())]);
        assert_eq!(fs::read_to_string(from.join("a")).unwrap(), "one");
        assert!(!fs::symlink_metadata(to.join("a")).unwrap().is_symlink());
        assert!(!fs::symlink_metadata(to.join("packs")).unwrap().is_symlink());
        assert!(!to.join("extra").exists());
    }

    #[test]
    fn a_folder_that_cannot_be_written_is_an_error() {
        let space = tempfile::tempdir().unwrap();
        write(space.path().join("from/a"), "one");
        write(space.path().join("file"), "in the way");
        assert!(mirror(&space.path().join("from"), &space.path().join("file/to"), &all, &|| ()).is_err());
    }

    #[test]
    fn named_files_are_copied_once_and_never_half() {
        let space = tempfile::tempdir().unwrap();
        let path = |name: &str| space.path().join(name);
        let files: Vec<_> = (0..50)
            .map(|n| {
                write(path(&format!("from/{n}")), &format!("text {n:03}"));
                (path(&format!("from/{n}")), path(&format!("to/{}/{n}", n % 7)), 8)
            })
            .chain([(path("from/gone"), path("to/gone"), 8)])
            .collect();
        write(path("to/3/3"), "cut");
        copy_named(&files, &|| ()).unwrap();
        for (from, to, _) in &files[..50] {
            assert_eq!(fs::read(from).unwrap(), fs::read(to).unwrap());
        }
        assert!(!path("to/gone").exists());
        write(path("to/3/3"), "TEXT 003");
        copy_named(&files, &|| ()).unwrap();
        assert_eq!(fs::read_to_string(path("to/3/3")).unwrap(), "TEXT 003");
    }
}
