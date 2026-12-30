//! One run of a job: draw what is missing, then put the video together.

use std::cell::RefCell;
use std::fs::{self, File, OpenOptions};
use std::io::{self, Read};
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::Arc;
use std::sync::mpsc::{self, Receiver, RecvTimeoutError};
use std::thread;
use std::time::{Duration, Instant};

use teseract_core::{DrawnBy, Error, JobId};
use teseract_link::{
    ExportGameState, ExportOrder, FrameIntake, LinkError, Ring, RingShape, SLOTS, ToGame, clear_leftovers,
};
use teseract_store::ExportPaths;

use crate::disk::{Room, failed, rename};
use crate::encoder::{Shape, decode_arguments, join_arguments};
use crate::ffmpeg::{Broke, JOINING, Need, NoTool, Tool};
use crate::games::{DrawingGame, InLine};
use crate::job::{
    NoLandYet, Record, encoder_broke, game_gone, game_silent, game_stopped, game_wrong, is_lost,
};
use crate::line::FromGame;
use crate::lock;
use crate::mp4;
use crate::parts::{Parts, Progress, VIDEO, WAV};
use crate::picture::{Converter, Picture};
use crate::print::Print;
use crate::process::{Broken, Encoding, Feed, LOOK, Running, quiet_command, run_to_end};
use crate::shared::Shared;
use crate::sound::{SOUND, write_plain, write_wav};
use crate::stop::Stop;

/// How long a game may take to let go of the picture file after its last picture.
const LET_GO: Duration = Duration::from_secs(3);
/// The same while the core closes. The system may end the core soon.
const LET_GO_CLOSING: Duration = Duration::from_millis(500);
/// So long a game that has begun waits for the trial beside it. One that hangs can take many times as long; the game would tell
/// its user after five seconds that nobody answers, and give up after two minutes.
const TRIAL_BESIDE: Duration = Duration::from_secs(3);
/// The sound in a finished video, in bytes per second, rounded up.
const SOUND_RATE: f64 = 45_000.0;

/// How a run ended.
pub(crate) enum Outcome {
    /// All files are ready to get their names. As long as `names` lives, the exports folder stays where it is.
    Finished { prints: Vec<Print>, names: ExportPaths },
    /// Someone asked for it. What is done is kept.
    Stopped,
    /// It did not work. What is done is kept.
    Failed(Error),
}

/// Why a step did not lead to the next one.
enum End {
    Stopped,
    Failed(Error),
    /// ffmpeg or one of its encoders. It is noted in [`Work::broken`]; another one can go on.
    Broke,
    /// No ffmpeg that is there can make this video. That was found out while the game got ready, so nothing was drawn, and it
    /// may take a download.
    Untried,
    /// The trial takes longer than a game should wait. Nothing was drawn.
    Slow,
}

/// What makes the video.
enum Choice<'a> {
    Made(Tool),
    /// It is being tried while the game gets ready, which takes about as long. The answer comes here.
    Making(&'a Receiver<Result<Tool, NoTool>>),
}

impl From<Error> for End {
    fn from(error: Error) -> Self {
        Self::Failed(error)
    }
}

pub(crate) fn run(
    shared: &Arc<Shared>,
    record: Record,
    sudden: bool,
    stop: &Stop,
    news: &Receiver<FromGame>,
) -> Outcome {
    let work = Work {
        shared,
        record: &record,
        stop,
        broken: RefCell::new(record.broken.clone()),
        stages: RefCell::new(vec![("", Instant::now())]),
    };
    let result = work.go(sudden, news);
    work.log_stages();
    match result {
        Ok((prints, names)) => Outcome::Finished { prints, names },
        Err(End::Stopped) => Outcome::Stopped,
        Err(End::Failed(error)) => Outcome::Failed(shared.games.explain(record.drawn_by, error)),
        Err(End::Broke) => Outcome::Failed(encoder_broke()),
        Err(End::Untried | End::Slow) => Outcome::Failed(Error::FfmpegUnavailable),
    }
}

struct Work<'a> {
    shared: &'a Arc<Shared>,
    record: &'a Record,
    stop: &'a Stop,
    /// What broke while making this video, in this run and before. The ones of this run come last.
    broken: RefCell<Vec<Broke>>,
    /// What was done, and when it was over. The first one is the beginning.
    stages: RefCell<Vec<(&'static str, Instant)>>,
}

/// Where the time of the core goes, for each picture.
#[derive(Default)]
struct Times {
    pictures: u32,
    copy: Duration,
    convert: Duration,
    /// Waiting for the encoder.
    encoder: Duration,
    /// Waiting for the game.
    game: Duration,
}

impl Work<'_> {
    /// This took from the stage before it until now.
    fn passed(&self, what: &'static str) {
        self.stages.borrow_mut().push((what, Instant::now()));
    }

    fn log_stages(&self) {
        let stages = self.stages.borrow();
        let each: Vec<_> = stages
            .iter()
            .zip(stages.iter().skip(1))
            .map(|((_, from), (what, to))| format!("{what} {}", to.duration_since(*from).as_millis()))
            .collect();
        self.shared.log(format!("the job {}, ms for each stage: {}", self.record.id, each.join(", ")));
    }

    fn go(&self, sudden: bool, news: &Receiver<FromGame>) -> Result<(Vec<Print>, ExportPaths), End> {
        let (shared, record) = (self.shared, self.record);
        let names = shared.store.continue_export(record.output_paths(&shared.exports_folder()))?;
        let parts = shared.parts(record)?;
        let mut progress = parts.tidy(sudden)?;
        shared.frames_done(record.id, progress.frames);
        // The bitrate is filled in when the job is accepted.
        let shape =
            Shape::new(&record.settings, 40.0).ok_or_else(|| Error::internal("no such frame rate"))?;
        let mut tool = None;
        self.passed("files");
        if progress.frames < record.frames_total {
            let chosen = self.at_once(&shape)?;
            self.passed("ffmpeg");
            let mut result = self.draw(&parts, &progress, &shape, chosen, news);
            if matches!(result, Err(End::Untried)) {
                let chosen = self.choose(&shape)?;
                result = self.draw(&parts, &progress, &shape, Some(chosen), news);
            }
            let (now, used) = match result {
                // Once more in a new game, as previews do. Not more often: whatever ends every game would go on for ever.
                Err(End::Failed(error))
                    if record.drawn_by == DrawnBy::Worker && is_lost(&error) && !self.stop.asked() =>
                {
                    shared.log(format!("the job {} goes on in another game: {error}", record.id));
                    progress = parts.tidy(false)?;
                    let chosen = self.choose(&shape)?;
                    self.draw(&parts, &progress, &shape, Some(chosen), news)?
                }
                result => result?,
            };
            (progress, tool) = (now, Some(used));
        }
        if self.stop.asked() {
            return Err(End::Stopped);
        }
        let room = self.room(&parts.folder);
        let mut prints = Vec::new();
        if let Some(folder) = &parts.pictures {
            prints.push(Print::of_pictures(folder, record.frames_total).map_err(failed(folder))?);
            if let Some(sound) = self.write_sound(&parts, &room)? {
                prints.push(Print::of_file(&sound).map_err(failed(&sound))?);
            }
        } else {
            let mut tool = tool.map_or_else(|| self.choose(&shape), Ok)?;
            let video = loop {
                let alike = self.make_alike(&parts, &mut progress, &shape, &tool, &room);
                match alike.and_then(|()| self.join(&parts, &progress, &shape, &tool, &room)) {
                    Err(End::Broke) => tool = self.choose(&shape)?,
                    result => break result?,
                }
            };
            prints.push(Print::of_file(&video).map_err(failed(&video))?);
        }
        self.passed("fingerprint");
        Ok((prints, names))
    }

    fn room(&self, folder: &Path) -> Room {
        let Shared { free_space, spare_room, .. } = &**self.shared;
        Room { folder: folder.to_path_buf(), free: Arc::clone(free_space), spare: *spare_room }
    }

    /// What makes the video, if that is known already or can only be told before a game is asked. `None` if there is something
    /// to try: that can be done while the game gets ready.
    fn at_once(&self, shape: &Shape) -> Result<Option<Tool>, End> {
        let shared = self.shared;
        let is_simple = self.broken.borrow().is_empty();
        if is_simple && shared.ffmpeg.has_untried(shared.settings().ffmpeg_path.as_deref(), shape) {
            return Ok(None);
        }
        self.choose(shape).map(Some)
    }

    /// The best program and encoder that did not break yet. If everything broke, one that broke before this run gets
    /// another chance, but nothing is tried twice in one run.
    fn choose(&self, shape: &Shape) -> Result<Tool, End> {
        let broken = self.broken.borrow().clone();
        let before = self.record.broken.len();
        let just_broken = broken.get(before..).unwrap_or_default();
        let ask = |download, last_resort| {
            look_for_tool(self.shared, self.record, self.stop, shape, &broken, download, last_resort)
        };
        let mut result = ask(true, false);
        if matches!(result, Err(NoTool::Error(_))) && broken.len() > just_broken.len() {
            // Keeps the first error if this does not help either.
            result = match ask(false, true) {
                Err(NoTool::Error(_)) => result,
                other => other,
            };
        }
        result.map_err(|why| match why {
            NoTool::Stopped => End::Stopped,
            // What broke says more than that there is nothing else.
            NoTool::Error(_) if !just_broken.is_empty() => End::Broke,
            NoTool::Error(error) => End::Failed(error),
        })
    }

    /// Draws the missing frames, and returns when all are there. Also returns the program that worked in the end. Without a
    /// `tool` one is looked for meanwhile among those that are there.
    fn draw(
        &self,
        parts: &Parts,
        progress: &Progress,
        shape: &Shape,
        tool: Option<Tool>,
        news: &Receiver<FromGame>,
    ) -> Result<(Progress, Tool), End> {
        if let Some(tool) = tool {
            return self.draw_in_a_game(parts, progress, shape, Choice::Made(tool), news);
        }
        let (shared, record, stop) = (self.shared, self.record, self.stop);
        thread::scope(|scope| {
            let (tell, trial) = mpsc::channel();
            scope.spawn(move || tell.send(look_for_tool(shared, record, stop, shape, &[], false, false)));
            match self.draw_in_a_game(parts, progress, shape, Choice::Making(&trial), news) {
                Err(End::Slow) => {}
                result => return result,
            }
            shared.log(format!(
                "the job {}: the encoder is still being tried, the game goes on later",
                record.id
            ));
            let tool = found(trial.recv())?;
            self.passed("a long trial");
            self.draw_in_a_game(parts, progress, shape, Choice::Made(tool), news)
        })
    }

    fn draw_in_a_game(
        &self,
        parts: &Parts,
        progress: &Progress,
        shape: &Shape,
        choice: Choice<'_>,
        news: &Receiver<FromGame>,
    ) -> Result<(Progress, Tool), End> {
        let (shared, id) = (self.shared, self.record.id);
        if !shared.wait_for_place(id, self.stop) {
            return Err(End::Stopped);
        }
        let Record { drawn_by, ref requested_by, asked_in, recording_id, .. } = *self.record;
        // Not from the copy that this run began with: the game before this one may have been in this run, too.
        let look = shared.look(id).filter(|_| progress.frames > 0);
        let mut looked = None;
        let line = InLine { stop: self.stop, tell: &|why| shared.waits_for(id, why) };
        line.waits_for(None);
        let result = shared
            .games
            .get(drawn_by, requested_by, asked_in, recording_id, look, &line)
            .map_err(|error| if self.stop.asked() { End::Stopped } else { End::Failed(error) })
            .and_then(|game| if shared.has_game(id) { Ok(game) } else { Err(End::Stopped) })
            .and_then(|game| {
                looked = Some(shared.draws_with(id, game.graphics(), progress.frames));
                let result = self.draw_all(&*game, parts, progress.clone(), shape, choice, news);
                if matches!(&result, Err(End::Failed(error)) if is_lost(error)) {
                    game.spoil();
                }
                result
            });
        if let Err(End::Failed(Error::ExportFailed { .. } | Error::WorkerFailed { .. })) = &result {
            shared.game_broke(id);
        }
        match &result {
            Err(End::Untried | End::Slow) => shared.still_prepares(id),
            _ => shared.game_not_needed(id),
        }
        self.passed("game lets go");
        // Whatever happened, the files say how far it is.
        let had = progress.frames;
        let progress = if self.stop.dropped() { Progress::default() } else { parts.tidy(false)? };
        shared.frames_done(id, progress.frames);
        if let Some(before) = looked.filter(|_| progress.frames <= had) {
            shared.drew_nothing(id, before);
        }
        let tool = result?;
        if progress.frames < self.record.frames_total {
            return Err(End::Failed(Error::internal(format!(
                "{} of {} frames are there after drawing all",
                progress.frames, self.record.frames_total
            ))));
        }
        Ok((progress, tool))
    }

    /// Draws with one game. If an encoder breaks, the next one goes on with the same game.
    fn draw_all(
        &self,
        game: &dyn DrawingGame,
        parts: &Parts,
        mut progress: Progress,
        shape: &Shape,
        mut choice: Choice<'_>,
        news: &Receiver<FromGame>,
    ) -> Result<Tool, End> {
        loop {
            match self.draw_with(game, parts, &progress, shape, choice, news) {
                Err(End::Broke) => {}
                result => return result,
            }
            progress = parts.tidy(false)?;
            self.shared.frames_done(self.record.id, progress.frames);
            let tool = self.choose(shape)?;
            if progress.frames >= self.record.frames_total {
                return Ok(tool);
            }
            choice = Choice::Made(tool);
        }
    }

    fn draw_with(
        &self,
        game: &dyn DrawingGame,
        parts: &Parts,
        progress: &Progress,
        shape: &Shape,
        choice: Choice<'_>,
        news: &Receiver<FromGame>,
    ) -> Result<Tool, End> {
        if self.stop.asked() {
            return Err(End::Stopped);
        }
        self.passed("getting a game");
        let (shared, record) = (self.shared, self.record);
        let ring = SharedRing::new(shared, shape)?;
        let order = ExportOrder {
            job_id: record.id,
            recording_id: record.recording_id,
            settings: record.settings,
            visible: record.scene.as_ref().map(|scene| scene.visible.clone()).unwrap_or_default(),
            start: record.start,
            first_frame: progress.frames,
            frames_total: record.frames_total,
            ring: ring.info(),
            sound: record.settings.audio.then_some(SOUND),
        };
        let mut intake = ring.into_intake(order.clone())?;
        let mut sound = parts.add_sound()?;
        let sink = parts.sink(progress, self.room(parts.pictures.as_ref().unwrap_or(&parts.folder)))?;
        let start = |tool: Tool, sink| {
            let mut command = quiet_command(&tool.program);
            command.args(tool.encoder.arguments(shape));
            match Encoding::start(&mut command, shape, sink, shared.patience) {
                Ok(encoding) => Ok((encoding, tool)),
                Err(error) => Err(self.broken(&tool, Broken::Encoder(error.to_string()))),
            }
        };
        let ready = match choice {
            Choice::Made(tool) => Ok(start(tool, sink)?),
            Choice::Making(trial) => Err((trial, sink)),
        };
        self.passed("starting the encoder");

        shared.listen_to(record.id, game.id());
        // The last words of a game before this one. This one has no order yet.
        while news.try_recv().is_ok() {}
        let generation = order.ring.generation;
        let cancel = ToGame::ExportCancel { job_id: record.id };
        if let Err(error) = game.begin(&record.requested_by, &order, shared.patience, self.stop) {
            // It may have begun all the same, or still do so. Then it would draw into a file that is gone, and wait
            // forever for a free place in it.
            let _ = game.send(&cancel);
            wait_until_let_go(shared, self.record.id, news, generation, self.stop);
            return Err(if self.stop.asked() { End::Stopped } else { End::Failed(error) });
        }

        self.passed("game begins");
        let ready = ready.or_else(|(trial, sink)| {
            let until = Instant::now() + TRIAL_BESIDE;
            loop {
                match trial.recv_timeout(LOOK) {
                    // It stops by itself soon.
                    Err(RecvTimeoutError::Timeout) if self.stop.asked() => return Err(End::Stopped),
                    Err(RecvTimeoutError::Timeout) if Instant::now() < until => {}
                    Err(RecvTimeoutError::Timeout) => return Err(End::Slow),
                    Err(RecvTimeoutError::Disconnected) => return Err(End::Untried),
                    Ok(answer) => return start(found(Ok(answer))?, sink),
                }
            }
        });
        let (mut encoding, tool) = match ready {
            Ok(ready) => ready,
            Err(why) => {
                let _ = game.send(&cancel);
                wait_until_let_go(shared, self.record.id, news, generation, self.stop);
                return Err(why);
            }
        };
        let tool = &tool;
        self.passed("the trial beside it");
        let mut times = Times::default();
        let result = loop {
            if times.pictures == 1
                && self.stages.borrow().last().is_some_and(|last| last.0 == "the trial beside it")
            {
                self.passed("first picture");
            }
            match self.next_picture(game, &mut intake, &mut encoding, sound.as_mut(), news, &mut times) {
                Ok(true) => {}
                Ok(false) => break Ok(()),
                Err(ended) => break Err(ended),
            }
        };
        self.passed("other pictures");
        let let_go = matches!(result, Err(Ended::LetGo(_)));
        if result.is_err() && !let_go {
            // If the link is broken, the game knows without being told.
            let _ = game.send(&cancel);
        }
        // Also after a pause or when the game is gone: what it drew is good and must be kept.
        let finished = match &result {
            Err(Ended::Encoder(_)) => {
                // It ends here, before anybody waits for the game: the core may close at any moment, and nobody else would
                // end one that hangs.
                drop(encoding);
                Ok(())
            }
            _ => encoding.finish(self.stop),
        };
        self.passed("encoder ends");
        let forgotten = match &finished {
            Err(Broken::Lost(_)) => parts.forget(progress),
            _ => Ok(()),
        };
        if !let_go {
            wait_until_let_go(shared, self.record.id, news, generation, self.stop);
        }
        times.log(shared, record.id, tool.encoder.name);
        drop(intake);
        forgotten?;
        match (result, finished) {
            (Err(Ended::Encoder(broken)), _) | (Ok(()), Err(broken)) => Err(self.broken(tool, broken)),
            (Err(Ended::Stopped), Err(Broken::Dropped)) => Err(End::Stopped),
            (Err(ended), finished) => {
                if let Err(broken) = finished {
                    // The first problem is the one to show; this one only cost a second of video.
                    let _ = self.broken(tool, broken);
                }
                Err(match ended {
                    Ended::Stopped => End::Stopped,
                    Ended::LetGo(error) | Ended::Error(error) => End::Failed(error),
                    Ended::Encoder(broken) => self.broken(tool, broken),
                })
            }
            (Ok(()), Ok(())) => Ok(tool.clone()),
        }
    }

    /// Takes one picture from the game to the encoder. False when all are there.
    fn next_picture(
        &self,
        game: &dyn DrawingGame,
        intake: &mut Intake<'_>,
        encoding: &mut Encoding,
        sound: Option<&mut crate::parts::SoundPart>,
        news: &Receiver<FromGame>,
        times: &mut Times,
    ) -> Result<bool, Ended> {
        if intake.frames.is_complete() {
            return Ok(false);
        }
        let begun = Instant::now();
        let mut heard_of = begun;
        let present = intake.frames.order().ring.generation;
        let (key, slot, frame, bottom_up, incomplete, land_from, heard) = loop {
            if self.stop.asked() {
                return Err(Ended::Stopped);
            }
            match news.recv_timeout(LOOK) {
                Ok(FromGame::Frame { generation, slot, frame, bottom_up, incomplete, land_from, sound }) => {
                    break (
                        (self.record.id, generation),
                        slot,
                        frame,
                        bottom_up,
                        incomplete,
                        land_from,
                        sound,
                    );
                }
                // The last words about an earlier order.
                Ok(FromGame::State(generation, ..)) if generation != present => {}
                Ok(FromGame::State(_, ExportGameState::Failed, fault, _)) => {
                    return Err(Ended::LetGo(fault.map_or_else(game_stopped, |fault| fault.into_error())));
                }
                Ok(FromGame::State(_, ExportGameState::Cancelled | ExportGameState::Done, ..)) => {
                    return Err(Ended::LetGo(game_stopped()));
                }
                // It gets ahead, only not as far as the next picture.
                Ok(FromGame::State(_, ExportGameState::Running, _, without)) => {
                    self.shared.cannot_show(self.record.id, without);
                    heard_of = Instant::now();
                }
                // Nobody asked for a pause, but it may go on.
                Ok(FromGame::State(_, ExportGameState::Paused, ..)) => {}
                Ok(FromGame::Gone) => return Err(Ended::LetGo(game_gone())),
                Err(RecvTimeoutError::Timeout) if heard_of.elapsed() < self.shared.patience => {}
                Err(RecvTimeoutError::Timeout) => return Err(Ended::Error(game_silent())),
                Err(RecvTimeoutError::Disconnected) => return Err(Ended::Stopped),
            }
        };
        let came = Instant::now();
        // First a place for the picture, then the picture: so there are never more in memory than places.
        let mut buffer = encoding.buffer(self.stop).map_err(Ended::Encoder)?;
        let ready = Instant::now();
        let taken = intake.frames.take(key, slot, frame, &heard, &mut intake.pixels).map_err(|error| {
            self.shared.log(format!("the job {}: {error}", self.record.id));
            Ended::Error(game_wrong())
        })?;
        // A late message about an older picture file means nothing.
        let Some(free) = taken else {
            encoding.give_back(buffer);
            return Ok(true);
        };
        // The game may draw into this place again while we work on the copy. If it is gone, that comes as news after
        // the pictures it still sent, which are good.
        let _ = game.send(&free);
        let copied = Instant::now();
        let settings = &self.record.settings;
        let picture = Picture {
            pixels: &intake.pixels,
            width: settings.width as usize,
            height: settings.height as usize,
            bottom_up,
        };
        intake.converter.convert(picture, encoding.layout(), &mut buffer);
        // The sound first: a picture without its sound would not count.
        if let Some(sound) = sound {
            sound.add(&heard).map_err(Ended::Error)?;
        }
        encoding.send(buffer).map_err(Ended::Encoder)?;
        if incomplete {
            self.shared.land_is_missing(self.record.id, frame);
        }
        if let Some(tick) = land_from {
            self.shared.land_comes_later(self.record.id, NoLandYet { frame, tick });
        }
        times.pictures += 1;
        times.game += came - begun;
        times.encoder += ready - came;
        times.copy += copied - ready;
        times.convert += copied.elapsed();
        self.shared.frames_done(self.record.id, intake.frames.next_frame());
        Ok(true)
    }

    /// Notes what broke and turns it into an error for the user.
    fn broken(&self, tool: &Tool, broken: Broken) -> End {
        match broken {
            Broken::Dropped => End::Stopped,
            Broken::Place(error) => End::Failed(error),
            Broken::Encoder(why) | Broken::Lost(why) => {
                self.note_broken(tool, tool.encoder.name, &why);
                End::Broke
            }
        }
    }

    fn note_broken(&self, tool: &Tool, what: &str, why: &str) {
        self.shared.log(format!("{what} of {} broke: {why}", tool.program.display()));
        self.shared.ffmpeg.forget(&tool.program);
        let broke = Broke { program: tool.program.clone(), what: what.to_owned() };
        self.shared.something_broke(self.record.id, broke.clone());
        self.broken.borrow_mut().push(broke);
    }

    /// Parts from different encoders do not fit into one file that every player can show. That happens only when the
    /// encoder had to be changed in between. Those that differ from the last one are then encoded once more.
    fn make_alike(
        &self,
        parts: &Parts,
        progress: &mut Progress,
        shape: &Shape,
        tool: &Tool,
        room: &Room,
    ) -> Result<(), End> {
        let Some(mut wanted) = progress.parts.last().map(|part| part.encoding.clone()) else { return Ok(()) };
        // If the present encoder made none of them, all of them follow it in the second round.
        for _ in 0..2 {
            for at in 0..progress.parts.len() {
                if progress.parts.get(at).is_some_and(|part| part.encoding != wanted) {
                    let encoding = self.encode_again(parts, progress, at, shape, tool, room)?;
                    if encoding != wanted {
                        wanted = encoding.clone();
                    }
                    if let Some(part) = progress.parts.get_mut(at) {
                        part.encoding = encoding;
                    }
                }
            }
        }
        if progress.parts.iter().all(|part| part.encoding == wanted) {
            Ok(())
        } else {
            Err(self.broken(tool, Broken::Encoder("its parts do not fit together".to_owned())))
        }
    }

    /// Puts another version of a part in its place, with the same pictures, and returns how that one is encoded.
    fn encode_again(
        &self,
        parts: &Parts,
        progress: &Progress,
        at: usize,
        shape: &Shape,
        tool: &Tool,
        room: &Room,
    ) -> Result<Vec<u8>, End> {
        let broken = |error: io::Error| self.broken(tool, Broken::Encoder(error.to_string()));
        let part = progress.parts.get(at).ok_or_else(|| Error::internal("no such part"))?;
        self.shared.log(format!("the job {}: {} was made by another encoder", self.record.id, part.name));
        let (sink, path) = parts.sink_again(progress, room.clone())?;
        let mut decode = quiet_command(&tool.program);
        decode.current_dir(&parts.folder).args(decode_arguments(&part.name)).stdout(Stdio::piped());
        let mut decoder = Running::start(&mut decode).map_err(broken)?;
        let mut pictures = decoder.child().stdout.take().ok_or_else(|| Error::internal("no output"))?;
        let mut command = quiet_command(&tool.program);
        command.args(tool.encoder.arguments(shape));
        let mut encoding =
            Encoding::start(&mut command, shape, sink, self.shared.patience).map_err(broken)?;
        for _ in 0..part.frames {
            if self.stop.asked() {
                return Err(End::Stopped);
            }
            let mut picture = encoding.buffer(self.stop).map_err(|why| self.broken(tool, why))?;
            picture.resize(shape.picture_bytes(), 0);
            pictures.read_exact(&mut picture).map_err(broken)?;
            encoding.send(picture).map_err(|why| self.broken(tool, why))?;
        }
        encoding.finish(self.stop).map_err(|why| self.broken(tool, why))?;
        let made = mp4::fragments_of(&path).map_err(failed(&path))?;
        if pictures.read(&mut [0]).map_err(broken)? != 0
            || made.ends.iter().map(|(_, frames)| frames).sum::<u64>() != part.frames
        {
            return Err(self.broken(tool, Broken::Encoder(format!("{} changed its length", part.name))));
        }
        let place = parts.folder.join(&part.name);
        rename(&path, &place).map_err(failed(&place))?;
        Ok(made.encoding)
    }

    /// Puts the parts behind each other, adds the sound, and makes sure that every frame is there.
    fn join(
        &self,
        parts: &Parts,
        progress: &Progress,
        shape: &Shape,
        tool: &Tool,
        room: &Room,
    ) -> Result<PathBuf, End> {
        const LIST: &str = "list.txt";
        let folder = &parts.folder;
        let sound_bytes = shape.rate.seconds(progress.frames) * SOUND_RATE;
        room.check(progress.bytes + sound_bytes as u64)?;
        let mut list = String::new();
        for part in &progress.parts {
            // Said to the microsecond, because the files themselves only say it roughly.
            list += &format!("file {}\nduration {:.6}\n", part.name, shape.rate.seconds(part.frames));
        }
        let path = folder.join(LIST);
        fs::write(&path, list).map_err(failed(&path))?;

        let sound = parts.whole_sound();
        let with_sound = sound.is_some();
        let arguments = join_arguments(shape, LIST, with_sound, VIDEO);
        let feed =
            sound.map(|(from, samples)| -> Feed { Box::new(move |to| write_plain(&from, samples, to)) });
        let mut command = quiet_command(&tool.program);
        command.current_dir(folder);
        let out = folder.join(VIDEO);
        let mut last = (None, Instant::now());
        // While it works, the file grows or changes.
        let alive = || {
            let now = fs::metadata(&out).ok().map(|data| (data.len(), data.modified().ok()));
            if now != last.0 {
                last = (now, Instant::now());
            }
            last.1.elapsed() < self.shared.patience
        };
        if let Err(broken) = run_to_end(command, arguments, feed, self.stop, alive) {
            let _ = fs::remove_file(&out);
            return Err(match broken {
                // It cannot tell us that the disk is full, but the disk can.
                Broken::Encoder(why) | Broken::Lost(why) if room.check(progress.bytes).is_err() => {
                    self.shared.log(format!("joining failed: {why}"));
                    End::Failed(room.full())
                }
                Broken::Encoder(why) | Broken::Lost(why) => {
                    self.note_broken(tool, JOINING, &why);
                    End::Broke
                }
                other => self.broken(tool, other),
            });
        }
        self.passed("joining");
        let there = mp4::count_of(&out, b"vide").map_err(failed(&out))?;
        let silent = with_sound && mp4::count_of(&out, b"soun").map_err(failed(&out))? == 0;
        if there != self.record.frames_total || silent {
            let total = self.record.frames_total;
            self.note_broken(tool, JOINING, &format!("{there} of {total} frames, no sound: {silent}"));
            return Err(End::Broke);
        }
        let sync = OpenOptions::new().write(true).open(&out).and_then(|file: File| file.sync_all());
        sync.map_err(failed(&out))?;
        self.passed("checking and saving");
        Ok(out)
    }

    /// The sound that lies beside the pictures.
    fn write_sound(&self, parts: &Parts, room: &Room) -> Result<Option<PathBuf>, End> {
        let Some((from, samples)) = parts.whole_sound() else { return Ok(None) };
        room.check(samples * 4)?;
        let out = parts.folder.join(WAV);
        let go_on = || if self.stop.asked() { Err(io::ErrorKind::Interrupted.into()) } else { Ok(()) };
        write_wav(&from, samples, &out, go_on).map_err(|error| {
            if self.stop.asked() { End::Stopped } else { End::Failed(failed(&out)(error)) }
        })?;
        Ok(Some(out))
    }
}

/// Why no more pictures come.
enum Ended {
    Stopped,
    /// The game has already let go of everything.
    LetGo(Error),
    Error(Error),
    Encoder(Broken),
}

/// What a trial beside the game has found.
fn found(answer: Result<Result<Tool, NoTool>, mpsc::RecvError>) -> Result<Tool, End> {
    match answer {
        Ok(Ok(tool)) => Ok(tool),
        Ok(Err(NoTool::Stopped)) => Err(End::Stopped),
        // The whole search says why, and may download.
        Ok(Err(NoTool::Error(_))) | Err(_) => Err(End::Untried),
    }
}

/// Finds what can make this video. `broken` begins with what broke in the runs before this one.
fn look_for_tool(
    shared: &Arc<Shared>,
    record: &Record,
    stop: &Stop,
    shape: &Shape,
    broken: &[Broke],
    download: bool,
    last_resort: bool,
) -> Result<Tool, NoTool> {
    let setting = shared.settings().ffmpeg_path;
    let folder = shared.store.unfinished_export(record.id).map_err(NoTool::Error)?;
    let need = Need {
        shape: *shape,
        sound: record.settings.audio,
        folder: &folder,
        broken,
        just_broken: broken.get(record.broken.len()..).unwrap_or_default(),
        download,
        last_resort,
    };
    let tell = |done, total| shared.getting_ffmpeg(done, total);
    let log = |line: &str| shared.log(line);
    shared.ffmpeg.choose(setting.as_deref(), &need, stop, &tell, &log)
}

/// Waits until the game has let go of this order, but not for long: it says so with the number of the order, so it can
/// also do that later.
fn wait_until_let_go(shared: &Shared, id: JobId, news: &Receiver<FromGame>, generation: u64, stop: &Stop) {
    use ExportGameState::{Cancelled, Done, Failed};
    let begun = Instant::now();
    loop {
        let limit = if shared.state().closing { LET_GO_CLOSING } else { LET_GO };
        let Some(left) = limit.checked_sub(begun.elapsed()).filter(|_| !stop.given_up()) else {
            return shared.log("a game did not say that it let go of its video");
        };
        match news.recv_timeout(left.min(LOOK)) {
            Ok(FromGame::State(about, Cancelled | Done | Failed, _, without)) if about == generation => {
                return shared.cannot_show(id, without);
            }
            Ok(FromGame::Gone) | Err(RecvTimeoutError::Disconnected) => return,
            Ok(FromGame::Frame { .. } | FromGame::State(..)) | Err(RecvTimeoutError::Timeout) => {}
        }
    }
}

impl Times {
    fn log(&self, shared: &Shared, id: JobId, encoder: &str) {
        let each = |time: Duration| time.as_secs_f64() * 1000.0 / f64::from(self.pictures.max(1));
        shared.log(format!(
            "the job {id}: {} pictures with {encoder}, for each: {:.2} ms copying, {:.2} ms converting, \
             {:.2} ms waiting for the encoder, {:.2} ms waiting for the game",
            self.pictures,
            each(self.copy),
            each(self.convert),
            each(self.encoder),
            each(self.game),
        ));
    }
}

/// The picture file of a run. Knows which files are in use, so that clearing up never takes one of another run.
struct SharedRing<'a> {
    shared: &'a Shared,
    ring: Ring,
}

/// Pictures coming in, with the memory for one of them.
struct Intake<'a> {
    shared: &'a Shared,
    frames: FrameIntake,
    pixels: Vec<u8>,
    converter: Converter,
}

impl<'a> SharedRing<'a> {
    fn new(shared: &'a Shared, shape: &Shape) -> Result<Self, Error> {
        let mut in_use = lock(&shared.rings);
        let ring_shape = RingShape { width: shape.width, height: shape.height, slots: SLOTS };
        let ring = Ring::create(&shared.link_folder, ring_shape).map_err(|error| match error {
            LinkError::Io(error) => failed(&shared.link_folder)(error),
            error => Error::internal(error),
        })?;
        in_use.push(ring.info().path.clone());
        Ok(Self { shared, ring })
    }

    fn info(&self) -> teseract_link::RingInfo {
        self.ring.info().clone()
    }

    fn into_intake(self, order: ExportOrder) -> Result<Intake<'a>, Error> {
        let frames = FrameIntake::new(order, self.ring).map_err(Error::internal)?;
        Ok(Intake { shared: self.shared, frames, pixels: Vec::new(), converter: Converter::default() })
    }
}

impl Drop for Intake<'_> {
    fn drop(&mut self) {
        let mut in_use = lock(&self.shared.rings);
        let ours = &self.frames.order().ring.path;
        in_use.retain(|path| path != ours);
        let others: Vec<_> = in_use.iter().map(PathBuf::as_path).collect();
        // The file itself goes a moment later, together with `frames`. This takes the ones that a game had kept open.
        clear_leftovers(&self.shared.link_folder, &others);
    }
}
