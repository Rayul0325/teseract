//! The shared examples in `examples-shared`: both sides read the same files, so neither can drift away.
//!
//! After a wanted change: `TESERACT_WRITE_EXAMPLES=1 cargo test -p teseract-link --test examples`, then look at
//! the difference. A change to an existing example is a change that older mods will not understand.
#![allow(clippy::unwrap_used, clippy::panic)]

mod common;

use std::collections::{BTreeMap, BTreeSet};
use std::fmt::Debug;
use std::fs;
use std::path::{Path, PathBuf};

use serde::{Serialize, de::DeserializeOwned};
use serde_json::{Value, json};
use teseract_core::*;
use teseract_link::*;

fn folder() -> PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR")).join("examples-shared")
}

/// Compares with the file, or writes it when asked to.
fn same_as_file(name: &str, bytes: &[u8]) {
    let path = folder().join(name);
    if std::env::var_os("TESERACT_WRITE_EXAMPLES").is_some() {
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        fs::write(&path, bytes).unwrap();
    }
    let file = fs::read(&path).unwrap_or_else(|error| panic!("{name}: {error}"));
    assert!(file == bytes, "{name} is not what this version writes");
}

fn pretty(value: &Value) -> Vec<u8> {
    let mut text = serde_json::to_vec_pretty(value).unwrap();
    text.push(b'\n');
    text
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|byte| format!("{byte:02x}")).collect()
}

/// One message: this version writes exactly the file and reads it back.
fn example<T: Serialize + DeserializeOwned + PartialEq + Debug>(name: &str, message: &T, body: &[u8]) {
    let head = serde_json::to_value(message).unwrap();
    let mut file = json!({ "head": head });
    if !body.is_empty() {
        file["body"] = Value::String(hex(body));
    }
    same_as_file(&format!("{name}.json"), &pretty(&file));
    assert_eq!(serde_json::from_value::<T>(head).unwrap(), *message, "{name}");
}

fn id(number: u8) -> Uuid {
    format!("00000000-0000-4000-8000-0000000000{number:02x}").parse().unwrap()
}

fn at() -> Timestamp {
    "2026-12-24T01:02:03.004Z".parse().unwrap()
}

fn ai() -> Actor {
    "ai:claude-code".parse().unwrap()
}

fn hello(role: ClientRole, client: u8) -> Hello {
    Hello { role, client_id: ClientId(id(client)), ..common::hello(role) }
}

fn cameras() -> Vec<CameraState> {
    let warning = CameraWarning { track_id: TrackId(id(0x50)), kind: CameraWarningKind::TargetGone };
    let camera = |t: f64| CameraState {
        pos: [0.5 + t, 64.25, -12.125],
        yaw: -179.5,
        pitch: 10.0 * t,
        roll: 0.1,
        fov: 70.0,
        world_tick: 40.0 + t / 3.0,
        time_of_day: 6000.0,
        look: Look::default(),
        warnings: Vec::new(),
        eyes: None,
        aside: false,
    };
    let (recorder, zombie) = (Some(id(0x60)), Some(id(0x61)));
    vec![
        CameraState { eyes: recorder, ..camera(0.0) },
        CameraState { warnings: vec![warning], eyes: recorder, ..camera(1.0) },
        CameraState { warnings: vec![warning], ..camera(2.0) },
        CameraState { eyes: zombie, ..camera(3.0) },
    ]
}

fn summary() -> Vec<SummaryRow> {
    let zombie = EntitySnapshot {
        uuid: id(0x61),
        kind: EntityKind::Mob,
        entity_type: "minecraft:zombie".to_owned(),
        name: "Zombie".to_owned(),
        pos: [1.5, 64.0, -3.25],
        yaw: 90.0,
        pitch: 0.1,
        head_yaw: 95.5,
        height: 1.95,
        eye_height: 1.74,
    };
    let friend = EntitySnapshot {
        uuid: id(0x62),
        kind: EntityKind::Player,
        entity_type: "minecraft:player".to_owned(),
        name: "친구😀".to_owned(),
        ..zombie.clone()
    };
    let tick = |tick, weather, entities| {
        SummaryRow::Tick(TickSummary {
            tick,
            recorder: Recorder { uuid: id(0x60), eye_pos: [0.0, 65.62, 0.0], yaw: -45.0, pitch: 12.5 },
            world: WorldSummary { dimension: "minecraft:overworld".to_owned(), time_of_day: 23_999, weather },
            entities,
        })
    };
    vec![
        tick(40, Weather::Clear, vec![zombie, friend]),
        SummaryRow::Block(BlockChange { tick: 40, pos: [-1, 63, 300], block: "minecraft:air".to_owned() }),
        tick(41, Weather::Thunder, Vec::new()),
    ]
}

fn recording_info() -> RecordingInfo {
    RecordingInfo {
        id: RecordingId(id(1)),
        format_version: RECORDING_FORMAT_VERSION,
        name: "첫 녹화".to_owned(),
        created_at: at(),
        duration_ticks: 1200,
        mc_version: "26.4.1".to_owned(),
        adapter: "fabric-26.4".to_owned(),
        adapter_version: "0.1.0".to_owned(),
        world_kind: WorldKind::Multiplayer,
        server_address: Some("localhost:25565".to_owned()),
        state: RecordingState::Finished,
        markers: vec![marker()],
        imported_from: None,
    }
}

fn marker() -> Marker {
    Marker {
        id: MarkerId(id(0x40)),
        tick: 40,
        label: Some("점프".to_owned()),
        color: "#ff8800".parse().unwrap(),
    }
}

fn ring_info() -> RingInfo {
    RingInfo {
        path: "/data/link/example.frames".into(),
        generation: 1_234_567_890_123_456,
        width: 4,
        height: 2,
        slots: 2,
        first_slot: 4096,
        slot_step: 4096,
        pixels_at: 64,
        file_size: 12_288,
    }
}

const JOB: u8 = 0x20;
const SCENE: u8 = 0x10;

fn to_core() -> Vec<(&'static str, ToCore, Vec<u8>)> {
    let leaves = InTheWay {
        block: "minecraft:oak_leaves".to_owned(),
        kind: Obstacle::Leaves,
        pos: [4, 64, 3],
        distance: 7.125,
    };
    let stone = InTheWay {
        block: "minecraft:stone".to_owned(),
        kind: Obstacle::Solid,
        pos: [0, 63, -4],
        distance: 0.0,
    };
    let sight = SightDone {
        seen: vec![
            Sight { obstacle: Some(leaves), no_land_at: Some([16, 64, 9]), ..Sight::default() },
            Sight { inside: Some(stone), ..Sight::default() },
        ],
    };
    use ToCore::*;
    let recording_id = RecordingId(id(1));
    let (scene_id, job_id) = (SceneId(id(SCENE)), JobId(id(JOB)));
    let sha256 = "ab".repeat(32);
    let me = Actor::Human;
    let step = |seq, event| Recording { recording_id, seq, event };
    let started = RecordingEvent::Started {
        name: Some("첫 녹화".to_owned()),
        world_kind: WorldKind::Multiplayer,
        server_address: Some("localhost:25565".to_owned()),
        at: at(),
        by: ai(),
    };
    let solo = RecordingEvent::Started {
        name: None,
        world_kind: WorldKind::Singleplayer,
        server_address: None,
        at: at(),
        by: me.clone(),
    };
    let profile = teseract_link::LaunchProfile {
        java: "/games/java/bin/java".into(),
        jvm_args: vec!["-Xmx4G".to_owned(), "-XstartOnFirstThread".to_owned()],
        class_path: vec!["/games/lib/a.jar".into(), "/games/lib/b.jar".into()],
        main_class: "net.fabricmc.loader.impl.launch.knot.KnotClient".to_owned(),
        game_args: vec!["--version".to_owned(), "26.4.1".to_owned()],
        game_dir: "/games/one".into(),
        started_at: 1_798_074_123_004,
        login_args_removed: 0,
    };
    let fault = |error, detail: Option<&str>| GameFault { error, detail: detail.map(str::to_owned) };
    let summary_body = encode_summary(&summary()).unwrap();
    vec![
        ("goodbye", Goodbye { reason: GoodbyeReason::Closing }, vec![]),
        (
            "game-state",
            GameState {
                place: Place::World,
                open_recording: None,
                open_scene: None,
                used_ms_ago: 120,
                language: None,
            },
            vec![],
        ),
        (
            "game-state-editing",
            GameState {
                place: Place::Replay,
                open_recording: Some(recording_id),
                open_scene: Some(scene_id),
                used_ms_ago: 0,
                language: Some("ko_kr".to_owned()),
            },
            vec![],
        ),
        ("worker-state", WorkerState { state: teseract_core::WorkerState::Ready, graphics: None }, vec![]),
        (
            "worker-state-graphics",
            WorkerState { state: teseract_core::WorkerState::Ready, graphics: Some(Graphics::Vulkan) },
            vec![],
        ),
        ("launch-profile", LaunchProfile { profile }, vec![]),
        (
            "tool-call",
            ToolCall {
                id: 7,
                tool: "keyframe_set".to_owned(),
                args: json!({"track_id": id(0x50), "t": 1.5, "value": 70.0, "interpolation": "linear"}),
            },
            vec![],
        ),
        ("cancel", Cancel { request: 7 }, vec![]),
        ("recording-started", step(0, started), vec![]),
        ("recording-started-alone", step(0, solo), vec![]),
        ("recording-start-state", step(1, RecordingEvent::StartState { tick: 0, more: true }), vec![1, 2, 3]),
        (
            "recording-start-state-end",
            step(2, RecordingEvent::StartState { tick: 0, more: false }),
            vec![4, 5],
        ),
        (
            "recording-restart-point",
            step(9, RecordingEvent::RestartPoint { tick: 600, more: false }),
            vec![6, 7],
        ),
        (
            "recording-packets",
            step(3, RecordingEvent::Packets { from_tick: 0, to_tick: 19, more: false }),
            vec![0, 255, 16],
        ),
        (
            "recording-own-actions",
            step(4, RecordingEvent::OwnActions { from_tick: 0, to_tick: 19, more: false }),
            vec![9],
        ),
        ("recording-summary", step(5, RecordingEvent::Summary { from_tick: 40, to_tick: 41 }), summary_body),
        (
            "recording-resource-pack",
            step(6, RecordingEvent::ResourcePack { tick: 0, sha256: sha256.clone(), size: 3 }),
            vec![],
        ),
        ("recording-marker", step(7, RecordingEvent::Marker { marker: marker(), by: ai() }), vec![]),
        ("recording-paused", step(8, RecordingEvent::Paused { tick: 60, by: me.clone() }), vec![]),
        ("recording-resumed", step(9, RecordingEvent::Resumed { tick: 60, by: me.clone() }), vec![]),
        (
            "recording-stopped",
            step(10, RecordingEvent::Stopped { tick: 90, by: me.clone(), complete: true }),
            vec![],
        ),
        (
            "recording-gave-up",
            step(10, RecordingEvent::Stopped { tick: 90, by: me.clone(), complete: false }),
            vec![],
        ),
        ("recording-cancelled", step(10, RecordingEvent::Cancelled { tick: 90, by: me }), vec![]),
        ("recording-continue", RecordingContinue { recording_id }, vec![]),
        ("pack-offer", PackOffer { sha256: sha256.clone(), size: 3 }, vec![]),
        ("pack-part", PackPart { sha256: sha256.clone(), offset: 0 }, vec![7, 7, 7]),
        ("replay-open", ReplayOpen { id: 8, recording_id }, vec![]),
        ("replay-read", ReplayRead { stream: 1, recording_id, tick: 130, credit: 33_554_432 }, vec![]),
        ("import-read", ImportRead { stream: 3, recording_id, credit: 33_554_432 }, vec![]),
        ("pack-read", PackRead { stream: 2, sha256, credit: 33_554_432 }, vec![]),
        ("stream-credit", StreamCredit { stream: 1, bytes: 1_048_576 }, vec![]),
        ("stream-close", StreamClose { stream: 1 }, vec![]),
        ("thumbnails-get", ThumbnailsGet { id: 10, recording_id }, vec![]),
        ("keep-restart-point", KeepRestartPoint { id: 20, recording_id, tick: 600 }, vec![]),
        ("restart-point", RestartPoint { order: 19, tick: 600, more: false }, vec![1]),
        (
            "camera-watch-scene",
            CameraWatch {
                watch: 3,
                range: 2,
                of: CameraSource::SceneId(scene_id),
                start: 1.5,
                fps: 60.0,
                count: 600,
                only: None,
                draft: None,
            },
            vec![],
        ),
        (
            "camera-watch-only",
            CameraWatch {
                watch: 5,
                range: 1,
                of: CameraSource::SceneId(scene_id),
                start: 0.0,
                fps: 60.0,
                count: 1,
                only: Some(vec![TrackId(id(0x50))]),
                draft: None,
            },
            vec![],
        ),
        (
            "camera-watch-draft",
            CameraWatch {
                watch: 5,
                range: 2,
                of: CameraSource::SceneId(scene_id),
                start: 0.0,
                fps: 60.0,
                count: 1,
                only: None,
                draft: Some(vec![json!({
                    "track_id": TrackId(id(0x50)),
                    "keyframe_id": KeyframeId(id(0x60)),
                    "t": 1.5,
                    "value": 55.5,
                })]),
            },
            vec![],
        ),
        (
            "camera-watch-job",
            CameraWatch {
                watch: 4,
                range: 1,
                of: CameraSource::JobId(job_id),
                start: 0.0,
                fps: 59.94,
                count: 300,
                only: None,
                draft: None,
            },
            vec![],
        ),
        ("camera-unwatch", CameraUnwatch { watch: 3 }, vec![]),
        (
            "preview-picture",
            PreviewPicture { order: 12, index: 0, incomplete: false, land_from: None },
            b"\x89PNG\r\n\x1a\n".to_vec(),
        ),
        (
            "preview-picture-with-gaps",
            PreviewPicture { order: 12, index: 1, incomplete: true, land_from: Some(12) },
            b"\x89PNG\r\n\x1a\n".to_vec(),
        ),
        (
            "export-frame",
            ExportFrame {
                job_id,
                generation: ring_info().generation,
                slot: 1,
                frame: 299,
                bottom_up: true,
                incomplete: false,
                land_from: None,
            },
            vec![0; 8],
        ),
        (
            "export-frame-with-gaps",
            ExportFrame {
                job_id,
                generation: ring_info().generation,
                slot: 0,
                frame: 0,
                bottom_up: true,
                incomplete: true,
                land_from: Some(12),
            },
            vec![0; 8],
        ),
        (
            "export-state-done",
            ExportState {
                job_id,
                generation: ring_info().generation,
                state: ExportGameState::Done,
                next_frame: 300,
                error: None,
                without: vec![],
            },
            vec![],
        ),
        (
            "export-state-failed",
            ExportState {
                job_id,
                generation: ring_info().generation,
                state: ExportGameState::Failed,
                next_frame: 12,
                error: Some(fault(ErrorCode::ExportFailed, Some("the graphics card stopped answering"))),
                without: vec![],
            },
            vec![],
        ),
        (
            "export-state-without",
            ExportState {
                job_id,
                generation: ring_info().generation,
                state: ExportGameState::Running,
                next_frame: 0,
                error: None,
                without: missing(),
            },
            vec![],
        ),
        (
            "reply-sight",
            Reply { id: 14, outcome: Outcome::Result(serde_json::to_value(sight).unwrap()) },
            vec![],
        ),
        ("reply-without", Reply { id: 12, outcome: Outcome::Result(json!({"without": missing()})) }, vec![]),
        (
            "reply",
            Reply { id: 11, outcome: Outcome::Result(json!({"recording_id": id(1), "tick": 40})) },
            vec![],
        ),
        (
            "reply-error",
            Reply { id: 11, outcome: Outcome::Error(fault(ErrorCode::NotInWorld, None)) },
            vec![],
        ),
    ]
}

/// What a game says that it cannot show.
fn missing() -> Vec<String> {
    ["fog", "sky_color", "block:minecraft:grss"].map(str::to_owned).to_vec()
}

fn visible() -> BTreeMap<Thing, bool> {
    [
        (Thing::Players, false),
        (Thing::One(id(0x60)), true),
        (Thing::Nametag(id(0x61)), true),
        (Thing::Block("minecraft:kelp".into()), false),
    ]
    .into()
}

/// The same cameras while the scene also says how the world looks. The first one looks aside, out of a head.
fn looks() -> Vec<CameraState> {
    let look = |n: f64| Look {
        fog: Some(Fog { start: n, end: 60.5 }),
        fog_color: Some(Rgb { red: 200.0, green: 210.5, blue: n }),
        sky_color: Some(Rgb { red: 0.0, green: 177.0, blue: 64.0 }),
        weather: Some(SkyWeather { rain: 1.0, thunder: n / 4.0, falls: Falls::Snow }),
        night_vision: Some(n / 8.0),
    };
    let mut all = cameras();
    for (n, camera) in (0_u32..).zip(&mut all) {
        camera.look = look(f64::from(n));
        camera.aside = n == 0;
    }
    all
}

fn to_game() -> Vec<(&'static str, ToGame, Vec<u8>)> {
    use ToGame::*;
    let recording_id = RecordingId(id(1));
    let (scene_id, job_id) = (SceneId(id(SCENE)), JobId(id(JOB)));
    let generation = ring_info().generation;
    let sha256 = "ab".repeat(32);
    let control =
        |id, action| RecordingControl { id, action, by: ai(), name: None, label: None, color: None };
    let (camera_body, warnings, _) = encode_cameras(&cameras());
    let (look_body, _, head) = encode_cameras(&looks());
    let look_eyes = eye_spans(&looks());
    let eyes = eye_spans(&cameras());
    let data = |item, more| StreamData { stream: 1, item, more };
    let settings = ExportSettings { width: 4, height: 2, ..ExportSettings::default() };
    let sound = Some(SoundShape { rate: 48_000, channels: 2, format: SoundFormat::F32le });
    let order = ExportOrder {
        job_id,
        recording_id,
        settings,
        visible: BTreeMap::new(),
        start: 1.5,
        first_frame: 0,
        frames_total: 300,
        ring: ring_info(),
        sound,
    };
    let hiding = ExportOrder { visible: visible(), ..order.clone() };
    let silent = ExportOrder { first_frame: 120, sound: None, ..order.clone() };
    let turn = Turn {
        turn_id: Some(TurnId(id(0x30))),
        holder: ai().into(),
        since: at(),
        taken_back: false,
        connected: false,
    };
    let error = Error::NotFound { what: Item::Scene, id: "x".to_owned() }.body(Language::Ko);
    let job = ExportJob {
        id: job_id,
        scene_id,
        name: "장면 1".to_owned(),
        requested_by: ai(),
        drawn_by: ClientRole::Worker,
        state: teseract_core::ExportState::Running,
        pause_reason: None,
        progress: 0.5,
        frames_done: 150,
        frames_total: 300,
        output_paths: Vec::new(),
        error: None,
        created_at: at(),
        note: None,
    };
    let replay =
        ReplayInfo { info: recording_info(), start_ticks: vec![0, 600], packs: vec![sha256.clone()] };
    vec![
        ("goodbye", Goodbye { reason: GoodbyeReason::ReplaceCore }, vec![]),
        ("cancel", Cancel { request: 12 }, vec![]),
        (
            "recording-control-start",
            RecordingControl {
                id: 11,
                action: RecordAction::Start,
                by: ai(),
                name: Some("첫 녹화".to_owned()),
                label: None,
                color: None,
            },
            vec![],
        ),
        ("recording-control-pause", control(12, RecordAction::Pause), vec![]),
        ("recording-control-resume", control(13, RecordAction::Resume), vec![]),
        ("recording-control-stop", control(14, RecordAction::Stop), vec![]),
        ("recording-control-cancel", control(15, RecordAction::Cancel), vec![]),
        (
            "recording-control-marker",
            RecordingControl {
                id: 16,
                action: RecordAction::Marker,
                by: ai(),
                name: None,
                label: marker().label,
                color: Some(marker().color),
            },
            vec![],
        ),
        ("recording-ack", RecordingAck { recording_id, next: 8, resend: false }, vec![]),
        ("recording-ack-resend", RecordingAck { recording_id, next: 5, resend: true }, vec![]),
        ("recording-ended", RecordingEnded { recording_id, state: RecordingState::Recovered }, vec![]),
        ("recording-problem", RecordingProblem { recording_id, problem: Some(error.clone()) }, vec![]),
        ("recording-problem-solved", RecordingProblem { recording_id, problem: None }, vec![]),
        ("pack-next", PackNext { sha256: sha256.clone(), offset: 0, done: false }, vec![]),
        ("pack-next-done", PackNext { sha256, offset: 3, done: true }, vec![]),
        ("open-recording", OpenRecording { id: 17, recording_id, by: ai() }, vec![]),
        ("close-recording", CloseRecording { id: 18, by: Actor::Human }, vec![]),
        ("make-restart-points", MakeRestartPoints { id: 19, recording_id, ticks: vec![600, 1200] }, vec![]),
        (
            "import-begin",
            ImportBegin {
                id: 20, recording_id, format: ForeignFormat::Flashback, name: "나들이".to_owned()
            },
            vec![],
        ),
        ("stream-import", data(StreamItem::Import {}, false), vec![6, 0, 0, 0, 0]),
        ("stream-start-state", data(StreamItem::StartState { tick: 0 }, true), vec![1, 2, 3]),
        ("stream-packets", data(StreamItem::Packets { from_tick: 0, to_tick: 19 }, false), vec![0, 255, 16]),
        ("stream-own-actions", data(StreamItem::OwnActions { from_tick: 0, to_tick: 19 }, false), vec![9]),
        ("stream-pack", data(StreamItem::Pack { offset: 0 }, false), vec![7, 7, 7]),
        ("stream-end", StreamEnd { stream: 1, error: None }, vec![]),
        ("stream-end-error", StreamEnd { stream: 1, error: Some(error.clone()) }, vec![]),
        (
            "camera-frames",
            CameraFrames {
                watch: 3,
                range: 2,
                revision: 12,
                first: 0,
                count: 4,
                warnings,
                eyes: eyes.clone(),
                look: vec![],
                falls: None,
            },
            camera_body.clone(),
        ),
        (
            "camera-frames-look",
            CameraFrames {
                watch: 3,
                range: 2,
                revision: 13,
                first: 0,
                count: 4,
                warnings: vec![],
                eyes: look_eyes.clone(),
                look: head.look.clone(),
                falls: head.falls,
            },
            look_body.clone(),
        ),
        ("camera-end", CameraEnd { watch: 3, range: 2, error: error.clone() }, vec![]),
        (
            "preview-request",
            PreviewRequest {
                id: 12,
                recording_id,
                count: 4,
                width: 640,
                height: 360,
                show_hud: false,
                show_hand: false,
                show_nametags: true,
                show_chat: false,
                show_boss_bar: false,
                show_scoreboard: false,
                show_titles: false,
                show_action_bar: false,
                show_hotbar: false,
                visible: BTreeMap::new(),
                eyes,
                look: vec![],
                falls: None,
            },
            camera_body,
        ),
        (
            "preview-request-look",
            PreviewRequest {
                id: 13,
                recording_id,
                count: 4,
                width: 640,
                height: 360,
                show_hud: false,
                show_hand: false,
                show_nametags: false,
                show_chat: true,
                show_boss_bar: true,
                show_scoreboard: true,
                show_titles: true,
                show_action_bar: true,
                show_hotbar: true,
                visible: visible(),
                eyes: look_eyes,
                look: head.look,
                falls: head.falls,
            },
            look_body,
        ),
        (
            "sight-request",
            SightRequest {
                id: 14,
                recording_id,
                tick: 240,
                lines: vec![
                    SightLine { from: [0.5, 65.0, -3.25], to: Some([8.0, 64.5, 12.0]) },
                    SightLine { from: [0.5, 63.0, -3.25], to: None },
                ],
            },
            vec![],
        ),
        ("export-begin-hiding", ExportBegin { id: 22, by: ai(), order: hiding }, vec![]),
        ("export-begin", ExportBegin { id: 20, by: ai(), order }, vec![]),
        ("export-begin-go-on-silent", ExportBegin { id: 21, by: Actor::Human, order: silent }, vec![]),
        ("export-slot-free", ExportSlotFree { job_id, generation, slot: 1 }, vec![]),
        ("export-pause", ExportPause { job_id }, vec![]),
        ("export-resume", ExportResume { job_id, by: Actor::Human }, vec![]),
        ("export-cancel", ExportCancel { job_id }, vec![]),
        ("worker-stop", WorkerStop {}, vec![]),
        ("turn-changed", TurnChanged { scene_id, turn }, vec![]),
        ("scene-changed", SceneChanged { scene_id, recording_id, revision: 13, by: ai() }, vec![]),
        ("export-changed", ExportChanged { job }, vec![]),
        ("recording-notice", RecordingNotice { action: RecordAction::Start, by: ai() }, vec![]),
        ("thumbnail", Thumbnail { scene_id, by: Some(ai()), at: Some(at()) }, b"\x89PNG\r\n\x1a\n".to_vec()),
        ("thumbnail-old", Thumbnail { scene_id, by: None, at: None }, b"\x89PNG\r\n\x1a\n".to_vec()),
        ("library-changed", LibraryChanged { what: Library::Settings }, vec![]),
        (
            "reply",
            Reply { id: 7, outcome: Outcome::Result(json!({"items": [], "next_cursor": null})) },
            vec![],
        ),
        (
            "reply-replay-info",
            Reply { id: 8, outcome: Outcome::Result(serde_json::to_value(replay).unwrap()) },
            vec![],
        ),
        ("reply-error", Reply { id: 7, outcome: Outcome::Error(error) }, vec![]),
    ]
}

fn check_messages<M: LinkMessage + PartialEq + Debug>(folder: &str, all: &[(&str, M, Vec<u8>)]) {
    for (name, message, body) in all {
        example(&format!("{folder}/{name}"), message, body);
        let head = serde_json::to_vec(message).unwrap();
        let Ok(Decoded::Known(read)) = Decoded::<M>::read(&head) else { panic!("{name}") };
        assert_eq!(read, *message);
    }
    let shown: BTreeSet<_> = all.iter().map(|(_, message, _)| message.kind()).collect();
    assert_eq!(shown, M::TYPES.iter().copied().collect(), "every kind of message has an example");
    let files = fs::read_dir(self::folder().join(folder)).unwrap().count();
    assert_eq!(files, all.len(), "no example is left over");
}

#[test]
fn every_message_is_in_the_document() {
    let text = fs::read_to_string(folder().join("../../../../docs/protocol.md")).unwrap();
    for kind in ToCore::TYPES.iter().chain(ToGame::TYPES) {
        assert!(text.contains(&format!("`{kind}`")), "docs/protocol.md does not mention {kind}");
    }
}

#[test]
fn messages_to_the_core() {
    check_messages("to-core", &to_core());
}

#[test]
fn messages_to_the_game() {
    check_messages("to-game", &to_game());
}

#[test]
fn first_words() {
    example("handshake/hello-main", &hello(ClientRole::Main, 0x71), &[]);
    example("handshake/hello-worker", &hello(ClientRole::Worker, 0x72), &[]);
    let newer = Hello { core_version: "0.2.0".to_owned(), ..hello(ClientRole::Main, 0x71) };
    let only_newer = Hello { protocol_min: 2, protocol_max: 2, ..newer.clone() };
    let mut core = CoreSide { language: Language::Ko, ..CoreSide::new("0.1.0") };
    let show = |name: &str, core: &CoreSide, hello: &Hello| {
        let answer = match decide(core, hello) {
            Decision::Welcome(welcome) => ToGameHandshake::Welcome(welcome),
            Decision::Refuse(refused) | Decision::GiveWay(refused) => ToGameHandshake::Refused(refused),
        };
        example(&format!("handshake/{name}"), &answer, &[]);
    };
    show("welcome", &core, &hello(ClientRole::Main, 0x71));
    show("refused-start-yours", &core, &newer);
    core.busy = true;
    show("welcome-core-outdated", &core, &newer);
    show("refused-retry-later", &core, &only_newer);
    core.version = "0.9.0".to_owned();
    core.protocols = 3..=4;
    show("refused-update-mod", &core, &newer);
}

/// What a version of today does with messages of tomorrow.
#[test]
fn messages_of_later_versions() {
    let cases = [
        (
            "unknown-field",
            json!({"type": "cancel", "request": 4, "why": "later"}),
            "read, the new field is ignored",
        ),
        ("unknown-message", json!({"type": "hologram", "size": 3}), "ignored"),
        ("unknown-request", json!({"type": "hologram", "id": 9}), "answered with the error `unsupported`"),
    ];
    for (name, head, then) in cases {
        same_as_file(&format!("later/{name}.json"), &pretty(&json!({ "head": head, "then": then })));
        let bytes = serde_json::to_vec(&head).unwrap();
        for known in [
            matches!(Decoded::<ToCore>::read(&bytes).unwrap(), Decoded::Known(_)),
            matches!(Decoded::<ToGame>::read(&bytes).unwrap(), Decoded::Known(_)),
        ] {
            assert_eq!(known, name == "unknown-field");
        }
    }
}

/// Whole conversations, byte by byte.
#[test]
fn bytes_on_the_wire() {
    let pick = |all: Vec<(&str, Value, Vec<u8>)>, names: &[&str]| -> Vec<(Value, Vec<u8>)> {
        names
            .iter()
            .map(|name| all.iter().find(|(other, ..)| other == name).map(|(_, h, b)| (h.clone(), b.clone())))
            .map(Option::unwrap)
            .collect()
    };
    let value = |message: &dyn erased::ToValue| message.value();
    let core: Vec<_> = to_core().into_iter().map(|(n, m, b)| (n, value(&m), b)).collect();
    let game: Vec<_> = to_game().into_iter().map(|(n, m, b)| (n, value(&m), b)).collect();
    let mut from_game = vec![(value(&hello(ClientRole::Main, 0x71)), vec![])];
    from_game.extend(pick(core, &["game-state", "recording-started", "recording-packets", "tool-call"]));
    let from_core = pick(game, &["recording-ack", "stream-packets", "reply", "camera-frames"]);
    for (name, talk, preamble) in
        [("game-talks", from_game, PREAMBLE.as_slice()), ("core-talks", from_core, &[])]
    {
        let mut bytes = preamble.to_vec();
        for (head, body) in &talk {
            write_frame(&mut bytes, &serde_json::to_vec(head).unwrap(), body).unwrap();
        }
        same_as_file(&format!("wire/{name}.bin"), &bytes);
        let list: Vec<_> =
            talk.iter().map(|(head, body)| json!({ "head": head, "body": hex(body) })).collect();
        same_as_file(&format!("wire/{name}.json"), &pretty(&Value::Array(list)));
        let mut from = &bytes[preamble.len()..];
        for (head, body) in &talk {
            let (read_head, read_body) = read_frame(&mut from, LIMITS).unwrap().unwrap();
            assert_eq!(serde_json::from_slice::<Value>(&read_head).unwrap(), *head);
            assert_eq!(read_body, *body);
        }
        assert_eq!(read_frame(&mut from, LIMITS).unwrap(), None);
    }
}

mod erased {
    pub trait ToValue {
        fn value(&self) -> serde_json::Value;
    }
    impl<T: serde::Serialize> ToValue for T {
        fn value(&self) -> serde_json::Value {
            serde_json::to_value(self).unwrap()
        }
    }
}

#[test]
fn bodies() {
    let (body, warnings, head) = encode_cameras(&cameras());
    assert_eq!(head, LookHead::default(), "a scene that says nothing about the look sends nothing");
    assert_eq!(body.len(), 4 * CAMERA_FRAME_BYTES);
    assert_eq!(warnings.len(), 1, "two frames in a row are one warning");
    let eyes = eye_spans(&cameras());
    assert_eq!(eyes.iter().map(|span| (span.from, span.to)).collect::<Vec<_>>(), [(0, 2), (3, 4)]);
    assert_eq!(decode_cameras(&body, &warnings, &eyes, &head).unwrap(), cameras());
    assert!(decode_cameras(&body[1..], &[], &[], &head).is_err());
    same_as_file("bodies/cameras.bin", &body);
    same_as_file(
        "bodies/cameras.json",
        &pretty(&json!({ "cameras": cameras(), "warnings": warnings, "eyes": eyes })),
    );

    let (body, warnings, head) = encode_cameras(&looks());
    assert_eq!(
        head.look.iter().map(|kind| kind.as_str()).collect::<Vec<_>>(),
        ["fog", "fog_color", "sky_color", "weather", "night_vision"]
    );
    assert_eq!((head.falls, body.len()), (Some(Falls::Snow), 4 * (CAMERA_FRAME_BYTES + 11 * 8)));
    // The cameras come first and are the same ones, byte for byte.
    assert_eq!(body[..4 * CAMERA_FRAME_BYTES], encode_cameras(&cameras()).0);
    let eyes = eye_spans(&looks());
    assert_eq!(
        eyes.iter().map(|span| (span.from, span.to, span.aside)).collect::<Vec<_>>(),
        [(0, 1, true), (1, 2, false), (3, 4, false)]
    );
    assert_eq!(decode_cameras(&body, &warnings, &eyes, &head).unwrap(), looks());
    assert!(decode_cameras(&body[8..], &[], &[], &head).is_err());
    let wrong = LookHead { look: vec![TrackKind::Fov], falls: None };
    assert!(decode_cameras(&body[..CAMERA_FRAME_BYTES], &[], &[], &wrong).is_err());
    // Rain as the biome has it is what everybody expects, so it is not said.
    let mut usual = looks();
    usual.iter_mut().filter_map(|c| c.look.weather.as_mut()).for_each(|w| w.falls = Falls::ByBiome);
    assert_eq!(encode_cameras(&usual).2.falls, None);

    let body = encode_summary(&summary()).unwrap();
    assert_eq!(decode_summary(&body).unwrap(), summary());
    same_as_file("bodies/summary.bin", &body);
    let rows: Vec<Value> = summary()
        .iter()
        .map(|row| match row {
            SummaryRow::Tick(tick) => serde_json::to_value(tick).unwrap(),
            SummaryRow::Block(block) => serde_json::to_value(block).unwrap(),
        })
        .collect();
    same_as_file("bodies/summary.json", &pretty(&Value::Array(rows)));
    for cut in 1..body.len() {
        // Cutting between two rows is allowed; anywhere else is noticed.
        if let Ok(rows) = decode_summary(&body[..cut]) {
            assert!(rows.len() < summary().len());
        }
    }
    let mut wrong = summary();
    if let SummaryRow::Block(block) = &mut wrong[1] {
        block.block = "x".repeat(70_000);
    }
    assert!(encode_summary(&wrong).is_err());
}

/// The picture file with a frame in each slot. The real generation is random, so it is put in afterwards.
#[test]
fn the_picture_file() {
    let dir = tempfile::tempdir().unwrap();
    let expected = ring_info();
    let ring = Ring::create(dir.path(), RingShape { width: 4, height: 2, slots: 2 }).unwrap();
    let mut game = RingWriter::open(ring.info().clone()).unwrap();
    let pictures = [(298, [0x11; 32]), (299, [0xee; 32])];
    let frames: Vec<Value> = pictures
        .iter()
        .map(|(frame, pixels)| {
            let slot = game.write(*frame, pixels).unwrap().unwrap();
            json!({ "slot": slot, "frame": frame, "pixels": hex(pixels) })
        })
        .collect();
    let info =
        RingInfo { path: expected.path.clone(), generation: expected.generation, ..ring.info().clone() };
    assert_eq!(info, expected);
    let mut bytes = fs::read(&ring.info().path).unwrap();
    for at in [8, 4096, 8192] {
        bytes[at..at + 8].copy_from_slice(&expected.generation.to_le_bytes());
    }
    same_as_file("ring/ring.frames", &bytes);
    same_as_file("ring/ring.json", &pretty(&json!({ "info": expected, "frames": frames })));
}

#[test]
fn sound_for_each_frame() {
    let rates = [(60.0, 48_000), (59.94, 48_000), (23.976, 48_000), (24.0, 48_000), (144.0, 44_100)];
    let all: Vec<Value> = rates
        .iter()
        .map(|&(fps, rate)| {
            let samples =
                |frames| (0..frames).map(|frame| sound_samples(frame, rate, fps)).collect::<Vec<_>>();
            json!({
                "fps": fps, "rate": rate, "first_frames": samples(12),
                "frames": 2000, "samples": samples(2000).iter().sum::<u64>()
            })
        })
        .collect();
    same_as_file("sound.json", &pretty(&Value::Array(all)));
}

/// The mod removes the same options before it sends them.
#[test]
fn login_data() {
    let game_args = [
        "--username",
        "Player",
        "--version",
        "26.4.1",
        "--accessToken",
        "not-a-real-one",
        "--uuid=0",
        "--xuid",
        "0",
        "--clientId",
        "0",
        "--gameDir",
        "/games/one",
        "--userType",
        "--demo",
    ];
    let jvm_args = ["-Xmx4G", "-Dlauncher.token=not-a-real-one", "-Dfile.encoding=UTF-8"];
    let sent = json!({
        "java": "/games/java/bin/java", "class_path": ["/games/lib/a.jar"], "main_class": "Main",
        "game_dir": "/games/one", "jvm_args": jvm_args, "game_args": game_args
    });
    let kept: LaunchProfile = serde_json::from_value(sent.clone()).unwrap();
    assert_eq!(kept.login_args_removed, 7);
    let file =
        json!({ "from_java": sent, "to_send": { "jvm_args": kept.jvm_args, "game_args": kept.game_args } });
    same_as_file("login.json", &pretty(&file));
}
