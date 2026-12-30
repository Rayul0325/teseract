//! `teseract mcp`: MCP over the standard streams, for AI programs that start their servers themselves.
//!
//! The core does all the work; this passes lines on. It also hides that a core can end: it finds or starts the next one,
//! says hello again the way the AI program did, and answers what got lost on the way.

use std::io::{self, BufRead, BufReader, Read, Write};
use std::net::{Shutdown, TcpStream};
use std::sync::mpsc::{self, Receiver, RecvTimeoutError, Sender};
use std::thread;
use std::time::{Duration, Instant};

use serde_json::Value;
use teseract_core::{AiName, Error, Language, ToolLevel};

use crate::client::Finder;
use crate::http::{BEFORE_HEADER, MOST_BODY, STREAM_PATH};
use crate::mcp;

/// After a core ended, the mod usually starts the next one. Only if it does not, this does.
const PATIENCE: Duration = Duration::from_millis(1500);
/// How long answers may still take after the AI program closed its side.
const LAST_ANSWERS: Duration = Duration::from_secs(10);
/// Pauses between tries to find a core that does not start.
const PAUSES: [Duration; 4] =
    [Duration::from_millis(200), Duration::from_secs(1), Duration::from_secs(5), Duration::from_secs(15)];

enum News {
    /// A line from the AI program.
    Asked(Vec<u8>),
    /// It closed its side.
    Closed,
    /// A line from the core, of this connection.
    Answered(u64, Vec<u8>),
    /// This connection to the core ended.
    Lost(u64),
}

/// A request without an answer so far.
struct Open {
    id: Value,
    is_call: bool,
    /// The request itself, if asking the next core once more can do no harm: it only reads. `None` if it changes
    /// something, or if it was sent again already and may be what ends the cores.
    line: Option<Vec<u8>>,
}

/// Whether a request changes nothing, so that it does not matter if it is done twice.
fn only_reads(method: &str, message: &Value) -> bool {
    let tool = || message.get("params")?.get("name")?.as_str().and_then(teseract_core::tool);
    method != "tools/call" || tool().is_some_and(|tool| tool.level == ToolLevel::View)
}

struct Bridge<W> {
    finder: Finder,
    language: Language,
    out: W,
    tell: Sender<News>,
    news: Receiver<News>,
    core: Option<TcpStream>,
    /// Counts the connections, so that late news of an old one are recognized.
    number: u64,
    open: Vec<Open>,
    /// How an older client said hello. The next core has to hear it too.
    hello: Option<(Value, Vec<u8>)>,
    /// The answer to a hello that was only repeated is not for the client.
    swallow: Option<Value>,
    name: Option<AiName>,
}

/// Runs until the AI program closes its side.
pub(crate) fn run(
    finder: Finder,
    language: Language,
    from: impl Read + Send + 'static,
    out: impl Write,
) -> io::Result<()> {
    let (tell, news) = mpsc::channel();
    let asked = tell.clone();
    thread::Builder::new().name("asked".to_owned()).spawn(move || {
        let mut from = BufReader::new(from);
        loop {
            let mut line = Vec::new();
            // One more than the core takes, so that the core says what is wrong with it.
            match from.by_ref().take(MOST_BODY + 2).read_until(b'\n', &mut line) {
                Ok(0) | Err(_) => break,
                Ok(_) => {}
            }
            if !line.ends_with(b"\n") {
                line.push(b'\n');
            }
            if asked.send(News::Asked(line)).is_err() {
                return;
            }
        }
        let _ = asked.send(News::Closed);
    })?;
    let mut bridge = Bridge {
        finder,
        language,
        out,
        tell,
        news,
        core: None,
        number: 0,
        open: Vec::new(),
        hello: None,
        swallow: None,
        name: None,
    };
    bridge.work()
}

impl<W: Write> Bridge<W> {
    fn work(&mut self) -> io::Result<()> {
        // At once, so that the first call finds everything ready.
        let mut trouble = self.connect(Duration::ZERO).err();
        let mut tries = 0;
        let mut again = Instant::now();
        while let Some(news) = self.next(trouble.is_some().then_some(again)) {
            match news {
                None => {}
                Some(News::Asked(line)) => {
                    self.note(&line);
                    if self.core.is_none() {
                        // Whoever asks now wants to know now.
                        trouble = self.connect(Duration::ZERO).err();
                    }
                    match &trouble {
                        None => self.pass_on(&line),
                        Some(error) => self.refuse(&error.clone())?,
                    }
                    continue;
                }
                Some(News::Closed) => return self.finish(),
                Some(News::Answered(number, line)) => {
                    if number == self.number {
                        self.answer(&line)?;
                    }
                    continue;
                }
                Some(News::Lost(number)) if number == self.number => {
                    self.core = None;
                    self.answer_lost()?;
                }
                Some(News::Lost(_)) => continue,
            }
            trouble = self.connect(if tries == 0 { PATIENCE } else { Duration::ZERO }).err();
            match &trouble {
                None => self.ask_again(),
                Some(error) => self.refuse(&error.clone())?,
            }
            if trouble.is_some() {
                again = Instant::now() + PAUSES.get(tries).or(PAUSES.last()).copied().unwrap_or_default();
                tries += 1;
            } else {
                tries = 0;
            }
        }
        Ok(())
    }

    /// The next news. `Some(None)` when it is time to look for a core again, `None` if nothing can come any more.
    fn next(&self, again: Option<Instant>) -> Option<Option<News>> {
        let Some(again) = again else { return self.news.recv().ok().map(Some) };
        match self.news.recv_timeout(again.saturating_duration_since(Instant::now())) {
            Ok(news) => Some(Some(news)),
            Err(RecvTimeoutError::Timeout) => Some(None),
            Err(RecvTimeoutError::Disconnected) => None,
        }
    }

    /// Finds or starts a core and says hello.
    fn connect(&mut self, patience: Duration) -> Result<(), Error> {
        let is_first = self.number == 0;
        let find = || match is_first {
            true => self.finder.find_or_start_ours(),
            false => self.finder.find_or_start(patience),
        };
        let before = self.name.as_ref().map(AiName::as_str);
        let headers: Vec<_> = before.iter().map(|name| (BEFORE_HEADER, *name)).collect();
        let mut from = self.finder.with_core(find, |found| found.open_stream(STREAM_PATH, &headers))?;
        let core = from.get_ref().try_clone().map_err(Error::internal)?;
        self.number += 1;
        let (number, tell) = (self.number, self.tell.clone());
        let read = move || {
            loop {
                let mut line = Vec::new();
                match from.read_until(b'\n', &mut line) {
                    Ok(count) if count > 0 && line.ends_with(b"\n") => {
                        if tell.send(News::Answered(number, line)).is_err() {
                            return;
                        }
                    }
                    _ => break,
                }
            }
            let _ = tell.send(News::Lost(number));
        };
        thread::Builder::new().name("answered".to_owned()).spawn(read).map_err(Error::internal)?;
        self.core = Some(core);
        // Only on a later connection: on the first one the hello of the client itself is still to come.
        if let Some((id, line)) = self.hello.clone()
            && !self.open.iter().any(|open| open.id == id)
        {
            self.swallow = Some(id);
            self.pass_on(&line);
        }
        Ok(())
    }

    /// Asks the new core what the last one did not answer.
    fn ask_again(&mut self) {
        let lines: Vec<_> = self.open.iter_mut().filter_map(|open| open.line.take()).collect();
        for line in lines {
            self.pass_on(&line);
        }
    }

    /// Remembers what a line asks, so that it can be answered if the core ends.
    fn note(&mut self, line: &[u8]) {
        let Ok(message) = serde_json::from_slice::<Value>(line) else { return };
        let (Some(id), Some(method)) = (message.get("id"), message.get("method").and_then(Value::as_str))
        else {
            return;
        };
        if method == "initialize" {
            self.hello = Some((id.clone(), line.to_vec()));
        }
        let line = only_reads(method, &message).then(|| line.to_vec());
        self.open.push(Open { id: id.clone(), is_call: method == "tools/call", line });
    }

    fn pass_on(&mut self, line: &[u8]) {
        // If this fails, reading fails too, and that tells of it.
        if let Some(core) = &mut self.core {
            let _ = core.write_all(line);
        }
    }

    fn answer(&mut self, line: &[u8]) -> io::Result<()> {
        if let Ok(message) = serde_json::from_slice::<Value>(line)
            && let Some(id) = message.get("id")
        {
            if self.swallow.as_ref() == Some(id) {
                self.swallow = None;
                return Ok(());
            }
            self.open.retain(|open| open.id != *id);
            if let Some(name) = mcp::name_in(&message) {
                self.name = Some(name);
            }
        }
        self.say(line)
    }

    fn say(&mut self, line: &[u8]) -> io::Result<()> {
        self.out.write_all(line)?;
        self.out.flush()
    }

    fn say_value(&mut self, value: &Value) -> io::Result<()> {
        self.say(format!("{value}\n").as_bytes())
    }

    /// The core ended before it answered. Requests that only read wait for the next one.
    fn answer_lost(&mut self) -> io::Result<()> {
        self.swallow = None;
        let (again, lost) = std::mem::take(&mut self.open).into_iter().partition(|open| open.line.is_some());
        self.open = again;
        let lost: Vec<Open> = lost;
        for open in lost {
            self.say_value(&mcp::lost_answer(&open.id, open.is_call, self.language))?;
        }
        Ok(())
    }

    /// There is no core.
    fn refuse(&mut self, error: &Error) -> io::Result<()> {
        for open in std::mem::take(&mut self.open) {
            self.say_value(&mcp::no_core(&open.id, open.is_call, error, self.language))?;
        }
        Ok(())
    }

    /// The AI program is done. What it asked for last still gets its answer.
    fn finish(&mut self) -> io::Result<()> {
        let Some(core) = self.core.take() else { return Ok(()) };
        let _ = core.shutdown(Shutdown::Write);
        let until = Instant::now() + LAST_ANSWERS;
        while let Ok(news) = self.news.recv_timeout(until.saturating_duration_since(Instant::now())) {
            match news {
                News::Answered(number, line) if number == self.number => self.answer(&line)?,
                News::Lost(number) if number == self.number => break,
                _ => {}
            }
        }
        Ok(())
    }
}
