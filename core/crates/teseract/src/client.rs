//! The other side: how the command line and `teseract mcp` find the core, start it if there is none, and talk to it.

use std::io::{self, BufRead, BufReader, Read, Write};
use std::net::{Ipv4Addr, SocketAddr, TcpStream};
use std::path::PathBuf;
use std::process::{Child, Command};
use std::thread;
use std::time::{Duration, Instant};

use teseract_core::{Error, Text};
use teseract_link::{LinkPlace, is_older};
use teseract_store::DataFolder;

use crate::VERSION;
use crate::endpoint::Endpoint;
use crate::http::{KEY_HEADER, REPLACE_PATH};

/// How long a core may take to start on a slow computer.
const START_TIME: Duration = Duration::from_secs(20);
/// A core that found another one ends with this code: see `docs/protocol.md`.
pub(crate) const ANOTHER_RUNS: i32 = 3;

/// The folder, and the program that is the core.
#[derive(Debug, Clone)]
pub(crate) struct Finder {
    pub data: DataFolder,
    pub program: PathBuf,
}

/// A core that is closing answers with this status and has done nothing: the next one is asked instead.
pub(crate) const CLOSING: u16 = 410;
/// The core has read the head and wants the body.
const CONTINUE: u16 = 100;
/// Between two tries while one core closes and the next is not there yet.
const NEXT_CORE: Duration = Duration::from_millis(50);

/// A core that runs.
#[derive(Clone)]
pub(crate) struct Found {
    port: u16,
    key: String,
    pub version: String,
}

impl Finder {
    /// The running core, if there is one.
    ///
    /// `endpoint.json` may be left over from a core that was killed, and another program may have its port by now. The
    /// key must not go there. So the link is asked first, which only this user can open and which ends with its core.
    pub(crate) fn find(&self) -> Option<Found> {
        drop(LinkPlace::new(self.data.path()).connect().ok()?);
        let endpoint: Endpoint = self.data.read_endpoint().ok()??;
        let key = self.data.read_key().ok()??;
        Some(Found { port: endpoint.port, key, version: endpoint.version })
    }

    /// The running core. Starts one if there is none within `patience`.
    pub(crate) fn find_or_start(&self, patience: Duration) -> Result<Found, Error> {
        let begun = Instant::now();
        let mut started: Option<(Child, Instant)> = None;
        loop {
            if let Some(found) = self.find() {
                if let Some((mut child, _)) = started {
                    // Whoever starts a program has to take note of its end, or the system keeps it on its list.
                    let _ = thread::Builder::new().name("core-child".to_owned()).spawn(move || child.wait());
                }
                return Ok(found);
            }
            if begun.elapsed() > START_TIME + patience {
                return Err(self.cannot_start("it does not answer"));
            }
            match &mut started {
                None if begun.elapsed() >= patience => started = Some((self.start()?, Instant::now())),
                None => {}
                Some((child, since)) => match child.try_wait() {
                    // Another one was first and answers in a moment. If not, it was just closing.
                    Ok(Some(code)) if code.code() == Some(ANOTHER_RUNS) => {
                        if since.elapsed() > Duration::from_secs(1) {
                            started = None;
                        }
                    }
                    // It was there, and somebody ended it before we could ask it, such as the system. That is no failure to
                    // start: the next one is asked.
                    Ok(Some(code)) if code.success() => {
                        started = None;
                        thread::sleep(NEXT_CORE);
                    }
                    Ok(Some(code)) => return Err(self.cannot_start(&format!("it ended with {code}"))),
                    Ok(None) => {}
                    Err(error) => return Err(self.cannot_start(&error.to_string())),
                },
            }
            thread::sleep(Duration::from_millis(5));
        }
    }

    /// The same, but an older core with nothing to do makes room for this version first.
    pub(crate) fn find_or_start_ours(&self) -> Result<Found, Error> {
        let found = self.find_or_start(Duration::ZERO)?;
        if !is_older(&found.version, VERSION) {
            return Ok(found);
        }
        let answer = found.post(REPLACE_PATH, &[], b"{}");
        let replaced = answer.ok().and_then(|answer| {
            serde_json::from_slice::<serde_json::Value>(&answer.body).ok()?.get("replaced")?.as_bool()
        });
        if replaced != Some(true) {
            // It has work to do, and knows nearly all tools.
            return Ok(found);
        }
        let until = Instant::now() + START_TIME;
        while self.find().is_some_and(|now| now.port == found.port) && Instant::now() < until {
            thread::sleep(Duration::from_millis(10));
        }
        self.find_or_start(Duration::ZERO)
    }

    /// Does something with a core. If that core was just closing and did nothing, the next one is asked.
    pub(crate) fn with_core<T>(
        &self,
        find: impl Fn() -> Result<Found, Error>,
        work: impl Fn(&Found) -> Result<T, Failed>,
    ) -> Result<T, Error> {
        let begun = Instant::now();
        loop {
            match work(&find()?) {
                Ok(done) => return Ok(done),
                Err(Failed::NotTaken(_)) if begun.elapsed() < START_TIME => thread::sleep(NEXT_CORE),
                Err(Failed::NotTaken(error)) => return Err(self.cannot_start(&error.to_string())),
                Err(Failed::CutOff(error)) => {
                    return Err(Error::invalid(
                        Text::new(
                            format!("Teseract 코어가 답하기 전에 끊겼어요 ({error})."),
                            format!("The Teseract core was cut off before it answered ({error})."),
                        ),
                        Text::new(
                            "지금 상태를 보고(status) 다시 해 주세요.",
                            "Look at the present state (status) and try again.",
                        ),
                    ));
                }
            }
        }
    }

    /// Starts a core that stays when this program ends.
    pub(crate) fn start(&self) -> Result<Child, Error> {
        let mut command = Command::new(&self.program);
        command.args(["core", "--stay", "--data"]).arg(self.data.path());
        crate::sys::start_apart(&mut command).map_err(|error| self.cannot_start(&error.to_string()))
    }

    fn cannot_start(&self, why: &str) -> Error {
        let log = crate::log::path(self.data.path());
        Error::invalid(
            Text::new(
                format!("Teseract 코어를 켜지 못했어요 ({why})."),
                format!("The Teseract core could not be started ({why})."),
            ),
            Text::new(
                format!("다시 해 보고, 또 그러면 이 기록을 봐 주세요: {}", log.display()),
                format!("Try again. If it happens again, look into this log: {}", log.display()),
            ),
        )
    }
}

/// Why there is no answer.
#[derive(Debug)]
pub(crate) enum Failed {
    /// The core never took the request, so it can be sent again.
    NotTaken(io::Error),
    /// Nobody knows what became of it.
    CutOff(io::Error),
}

impl From<io::Error> for Failed {
    fn from(error: io::Error) -> Self {
        Self::CutOff(error)
    }
}

/// What came back.
pub(crate) struct Response {
    pub status: u16,
    pub body: Vec<u8>,
}

impl Found {
    fn connect(&self) -> Result<TcpStream, Failed> {
        let address = SocketAddr::from((Ipv4Addr::LOCALHOST, self.port));
        let stream = TcpStream::connect_timeout(&address, Duration::from_secs(5));
        let stream = stream.map_err(Failed::NotTaken)?;
        stream.set_nodelay(true)?;
        Ok(stream)
    }

    fn head(&self, path: &str, headers: &[(&str, &str)], length: usize) -> String {
        let mut head = format!("POST {path} HTTP/1.1\r\nHost: 127.0.0.1:{}\r\n", self.port);
        for (name, value) in headers.iter().chain(&[(KEY_HEADER, self.key.as_str())]) {
            head += &format!("{name}: {value}\r\n");
        }
        head + &format!("Content-Type: application/json\r\nContent-Length: {length}\r\n\r\n")
    }

    /// Sends a request and waits for the answer, however long the tool takes.
    pub(crate) fn post(&self, path: &str, headers: &[(&str, &str)], body: &[u8]) -> Result<Response, Failed> {
        let mut stream = self.connect()?;
        // The core says when it takes the request, and does nothing before it has the body. One that closes in this very
        // moment may cut the line instead, and then it is certain that nothing was done.
        let headers = [headers, &[("Expect", "100-continue")]].concat();
        stream.write_all(self.head(path, &headers, body.len()).as_bytes()).map_err(Failed::NotTaken)?;
        let mut from = BufReader::new(stream);
        let mut answer = read_head(&mut from).map_err(Failed::NotTaken)?;
        if answer.0 == CONTINUE {
            from.get_mut().write_all(body)?;
            answer = read_head(&mut from)?;
        }
        let (status, length) = answer;
        if status == CLOSING {
            return Err(closing());
        }
        let mut body = Vec::new();
        from.take(length).read_to_end(&mut body)?;
        if body.len() as u64 != length {
            return Err(Failed::CutOff(io::ErrorKind::UnexpectedEof.into()));
        }
        Ok(Response { status, body })
    }

    /// Opens a connection on which both sides speak in lines. Whatever goes wrong here, nothing was asked yet, so it can
    /// be tried again.
    pub(crate) fn open_stream(
        &self,
        path: &str,
        headers: &[(&str, &str)],
    ) -> Result<BufReader<TcpStream>, Failed> {
        let mut stream = self.connect()?;
        stream.write_all(self.head(path, headers, 0).as_bytes()).map_err(Failed::NotTaken)?;
        let mut from = BufReader::new(stream);
        match read_head(&mut from).map_err(Failed::NotTaken)? {
            (101, _) => Ok(from),
            (CLOSING, _) => Err(closing()),
            (status, _) => Err(Failed::CutOff(io::Error::other(format!("the core answered {status}")))),
        }
    }
}

fn closing() -> Failed {
    Failed::NotTaken(io::Error::other("the core is closing"))
}

/// The status and the length of the body.
fn read_head(from: &mut impl BufRead) -> io::Result<(u16, u64)> {
    let mut first = String::new();
    // Our own core writes these lines, and they are short.
    from.take(64 << 10).read_line(&mut first)?;
    let status = first.split(' ').nth(1).and_then(|status| status.parse().ok());
    let status = status.ok_or(io::ErrorKind::InvalidData)?;
    let mut length = 0;
    loop {
        let mut line = String::new();
        if from.take(64 << 10).read_line(&mut line)? == 0 {
            return Err(io::ErrorKind::UnexpectedEof.into());
        }
        let line = line.trim_end();
        if line.is_empty() {
            return Ok((status, length));
        }
        if let Some((name, value)) = line.split_once(':')
            && name.eq_ignore_ascii_case("Content-Length")
        {
            length = value.trim().parse().map_err(|_| io::ErrorKind::InvalidData)?;
        }
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use std::net::{Shutdown, TcpListener};

    use super::*;

    /// Asks a core that says this and then cuts the line. `with_body`: only after it has the body.
    fn asked(says: &'static str, with_body: bool) -> Result<Response, Failed> {
        let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
        let port = listener.local_addr().unwrap().port();
        let core = thread::spawn(move || {
            let mut stream = listener.accept().unwrap().0;
            let mut from = BufReader::new(stream.try_clone().unwrap());
            let mut line = String::new();
            while from.read_line(&mut line).unwrap() > 2 {
                line.clear();
            }
            stream.write_all(says.as_bytes()).unwrap();
            if with_body {
                from.read_exact(&mut [0; 2]).unwrap();
            }
            stream.shutdown(Shutdown::Both).unwrap();
        });
        let found = Found { port, key: "k".to_owned(), version: VERSION.to_owned() };
        let answer = found.post("/", &[], b"{}");
        core.join().unwrap();
        answer
    }

    #[test]
    fn what_a_core_did_not_take_is_asked_again_and_nothing_else() {
        assert!(matches!(asked("", false), Err(Failed::NotTaken(_))));
        assert!(matches!(asked("HTTP/1.1 410 Gone\r\n\r\n", false), Err(Failed::NotTaken(_))));
        // It has the body, and nobody knows what it did with it.
        assert!(matches!(asked("HTTP/1.1 100 Continue\r\n\r\n", true), Err(Failed::CutOff(_))));
        assert_eq!(
            asked("HTTP/1.1 404 Not Found\r\n\r\n", false).ok().map(|answer| answer.status),
            Some(404)
        );
    }
}
