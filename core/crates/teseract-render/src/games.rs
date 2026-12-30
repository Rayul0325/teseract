//! What this crate needs from the rest of the core. The core program connects these to the link and to the manager
//! of background games; the tests use pretend games.

use std::sync::Arc;
use std::time::{Duration, Instant};

use teseract_core::{Actor, ClientId, DrawnBy, Error, ErrorBody, ExportJob, JobId, RecordingId};
use teseract_link::{ExportOrder, GameFault, Graphics, LinkError, Outcome, ToGame};

use crate::Stop;
use crate::process::LOOK;

/// Where games come from.
pub trait Games: Send + Sync + 'static {
    /// How many jobs may ask for a game at the same moment. While it is 0, they wait.
    ///
    /// - `Main`: 1 while the user's game is connected, else 0
    /// - `Worker`: how many background games may run, whether or not they are running now. If [`Games::get`] has a line
    ///   of its own that knows better who is next, it may be more: jobs stay `queued` until they have a game.
    ///
    /// Call [`crate::Exports::games_changed`] when the answer changes.
    fn places(&self, who: DrawnBy) -> usize;

    /// Asked before a job is accepted or goes on, so that whoever asks hears at once why it cannot work: `no_client`,
    /// `no_game_profile`, `not_enough_memory`, `version_mismatch`. Must be quick.
    /// `asked_in` as in [`Games::get`].
    fn check(&self, who: DrawnBy, asked_in: Option<ClientId>, recording: RecordingId) -> Result<(), Error>;

    /// Waits for a game and starts one if necessary, for a video that `by` asked for. `line` says when nobody wants it
    /// any more, and hears why it takes long. There are never more calls open, and games given out, than [`Games::places`] allows, previews with
    /// a [`crate::PreviewTurn`] included. The game is free again when the box is dropped.
    ///
    /// `graphics` is how the first part of the video was drawn. The rest should look the same, so a background game that
    /// draws in another way is only the second best.
    ///
    /// `asked_in` is the game in which the person asked for the video. If the user's game draws it, then this one as long
    /// as it is connected: the person may have others open.
    ///
    /// If the game is gone again before anybody could use it, the error is [`crate::game_gone`], and it is asked for
    /// another one.
    fn get(
        &self,
        who: DrawnBy,
        by: &Actor,
        asked_in: Option<ClientId>,
        recording: RecordingId,
        graphics: Option<Graphics>,
        line: &InLine<'_>,
    ) -> Result<Box<dyn DrawingGame>, Error>;

    /// A video failed with this. Whoever knows more about the game says it better, such as how much memory it had.
    fn explain(&self, _who: DrawnBy, error: Error) -> Error {
        error
    }
}

/// A video that waits for its game.
pub struct InLine<'a> {
    /// Nobody wants the video any more.
    pub stop: &'a Stop,
    pub(crate) tell: &'a dyn Fn(Option<&Error>),
}

impl InLine<'_> {
    /// Why there is no game for it yet, such as `not_enough_memory`, or `None` if there is nothing to say any more. The user
    /// reads it in the `note` of the job. Saying the same again changes nothing.
    /// While there is a reason, the video does not count for [`Games::places`], and others may ask for a game.
    pub fn waits_for(&self, why: Option<&Error>) {
        (self.tell)(why);
    }
}

/// A game that can draw a video. What it says about it goes to [`crate::Exports::message`].
pub trait DrawingGame: Send + Sync {
    /// Its id, as in its messages.
    fn id(&self) -> ClientId;

    /// Gives it the order and waits for its answer, which can take long: the game opens the recording first. Gives up
    /// after `limit`, and soon after `stop` is asked. After any error the order is called off with `export_cancel`,
    /// so there is nothing to clean up here. For the user's game, `by` is always the person.
    fn begin(&self, by: &Actor, order: &ExportOrder, limit: Duration, stop: &Stop) -> Result<(), Error>;

    /// How it draws, if that is known.
    fn graphics(&self) -> Option<Graphics> {
        None
    }

    /// It broke, so nobody else should get it. Called before it is given back.
    fn spoil(&self) {}

    /// Queues a message that has no answer: `export_slot_free` or `export_cancel`.
    fn send(&self, message: &ToGame) -> Result<(), Error>;
}

/// Who wants to know how the videos are doing. All calls come from one thread, in the right order. They may call back
/// into [`crate::Exports`].
pub trait Watcher: Send + 'static {
    /// Something about a job changed: `export_changed`. While it is drawn, this comes a few times a second.
    fn job_changed(&self, job: &ExportJob);

    /// It is not in the list any more.
    fn job_removed(&self, _job: JobId) {}

    /// ffmpeg is being downloaded: bytes there, bytes in all.
    fn getting_ffmpeg(&self, _done: u64, _total: u64) {}

    /// Something for the log. Never for the user, and without personal data except for file names.
    fn log(&self, _line: &str) {}
}

impl<G: DrawingGame + ?Sized> DrawingGame for Arc<G> {
    fn id(&self) -> ClientId {
        (**self).id()
    }

    fn graphics(&self) -> Option<Graphics> {
        (**self).graphics()
    }

    fn spoil(&self) {
        (**self).spoil();
    }

    fn begin(&self, by: &Actor, order: &ExportOrder, limit: Duration, stop: &Stop) -> Result<(), Error> {
        (**self).begin(by, order, limit, stop)
    }

    fn send(&self, message: &ToGame) -> Result<(), Error> {
        (**self).send(message)
    }
}

impl DrawingGame for teseract_link::Game {
    fn id(&self) -> ClientId {
        self.id()
    }

    fn begin(&self, by: &Actor, order: &ExportOrder, limit: Duration, stop: &Stop) -> Result<(), Error> {
        let make = |id| ToGame::ExportBegin { id, by: by.clone(), order: order.clone() };
        let pending = self.request(make, Vec::new()).map_err(link_failed)?;
        let begun = Instant::now();
        let answer = loop {
            if let Some(answer) = pending.wait_for(LOOK) {
                break answer.map_err(link_failed)?;
            }
            if stop.asked() || begun.elapsed() >= limit {
                return Err(crate::job::game_silent());
            }
        };
        match answer {
            (Outcome::Result(_), _) => Ok(()),
            (Outcome::Error(fault), _) => Err(match serde_json::from_value::<GameFault>(fault) {
                Ok(fault) => fault.into_error(),
                Err(error) => Error::internal(error),
            }),
        }
    }

    fn send(&self, message: &ToGame) -> Result<(), Error> {
        self.send(message, Vec::new()).map_err(link_failed)
    }
}

fn link_failed(error: LinkError) -> Error {
    match error {
        LinkError::Closed => crate::job::game_gone(),
        error => Error::internal(error),
    }
}

/// An error in both languages, so that a job that failed yesterday can be shown in the language of today.
#[derive(Debug, Clone, PartialEq, serde::Serialize, serde::Deserialize)]
pub(crate) struct BothBodies {
    pub(crate) ko: ErrorBody,
    pub(crate) en: ErrorBody,
}
