//! Making sure that what was made is really on the disk, and knowing how much of it is.
//!
//! The system keeps written data in memory for a while. After a power cut a file can have its full length and hold only
//! zeros. So a thread of its own asks the system to write everything out, again and again while a video is made,
//! and then adds a line to a list: so many frames are safe. After a sudden end, only those count.

use std::collections::BTreeSet;
use std::fs::{self, File, OpenOptions};
use std::io::{self, ErrorKind, Write};
use std::path::{Path, PathBuf};
use std::sync::mpsc::{self, Receiver, Sender};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

use teseract_core::Error;

use crate::disk::{failed, rename, sync_file, sync_folder};

/// In the folder of the job. One number on each line; the last whole line counts.
const LIST: &str = "safe.txt";
/// Pictures are many small files, and a disk is much quicker when it gets several at once.
const AT_ONCE: usize = 8;
/// A power cut costs about this much time of making a video.
const EVERY: Duration = Duration::from_secs(1);

/// How many frames were safe before the program ended.
pub(crate) fn safe_frames(folder: &Path) -> Result<u64, Error> {
    let path = folder.join(LIST);
    match fs::read_to_string(&path) {
        Ok(text) => {
            let whole = text.rsplit_once('\n').map_or("", |(whole, _)| whole);
            Ok(whole.lines().last().and_then(|line| line.parse().ok()).unwrap_or(0))
        }
        Err(error) if matches!(error.kind(), ErrorKind::NotFound | ErrorKind::InvalidData) => Ok(0),
        Err(error) => Err(failed(&path)(error)),
    }
}

/// The thread, for one run.
pub(crate) struct Keeper {
    news: Option<Sender<(PathBuf, u64)>>,
    thread: Option<JoinHandle<Result<(), Error>>>,
}

impl Keeper {
    /// Begins a new list. `frames` were made before and are safe; everything later in the old list was thrown away.
    pub(crate) fn start(folder: &Path, sound: Option<PathBuf>, frames: u64) -> Result<Self, Error> {
        let (path, new) = (folder.join(LIST), folder.join("safe.new"));
        let begin = || {
            let mut list = File::create(&new)?;
            writeln!(list, "{frames}")?;
            list.sync_all()?;
            drop(list);
            rename(&new, &path)?;
            OpenOptions::new().append(true).open(&path)
        };
        let list = begin().map_err(failed(&path))?;
        let (tell, news) = mpsc::channel();
        let work = move || keep(&news, sound.as_deref(), list).map_err(|(path, error)| failed(&path)(error));
        let thread =
            thread::Builder::new().name("video-safe".to_owned()).spawn(work).map_err(Error::internal)?;
        Ok(Self { news: Some(tell), thread: Some(thread) })
    }

    /// `file` was written, and with it there are this many frames of the video. Fails if something before it could not
    /// be saved: then there is no sense in making more.
    pub(crate) fn add(&mut self, file: PathBuf, frames: u64) -> Result<(), Error> {
        match self.news.as_ref().map(|news| news.send((file, frames))) {
            Some(Ok(())) => Ok(()),
            _ => self.finish().and_then(|()| Err(Error::internal("the thread that saves videos is gone"))),
        }
    }

    /// Waits until everything is safe.
    pub(crate) fn finish(&mut self) -> Result<(), Error> {
        self.news = None;
        let ended = self.thread.take().map(JoinHandle::join);
        ended
            .unwrap_or(Ok(Ok(())))
            .unwrap_or_else(|_| Err(Error::internal("the thread that saves videos panicked")))
    }
}

fn keep(
    news: &Receiver<(PathBuf, u64)>,
    sound: Option<&Path>,
    mut list: File,
) -> Result<(), (PathBuf, io::Error)> {
    while let Ok((file, mut frames)) = news.recv() {
        let mut files = BTreeSet::from([file]);
        // While a file is written out, nobody can add to it. So this is done now and then, not all the time.
        let until = Instant::now() + EVERY;
        while let Ok((file, now)) = news.recv_timeout(until.saturating_duration_since(Instant::now())) {
            files.insert(file);
            frames = now;
        }
        // The sound of a frame is written before the frame goes to the encoder, so it is there by now.
        files.extend(sound.map(Path::to_path_buf));
        let folders: BTreeSet<_> =
            files.iter().filter_map(|file| file.parent()).map(Path::to_path_buf).collect();
        let files: Vec<_> = files.into_iter().collect();
        let share = files.len().div_ceil(AT_ONCE);
        thread::scope(|scope| {
            let sync_all = |files: &[PathBuf]| {
                files.iter().try_for_each(|file| sync_file(file).map_err(|error| (file.clone(), error)))
            };
            let work: Vec<_> =
                files.chunks(share).map(|files| scope.spawn(move || sync_all(files))).collect();
            work.into_iter().try_for_each(|work| {
                work.join().unwrap_or_else(|_| Err((PathBuf::new(), io::Error::other("saving panicked"))))
            })
        })?;
        folders.iter().for_each(|folder| sync_folder(folder));
        let add = |list: &mut File| {
            writeln!(list, "{frames}")?;
            list.sync_data()
        };
        add(&mut list).map_err(|error| (files.first().cloned().unwrap_or_default(), error))?;
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_whole_lines_of_the_list_count() {
        let dir = tempfile::tempdir().unwrap();
        for (text, frames) in
            [("", 0), ("12", 0), ("12\n", 12), ("12\n24\n3", 24), ("12\nx\n", 0), ("\0\0", 0)]
        {
            fs::write(dir.path().join(LIST), text).unwrap();
            assert_eq!(safe_frames(dir.path()).unwrap(), frames, "{text:?}");
        }
        fs::remove_file(dir.path().join(LIST)).unwrap();
        assert_eq!(safe_frames(dir.path()).unwrap(), 0);
    }

    #[test]
    fn the_list_grows_and_begins_anew() {
        let dir = tempfile::tempdir().unwrap();
        let mut keeper = Keeper::start(dir.path(), None, 5).unwrap();
        assert_eq!(safe_frames(dir.path()).unwrap(), 5);
        for frame in 6..40 {
            let file = dir.path().join(format!("{frame}.png"));
            fs::write(&file, "picture").unwrap();
            keeper.add(file, frame).unwrap();
        }
        keeper.finish().unwrap();
        assert_eq!(safe_frames(dir.path()).unwrap(), 39);
        // Some of it was thrown away.
        Keeper::start(dir.path(), None, 7).unwrap().finish().unwrap();
        assert_eq!(safe_frames(dir.path()).unwrap(), 7);
        let mut keeper = Keeper::start(dir.path(), None, 7).unwrap();
        keeper.add(dir.path().join("missing.png"), 8).unwrap();
        assert!(keeper.finish().is_err());
        assert_eq!(safe_frames(dir.path()).unwrap(), 7);
    }
}
