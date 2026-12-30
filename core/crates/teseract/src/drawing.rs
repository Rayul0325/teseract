//! Games that draw: for videos, for pictures an AI wants to see, and for restart points. Which game may do it is
//! decided in [`crate::routing`] alone.

use std::collections::{BTreeMap, HashMap};
use std::sync::mpsc::{self, Receiver, Sender};
use std::sync::{Arc, Weak};
use std::thread;
use std::time::Duration;

use serde_json::Value;
use teseract_core::order::{self, Ordered, Rank};
use teseract_core::{
    Actor, AiName, CameraState, ClientId, ClientRole, DrawnBy, Error, ExportSettings, RecordingId, Sight,
    SightLine, Text, Thing,
};
use teseract_link::{
    ExportOrder, Game, Graphics, PreviewDone, RestartIntake, SightDone, ToGame, encode_cameras, eye_spans,
    game_memory_full,
};
use teseract_render::{DrawingGame, Games, InLine, Stop};
use teseract_workers::{Ask, Holder, Lease, Ticket, VersionLine, Work};

use crate::games::{ask, refuse, reply};
use crate::routing::{Wish, game_for};
use crate::service::Core;

/// How long a hidden game may take to open a recording or draw. One that hangs is ended earlier, which also ends this.
const LONG: Duration = Duration::from_secs(600);
/// How often somebody who waits in line looks whether that is still wanted.
const LOOK: Duration = Duration::from_millis(200);
/// How a PNG file begins.
const PNG: &[u8] = b"\x89PNG\r\n\x1a\n";

/// A PNG picture, its place in the order, and what is not on it.
type Numbered = (u32, Vec<u8>, Gaps);

/// What is missing on a picture.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub(crate) struct Gaps {
    /// Something did not come in time.
    pub incomplete: bool,
    /// The recording has some of the land there only from this tick on.
    pub land_from: Option<u64>,
}

/// What came of asking for pictures.
pub(crate) struct Drawn {
    pub pictures: Vec<Vec<u8>>,
    /// One for each picture.
    pub gaps: Vec<Gaps>,
    /// The last one once more, in the size for the list of scenes.
    pub small: Option<Vec<u8>>,
    /// What the game could not show of the scene.
    pub without: Vec<String>,
}

/// Pictures and restart points that are on their way from games.
pub(crate) struct Drawing {
    /// By game and the number of the request.
    pictures: Ordered<HashMap<(ClientId, u64), Sender<Numbered>>>,
    points: Ordered<HashMap<(ClientId, u64), Points>>,
}

struct Points {
    recording: RecordingId,
    intake: RestartIntake,
    /// The user's game made it by the way and waits for the answer.
    is_kept: bool,
}

impl Default for Drawing {
    fn default() -> Self {
        let (pictures, points) = (HashMap::new(), HashMap::new());
        Self { pictures: Ordered::new(Rank::Drawing, pictures), points: Ordered::new(Rank::Drawing, points) }
    }
}

/// The size and look of preview pictures.
#[derive(Debug, Clone)]
pub(crate) struct Look {
    pub width: u32,
    pub height: u32,
    pub settings: ExportSettings,
    pub visible: Arc<BTreeMap<Thing, bool>>,
}

impl Drawing {
    /// `preview_picture`
    pub(crate) fn picture(&self, order: (ClientId, u64), index: u32, png: Vec<u8>, gaps: Gaps) {
        if let Some(to) = self.pictures.lock().get(&order) {
            let _ = to.send((index, png, gaps));
        }
    }

    pub(crate) fn game_gone(&self, game: ClientId) {
        self.pictures.lock().retain(|(of, _), _| *of != game);
        self.points.lock().retain(|(of, _), _| *of != game);
    }

    /// From now on this game may send restart points for its answer to this request.
    pub(crate) fn expect_points(&self, key: (ClientId, u64), recording: RecordingId, intake: RestartIntake) {
        self.points.lock().insert(key, Points { recording, intake, is_kept: false });
    }

    /// The same for one that the user's game made by the way. It gets its answer when that is saved.
    pub(crate) fn expect_kept_point(
        &self,
        key: (ClientId, u64),
        recording: RecordingId,
        intake: RestartIntake,
    ) {
        self.points.lock().insert(key, Points { recording, intake, is_kept: true });
    }

    pub(crate) fn forget_points(&self, key: (ClientId, u64)) {
        self.points.lock().remove(&key);
    }

    /// `restart_point`
    pub(crate) fn restart_point(
        &self,
        core: &Arc<Core>,
        game: &Arc<Game>,
        order: u64,
        tick: u64,
        more: bool,
        piece: &[u8],
    ) {
        let mut points = self.points.lock();
        let key = (game.id(), order);
        let Some(of) = points.get_mut(&key) else { return };
        let recording = of.recording;
        if of.is_kept {
            let state = match of.intake.take(tick, more, piece) {
                Ok(None) => return,
                Ok(Some((_, state))) => Ok(state),
                Err(error) => Err(Error::internal(error)),
            };
            points.remove(&key);
            drop(points);
            keep(core, game, order, (recording, tick), state);
            return;
        }
        let saved =
            of.intake.take(tick, more, piece).map_err(Error::internal).and_then(|whole| match whole {
                Some((tick, state)) => core.store.add_restart_point(recording, tick, state),
                None => Ok(()),
            });
        if let Err(error) = saved {
            // Those that are complete are good. Without the others jumps only take longer.
            core.log.line(format!("restart points of {recording}: {error}"));
            points.remove(&key);
            let _ = Game::send(game, &ToGame::Cancel { request: order }, Vec::new());
        }
    }
}

/// Saves a point of the user's game and answers. On a thread of its own: this game also waits for cameras, over the same
/// link, and packing takes a while. It sends the next point only after the answer.
fn keep(
    core: &Arc<Core>,
    game: &Arc<Game>,
    id: u64,
    (recording, tick): (RecordingId, u64),
    state: Result<Vec<u8>, Error>,
) {
    let (weak, to) = (Arc::downgrade(core), Arc::clone(game));
    let begun = thread::Builder::new().name("point".to_owned()).spawn(move || {
        let Some(core) = weak.upgrade() else { return };
        match state.and_then(|state| core.store.add_restart_point(recording, tick, state)) {
            Ok(()) => reply(&core, &to, id, Ok(Value::Object(serde_json::Map::new()))),
            Err(error) => {
                core.log.line(format!("a restart point of {recording}: {error}"));
                refuse(&core, &to, id, &error);
            }
        }
    });
    if let Err(error) = begun {
        refuse(core, game, id, &Error::internal(error));
    }
}

/// Waits for the turn, as long as somebody wants it.
fn wait(ticket: &Ticket, wanted: impl Fn() -> bool) -> Option<Result<Lease, Error>> {
    order::has_no_lock();
    loop {
        if let Some(answer) = ticket.wait_for(LOOK) {
            return Some(answer);
        }
        if !wanted() {
            return None;
        }
    }
}

/// The background games know AIs by their name. A person has none.
fn name_of(who: &Actor) -> Result<AiName, Error> {
    match who {
        Actor::Ai(name) => Ok(name.clone()),
        Actor::Human => AiName::new("human"),
    }
}

/// A start state that takes nearly as many bytes in the file as before was packed by the game already, as those of a wide view
/// are. Unpacked they have about so many times as many.
const PACKED: f64 = 5.5;
/// Smaller ones are never packed by the game.
const PLAIN: u64 = 4 << 20;

/// How large the land is, from the bytes of a start state before and after the store packed it.
fn land(whole: u64, stored: u64) -> u64 {
    if is_packed(whole, stored) { (whole as f64 * PACKED) as u64 } else { whole }
}

/// Whether the game packed a start state itself. The store then cannot see what two of them have in common.
pub(crate) fn is_packed(whole: u64, stored: u64) -> bool {
    whole > PLAIN && stored as f64 > whole as f64 * 0.9
}

impl Core {
    /// How large the land of a recording is, which tells how much memory a game needs for it. 0 if that cannot be read: then
    /// the game says what is wrong.
    pub(crate) fn land_of(&self, recording: RecordingId) -> u64 {
        let largest = self.store.read_game(recording).map(|reader| reader.largest_start());
        let (whole, stored) = largest.unwrap_or_default();
        land(whole, stored)
    }

    /// Has a background game do something with a recording. Starts one if necessary.
    fn with_worker<T>(
        &self,
        who: &Actor,
        recording: RecordingId,
        gone: &dyn Fn() -> bool,
        work: impl Fn(&Lease, &Game) -> Result<T, Error>,
    ) -> Result<T, Error> {
        if game_for(who, Wish::DrawPictures) != Some(ClientRole::Worker) {
            return Err(Error::internal("pictures are only drawn by background games"));
        }
        let mc_version = self.store.recording(recording)?.mc_version;
        let land = self.land_of(recording);
        let ask =
            Ask { work: Work::Preview, who: name_of(who)?, mc_version, recording, graphics: None, land };
        let mut again = true;
        loop {
            let ticket = self.workers.ask(ask.clone(), Arc::new(()))?;
            let Some(lease) = wait(&ticket, || !gone()) else {
                return Err(Error::internal("whoever wanted the pictures is gone"));
            };
            let lease = lease?;
            let result = self.opened(&lease, who, recording).and_then(|game| work(&lease, &game));
            match (result, lease.check()) {
                // Another game would have no more of it.
                (Err(error), _) if error == game_memory_full() => return Err(self.workers.memory_full()),
                (Err(_), Err(full @ Error::WorkerMemoryFull { .. })) => return Err(full),
                (Err(_), Err(_)) if again => again = false,
                (Err(_), Err(broke)) => return Err(broke),
                (result, _) => return result,
            }
        }
    }

    /// The game of this lease, with the recording open in it.
    fn opened(&self, lease: &Lease, who: &Actor, recording: RecordingId) -> Result<Arc<Game>, Error> {
        let game = self.players.find(lease.game()).ok_or_else(|| Error::internal("the game is gone"))?;
        if lease.open_recording() != Some(recording) {
            let by = who.clone();
            ask(&game, LONG, |id| ToGame::OpenRecording { id, recording_id: recording, by }, Vec::new())?;
        }
        Ok(game)
    }

    /// Has a background game draw the recording as `cameras` see it.
    pub(crate) fn draw_pictures(
        &self,
        who: &Actor,
        recording: RecordingId,
        cameras: &[CameraState],
        look: &Look,
        small: Option<&Look>,
        gone: &dyn Fn() -> bool,
    ) -> Result<Drawn, Error> {
        self.with_worker(who, recording, gone, |lease, game| {
            let drawn = self.request_pictures(lease, game, recording, cameras, look)?;
            // The small one for the list of scenes in the editor.
            let small = match (small, cameras.split_last()) {
                (Some(small), Some((last, _))) => self
                    .request_pictures(lease, game, recording, std::slice::from_ref(last), small)?
                    .pictures
                    .pop(),
                _ => None,
            };
            Ok(Drawn { small, ..drawn })
        })
    }

    /// Asks a background game what is in the way of these looks, tick by tick. One answer for each line, in order.
    pub(crate) fn ask_sight(
        &self,
        who: &Actor,
        recording_id: RecordingId,
        looks: &[(u64, Vec<SightLine>)],
        gone: &dyn Fn() -> bool,
    ) -> Result<Vec<Sight>, Error> {
        self.with_worker(who, recording_id, gone, |lease, game| {
            let mut all = Vec::new();
            for (tick, lines) in looks {
                if gone() {
                    return Err(Error::internal("whoever wanted to know is gone"));
                }
                let make = |id| ToGame::SightRequest { id, recording_id, tick: *tick, lines: lines.clone() };
                let answer = ask(game, LONG, make, Vec::new())?;
                let done = serde_json::from_value::<SightDone>(answer).ok();
                let seen = done.map(|done| done.seen).filter(|seen| seen.len() == lines.len());
                all.extend(seen.ok_or_else(|| {
                    lease.spoil();
                    Error::internal("a background game did not say what is in the way")
                })?);
            }
            Ok(all)
        })
    }

    fn request_pictures(
        &self,
        lease: &Lease,
        game: &Game,
        recording_id: RecordingId,
        cameras: &[CameraState],
        look: &Look,
    ) -> Result<Drawn, Error> {
        let count = u32::try_from(cameras.len()).map_err(Error::internal)?;
        let (body, _, head) = encode_cameras(cameras);
        let eyes = eye_spans(cameras);
        let (to, pictures) = mpsc::channel();
        let mut key = None;
        let Look { width, height, settings, visible } = look;
        let result = ask(
            game,
            LONG,
            |id| {
                // Known before the game can answer.
                key = Some((game.id(), id));
                self.drawing.pictures.lock().insert((game.id(), id), to);
                ToGame::PreviewRequest {
                    id,
                    recording_id,
                    count,
                    width: *width,
                    height: *height,
                    show_hud: settings.show_hud,
                    show_hand: settings.show_hand,
                    show_nametags: settings.show_nametags,
                    show_chat: settings.show_chat,
                    show_boss_bar: settings.show_boss_bar,
                    show_scoreboard: settings.show_scoreboard,
                    show_titles: settings.show_titles,
                    show_action_bar: settings.show_action_bar,
                    show_hotbar: settings.show_hotbar,
                    visible: (**visible).clone(),
                    eyes,
                    look: head.look,
                    falls: head.falls,
                }
            },
            body,
        );
        if let Some(key) = key {
            self.drawing.pictures.lock().remove(&key);
        }
        let done = result?;
        let (pictures, gaps) = in_order(&pictures, count).ok_or_else(|| {
            lease.spoil();
            Error::internal("a background game did not send the pictures it said it drew")
        })?;
        // The pictures are good, whatever a game says about them that nobody understands.
        let done: PreviewDone = serde_json::from_value(done).unwrap_or_default();
        Ok(Drawn { pictures, gaps, small: None, without: done.without })
    }

    /// Somebody may be able to draw now who could not before, or the other way round.
    pub(crate) fn games_changed(&self) {
        if let Some(exports) = self.exports() {
            exports.games_changed();
        }
    }

    /// The user's game that draws this recording. The one in which the person asked, if it is there: several can show the
    /// same recording, and none of the others should begin to draw by itself.
    fn main_for(&self, asked_in: Option<ClientId>, recording: RecordingId) -> Result<Arc<Game>, Error> {
        let mut mains = self.players.mains();
        if let Some(asked) = mains.iter().position(|game| Some(game.id()) == asked_in) {
            mains = vec![mains.swap_remove(asked)];
        }
        if mains.is_empty() {
            return Err(Error::NoClient);
        }
        let recorded = self.store.recording(recording)?.mc_version;
        let needed = VersionLine::of(&recorded);
        let mut showing = self.players.editing(Some(recording), &[]);
        showing.retain(|game| mains.iter().any(|main| main.id() == game.id()));
        let fits = |game: &&Arc<Game>| VersionLine::of(&game.hello().mc_version) == needed;
        // The one that shows it, else the one used last.
        let found = showing.iter().find(fits).or_else(|| mains.iter().find(fits)).cloned();
        found.ok_or_else(|| Error::VersionMismatch { recorded, needed: needed.to_string() })
    }
}

/// All pictures of an order, if they are really there.
fn in_order(pictures: &Receiver<Numbered>, count: u32) -> Option<(Vec<Vec<u8>>, Vec<Gaps>)> {
    let mut found: Vec<_> = pictures.try_iter().filter(|(_, png, _)| png.starts_with(PNG)).collect();
    found.sort_by_key(|(index, ..)| *index);
    let whole = found.iter().map(|(index, ..)| *index).eq(0..count);
    whole.then(|| found.into_iter().map(|(_, png, gaps)| (png, gaps)).unzip())
}

// Videos

/// Finds games for the videos of `teseract-render`.
pub(crate) struct GamesForVideos(pub Weak<Core>);

/// A game while it draws a video.
struct Drawer {
    game: Arc<Game>,
    graphics: Option<Graphics>,
    /// Gives a background game back when the video no longer needs it.
    lease: Option<Lease>,
}

/// Told about a background game that draws a video. `teseract-render` hears of a link that ends, but a game that hangs keeps
/// its link while it has its time to close. A video gives its game back as soon as it pauses, so nobody has to ask for it.
struct OfVideo(Weak<Core>);

impl Holder for OfVideo {
    fn lost(&self, game: ClientId, _: &Error) {
        if let Some(exports) = self.0.upgrade().and_then(|core| core.exports()) {
            exports.game_gone(game);
        }
    }
}

impl Games for GamesForVideos {
    fn places(&self, who: DrawnBy) -> usize {
        let Some(core) = self.0.upgrade() else { return 0 };
        match who {
            DrawnBy::Main => usize::from(!core.players.mains().is_empty()),
            // Not more, although the line for the games could take them all: the videos would run a race for the first
            // place in it, and whoever asks for three videos wants them in that order.
            DrawnBy::Worker => core.settings().worker_max.get() as usize,
        }
    }

    fn check(&self, who: DrawnBy, asked_in: Option<ClientId>, recording: RecordingId) -> Result<(), Error> {
        let core = self.core()?;
        match who {
            DrawnBy::Main => core.main_for(asked_in, recording).map(|_| ()),
            DrawnBy::Worker => core.workers.check(&core.store.recording(recording)?.mc_version),
        }
    }

    fn get(
        &self,
        who: DrawnBy,
        by: &Actor,
        asked_in: Option<ClientId>,
        recording: RecordingId,
        graphics: Option<Graphics>,
        line: &InLine<'_>,
    ) -> Result<Box<dyn DrawingGame>, Error> {
        let (core, stop) = (self.core()?, line.stop);
        // A video of a person that an AI resumed is drawn by a background game, but nothing goes the other way.
        if who == DrawnBy::Main {
            if game_for(by, Wish::DrawVideo) != Some(ClientRole::Main) {
                return Err(Error::internal("only the user has the user's game draw"));
            }
            drop(core);
            let core = self.wait_for_asker(asked_in, stop)?;
            let game = core.main_for(asked_in, recording)?;
            let graphics = core.workers.graphics_of_user(&game.hello().mc_version);
            return Ok(Box::new(Drawer { game, graphics, lease: None }));
        }
        let mc_version = core.store.recording(recording)?.mc_version;
        let land = core.land_of(recording);
        let ask = Ask { work: Work::Export, who: name_of(by)?, mc_version, recording, graphics, land };
        let ticket = core.workers.ask(ask, Arc::new(OfVideo(self.0.clone())))?;
        drop(core);
        let still_wanted = || {
            line.waits_for(ticket.short_of().as_ref());
            !stop.asked()
        };
        let lease = wait(&ticket, still_wanted).ok_or_else(|| Error::internal("not wanted any more"))??;
        let core = self.core()?;
        let Some(game) = core.players.find(lease.game()) else {
            // It vanished just now. Nobody else should get it, and the video goes on in another one.
            lease.spoil();
            return Err(teseract_render::game_gone());
        };
        let graphics = core.workers.graphics_of(lease.game());
        Ok(Box::new(Drawer { game, graphics, lease: Some(lease) }))
    }

    fn explain(&self, who: DrawnBy, error: Error) -> Error {
        if error != game_memory_full() {
            return error;
        }
        match (who, self.core()) {
            // It has its memory from the launcher.
            (DrawnBy::Main, _) => Error::ExportImpossible {
                problem: Text::new(
                    "마크의 메모리가 다 차서 이 녹화본을 그리지 못했어요.",
                    "Minecraft ran out of memory while drawing this recording.",
                ),
                fix: Text::new(
                    "런처의 설정에서 마크에 줄 메모리를 늘리고 마크를 다시 켠 뒤 이어서 내보내 주세요(export_resume).",
                    "Give Minecraft more memory in the settings of the launcher, start it again, and resume the video (export_resume).",
                ),
            },
            (DrawnBy::Worker, Ok(core)) => core.workers.memory_full(),
            (DrawnBy::Worker, Err(_)) => error,
        }
    }
}

impl GamesForVideos {
    fn core(&self) -> Result<Arc<Core>, Error> {
        self.0.upgrade().ok_or_else(|| Error::internal("the core closes"))
    }

    /// Waits while the game that asked is only away for a moment, such as after a new start of the core. Another one that is
    /// back sooner must not begin with its video.
    fn wait_for_asker(&self, asked_in: Option<ClientId>, stop: &Stop) -> Result<Arc<Core>, Error> {
        order::has_no_lock();
        let mut has_waited = false;
        loop {
            let core = self.core()?;
            let wait = Duration::from_secs(core.settings().advanced.reconnect_wait_seconds.into());
            let is_expected = asked_in.is_some_and(|id| core.players.may_come_back(id, wait));
            // The others may have left meanwhile. That is no failure of the video, which would have waited without us.
            if !is_expected && !(has_waited && core.players.mains().is_empty()) {
                return Ok(core);
            }
            if stop.asked() {
                return Err(Error::internal("not wanted any more"));
            }
            has_waited = true;
            drop(core);
            std::thread::sleep(LOOK);
        }
    }
}

impl DrawingGame for Drawer {
    fn id(&self) -> ClientId {
        self.game.id()
    }

    fn graphics(&self) -> Option<Graphics> {
        self.graphics
    }

    fn spoil(&self) {
        if let Some(lease) = &self.lease {
            lease.spoil();
        }
    }

    fn begin(&self, by: &Actor, order: &ExportOrder, limit: Duration, stop: &Stop) -> Result<(), Error> {
        self.game.begin(by, order, limit, stop)
    }

    fn send(&self, message: &ToGame) -> Result<(), Error> {
        DrawingGame::send(&self.game, message)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The numbers are those of real recordings with 12 and with 32 chunks around the player.
    #[test]
    fn the_land_of_a_wide_view_was_packed_by_the_game() {
        assert_eq!(land(15 << 20, 3 << 20), 15 << 20);
        let wide = land(31 << 20, 31 << 20) >> 20;
        assert!((160..180).contains(&wide), "{wide}");
        // A small one with nothing to pack.
        assert_eq!(land(100, 100), 100);
        assert_eq!(land(0, 0), 0);
    }
}
