//! Recordings on their way back to a game: facts, streams, resource packs and thumbnails.

use std::collections::HashMap;
use std::io::{Read, Seek, SeekFrom};
use std::sync::Arc;
use std::thread;
use std::time::Instant;

use serde_json::Value;
use teseract_core::order::{Ordered, Rank};
use teseract_core::{Error, RecordingId, RecordingInfo};
use teseract_link::{Game, OutStream, ReplayInfo, StreamItem, ToGame};
use teseract_store::ChunkKind;
use teseract_workers::VersionLine;

use crate::games::{count, reply};
use crate::service::Core;

/// Pieces of a pack are read this large.
const PACK_PIECE: usize = 1 << 20;
/// A pack that arrives broken this often is given up.
const PACK_TRIES: u32 = 3;

/// The resource packs a game is sending.
pub(crate) struct Replay {
    game: Arc<Game>,
    offers: Ordered<HashMap<String, Offer>>,
}

struct Offer {
    size: u64,
    broken: u32,
}

impl Replay {
    pub(crate) fn new(game: Arc<Game>) -> Self {
        Self { game, offers: Ordered::new(Rank::Packs, HashMap::new()) }
    }

    fn next(&self, core: &Core, sha256: &str, next: Result<Option<u64>, Error>) {
        let mut offers = self.offers.lock();
        let (offset, done) = match next {
            Ok(Some(offset)) => (offset, false),
            Ok(None) => (0, true),
            Err(error) => {
                core.log.line(format!("a resource pack was not saved: {error}"));
                let tries = offers.get_mut(sha256).map_or(PACK_TRIES, |offer| {
                    offer.broken += 1;
                    offer.broken
                });
                // `done` also for one that is given up: the game must not wait for it forever.
                (0, tries >= PACK_TRIES)
            }
        };
        if done {
            offers.remove(sha256);
        }
        let _ = self.game.send(&ToGame::PackNext { sha256: sha256.to_owned(), offset, done }, Vec::new());
    }

    pub(crate) fn pack_offer(&self, core: &Core, sha256: String, size: u64) {
        let next = core.store.next_pack_part(&sha256);
        let mut offers = self.offers.lock();
        offers.entry(sha256.clone()).or_insert(Offer { size, broken: 0 }).size = size;
        drop(offers);
        self.next(core, &sha256, next);
    }

    pub(crate) fn pack_part(&self, core: &Core, sha256: &str, offset: u64, bytes: &[u8]) {
        let size = {
            let offers = self.offers.lock();
            offers.get(sha256).map(|offer| offer.size)
        };
        // A piece that nobody asked for.
        let Some(size) = size else { return };
        self.next(core, sha256, core.store.add_pack_part(sha256, size, offset, bytes));
    }
}

/// Whether a game of this version can play the recording.
pub(crate) fn check_version(info: &RecordingInfo, game: &Game) -> Result<(), Error> {
    let needed = VersionLine::of(&info.mc_version);
    if needed == VersionLine::of(&game.hello().mc_version) {
        return Ok(());
    }
    Err(Error::VersionMismatch { recorded: info.mc_version.clone(), needed: needed.to_string() })
}

/// `replay_open`
pub(crate) fn open(core: &Core, game: &Game, id: u64, recording: RecordingId) {
    let facts = || -> Result<Value, Error> {
        let info = core.store.recording(recording)?;
        check_version(&info, game)?;
        let mut start_ticks: Vec<_> =
            core.store.read_game(recording)?.starts().into_iter().map(|(tick, _)| tick).collect();
        start_ticks.sort_unstable();
        start_ticks.dedup();
        let packs = core.store.packs_of(recording)?;
        serde_json::to_value(ReplayInfo { info, start_ticks, packs }).map_err(Error::internal)
    };
    reply(core, game, id, facts());
}

/// Runs a stream on a thread of its own: it waits for the game to use up what it got.
pub(crate) fn stream(
    core: &Arc<Core>,
    game: &Arc<Game>,
    stream: u64,
    work: impl FnOnce(&Core, &OutStream) -> Result<(), Error> + Send + 'static,
) {
    // Opened here, in the call of the link, so that no credit is missed.
    let out = game.open_stream(stream);
    let (weak, game) = (Arc::downgrade(core), game.id());
    let begun = thread::Builder::new().name("replay".to_owned()).spawn(move || {
        let Some(core) = weak.upgrade() else { return };
        let error = work(&core, &out).err();
        if let Some(error) = &error {
            core.note_error("a replay", error);
        }
        out.end(error.map(|error| error.plain_body(core.language_for(Some(game)))));
    });
    if let Err(error) = begun {
        core.log.line(format!("no thread for a replay: {error}"));
    }
}

/// `replay_read`
pub(crate) fn read(core: &Arc<Core>, game: &Arc<Game>, id: u64, recording: RecordingId, tick: u64) {
    let for_game = Arc::clone(game);
    stream(core, game, id, move |core, out| {
        check_version(&core.store.recording(recording)?, &for_game)?;
        // The files are open only while they are read, not while the game takes its time: Windows cannot move a
        // recording to the trash while one of its files is open.
        let start = core.store.read_game(recording)?.best_start(tick)?;
        let Some(start) = start else {
            return Err(Error::internal(format!(
                "the recording {recording} has no beginning that can be read"
            )));
        };
        if !out.send(&StreamItem::StartState { tick: start.tick }, &start.data) {
            return Ok(());
        }
        let mut next = start.next;
        drop(start.data);
        loop {
            let chunks = core.store.read_game(recording)?.chunks_from(next)?;
            if chunks.list.is_empty() {
                return Ok(());
            }
            next = chunks.next();
            for chunk in chunks.list {
                let (from_tick, to_tick) = (chunk.tick, chunk.to_tick);
                let item = match chunk.kind {
                    ChunkKind::Start => StreamItem::StartState { tick: from_tick },
                    ChunkKind::Packet => StreamItem::Packets { from_tick, to_tick },
                    ChunkKind::OwnAction => StreamItem::OwnActions { from_tick, to_tick },
                };
                if !out.send(&item, &chunk.data) {
                    return Ok(());
                }
                core.players.with(for_game.id(), |player| player.fed = Some(Instant::now()));
            }
        }
    });
}

/// `pack_read`
pub(crate) fn read_pack(core: &Arc<Core>, game: &Arc<Game>, id: u64, sha256: String) {
    stream(core, game, id, move |core, out| {
        let mut offset = 0;
        let mut piece = vec![0; PACK_PIECE];
        loop {
            let mut file = core.store.open_pack(&sha256)?;
            let read = file.seek(SeekFrom::Start(offset)).and_then(|_| read_full(&mut file, &mut piece));
            drop(file);
            let count = read.map_err(Error::internal)?;
            let bytes = piece.get(..count).unwrap_or_default();
            if bytes.is_empty() || !out.send(&StreamItem::Pack { offset }, bytes) {
                return Ok(());
            }
            offset += count as u64;
        }
    });
}

fn read_full(file: &mut impl Read, mut into: &mut [u8]) -> std::io::Result<usize> {
    let whole = into.len();
    while !into.is_empty() {
        match file.read(into)? {
            0 => break,
            count => into = into.split_at_mut(count).1,
        }
    }
    Ok(whole - into.len())
}

/// `thumbnails_get`
pub(crate) fn thumbnails(core: &Core, game: &Game, id: u64, recording: RecordingId) {
    let send = || -> Result<Value, Error> {
        let mut sent = 0;
        for scene in core.scenes.of_recording(recording)?.0 {
            // One that cannot be read is only a missing picture.
            if let Ok(Some(png)) = core.store.thumbnail(scene.id) {
                let at = core.store.thumbnail_time(scene.id);
                let _ = game.send(&ToGame::Thumbnail { scene_id: scene.id, by: None, at }, png);
                sent += 1;
            }
        }
        Ok(count(sent))
    };
    reply(core, game, id, send());
}
