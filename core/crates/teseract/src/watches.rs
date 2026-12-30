//! Cameras for a game: `camera_watch`. Each game has one thread that works them out, so that a long video or a scene
//! that changes with every move of the mouse holds nobody up.

use std::collections::HashMap;
use std::sync::{Arc, Condvar, Weak};
use std::thread;
use std::time::Duration;

use serde::Deserialize;
use serde_json::Value;
use teseract_core::order::{Held, Ordered, Rank};
use teseract_core::{Error, KeyframeId, Scene, SceneId, Text, TrackId};
use teseract_link::{CameraSource, Game, ToGame, encode_cameras, eye_spans};
use teseract_timeline::{KeyframeEdit, SceneCamera, with_keyframes};

use crate::service::Core;

/// Frames in one message: 2048 are 144 KB.
const PIECE: u32 = 2048;
/// The thread waits while more than this is on its way to the game.
const ON_THE_WAY: usize = 8 << 20;

#[derive(Debug, Clone, PartialEq)]
pub(crate) struct Watch {
    pub(crate) range: u64,
    pub(crate) of: CameraSource,
    pub(crate) start: f64,
    pub(crate) fps: f64,
    pub(crate) count: u32,
    /// The only tracks that count, or none for all.
    pub(crate) only: Option<Arc<[TrackId]>>,
    /// Keyframes that are dragged, on top of those of the scene.
    pub(crate) draft: Option<Arc<[Value]>>,
    /// Has to be worked out, again or for the first time.
    pub(crate) due: bool,
}

pub(crate) struct Watches {
    core: Weak<Core>,
    game: Arc<Game>,
    state: Ordered<State>,
    news: Condvar,
}

#[derive(Default)]
struct State {
    watches: HashMap<u64, Watch>,
    has_thread: bool,
    closed: bool,
}

impl Watches {
    pub(crate) fn new(core: &Arc<Core>, game: &Arc<Game>) -> Arc<Self> {
        Arc::new(Self {
            core: Arc::downgrade(core),
            game: Arc::clone(game),
            state: Ordered::new(Rank::Watches, State::default()),
            news: Condvar::new(),
        })
    }

    fn state(&self) -> Held<'_, State> {
        self.state.lock()
    }

    pub(crate) fn watch(self: &Arc<Self>, id: u64, watch: Watch) {
        let mut state = self.state();
        state.watches.insert(id, watch);
        if !state.has_thread {
            let watches = Arc::clone(self);
            let begun = thread::Builder::new().name("cameras".to_owned()).spawn(move || watches.work());
            state.has_thread = begun.is_ok();
        }
        self.news.notify_all();
    }

    pub(crate) fn unwatch(&self, id: u64) {
        self.state().watches.remove(&id);
    }

    /// The scene changed or is gone.
    pub(crate) fn scene_changed(&self, scene: SceneId) {
        let mut state = self.state();
        for watch in state.watches.values_mut().filter(|watch| watch.of == CameraSource::SceneId(scene)) {
            watch.due = true;
        }
        self.news.notify_all();
    }

    pub(crate) fn close(&self) {
        let mut state = self.state();
        state.closed = true;
        state.watches.clear();
        self.news.notify_all();
    }

    fn work(&self) {
        loop {
            let (id, watch) = {
                let mut state = self.state();
                loop {
                    if state.closed {
                        return;
                    }
                    if let Some((id, watch)) = state.watches.iter_mut().find(|(_, watch)| watch.due) {
                        watch.due = false;
                        break (*id, watch.clone());
                    }
                    state = state.wait(&self.news);
                }
            };
            let Some(core) = self.core.upgrade() else { return };
            if let Err(error) = self.answer(&core, id, &watch) {
                core.note_error("camera_watch", &error);
                let body = error.plain_body(core.language_for(Some(self.game.id())));
                let mut state = self.state();
                // Only if it was not changed meanwhile: then the new one gets an answer of its own.
                if state.watches.get(&id).is_some_and(|now| !now.due && now.range == watch.range) {
                    state.watches.remove(&id);
                    let end = ToGame::CameraEnd { watch: id, range: watch.range, error: body };
                    let _ = self.game.send(&end, Vec::new());
                }
            }
        }
    }

    /// Whether this answer is still wanted.
    fn is_current(&self, id: u64, watch: &Watch) -> bool {
        let state = self.state();
        !state.closed && state.watches.get(&id).is_some_and(|now| !now.due && now.range == watch.range)
    }

    fn answer(&self, core: &Core, id: u64, watch: &Watch) -> Result<(), Error> {
        if !(watch.start.is_finite() && watch.fps.is_finite() && watch.fps > 0.0) {
            return Err(Error::invalid(
                Text::new("카메라를 볼 시각이 맞지 않아요.", "The moments for the camera do not fit."),
                Text::new(
                    "start는 수로, fps는 0보다 큰 수로 보내 주세요.",
                    "Send a number for start and one above 0 for fps.",
                ),
            ));
        }
        let (scene, revision, fov): (Arc<Scene>, u64, f64) = match watch.of {
            CameraSource::SceneId(scene) => {
                let (scene, revision) = core.scenes.get(scene)?;
                (scene, revision, core.settings().advanced.default_fov)
            }
            CameraSource::JobId(job) => {
                let exports = core.exports().ok_or_else(|| Error::internal("the core closes"))?;
                let snapshot = exports.snapshot(job)?;
                (Arc::new(snapshot.scene), 1, snapshot.default_fov)
            }
        };
        // A keyframe may be dragged to where none can be. Then the scene is seen as it is, and the watch goes on.
        let scene = match watch.draft.as_deref().map(|draft| dragged(&scene, draft)) {
            Some(Ok(with)) => Arc::new(with),
            _ => scene,
        };
        let scene = match &watch.only {
            Some(only) => {
                let mut alone = Scene::clone(&scene);
                alone.tracks.retain(|track| only.contains(&track.id));
                Arc::new(alone)
            }
            None => scene,
        };
        let camera = SceneCamera::new(&scene, core.summary(scene.recording_id)?, fov);
        let mut first = 0;
        loop {
            let count = PIECE.min(watch.count - first);
            let cameras: Vec<_> = (first..first + count)
                .map(|frame| camera.at(watch.start + f64::from(frame) / watch.fps))
                .collect();
            let (body, warnings, look) = encode_cameras(&cameras);
            let eyes = eye_spans(&cameras);
            if !self.is_current(id, watch) {
                return Ok(());
            }
            let frames = ToGame::CameraFrames {
                watch: id,
                range: watch.range,
                revision,
                first,
                count,
                warnings,
                eyes,
                look: look.look,
                falls: look.falls,
            };
            if self.game.send(&frames, body).is_err() {
                return Ok(());
            }
            first += count;
            if first >= watch.count {
                return Ok(());
            }
            while !self.game.link().wait_below(ON_THE_WAY, Duration::from_secs(1)) {
                if self.game.link().is_closed() || !self.is_current(id, watch) {
                    return Ok(());
                }
            }
        }
    }
}

/// The scene with keyframes that somebody has not let go of yet.
fn dragged(scene: &Scene, draft: &[Value]) -> Result<Scene, Error> {
    let edits = draft.iter().map(KeyframeEdit::deserialize).collect::<Result<_, _>>();
    with_keyframes(scene, edits.map_err(Error::internal)?, KeyframeId::random)
}
