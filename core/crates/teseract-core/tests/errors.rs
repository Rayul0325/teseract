//! Error codes and texts, compared with the table in spec 15.2.
#![allow(clippy::unwrap_used)]

use std::time::{Duration, SystemTime};

use serde_json::json;
use teseract_core::*;

const SPEC_CODES: [&str; 21] = [
    "not_found",
    "invalid_argument",
    "in_use",
    "unsupported",
    "unauthorized",
    "turn_required",
    "turn_held",
    "taken_over",
    "no_client",
    "not_in_world",
    "client_busy",
    "version_mismatch",
    "no_game_profile",
    "not_enough_memory",
    "recording_active",
    "not_recording",
    "ffmpeg_unavailable",
    "export_failed",
    "disk_full",
    "core_outdated",
    "internal",
];

/// At least one error of every code, in the order of the spec table.
fn samples() -> Vec<Error> {
    let text = || Text::new("그림이 너무 커요.", "The picture is too big.");
    let mut all: Vec<Error> =
        Item::ALL.iter().map(|&what| Error::NotFound { what, id: "42".into() }).collect();
    all.extend([
        Error::FolderMissing { folder: "D:/recordings".into() },
        Error::invalid(text(), Text::new("더 작게 해 주세요.", "Make it smaller.")),
        Error::InUse { name: "Intro".into() },
        Error::Unsupported {
            problem: text(), fix: Text::new("더 작게 해 주세요.", "Make it smaller.")
        },
        Error::Unauthorized,
        Error::TurnRequired,
        Error::TurnHeld { holder: AiName::new("claude-code").unwrap() },
        Error::TakenOver { since: "2026-12-24T01:02:03Z".parse().unwrap() },
        Error::NoClient,
        Error::NotInWorld,
        Error::ClientBusy(BusyReason::WatchingReplay),
        Error::ClientBusy(BusyReason::WorkersBusy),
        Error::VersionMismatch { recorded: "26.4.1".into(), needed: "26.4".into() },
        Error::NoGameProfile,
        Error::NotEnoughMemory { needed_gb: 4.0, free_gb: 1.25 },
        Error::WorkerMemoryFull { has_gb: 4.0, needs_gb: 6.0 },
        Error::RecordingActive { name: "Intro".into() },
        Error::NotRecording,
        Error::FfmpegUnavailable,
        Error::ExportFailed { problem: text() },
        Error::ExportImpossible {
            problem: text(), fix: Text::new("더 작게 해 주세요.", "Make it smaller.")
        },
        Error::DiskFull { folder: "D:/exports".into() },
        Error::CoreOutdated { running: "0.1.0".into(), installed: "0.2.0".into() },
        Error::WorkerFailed { problem: text() },
        Error::internal("lock poisoned"),
    ]);
    all
}

fn is_korean(text: &str) -> bool {
    text.chars().any(|c| ('가'..='힣').contains(&c))
}

#[test]
fn codes_match_the_spec() {
    assert_eq!(ErrorCode::NAMES, SPEC_CODES);
    let mut codes: Vec<_> = samples().iter().map(|e| e.code()).collect();
    codes.dedup();
    assert_eq!(codes, ErrorCode::ALL);
    for (code, name) in ErrorCode::ALL.iter().zip(SPEC_CODES) {
        assert_eq!(serde_json::to_value(code).unwrap(), name);
        assert_eq!(serde_json::from_value::<ErrorCode>(name.into()).unwrap(), *code);
    }
}

#[test]
fn every_error_says_what_happened_and_what_to_do_in_both_languages() {
    for error in samples() {
        for lang in [Language::Ko, Language::En] {
            let ErrorBody { error: code, message, hint } = error.body(lang);
            assert_eq!(code, error.code());
            for text in [&message, &hint] {
                assert_eq!(is_korean(text), lang == Language::Ko, "{code}: {text}");
                assert!(text.ends_with(['.', ')']), "{code}: {text}");
                assert!(!text.contains(['{', '}']), "{code}: {text}");
            }
            assert_ne!(message, hint);
        }
    }
}

#[test]
fn body_has_exactly_the_three_fields() {
    let body = Error::NoGameProfile.body(Language::Ko);
    let json = serde_json::to_value(&body).unwrap();
    assert_eq!(
        json,
        serde_json::json!({
            "error": "no_game_profile",
            "message": body.message,
            "hint": "마크를 Teseract와 함께 한 번 켜 주세요."
        })
    );
    assert_eq!(serde_json::from_value::<ErrorBody>(json).unwrap(), body);
}

#[test]
fn texts_carry_their_details() {
    let has = |error: Error, details: &[&str]| {
        for lang in [Language::Ko, Language::En] {
            let all = format!("{} {}", error.message(lang), error.hint(lang));
            for detail in details {
                assert!(all.contains(detail), "{detail} missing in: {all}");
            }
        }
    };
    let version = Error::VersionMismatch { recorded: "26.4.1".into(), needed: "26.4".into() };
    // The sentence the spec gives in section 7.
    assert_eq!(
        format!("{} {}", version.message(Language::Ko), version.hint(Language::Ko)),
        "이 녹화본은 26.4.1에서 찍었어요. 다시 틀려면 26.4용 Teseract가 필요해요."
    );
    has(version, &["26.4.1"]);
    has(Error::TurnHeld { holder: AiName::new("claude-code-2").unwrap() }, &["claude-code-2", "scene_copy"]);
    has(Error::TurnRequired, &["turn_take"]);
    has(Error::ClientBusy(BusyReason::WorkersBusy), &["worker_max"]);
    has(Error::NotEnoughMemory { needed_gb: 4.0, free_gb: 1.25 }, &["4.0", "1.2", "worker_memory_gb"]);
    has(Error::WorkerMemoryFull { has_gb: 4.0, needs_gb: 6.0 }, &["4", "6", "worker_memory_gb"]);
    has(Error::FolderMissing { folder: "D:/recordings".into() }, &["D:/recordings"]);
    has(Error::DiskFull { folder: "D:/exports".into() }, &["D:/exports"]);
    has(Error::CoreOutdated { running: "0.1.0".into(), installed: "0.2.0".into() }, &["0.1.0", "0.2.0"]);
    has(Error::FfmpegUnavailable, &["ffmpeg_path"]);
    has(Error::Unauthorized, &["X-Teseract-Key"]);
}

#[test]
fn taken_over_says_how_long_ago() {
    for (seconds, ko, en) in [
        (0, "방금", "just now"),
        (30, "방금", "just now"),
        (90, "1분 전에", "1 minute ago"),
        (200, "3분 전에", "3 minutes ago"),
        (3_700, "1시간 전에", "1 hour ago"),
        (3 * 3_600 + 60, "3시간 전에", "3 hours ago"),
        (25 * 3_600, "1일 전에", "1 day ago"),
        (49 * 3_600, "2일 전에", "2 days ago"),
    ] {
        let error = Error::TakenOver { since: (SystemTime::now() - Duration::from_secs(seconds)).into() };
        assert_eq!(error.message(Language::Ko), format!("사람이 {ko} 이 장면을 되찾아 갔어요."));
        assert_eq!(error.message(Language::En), format!("A person took this scene back {en}."));
    }
}

const ID: &str = "00000000-0000-4000-8000-000000000001";

/// Wrong track settings, the setting the message must name, and what the hint must say it may be.
fn wrong_track_settings() -> Vec<(Error, &'static str, &'static str)> {
    use TrackKind::*;
    [
        (TrackEntity, json!(null), "target_uuid", "uuid"),
        (TrackEntity, json!({"target_uuid": "zombie", "anchor": "head"}), "target_uuid", "uuid"),
        (TrackEntity, json!({"target_uuid": ID}), "anchor", "head, body, root"),
        (TrackEntity, json!({"target_uuid": ID, "anchor": "nose"}), "anchor", "head, body, root"),
        (
            TrackEntity,
            json!({"target_uuid": ID, "anchor": "head", "follow_rotation": "yes"}),
            "follow_rotation",
            "true",
        ),
        (
            TrackEntity,
            json!({"target_uuid": ID, "anchr": "head"}),
            "anchr",
            "target_uuid, anchor, follow_rotation, follow_pitch",
        ),
        (
            TrackEntity,
            json!({"target_uuid": ID, "anchor": "head", "follow_pitch": 1}),
            "follow_pitch",
            "true",
        ),
        (Weather, json!({"falls": "ash"}), "falls", "by_biome, rain, snow"),
        (Weather, json!({"fall": "rain"}), "fall", "falls"),
        (Fog, json!({"start": 1}), "start", "settings"),
        (Orbit, json!({}), "center", "target_uuid"),
        (Orbit, json!({"center": [0, 0, 0], "target_uuid": ID}), "center", "target_uuid"),
        (Orbit, json!({"center": [0, 0]}), "center", "[x, y, z]"),
        (Orbit, json!({"center": [0, 0, 0], "start_angle": "north"}), "start_angle", "90"),
        (Orbit, json!({"center": [0, 0, 0], "seed": 1}), "seed", "center, target_uuid, start_angle"),
        (CameraShake, json!({}), "seed", "4294967295"),
        (CameraShake, json!({"seed": -1}), "seed", "4294967295"),
        (CameraShake, json!({"seed": 1.5}), "seed", "4294967295"),
        (CameraShake, json!([1]), "settings", "seed"),
        (Fov, json!({"seed": 1}), "fov", "settings"),
        (Fov, json!("x"), "fov", "settings"),
    ]
    .into_iter()
    .map(|(kind, settings, names, may_be)| (TrackSettings::new(kind, settings).unwrap_err(), names, may_be))
    .collect()
}

#[test]
fn wrong_track_settings_are_named() {
    for (error, names, may_be) in wrong_track_settings() {
        assert_eq!(error.code(), ErrorCode::InvalidArgument);
        for lang in [Language::Ko, Language::En] {
            let ErrorBody { message, hint, .. } = error.body(lang);
            assert!(message.contains(names), "{names} missing in: {message}");
            assert!(hint.contains(may_be), "{may_be} missing in: {hint}");
        }
    }
}

#[test]
fn no_developer_words_reach_the_user() {
    let mut errors = samples();
    errors.extend(wrong_track_settings().into_iter().map(|(error, ..)| error));
    errors.extend([
        "x".parse::<SceneId>().unwrap_err(),
        "x".parse::<Thing>().unwrap_err(),
        "entity:minecraft:player".parse::<Thing>().unwrap_err(),
        KeyframeValue::Fog { start: 9.0, end: 9.0 }.check_limits(TrackKind::Fog).unwrap_err(),
        KeyframeValue::Color { red: 256.0, green: 0.0, blue: 0.0 }
            .check_limits(TrackKind::SkyColor)
            .unwrap_err(),
        KeyframeValue::Weather { rain: 0.0, thunder: -0.1 }.check_limits(TrackKind::Weather).unwrap_err(),
        KeyframeValue::Number(1.1).check_limits(TrackKind::NightVision).unwrap_err(),
        KeyframeValue::Number(-1.0).check_limits(TrackKind::Speed).unwrap_err(),
        "x".parse::<Color>().unwrap_err(),
        "x".parse::<Timestamp>().unwrap_err(),
        "x".parse::<TrackKind>().unwrap_err(),
        "x".parse::<TurnHolder>().unwrap_err(),
        "x".parse::<Actor>().unwrap_err(),
        AiName::new("").unwrap_err(),
        Handlers::new().register("x", ()).unwrap_err(),
    ]);
    for settings in [
        ExportSettings { width: 0, ..Default::default() },
        ExportSettings { height: 1081, ..Default::default() },
        ExportSettings { fps: f64::NAN, ..Default::default() },
        ExportSettings { bitrate_mbps: Some(0.0), ..Default::default() },
    ] {
        errors.push(settings.check().unwrap_err());
    }
    for error in errors {
        for lang in [Language::Ko, Language::En] {
            let ErrorBody { message, hint, .. } = error.body(lang);
            for text in [message, hint] {
                assert_eq!(is_korean(&text), lang == Language::Ko, "{text}");
                for word in [
                    "expected",
                    "invalid",
                    "missing field",
                    "unknown",
                    "variant",
                    "at line",
                    "column",
                    "did not match",
                    "struct",
                    "parsing",
                    "u32",
                    "f64",
                    "sequence",
                    "integer",
                    "string",
                    "boolean",
                    "NaN",
                    "null",
                    "Error",
                ] {
                    assert!(!text.contains(word), "{word:?} in: {text}");
                }
            }
        }
    }
}

#[test]
fn what_a_game_could_not_show_is_told_in_words() {
    let id = "00000000-0000-4000-8000-000000000001";
    let told = |names: &[&str], lang| {
        not_shown(&names.iter().map(|name| (*name).to_owned()).collect::<Vec<_>>(), lang)
    };
    for lang in [Language::Ko, Language::En] {
        assert_eq!(told(&[], lang), None);
        assert_eq!(told(&["something_new", "block:<script>"], lang), None);
        let all =
            told(&["fog", "sky_color", "block:minecraft:grss", &format!("nametag:{id}")], lang).unwrap();
        assert_eq!(is_korean(&all), lang == Language::Ko);
        assert!(all.contains("minecraft:grss") && all.contains(id) && all.contains("sky_color"), "{all}");
        // People do not see the names of tracks and settings.
        assert!(!without_names(&all).contains('_'), "{all}");
        let hidden = told(&["players", "show_chat"], lang).unwrap();
        assert!(!hidden.contains("셰이더") && !hidden.contains("shader"), "{hidden}");
        for name in TrackKind::ALL.iter().filter(|kind| kind.is_look()).map(|kind| kind.as_str()) {
            assert!(told(&[name], lang).is_some(), "{name}");
        }
    }
    let export = serde_json::to_value(ExportSettings::default()).unwrap();
    let parts = export.as_object().unwrap().keys().filter(|name| name.starts_with("show_"));
    // The first three were there from the beginning, and every game can do them.
    let new = parts.filter(|name| !["show_hud", "show_hand", "show_nametags"].contains(&name.as_str()));
    assert_eq!(new.filter(|name| told(&[name], Language::En).is_some()).count(), 6);
    let many: Vec<String> = (0..12).map(|i| format!("block:a:b{i}")).collect();
    assert!(not_shown(&many, Language::En).unwrap().contains("and 4 more"));
}

#[test]
fn what_is_missing_on_pictures_is_told_in_words() {
    for lang in [Language::Ko, Language::En] {
        assert_eq!(land_not_recorded(Moments::Scene(&[], None), 12, lang), None);
        assert_eq!(did_not_come(Moments::Ticks(&[]), lang), None);
        let land = land_not_recorded(Moments::Scene(&[0.0, 0.25], Some(0.6)), 12, lang).unwrap();
        assert!(land.contains("0, 0.25") && land.contains("0.6") && land.contains("12"), "{land}");
        let many = did_not_come(Moments::Scene(&[1.0; 11], None), lang).unwrap();
        assert!(many.contains(if lang == Language::Ko { "외 3곳" } else { "and 3 more" }), "{many}");
        let ticks = land_not_recorded(Moments::Ticks(&[3, 5]), 12, lang).unwrap();
        assert!(ticks.contains("3, 5") && !ticks.contains("scene"), "{ticks}");
        for text in [land, many, ticks, land_not_recorded_in_video("0:00", 7, lang)] {
            assert_eq!(is_korean(&text), lang == Language::Ko);
            assert!(!without_names(&text).contains('_'), "{text}");
        }
    }
}

#[test]
fn internal_detail_is_for_logs_only() {
    let error = Error::internal("lock poisoned");
    assert!(error.to_string().contains("lock poisoned"));
    for lang in [Language::Ko, Language::En] {
        assert!(!error.message(lang).contains("lock poisoned"));
        assert!(!error.hint(lang).contains("lock poisoned"));
    }
}

#[test]
fn language_follows_the_setting_then_the_computer() {
    use LanguageSetting::{Auto, En, Ko};
    for (setting, computer, expected) in [
        (Ko, Some("en_US.UTF-8"), Language::Ko),
        (En, Some("ko-KR"), Language::En),
        (Auto, Some("ko"), Language::Ko),
        (Auto, Some("ko-KR"), Language::Ko),
        (Auto, Some("ko_KR.UTF-8"), Language::Ko),
        (Auto, Some("KO-kr"), Language::Ko),
        (Auto, Some("kok-IN"), Language::En),
        (Auto, Some("en-US"), Language::En),
        (Auto, Some("ja-JP"), Language::En),
        (Auto, Some(""), Language::En),
        (Auto, None, Language::En),
    ] {
        assert_eq!(setting.resolve(computer), expected, "{setting} {computer:?}");
    }
}

#[test]
fn people_hear_no_names_of_tools_and_no_ids() {
    for error in samples() {
        for lang in [Language::Ko, Language::En] {
            let body = error.plain_body(lang);
            assert_eq!(body.error, error.code());
            for text in [body.message, body.hint] {
                assert!(!text.contains('_'), "{text}");
                assert!(!text.contains("  ") && !text.contains(" ."), "{text}");
            }
        }
    }
    let id = "0b51e4c2-0000-4000-8000-000000000001";
    let said =
        Error::ExportFailed { problem: Text::new("문제.", "Trouble.") }.body(Language::Ko).for_people();
    assert_eq!(said.hint, "이어서 내보내기를 하면 이미 내보낸 부분은 살리고 나머지만 내보내요.");
    let gone = Error::NotFound { what: Item::Keyframe, id: id.to_owned() }.plain_body(Language::Ko);
    assert!(!gone.message.contains(id) && gone.message.contains("키프레임"), "{}", gone.message);
}
