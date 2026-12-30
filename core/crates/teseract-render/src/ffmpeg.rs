//! Finding an ffmpeg and an encoder that really work for a video.
//!
//! What ffmpeg says about itself does not help: it lists the encoders for every graphics card, whether or not
//! there is one. So each is tried with a few pictures of the right size. And because a program that cannot do the last
//! step would only be noticed after everything was drawn, that step is tried too: joining two parts, with sound.

use std::collections::{HashMap, HashSet};
use std::fs::{self, File};
use std::io::{self, Write};
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::time::{Duration, Instant};

use serde::{Deserialize, Serialize};
use teseract_core::{Error, ExportFormat, Text};

use crate::disk::{Room, failed};
use crate::encoder::{Encoder, Shape, encoders, join_arguments};
use crate::fetch::{Build, Fetch, NotFetched, install};
use crate::lock;
use crate::mp4::{self, Piece, Pieces};
use crate::process::{Broken, Encoding, Feed, Sink, quiet_command, run_to_end};
use crate::rate::Rate;
use crate::sound::{SAMPLE_BYTES, SOUND};
use crate::stop::Stop;

/// Enough to fill the queues inside an encoder a little.
const TRIAL_FRAMES: u64 = 8;
/// Starting the graphics card for the first time can take some seconds.
const TRIAL_TIME: Duration = Duration::from_secs(20);

/// How often somebody who waits for the trial of another video looks whether it is over.
const A_MOMENT: Duration = Duration::from_millis(5);

/// An encoder that worked.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct Tool {
    pub(crate) program: PathBuf,
    pub(crate) encoder: &'static Encoder,
}

/// What a program is needed for.
pub(crate) struct Need<'a> {
    pub(crate) shape: Shape,
    pub(crate) sound: bool,
    /// A folder for trying things out, on the disk where the video will be.
    pub(crate) folder: &'a Path,
    /// What broke while making this very video.
    pub(crate) broken: &'a [Broke],
    /// Those of them that broke in this run. They are never taken again, not even as the last resort.
    pub(crate) just_broken: &'a [Broke],
    /// Download ours if nothing else works.
    pub(crate) download: bool,
    /// Take what broke before rather than nothing. A graphics card stays out: there is always something else.
    pub(crate) last_resort: bool,
}

/// Something that broke while a video was made.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub(crate) struct Broke {
    pub(crate) program: PathBuf,
    /// The name of an encoder, or [`JOINING`].
    pub(crate) what: String,
}

/// Putting the parts together.
pub(crate) const JOINING: &str = "join";

impl Need<'_> {
    fn allows(&self, program: &Path, encoder: &Encoder) -> bool {
        let is_in = |list: &[Broke], what: &str| {
            list.iter().any(|broke| broke.program == program && broke.what == what)
        };
        if is_in(self.just_broken, encoder.name) || is_in(self.just_broken, JOINING) {
            return false;
        }
        let broke = |what: &str| is_in(self.broken, what);
        if encoder.is_card() {
            // The card is the same, whichever program uses it.
            !self.broken.iter().any(|broke| broke.what == encoder.name)
                && (self.last_resort || !broke(JOINING))
        } else {
            self.last_resort || !(broke(encoder.name) || broke(JOINING))
        }
    }
}

/// Why there is none.
#[derive(Debug)]
pub(crate) enum NoTool {
    Error(Error),
    Stopped,
}

pub(crate) struct Ffmpeg {
    /// Where we keep the one we downloaded.
    pub(crate) bin: Room,
    /// Folders to look for one that the user has.
    pub(crate) search: Vec<PathBuf>,
    pub(crate) graphics_card: bool,
    pub(crate) build: Option<Build>,
    pub(crate) fetch: Box<dyn Fetch>,
    /// What worked before.
    pub(crate) known: Mutex<HashMap<(PathBuf, Shape), &'static Encoder>>,
    /// Programs that can join parts of this format, with sound or without.
    pub(crate) joins: Mutex<HashSet<(PathBuf, ExportFormat, bool)>>,
    /// What is being tried now. Whoever wants the same waits for that instead of trying it a second time beside it.
    pub(crate) trying: Mutex<HashSet<(PathBuf, Shape)>>,
    /// Held while downloading, so that two videos do not both do it.
    pub(crate) getting: Mutex<()>,
}

/// The folders where an ffmpeg may be. A game that was not started from a terminal does not get the folders of
/// Homebrew in its `PATH`.
pub(crate) fn usual_folders() -> Vec<PathBuf> {
    let path = std::env::var_os("PATH").unwrap_or_default();
    let mut all: Vec<_> = std::env::split_paths(&path).filter(|folder| folder.is_absolute()).collect();
    if cfg!(unix) {
        all.extend(["/opt/homebrew/bin", "/usr/local/bin", "/usr/bin"].map(PathBuf::from));
    }
    let mut seen = std::collections::HashSet::new();
    all.retain(|folder| seen.insert(folder.clone()));
    all
}

/// This program is being tried for this. Over when it is dropped.
struct Trying<'a> {
    all: &'a Mutex<HashSet<(PathBuf, Shape)>>,
    key: (PathBuf, Shape),
}

impl Drop for Trying<'_> {
    fn drop(&mut self) {
        lock(self.all).remove(&self.key);
    }
}

impl Ffmpeg {
    /// The turn to try this. Waits while somebody else does.
    fn turn(&self, key: &(PathBuf, Shape), stop: &Stop) -> Result<Trying<'_>, NoTool> {
        while !lock(&self.trying).insert(key.clone()) {
            if stop.asked() {
                return Err(NoTool::Stopped);
            }
            std::thread::sleep(A_MOMENT);
        }
        Ok(Trying { all: &self.trying, key: key.clone() })
    }

    /// The programs that are there, but not ours. The one in the settings may not be.
    fn others(&self, setting: Option<&Path>) -> Vec<PathBuf> {
        let name = format!("ffmpeg{}", std::env::consts::EXE_SUFFIX);
        let found = self.search.iter().map(|folder| folder.join(&name)).filter(|path| path.is_file());
        setting.map(Path::to_path_buf).into_iter().chain(found).collect()
    }

    /// There is a program, and nobody knows yet whether it can make this.
    pub(crate) fn has_untried(&self, setting: Option<&Path>, shape: &Shape) -> bool {
        let ours = self.build.as_ref().map(|build| build.place(&self.bin.folder));
        let mut all = self.others(setting).into_iter().chain(ours).filter(|path| path.is_file()).peekable();
        let known = lock(&self.known);
        all.peek().is_some() && all.all(|program| !known.contains_key(&(program, *shape)))
    }

    /// The first of these that works: the one in the settings, one on the computer, ours. If none does, ours is
    /// downloaded.
    ///
    /// Without [`Need::download`] this takes only as long as the trials.
    pub(crate) fn choose(
        &self,
        setting: Option<&Path>,
        need: &Need<'_>,
        stop: &Stop,
        tell: &(dyn Fn(u64, u64) + Sync),
        log: &dyn Fn(&str),
    ) -> Result<Tool, NoTool> {
        let mut all = self.others(setting);
        for program in &all {
            if let Some(tool) = self.works(program, need, stop, log)? {
                return Ok(tool);
            }
        }
        let unavailable = || NoTool::Error(Error::FfmpegUnavailable);
        let Some(build) = &self.build else { return Err(self.nothing(&all, need, stop, log)) };
        let ours = build.place(&self.bin.folder);
        // Another video may be downloading it, which takes long. Whoever may not do that does not wait for it either: it gets
        // its name only when it is whole.
        let _getting = need.download.then(|| self.wait_for_others(stop)).transpose()?;
        if ours.is_file() {
            if let Some(tool) = self.works(&ours, need, stop, log)? {
                return Ok(tool);
            }
            // The same one again would not work either.
            if fs::metadata(&ours).is_ok_and(|data| data.len() == build.program_size) {
                all.push(ours);
                return Err(self.nothing(&all, need, stop, log));
            }
            log("the downloaded ffmpeg is damaged, getting it again");
        }
        if !need.download {
            return Err(self.nothing(&all, need, stop, log));
        }
        let ours = install(build, &*self.fetch, &self.bin, stop, tell).map_err(|why| match why {
            NotFetched::Error(error) => NoTool::Error(error),
            NotFetched::Stopped => NoTool::Stopped,
            NotFetched::Unavailable(why) => {
                log(&format!("no ffmpeg: {why}"));
                unavailable()
            }
        })?;
        if let Some(tool) = self.works(&ours, need, stop, log)? {
            return Ok(tool);
        }
        all.push(ours);
        Err(self.nothing(&all, need, stop, log))
    }

    /// Why none of these can do it: if one can make an ordinary video, it is this video that is not possible.
    fn nothing(&self, all: &[PathBuf], need: &Need<'_>, stop: &Stop, log: &dyn Fn(&str)) -> NoTool {
        let simple = Need { shape: simple(), broken: &[], just_broken: &[], last_resort: true, ..*need };
        for program in all {
            match self.works(program, &simple, stop, log) {
                Ok(Some(_)) => return NoTool::Error(impossible(&need.shape)),
                Ok(None) => {}
                Err(why) => return why,
            }
        }
        NoTool::Error(Error::FfmpegUnavailable)
    }

    fn wait_for_others(&self, stop: &Stop) -> Result<std::sync::MutexGuard<'_, ()>, NoTool> {
        loop {
            match self.getting.try_lock() {
                Ok(guard) => return Ok(guard),
                Err(std::sync::TryLockError::Poisoned(guard)) => return Ok(guard.into_inner()),
                Err(std::sync::TryLockError::WouldBlock) if stop.asked() => return Err(NoTool::Stopped),
                Err(std::sync::TryLockError::WouldBlock) => std::thread::sleep(crate::process::LOOK),
            }
        }
    }

    /// Something broke with this program: try again next time instead of trusting what was known.
    pub(crate) fn forget(&self, program: &Path) {
        lock(&self.known).retain(|(known, _), _| known != program);
        lock(&self.joins).retain(|(known, ..)| known != program);
    }

    /// The best encoder of this program that can make this video. `None` if there is none, or if the program cannot do
    /// the last step.
    fn works(
        &self,
        program: &Path,
        need: &Need<'_>,
        stop: &Stop,
        log: &dyn Fn(&str),
    ) -> Result<Option<Tool>, NoTool> {
        let shape = &need.shape;
        let fits =
            |encoder: &&Encoder| (self.graphics_card || !encoder.is_card()) && need.allows(program, encoder);
        let tool = |encoder| Some(Tool { program: program.to_path_buf(), encoder });
        let key = (program.to_path_buf(), *shape);
        let join = (program.to_path_buf(), shape.format, need.sound);
        let can_join = || shape.format == ExportFormat::PngSequence || lock(&self.joins).contains(&join);
        let known = || lock(&self.known).get(&key).copied().filter(|one| fits(one) && can_join());
        if let Some(encoder) = known() {
            return Ok(tool(encoder));
        }
        let _turn = self.turn(&key, stop)?;
        // Whoever had the turn before may have found it.
        if let Some(encoder) = known() {
            return Ok(tool(encoder));
        }
        let can_join = can_join();
        for encoder in encoders(shape.format).iter().filter(fits) {
            if stop.asked() {
                return Err(NoTool::Stopped);
            }
            let folder = need.folder.join("trial");
            let _ = fs::remove_dir_all(&folder);
            let made = fs::create_dir_all(&folder).map_err(|error| Broken::Place(failed(&folder)(error)));
            let encoded = made.and_then(|()| try_encoding(program, encoder, shape, &folder, stop));
            let encodes = encoded.is_ok();
            let result = match encoded {
                Ok(()) if !can_join => try_joining(program, need, &folder, stop),
                encoded => encoded,
            };
            let _ = fs::remove_dir_all(&folder);
            let why = match result {
                Ok(()) => {
                    lock(&self.known).insert(key, encoder);
                    lock(&self.joins).insert(join);
                    return Ok(tool(encoder));
                }
                Err(Broken::Dropped) => return Err(NoTool::Stopped),
                // That is not the fault of the program.
                Err(Broken::Place(full @ Error::DiskFull { .. })) => return Err(NoTool::Error(full)),
                Err(Broken::Place(error)) => error.to_string(),
                Err(Broken::Encoder(why) | Broken::Lost(why)) => why,
            };
            log(&format!("{} with {} does not work: {why}", encoder.name, program.display()));
            if encodes {
                // Another encoder of the same program would not help.
                return Ok(None);
            }
        }
        Ok(None)
    }
}

/// A video every ffmpeg with x264 can make. Tells a broken program from a video that is not possible.
fn simple() -> Shape {
    Shape {
        format: ExportFormat::Mp4H264,
        width: 320,
        height: 180,
        rate: Rate { num: 30, den: 1 },
        kilobits: 1_000,
    }
}

fn impossible(shape: &Shape) -> Error {
    let (width, height) = (shape.width, shape.height);
    Error::Unsupported {
        problem: Text::new(
            format!("이 크기와 형식으로는 영상을 만들 수 없어요 ({width}x{height}, {}).", shape.format),
            format!("A video of this size and kind cannot be made ({width}x{height}, {}).", shape.format),
        ),
        fix: Text::new(
            "1920x1080처럼 흔히 쓰는 크기로 바꾸거나 다른 형식을 골라 주세요.",
            "Use a common size like 1920x1080, or choose another format.",
        ),
    }
}

/// Counts what comes out. Video is written into a file, for [`try_joining`].
enum Counting {
    Video(Pieces, File),
    Png(u64),
}

impl Sink for Counting {
    fn take(&mut self, bytes: &[u8]) -> Result<u64, Error> {
        let mut count = 0;
        match self {
            Self::Video(pieces, file) => pieces
                .push(bytes, |piece| match piece {
                    Piece::Head(bytes) => file.write_all(&bytes),
                    Piece::Fragment { bytes, frames } => {
                        count += frames;
                        file.write_all(&bytes)
                    }
                })
                .map_err(failed(Path::new("trial")))?,
            // One is as good as the next here: that something comes is enough.
            Self::Png(left) => count = std::mem::take(left),
        }
        Ok(count)
    }

    fn close(&mut self) -> Result<(), Error> {
        Ok(())
    }
}

const TRIAL_PART: &str = "part.mp4";

fn try_encoding(
    program: &Path,
    encoder: &Encoder,
    shape: &Shape,
    folder: &Path,
    stop: &Stop,
) -> Result<(), Broken> {
    let broken = |error: io::Error| Broken::Encoder(error.to_string());
    let sink = match shape.format {
        ExportFormat::PngSequence => Counting::Png(TRIAL_FRAMES),
        ExportFormat::Mp4H264 | ExportFormat::Mp4H265 => {
            let path = folder.join(TRIAL_PART);
            let file = File::create(&path).map_err(|error| Broken::Place(failed(&path)(error)))?;
            Counting::Video(Pieces::default(), file)
        }
    };
    let mut command = quiet_command(program);
    command.args(encoder.arguments(shape));
    let mut encoding = Encoding::start(&mut command, shape, sink, TRIAL_TIME).map_err(broken)?;
    for frame in 0..TRIAL_FRAMES {
        let mut picture = encoding.buffer(stop)?;
        picture.clear();
        // Not all the same, so that the encoder has something to do.
        picture.extend((0..shape.picture_bytes()).map(|at| ((at >> 6) as u64 * 3 + frame * 8) as u8 | 16));
        encoding.send(picture)?;
    }
    encoding.finish(stop)
}

/// How much sound a trial of this many seconds gets. A little shows as much as a lot, and at a very low frame rate a few
/// frames last for hours.
fn trial_samples(seconds: f64) -> usize {
    (seconds.min(2.0) * f64::from(SOUND.rate)).round().max(1.0) as usize
}

/// Puts the same part twice behind each other, with sound if the video has some, as it will be done in the end.
fn try_joining(program: &Path, need: &Need<'_>, folder: &Path, stop: &Stop) -> Result<(), Broken> {
    const OUT: &str = "joined.mp4";
    let place = |error: io::Error| Broken::Place(failed(folder)(error));
    let (shape, seconds) = (&need.shape, need.shape.rate.seconds(TRIAL_FRAMES));
    let part = format!("file {TRIAL_PART}\nduration {seconds:.6}\n");
    fs::write(folder.join("list.txt"), part.repeat(2)).map_err(place)?;
    let samples = trial_samples(seconds * 2.0);
    let feed = need.sound.then(|| -> Feed {
        // A quiet hum of whole samples; every bit pattern of 0x3C.. is a small number.
        Box::new(move |to| to.write_all(&[0, 0, 0, 0x3C].repeat(samples * SAMPLE_BYTES as usize / 4)))
    });
    let mut command = quiet_command(program);
    command.current_dir(folder);
    let begun = Instant::now();
    let arguments = join_arguments(shape, "list.txt", need.sound, OUT);
    run_to_end(command, arguments, feed, stop, || begun.elapsed() < TRIAL_TIME)?;
    let out = folder.join(OUT);
    let count = |kind| mp4::count_of(&out, kind).map_err(place);
    if count(b"vide")? != 2 * TRIAL_FRAMES {
        return Err(Broken::Encoder("it loses pictures when it joins parts".to_owned()));
    }
    if need.sound && count(b"soun")? == 0 {
        return Err(Broken::Encoder("it makes no sound".to_owned()));
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_trial_stays_small_at_any_frame_rate() {
        for fps in [0.001, 0.01, 1.0, 60.0, 1000.0] {
            let seconds = Rate::new(fps).unwrap().seconds(2 * TRIAL_FRAMES);
            assert!((1..=96_000).contains(&trial_samples(seconds)), "{fps}");
        }
    }
}
