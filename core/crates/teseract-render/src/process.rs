//! Running ffmpeg next to a game: it gets less of the processor, shows no window, and can always be stopped.

use std::ffi::OsString;
use std::io::{self, ErrorKind, Read, Write};
use std::path::Path;
use std::process::{Child, ChildStderr, Command, Stdio};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::mpsc::{self, Receiver, RecvTimeoutError, Sender};
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

use teseract_core::{Error, start};

use crate::encoder::Shape;
use crate::lock;
use crate::picture::Layout;
use crate::stop::Stop;

/// Pictures on their way to the encoder. With one being filled, one waiting and one being read, neither side has
/// to wait for the other for long.
const BUFFERS: usize = 3;
/// How often a waiting thread looks whether it should stop.
pub(crate) const LOOK: Duration = Duration::from_millis(50);
/// The end of what ffmpeg says about a problem is the interesting part.
const LAST_WORDS: usize = 2_000;

/// A command that runs with low priority and without a window.
pub(crate) fn quiet_command(program: &Path) -> Command {
    #[cfg(unix)]
    let mut command = {
        // `nice` starts the program in its own place, so stopping it works as usual.
        let nice = Path::new("/usr/bin/nice");
        if nice.exists() {
            let mut command = Command::new(nice);
            command.arg("-n").arg("10").arg(program);
            command
        } else {
            Command::new(program)
        }
    };
    #[cfg(windows)]
    let mut command = {
        use std::os::windows::process::CommandExt;
        const BELOW_NORMAL_PRIORITY: u32 = 0x4000;
        const NO_WINDOW: u32 = 0x0800_0000;
        let mut command = Command::new(program);
        command.creation_flags(BELOW_NORMAL_PRIORITY | NO_WINDOW);
        command
    };
    command.stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::piped());
    command
}

/// A running program. Dropping it ends it.
pub(crate) struct Running {
    child: Child,
    words: Option<Words>,
}

/// What a program says about its problems, while a thread listens.
struct Words {
    kept: Arc<Mutex<Vec<u8>>>,
    all: Receiver<()>,
}

/// So long somebody waits for the last words of a program that has ended. If it has left another program running, that
/// one still holds the line, and nobody knows for how long.
const LAST_MOMENT: Duration = Duration::from_millis(500);

impl Running {
    pub(crate) fn start(command: &mut Command) -> io::Result<Self> {
        let mut child = start::spawn(command)?;
        let words = child.stderr.take().map(last_words).transpose();
        let mut running = Self { child, words: None };
        running.words = words?;
        Ok(running)
    }

    pub(crate) const fn child(&mut self) -> &mut Child {
        &mut self.child
    }

    /// `None` while it runs, then whether it said that all went well.
    pub(crate) fn ended(&mut self) -> io::Result<Option<bool>> {
        Ok(self.child.try_wait()?.map(|status| status.success()))
    }

    /// Ends it now, if it still runs, and returns the last thing it said.
    pub(crate) fn end(&mut self) -> String {
        let _ = self.child.kill();
        let _ = self.child.wait();
        let Some(words) = self.words.take() else { return String::new() };
        let _ = words.all.recv_timeout(LAST_MOMENT);
        let kept = lock(&words.kept);
        String::from_utf8_lossy(&kept).trim().to_owned()
    }
}

impl Drop for Running {
    fn drop(&mut self) {
        self.end();
    }
}

fn last_words(mut from: ChildStderr) -> io::Result<Words> {
    let kept = Arc::new(Mutex::new(Vec::new()));
    let (done, all) = mpsc::channel();
    let listener = Arc::clone(&kept);
    thread::Builder::new().name("ffmpeg-words".to_owned()).spawn(move || {
        let mut buffer = [0; 1024];
        while let Ok(read @ 1..) = from.read(&mut buffer) {
            let mut kept = lock(&listener);
            kept.extend_from_slice(&buffer[..read]);
            let too_many = kept.len().saturating_sub(LAST_WORDS);
            kept.drain(..too_many);
        }
        let _ = done.send(());
    })?;
    Ok(Words { kept, all })
}

/// Takes what an encoder makes. Runs on a thread of its own.
pub(crate) trait Sink: Send + 'static {
    /// Some bytes came. Returns how many whole frames were kept since the last call.
    fn take(&mut self, bytes: &[u8]) -> Result<u64, Error>;
    /// Nothing more comes.
    fn close(&mut self) -> Result<(), Error>;
}

/// Why an encoder stopped.
#[derive(Debug)]
pub(crate) enum Broken {
    /// The place for the video had a problem, such as a full disk.
    Place(Error),
    /// The encoder itself. The text is for the log.
    Encoder(String),
    /// The encoder said that all went well, but not every picture came back. Nobody knows which ones are missing, so
    /// nothing it made can be used.
    Lost(String),
    /// Someone asked it to stop at once, or has no time left.
    Dropped,
}

/// An encoder at work. Pictures go in, a [`Sink`] gets what comes out.
pub(crate) struct Encoding {
    layout: Layout,
    running: Running,
    /// A buffer that was not needed the last time.
    spare: Option<Vec<u8>>,
    empty: Receiver<Vec<u8>>,
    full: Option<Sender<Vec<u8>>>,
    ended: Receiver<Result<(), Error>>,
    kept: Arc<AtomicU64>,
    problem: Arc<Mutex<Option<Error>>>,
    sent: u64,
    /// An encoder that does nothing for this long is stuck.
    patience: Duration,
}

impl Encoding {
    pub(crate) fn start(
        command: &mut Command,
        shape: &Shape,
        mut sink: impl Sink,
        patience: Duration,
    ) -> io::Result<Self> {
        let mut running = Running::start(command.stdin(Stdio::piped()).stdout(Stdio::piped()))?;
        let gone = || io::Error::from(ErrorKind::BrokenPipe);
        let mut to = running.child().stdin.take().ok_or_else(gone)?;
        let mut from = running.child().stdout.take().ok_or_else(gone)?;

        let (give_back, empty) = mpsc::channel();
        let (full, filled) = mpsc::channel::<Vec<u8>>();
        for _ in 0..BUFFERS {
            let _ = give_back.send(Vec::with_capacity(shape.picture_bytes()));
        }
        thread::Builder::new().name("pictures-out".to_owned()).spawn(move || {
            // Ends when nothing more comes or the encoder is gone. Then its input closes and it finishes.
            while let Ok(picture) = filled.recv()
                && to.write_all(&picture).is_ok()
                && to.flush().is_ok()
            {
                let _ = give_back.send(picture);
            }
        })?;

        let (tell, ended) = mpsc::channel();
        let (kept, problem) = (Arc::new(AtomicU64::new(0)), Arc::new(Mutex::new(None)));
        let (count, trouble) = (Arc::clone(&kept), Arc::clone(&problem));
        thread::Builder::new().name("video-in".to_owned()).spawn(move || {
            let mut buffer = vec![0; 1 << 18];
            let mut result = Ok(());
            loop {
                let read = match from.read(&mut buffer) {
                    Ok(0) => break,
                    Ok(read) => read,
                    Err(error) if error.kind() == ErrorKind::Interrupted => continue,
                    Err(_) => break,
                };
                match sink.take(&buffer[..read]) {
                    Ok(frames) => {
                        count.fetch_add(frames, Ordering::SeqCst);
                    }
                    Err(error) => {
                        // Closing the pipe ends the encoder.
                        *lock(&trouble) = Some(error.clone());
                        result = Err(error);
                        break;
                    }
                }
            }
            drop(from);
            let closed = sink.close();
            drop(sink);
            let _ = tell.send(result.and(closed));
        })?;
        Ok(Self {
            layout: shape.layout(),
            running,
            spare: None,
            empty,
            full: Some(full),
            ended,
            kept,
            problem,
            sent: 0,
            patience,
        })
    }

    /// Waits until the encoder can take another picture and returns the memory for it.
    pub(crate) fn buffer(&mut self, stop: &Stop) -> Result<Vec<u8>, Broken> {
        if let Some(buffer) = self.spare.take() {
            return Ok(buffer);
        }
        let begun = Instant::now();
        loop {
            match self.empty.recv_timeout(LOOK) {
                Ok(buffer) => return Ok(buffer),
                Err(RecvTimeoutError::Timeout) if stop.given_up() => return Err(Broken::Dropped),
                Err(RecvTimeoutError::Timeout) if begun.elapsed() < self.patience => {}
                Err(RecvTimeoutError::Timeout) => return Err(self.broken("it does nothing any more")),
                Err(RecvTimeoutError::Disconnected) => return Err(self.broken("it stopped")),
            }
        }
    }

    /// What a picture must look like.
    pub(crate) const fn layout(&self) -> Layout {
        self.layout
    }

    /// Returns a buffer that was not needed.
    pub(crate) fn give_back(&mut self, buffer: Vec<u8>) {
        self.spare = Some(buffer);
    }

    /// Gives a picture to the encoder.
    pub(crate) fn send(&mut self, picture: Vec<u8>) -> Result<(), Broken> {
        match self.full.as_ref().map(|full| full.send(picture)) {
            Some(Ok(())) => {
                self.sent += 1;
                Ok(())
            }
            _ => Err(self.broken("it stopped")),
        }
    }

    /// Nothing more comes: waits until everything is made and kept.
    pub(crate) fn finish(mut self, stop: &Stop) -> Result<(), Broken> {
        self.full = None;
        let (mut kept, mut since) = (self.kept.load(Ordering::SeqCst), Instant::now());
        let closed = loop {
            match self.ended.recv_timeout(LOOK) {
                Ok(result) => break result,
                Err(RecvTimeoutError::Disconnected) => return Err(self.broken("the reader is gone")),
                Err(RecvTimeoutError::Timeout) if stop.given_up() => return Err(Broken::Dropped),
                Err(RecvTimeoutError::Timeout) => {}
            }
            let now = self.kept.load(Ordering::SeqCst);
            if now != kept {
                (kept, since) = (now, Instant::now());
            } else if since.elapsed() >= self.patience {
                return Err(self.broken("it does not finish"));
            }
        };
        closed.map_err(Broken::Place)?;
        // It closed its output, so it ends any moment.
        let begun = Instant::now();
        let well = loop {
            match self.running.ended() {
                Ok(Some(well)) => break well,
                Ok(None) if begun.elapsed() < self.patience => thread::sleep(Duration::from_millis(2)),
                _ => break false,
            }
        };
        let kept = self.kept.load(Ordering::SeqCst);
        if well && kept == self.sent {
            return Ok(());
        }
        let what = format!("{kept} of {} pictures came back", self.sent);
        Err(if well { Broken::Lost(what) } else { self.broken(&what) })
    }

    /// Ends everything and says why. The sink has closed when this returns.
    fn broken(&mut self, what: &str) -> Broken {
        self.full = None;
        let words = self.running.end();
        self.wait_for_sink();
        match lock(&self.problem).take() {
            Some(error) => Broken::Place(error),
            None => Broken::Encoder(format!("{what}: {words}")),
        }
    }

    fn wait_for_sink(&self) {
        let _ = self.ended.recv_timeout(Duration::from_secs(10));
    }
}

impl Drop for Encoding {
    fn drop(&mut self) {
        self.full = None;
        self.running.end();
        self.wait_for_sink();
    }
}

/// Writes the input of a command.
pub(crate) type Feed = Box<dyn FnOnce(&mut dyn Write) -> io::Result<()> + Send>;

/// Runs a command to its end, and stops it when asked. `feed` writes to its standard input, `alive` is asked
/// now and then and returns false when the command seems stuck.
pub(crate) fn run_to_end(
    mut command: Command,
    arguments: Vec<OsString>,
    feed: Option<Feed>,
    stop: &Stop,
    mut alive: impl FnMut() -> bool,
) -> Result<(), Broken> {
    let failed = |error: io::Error| Broken::Encoder(error.to_string());
    command.args(arguments);
    if feed.is_some() {
        command.stdin(Stdio::piped());
    }
    let mut running = Running::start(&mut command).map_err(failed)?;
    let feeder = match (feed, running.child().stdin.take()) {
        (Some(feed), Some(mut to)) => Some(
            thread::Builder::new()
                .name("sound-out".to_owned())
                .spawn(move || feed(&mut to))
                .map_err(failed)?,
        ),
        _ => None,
    };
    // Many of these take only a moment, so it looks often at first.
    const LONGEST_NAP: Duration = Duration::from_millis(10);
    let mut nap = Duration::from_millis(1);
    let result = loop {
        if stop.asked() {
            break Err(Broken::Dropped);
        }
        let why = match running.ended() {
            Ok(Some(true)) => break Ok(()),
            Ok(Some(false)) => String::new(),
            Ok(None) if alive() => {
                thread::sleep(nap);
                nap = (nap * 5 / 4).min(LONGEST_NAP);
                continue;
            }
            Ok(None) => "it does nothing any more".to_owned(),
            Err(error) => error.to_string(),
        };
        break Err(Broken::Encoder(why));
    };
    let words = running.end();
    let fed = feeder.map(JoinHandle::join);
    match result {
        Err(Broken::Encoder(why)) => Err(Broken::Encoder(format!("{why} {words}"))),
        Ok(()) => match fed {
            None | Some(Ok(Ok(()))) => Ok(()),
            Some(Ok(Err(error))) => Err(Broken::Encoder(format!("the sound could not be read: {error}"))),
            Some(Err(_)) => Err(Broken::Encoder("the sound could not be read".to_owned())),
        },
        other => other,
    }
}
