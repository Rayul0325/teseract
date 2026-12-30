//! The game's side in Rust, for tests and pretend games. The Java side works the same way.

use std::io::{BufReader, Write};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use teseract_core::Language;

use crate::link::Received;
use crate::{
    HANDSHAKE_LIMITS, Hello, Link, LinkError, LinkPlace, PREAMBLE, Stream, ToCore, ToGame, ToGameHandshake,
    Welcome, lock, read_frame, write_frame,
};

/// A game's connection to the core.
pub struct GameLink {
    link: Arc<Link<ToCore>>,
    from: Mutex<BufReader<Stream>>,
}

impl GameLink {
    /// Finds the core of this folder and introduces the game. `time` is how long the core may take to answer.
    /// [`LinkError::NoCore`] if none is running, [`LinkError::Refused`] if it says no.
    pub fn connect(place: &LinkPlace, hello: &Hello, time: Duration) -> Result<(Self, Welcome), LinkError> {
        let bad = |error: serde_json::Error| LinkError::BadMessage(error.to_string());
        let stream = place.connect()?;
        stream.set_timeout(Some(time))?;
        let mut to = stream.clone();
        to.write_all(PREAMBLE)?;
        write_frame(&mut to, &serde_json::to_vec(hello).map_err(bad)?, &[])?;
        let mut from = BufReader::with_capacity(64 << 10, stream.clone());
        let (head, _) = read_frame(&mut from, HANDSHAKE_LIMITS)?.ok_or(LinkError::Closed)?;
        match serde_json::from_slice(&head).map_err(bad)? {
            ToGameHandshake::Welcome(welcome) => {
                stream.set_timeout(None)?;
                let link = Link::start(stream, None, Language::En)?;
                Ok((Self { link, from: Mutex::new(from) }, welcome))
            }
            ToGameHandshake::Refused(refused) => Err(LinkError::Refused(Box::new(refused))),
        }
    }

    /// Waits for the next message. Answers to requests go to their [`crate::Pending`], but only while some thread
    /// is in here.
    pub fn receive(&self) -> Result<(ToGame, Vec<u8>), LinkError> {
        let mut from = lock(&self.from);
        loop {
            if let Some(Received::Message(message, body)) = self.link.read_one(&mut from)? {
                return Ok((message, body));
            }
        }
    }

    /// Sending and requests.
    pub const fn link(&self) -> &Arc<Link<ToCore>> {
        &self.link
    }
}

impl Drop for GameLink {
    fn drop(&mut self) {
        self.link.close();
    }
}
