//! Teseract link: how the core and one or more games talk.
//!
//! `docs/protocol.md` describes the same thing for people who write the game side.
//!
//! - core side: [`Server`] accepts games and gives every message to a [`Handler`]. [`Game`] is one of them.
//! - game side: [`GameLink`]. The real game side is Java; this one is for tests and pretend games.
//! - messages: [`ToCore`] and [`ToGame`], each a small JSON head with an optional part of plain bytes
//! - recordings: [`Outbox`] (game) and [`Inbox`] (core) make sure nothing is lost or doubled
//! - restart points: [`RestartTicks`] knows where they are possible, [`RestartIntake`] takes no others
//! - pictures: [`Ring`] (core) and [`RingWriter`] (game) share one file; [`FrameIntake`] checks the order
//! - bytes with a fixed layout: [`encode_cameras`], [`encode_summary`]
//!
//! Everything uses plain threads that sleep until something arrives. There are only a few games, a sleeping
//! thread costs no CPU, and the program stays small without an async runtime.
#![warn(missing_docs)]

mod body;
mod error;
mod export;
mod foreign;
mod frame;
mod game;
mod hello;
mod launch;
mod link;
mod message;
mod place;
mod recording;
mod restart;
mod ring;
mod server;
mod stream;
mod sys;

pub use body::{
    CAMERA_FRAME_BYTES, EyeSpan, LookHead, SummaryRow, WarningSpan, decode_cameras, decode_summary,
    encode_cameras, encode_summary, eye_spans,
};
pub use error::LinkError;
pub use export::{FrameIntake, sound_samples};
pub use foreign::{ForeignItems, ForeignKind};
pub use frame::{
    Frame, HANDSHAKE_LIMITS, LIMITS, Limits, MAX_BODY, MAX_HEAD, PIECE, PREAMBLE, read_frame, write_frame,
};
pub use game::GameLink;
pub use hello::{
    CoreSide, Decision, Hello, OLDEST_PROTOCOL, Refused, RefusedAction, ToGameHandshake, Welcome, decide,
    is_older,
};
pub use launch::LaunchProfile;
pub use link::{Link, OutStream, Pending, QUEUE_LIMIT};
pub use message::{
    BadMessage, CameraSource, Decoded, ExportGameState, ExportOrder, GameFault, GoodbyeReason, Graphics,
    Imported, Library, LinkMessage, Outcome, Place, PreviewDone, RecordAction, RecordingEvent, ReplayInfo,
    SightDone, SoundFormat, SoundShape, StreamItem, ToCore, ToGame, game_memory_full, graphics_lost,
};
pub use place::{Claim, LinkPlace};
pub use recording::{Ack, Arrival, Continue, Inbox, LEAVE_WAIT, MAX_STEP, Outbox, OutboxFull};
pub use restart::{RestartIntake, RestartTicks};
pub use ring::{Ring, RingInfo, RingShape, RingWriter, SLOTS, clear_leftovers};
pub use server::{Game, Handler, Server, ServerOptions};
pub use stream::{Listener, Stream};

use std::sync::{Mutex, MutexGuard, PoisonError};

/// Locks, also after another thread died while holding it: every value behind a lock here is complete
/// between two statements.
fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}
