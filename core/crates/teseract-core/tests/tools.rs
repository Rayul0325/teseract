//! The tool table, compared with the table in spec 15.1.
#![allow(clippy::unwrap_used)]

use std::collections::BTreeSet;

use serde_json::Value;
use teseract_core::*;

/// Copied from spec 15.1: group, tool, needs the turn, arguments.
/// `?` marks an argument that can be left out. The spec lists only the main arguments; the ones it
/// leaves to the reader (the owning scene or recording, the item itself, `cursor`) are after `|`.
const SPEC_TOOLS: &[(&str, &str, bool, &str)] = &[
    ("status", "status", false, ""),
    ("recording", "recording_start", false, "client_id? name?"),
    ("recording", "recording_pause", false, "client_id?"),
    ("recording", "recording_resume", false, "client_id?"),
    ("recording", "recording_stop", false, "client_id?"),
    ("recording", "recording_cancel", false, "client_id?"),
    ("recording", "marker_add", false, "client_id? label? color?"),
    ("recordings", "recordings_list", false, "| cursor?"),
    ("recordings", "recording_info", false, "recording_id"),
    ("recordings", "recording_import", false, "path name?"),
    ("recordings", "import_status", false, "recording_id?"),
    ("recordings", "import_cancel", false, "| recording_id"),
    ("recordings", "recording_rename", false, "name | recording_id"),
    ("recordings", "recording_delete", false, "| recording_id"),
    ("recordings", "marker_insert", false, "recording_id tick label? color?"),
    ("recordings", "marker_update", false, "marker_id label? color? | recording_id"),
    ("recordings", "marker_remove", false, "| recording_id marker_id"),
    ("summary", "summary_at", false, "recording_id tick"),
    ("summary", "summary_entity_path", false, "uuid from_tick to_tick step? | recording_id"),
    ("summary", "summary_entities_in_range", false, "from_tick to_tick near_uuid? radius? | recording_id"),
    ("summary", "summary_block_changes", false, "from_tick to_tick near? radius? cursor? | recording_id"),
    ("summary", "markers_list", false, "| recording_id cursor?"),
    ("scenes", "scenes_list", false, "recording_id | cursor?"),
    ("scenes", "scene_get", false, "scene_id"),
    ("scenes", "scene_create", false, "recording_id name? start_tick?"),
    ("scenes", "scene_copy", false, "scene_id name?"),
    ("scenes", "scene_rename", true, "| scene_id name"),
    ("scenes", "scene_set_range", true, "start_tick? in_point? out_point? | scene_id"),
    ("scenes", "scene_set_export_settings", true, "| scene_id settings"),
    ("scenes", "scene_set_visible", true, "visible | scene_id"),
    ("scenes", "scene_delete", true, "| scene_id"),
    ("turn", "turn_take", false, "scene_id"),
    ("turn", "turn_release", false, "| scene_id"),
    ("turn", "turn_status", false, "| scene_id"),
    ("tracks", "track_add", true, "kind settings? | scene_id name? color?"),
    ("tracks", "track_update", true, "name? color? order? enabled? settings? | scene_id track_id"),
    ("tracks", "track_remove", true, "| scene_id track_id"),
    (
        "keyframes",
        "keyframe_set",
        true,
        "track_id t value interpolation? tangent_in? tangent_out? reach_in? reach_out? pace_in? pace_out? | scene_id keyframe_id?",
    ),
    ("keyframes", "keyframe_remove", true, "| scene_id keyframe_id"),
    ("keyframes", "keyframes_set_bulk", true, "| scene_id keyframes"),
    ("keyframes", "keyframes_stretch", true, "keyframe_ids pivot factor | scene_id"),
    ("keyframes", "keyframes_ease", true, "keyframe_ids shape | scene_id"),
    ("keyframes", "keyframes_one_speed", true, "keyframe_ids | scene_id"),
    ("undo", "undo", true, "| scene_id"),
    ("undo", "redo", true, "| scene_id"),
    ("undo", "undo_ai_turn", true, "turn_id? | scene_id"),
    ("camera", "camera_at", false, "scene_id t"),
    ("preview", "scout_frames", false, "recording_id views width? height?"),
    ("preview", "scout_sight", false, "recording_id checks"),
    ("preview", "preview_frames", false, "scene_id t width? height?"),
    ("export", "export_start", false, "scene_ids settings?"),
    ("export", "export_status", false, "job_id?"),
    ("export", "export_pause", false, "| job_id"),
    ("export", "export_resume", false, "| job_id"),
    ("export", "export_cancel", false, "| job_id"),
    ("export", "exports_list", false, "| cursor?"),
    ("export", "export_delete", false, "| job_id"),
    ("camera_export", "camera_export", false, "scene_id formats"),
    ("trash", "trash_list", false, "| cursor?"),
    ("trash", "trash_restore", false, "item_id"),
    ("trash", "trash_empty", false, ""),
    ("settings", "settings_get", false, ""),
    ("settings", "settings_set", false, "key value"),
];

/// The tools that only read. Everything else changes something.
const VIEW: &[&str] = &[
    "status",
    "recordings_list",
    "recording_info",
    "summary_at",
    "summary_entity_path",
    "summary_entities_in_range",
    "summary_block_changes",
    "markers_list",
    "scenes_list",
    "scene_get",
    "turn_status",
    "camera_at",
    "scout_frames",
    "scout_sight",
    "preview_frames",
    "export_status",
    "exports_list",
    "import_status",
    "trash_list",
    "settings_get",
];

/// The tools that take away or replace what `undo` does not bring back. AI programs may ask their user first.
const LOSES: &[&str] = &[
    "recording_cancel",
    "recording_rename",
    "import_cancel",
    "recording_delete",
    "marker_update",
    "marker_remove",
    "scene_delete",
    "export_cancel",
    "export_delete",
    "trash_empty",
    "settings_set",
];

/// The tools that can reach the internet (skins for the hidden games, ffmpeg) or start a program somebody names.
const REACHES_OUT: &[&str] =
    &["scout_frames", "scout_sight", "preview_frames", "export_start", "export_resume", "settings_set"];

#[test]
fn hints_are_true() {
    for tool in TOOLS {
        assert_eq!(tool.destructive, LOSES.contains(&tool.name), "{}", tool.name);
        assert_eq!(tool.open_world, REACHES_OUT.contains(&tool.name), "{}", tool.name);
        assert!(!(tool.destructive && tool.level == ToolLevel::View), "{}", tool.name);
    }
    assert!(LOSES.iter().chain(REACHES_OUT).all(|name| tool(name).is_some()));
}

#[test]
fn table_matches_the_spec() {
    let ours: Vec<_> = TOOLS.iter().map(|t| (t.group.as_str(), t.name, t.needs_turn)).collect();
    let spec: Vec<_> = SPEC_TOOLS.iter().map(|t| (t.0, t.1, t.2)).collect();
    assert_eq!(ours, spec);
    for (_, name, _, args) in SPEC_TOOLS {
        let ours: BTreeSet<String> = tool(name)
            .unwrap()
            .args
            .iter()
            .map(|a| format!("{}{}", a.name, if a.required { "" } else { "?" }))
            .collect();
        let spec: BTreeSet<String> =
            args.split_whitespace().filter(|a| *a != "|").map(str::to_owned).collect();
        assert_eq!(ours, spec, "{name}");
    }
}

#[test]
fn levels_and_surfaces() {
    for tool in TOOLS {
        let view = VIEW.contains(&tool.name);
        assert_eq!(tool.level == ToolLevel::View, view, "{}", tool.name);
        assert!(!(view && tool.needs_turn), "{}", tool.name);
        if tool.name == "trash_empty" {
            assert_eq!(tool.surfaces, [Surface::Cli, Surface::Editor]);
            assert!(tool.asks_first);
        } else {
            assert!(!tool.asks_first, "{}", tool.name);
            assert_eq!(tool.surfaces, Surface::ALL, "{}", tool.name);
        }
    }
    assert!(VIEW.iter().all(|name| tool(name).is_some()));
    assert!(tool("no_such_tool").is_none());
}

#[test]
fn descriptions_in_both_languages() {
    let korean = |text: &str| text.chars().any(|c| ('가'..='힣').contains(&c));
    let mut seen = BTreeSet::new();
    for tool in TOOLS {
        let texts = std::iter::once(&tool.description).chain(tool.args.iter().map(|a| &a.description));
        for text in texts {
            assert!(korean(text.get(Language::Ko)), "{}: {text:?}", tool.name);
            assert!(!korean(text.get(Language::En)), "{}: {text:?}", tool.name);
            assert!(!text.get(Language::En).is_empty(), "{}", tool.name);
        }
        assert!(seen.insert(tool.description.en), "{} shares its description", tool.name);
    }
}

#[test]
fn schemas_are_plain_objects() {
    for tool in TOOLS {
        for lang in [Language::Ko, Language::En] {
            let schema = tool.input_schema(lang);
            assert_eq!(schema["type"], "object");
            assert_eq!(schema["additionalProperties"], false);
            // Some AI services refuse these at the top of a tool schema.
            for word in ["oneOf", "anyOf", "allOf"] {
                assert!(schema.get(word).is_none(), "{}", tool.name);
            }
            let properties = schema["properties"].as_object().unwrap();
            assert_eq!(properties.len(), tool.args.len(), "{} repeats an argument", tool.name);
            for arg in tool.args {
                assert_eq!(properties[arg.name]["description"], arg.description.get(lang));
                assert!(
                    properties[arg.name].get("type").is_some() || properties[arg.name].get("anyOf").is_some()
                );
            }
            let required: Vec<_> = tool.args.iter().filter(|a| a.required).map(|a| a.name).collect();
            assert_eq!(schema["required"], serde_json::json!(required));
        }
    }
}

fn property(tool_name: &str, arg: &str) -> Value {
    tool(tool_name).unwrap().input_schema(Language::En)["properties"][arg].clone()
}

#[test]
fn schemas_offer_the_same_choices_as_the_types() {
    assert_eq!(property("track_add", "kind")["enum"], serde_json::json!(TrackKind::NAMES));
    assert_eq!(property("keyframe_set", "interpolation")["enum"], serde_json::json!(Interpolation::NAMES));
    assert_eq!(
        property("camera_export", "formats")["items"]["enum"],
        serde_json::json!(CameraExportFormat::NAMES)
    );
    assert_eq!(property("settings_set", "key")["enum"], serde_json::json!(Settings::KEYS));

    let keys = |value: &Value| value.as_object().unwrap().keys().cloned().collect::<BTreeSet<_>>();
    let export = serde_json::to_value(ExportSettings::default()).unwrap();
    for name in ["export_start", "scene_set_export_settings"] {
        let schema = property(name, "settings");
        assert_eq!(keys(&schema["properties"]), keys(&export));
        assert_eq!(schema["properties"]["format"]["enum"], serde_json::json!(ExportFormat::NAMES));
    }

    let uuid = "00000000-0000-4000-8000-000000000001";
    let mut track_keys = BTreeSet::new();
    for (kind, settings) in [
        (
            TrackKind::TrackEntity,
            serde_json::json!({"target_uuid": uuid, "anchor": "head", "follow_pitch": false}),
        ),
        (TrackKind::Weather, serde_json::json!({})),
        (TrackKind::Orbit, serde_json::json!({"target_uuid": uuid})),
        (TrackKind::Orbit, serde_json::json!({"center": [0, 0, 0]})),
        (TrackKind::CameraShake, serde_json::json!({"seed": 1})),
    ] {
        track_keys.extend(keys(&TrackSettings::new(kind, settings).unwrap().to_json()));
    }
    for name in ["track_add", "track_update"] {
        assert_eq!(keys(&property(name, "settings")["properties"]), track_keys);
    }

    let one = property("keyframes_set_bulk", "keyframes")["items"].clone();
    let single: BTreeSet<_> = tool("keyframe_set")
        .unwrap()
        .args
        .iter()
        .map(|a| a.name.to_owned())
        .filter(|n| n != "scene_id")
        .collect();
    assert_eq!(keys(&one["properties"]), single);
    assert_eq!(one["required"], serde_json::json!(["track_id", "t", "value"]));
}

#[test]
fn value_limits_are_in_the_schema() {
    let numbers = |schema: &Value| -> Vec<Value> {
        schema["anyOf"].as_array().unwrap().iter().filter(|s| s["type"] == "number").cloned().collect()
    };
    let bulk = property("keyframes_set_bulk", "keyframes")["items"]["properties"].clone();
    let single = tool("keyframe_set").unwrap().input_schema(Language::En)["properties"].clone();
    for schema in [single, bulk] {
        // The tool does not know the kind of the track, so speed has a number entry of its own.
        let speed: Vec<_> = numbers(&schema["value"])
            .into_iter()
            .filter(|s| s["description"].as_str().unwrap().contains("speed"))
            .collect();
        assert_eq!(speed.len(), 1);
        assert_eq!(speed[0]["minimum"], 0);
        for tangent in ["tangent_in", "tangent_out"] {
            assert!(numbers(&schema[tangent]).iter().all(|s| s.get("minimum").is_none()));
        }
    }
    // The kinds that change how the world looks have limits too, and their slopes have none.
    let shape = |tool_arg: &str, name: &str| {
        let shapes = property("keyframe_set", tool_arg)["anyOf"].as_array().unwrap().clone();
        shapes.into_iter().map(|one| one["properties"][name].clone()).find(|one| !one.is_null()).unwrap()
    };
    for (name, most) in [("start", 4096.0), ("end", 4096.0), ("red", 255.0), ("blue", 255.0), ("rain", 1.0)] {
        let value = shape("value", name);
        assert_eq!((value["minimum"].as_f64(), value["maximum"].as_f64()), (Some(0.0), Some(most)), "{name}");
        assert!(shape("tangent_in", name).get("minimum").is_none(), "{name}");
    }
    let bright: Vec<_> = numbers(&property("keyframe_set", "value"))
        .into_iter()
        .filter(|s| s["description"].as_str().unwrap().contains("night_vision"))
        .collect();
    assert_eq!((bright.len(), &bright[0]["maximum"]), (1, &1.into()));
    for side in ["width", "height"] {
        let schema = &property("export_start", "settings")["properties"][side];
        assert_eq!((&schema["minimum"], &schema["multipleOf"]), (&2.into(), &2.into()));
    }
    let track_add = tool("track_add").unwrap().description;
    assert!(track_add.ko.contains("timelapse는 키프레임이 정확히 2개"));
    assert!(track_add.en.contains("timelapse takes exactly two keyframes"));
    // The other range tracks do nothing with one keyframe, which looks like a mistake to whoever does not know.
    assert!(
        track_add
            .ko
            .contains("track_entity, orbit, camera_shake는 settings가 있어야 하고, 키프레임이 2개 이상")
    );
    assert!(
        track_add
            .en
            .contains("track_entity, orbit and camera_shake need settings and at least two keyframes")
    );
}

#[test]
fn a_keyframe_can_be_moved_in_one_step() {
    let bulk = property("keyframes_set_bulk", "keyframes")["items"].clone();
    for schema in [tool("keyframe_set").unwrap().input_schema(Language::En), bulk] {
        let id = &schema["properties"]["keyframe_id"];
        assert_eq!((&id["type"], &id["format"]), (&"string".into(), &"uuid".into()));
        let required = schema["required"].as_array().unwrap();
        assert!(!required.contains(&"keyframe_id".into()));
        assert!(required.contains(&"t".into()));
    }
    for name in ["keyframe_set", "keyframes_set_bulk"] {
        for lang in [Language::Ko, Language::En] {
            assert!(tool(name).unwrap().description.get(lang).contains("keyframe_id"), "{name}");
        }
    }
}

#[test]
fn handlers_attach_by_name_and_missing_ones_show() {
    let mut handlers = Handlers::new();
    assert_eq!(handlers.missing().len(), TOOLS.len() + EDITOR_TOOLS.len());
    handlers.register("status", 1).unwrap();
    assert_eq!(handlers.get("status"), Some(&1));
    assert_eq!(handlers.get("undo"), None);
    assert!(!handlers.missing().contains(&"status"));
    assert_eq!(handlers.register("status", 2).unwrap_err().code(), ErrorCode::Internal);
    assert_eq!(handlers.get("status"), Some(&1));
    assert_eq!(handlers.register("no_such_tool", 3).unwrap_err().code(), ErrorCode::Internal);
    for tool in TOOLS.iter().skip(1).chain(EDITOR_TOOLS) {
        handlers.register(tool.name, 0).unwrap();
    }
    assert!(handlers.missing().is_empty());
}

/// The table for everybody stays as the spec has it. What only the editor needs is found only by the editor.
#[test]
fn the_tools_of_the_editor_are_its_own() {
    for own in EDITOR_TOOLS {
        assert!(tool(own.name).is_none(), "{}", own.name);
        assert_eq!(editor_tool(own.name).unwrap().name, own.name);
        assert_eq!(own.surfaces, [Surface::Editor]);
        // Looking at a graph changes nothing.
        assert_eq!(own.needs_turn, own.name != "track_graph", "{}", own.name);
    }
    assert!(TOOLS.iter().all(|one| editor_tool(one.name).unwrap().name == one.name));
}
