//! The few ways this crate touches the disk. Everything that changes a file goes through here, so that the
//! tests can stop the program at any single step (see [`crash`]).

use std::fs::{self, File, OpenOptions};
use std::io::{self, ErrorKind, Read, Seek, Write};
use std::path::{Path, PathBuf};
use std::time::Duration;

use teseract_core::{Error, Uuid};

use crate::private;

/// Names of unfinished files and folders. Only one core uses the data folder, so any that are there when it
/// starts are leftovers.
const TEMP: &str = ".tmp-";

/// Who may read a file.
#[derive(Clone, Copy, PartialEq)]
pub(crate) enum Access {
    /// Whatever the folder gives.
    Normal,
    /// Only the user the core runs as.
    Private,
}

/// Turns a failed file operation into our error. A full disk has its own code, the rest is for the log.
pub(crate) fn failed(path: &Path) -> impl FnOnce(io::Error) -> Error + '_ {
    move |error| match error.kind() {
        ErrorKind::StorageFull | ErrorKind::QuotaExceeded => {
            let folder = if path.is_dir() { path } else { path.parent().unwrap_or(path) };
            Error::DiskFull { folder: folder.display().to_string() }
        }
        _ => Error::internal(format!("{}: {error}", path.display())),
    }
}

/// A new name for something unfinished in `folder`.
pub(crate) fn temp_in(folder: &Path) -> PathBuf {
    folder.join(format!("{TEMP}{}", Uuid::new_v4().simple()))
}

/// The same with a name that can be found again.
pub(crate) fn temp_for(folder: &Path, id: &Uuid) -> PathBuf {
    folder.join(format!("{TEMP}{}", id.simple()))
}

/// Whether this is a name [`temp_in`] makes up.
pub(crate) fn is_temp(path: &Path) -> bool {
    name_of(path).strip_prefix(TEMP).is_some_and(|rest| rest.len() == 32 && rest.parse::<Uuid>().is_ok())
}

/// Removes what an earlier core left unfinished in `folder`.
pub(crate) fn remove_temps(folder: &Path) {
    entries(folder).unwrap_or_default().iter().filter(|path| is_temp(path)).for_each(|path| {
        let _ = remove(path);
    });
}

/// What is in a folder, sorted. Nothing if there is no such folder.
pub(crate) fn entries(folder: &Path) -> io::Result<Vec<PathBuf>> {
    match fs::read_dir(folder) {
        Ok(list) => {
            let mut paths = list.map(|entry| Ok(entry?.path())).collect::<io::Result<Vec<_>>>()?;
            paths.sort();
            Ok(paths)
        }
        Err(error) if error.kind() == ErrorKind::NotFound => Ok(Vec::new()),
        Err(error) => Err(error),
    }
}

/// The last part of a path, or nothing if it is not readable text.
pub(crate) fn name_of(path: &Path) -> &str {
    path.file_name().and_then(|name| name.to_str()).unwrap_or_default()
}

/// The whole file, or `None` if there is none.
pub(crate) fn read(path: &Path) -> Result<Option<Vec<u8>>, Error> {
    match crash::fault(Fault::ReadSmall).and_then(|()| retry(|| fs::read(path))) {
        Ok(bytes) => Ok(Some(bytes)),
        Err(error) if error.kind() == ErrorKind::NotFound => Ok(None),
        Err(error) => Err(failed(path)(error)),
    }
}

/// Opens a file for reading. Others may go on writing, renaming or removing it.
pub(crate) fn open(path: &Path) -> io::Result<File> {
    retry(|| File::open(path))
}

/// Writes a whole file at once: after a crash there is the old file or the new one, never a mix.
pub(crate) fn replace(path: &Path, bytes: &[u8], access: Access) -> Result<(), Error> {
    let folder = path.parent().unwrap_or(path);
    let temp = temp_in(folder);
    let write = || {
        let mut file = create_new(&temp, access)?;
        write_all(&mut file, bytes)?;
        sync(&file)?;
        drop(file);
        rename(&temp, path)
    };
    write().map_err(|error| {
        let _ = remove(&temp);
        failed(path)(error)
    })
}

/// Makes a file that was not there before.
pub(crate) fn create_new(path: &Path, access: Access) -> io::Result<File> {
    crash::step()?;
    match access {
        Access::Normal => OpenOptions::new().read(true).write(true).create_new(true).open(path),
        Access::Private => private::create_new(path),
    }
}

pub(crate) fn write_all(file: &mut File, bytes: &[u8]) -> io::Result<()> {
    if let Err(error) = crash::step() {
        // A program that dies while writing leaves a part.
        let _ = file.write_all(&bytes[..bytes.len() / 2]);
        return Err(error);
    }
    file.write_all(bytes)
}

/// Waits until the file is really on the disk. Some network and memory drives cannot promise that; there this
/// does what is possible.
pub(crate) fn sync(file: &File) -> io::Result<()> {
    // The unit tests stop the program, not the computer. They run thousands of times, so they do not wait.
    if cfg!(test) {
        return crash::fault(Fault::Sync);
    }
    match file.sync_all() {
        Err(error) if matches!(error.kind(), ErrorKind::Unsupported | ErrorKind::InvalidInput) => Ok(()),
        done => done,
    }
}

/// Makes sure that new and renamed entries of a folder stay after a power cut. Windows does this by itself.
pub(crate) fn sync_folder(folder: &Path) {
    #[cfg(unix)]
    if let Ok(folder) = File::open(folder) {
        let _ = sync(&folder);
    }
    #[cfg(not(unix))]
    let _ = folder;
}

/// Gives a file or folder another name or place on the same disk, in one step. A file that has the new name
/// already is replaced.
pub(crate) fn rename(from: &Path, to: &Path) -> io::Result<()> {
    crash::step()?;
    retry(|| fs::rename(from, to))?;
    for path in [to, from] {
        if let Some(folder) = path.parent() {
            sync_folder(folder);
        }
    }
    Ok(())
}

/// The same between two folders that may be on different disks. Then it fails with `CrossesDevices`.
pub(crate) fn rename_across(from: &Path, to: &Path) -> io::Result<()> {
    crash::fault(Fault::OtherDisk)?;
    rename(from, to)
}

pub(crate) fn create_folder(path: &Path) -> io::Result<()> {
    crash::step()?;
    fs::create_dir_all(path)
}

/// Fails if it is there already.
pub(crate) fn create_one_folder(path: &Path) -> io::Result<()> {
    crash::step()?;
    fs::create_dir(path)
}

/// Removes a file or a folder with everything in it. Fine if it is not there. If something in it cannot be
/// removed, the rest goes all the same. A link goes, but not what it points to.
pub(crate) fn remove(path: &Path) -> io::Result<()> {
    let done = match fs::symlink_metadata(path) {
        Ok(data) if data.is_dir() => {
            let mut result = Ok(());
            for path in entries(path)? {
                result = result.and(remove(&path));
            }
            result.and_then(|()| remove_empty_folder(path))
        }
        // Windows has links that only the call for folders removes.
        Ok(data) if data.is_symlink() && cfg!(windows) => {
            crash::step().and_then(|()| fs::remove_file(path).or_else(|_| fs::remove_dir(path)))
        }
        Ok(_) => crash::step().and_then(|()| retry(|| fs::remove_file(path))),
        Err(error) => Err(error),
    };
    match done {
        Err(error) if error.kind() == ErrorKind::NotFound => Ok(()),
        done => done,
    }
}

/// Fails if something is in it.
pub(crate) fn remove_empty_folder(path: &Path) -> io::Result<()> {
    crash::step()?;
    retry(|| fs::remove_dir(path))
}

/// Removes an empty file or folder, such as one that only takes a name. Anything else stays.
pub(crate) fn remove_if_empty(path: &Path) -> io::Result<()> {
    match fs::symlink_metadata(path) {
        Ok(data) if data.is_dir() => remove_empty_folder(path),
        Ok(data) if data.is_file() && data.len() == 0 => remove(path),
        _ => Ok(()),
    }
}

/// The original cannot be read. Carried in an error, so that it is not taken for one of the other disk.
#[derive(Debug)]
pub(crate) struct Unreadable(pub PathBuf, pub String);

impl std::fmt::Display for Unreadable {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{}: {}", self.0.display(), self.1)
    }
}

impl std::error::Error for Unreadable {}

/// Whether an error says that an original [cannot be read](Unreadable).
pub(crate) fn is_unreadable(error: &io::Error) -> bool {
    error.get_ref().is_some_and(|inner| inner.is::<Unreadable>())
}

/// Marks an error as one of the original. That it is not there stays what it is.
pub(crate) fn unreadable(path: &Path) -> impl Fn(io::Error) -> io::Error + '_ {
    move |error| match error.kind() {
        ErrorKind::NotFound => error,
        _ => io::Error::other(Unreadable(path.to_path_buf(), error.to_string())),
    }
}

/// Reads on in an original that may be on a failing disk: a place that fails gets two more chances.
fn read_original(file: &mut File, buffer: &mut [u8]) -> io::Result<usize> {
    let place = file.stream_position()?;
    let mut tries = 0;
    loop {
        let result = crash::fault(Fault::Read)
            .and_then(|()| crash::sector(file, place, buffer.len()))
            .and_then(|()| file.seek(io::SeekFrom::Start(place)))
            .and_then(|_| file.read(buffer));
        match result {
            Err(_) if tries < 2 => {
                tries += 1;
                std::thread::sleep(Duration::from_millis(5));
            }
            done => return done,
        }
    }
}

/// Whether the disk with this folder still answers: some file in it can be read. If not, it is gone, rather than
/// broken in one place.
pub(crate) fn still_reads(folder: &Path) -> bool {
    let reads = |path: &Path| {
        let mut byte = [0];
        crash::fault(Fault::Read)
            .and_then(|()| File::open(path))
            .and_then(|mut file| crash::sector(&file, 0, 1).and_then(|()| file.read_exact(&mut byte)))
            .is_ok()
    };
    entries(folder).unwrap_or_default().iter().any(|path| match fs::symlink_metadata(path) {
        Ok(data) if data.is_dir() => still_reads(path),
        Ok(data) => data.is_file() && data.len() > 0 && reads(path),
        Err(_) => false,
    })
}

/// Copies one file and compares the copy with the original, byte by byte. `go_on` is asked as soon as the new
/// file is there and before every megabyte, with the bytes copied since the last time; its error ends the work
/// with both files closed. Fails if `to` is there already, and with [`Unreadable`] if `from` cannot be read.
pub(crate) fn copy_file(
    from: &Path,
    to: &Path,
    mut go_on: impl FnMut(u64) -> io::Result<()>,
) -> io::Result<()> {
    let mut source = File::open(from).map_err(unreadable(from))?;
    let mut target = create_new(to, Access::Normal)?;
    go_on(0)?;
    let mut buffer = buffer_for(&source)?;
    loop {
        let read = read_original(&mut source, &mut buffer).map_err(unreadable(from))?;
        if read == 0 {
            break;
        }
        write_all(&mut target, &buffer[..read])?;
        go_on(read as u64)?;
    }
    if let Ok(time) = source.metadata().and_then(|data| data.modified()) {
        let _ = target.set_modified(time);
    }
    sync(&target)?;
    drop(target);
    if same_content(from, to, || go_on(0))? {
        Ok(())
    } else {
        Err(io::Error::new(ErrorKind::InvalidData, "the copy differs from the original"))
    }
}

/// Up to a megabyte, but no more than a small file needs.
fn buffer_for(file: &File) -> io::Result<Vec<u8>> {
    Ok(vec![0; file.metadata()?.len().clamp(1 << 12, 1 << 20) as usize])
}

/// Whether two paths lead to one and the same file. A file is never its own copy.
pub(crate) fn is_one_file(a: &Path, b: &Path) -> io::Result<bool> {
    Ok(private::identity(&File::open(a)?)? == private::identity(&File::open(b)?)?)
}

/// Whether there is something with this name. A link counts even if what it leads to is away.
pub(crate) fn has_name(path: &Path) -> io::Result<bool> {
    match fs::symlink_metadata(path) {
        Ok(_) => Ok(true),
        Err(error) if matches!(error.kind(), ErrorKind::NotFound | ErrorKind::NotADirectory) => Ok(false),
        Err(error) => Err(error),
    }
}

/// Whether this is a link, and what it leads to is not there now.
pub(crate) fn is_dead_link(path: &Path) -> bool {
    fs::symlink_metadata(path).is_ok_and(|data| data.is_symlink()) && fs::metadata(path).is_err()
}

/// Whether a file with this name is in the folder or anywhere below it, also behind links.
pub(crate) fn has_below(folder: &Path, name: &str) -> io::Result<bool> {
    fn look(folder: &Path, name: &str, depth: u32) -> io::Result<bool> {
        for entry in fs::read_dir(folder)? {
            let entry = entry?;
            if entry.file_name() == name {
                return Ok(true);
            }
            let kind = entry.file_type()?;
            let path = entry.path();
            let is_folder = kind.is_dir() || (kind.is_symlink() && path.is_dir());
            // What cannot be read further down cannot be copied or removed either.
            if is_folder && depth < 32 && look(&path, name, depth + 1).unwrap_or(false) {
                return Ok(true);
            }
        }
        Ok(false)
    }
    look(folder, name, 0)
}

/// Whether `inner` is one of the folders `outer` or lies in one, by whatever path. The same folder can have
/// several paths that no system call brings together, such as a share and the disk behind it. So this puts a file
/// into one and looks for it in the others. Fails if it cannot.
pub(crate) fn is_within(inner: &Path, outer: &[&Path]) -> io::Result<bool> {
    let probe = temp_in(inner);
    drop(create_new(&probe, Access::Normal)?);
    let look = || {
        for outer in outer {
            if has_below(outer, name_of(&probe))? {
                return Ok(true);
            }
        }
        Ok(false)
    };
    let found = look();
    remove(&probe)?;
    found
}

/// Compares an original with another file, byte by byte. `go_on` is asked before every megabyte. A file is not
/// the same as itself: whoever asks wants to know whether there are two.
pub(crate) fn same_content(
    original: &Path,
    other: &Path,
    mut go_on: impl FnMut() -> io::Result<()>,
) -> io::Result<bool> {
    let mut a = File::open(original).map_err(unreadable(original))?;
    let mut b = File::open(other)?;
    if a.metadata()?.len() != b.metadata()?.len() || private::identity(&a)? == private::identity(&b)? {
        return Ok(false);
    }
    let (mut left, mut right) = (buffer_for(&a)?, buffer_for(&a)?);
    loop {
        let read = read_original(&mut a, &mut left).map_err(unreadable(original))?;
        if read == 0 {
            return Ok(true);
        }
        b.read_exact(&mut right[..read])?;
        if left[..read] != right[..read] {
            return Ok(false);
        }
        go_on()?;
    }
}

/// Whether everything in `original` is in `other` too, with the same content. Also for two files.
pub(crate) fn is_in(original: &Path, other: &Path) -> io::Result<bool> {
    if !fs::symlink_metadata(original)?.is_dir() {
        return Ok(other.is_file() && same_content(original, other, || Ok(()))?);
    }
    for path in entries(original)? {
        if !is_in(&path, &other.join(path.file_name().unwrap_or_default()))? {
            return Ok(false);
        }
    }
    Ok(true)
}

/// Copies a folder with everything in it. `to` must not be there yet.
pub(crate) fn copy_folder(from: &Path, to: &Path) -> io::Result<()> {
    create_folder(to)?;
    for path in entries(from)? {
        let target = to.join(path.file_name().unwrap_or_default());
        if path.is_dir() {
            copy_folder(&path, &target)?;
        } else {
            copy_file(&path, &target, |_| Ok(()))?;
        }
    }
    sync_folder(to);
    Ok(())
}

/// The size of a file, or of everything in a folder.
pub(crate) fn size_of(path: &Path) -> u64 {
    match fs::symlink_metadata(path) {
        Ok(data) if data.is_dir() => entries(path).unwrap_or_default().iter().map(|path| size_of(path)).sum(),
        Ok(data) => data.len(),
        Err(_) => 0,
    }
}

/// Virus scanners and search indexers on Windows open new files for a moment, and until they are done nobody
/// can rename or remove them. Tries again for about a second.
fn retry<T>(mut action: impl FnMut() -> io::Result<T>) -> io::Result<T> {
    const IN_USE: [i32; 3] = [5, 32, 33];
    let mut tries = 0;
    loop {
        match action() {
            Err(error)
                if cfg!(windows)
                    && tries < 20
                    && error.raw_os_error().is_some_and(|code| IN_USE.contains(&code)) =>
            {
                tries += 1;
                std::thread::sleep(Duration::from_millis(5 * tries));
            }
            done => return done,
        }
    }
}

/// What tests can make go wrong, besides stopping the program.
#[derive(Clone, Copy, PartialEq)]
pub(crate) enum Fault {
    /// The system says that data did not get to the disk.
    Sync,
    /// Data cannot be packed.
    Pack,
    /// The disk cannot read a place.
    Read,
    /// A small file cannot be read.
    ReadSmall,
    /// Two folders are on different disks.
    OtherDisk,
}

/// Lets tests stop the program before any single change to the disk. Outside of tests it does nothing.
#[cfg(not(test))]
pub(crate) mod crash {
    #[inline]
    pub(crate) const fn step() -> std::io::Result<()> {
        Ok(())
    }

    #[inline]
    pub(crate) const fn fault(_: super::Fault) -> std::io::Result<()> {
        Ok(())
    }

    #[inline]
    pub(crate) const fn sector(_: &std::fs::File, _: u64, _: usize) -> std::io::Result<()> {
        Ok(())
    }
}

#[cfg(test)]
pub(crate) mod crash {
    use std::cell::{Cell, RefCell};
    use std::io;
    use std::rc::Rc;

    use super::Fault;

    thread_local! {
        static LEFT: Cell<Option<u32>> = const { Cell::new(None) };
        static FAULT: Cell<Option<(Fault, u32, u32)>> = const { Cell::new(None) };
        static BAD_SECTOR: RefCell<Option<(u64, std::ops::Range<u64>)>> = const { RefCell::new(None) };
        static ON_READ: RefCell<Option<Rc<dyn Fn()>>> = const { RefCell::new(None) };
    }

    /// On this thread, lets the thing work `good` times and then go wrong `bad` times.
    pub(crate) fn go_wrong(fault: Fault, good: u32, bad: u32) {
        FAULT.set(Some((fault, good, bad)));
    }

    /// From now on, on this thread, these bytes of the file with this length can never be read.
    pub(crate) fn bad_sector(place: Option<(u64, std::ops::Range<u64>)>) {
        BAD_SECTOR.set(place);
    }

    /// Fails if reading this touches the bad sector.
    pub(crate) fn sector(file: &std::fs::File, offset: u64, count: usize) -> io::Result<()> {
        BAD_SECTOR.with_borrow(|bad| match bad {
            Some((length, bad))
                if file.metadata()?.len() == *length
                    && offset < bad.end
                    && offset + count as u64 > bad.start =>
            {
                Err(io::Error::other("the disk cannot read this place"))
            }
            _ => Ok(()),
        })
    }

    /// Whether everything asked for with [`go_wrong`] has happened. Back to normal.
    pub(crate) fn went_wrong() -> bool {
        FAULT.take().is_some_and(|(_, good, bad)| good == 0 && bad == 0)
    }

    /// Calls this before every block that is read on this thread.
    pub(crate) fn on_read(action: Option<Rc<dyn Fn()>>) {
        ON_READ.set(action);
    }

    pub(crate) fn fault(fault: Fault) -> io::Result<()> {
        if fault == Fault::Read
            && let Some(action) = ON_READ.with_borrow(Clone::clone)
        {
            action();
        }
        match FAULT.get() {
            Some((wrong, 0, bad)) if wrong == fault && bad > 0 => {
                FAULT.set(Some((wrong, 0, bad - 1)));
                Err(match fault {
                    Fault::OtherDisk => io::ErrorKind::CrossesDevices.into(),
                    _ => io::Error::other("the test made this go wrong"),
                })
            }
            Some((wrong, good, bad)) if wrong == fault && good > 0 => {
                FAULT.set(Some((wrong, good - 1, bad)));
                Ok(())
            }
            _ => Ok(()),
        }
    }

    /// Lets this thread make `steps` more changes. After that it can change nothing, like a dead program.
    pub(crate) fn after(steps: u32) {
        LEFT.set(Some(steps));
    }

    /// Back to normal. Returns whether the program "died".
    pub(crate) fn stop() -> bool {
        LEFT.take() == Some(0)
    }

    /// Counts nothing until [`go_on`].
    pub(crate) fn pause() -> Option<u32> {
        LEFT.take()
    }

    pub(crate) fn go_on(left: Option<u32>) {
        LEFT.set(left);
    }

    pub(crate) fn step() -> io::Result<()> {
        match LEFT.get() {
            None => Ok(()),
            Some(0) => Err(io::Error::other("the test stopped the program here")),
            Some(left) => {
                LEFT.set(Some(left - 1));
                Ok(())
            }
        }
    }
}
