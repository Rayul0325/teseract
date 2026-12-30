//! Scenes as they are now, with whose turn it is. Every change goes through here: check the turn, change, save, tell.
//!
//! Each scene has a lock of its own, so that work on one never waits for another. While it is held, the change is saved
//! and told to the games, so everybody hears of changes in the order in which they happened.
//!
//! A disk can hang while something is saved. Whose turn it is therefore lies apart, in the [`Seat`] of a scene: what
//! concerns all scenes, such as the names in use, the clock and every call of an AI, looks only there and never waits.

use std::collections::{HashMap, HashSet};
use std::sync::Arc;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{Duration, Instant};

use teseract_core::order::{Ordered, Rank};
use teseract_core::{
    Actor, AiName, Error, Item, Language, RecordingId, Scene, SceneId, Timestamp, Turn, TurnHolder, TurnId,
};
use teseract_store::Store;
use teseract_timeline::{
    Activity, ExportCue, Idle, Presence, SceneEditor, Stamp, ai_called, begin_edit, check_export,
    core_started, expire_turn, release_turn, take_turn,
};

/// A scene nobody works on leaves the memory after this time.
const KEEP: Duration = Duration::from_secs(120);

/// Who hears about changes. Called with the lock of the scene held: only pass it on.
pub(crate) trait Listener: Send + Sync {
    /// Its contents changed.
    fn scene_changed(&self, scene: &Scene, revision: u64, by: &Actor);
    /// Whose turn it is changed.
    fn turn_changed(&self, scene: SceneId, turn: &Turn);
    /// What a change of turn means for videos.
    fn cue(&self, scene: SceneId, since: Timestamp, cue: ExportCue);
    /// Something for the log.
    fn log(&self, line: &str);
}

struct Open {
    /// Its turn is the one of the seat. Only [`Scenes::turn`] changes it.
    scene: Arc<Scene>,
    /// Grows with every change of any scene, so it never goes back, also if a scene is read anew.
    revision: u64,
    used: Instant,
}

/// Whose turn it is, and when its holder was last heard of.
struct Seat {
    turn: Turn,
    activity: Activity,
    /// The turn is over because of the time, and somebody is about to end it.
    is_ending: bool,
}

/// Both are `None` until the scene is read, and after it was deleted.
struct Slot {
    /// Held during a whole change, also while it is saved. Whoever has it never waits for the one of another scene; only
    /// [`Scenes::delete_recording`] takes several.
    open: Ordered<Option<Open>>,
    /// Held only for a moment, never while something is read, saved or told. Who changes the turn has `open` as well.
    seat: Ordered<Option<Seat>>,
}

impl Slot {
    const fn new(open: Option<Open>, seat: Option<Seat>) -> Self {
        Self { open: Ordered::new(Rank::Scene, open), seat: Ordered::new(Rank::Turn, seat) }
    }

    fn empty() -> Arc<Self> {
        Arc::new(Self::new(None, None))
    }
}

/// A scene while its lock is held.
struct Held<'a> {
    open: &'a mut Open,
    seat: &'a Ordered<Option<Seat>>,
}

pub(crate) struct Scenes {
    store: Store,
    listener: Arc<dyn Listener>,
    /// Nobody waits for a scene while holding this.
    slots: Ordered<HashMap<SceneId, Arc<Slot>>>,
    /// Scenes that were read in the life of this core. The first time is special: see [`core_started`].
    met: Ordered<HashSet<SceneId>>,
    /// Held while a scene comes to a recording and while a recording is deleted.
    births: Ordered<()>,
    revision: AtomicU64,
}

fn no_scene(id: SceneId) -> Error {
    Error::NotFound { what: Item::Scene, id: id.to_string() }
}

/// What the settings say about turns and the history, read for each call.
#[derive(Debug, Clone, Copy)]
pub(crate) struct Rules {
    pub idle: Idle,
    pub history_limit: u32,
}

impl Scenes {
    /// Reads every scene once, so that turns of connections that ended with the last core are free again.
    pub(crate) fn open(store: Store, listener: Arc<dyn Listener>) -> Self {
        let scenes = Self {
            store,
            listener,
            slots: Ordered::new(Rank::Scenes, HashMap::new()),
            met: Ordered::new(Rank::ScenesMet, HashSet::new()),
            births: Ordered::new(Rank::Births, ()),
            revision: AtomicU64::new(1),
        };
        let recordings = scenes.store.recordings().unwrap_or_default().items;
        for scene in recordings.iter().flat_map(|info| scenes.store.scenes(info.id).unwrap_or_default().items)
        {
            let id = scene.id;
            let (open, seat) = scenes.meet(scene);
            if seat.turn.holder != TurnHolder::None {
                let slot = Slot::new(Some(open), Some(seat));
                scenes.slots.lock().insert(id, Arc::new(slot));
            }
        }
        scenes
    }

    /// Takes a scene that was just read from the disk into the memory.
    fn meet(&self, mut scene: Scene) -> (Open, Seat) {
        let now = Timestamp::now();
        let mut activity = Activity::new(now);
        let before = scene.turn.clone();
        if self.met.lock().insert(scene.id) {
            activity = core_started(&mut scene.turn, now);
        } else if scene.turn.holder != TurnHolder::None {
            // One that somebody has never leaves the memory. So it was deleted while the disk could not save that nobody
            // has it any more, and now it is back.
            scene.turn = Turn::free(now);
        }
        if scene.turn != before {
            self.save_turn(&scene);
        }
        let seat = Seat { turn: scene.turn.clone(), activity, is_ending: false };
        (Open { scene: Arc::new(scene), revision: self.next_revision(), used: Instant::now() }, seat)
    }

    fn next_revision(&self) -> u64 {
        self.revision.fetch_add(1, Ordering::SeqCst)
    }

    /// A full disk must not keep a person from taking a scene back, so the turn counts even if it cannot be saved.
    fn save_turn(&self, scene: &Scene) {
        if let Err(error) = self.store.save_scene(scene) {
            self.listener.log(&format!("the turn of the scene {} was not saved: {error}", scene.id));
        }
    }

    fn with<T>(&self, id: SceneId, work: impl FnOnce(&mut Held<'_>) -> Result<T, Error>) -> Result<T, Error> {
        loop {
            let slot = Arc::clone(self.slots.lock().entry(id).or_insert_with(Slot::empty));
            let mut open = slot.open.lock();
            if !self.is_current(id, &slot) {
                continue;
            }
            if open.is_none() {
                match self.store.scene(id) {
                    Ok(scene) => {
                        let (read, seat) = self.meet(scene);
                        *slot.seat.lock() = Some(seat);
                        *open = Some(read);
                    }
                    Err(error) => {
                        self.slots.lock().remove(&id);
                        return Err(error);
                    }
                }
            }
            let open = open.as_mut().ok_or_else(|| no_scene(id))?;
            open.used = Instant::now();
            return work(&mut Held { open, seat: &slot.seat });
        }
    }

    /// Whether this slot still counts. It may have left the memory before its lock was free.
    fn is_current(&self, id: SceneId, slot: &Arc<Slot>) -> bool {
        self.slots.lock().get(&id).is_some_and(|now| Arc::ptr_eq(now, slot))
    }

    /// Every scene in the memory. Scenes that somebody has are always among them.
    fn all(&self) -> Vec<(SceneId, Arc<Slot>)> {
        self.slots.lock().iter().map(|(id, slot)| (*id, Arc::clone(slot))).collect()
    }

    /// Changes the turn, and tells everybody what follows.
    fn turn<T>(
        &self,
        held: &mut Held<'_>,
        change: impl FnOnce(&mut Turn, &mut Activity) -> Result<(T, Option<ExportCue>), Error>,
    ) -> Result<T, Error> {
        let (answer, cue, turn) = {
            let mut seat = held.seat.lock();
            let seat = seat.as_mut().ok_or_else(|| no_scene(held.open.scene.id))?;
            let mut turn = seat.turn.clone();
            let (answer, cue) = change(&mut turn, &mut seat.activity)?;
            if turn == seat.turn {
                return Ok(answer);
            }
            seat.turn = turn.clone();
            (answer, cue, turn)
        };
        let scene = Arc::make_mut(&mut held.open.scene);
        scene.turn = turn;
        self.save_turn(scene);
        self.listener.turn_changed(scene.id, &scene.turn);
        if let Some(cue) = cue {
            self.listener.cue(scene.id, scene.turn.since, cue);
        }
        Ok(answer)
    }

    // Reading

    /// The scene as it is now, and its revision.
    pub(crate) fn get(&self, id: SceneId) -> Result<(Arc<Scene>, u64), Error> {
        self.with(id, |held| Ok((Arc::clone(&held.open.scene), held.open.revision)))
    }

    /// The scenes of a recording, by name, as they are now. The second is what could not be read.
    pub(crate) fn of_recording(
        &self,
        recording: RecordingId,
    ) -> Result<(Vec<Arc<Scene>>, Vec<Error>), Error> {
        let listing = self.store.scenes(recording)?;
        let mut scenes = Vec::with_capacity(listing.items.len());
        for saved in listing.items {
            match self.get(saved.id) {
                Ok((scene, _)) => scenes.push(scene),
                // Deleted in this moment.
                Err(Error::NotFound { .. }) => {}
                Err(error) => return Err(error),
            }
        }
        scenes.sort_by(|a, b| a.name.cmp(&b.name).then(a.id.cmp(&b.id)));
        Ok((scenes, listing.problems))
    }

    /// Whether somebody has a scene.
    pub(crate) fn any_held(&self) -> bool {
        self.is_any(|turn| turn.holder != TurnHolder::None)
    }

    /// Whether an AI of this name has a scene.
    pub(crate) fn has_one(&self, name: &AiName) -> bool {
        self.is_any(|turn| is_with(turn, name))
    }

    fn is_any(&self, is_it: impl Fn(&Turn) -> bool) -> bool {
        self.all().iter().any(|(_, slot)| slot.seat.lock().as_ref().is_some_and(|seat| is_it(&seat.turn)))
    }

    /// The scenes a person took back and still keeps, for the videos that wait for them.
    pub(crate) fn taken_back(&self) -> Vec<(SceneId, Timestamp)> {
        let look = |slot: &Slot| {
            let seat = slot.seat.lock();
            let turn = &seat.as_ref()?.turn;
            turn.taken_back.then_some(turn.since)
        };
        self.all().iter().filter_map(|(id, slot)| Some((*id, look(slot)?))).collect()
    }

    // Whose turn it is

    /// `turn_take`
    pub(crate) fn take(
        &self,
        id: SceneId,
        who: &Actor,
        presence: Presence,
        rules: Rules,
    ) -> Result<Turn, Error> {
        self.with(id, |held| {
            let new = TurnId::random();
            self.turn(held, |turn, activity| {
                let cue = take_turn(turn, activity, who, presence, new, rules.idle, Timestamp::now())?;
                Ok(((), cue))
            })?;
            Ok(held.open.scene.turn.clone())
        })
    }

    /// `turn_release`
    pub(crate) fn release(&self, id: SceneId, who: &Actor) -> Result<Turn, Error> {
        self.with(id, |held| {
            self.turn(held, |turn, _| Ok(((), release_turn(turn, who, Timestamp::now()))))?;
            Ok(held.open.scene.turn.clone())
        })
    }

    /// `turn_status`
    pub(crate) fn turn_of(&self, id: SceneId, rules: Rules) -> Result<Turn, Error> {
        self.with(id, |held| {
            self.expire(held, rules)?;
            Ok(held.open.scene.turn.clone())
        })
    }

    fn expire(&self, held: &mut Held<'_>, rules: Rules) -> Result<(), Error> {
        self.turn(held, |turn, activity| Ok(((), expire_turn(turn, activity, rules.idle, Timestamp::now()))))
    }

    /// An AI called some tool. Never waits.
    pub(crate) fn heard_from(&self, name: &AiName, rules: Rules) {
        for (_, slot) in self.all() {
            if let Some(Seat { turn, activity, .. }) = slot.seat.lock().as_mut() {
                ai_called(turn, activity, name, rules.idle, Timestamp::now());
            }
        }
    }

    /// The connection of an AI ended, and with it its turns.
    pub(crate) fn connection_ended(&self, name: &AiName) {
        self.let_go_of_all(name, |turn| turn.connected);
    }

    /// An AI over HTTP said that it is done.
    pub(crate) fn quiet_ended(&self, name: &AiName) {
        self.let_go_of_all(name, |_| true);
    }

    fn let_go_of_all(&self, name: &AiName, which: impl Fn(&Turn) -> bool) {
        let who = Actor::Ai(name.clone());
        let is_it = |turn: &Turn| is_with(turn, name) && which(turn);
        let let_go = |slot: &Slot, open: &mut Option<Open>| {
            let Some(open) = open else { return };
            let _ = self.turn(&mut Held { open, seat: &slot.seat }, |turn, _| {
                Ok(((), is_it(turn).then(|| release_turn(turn, &who, Timestamp::now())).flatten()))
            });
        };
        let mut all = self.all();
        all.retain(|(_, slot)| slot.seat.lock().as_ref().is_some_and(|seat| is_it(&seat.turn)));
        // Those that are free first: one that is just being saved must not hold up the others.
        all.retain(|(_, slot)| match slot.open.try_lock() {
            Some(mut open) => {
                let_go(slot, &mut open);
                false
            }
            None => true,
        });
        for (_, slot) in all {
            let_go(&slot, &mut slot.open.lock());
        }
    }

    /// Forgets scenes nobody works on. Gives those whose holder has been idle for too long: call [`Scenes::end_turn`] for
    /// each of them, where it may wait. Never waits itself.
    pub(crate) fn tidy(&self, rules: Rules) -> Vec<SceneId> {
        let is_over = |slot: &Slot| {
            let mut seat = slot.seat.lock();
            let Some(Seat { turn, activity, is_ending }) = seat.as_mut() else { return false };
            let mut after = turn.clone();
            expire_turn(&mut after, activity, rules.idle, Timestamp::now());
            after != *turn && !std::mem::replace(is_ending, true)
        };
        let over = self.all().into_iter().filter(|(_, slot)| is_over(slot)).map(|(id, _)| id).collect();
        self.slots.lock().retain(|_, slot| {
            // Whoever is at work with it right now has a copy of the `Arc`. Without one, nobody has its locks either.
            let Some(slot) = Arc::get_mut(slot) else { return true };
            slot.seat.get_mut().as_ref().is_some_and(|seat| seat.turn.holder != TurnHolder::None)
                || slot.open.get_mut().as_ref().is_some_and(|open| open.used.elapsed() < KEEP)
        });
        over
    }

    /// Ends the turn of somebody who has been idle for too long.
    pub(crate) fn end_turn(&self, id: SceneId, rules: Rules) {
        let _ = self.turn_of(id, rules);
        self.not_ending(id);
    }

    /// The turn that [`Scenes::tidy`] found could not be looked after. It finds it again.
    pub(crate) fn not_ending(&self, id: SceneId) {
        let slot = self.slots.lock().get(&id).cloned();
        if let Some(slot) = slot
            && let Some(seat) = slot.seat.lock().as_mut()
        {
            seat.is_ending = false;
        }
    }

    /// Whether this one may start or resume a video of the scene.
    pub(crate) fn check_export(&self, id: SceneId, who: &Actor, rules: Rules) -> Result<Arc<Scene>, Error> {
        self.with(id, |held| {
            if let Some(Seat { turn, activity, .. }) = &*held.seat.lock() {
                check_export(turn, activity, who, rules.idle, Timestamp::now())?;
            }
            Ok(Arc::clone(&held.open.scene))
        })
    }

    // Changing

    fn begin(&self, held: &mut Held<'_>, who: &Actor, rules: Rules) -> Result<Stamp, Error> {
        self.turn(held, |turn, activity| {
            begin_edit(turn, activity, who, TurnId::random(), rules.idle, Timestamp::now())
        })
    }

    /// Changes the contents. A person gets the turn by this alone. If `change` fails, the contents stay as they were.
    pub(crate) fn edit<T>(
        &self,
        id: SceneId,
        who: &Actor,
        rules: Rules,
        change: impl FnOnce(&mut SceneEditor<'_>) -> Result<T, Error>,
    ) -> Result<(T, Arc<Scene>), Error> {
        self.with(id, |held| {
            let stamp = self.begin(held, who, rules)?;
            let open = &mut *held.open;
            let mut scene = (*open.scene).clone();
            let answer = change(&mut SceneEditor::new(&mut scene, stamp, rules.history_limit))?;
            if scene != *open.scene {
                self.store.save_scene(&scene)?;
                open.scene = Arc::new(scene);
                open.revision = self.next_revision();
                self.listener.scene_changed(&open.scene, open.revision, who);
            }
            Ok((answer, Arc::clone(&open.scene)))
        })
    }

    /// Saves a new scene.
    pub(crate) fn create(&self, scene: Scene) -> Result<Arc<Scene>, Error> {
        self.coming(|| {
            self.store.create_scene(&scene)?;
            self.met.lock().insert(scene.id);
            Ok(())
        })?;
        let (scene, _) = self.get(scene.id)?;
        Ok(scene)
    }

    /// Does something that brings scenes to recordings. Never while a recording is being deleted.
    pub(crate) fn coming<T>(&self, work: impl FnOnce() -> T) -> T {
        let _births = self.births.lock();
        work()
    }

    /// Checks the turn and moves the scene to the trash with `trash`. Nobody has it when it comes back.
    ///
    /// `trash` also does what has to be done before anybody can have the scene again.
    pub(crate) fn delete<T>(
        &self,
        id: SceneId,
        who: &Actor,
        rules: Rules,
        trash: impl FnOnce(&Scene) -> Result<T, Error>,
    ) -> Result<T, Error> {
        self.with(id, |held| {
            self.begin(held, who, rules)?;
            let scene = &held.open.scene;
            self.save_free(scene);
            match trash(scene) {
                Ok(answer) => {
                    self.slots.lock().remove(&id);
                    Ok(answer)
                }
                Err(error) => {
                    self.save_turn(scene);
                    Err(error)
                }
            }
        })
    }

    /// Moves a recording with all its scenes to the trash with `trash`, which gets the scenes. Until that is done, nobody
    /// can do anything with them, and if it fails, everybody still has what they had.
    ///
    /// `trash` also does what has to be done before anybody can have the scenes again.
    pub(crate) fn delete_recording<T>(
        &self,
        recording: RecordingId,
        trash: impl FnOnce(&[SceneId]) -> Result<T, Error>,
    ) -> Result<T, Error> {
        let _births = self.births.lock();
        let mut ids: Vec<_> = self.store.scenes(recording)?.items.iter().map(|scene| scene.id).collect();
        ids.sort_unstable();
        loop {
            let slots: Vec<_> = {
                let mut slots = self.slots.lock();
                ids.iter().map(|id| Arc::clone(slots.entry(*id).or_insert_with(Slot::empty))).collect()
            };
            // Nobody else waits for a scene while holding another, so this ends.
            let open: Vec<_> = slots.iter().map(|slot| slot.open.lock_one_more()).collect();
            if !ids.iter().zip(&slots).all(|(id, slot)| self.is_current(*id, slot)) {
                continue;
            }
            let held = || {
                let scenes = open.iter().filter_map(|open| open.as_ref()).map(|open| &open.scene);
                scenes.filter(|scene| scene.turn.holder != TurnHolder::None)
            };
            held().for_each(|scene| self.save_free(scene));
            let result = trash(&ids);
            if result.is_ok() {
                let mut slots = self.slots.lock();
                ids.iter().for_each(|id| drop(slots.remove(id)));
            } else {
                held().for_each(|scene| self.save_turn(scene));
            }
            return result;
        }
    }

    /// Lets go of all scenes of a recording that is in the trash already, and says which those were. Whoever had one has it no
    /// more: when it comes back, it is nobody's, as [`Scenes::meet`] sees to.
    pub(crate) fn forget_recording(&self, recording: RecordingId) -> Vec<SceneId> {
        let _births = self.births.lock();
        let mut gone = Vec::new();
        for (id, slot) in self.all() {
            let open = slot.open.lock();
            if open.as_ref().is_some_and(|open| open.scene.recording_id == recording)
                && self.is_current(id, &slot)
            {
                self.slots.lock().remove(&id);
                gone.push(id);
            }
        }
        gone
    }

    /// Puts a scene away as one that nobody has, so that nobody has it when it comes back. In the memory nothing changes.
    fn save_free(&self, scene: &Scene) {
        self.save_turn(&Scene { turn: Turn::free(Timestamp::now()), ..scene.clone() });
    }
}

fn is_with(turn: &Turn, name: &AiName) -> bool {
    matches!(&turn.holder, TurnHolder::Ai(holder) if holder == name)
}

/// Such as `Scene 3`, a name that no scene of this list has.
pub(crate) fn new_name(scenes: &[Arc<Scene>], lang: Language) -> String {
    let word = match lang {
        Language::Ko => "장면",
        Language::En => "Scene",
    };
    (1..)
        .map(|number| format!("{word} {number}"))
        .find(|name| scenes.iter().all(|scene| scene.name != *name))
        .unwrap_or_else(|| word.to_owned())
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::expect_used)]
mod tests {
    use std::sync::Mutex;
    use std::sync::mpsc::{self, Receiver};
    use std::thread;

    use teseract_core::{ExportSettings, WorldKind};
    use teseract_store::{DataFolder, NewRecording};

    use super::*;

    const LONG: Duration = Duration::from_secs(600);

    #[derive(Default)]
    struct Heard(Mutex<Vec<ExportCue>>);

    impl Listener for Heard {
        fn scene_changed(&self, _: &Scene, _: u64, _: &Actor) {}
        fn turn_changed(&self, _: SceneId, _: &Turn) {}
        fn cue(&self, _: SceneId, _: Timestamp, cue: ExportCue) {
            self.0.lock().unwrap().push(cue);
        }
        fn log(&self, _: &str) {}
    }

    fn rules(ai: Duration) -> Rules {
        Rules { idle: Idle { human: LONG, ai }, history_limit: 500 }
    }

    fn ai(name: &str) -> AiName {
        name.parse().unwrap()
    }

    struct Room {
        scenes: Scenes,
        heard: Arc<Heard>,
        recording: RecordingId,
        _dir: tempfile::TempDir,
    }

    impl Room {
        fn new() -> Self {
            let dir = tempfile::tempdir().unwrap();
            let store = Store::open(DataFolder::at(dir.path()).lock().unwrap().unwrap()).unwrap();
            let recording = RecordingId::random();
            let mut writer = store
                .create_recording(NewRecording {
                    id: recording,
                    name: "a".to_owned(),
                    created_at: Timestamp::now(),
                    mc_version: "26.4.1".to_owned(),
                    adapter: "x".to_owned(),
                    adapter_version: "1".to_owned(),
                    world_kind: WorldKind::Singleplayer,
                    server_address: None,
                })
                .unwrap();
            writer.recover().unwrap();
            drop(writer);
            let heard = Arc::new(Heard::default());
            Self { scenes: Scenes::open(store, Arc::clone(&heard) as _), heard, recording, _dir: dir }
        }

        /// A scene that `ai:a` has.
        fn scene(&self, presence: Presence) -> SceneId {
            let scene = self.scenes.create(Scene {
                id: SceneId::random(),
                recording_id: self.recording,
                name: "a".to_owned(),
                created_by: Actor::Human,
                start_tick: 0,
                in_point: None,
                out_point: None,
                tracks: Vec::new(),
                visible: std::collections::BTreeMap::new(),
                export_settings: ExportSettings::default(),
                turn: Turn::free(Timestamp::now()),
                history: Vec::new(),
            });
            let id = scene.unwrap().id;
            self.scenes.take(id, &Actor::Ai(ai("a")), presence, rules(LONG)).unwrap();
            id
        }

        fn holder(&self, id: SceneId) -> TurnHolder {
            self.scenes.turn_of(id, rules(LONG)).unwrap().holder
        }

        /// Keeps the lock of a scene until something is sent, as a save on a disk that hangs does.
        fn hang(&self, id: SceneId, begun: &mpsc::Sender<()>, end: &Receiver<()>) {
            let change = |_: &mut SceneEditor<'_>| {
                begun.send(()).unwrap();
                end.recv().unwrap();
                Ok(())
            };
            self.scenes.edit(id, &Actor::Ai(ai("a")), rules(LONG), change).unwrap();
        }
    }

    fn soon<T>(news: &Receiver<T>) -> T {
        news.recv_timeout(Duration::from_secs(20)).expect("something waited for the scene that hangs")
    }

    #[test]
    fn a_save_that_hangs_holds_up_only_its_scene() {
        let room = Room::new();
        let (stuck, other) = (room.scene(Presence::Connection), room.scene(Presence::Connection));
        let (begun, is_begun) = mpsc::channel();
        let (end, is_end) = mpsc::channel();
        let (done, news) = mpsc::channel();
        thread::scope(|scope| {
            let room = &room;
            scope.spawn(move || room.hang(stuck, &begun, &is_end));
            soon(&is_begun);
            let (first, second) = (done.clone(), done);
            scope.spawn(move || {
                let scenes = &room.scenes;
                scenes.heard_from(&ai("a"), rules(LONG));
                scenes.heard_from(&ai("b"), rules(LONG));
                assert!(scenes.any_held() && scenes.has_one(&ai("a")) && !scenes.has_one(&ai("b")));
                assert_eq!(scenes.taken_back(), []);
                assert_eq!(scenes.tidy(rules(LONG)), []);
                let who = Actor::Ai(ai("a"));
                scenes.edit(other, &who, rules(LONG), |scene| scene.rename("b")).unwrap();
                first.send("the rest goes on").unwrap();
            });
            let went_on = news.recv_timeout(Duration::from_secs(20));
            scope.spawn(move || {
                room.scenes.connection_ended(&ai("a"));
                second.send("the connection ended").unwrap();
            });
            // The scene whose disk works is free at once, the other one as soon as it can be.
            let until = Instant::now() + Duration::from_secs(20);
            while room.holder(other) != TurnHolder::None && Instant::now() < until {
                thread::sleep(Duration::from_millis(2));
            }
            let is_free = room.holder(other) == TurnHolder::None;
            let still_waits = news.try_recv().is_err();
            end.send(()).unwrap();
            assert_eq!((went_on, is_free, still_waits), (Ok("the rest goes on"), true, true));
            assert_eq!(soon(&news), "the connection ended");
        });
        assert_eq!(room.holder(stuck), TurnHolder::None);
    }

    #[test]
    fn an_idle_turn_is_found_once_and_ended_where_it_may_wait() {
        let room = Room::new();
        let id = room.scene(Presence::Calls);
        let now = rules(Duration::ZERO);
        assert_eq!(room.scenes.tidy(now), [id]);
        assert_eq!(room.scenes.tidy(now), [], "somebody is at it already");
        assert!(room.scenes.any_held(), "it only looks");
        room.scenes.not_ending(id);
        assert_eq!(room.scenes.tidy(now), [id], "nobody could do it");
        room.scenes.end_turn(id, now);
        assert!(!room.scenes.any_held());
        room.scenes.take(id, &Actor::Ai(ai("a")), Presence::Calls, rules(LONG)).unwrap();
        assert_eq!(room.scenes.tidy(now), [id], "the next turn is looked after too");
    }

    #[test]
    fn a_recording_goes_with_all_its_scenes_or_nothing_changes() {
        let room = Room::new();
        let (one, two) = (room.scene(Presence::Calls), room.scene(Presence::Calls));
        room.scenes.take(one, &Actor::Human, Presence::Calls, rules(LONG)).unwrap();
        room.heard.0.lock().unwrap().clear();
        let turns = || [one, two].map(|id| room.scenes.turn_of(id, rules(LONG)).unwrap());
        let before = turns();
        let fails = |_: &[SceneId]| Err::<(), _>(Error::internal("no"));
        room.scenes.delete_recording(room.recording, fails).unwrap_err();
        assert_eq!(turns(), before);
        assert_eq!(room.scenes.store.scene(two).unwrap().turn, before[1], "on the disk too");
        assert!(room.heard.0.lock().unwrap().is_empty(), "no video heard of it");

        let mut ids = [one, two];
        ids.sort_unstable();
        let deleted = room.scenes.delete_recording(room.recording, |scenes| {
            assert_eq!(scenes, ids);
            assert_eq!(room.scenes.store.scene(two).unwrap().turn.holder, TurnHolder::None);
            room.scenes.store.trash_recording(room.recording)
        });
        assert!(!room.scenes.any_held());
        assert!(matches!(room.scenes.get(one), Err(Error::NotFound { .. })));
        room.scenes.coming(|| room.scenes.store.restore(deleted.unwrap().id)).unwrap();
        assert_eq!((room.holder(one), room.holder(two)), (TurnHolder::None, TurnHolder::None));
    }

    #[test]
    fn a_scene_that_was_put_away_with_a_turn_comes_back_without() {
        let room = Room::new();
        let id = room.scene(Presence::Calls);
        // As if the disk had been too full to save that it is free.
        room.scenes.slots.lock().clear();
        assert_eq!(room.scenes.store.scene(id).unwrap().turn.holder, TurnHolder::Ai(ai("a")));
        assert_eq!(room.holder(id), TurnHolder::None);
    }
}
