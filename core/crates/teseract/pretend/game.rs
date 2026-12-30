//! A pretend Minecraft. It records a made-up world, draws pictures one can recognize, and writes down everything the core
//! asks of it. The same code is the hidden game (`main.rs`) and the user's game in the tests.
#![allow(dead_code, clippy::unwrap_used, clippy::expect_used, clippy::panic)]

use std::collections::VecDeque;
use std::path::Path;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Condvar, Mutex};
use std::thread;
use std::time::{Duration, Instant};

use serde_json::{Value, json};
use teseract_core::*;
use teseract_link::*;

/// The player who records, and a pig that walks east, one block each second, starting at tick 40.
pub const PLAYER: Uuid = Uuid::from_u128(0x0001_1111_0000_4000_8000_0000_0000_0001);
pub const PIG: Uuid = Uuid::from_u128(0x0002_2222_0000_4000_8000_0000_0000_0002);

/// What the world looks like at a tick.
pub fn tick_summary(tick: u64) -> TickSummary {
    let mut entities = vec![EntitySnapshot {
        uuid: PLAYER,
        kind: EntityKind::Player,
        entity_type: "minecraft:player".to_owned(),
        name: "Alex".to_owned(),
        pos: [0.0, 64.0, 0.0],
        yaw: 0.0,
        pitch: 0.0,
        head_yaw: 0.0,
        height: 1.8,
        eye_height: 1.62,
    }];
    if tick >= 40 {
        entities.push(EntitySnapshot {
            uuid: PIG,
            kind: EntityKind::Mob,
            entity_type: "minecraft:pig".to_owned(),
            name: "Pig".to_owned(),
            pos: [(tick - 40) as f64 / 20.0, 64.0, 10.0],
            yaw: -90.0,
            pitch: 0.0,
            head_yaw: -90.0,
            height: 0.9,
            eye_height: 0.75,
        });
    }
    TickSummary {
        tick,
        recorder: Recorder { uuid: PLAYER, eye_pos: [0.0, 65.62, 0.0], yaw: 0.0, pitch: 0.0 },
        world: WorldSummary {
            dimension: "minecraft:overworld".to_owned(),
            time_of_day: (6000 + tick % 18_000) as u32,
            weather: Weather::Clear,
        },
        entities,
    }
}

/// The world has leaves from x = 4 to 5 and a wall from 5 to 6, and no land from 100 on.
fn sight(line: &SightLine) -> Sight {
    let block = |block: &str, kind, x: i32, distance| InTheWay {
        block: format!("minecraft:{block}"),
        kind,
        pos: [x, line.from[1].floor() as i32, line.from[2].floor() as i32],
        distance,
    };
    let x = line.from[0];
    let inside = (5.0..6.0).contains(&x).then(|| block("stone", Obstacle::Solid, 5, 0.0));
    let Some(to) = line.to else { return Sight { inside, ..Sight::default() } };
    let crosses = |at: f64| x < at && to[0] > at + 1.0;
    let wall = crosses(5.0).then(|| block("stone", Obstacle::Solid, 5, 5.0 - x));
    let leaves = crosses(4.0).then(|| block("oak_leaves", Obstacle::Leaves, 4, 4.0 - x));
    let no_land_at = (to[0] >= 100.0).then_some([100, 64, 0]);
    Sight { inside, obstacle: leaves.or_else(|| wall.clone()), first_solid: wall, no_land_at }
}

pub fn hello(role: ClientRole, client_id: ClientId) -> Hello {
    Hello {
        protocol_min: 1,
        protocol_max: 1,
        mc_version: "26.4.1".to_owned(),
        adapter: "fabric-26.4".to_owned(),
        adapter_version: "0.1.0".to_owned(),
        core_version: "0.1.0".to_owned(),
        role,
        client_id,
    }
}

/// How the game behaves.
#[derive(Debug, Clone, Default)]
pub struct Manners {
    /// Milliseconds for each picture of a video.
    pub frame_ms: u64,
    /// Milliseconds before each preview picture.
    pub preview_ms: u64,
    /// Milliseconds before each restart point.
    pub point_ms: u64,
    /// So many orders of restart points fail at first, and all for this recording.
    pub no_points: u64,
    pub no_points_of: Option<RecordingId>,
    /// It draws with OpenGL, and breaks before this frame of a video if it does.
    pub opengl: bool,
    pub opengl_breaks_at: Option<u64>,
    /// Its memory is too small for any picture.
    pub no_memory: bool,
    /// It cannot show these parts of a scene.
    pub without: Vec<String>,
    /// Milliseconds for each second of a recording that is brought in.
    pub import_ms: u64,
    /// It cannot bring in anything, or breaks in the middle of it.
    pub import_fails: bool,
    pub import_breaks: bool,
    /// It gives up on each preview picture, and the recording has its land from this tick on.
    pub incomplete: bool,
    pub land_from: Option<u64>,
    /// It hears nothing that asks it to stop.
    pub deaf: bool,
}

/// One connected game. It works until the link ends.
pub struct PretendGame {
    pub id: ClientId,
    role: ClientRole,
    link: Arc<Link<ToCore>>,
    manners: Manners,
    /// Every message of the core that is not news for the editor's lists.
    pub heard: Mutex<Vec<ToGame>>,
    changed: Condvar,
    closed: AtomicBool,
    recording: Mutex<Option<Tape>>,
    /// The generation of the last video that was ordered.
    last_order: AtomicU64,
    /// How many orders of restart points there were.
    points: AtomicU64,
    import: Mutex<Option<Import>>,
}

/// A recording that is being brought in: the order, and what came of the other one.
struct Import {
    order: u64,
    id: RecordingId,
    bytes: Vec<u8>,
}

/// A recording in progress.
struct Tape {
    id: RecordingId,
    outbox: Outbox,
    /// Ticks so far.
    ticks: u64,
    paused: bool,
}

impl PretendGame {
    /// Connects and begins to listen on a thread of its own.
    pub fn connect(
        data: &Path,
        role: ClientRole,
        id: ClientId,
        manners: Manners,
    ) -> Result<Arc<Self>, LinkError> {
        Self::connect_as(data, &hello(role, id), manners)
    }

    pub fn connect_as(data: &Path, hello: &Hello, manners: Manners) -> Result<Arc<Self>, LinkError> {
        let (from, _) = GameLink::connect(&LinkPlace::new(data), hello, Duration::from_secs(10))?;
        let game = Arc::new(Self {
            id: hello.client_id,
            role: hello.role,
            link: Arc::clone(from.link()),
            manners,
            heard: Mutex::default(),
            changed: Condvar::new(),
            closed: AtomicBool::new(false),
            recording: Mutex::default(),
            last_order: AtomicU64::new(0),
            points: AtomicU64::new(0),
            import: Mutex::default(),
        });
        let listener = Arc::clone(&game);
        thread::spawn(move || {
            let mut video = None;
            while let Ok((message, body)) = from.receive() {
                listener.hear(message, body, &mut video);
            }
            listener.closed.store(true, Ordering::SeqCst);
            listener.changed.notify_all();
        });
        Ok(game)
    }

    pub fn is_closed(&self) -> bool {
        self.closed.load(Ordering::SeqCst)
    }

    pub fn wait_until_closed(&self) {
        let mut heard = self.heard.lock().unwrap();
        while !self.is_closed() {
            heard = self.changed.wait_timeout(heard, Duration::from_millis(100)).unwrap().0;
        }
    }

    pub fn send(&self, message: &ToCore, body: Vec<u8>) {
        let _ = self.link.send(message, body);
    }

    pub fn close(&self) {
        self.link.close();
    }

    pub fn leave(&self) {
        self.send(&ToCore::Goodbye { reason: GoodbyeReason::Closing }, Vec::new());
        self.link.finish(Duration::from_secs(5));
    }

    pub fn state(&self, place: Place, recording: Option<RecordingId>, scene: Option<SceneId>) {
        self.say_state(place, recording, scene, None);
    }

    /// The same from a game in this language.
    pub fn state_in(
        &self,
        place: Place,
        recording: Option<RecordingId>,
        scene: Option<SceneId>,
        language: &str,
    ) {
        self.say_state(place, recording, scene, Some(language.to_owned()));
    }

    fn say_state(
        &self,
        place: Place,
        open_recording: Option<RecordingId>,
        open_scene: Option<SceneId>,
        language: Option<String>,
    ) {
        let state = ToCore::GameState { place, open_recording, open_scene, used_ms_ago: 0, language };
        self.send(&state, Vec::new());
    }

    /// The ticks of a recording to which the editor can jump.
    pub fn starts(&self, recording: &str) -> Vec<u64> {
        let recording_id = recording.parse().unwrap();
        let pending = self.link.request(|id| ToCore::ReplayOpen { id, recording_id }, Vec::new()).unwrap();
        let Ok((Outcome::Result(info), _)) = pending.wait(Duration::from_secs(60)) else {
            panic!("the recording cannot be opened")
        };
        serde_json::from_value(info["start_ticks"].clone()).unwrap()
    }

    /// Sends the state before a tick of the recording in progress, which may be some time ago.
    pub fn point(&self, tick: u64) {
        let body = format!("live {tick}").into_bytes();
        if let Some(tape) = &mut *self.recording.lock().unwrap() {
            tape.push(RecordingEvent::RestartPoint { tick, more: false }, body);
        }
        self.send_steps();
    }

    /// Gives the core the state before a tick, as a game does that comes by there while it plays the recording.
    pub fn keep_point(&self, recording: &str, tick: u64) -> Result<Value, Value> {
        let recording_id = recording.parse().unwrap();
        let mut order = 0;
        let make = |id| {
            order = id;
            ToCore::KeepRestartPoint { id, recording_id, tick }
        };
        let pending = self.link.request(make, Vec::new()).unwrap();
        for (more, piece) in [(true, "kept "), (false, "point")] {
            self.send(&ToCore::RestartPoint { order, tick, more }, piece.into());
        }
        match pending.wait(Duration::from_secs(60)).expect("an answer").0 {
            Outcome::Result(value) => Ok(value),
            Outcome::Error(error) => Err(error),
        }
    }

    /// Asks for a tool as the editor does, without waiting for the answer.
    pub fn begin(&self, tool: &str, args: Value) -> Pending {
        let make = |id| ToCore::ToolCall { id, tool: tool.to_owned(), args };
        self.link.request(make, Vec::new()).expect("the link is open")
    }

    /// Uses a tool as the editor does.
    pub fn tool(&self, tool: &str, args: Value) -> Result<Value, Value> {
        match self.begin(tool, args).wait(Duration::from_secs(60)).expect("an answer").0 {
            Outcome::Result(value) => Ok(value),
            Outcome::Error(error) => Err(error),
        }
    }

    pub fn wait_for<T>(&self, what: &str, find: impl Fn(&ToGame) -> Option<T>) -> T {
        let until = Instant::now() + Duration::from_secs(30);
        let mut heard = self.heard.lock().unwrap();
        loop {
            if let Some(found) = heard.iter().rev().find_map(&find) {
                return found;
            }
            assert!(Instant::now() < until, "waited too long for {what}");
            heard = self.changed.wait_timeout(heard, Duration::from_millis(100)).unwrap().0;
        }
    }

    fn reply(&self, id: u64, outcome: Outcome<GameFault>) {
        self.send(&ToCore::Reply { id, outcome }, Vec::new());
    }

    fn hear(self: &Arc<Self>, message: ToGame, body: Vec<u8>, video: &mut Option<Video>) {
        let done = Outcome::Result(Value::Null);
        match &message {
            ToGame::RecordingControl { id, action, by, name, label, color } => {
                let answer = self.control(*action, by, name.clone(), label.clone(), color.clone());
                self.reply(*id, answer.map_or_else(Outcome::Error, Outcome::Result));
            }
            ToGame::RecordingAck { next, resend, .. } => {
                if let Some(tape) = &mut *self.recording.lock().unwrap() {
                    tape.outbox.acked(*next, *resend);
                }
                self.send_steps();
            }
            ToGame::OpenRecording { id, recording_id, .. } => {
                self.state(Place::Replay, Some(*recording_id), None);
                self.reply(*id, done);
            }
            ToGame::CloseRecording { id, .. } => {
                self.state(Place::Menu, None, None);
                self.reply(*id, done);
            }
            ToGame::PreviewRequest { id, width, height, look, falls, .. } => {
                self.busy(WorkerState::Busy);
                if self.manners.no_memory {
                    let fault = GameFault { error: ErrorCode::NotEnoughMemory, detail: None };
                    self.reply(*id, Outcome::Error(fault));
                    self.busy(WorkerState::Ready);
                    return;
                }
                let head = LookHead { look: look.clone(), falls: *falls };
                for (index, camera) in decode_cameras(&body, &[], &[], &head).unwrap().iter().enumerate() {
                    thread::sleep(Duration::from_millis(self.manners.preview_ms));
                    let png = view(camera, *width, *height);
                    let (index, incomplete) = (index as u32, self.manners.incomplete);
                    let land_from = self.manners.land_from.filter(|tick| camera.world_tick < *tick as f64);
                    self.send(&ToCore::PreviewPicture { order: *id, index, incomplete, land_from }, png);
                }
                let without = self.manners.without.clone();
                self.reply(*id, Outcome::Result(serde_json::to_value(PreviewDone { without }).unwrap()));
                self.busy(WorkerState::Ready);
            }
            ToGame::SightRequest { id, lines, .. } => {
                self.busy(WorkerState::Busy);
                let seen = lines.iter().map(sight).collect();
                self.reply(*id, Outcome::Result(serde_json::to_value(SightDone { seen }).unwrap()));
                self.busy(WorkerState::Ready);
            }
            ToGame::MakeRestartPoints { id, recording_id, ticks } => {
                if self.points.fetch_add(1, Ordering::SeqCst) < self.manners.no_points
                    || self.manners.no_points_of == Some(*recording_id)
                {
                    self.reply(
                        *id,
                        Outcome::Error(GameFault {
                            error: ErrorCode::Internal,
                            detail: Some("no points today".to_owned()),
                        }),
                    );
                    return;
                }
                self.busy(WorkerState::Busy);
                for tick in ticks {
                    thread::sleep(Duration::from_millis(self.manners.point_ms));
                    let point = ToCore::RestartPoint { order: *id, tick: *tick, more: false };
                    self.send(&point, format!("state {tick}").into_bytes());
                }
                self.reply(*id, done);
                self.busy(WorkerState::Ready);
            }
            ToGame::ImportBegin { id, recording_id, .. } => {
                self.busy(WorkerState::Busy);
                *self.import.lock().unwrap() =
                    Some(Import { order: *id, id: *recording_id, bytes: Vec::new() });
                let read = ToCore::ImportRead { stream: 900, recording_id: *recording_id, credit: 4 << 20 };
                self.send(&read, Vec::new());
            }
            ToGame::StreamData { stream: 900, .. } => {
                self.send(&ToCore::StreamCredit { stream: 900, bytes: body.len() as u64 }, Vec::new());
                self.import.lock().unwrap().as_mut().unwrap().bytes.extend(body);
            }
            ToGame::StreamEnd { stream: 900, .. } => {
                let (game, import) = (Arc::clone(self), self.import.lock().unwrap().take().unwrap());
                // A real game hears that it is called off while it works.
                thread::spawn(move || game.bring_in(&import));
            }
            ToGame::ExportBegin { id, .. } if self.manners.no_memory => {
                let detail = Some("no_memory".to_owned());
                self.reply(*id, Outcome::Error(GameFault { error: ErrorCode::ExportFailed, detail }));
            }
            ToGame::ExportBegin { id, order, .. } => {
                self.busy(WorkerState::Busy);
                let ring = RingWriter::open(order.ring.clone()).unwrap();
                // Real games draw what the core says. This one only makes sure that it can.
                let watch = ToCore::CameraWatch {
                    watch: 77,
                    range: 1,
                    of: CameraSource::JobId(order.job_id),
                    start: order.start,
                    fps: order.settings.fps,
                    count: order.frames_total as u32,
                    only: None,
                    draft: None,
                };
                self.send(&watch, Vec::new());
                self.reply(*id, done);
                let next = order.first_frame;
                self.last_order.store(order.ring.generation, Ordering::SeqCst);
                *video = Some(Video { order: order.clone(), ring, next, cameras: 0 });
            }
            ToGame::CameraFrames { watch: 77, count, .. } => {
                if let Some(video) = video {
                    video.cameras += u64::from(*count);
                }
            }
            ToGame::ExportSlotFree { generation, slot, .. } => {
                if let Some(video) = video {
                    video.ring.freed(*generation, *slot);
                }
            }
            ToGame::ExportCancel { .. } | ToGame::WorkerStop {} if self.manners.deaf => {}
            ToGame::ExportCancel { job_id } => {
                let next_frame = video.take().map_or(0, |video| video.next);
                let generation = self.last_order.load(Ordering::SeqCst);
                self.export_state(*job_id, generation, ExportGameState::Cancelled, next_frame);
                self.busy(WorkerState::Ready);
            }
            ToGame::WorkerStop {} => {
                self.busy(WorkerState::Stopping);
                self.leave();
            }
            _ => {}
        }
        self.heard.lock().unwrap().push(message);
        self.changed.notify_all();
        if let Some(at_work) = video
            && at_work.cameras >= at_work.order.frames_total
            && at_work.draw(self)
        {
            let (job, generation, next) = (at_work.order.job_id, at_work.order.ring.generation, at_work.next);
            *video = None;
            self.export_state(job, generation, ExportGameState::Done, next);
            self.busy(WorkerState::Ready);
        }
    }

    /// Every packet and every tick of the other recording comes back in the new one, as they came.
    fn bring_in(&self, import: &Import) {
        let (mut seq, mut from_tick, mut tick) = (0, 0, 0);
        let mut packets = Vec::new();
        let mut step = |event: RecordingEvent, body: Vec<u8>| {
            self.send(&ToCore::Recording { recording_id: import.id, seq, event }, body);
            seq += 1;
        };
        let by = Actor::Human;
        step(
            RecordingEvent::Started {
                name: None,
                world_kind: WorldKind::Singleplayer,
                server_address: None,
                at: Timestamp::now(),
                by: by.clone(),
            },
            Vec::new(),
        );
        let is_called_off = || self.heard.lock().unwrap().contains(&ToGame::Cancel { request: import.order });
        let mut left = import.bytes.as_slice();
        let mut without = Vec::new();
        while let Some((&kind, rest)) = left.split_first() {
            let (length, rest) = rest.split_at(4);
            let (bytes, rest) = rest.split_at(u32::from_le_bytes(length.try_into().unwrap()) as usize);
            left = rest;
            match kind {
                2 => step(RecordingEvent::StartState { tick, more: false }, packets.split_off(0)),
                6 => tick += 1,
                7 => without.push(NotBrought { what: LeftBehind::End, count: tick }),
                _ => packets.extend_from_slice(bytes),
            }
            if tick == from_tick + 20 || (left.is_empty() && tick > from_tick) {
                let to_tick = tick - 1;
                step(RecordingEvent::Packets { from_tick, to_tick, more: false }, packets.split_off(0));
                step(RecordingEvent::OwnActions { from_tick, to_tick, more: false }, Vec::new());
                let rows: Vec<_> =
                    (from_tick..tick).map(|tick| SummaryRow::Tick(tick_summary(tick))).collect();
                step(RecordingEvent::Summary { from_tick, to_tick }, encode_summary(&rows).unwrap());
                // It comes later than the bodies that begin with its tick.
                if tick == 40 {
                    step(RecordingEvent::RestartPoint { tick: 20, more: false }, vec![5; 5000]);
                }
                from_tick = tick;
                thread::sleep(Duration::from_millis(self.manners.import_ms));
                if self.manners.import_breaks {
                    std::process::exit(9);
                }
            }
            if self.manners.import_fails || is_called_off() {
                // Some steps are always on their way already.
                for _ in 0..3 {
                    step(
                        RecordingEvent::OwnActions { from_tick, to_tick: from_tick, more: false },
                        Vec::new(),
                    );
                    thread::sleep(Duration::from_millis(30));
                }
                let fault = GameFault { error: ErrorCode::Internal, detail: Some("not today".to_owned()) };
                self.reply(import.order, Outcome::Error(fault));
                return self.busy(WorkerState::Ready);
            }
        }
        step(RecordingEvent::Stopped { tick, by, complete: true }, Vec::new());
        let answer = serde_json::to_value(Imported { without }).unwrap();
        self.reply(import.order, Outcome::Result(answer));
        self.busy(WorkerState::Ready);
    }

    fn busy(&self, state: WorkerState) {
        if self.role == ClientRole::Worker {
            let graphics = if self.manners.opengl { Graphics::Opengl } else { Graphics::Vulkan };
            self.send(&ToCore::WorkerState { state, graphics: Some(graphics) }, Vec::new());
        }
    }

    fn export_state(&self, job_id: JobId, generation: u64, state: ExportGameState, next_frame: u64) {
        let is_over = matches!(state, ExportGameState::Done | ExportGameState::Cancelled);
        let without = if is_over { self.manners.without.clone() } else { Vec::new() };
        let message = ToCore::ExportState { job_id, generation, state, next_frame, error: None, without };
        self.send(&message, Vec::new());
    }

    // Recording

    /// Does what a key press or a tool wants.
    pub fn control(
        &self,
        action: RecordAction,
        by: &Actor,
        name: Option<String>,
        label: Option<String>,
        color: Option<Color>,
    ) -> Result<Value, GameFault> {
        let fault = |error| GameFault { error, detail: None };
        let by = by.clone();
        let mut tape = self.recording.lock().unwrap();
        if action == RecordAction::Start {
            if tape.is_some() {
                return Err(fault(ErrorCode::RecordingActive));
            }
            let id = RecordingId::random();
            let mut new = Tape { id, outbox: Outbox::new(id, 1 << 28), ticks: 0, paused: false };
            let started = RecordingEvent::Started {
                name,
                world_kind: WorldKind::Singleplayer,
                server_address: None,
                at: Timestamp::now(),
                by,
            };
            new.push(started, Vec::new());
            new.push(RecordingEvent::StartState { tick: 0, more: false }, b"the whole world".to_vec());
            *tape = Some(new);
            drop(tape);
            self.send_steps();
            return Ok(json!({ "recording_id": id, "tick": 0 }));
        }
        let open = tape.as_mut().ok_or(fault(ErrorCode::NotRecording))?;
        let (id, tick) = (open.id, open.ticks);
        let mut answer = json!({ "recording_id": id, "tick": tick });
        match action {
            RecordAction::Start => {}
            RecordAction::Pause => {
                open.paused = true;
                open.push(RecordingEvent::Paused { tick, by }, Vec::new());
            }
            RecordAction::Resume => {
                open.paused = false;
                open.push(RecordingEvent::Resumed { tick, by }, Vec::new());
                open.push(RecordingEvent::StartState { tick, more: false }, b"the world again".to_vec());
            }
            RecordAction::Stop => {
                open.push(RecordingEvent::Stopped { tick, by, complete: true }, Vec::new());
            }
            RecordAction::Cancel => open.push(RecordingEvent::Cancelled { tick, by }, Vec::new()),
            RecordAction::Marker => {
                let marker = Marker { id: MarkerId::random(), tick, label, color: color.unwrap_or_default() };
                answer["marker_id"] = json!(marker.id);
                open.push(RecordingEvent::Marker { marker, by }, Vec::new());
            }
        }
        let is_over = matches!(action, RecordAction::Stop | RecordAction::Cancel);
        drop(tape);
        self.send_steps();
        if is_over {
            // A real game keeps its list until the core has everything. Everything was sent, and this link does not break.
            *self.recording.lock().unwrap() = None;
        }
        Ok(answer)
    }

    /// Lets time pass in the world, one second of ticks in each step.
    pub fn play_seconds(&self, seconds: u64) {
        self.play(seconds, 0);
    }

    /// The same with so many more bytes in every second, which cannot be packed.
    pub fn play(&self, seconds: u64, noise: usize) {
        {
            let mut tape = self.recording.lock().unwrap();
            let tape = tape.as_mut().expect("something is being recorded");
            for _ in 0..seconds {
                let (from_tick, to_tick) = (tape.ticks, tape.ticks + 19);
                let mut data = format!("packets {from_tick} to {to_tick}").into_bytes();
                let mut dice = from_tick + 1;
                data.extend((0..noise).map(|_| {
                    dice ^= dice << 13;
                    dice ^= dice >> 7;
                    dice ^= dice << 17;
                    dice as u8
                }));
                tape.push(RecordingEvent::Packets { from_tick, to_tick, more: false }, data);
                let data = format!("actions {from_tick} to {to_tick}").into_bytes();
                tape.push(RecordingEvent::OwnActions { from_tick, to_tick, more: false }, data);
                let mut rows: Vec<_> =
                    (from_tick..=to_tick).map(|tick| SummaryRow::Tick(tick_summary(tick))).collect();
                rows.push(SummaryRow::Block(BlockChange {
                    tick: from_tick,
                    pos: [1, 64, 1],
                    block: "minecraft:stone".to_owned(),
                }));
                tape.push(RecordingEvent::Summary { from_tick, to_tick }, encode_summary(&rows).unwrap());
                tape.ticks += 20;
            }
        }
        self.send_steps();
    }

    /// One more second, if something is being recorded.
    pub fn play_if_recording(&self) {
        let goes_on = self.recording.lock().unwrap().as_ref().is_some_and(|tape| !tape.paused);
        if goes_on {
            self.play_seconds(1);
        }
    }

    /// Takes the recording out of a game whose link broke, for the same game connected again.
    pub fn take_over(&self, before: &Self) {
        let tape = before.recording.lock().unwrap().take();
        let id = tape.as_ref().map(|tape| tape.id).expect("something was being recorded");
        self.send(&ToCore::RecordingContinue { recording_id: id }, Vec::new());
        let next = self.wait_for("where to go on", |message| match message {
            ToGame::RecordingAck { recording_id, next, .. } if *recording_id == id => Some(*next),
            _ => None,
        });
        let mut tape = tape.unwrap();
        tape.outbox.reconnected(next);
        *self.recording.lock().unwrap() = Some(tape);
        self.send_steps();
    }

    fn send_steps(&self) {
        let mut ready = VecDeque::new();
        // Sent while the lock is held, so that two threads cannot mix up the order.
        let mut tape = self.recording.lock().unwrap();
        if let Some(tape) = &mut *tape {
            while let Some(step) = tape.outbox.next_unsent() {
                ready.push_back(step);
            }
        }
        for (step, body) in ready {
            self.send(&step, body);
        }
    }
}

impl Tape {
    fn push(&mut self, event: RecordingEvent, body: Vec<u8>) {
        self.outbox.push(event, body, self.ticks).unwrap();
    }
}

struct Video {
    order: ExportOrder,
    ring: RingWriter,
    next: u64,
    /// How many cameras of the job came.
    cameras: u64,
}

impl Video {
    /// Fills free places with pictures. True when all are drawn.
    fn draw(&mut self, game: &PretendGame) -> bool {
        let order = &self.order;
        let (width, height) = (order.ring.width as usize, order.ring.height as usize);
        while self.next < order.frames_total {
            if game.manners.opengl && game.manners.opengl_breaks_at.is_some_and(|at| self.next >= at) {
                // What was said before still arrives.
                game.link.wait_below(1, Duration::from_secs(1));
                std::process::exit(26);
            }
            let picture = stripes(self.next, width, height);
            let Some(slot) = self.ring.write(self.next, &picture).unwrap() else { return false };
            thread::sleep(Duration::from_millis(game.manners.frame_ms));
            let sound = order.sound.map_or(0, |shape| shape.bytes(self.next, order.settings.fps));
            let frame = ToCore::ExportFrame {
                job_id: order.job_id,
                generation: order.ring.generation,
                slot,
                frame: self.next,
                bottom_up: false,
                incomplete: false,
                land_from: None,
            };
            game.send(&frame, vec![0; sound as usize]);
            self.next += 1;
        }
        true
    }
}

/// A picture that says which frame it is: black and white stripes for the bits of its number.
fn stripes(frame: u64, width: usize, height: usize) -> Vec<u8> {
    let row: Vec<u8> = (0..width)
        .flat_map(|x| [if frame >> (15 - x * 16 / width) & 1 == 1 { 235 } else { 20 }; 4])
        .collect();
    row.repeat(height)
}

/// What the camera sees in a very simple world: blue sky, green ground, and a pink pig where it walks.
pub fn view(camera: &CameraState, width: u32, height: u32) -> Vec<u8> {
    let pig = tick_summary(camera.world_tick as u64).entities.into_iter().find(|one| one.uuid == PIG);
    let scale = f64::from(height) / 2.0 / (camera.fov.to_radians() / 2.0).tan();
    let (sin_yaw, cos_yaw) = camera.yaw.to_radians().sin_cos();
    let (sin_pitch, cos_pitch) = camera.pitch.to_radians().sin_cos();
    // Where the pig is in the picture, and how large.
    let spot = pig.and_then(|pig| {
        let [x, y, z] = [0, 1, 2].map(|axis| pig.pos[axis] - camera.pos[axis]);
        let y = y + 0.45;
        let level = -sin_yaw * x + cos_yaw * z;
        let (ahead, up) = (level * cos_pitch - y * sin_pitch, level * sin_pitch + y * cos_pitch);
        let right = -cos_yaw * x - sin_yaw * z;
        let place = |across: f64, middle: u32| f64::from(middle) / 2.0 + across / ahead * scale;
        (ahead > 0.1).then(|| (place(right, width), place(-up, height), 0.6 / ahead * scale))
    });
    let horizon = f64::from(height) / 2.0 - camera.pitch.to_radians().tan() * scale;
    let mut rows = Vec::with_capacity((width as usize * 3 + 1) * height as usize);
    for y in 0..height {
        rows.push(0);
        for x in 0..width {
            let (x, y) = (f64::from(x), f64::from(y));
            let on_pig =
                spot.is_some_and(|(px, py, size)| (x - px).abs() < size && (y - py).abs() < size * 0.75);
            rows.extend_from_slice(match (on_pig, y < horizon) {
                (true, _) => &[240, 150, 160],
                (false, true) => &[120, 170, 250],
                (false, false) => &[90, 160, 70],
            });
        }
    }
    png(width, height, &rows)
}

/// A PNG file without compression.
fn png(width: u32, height: u32, rows: &[u8]) -> Vec<u8> {
    let mut file = b"\x89PNG\r\n\x1a\n".to_vec();
    let mut chunk = |kind: &[u8; 4], content: &[u8]| {
        let named = [kind, content].concat();
        file.extend_from_slice(&(content.len() as u32).to_be_bytes());
        file.extend_from_slice(&named);
        file.extend_from_slice(&crc32fast::hash(&named).to_be_bytes());
    };
    let mut head = [width.to_be_bytes(), height.to_be_bytes()].concat();
    head.extend_from_slice(&[8, 2, 0, 0, 0]);
    chunk(b"IHDR", &head);
    let mut data = vec![0x78, 0x01];
    let blocks = rows.chunks(65_535);
    let count = blocks.len();
    for (at, block) in blocks.enumerate() {
        data.push(u8::from(at + 1 == count));
        data.extend_from_slice(&(block.len() as u16).to_le_bytes());
        data.extend_from_slice(&(!(block.len() as u16)).to_le_bytes());
        data.extend_from_slice(block);
    }
    let (a, b) = rows.iter().fold((1u32, 0u32), |(a, b), byte| {
        let a = (a + u32::from(*byte)) % 65_521;
        (a, (b + a) % 65_521)
    });
    data.extend_from_slice(&(b << 16 | a).to_be_bytes());
    chunk(b"IDAT", &data);
    chunk(b"IEND", &[]);
    file
}
