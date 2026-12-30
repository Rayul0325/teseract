//! State names and allowed changes, compared with lists copied from the spec.
#![allow(clippy::unwrap_used)]

use std::fmt::Debug;

use serde::{Serialize, de::DeserializeOwned};
use teseract_core::*;

/// The names in `spec` must be exactly the names the type writes and reads, in the same order.
fn same_names<T>(all: &[T], names: &[&str], spec: &[&str])
where
    T: Serialize + DeserializeOwned + PartialEq + Debug + Copy + ToString + std::str::FromStr,
{
    assert_eq!(names, spec);
    assert_eq!(all.len(), spec.len());
    for (value, name) in all.iter().zip(spec) {
        assert_eq!(serde_json::to_value(value).unwrap(), serde_json::json!(name));
        assert_eq!(serde_json::from_value::<T>(serde_json::json!(name)).unwrap(), *value);
        assert_eq!(value.to_string(), *name);
        assert_eq!(name.parse::<T>().ok(), Some(*value));
    }
    assert!(serde_json::from_str::<T>("\"no_such_name\"").is_err());
    assert!("no_such_name".parse::<T>().is_err());
}

macro_rules! same {
    ($type:ident, $spec:expr) => {
        same_names($type::ALL, $type::NAMES, &$spec)
    };
}

#[test]
fn names_match_the_spec() {
    // Section 4
    same!(WorldKind, ["singleplayer", "multiplayer"]);
    same!(RecordingState, ["recording", "paused", "finished", "recovered", "cancelled"]);
    // Section 5
    same!(EntityKind, ["player", "mob", "other"]);
    // Section 6.3
    same!(
        TrackKind,
        [
            "camera",
            "fov",
            "roll",
            "speed",
            "time_of_day",
            "timelapse",
            "track_entity",
            "orbit",
            "camera_shake",
            "fog",
            "fog_color",
            "sky_color",
            "weather",
            "night_vision"
        ]
    );
    same!(Interpolation, ["smooth", "linear", "hermite", "hold"]);
    same!(Anchor, ["head", "body", "root"]);
    same!(Falls, ["by_biome", "rain", "snow"]);
    // Section 10
    same!(ClientRole, ["main", "worker"]);
    same!(WorkerState, ["starting", "ready", "busy", "stopping"]);
    // Section 12
    same!(DrawnBy, ["main", "worker"]);
    same!(ExportState, ["queued", "running", "paused", "failed", "done", "cancelled"]);
    same!(PauseReason, ["taken_over", "requested"]);
    same!(ExportFormat, ["mp4_h264", "mp4_h265", "png_sequence"]);
    // Section 15.1
    same!(CameraExportFormat, ["json", "ae_jsx", "blender_glb"]);
    same!(ToolLevel, ["view", "full"]);
    same!(Surface, ["mcp", "cli", "api", "editor"]);
    // Section 16
    same!(LanguageSetting, ["auto", "ko", "en"]);
    same!(CompositionLines, ["none", "thirds", "center", "both"]);
    same!(FrameLines, ["none", "16:9", "9:16", "1:1", "4:5", "4:3", "2.39:1"]);
}

/// Checks every pair of states: the ones in `allowed` pass and all others are refused.
fn only_these<T: Copy + PartialEq + Debug>(all: &[T], can: impl Fn(T, T) -> bool, allowed: &[(T, &[T])]) {
    assert_eq!(all.len(), allowed.len());
    for &from in all {
        let next = allowed.iter().find(|(state, _)| *state == from).unwrap().1;
        for &to in all {
            assert_eq!(can(from, to), next.contains(&to), "{from:?} -> {to:?}");
        }
    }
}

#[test]
fn recording_changes() {
    use RecordingState::*;
    only_these(
        RecordingState::ALL,
        RecordingState::can_become,
        &[
            (Recording, &[Paused, Finished, Cancelled, Recovered]),
            (Paused, &[Recording, Finished, Cancelled, Recovered]),
            (Finished, &[]),
            (Recovered, &[]),
            (Cancelled, &[Finished]),
        ],
    );
}

#[test]
fn export_changes() {
    use ExportState::*;
    only_these(
        ExportState::ALL,
        ExportState::can_become,
        &[
            (Queued, &[Running, Paused, Cancelled]),
            (Running, &[Paused, Done, Failed, Cancelled]),
            (Paused, &[Queued, Cancelled]),
            (Failed, &[Queued, Cancelled]),
            (Done, &[]),
            (Cancelled, &[]),
        ],
    );
}

#[test]
fn pause_reason_goes_only_with_paused() {
    for &state in ExportState::ALL {
        let paused = state == ExportState::Paused;
        assert_eq!(state.fits_pause_reason(None), !paused);
        for &reason in PauseReason::ALL {
            assert_eq!(state.fits_pause_reason(Some(reason)), paused);
        }
    }
    assert!(PauseReason::TakenOver.resumes_on_release());
    assert!(!PauseReason::Requested.resumes_on_release());
}

#[test]
fn worker_changes() {
    use WorkerState::*;
    only_these(
        WorkerState::ALL,
        WorkerState::can_become,
        &[
            (Starting, &[Ready, Stopping]),
            (Ready, &[Busy, Stopping]),
            (Busy, &[Ready, Stopping]),
            (Stopping, &[]),
        ],
    );
}

fn turn(holder: &str, taken_back: bool) -> Turn {
    Turn {
        turn_id: Some(TurnId::random()),
        holder: holder.parse().unwrap(),
        since: "2026-12-24T01:02:03Z".parse().unwrap(),
        taken_back,
        connected: false,
    }
}

#[test]
fn turn_changes() {
    let check = |from: Turn, to: &str| from.check_handover(&to.parse().unwrap()).map_err(|e| e.code());
    // Anyone may take a free scene, and a person is never refused.
    for to in ["none", "human", "ai:a"] {
        assert_eq!(check(turn("none", false), to), Ok(()));
    }
    for from in ["none", "human", "ai:a"] {
        assert_eq!(check(turn(from, false), "human"), Ok(()));
        assert_eq!(check(turn(from, false), "none"), Ok(()));
    }
    // An AI takes the scene from a person at once, unless the person took it back.
    assert_eq!(check(turn("human", false), "ai:a"), Ok(()));
    assert_eq!(check(turn("human", true), "ai:a"), Err(ErrorCode::TakenOver));
    assert_eq!(check(turn("human", true), "human"), Ok(()));
    assert_eq!(check(turn("human", true), "none"), Ok(()));
    // AIs never take from each other. Asking again for one's own turn is fine.
    assert_eq!(check(turn("ai:a", false), "ai:a"), Ok(()));
    assert_eq!(check(turn("ai:a", false), "ai:a-2"), Err(ErrorCode::TurnHeld));
    assert_eq!(check(turn("ai:a", false), "ai:A"), Err(ErrorCode::TurnHeld));

    let refusal = turn("ai:claude-code", false).check_handover(&"ai:cli".parse().unwrap()).unwrap_err();
    assert!(refusal.message(Language::En).contains("claude-code"));
    let refusal = turn("human", true).check_handover(&"ai:cli".parse().unwrap()).unwrap_err();
    // The exact time stays available as data.
    assert_eq!(refusal, Error::TakenOver { since: "2026-12-24T01:02:03Z".parse().unwrap() });
}

#[test]
fn turn_holder_text() {
    let ai = AiName::new("claude-code").unwrap();
    for (holder, text) in [
        (TurnHolder::None, "none"),
        (TurnHolder::Human, "human"),
        (TurnHolder::Ai(ai.clone()), "ai:claude-code"),
    ] {
        assert_eq!(serde_json::to_value(&holder).unwrap(), text);
        assert_eq!(serde_json::from_value::<TurnHolder>(text.into()).unwrap(), holder);
    }
    assert_eq!(serde_json::to_value(Actor::Ai(ai.clone())).unwrap(), "ai:claude-code");
    assert_eq!(serde_json::from_value::<Actor>("human".into()).unwrap(), Actor::Human);
    assert_eq!(TurnHolder::from(Actor::Ai(ai.clone())), TurnHolder::Ai(ai));
    for bad in ["", "ai:", "ai: ", "ai", "claude-code", "Human", "ai:a\nb"] {
        assert!(serde_json::from_value::<TurnHolder>(bad.into()).is_err(), "{bad:?}");
        assert!(serde_json::from_value::<Actor>(bad.into()).is_err(), "{bad:?}");
    }
    assert!(serde_json::from_value::<Actor>("none".into()).is_err());
    assert_eq!("ai:이름: 둘".parse::<TurnHolder>().unwrap().to_string(), "ai:이름: 둘");
}
