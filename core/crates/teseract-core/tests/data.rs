//! The shared data types: field names, defaults and JSON round trips, against the spec lists.
#![allow(clippy::unwrap_used, clippy::panic)]

use std::collections::BTreeSet;
use std::fmt::Debug;
use std::time::{Duration, UNIX_EPOCH};

use serde::{Serialize, de::DeserializeOwned};
use serde_json::{Value, json};
use teseract_core::*;

const ID: &str = "00000000-0000-4000-8000-000000000001";

/// Reads `json`, writes it back, and expects the same JSON with exactly the fields in `spec`.
fn round_trip<T: Serialize + DeserializeOwned + PartialEq + Debug>(json: Value, spec: &str) -> T {
    let value: T = serde_json::from_value(json.clone()).unwrap();
    let written = serde_json::to_value(&value).unwrap();
    assert_eq!(written, json);
    assert_eq!(serde_json::from_value::<T>(written.clone()).unwrap(), value);
    let ours: BTreeSet<_> = written.as_object().unwrap().keys().map(String::as_str).collect();
    assert_eq!(ours, spec.split_whitespace().collect());
    value
}

fn recording() -> Value {
    json!({
        "id": ID, "format_version": 1, "name": "Intro", "created_at": "2026-12-24T01:02:03.004Z",
        "duration_ticks": 1200, "mc_version": "26.4.1", "adapter": "fabric-26.4", "adapter_version": "0.1.0",
        "world_kind": "multiplayer", "server_address": "localhost:25565", "state": "finished",
        "markers": [{"id": ID, "tick": 40, "label": "점프", "color": "#ff8800"}]
    })
}

fn scene() -> Value {
    json!({
        "id": ID, "recording_id": ID, "name": "Intro", "created_by": "ai:claude-code", "start_tick": 0,
        "in_point": 0.5, "out_point": 9.0,
        "tracks": [
            track("camera", json!({}), json!({"pos": [0.5, 64.0, -3.25], "yaw": 350.0, "pitch": -5.0})),
            track("fov", json!({}), json!(70.0)),
            track(
                "track_entity",
                json!({"target_uuid": ID, "anchor": "head", "follow_rotation": true}),
                json!({"offset": [0.0, 1.0, -4.0]}),
            ),
        ],
        "export_settings": export_settings(),
        "turn": {"turn_id": ID, "holder": "human", "since": "2026-12-24T01:02:03.004Z", "taken_back": true},
        "history": [{
            "by": "ai:claude-code", "at": "2026-12-24T01:02:03.004Z", "turn_id": ID, "action": "track_add",
            "undone": false, "change": {"anything": 1}
        }]
    })
}

fn track(kind: &str, settings: Value, value: Value) -> Value {
    json!({
        "id": ID, "kind": kind, "name": kind, "color": "#ff8800", "enabled": true, "settings": settings,
        "keyframes": [{"id": ID, "t": 0.5, "value": value, "interpolation": "smooth"}]
    })
}

fn export_settings() -> Value {
    json!({
        "width": 1920, "height": 1080, "fps": 60.0, "format": "mp4_h264", "bitrate_mbps": null,
        "show_hud": false, "show_hand": false, "show_nametags": false, "show_chat": false,
        "show_boss_bar": false, "show_scoreboard": false, "show_titles": false, "show_action_bar": false,
        "show_hotbar": false, "audio": true, "game_music": false
    })
}

#[test]
fn recording_fields() {
    let info: RecordingInfo = round_trip(
        recording(),
        "id format_version name created_at duration_ticks mc_version adapter adapter_version world_kind \
         server_address state markers",
    );
    assert_eq!(info.markers[0].color.as_str(), "#ff8800");
    let _: Marker = round_trip(recording()["markers"][0].clone(), "id tick label color");
    // The address belongs to multiplayer only, and a marker can do without a label.
    let mut single = recording();
    single["world_kind"] = json!("singleplayer");
    single.as_object_mut().unwrap().remove("server_address");
    single["markers"][0].as_object_mut().unwrap().remove("label");
    let info: RecordingInfo = serde_json::from_value(single.clone()).unwrap();
    assert_eq!((info.server_address.clone(), info.markers[0].label.clone()), (None, None));
    assert_eq!(serde_json::to_value(info).unwrap(), single);
}

#[test]
fn summary_fields() {
    let entity = json!({
        "uuid": ID, "kind": "mob", "type": "minecraft:zombie", "name": "Zombie", "pos": [1.0, 64.0, 2.0],
        "yaw": 90.0, "pitch": 0.0, "head_yaw": 95.0, "height": 1.95, "eye_height": 1.74
    });
    let _: EntitySnapshot =
        round_trip(entity.clone(), "uuid kind type name pos yaw pitch head_yaw height eye_height");
    let _: TickSummary = round_trip(
        json!({
            "tick": 20,
            "recorder": {"uuid": ID, "eye_pos": [0.0, 65.62, 0.0], "yaw": 0.0, "pitch": 0.0},
            "world": {"dimension": "minecraft:overworld", "time_of_day": 6000, "weather": "rain"},
            "entities": [entity]
        }),
        "tick recorder world entities",
    );
    let _: EntitySpan = round_trip(
        json!({
            "uuid": ID, "kind": "player", "type": "minecraft:player", "name": "Alex",
            "appeared_tick": 0, "vanished_tick": null
        }),
        "uuid kind type name appeared_tick vanished_tick",
    );
    let _: BlockChange =
        round_trip(json!({"tick": 3, "pos": [-1, 64, 2], "block": "minecraft:air"}), "tick pos block");
}

#[test]
fn scene_fields() {
    let read: Scene = round_trip(
        scene(),
        "id recording_id name created_by start_tick in_point out_point tracks export_settings turn history",
    );
    assert_eq!(read.tracks[0].kind(), TrackKind::Camera);
    let _: Track = round_trip(scene()["tracks"][2].clone(), "id kind name color enabled settings keyframes");
    let turn: Turn = round_trip(scene()["turn"].clone(), "turn_id holder since taken_back");
    assert!(!turn.connected);
    let mut connected = scene()["turn"].clone();
    connected["connected"] = json!(true);
    let turn: Turn = serde_json::from_value(connected.clone()).unwrap();
    assert!(turn.connected);
    assert_eq!(serde_json::to_value(&turn).unwrap(), connected);
    let _: Keyframe = round_trip(
        json!({
            "id": ID, "t": 1.0, "value": 2.0, "interpolation": "hermite", "tangent_in": 0.5, "tangent_out": -0.5
        }),
        "id t value interpolation tangent_in tangent_out",
    );
    // Left out in a file: the spec defaults.
    let mut small = scene();
    for key in ["start_tick", "in_point", "out_point"] {
        small.as_object_mut().unwrap().remove(key);
    }
    small["tracks"][0]["keyframes"][0].as_object_mut().unwrap().remove("interpolation");
    let read: Scene = serde_json::from_value(small).unwrap();
    assert_eq!((read.start_tick, read.in_point, read.out_point), (0, None, None));
    assert_eq!(read.tracks[0].keyframes[0].interpolation, Interpolation::Smooth);
}

#[test]
fn a_free_turn() {
    let turn = Turn::free("2026-12-24T01:02:03Z".parse().unwrap());
    assert_eq!((turn.turn_id, &turn.holder, turn.taken_back), (None, &TurnHolder::None, false));
}

#[test]
fn track_kinds_know_their_range_and_values() {
    // Copied from the table in spec 6.3: kind, works only between its keyframes, a value.
    let camera = json!({"pos": [0.0, 1.0, 2.0], "yaw": 0.0, "pitch": 0.0});
    let table = [
        ("camera", false, camera),
        ("fov", false, json!(70.0)),
        ("roll", false, json!(10.0)),
        ("speed", false, json!(0.5)),
        ("time_of_day", false, json!(6000.0)),
        ("timelapse", true, json!(100.0)),
        ("track_entity", true, json!({"offset": [0.0, 1.0, 2.0]})),
        ("orbit", true, json!({"radius": 5.0, "height": 2.0, "degrees_per_second": 30.0})),
        ("camera_shake", true, json!({"intensity": 1.0, "frequency": 2.0})),
        ("fog", false, json!({"start": 0.0, "end": 60.5})),
        ("fog_color", false, json!({"red": 1.0, "green": 2.5, "blue": 255.0})),
        ("sky_color", false, json!({"red": 0.0, "green": 177.0, "blue": 64.0})),
        ("weather", false, json!({"rain": 1.0, "thunder": 0.5})),
        ("night_vision", false, json!(1.0)),
    ];
    assert_eq!(table.len(), TrackKind::ALL.len());
    let bare_number =
        |kind: &str| ["fov", "roll", "speed", "time_of_day", "timelapse", "night_vision"].contains(&kind);
    let color = |kind: &str| kind.ends_with("_color");
    for (kind, is_range, value) in &table {
        let parsed: TrackKind = kind.parse().unwrap();
        assert_eq!(parsed.is_range(), *is_range, "{kind}");
        let looks = ["fog", "fog_color", "sky_color", "weather", "night_vision"];
        assert_eq!(parsed.is_look(), looks.contains(kind), "{kind}");
        let read: KeyframeValue = serde_json::from_value(value.clone()).unwrap();
        assert_eq!(serde_json::to_value(read).unwrap(), *value);
        for (other, _, _) in &table {
            let fits =
                kind == other || (bare_number(kind) && bare_number(other)) || (color(kind) && color(other));
            assert_eq!(read.fits_tangent(other.parse().unwrap()), fits, "{kind} value in {other}");
        }
    }
    for bad in [
        json!("70"),
        json!({}),
        json!({"offset": [1.0, 2.0]}),
        json!({"radius": 1.0}),
        json!({"pos": [0.0, 0.0, 0.0], "yaw": 0.0, "pitch": 0.0, "roll": 5.0}),
        json!({"yaw": 0.0}),
        json!({"red": 1.0, "green": 2.0}),
        json!({"start": 1.0, "end": 2.0, "color": 3.0}),
        json!("#00b140"),
        json!(null),
    ] {
        assert!(serde_json::from_value::<KeyframeValue>(bad.clone()).is_err(), "{bad}");
    }
}

#[test]
fn track_settings_are_checked() {
    let new = |kind, value| TrackSettings::new(kind, value).map_err(|e| e.code());
    let bad = Err(ErrorCode::InvalidArgument);
    use TrackKind::*;

    for kind in [Camera, Fov, Roll, Speed, TimeOfDay, Timelapse, Fog, FogColor, SkyColor, NightVision] {
        for empty in [json!(null), json!({})] {
            let settings = new(kind, empty).unwrap();
            assert_eq!((settings.kind(), settings.to_json()), (kind, json!({})));
        }
        assert_eq!(new(kind, json!({"seed": 1})), bad);
        assert_eq!(new(kind, json!(5)), bad);
    }

    // Spec defaults: follow_rotation on, start_angle 0.
    let settings = new(TrackEntity, json!({"target_uuid": ID, "anchor": "root"})).unwrap();
    assert_eq!(settings.to_json(), json!({"target_uuid": ID, "anchor": "root", "follow_rotation": true}));
    let settings = new(Orbit, json!({"center": [1.0, 2.0, 3.0]})).unwrap();
    assert_eq!(settings.to_json(), json!({"center": [1.0, 2.0, 3.0], "start_angle": 0.0}));
    let settings = new(Orbit, json!({"target_uuid": ID, "start_angle": 90.0})).unwrap();
    assert_eq!(settings.to_json(), json!({"target_uuid": ID, "start_angle": 90.0}));
    assert_eq!(new(CameraShake, json!({"seed": 7})).unwrap().to_json(), json!({"seed": 7}));
    assert_eq!(new(Weather, json!(null)).unwrap().to_json(), json!({"falls": "by_biome"}));
    assert_eq!(new(Weather, json!({"falls": "snow"})).unwrap().to_json(), json!({"falls": "snow"}));
    let nod = |on| json!({"target_uuid": ID, "anchor": "root", "follow_rotation": true, "follow_pitch": on});
    assert_eq!(new(TrackEntity, nod(false)).unwrap().to_json(), nod(false));
    assert!(new(TrackEntity, nod(true)).unwrap().to_json().get("follow_pitch").is_none());

    assert_eq!(new(TrackEntity, json!({"target_uuid": ID})), bad);
    assert_eq!(new(TrackEntity, json!({"target_uuid": ID, "anchor": "head", "extra": 1})), bad);
    assert_eq!(new(Orbit, json!({})), bad);
    assert_eq!(new(Orbit, json!({"center": [0.0, 0.0, 0.0], "target_uuid": ID})), bad);
    assert_eq!(new(CameraShake, json!(null)), bad);
}

#[test]
fn a_track_refuses_values_of_another_kind() {
    let wrong = track("fov", json!({}), json!({"offset": [0.0, 0.0, 0.0]}));
    assert!(serde_json::from_value::<Track>(wrong).is_err());
    let mut wrong_tangent = track("fov", json!({}), json!(70.0));
    wrong_tangent["keyframes"][0]["tangent_out"] = json!({"offset": [0.0, 0.0, 0.0]});
    assert!(serde_json::from_value::<Track>(wrong_tangent).is_err());
    let mut no_settings = track("fov", json!({}), json!(70.0));
    no_settings.as_object_mut().unwrap().remove("settings");
    assert!(serde_json::from_value::<Track>(no_settings).is_ok());
}

#[test]
fn speed_is_never_negative() {
    let speed = |value: f64| {
        let read = serde_json::from_value::<Track>(track("speed", json!({}), json!(value)));
        assert_eq!(KeyframeValue::Number(value).fits(TrackKind::Speed), read.is_ok(), "{value}");
        read.is_ok()
    };
    assert!(speed(0.0) && speed(0.5));
    assert!(!speed(-0.001) && !speed(-1.0));
    assert!(!KeyframeValue::Number(f64::NAN).fits(TrackKind::Speed));
    // Other numbers may be negative, and so may the slope of a speed.
    assert!(KeyframeValue::Number(-30.0).fits(TrackKind::Roll));
    assert!(KeyframeValue::Number(-1.0).fits_tangent(TrackKind::Speed));
    assert!(!KeyframeValue::Number(-1.0).fits_tangent(TrackKind::Camera));
    let mut slowing = track("speed", json!({}), json!(1.0));
    slowing["keyframes"][0]["tangent_out"] = json!(-1.0);
    assert!(serde_json::from_value::<Track>(slowing).is_ok());
}

#[test]
fn export_settings_are_checked() {
    let base = ExportSettings::default;
    for (settings, good) in [
        (base(), true),
        (ExportSettings { width: 2, height: 2, ..base() }, true),
        (ExportSettings { fps: 23.976, bitrate_mbps: Some(0.5), ..base() }, true),
        (ExportSettings { width: 0, ..base() }, false),
        (ExportSettings { width: 1921, ..base() }, false),
        (ExportSettings { height: 0, ..base() }, false),
        (ExportSettings { height: 1081, ..base() }, false),
        (ExportSettings { fps: 0.0, ..base() }, false),
        (ExportSettings { fps: -1.0, ..base() }, false),
        (ExportSettings { bitrate_mbps: Some(0.0), ..base() }, false),
    ] {
        assert_eq!(settings.check().is_ok(), good, "{settings:?}");
        // Loading refuses the same values.
        let json = serde_json::to_value(settings).unwrap();
        assert_eq!(serde_json::from_value::<ExportSettings>(json).is_ok(), good, "{settings:?}");
    }
}

#[test]
fn export_fields_and_defaults() {
    // The defaults in spec 12. `bitrate_mbps` null means: follow the size and fps.
    assert_eq!(serde_json::to_value(ExportSettings::default()).unwrap(), export_settings());
    assert_eq!(serde_json::from_value::<ExportSettings>(json!({})).unwrap(), ExportSettings::default());
    assert!(serde_json::from_value::<ExportSettings>(json!({"widht": 1})).is_err());

    let job = json!({
        "id": ID, "scene_id": ID, "name": "n", "requested_by": "ai:cli", "drawn_by": "worker", "state": "paused",
        "pause_reason": "taken_over", "progress": 0.5, "frames_done": 150, "frames_total": 300,
        "output_paths": ["a.mp4"], "error": null, "created_at": "2026-12-24T01:02:03.004Z"
    });
    let _: ExportJob = round_trip(
        job,
        "id scene_id name requested_by drawn_by state pause_reason progress frames_done frames_total output_paths \
         error created_at",
    );
    let _: ExportStartItem = round_trip(json!({"scene_id": ID, "job_id": ID}), "scene_id job_id");
    let refused: ExportStartItem = round_trip(
        json!({"scene_id": ID, "error": {"error": "taken_over", "message": "m", "hint": "h"}}),
        "scene_id error",
    );
    assert!(matches!(refused, ExportStartItem::Refused { .. }));
}

#[test]
fn camera_fields() {
    let _: CameraState = round_trip(
        json!({
            "pos": [0.0, 64.0, 0.0], "yaw": 0.0, "pitch": 0.0, "roll": 0.0, "fov": 70.0, "world_tick": 0.5,
            "time_of_day": 6000.0, "warnings": [{"track_id": ID, "kind": "target_gone"}]
        }),
        "pos yaw pitch roll fov world_tick time_of_day warnings",
    );
    // Everything that a scene says about the look, and nothing else.
    let look = json!({
        "fog": {"start": 1.0, "end": 9.5}, "fog_color": {"red": 1.0, "green": 2.0, "blue": 3.0},
        "sky_color": {"red": 0.0, "green": 177.0, "blue": 64.0},
        "weather": {"rain": 1.0, "thunder": 0.5, "falls": "snow"}, "night_vision": 0.25
    });
    let _: Look = round_trip(look, "fog fog_color sky_color weather night_vision");
    let _: Look = round_trip(json!({"night_vision": 0.0}), "night_vision");
    assert!(Look::default().is_plain());
}

#[test]
fn settings_match_the_spec() {
    // Copied from the table in spec 16.
    let spec = json!({
        "auto_record": false,
        "marker_on_dimension_change": true,
        "worker_max": 1,
        "worker_memory_gb": 4.0,
        "recordings_dir": null,
        "exports_dir": null,
        "ffmpeg_path": null,
        "language": "auto",
        "show_onboarding": true,
        "composition_lines": "none",
        "frame_lines": "none"
    });
    let mut ours = serde_json::to_value(Settings::default()).unwrap();
    let advanced = ours.as_object_mut().unwrap().remove("advanced").unwrap();
    assert_eq!(ours, spec);
    let keys: BTreeSet<_> = spec.as_object().unwrap().keys().map(String::as_str).collect();
    assert_eq!(Settings::KEYS.iter().copied().collect::<BTreeSet<_>>(), keys);
    assert_eq!(Settings::KEYS.len(), keys.len());

    // Every other number the spec marks as adjustable.
    assert_eq!(
        advanced,
        json!({
            "record_flush_seconds": 5,
            "reconnect_wait_seconds": 60,
            "default_fov": 70.0,
            "human_turn_idle_seconds": 600,
            // Not in the spec: it came with recordings of other mods.
            "import_spare_mb": 2048,
            "ai_turn_idle_seconds": 600,
            "history_limit": 500,
            "worker_idle_seconds": 300,
            "preview_width": 640,
            "preview_height": 360,
            "preview_wait_seconds": 30,
            "bitrate_mbps_at_1080p60": 40.0,
            "ae_pixels_per_block": 100.0,
            "http_port": 47825,
            "core_idle_seconds": 120
        })
    );
}

#[test]
fn settings_read_partial_and_refuse_wrong_values() {
    let read = |value| serde_json::from_value::<Settings>(value);
    assert_eq!(read(json!({})).unwrap(), Settings::default());
    let some =
        read(json!({"ffmpeg_path": "", "exports_dir": "D:/out", "advanced": {"http_port": 1}})).unwrap();
    assert_eq!(some.ffmpeg_path, None);
    assert_eq!(some.exports_dir, Some("D:/out".into()));
    assert_eq!((some.advanced.http_port, some.advanced.history_limit), (1, 500));
    for bad in [
        json!({"worker_max": 0}),
        json!({"worker_max": -1}),
        json!({"worker_memory_gb": 0}),
        json!({"language": "ja"}),
        json!({"auto_record": "yes"}),
        json!({"composition_lines": "golden"}),
        json!({"frame_lines": "16:10"}),
    ] {
        assert!(read(bad.clone()).is_err(), "{bad}");
    }
}

#[test]
fn list_result_always_shows_the_cursor() {
    let _: ListResult<u32> = round_trip(json!({"items": [1, 2], "next_cursor": null}), "items next_cursor");
    let _: ListResult<u32> = round_trip(json!({"items": [], "next_cursor": "x"}), "items next_cursor");
}

#[test]
fn ids_are_plain_uuids() {
    let id = SceneId::random();
    assert_ne!(id, SceneId::random());
    let text = id.to_string();
    assert_eq!(serde_json::to_value(id).unwrap(), json!(text));
    assert_eq!(serde_json::from_value::<SceneId>(json!(text)).unwrap(), id);
    assert_eq!(text.parse::<SceneId>().unwrap(), id);
    assert_eq!("scene".parse::<SceneId>().unwrap_err().code(), ErrorCode::InvalidArgument);
    assert!(serde_json::from_value::<TrashItemId>(json!("x")).is_err());
}

#[test]
fn colors() {
    assert_eq!("#12AbeF".parse::<Color>().unwrap().as_str(), "#12abef");
    for bad in ["", "12abef", "#12abe", "#12abeg", "#12abef0", "red", "#한글"] {
        assert!(bad.parse::<Color>().is_err(), "{bad}");
        assert!(serde_json::from_value::<Color>(json!(bad)).is_err(), "{bad}");
    }
    assert!(Color::default().as_str().parse::<Color>().is_ok());
}

#[test]
fn timestamps() {
    for (millis, text) in [
        (0, "1970-01-01T00:00:00.000Z"),
        (951_782_400_000, "2000-02-29T00:00:00.000Z"),
        (1_782_864_000_123, "2026-07-01T00:00:00.123Z"),
        (4_107_542_399_999, "2100-02-28T23:59:59.999Z"),
        (4_107_542_400_000, "2100-03-01T00:00:00.000Z"),
        (253_402_300_799_999, "9999-12-31T23:59:59.999Z"),
    ] {
        let time = Timestamp::from(UNIX_EPOCH + Duration::from_millis(millis));
        assert_eq!(time.to_string(), text);
        assert_eq!(text.parse::<Timestamp>().unwrap(), time);
        assert_eq!(time.unix_millis(), millis);
    }
    // Every day for 400 years keeps its place and reads back.
    let mut last = String::new();
    for day in 0..146_097_u64 {
        let time = Timestamp::from(UNIX_EPOCH + Duration::from_secs(day * 86_400 + 3_661));
        let text = time.to_string();
        assert!(text > last, "{text} after {last}");
        assert_eq!(text.parse::<Timestamp>().unwrap(), time);
        last = text;
    }
    // Java writes as many digits as it needs.
    let same =
        |a: &str, b: &str| assert_eq!(a.parse::<Timestamp>().unwrap(), b.parse::<Timestamp>().unwrap());
    same("2026-12-24T01:02:03Z", "2026-12-24T01:02:03.000Z");
    same("2026-12-24T01:02:03.5Z", "2026-12-24T01:02:03.500Z");
    same("2026-12-24T01:02:03.123456789Z", "2026-12-24T01:02:03.123Z");
    for bad in [
        "",
        "2026-12-24",
        "2026-12-24T01:02:03",
        "2026-12-24T01:02:03+09:00",
        "2026-13-01T00:00:00Z",
        "2026-02-29T00:00:00Z",
        "2026-00-10T00:00:00Z",
        "2026-01-00T00:00:00Z",
        "2026-01-01T24:00:00Z",
        "2026-01-01T00:60:00Z",
        "2026-01-01T00:00:60Z",
        "2026-01-01T00:00:00.Z",
        "2026-01-01T00:00:00.xZ",
        "1969-12-31T23:59:59Z",
        "+026-01-01T00:00:00Z",
        "2026-01-01 00:00:00Z",
        "2026-01-0１T00:00:00Z",
    ] {
        assert!(bad.parse::<Timestamp>().is_err(), "{bad}");
    }
    let [early, late]: [Timestamp; 2] =
        ["2026-12-24T01:02:03Z", "2026-12-24T01:03:03.500Z"].map(|text| text.parse().unwrap());
    assert_eq!(late.since(early), Duration::from_millis(60_500));
    assert_eq!(early.since(late), Duration::ZERO);
    assert!(Timestamp::now() > "2026-01-01T00:00:00Z".parse().unwrap());
}

#[test]
fn pinned_constants() {
    assert_eq!(CAMERA_FORMAT, "teseract.camera.v1");
    assert_eq!(TICKS_PER_SECOND, 20);
    assert_eq!(TICKS_PER_DAY, 24_000);
}

/// A scene as it was saved before anything could be hidden and before a camera that follows could look aside.
#[test]
fn a_scene_from_before_reads_and_stays_as_it_was() {
    let mut old = scene();
    let six =
        ["show_chat", "show_boss_bar", "show_scoreboard", "show_titles", "show_action_bar", "show_hotbar"];
    for name in six {
        old["export_settings"].as_object_mut().unwrap().remove(name).unwrap();
    }
    let read: Scene = serde_json::from_value(old.clone()).unwrap();
    assert!(read.visible.is_empty());
    let KeyframeValue::TrackEntity { yaw, pitch, roll, .. } = read.tracks[2].keyframes[0].value else {
        panic!("not a follower")
    };
    assert_eq!((yaw, pitch, roll), (0.0, 0.0, 0.0));
    // The settings of the video are always written in full. Nothing else is new.
    for name in six {
        old["export_settings"][name] = false.into();
    }
    assert_eq!(serde_json::to_value(read).unwrap(), old);
}

#[test]
fn what_a_scene_hides_and_shows() {
    let nametag = format!("nametag:{ID}");
    let mut with = scene();
    with["visible"] = json!({
        "blocks": true, "entities": false, "players": false, "particles": false, "beacon_beams": false,
        "block:minecraft:oak_leaves": false, "entity:minecraft:zombie": true, "particle:some.mod-1:a/b": false,
        ID: true, nametag: false
    });
    let read: Scene = round_trip(
        with,
        "id recording_id name created_by start_tick in_point out_point tracks visible export_settings turn history",
    );
    assert_eq!(read.visible.len(), 10);
    assert_eq!(read.visible.get(&Thing::One(ID.parse().unwrap())), Some(&true));
    assert_eq!(read.visible.get(&Thing::Block("minecraft:oak_leaves".into())), Some(&false));
    assert_eq!(Thing::Nametag(ID.parse().unwrap()).uuid(), Some(ID.parse().unwrap()));
    assert_eq!(Thing::Players.uuid(), None);
    // Ids are written in one way, so that nothing is named twice.
    assert_eq!(ID.to_uppercase().parse::<Thing>().unwrap().to_string(), ID);
    for bad in [
        "",
        "block",
        "Blocks",
        "block:",
        "block:stone",
        "block:minecraft:",
        "block::stone",
        "block:minecraft:Stone",
        "block:minecraft:a b",
        "block:mine/craft:a",
        "item:minecraft:stone",
        "nametag:x",
        "nametag:",
        "minecraft:pig",
        "entity:minecraft:player",
    ] {
        assert_eq!(bad.parse::<Thing>().unwrap_err().code(), ErrorCode::InvalidArgument, "{bad}");
    }
    let hint = "entity:minecraft:player".parse::<Thing>().unwrap_err().hint(Language::En);
    assert!(hint.contains("players"), "{hint}");
}

#[test]
fn looks_have_limits() {
    let read =
        |kind: &str, value: Value| serde_json::from_value::<Track>(track(kind, json!({}), value)).is_ok();
    let fog = |start: f64, end: f64| read("fog", json!({"start": start, "end": end}));
    assert!(fog(0.0, 0.5) && fog(4000.0, 4096.0));
    assert!(!fog(-0.1, 5.0) && !fog(5.0, 5.0) && !fog(6.0, 5.0) && !fog(0.0, 4096.5));
    for kind in ["fog_color", "sky_color"] {
        let color = |red: f64, blue: f64| read(kind, json!({"red": red, "green": 9.5, "blue": blue}));
        assert!(color(0.0, 255.0) && !color(-0.1, 0.0) && !color(0.0, 255.1));
    }
    let weather = |rain: f64, thunder: f64| read("weather", json!({"rain": rain, "thunder": thunder}));
    assert!(weather(0.0, 1.0) && !weather(1.1, 0.0) && !weather(0.0, -0.1));
    let bright = |value: f64| read("night_vision", json!(value));
    assert!(bright(0.0) && bright(1.0) && !bright(1.1) && !bright(-0.1));
    // A slope may be anything.
    let slope = KeyframeValue::Color { red: -900.0, green: 0.0, blue: 900.0 };
    assert!(slope.fits_tangent(TrackKind::FogColor) && !slope.fits(TrackKind::FogColor));
}
