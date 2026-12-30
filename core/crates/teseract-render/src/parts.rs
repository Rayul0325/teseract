//! What is there of a video that is not finished. Every run of a job adds one file with whole seconds of
//! video, or single pictures, and adds to one file with the sound.
//!
//! The files themselves say how far the video is. Nothing else is written down about it, so nothing can disagree
//! after a crash.

use std::collections::HashSet;
use std::fs::{self, File, OpenOptions};
use std::io::{self, ErrorKind, Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};

use teseract_core::Error;

use crate::disk::{Room, failed, sync_folder};
use crate::mp4::{self, Piece, Pieces};
use crate::process::Sink;
use crate::rate::first_sample;
use crate::safe::{Keeper, safe_frames};
use crate::sound::{SAMPLE_BYTES, SOUND};

const SOUND_FILE: &str = "sound.f32";

/// Finished files that have no names yet, in the folder of the job.
pub(crate) const VIDEO: &str = "video.out";
pub(crate) const WAV: &str = "sound.out";
pub(crate) const PICTURES: &str = "pictures";

/// Where the parts of one video are.
#[derive(Clone)]
pub(crate) struct Parts {
    /// The folder of this job.
    pub(crate) folder: PathBuf,
    /// For a picture sequence: the folder the pictures go to.
    pub(crate) pictures: Option<PathBuf>,
    pub(crate) fps: f64,
    pub(crate) sound: bool,
    pub(crate) total: u64,
}

/// One file of video.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct Part {
    pub(crate) name: String,
    pub(crate) frames: u64,
    pub(crate) encoding: Vec<u8>,
}

/// How far a video is.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub(crate) struct Progress {
    pub(crate) frames: u64,
    /// In order. Empty for pictures.
    pub(crate) parts: Vec<Part>,
    /// Bytes of video, or of pictures.
    pub(crate) bytes: u64,
    /// Number for the next file.
    next: u32,
}

impl Parts {
    fn sound_file(&self) -> PathBuf {
        self.folder.join(SOUND_FILE)
    }

    /// The end of the sound that belongs to this many frames.
    fn sound_end(&self, frames: u64) -> u64 {
        first_sample(frames, SOUND.rate, self.fps) * SAMPLE_BYTES
    }

    /// Looks at what is there and cuts off everything that is not whole or not in order. `sudden` means that
    /// the program ended in the middle of the work: then only what surely reached the disk counts.
    pub(crate) fn tidy(&self, sudden: bool) -> Result<Progress, Error> {
        // Only frames that have their sound count.
        let heard = if self.sound { self.frames_heard()? } else { u64::MAX };
        let safe = if sudden { safe_frames(&self.folder)? } else { u64::MAX };
        let limit = heard.min(safe).min(self.total);
        let found = match &self.pictures {
            Some(folder) => self.tidy_pictures(folder, limit)?,
            None => self.tidy_video(limit)?,
        };
        if self.sound {
            let path = self.sound_file();
            let cut = |file: File| cut_to(&file, self.sound_end(found.frames));
            match OpenOptions::new().write(true).open(&path) {
                Ok(file) => cut(file).map_err(failed(&path))?,
                Err(error) if error.kind() == ErrorKind::NotFound => {}
                Err(error) => return Err(failed(&path)(error)),
            }
        }
        Ok(found)
    }

    fn frames_heard(&self) -> Result<u64, Error> {
        let path = self.sound_file();
        let bytes = match fs::metadata(&path) {
            Ok(data) => data.len(),
            Err(error) if error.kind() == ErrorKind::NotFound => 0,
            Err(error) => return Err(failed(&path)(error)),
        };
        let (mut low, mut high) = (0, self.total);
        while low < high {
            let middle = low + (high - low).div_ceil(2);
            if self.sound_end(middle) <= bytes { low = middle } else { high = middle - 1 }
        }
        Ok(low)
    }

    fn tidy_video(&self, limit: u64) -> Result<Progress, Error> {
        let mut names = Vec::new();
        for entry in fs::read_dir(&self.folder).map_err(failed(&self.folder))? {
            let name = entry.map_err(failed(&self.folder))?.file_name();
            let name = name.to_str().unwrap_or_default();
            let number = name.strip_suffix(".mp4").and_then(|stem| stem.parse::<u32>().ok());
            if let Some(number) = number {
                names.push((number, name.to_owned()));
            }
        }
        names.sort();
        let mut found =
            Progress { next: names.last().map_or(0, |(number, _)| number + 1), ..Progress::default() };
        // From the first fragment that has to go, everything after it goes too.
        let mut cut = false;
        for (_, name) in names {
            let path = self.folder.join(&name);
            let inside = mp4::fragments_of(&path).map_err(failed(&path))?;
            let (mut frames, mut end) = (0, 0);
            for (fragment_end, count) in &inside.ends {
                cut |= found.frames + frames + count > limit;
                if cut {
                    break;
                }
                frames += count;
                end = *fragment_end;
            }
            if frames == 0 {
                fs::remove_file(&path).map_err(failed(&path))?;
                // Coming back after a power cut, it would lie before the parts that are made from now on.
                sync_folder(&self.folder);
                continue;
            }
            let file = OpenOptions::new().write(true).open(&path).map_err(failed(&path))?;
            cut_to(&file, end).map_err(failed(&path))?;
            found.frames += frames;
            found.bytes += end;
            found.parts.push(Part { name, frames, encoding: inside.encoding });
        }
        Ok(found)
    }

    fn tidy_pictures(&self, folder: &Path, limit: u64) -> Result<Progress, Error> {
        fs::create_dir_all(folder).map_err(failed(folder))?;
        let mut there = HashSet::new();
        let mut bytes = 0;
        for entry in fs::read_dir(folder).map_err(failed(folder))? {
            let entry = entry.map_err(failed(folder))?;
            if let Some(frame) = entry.file_name().to_str().and_then(picture_number) {
                there.insert(frame);
                bytes += entry.metadata().map_or(0, |data| data.len());
            }
        }
        let mut frames = (0..limit).find(|frame| !there.contains(frame)).unwrap_or(limit);
        // The last one may be cut short, because the disk was full.
        while frames > 0 && !is_whole_png(&folder.join(picture_name(frames - 1))) {
            frames -= 1;
        }
        // A picture after a gap would look like part of the video.
        for frame in there.into_iter().filter(|frame| *frame >= frames) {
            let path = folder.join(picture_name(frame));
            fs::remove_file(&path).map_err(failed(&path))?;
        }
        Ok(Progress { frames, bytes, ..Progress::default() })
    }

    /// Where the sound of the next frames goes.
    pub(crate) fn add_sound(&self) -> Result<Option<SoundPart>, Error> {
        if !self.sound {
            return Ok(None);
        }
        let path = self.sound_file();
        let file = OpenOptions::new().append(true).create(true).open(&path).map_err(failed(&path))?;
        Ok(Some(SoundPart { file, path }))
    }

    /// Where the next frames go.
    pub(crate) fn sink(&self, progress: &Progress, room: Room) -> Result<PartSink, Error> {
        let sound = self.sound.then(|| self.sound_file());
        let safe = Some(Keeper::start(&self.folder, sound, progress.frames)?);
        Ok(match &self.pictures {
            Some(folder) => PartSink::Pictures(PictureSink {
                folder: folder.clone(),
                next: progress.frames,
                splitter: Splitter::default(),
                room,
                safe,
            }),
            None => PartSink::Video(VideoSink {
                path: self.folder.join(part_name(progress.next)),
                file: None,
                pieces: Pieces::default(),
                kept: progress.bytes,
                room,
                frames: progress.frames,
                safe,
            }),
        })
    }

    /// Throws away what was made since `progress`.
    pub(crate) fn forget(&self, progress: &Progress) -> Result<(), Error> {
        let gone = match &self.pictures {
            Some(folder) => folder.join(picture_name(progress.frames)),
            None => self.folder.join(part_name(progress.next)),
        };
        // Pictures after a gap are removed the next time someone looks.
        match fs::remove_file(&gone) {
            Err(error) if error.kind() != ErrorKind::NotFound => Err(failed(&gone)(error)),
            _ => Ok(()),
        }?;
        sync_folder(&self.folder);
        Ok(())
    }

    /// Where a part goes that is encoded once more, before it takes the place of the first one.
    pub(crate) fn sink_again(&self, progress: &Progress, room: Room) -> Result<(PartSink, PathBuf), Error> {
        let path = self.folder.join("again.part");
        if path.exists() {
            fs::remove_file(&path).map_err(failed(&path))?;
        }
        let sink = VideoSink {
            path: path.clone(),
            file: None,
            pieces: Pieces::default(),
            kept: progress.bytes,
            room,
            frames: 0,
            safe: None,
        };
        Ok((PartSink::Video(sink), path))
    }

    /// The sound so far, and how many samples the whole video has.
    pub(crate) fn whole_sound(&self) -> Option<(PathBuf, u64)> {
        self.sound.then(|| (self.sound_file(), first_sample(self.total, SOUND.rate, self.fps)))
    }
}

/// Makes a file shorter, for good: a part that has its old length again after a power cut would hold frames twice.
fn cut_to(file: &File, length: u64) -> io::Result<()> {
    if file.metadata()?.len() != length {
        file.set_len(length)?;
        file.sync_all()?;
    }
    Ok(())
}

fn part_name(number: u32) -> String {
    format!("{number:04}.mp4")
}

/// `000000.png`, counted from 0 like the frames of the camera data.
pub(crate) fn picture_name(frame: u64) -> String {
    format!("{frame:06}.png")
}

fn picture_number(name: &str) -> Option<u64> {
    let frame = name.strip_suffix(".png")?.parse().ok()?;
    (picture_name(frame) == name).then_some(frame)
}

pub(crate) struct SoundPart {
    file: File,
    path: PathBuf,
}

impl SoundPart {
    pub(crate) fn add(&mut self, bytes: &[u8]) -> Result<(), Error> {
        self.file.write_all(bytes).map_err(failed(&self.path))
    }
}

pub(crate) enum PartSink {
    Video(VideoSink),
    Pictures(PictureSink),
}

impl Sink for PartSink {
    fn take(&mut self, bytes: &[u8]) -> Result<u64, Error> {
        match self {
            Self::Video(sink) => sink.take(bytes),
            Self::Pictures(sink) => sink.take(bytes),
        }
    }

    fn close(&mut self) -> Result<(), Error> {
        if let Self::Video(VideoSink { file: Some(file), path, .. }) = self {
            file.sync_all().map_err(failed(path))?;
        }
        let (Self::Video(VideoSink { safe, .. }) | Self::Pictures(PictureSink { safe, .. })) = self;
        safe.as_mut().map_or(Ok(()), Keeper::finish)
    }
}

/// Writes whole fragments into one file.
pub(crate) struct VideoSink {
    path: PathBuf,
    file: Option<File>,
    pieces: Pieces,
    /// Bytes of the video so far.
    kept: u64,
    room: Room,
    /// Frames of the video so far.
    frames: u64,
    safe: Option<Keeper>,
}

impl VideoSink {
    fn take(&mut self, bytes: &[u8]) -> Result<u64, Error> {
        let Self { path, file, pieces, kept, room, frames: all, safe } = self;
        let (mut count, mut problem) = (0, None);
        let result = pieces.push(bytes, |piece| {
            let (bytes, frames) = match piece {
                Piece::Head(bytes) => (bytes, 0),
                Piece::Fragment { bytes, frames } => (bytes, frames),
            };
            *kept += bytes.len() as u64;
            // In the end the finished video lies next to its parts for a moment, so all of it is needed twice.
            if let Err(full) = room.check(*kept + bytes.len() as u64) {
                problem = Some(full);
                return Err(io::Error::from(ErrorKind::StorageFull));
            }
            let file = match file {
                Some(file) => file,
                None => file.insert(OpenOptions::new().write(true).create_new(true).open(&*path)?),
            };
            file.write_all(&bytes)?;
            count += frames;
            *all += frames;
            if let Some(safe) = safe.as_mut().filter(|_| frames > 0)
                && let Err(error) = safe.add(path.clone(), *all)
            {
                problem = Some(error);
                return Err(io::Error::other("the video cannot be saved"));
            }
            Ok(())
        });
        match (problem, result) {
            (Some(problem), _) => Err(problem),
            (None, Err(error)) => Err(failed(path)(error)),
            (None, Ok(())) => Ok(count),
        }
    }
}

/// Writes one file for each picture.
pub(crate) struct PictureSink {
    folder: PathBuf,
    next: u64,
    splitter: Splitter,
    room: Room,
    safe: Option<Keeper>,
}

impl PictureSink {
    fn take(&mut self, bytes: &[u8]) -> Result<u64, Error> {
        let Self { folder, next, splitter, room, safe } = self;
        let mut count = 0;
        splitter.push(bytes, |picture| {
            room.check(picture.len() as u64)?;
            let path = folder.join(picture_name(*next));
            fs::write(&path, picture).map_err(failed(&path))?;
            *next += 1;
            count += 1;
            if let Some(safe) = safe {
                safe.add(path, *next)?;
            }
            Ok(())
        })?;
        Ok(count)
    }
}

const PNG_START: &[u8; 8] = b"\x89PNG\r\n\x1a\n";

/// Cuts a stream of PNG pictures into single ones.
#[derive(Default)]
struct Splitter {
    waiting: Vec<u8>,
    /// How far the first waiting picture was looked through.
    seen: usize,
}

impl Splitter {
    fn push(&mut self, bytes: &[u8], mut each: impl FnMut(&[u8]) -> Result<(), Error>) -> Result<(), Error> {
        self.waiting.extend_from_slice(bytes);
        let mut start = 0;
        loop {
            let waiting = &self.waiting[start..];
            if self.seen == 0 {
                match waiting.first_chunk::<8>() {
                    None => break,
                    Some(PNG_START) => self.seen = 8,
                    Some(_) => return Err(Error::internal("ffmpeg wrote something that is not PNG")),
                }
            }
            // Each chunk: length, name, content, check value.
            let Some(head) = waiting.get(self.seen..).and_then(|rest| rest.first_chunk::<8>()) else { break };
            let [a, b, c, d, name @ ..] = *head;
            let end = self.seen + 12 + u32::from_be_bytes([a, b, c, d]) as usize;
            if waiting.len() < end {
                break;
            }
            self.seen = end;
            if &name == b"IEND" {
                each(&waiting[..end])?;
                start += end;
                self.seen = 0;
            }
        }
        self.waiting.drain(..start);
        Ok(())
    }
}

/// Whether a file is one whole PNG with every check value right.
fn is_whole_png(path: &Path) -> bool {
    let read = || -> io::Result<bool> {
        let mut file = File::open(path)?;
        let length = file.seek(SeekFrom::End(0))?;
        file.rewind()?;
        let mut bytes = Vec::with_capacity(length as usize);
        file.read_to_end(&mut bytes)?;
        let Some(mut rest) = bytes.strip_prefix(PNG_START) else { return Ok(false) };
        while let Some((head, after)) = rest.split_first_chunk::<4>() {
            let length = u32::from_be_bytes(*head) as usize + 4;
            let Some((content, after)) = after.split_at_checked(length) else { return Ok(false) };
            let Some((sum, after)) = after.split_first_chunk::<4>() else { return Ok(false) };
            if crc32fast::hash(content) != u32::from_be_bytes(*sum) {
                return Ok(false);
            }
            if content.starts_with(b"IEND") {
                return Ok(after.is_empty());
            }
            rest = after;
        }
        Ok(false)
    };
    read().unwrap_or(false)
}

#[cfg(test)]
mod tests {
    use std::sync::Arc;

    use super::*;

    fn chunk(name: &[u8; 4], content: &[u8]) -> Vec<u8> {
        let named = [name, content].concat();
        let sum = crc32fast::hash(&named).to_be_bytes();
        [&(content.len() as u32).to_be_bytes()[..], &named, &sum].concat()
    }

    fn png(content: &[u8]) -> Vec<u8> {
        [&PNG_START[..], &chunk(b"IDAT", content), &chunk(b"IEND", b"")].concat()
    }

    fn room(folder: &Path, free: u64) -> Room {
        Room { folder: folder.to_path_buf(), free: Arc::new(move |_| Some(free)), spare: 1000 }
    }

    fn parts(folder: &Path, pictures: bool, sound: bool) -> Parts {
        let pictures = pictures.then(|| folder.join("shot"));
        Parts { folder: folder.to_path_buf(), pictures, fps: 60.0, sound, total: 100 }
    }

    /// The content holds the end mark of a PNG, which must not fool anyone.
    #[test]
    fn pictures_are_split_however_they_arrive() {
        let all = [png(b"one"), png(b"IEND\0\0\0\0IEND"), png(b"")];
        for step in [1, 5, 1000] {
            let (mut splitter, mut found) = (Splitter::default(), Vec::new());
            for bytes in all.concat().chunks(step) {
                splitter
                    .push(bytes, |picture| {
                        found.push(picture.to_vec());
                        Ok(())
                    })
                    .unwrap();
            }
            assert_eq!(found, all);
        }
        assert!(Splitter::default().push(b"no picture at all", |_| Ok(())).is_err());
    }

    #[test]
    fn only_whole_pictures_in_a_row_count() {
        let dir = tempfile::tempdir().unwrap();
        let parts = parts(dir.path(), true, false);
        assert_eq!(parts.tidy(false).unwrap().frames, 0);
        let mut sink = parts.sink(&Progress::default(), room(dir.path(), u64::MAX)).unwrap();
        for frame in 0..10_u8 {
            assert_eq!(sink.take(&png(&[frame])).unwrap(), 1);
        }
        sink.close().unwrap();
        assert_eq!(parts.tidy(true).unwrap().frames, 10);
        let path = |frame| dir.path().join("shot").join(picture_name(frame));
        let whole = fs::read(path(9)).unwrap();
        fs::write(path(9), &whole[..whole.len() - 1]).unwrap();
        assert_eq!(parts.tidy(false).unwrap().frames, 9);
        assert!(!path(9).exists());
        // Without the list, nobody knows what a power cut has left of the pictures.
        fs::write(dir.path().join("safe.txt"), "6\n7").unwrap();
        assert_eq!(parts.tidy(true).unwrap().frames, 6);
        fs::remove_file(path(2)).unwrap();
        // What the user put there stays.
        fs::write(dir.path().join("shot/mine.png"), "x").unwrap();
        fs::write(dir.path().join("shot/7.png"), "x").unwrap();
        assert_eq!(parts.tidy(false).unwrap().frames, 2);
        assert!(!path(3).exists() && dir.path().join("shot/mine.png").exists());
        assert!(dir.path().join("shot/7.png").exists());
    }

    #[test]
    fn frames_without_their_sound_do_not_count() {
        let dir = tempfile::tempdir().unwrap();
        let parts = parts(dir.path(), true, true);
        parts.tidy(false).unwrap();
        let mut sink = parts.sink(&Progress::default(), room(dir.path(), u64::MAX)).unwrap();
        for _ in 0..5 {
            sink.take(&png(b"x")).unwrap();
        }
        assert_eq!(parts.tidy(false).unwrap().frames, 0);
        for _ in 0..5 {
            sink = parts.sink(&Progress::default(), room(dir.path(), u64::MAX)).unwrap();
            sink.take(&png(b"x")).unwrap();
        }
        let mut sound = parts.add_sound().unwrap().unwrap();
        sound.add(&[1; 6400]).unwrap();
        sound.add(&[1; 6399]).unwrap();
        assert_eq!(parts.tidy(false).unwrap().frames, 1);
        assert_eq!(fs::metadata(dir.path().join(SOUND_FILE)).unwrap().len(), 6400);
    }

    /// Fragments as an encoder makes them, with nothing in them.
    fn video(fragments: &[u32]) -> Vec<u8> {
        let make = |kind: &[u8; 4], content: &[u8]| {
            [&(content.len() as u32 + 8).to_be_bytes()[..], kind, content].concat()
        };
        let head = [b"stbl", b"minf", b"mdia", b"trak", b"moov"];
        let mut all = head.iter().fold(make(b"stsd", b"how"), |content, kind| make(kind, &content));
        for frames in fragments {
            let list = make(b"trun", &[&[0; 4][..], &frames.to_be_bytes()].concat());
            all.extend(make(b"moof", &make(b"traf", &list)));
            all.extend(make(b"mdat", b"pictures"));
        }
        all
    }

    /// Without its sound, a second of video goes, and with it everything that comes later, even if that would fit.
    #[test]
    fn nothing_stays_after_a_gap() {
        let dir = tempfile::tempdir().unwrap();
        let parts = parts(dir.path(), false, true);
        for (name, fragments) in [("0000.mp4", &[10, 10][..]), ("0001.mp4", &[30, 5]), ("0002.mp4", &[1])] {
            fs::write(dir.path().join(name), video(fragments)).unwrap();
        }
        fs::write(dir.path().join(SOUND_FILE), vec![0; 6400 * 26]).unwrap();
        let found = parts.tidy(false).unwrap();
        assert_eq!((found.frames, found.parts.len(), found.next), (20, 1, 3));
        assert!(!dir.path().join("0002.mp4").exists());
        // After a sudden end only what is surely on the disk counts.
        fs::write(dir.path().join("safe.txt"), "10\n").unwrap();
        assert_eq!(parts.tidy(true).unwrap().frames, 10);
    }

    #[test]
    fn a_nearly_full_disk_is_noticed_before_it_is_full() {
        let dir = tempfile::tempdir().unwrap();
        let parts = parts(dir.path(), true, false);
        parts.tidy(false).unwrap();
        let mut sink = parts.sink(&Progress::default(), room(dir.path(), 1010)).unwrap();
        let error = sink.take(&png(b"x")).unwrap_err();
        assert!(matches!(error, Error::DiskFull { .. }), "{error}");
        assert_eq!(parts.tidy(false).unwrap().frames, 0);
    }
}
