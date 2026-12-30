//! Every tool gives the same answer, however it is called: MCP over the standard streams (both generations), MCP over
//! HTTP, the command line, and the API. And whatever an AI calls, the user's game is only ever asked to record.
#![allow(clippy::unwrap_used, clippy::expect_used, clippy::panic)]

mod common;

use std::collections::{BTreeMap, BTreeSet};
use std::sync::Arc;
use std::sync::mpsc;
use std::thread;

use common::game::{PIG, PretendGame};
use common::{MODERN, Mcp, Space, meta};
use serde_json::{Value, json};
use teseract_core::{Surface, TOOLS, ToolSpec};
use teseract_link::ToGame;

const NAME: &str = "tester";

/// One way to call a tool.
enum Way {
    Stdio(Box<Mcp>),
    Http,
    Cli,
    Api,
}

impl Way {
    fn call(&mut self, space: &Space, tool: &str, args: &Value) -> Result<Value, Value> {
        match self {
            Self::Stdio(mcp) => {
                let result = mcp.result(tool, args.clone());
                with_images(result)
            }
            Self::Http => {
                let params = json!({ "name": tool, "arguments": args, "_meta": meta(NAME) });
                let message = json!({ "jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": params });
                let headers =
                    [("MCP-Protocol-Version", MODERN), ("Mcp-Method", "tools/call"), ("Mcp-Name", tool)];
                let (status, _, answer) = space.post("/mcp", &headers, &message);
                assert_eq!(status, 200, "{answer}");
                with_images(answer["result"].clone())
            }
            Self::Api => {
                let (status, answer) = space.api_as(NAME, tool, args.clone());
                if status == 200 { Ok(answer) } else { Err(answer) }
            }
            Self::Cli => {
                let out = space.path().join("pictures");
                let mut words =
                    vec![tool.to_owned(), "--json".to_owned(), "--as".to_owned(), NAME.to_owned()];
                words.extend(["--out".to_owned(), out.display().to_string()]);
                for (name, value) in args.as_object().unwrap() {
                    words.push(format!("--{name}"));
                    words.push(value.as_str().map_or_else(|| value.to_string(), str::to_owned));
                }
                let words: Vec<_> = words.iter().map(String::as_str).collect();
                let output = space.cli(&words);
                let mut answer: Value =
                    serde_json::from_slice(&output.stdout).unwrap_or_else(|_| panic!("{tool}: {output:?}"));
                // The files hold what the others get as text.
                for item in answer.get_mut("items").and_then(Value::as_array_mut).into_iter().flatten() {
                    if let Some(path) =
                        item.get("path").and_then(Value::as_str).filter(|path| path.ends_with(".png"))
                    {
                        let png = std::fs::read(path).unwrap();
                        item["png"] = encode(&png).into();
                        item.as_object_mut().unwrap().remove("path");
                    }
                }
                if output.status.success() { Ok(answer) } else { Err(answer) }
            }
        }
    }
}

fn encode(bytes: &[u8]) -> String {
    use base64::Engine;
    base64::engine::general_purpose::STANDARD.encode(bytes)
}

/// An MCP result as the API gives it: with the pictures in their places.
fn with_images(result: Value) -> Result<Value, Value> {
    let mut value = result["structuredContent"].clone();
    let images = result["content"].as_array().unwrap().iter().filter(|part| part["type"] == "image");
    for (at, image) in images.enumerate() {
        assert_eq!(image["mimeType"], "image/png");
        value["items"][at]["png"] = image["data"].clone();
    }
    if result["isError"] == true { Err(value) } else { Ok(value) }
}

/// Replaces what is different each time: ids by the order in which they turn up, times, folders, ports, and how far a
/// video is at some moment.
struct Usual<'a> {
    space: &'a Space,
    ids: BTreeMap<String, usize>,
}

impl Usual<'_> {
    fn text(&mut self, text: &str) -> String {
        let folder = self.space.path().to_string_lossy();
        let real = std::fs::canonicalize(self.space.path()).unwrap();
        let mut text = text.replace(&*real.to_string_lossy(), "FOLDER").replace(&*folder, "FOLDER");
        text = text.replace(&format!("127.0.0.1:{}", self.space.port()), "HERE");
        let is_id = |word: &str| {
            word.len() == 36
                && word.bytes().enumerate().all(|(at, byte)| {
                    if matches!(at, 8 | 13 | 18 | 23) { byte == b'-' } else { byte.is_ascii_hexdigit() }
                })
        };
        let mut result = String::new();
        let mut rest = text.as_str();
        while !rest.is_empty() {
            if let Some(word) = rest.get(..36).filter(|word| is_id(word)) {
                let next = self.ids.len();
                result += &format!("#{}", *self.ids.entry(word.to_owned()).or_insert(next));
                rest = &rest[36..];
            } else {
                let first = rest.chars().next().unwrap();
                result.push(first);
                rest = &rest[first.len_utf8()..];
            }
        }
        let is_time = result.len() == 24 && result.starts_with("20") && result.ends_with('Z');
        if is_time { "TIME".to_owned() } else { result }
    }

    fn value(&mut self, value: &Value) -> Value {
        const CHANGING: &[&str] = &[
            "frames_done",
            "progress",
            "free_gb",
            "memory_free_gb",
            "closes_in_seconds",
            "png",
            "background_games",
        ];
        match value {
            Value::String(text) => self.text(text).into(),
            Value::Array(list) => list.iter().map(|value| self.value(value)).collect(),
            Value::Object(fields) => fields
                .iter()
                .map(|(name, value)| {
                    let value = match value {
                        // Pictures are the same to the last byte, only too long to look at.
                        Value::String(png) if name == "png" => format!("{} {}", png.len(), hash(png)).into(),
                        _ if CHANGING.contains(&name.as_str()) => "CHANGES".into(),
                        value => self.value(value),
                    };
                    (name.clone(), value)
                })
                .collect(),
            other => other.clone(),
        }
    }
}

fn hash(text: &str) -> u32 {
    crc32fast::hash(text.as_bytes())
}

type Step = (&'static str, Value, &'static [(&'static str, &'static str)]);

/// What is called, in this order. `$name` stands for something an earlier answer gave: `(tool, arguments, what to keep)`.
/// `*wait*` waits for the state of a video.
fn steps() -> Vec<Step> {
    let camera = json!({ "pos": [1.5, 70, -3], "yaw": 350, "pitch": 12.25 });
    let pig = PIG.to_string();
    vec![
        ("status", json!({}), &[]),
        ("settings_get", json!({}), &[]),
        ("settings_set", json!({ "key": "worker_max", "value": 2 }), &[]),
        ("settings_set", json!({ "key": "worker_max", "value": "many" }), &[]),
        ("settings_set", json!({ "key": "worker_max", "value": 1 }), &[]),
        ("recording_pause", json!({}), &[]),
        ("recording_start", json!({ "name": "첫 녹화" }), &[("recording", "/recording_id")]),
        ("*play*", json!(3), &[]),
        ("recording_start", json!({}), &[]),
        ("recording_delete", json!({ "recording_id": "$recording" }), &[]),
        ("marker_add", json!({ "label": "now", "color": "#ff0000" }), &[]),
        ("recording_pause", json!({}), &[]),
        ("recording_resume", json!({}), &[]),
        ("*play*", json!(2), &[]),
        ("recording_stop", json!({}), &[]),
        ("recording_start", json!({ "name": "wrong one" }), &[]),
        ("recording_cancel", json!({}), &[]),
        ("trash_list", json!({}), &[("item", "/items/0/id")]),
        ("trash_restore", json!({ "item_id": "$item" }), &[("second", "/items/0/recording_id")]),
        ("recordings_list", json!({}), &[]),
        ("recording_info", json!({ "recording_id": "$recording" }), &[]),
        ("recording_import", json!({ "path": "nowhere/a.zip" }), &[]),
        ("import_status", json!({}), &[]),
        ("import_cancel", json!({ "recording_id": "$recording" }), &[]),
        ("recording_rename", json!({ "recording_id": "$second", "name": "  Other  " }), &[]),
        (
            "marker_insert",
            json!({ "recording_id": "$recording", "tick": 60, "label": "점프" }),
            &[("marker", "/id")],
        ),
        ("marker_insert", json!({ "recording_id": "$recording", "tick": 60_000 }), &[]),
        (
            "marker_update",
            json!({ "recording_id": "$recording", "marker_id": "$marker", "label": null, "color": "#00FF00" }),
            &[],
        ),
        ("markers_list", json!({ "recording_id": "$recording" }), &[]),
        ("marker_remove", json!({ "recording_id": "$recording", "marker_id": "$marker" }), &[]),
        ("summary_at", json!({ "recording_id": "$recording", "tick": 50 }), &[]),
        ("summary_at", json!({ "recording_id": "$recording", "tick": 5000 }), &[]),
        (
            "summary_entity_path",
            json!({ "recording_id": "$recording", "uuid": pig, "from_tick": 30, "to_tick": 90, "step": 20 }),
            &[],
        ),
        (
            "summary_entity_path",
            json!({ "recording_id": "$recording", "uuid": pig, "from_tick": 90, "to_tick": 30 }),
            &[],
        ),
        (
            "summary_entities_in_range",
            json!({ "recording_id": "$recording", "from_tick": 0, "to_tick": 99 }),
            &[],
        ),
        (
            "summary_entities_in_range",
            json!({ "recording_id": "$recording", "from_tick": 0, "to_tick": 59, "radius": 10.01 }),
            &[],
        ),
        (
            "summary_entities_in_range",
            json!({ "recording_id": "$recording", "from_tick": 0, "to_tick": 59, "near_uuid": pig }),
            &[],
        ),
        (
            "summary_block_changes",
            json!({ "recording_id": "$recording", "from_tick": 0, "to_tick": 99, "near": [1, 64, 1], "radius": 2 }),
            &[],
        ),
        (
            "summary_block_changes",
            json!({ "recording_id": "$recording", "from_tick": 0, "to_tick": 99, "radius": 2 }),
            &[],
        ),
        (
            "scout_frames",
            json!({ "recording_id": "$recording", "views": [
                { "tick": 50, "pos": [0, 70, 0], "look_at": [0, 64, 10] },
                { "tick": 9, "pos": [0, 70, 0], "yaw": 90, "pitch": 0, "fov": 30 },
            ], "width": 32, "height": 18 }),
            &[],
        ),
        (
            "scout_frames",
            json!({ "recording_id": "$recording", "views": [{ "tick": 50, "pos": [0, 70, 0], "yaw": 0 }] }),
            &[],
        ),
        (
            "scout_sight",
            json!({ "recording_id": "$recording", "checks": [
                { "tick": 50, "from": [0, 64, 10], "to_uuid": pig },
                { "tick": 50, "from": [5.5, 64, 0] },
            ] }),
            &[],
        ),
        (
            "scout_sight",
            json!({ "recording_id": "$recording", "checks": [{ "tick": 5, "from": [0, 64, 10], "to_uuid": pig }] }),
            &[],
        ),
        ("scene_create", json!({ "recording_id": "$recording" }), &[("scene", "/id")]),
        ("scene_rename", json!({ "scene_id": "$scene", "name": "too early" }), &[]),
        ("turn_status", json!({ "scene_id": "$scene" }), &[]),
        ("turn_take", json!({ "scene_id": "$scene" }), &[]),
        ("scene_rename", json!({ "scene_id": "$scene", "name": "Pig / 돼지" }), &[]),
        (
            "scene_set_range",
            json!({ "scene_id": "$scene", "start_tick": 10, "in_point": 0, "out_point": 0.5 }),
            &[],
        ),
        ("scene_set_range", json!({ "scene_id": "$scene", "in_point": null }), &[]),
        ("scene_set_range", json!({ "scene_id": "$scene", "in_point": 3, "out_point": 1 }), &[]),
        (
            "scene_set_export_settings",
            json!({ "scene_id": "$scene", "settings": { "width": 64, "height": 36, "fps": 30 } }),
            &[],
        ),
        ("scene_set_export_settings", json!({ "scene_id": "$scene", "settings": { "width": 65 } }), &[]),
        (
            "scene_set_visible",
            json!({ "scene_id": "$scene", "visible": { "players": false, "block:minecraft:kelp": false, &pig: true } }),
            &[],
        ),
        ("scene_set_visible", json!({ "scene_id": "$scene", "visible": { "players": null } }), &[]),
        ("scene_set_visible", json!({ "scene_id": "$scene", "visible": { "pigs": false } }), &[]),
        (
            "scene_set_visible",
            json!({ "scene_id": "$scene", "visible": { "00000000-0000-4000-8000-000000000000": false } }),
            &[],
        ),
        (
            "track_add",
            json!({ "scene_id": "$scene", "kind": "camera", "name": "Main" }),
            &[("track", "/track_id")],
        ),
        ("track_add", json!({ "scene_id": "$scene", "kind": "speed" }), &[("speed", "/track_id")]),
        ("track_add", json!({ "scene_id": "$scene", "kind": "orbit" }), &[]),
        (
            "track_add",
            json!({ "scene_id": "$scene", "kind": "track_entity", "settings": { "target_uuid": pig, "anchor": "body" } }),
            &[("follow", "/track_id")],
        ),
        (
            "track_update",
            json!({ "scene_id": "$scene", "track_id": "$follow", "enabled": false, "order": 9, "color": "#123456" }),
            &[],
        ),
        (
            "keyframe_set",
            json!({ "scene_id": "$scene", "track_id": "$track", "t": 0, "value": camera }),
            &[("keyframe", "/keyframe_id")],
        ),
        ("keyframe_set", json!({ "scene_id": "$scene", "track_id": "$speed", "t": 0, "value": -1 }), &[]),
        (
            "keyframe_set",
            json!({ "scene_id": "$scene", "track_id": "$track", "t": 0, "value": { "pos": "here" } }),
            &[],
        ),
        (
            "keyframes_set_bulk",
            json!({ "scene_id": "$scene", "keyframes": [
            { "track_id": "$track", "t": 1.25, "value": camera, "interpolation": "linear" },
            { "track_id": "$speed", "t": 0, "value": 0.5 },
        ] }),
            &[("extra", "/keyframe_ids/1")],
        ),
        ("keyframe_remove", json!({ "scene_id": "$scene", "keyframe_id": "$extra" }), &[]),
        ("undo", json!({ "scene_id": "$scene" }), &[]),
        ("redo", json!({ "scene_id": "$scene" }), &[]),
        ("redo", json!({ "scene_id": "$scene" }), &[]),
        (
            "track_add",
            json!({ "scene_id": "$scene", "kind": "weather", "settings": { "falls": "snow" } }),
            &[("weather", "/track_id")],
        ),
        (
            "keyframe_set",
            json!({ "scene_id": "$scene", "track_id": "$weather", "t": 1, "value": { "rain": 1, "thunder": 2 } }),
            &[],
        ),
        (
            "keyframe_set",
            json!({ "scene_id": "$scene", "track_id": "$weather", "t": 1, "value": { "rain": 1, "thunder": 0.5 } }),
            &[("snow", "/keyframe_id")],
        ),
        (
            "keyframes_stretch",
            json!({ "scene_id": "$scene", "keyframe_ids": ["$snow"], "pivot": 0, "factor": 1.5 }),
            &[],
        ),
        (
            "keyframes_stretch",
            json!({ "scene_id": "$scene", "keyframe_ids": ["$snow"], "pivot": 0, "factor": 1000 }),
            &[],
        ),
        (
            "keyframes_ease",
            json!({ "scene_id": "$scene", "keyframe_ids": ["$snow"], "shape": "gentle" }),
            &[],
        ),
        (
            "keyframes_ease",
            json!({ "scene_id": "$scene", "keyframe_ids": ["$snow"], "shape": "bouncy" }),
            &[],
        ),
        ("keyframes_one_speed", json!({ "scene_id": "$scene", "keyframe_ids": ["$snow"] }), &[]),
        ("camera_at", json!({ "scene_id": "$scene", "t": [0, 0.1, 1.25, 100] }), &[]),
        ("scene_get", json!({ "scene_id": "$scene" }), &[]),
        ("scene_copy", json!({ "scene_id": "$scene", "name": "Copy" }), &[("copy", "/id")]),
        ("scenes_list", json!({ "recording_id": "$recording" }), &[]),
        ("undo_ai_turn", json!({ "scene_id": "$scene" }), &[]),
        ("undo", json!({ "scene_id": "$scene" }), &[]),
        ("track_remove", json!({ "scene_id": "$scene", "track_id": "$follow" }), &[]),
        ("track_remove", json!({ "scene_id": "$scene", "track_id": "$follow" }), &[]),
        ("camera_export", json!({ "scene_id": "$scene", "formats": ["blender_glb", "ae_jsx"] }), &[]),
        ("camera_export", json!({ "scene_id": "$scene", "formats": ["json"] }), &[]),
        ("preview_frames", json!({ "scene_id": "$scene", "t": [0, 1.5], "width": 32, "height": 18 }), &[]),
        ("preview_frames", json!({ "scene_id": "$scene", "t": [0], "width": 100_000 }), &[]),
        (
            "export_start",
            json!({ "scene_ids": ["$scene", "00000000-0000-4000-8000-000000000000"] }),
            &[("job", "/items/0/job_id")],
        ),
        ("*wait*", json!(["$job", "done"]), &[]),
        ("export_status", json!({ "job_id": "$job" }), &[]),
        (
            "export_start",
            json!({ "scene_ids": ["$copy"], "settings": { "fps": 1000, "audio": false } }),
            &[("slow", "/items/0/job_id")],
        ),
        ("*wait*", json!(["$slow", "running"]), &[]),
        ("export_pause", json!({ "job_id": "$slow" }), &[]),
        ("export_status", json!({}), &[]),
        ("export_resume", json!({ "job_id": "$slow" }), &[]),
        ("export_cancel", json!({ "job_id": "$slow" }), &[]),
        ("export_cancel", json!({ "job_id": "$slow" }), &[]),
        ("exports_list", json!({}), &[]),
        ("export_delete", json!({ "job_id": "$job" }), &[]),
        ("turn_release", json!({ "scene_id": "$scene" }), &[]),
        ("scene_delete", json!({ "scene_id": "$scene" }), &[]),
        ("turn_take", json!({ "scene_id": "$copy" }), &[]),
        ("scene_delete", json!({ "scene_id": "$copy" }), &[]),
        ("recording_delete", json!({ "recording_id": "$recording" }), &[]),
        ("trash_list", json!({}), &[]),
        ("recordings_list", json!({ "cursor": "nonsense" }), &[]),
    ]
}

fn fill(value: &Value, known: &BTreeMap<&str, String>) -> Value {
    match value {
        Value::String(text) => match text.strip_prefix('$') {
            Some(name) => {
                known.get(name).unwrap_or_else(|| panic!("nothing is known as {name}")).clone().into()
            }
            None => value.clone(),
        },
        Value::Array(list) => list.iter().map(|value| fill(value, known)).collect(),
        Value::Object(fields) => {
            fields.iter().map(|(name, value)| (name.clone(), fill(value, known))).collect()
        }
        other => other.clone(),
    }
}

fn common_tools() -> impl Iterator<Item = &'static ToolSpec> {
    let ways = [Surface::Mcp, Surface::Cli, Surface::Api];
    TOOLS.iter().filter(move |tool| ways.iter().all(|way| tool.surfaces.contains(way)))
}

/// Calls everything in one way. Gives the tool and its answer for each call, and the game with what it heard.
fn run(which: &str) -> (Vec<(String, Value)>, Arc<PretendGame>) {
    let space = Space::new();
    space.manners(json!({ "frame_ms": 2 }));
    space.start();
    let game = space.game();
    let mut way = match which {
        "stdio" => Way::Stdio(Box::new(Mcp::modern(&space, NAME))),
        "stdio, earlier" => Way::Stdio(Box::new(Mcp::legacy(&space, NAME))),
        "http" => Way::Http,
        "cli" => Way::Cli,
        _ => Way::Api,
    };
    let mut usual = Usual { space: &space, ids: BTreeMap::new() };
    let mut known = BTreeMap::new();
    let mut answers = Vec::new();
    for (tool, args, keep) in steps() {
        let args = fill(&args, &known);
        match tool {
            "*play*" => game.play_seconds(args.as_u64().unwrap()),
            "*wait*" => {
                drop(space.wait_job(args[0].as_str().unwrap(), args[1].as_str().unwrap()));
            }
            tool => {
                let answer = way.call(&space, tool, &args);
                let whole = match &answer {
                    Ok(value) => json!({ "ok": value }),
                    Err(error) => json!({ "error": error }),
                };
                for (name, place) in keep {
                    let found = whole["ok"].pointer(place).and_then(Value::as_str);
                    let found = found.unwrap_or_else(|| panic!("{tool} by {which} has no {place}: {whole}"));
                    known.insert(*name, found.to_owned());
                }
                answers.push((format!("{tool} {args}"), usual.value(&whole)));
            }
        }
    }
    // The same mistakes with every tool: something unknown, something missing, and ids of nothing.
    for tool in common_tools() {
        let unknown = json!({ "no_such_argument": 1 });
        let mut empty = json!({});
        for arg in tool.args.iter().filter(|arg| arg.required) {
            let schema = arg.kind.schema(teseract_core::Language::En);
            empty[arg.name] = match (schema["format"].as_str(), schema["type"].as_str()) {
                (Some("uuid"), _) => json!("00000000-0000-4000-8000-000000000000"),
                (_, Some("integer" | "number")) => json!(0),
                (_, Some("array")) => json!([0]),
                _ => json!("x"),
            };
        }
        for args in [unknown, empty] {
            // These would really do something.
            if args == json!({})
                || tool.args.iter().all(|arg| !arg.required) && args.get("no_such_argument").is_none()
            {
                continue;
            }
            let answer = way.call(&space, tool.name, &args);
            let error = answer.expect_err(tool.name);
            let mut names: Vec<_> = error.as_object().unwrap().keys().cloned().collect();
            names.sort();
            assert_eq!(names, ["error", "hint", "message"], "{}", tool.name);
            answers.push((format!("{} {args}", tool.name), usual.value(&error)));
        }
    }
    (answers, game)
}

#[test]
fn all_ways_give_the_same_answers_and_the_users_game_only_records() {
    let called: BTreeSet<_> = steps().iter().map(|(tool, ..)| *tool).collect();
    let missing: Vec<_> =
        common_tools().map(|tool| tool.name).filter(|name| !called.contains(name)).collect();
    assert_eq!(missing, Vec::<&str>::new(), "every tool of the table must be in the list above");

    let ways = ["api", "stdio", "stdio, earlier", "http", "cli"];
    let (tell, results) = mpsc::channel();
    for way in ways {
        let tell = tell.clone();
        thread::spawn(move || tell.send((way, run(way))).unwrap());
    }
    drop(tell);
    let results: BTreeMap<_, _> = results.iter().collect();
    assert_eq!(results.len(), ways.len(), "one of the ways broke");
    let (expected, _) = &results["api"];
    assert!(expected.iter().filter(|(_, answer)| answer["ok"].is_object()).count() > 60);
    for way in ways {
        let (answers, game) = &results[way];
        for ((call, answer), (_, api)) in answers.iter().zip(expected) {
            assert_eq!(answer, api, "{call} by {way} and by the API");
        }
        assert_eq!(answers.len(), expected.len());
        check_the_users_game(game, way);
    }
}

/// The user's game hears of what happens, but the only thing it was asked to do is recording.
fn check_the_users_game(game: &PretendGame, way: &str) {
    let heard = game.heard.lock().unwrap();
    let mut controls = 0;
    for message in &*heard {
        match message {
            ToGame::RecordingControl { by, .. } => {
                assert_eq!(by.to_string(), "ai:tester");
                controls += 1;
            }
            // News, answers and what belongs to a recording in progress.
            ToGame::RecordingNotice { .. }
            | ToGame::RecordingAck { .. }
            | ToGame::RecordingEnded { .. }
            | ToGame::RecordingProblem { .. }
            | ToGame::Reply { .. }
            | ToGame::TurnChanged { .. }
            | ToGame::SceneChanged { .. }
            | ToGame::ExportChanged { .. }
            | ToGame::Thumbnail { .. }
            | ToGame::LibraryChanged { .. }
            | ToGame::Goodbye { .. } => {}
            other => panic!("by {way}, the user's game was asked for {other:?}"),
        }
    }
    assert!(controls >= 8, "{controls}");
}

#[test]
fn emptying_the_trash_is_for_people() {
    let space = Space::new();
    space.start();
    assert_eq!(space.fails("x", "trash_empty", json!({})), "unsupported");
    let mut mcp = Mcp::modern(&space, "x");
    assert_eq!(mcp.tool("trash_empty", json!({})).unwrap_err()["error"], "unsupported");
    let listed = mcp.ask("tools/list", json!({}));
    let names: Vec<_> = listed["result"]["tools"]
        .as_array()
        .unwrap()
        .iter()
        .map(|tool| tool["name"].as_str().unwrap())
        .collect();
    let table: Vec<_> = common_tools().map(|tool| tool.name).collect();
    assert_eq!(names, table);
    // Nobody sits at the command of a script.
    let refused = space.cli(&["trash_empty", "--json"]);
    assert!(!refused.status.success());
    assert_eq!(serde_json::from_slice::<Value>(&refused.stdout).unwrap()["error"], "unsupported");
    let game = space.game();
    assert_eq!(game.tool("trash_empty", json!({})).unwrap()["items"], 0);
    // Every other tool is there for the editor too.
    assert!(TOOLS.iter().all(|tool| tool.surfaces.contains(&Surface::Editor)));
}

/// A space with one recording in its trash.
fn with_trash() -> (Space, Arc<PretendGame>) {
    let space = Space::new();
    space.start();
    let game = space.game();
    let recording = space.record(&game, "gone", 1);
    space.ok("x", "recording_delete", json!({ "recording_id": recording }));
    assert_eq!(in_trash(&space), 1);
    (space, game)
}

fn in_trash(space: &Space) -> usize {
    space.ok("x", "trash_list", json!({}))["items"].as_array().unwrap().len()
}

/// Calls `trash_empty` the way the command does.
fn empty(space: &Space, yes: Option<&str>) -> (u16, Value) {
    let headers: Vec<_> = yes.iter().map(|yes| ("X-Teseract-Yes", *yes)).collect();
    let (status, _, body) = space.post("/v1/cli/trash_empty", &headers, &json!({}));
    (status, body)
}

/// The yes of a person who was shown everything that is there now.
fn say_yes(space: &Space) -> String {
    let (status, _, held) = space.post("/v1/trash-held", &[], &json!({}));
    assert_eq!(status, 200, "{held}");
    let ids: Vec<teseract_core::TrashItemId> = serde_json::from_value(held["ids"].clone()).unwrap();
    teseract_store::DataFolder::at(&space.data).write_yes(&ids).unwrap()
}

#[test]
fn the_key_alone_does_not_empty_the_trash() {
    let (space, _game) = with_trash();
    let refused = |yes: Option<&str>| {
        let (status, body) = empty(&space, yes);
        assert_eq!((status, body["error"].as_str()), (400, Some("unsupported")), "{body}");
        // It says who can do it, and where.
        let said = format!("{} {}", body["message"], body["hint"]);
        assert!(said.contains("teseract trash_empty") && !said.contains(&space.key()), "{said}");
        assert_eq!(in_trash(&space), 1);
    };
    let wrong = "0".repeat(64);
    refused(None);
    refused(Some(""));
    refused(Some(&wrong));
    // Whoever has only the key cannot take the yes away from the person either.
    let yes = say_yes(&space);
    refused(Some(&wrong));
    refused(None);
    // It is for the command, not for the other ways.
    let (status, _, _) = space.post("/v1/tools/trash_empty", &[("X-Teseract-Yes", &yes)], &json!({}));
    assert_eq!((status, in_trash(&space)), (400, 1));
    let (status, body) = empty(&space, Some(&yes));
    assert_eq!((status, &body["items"]), (200, &json!(1)), "{body}");
    assert_eq!(in_trash(&space), 0);
    assert_eq!(empty(&space, Some(&yes)).0, 400);
    assert!(!space.log().contains(&yes));
}

#[test]
fn a_yes_that_comes_many_times_at_once_counts_once() {
    let (space, _game) = with_trash();
    for _ in 0..10 {
        let yes = say_yes(&space);
        let all = std::sync::Barrier::new(8);
        let worked = thread::scope(|scope| {
            let call = || {
                all.wait();
                empty(&space, Some(&yes)).0 == 200
            };
            let calls: Vec<_> = (0..8).map(|_| scope.spawn(call)).collect();
            calls.into_iter().map(|call| call.join().unwrap()).filter(|worked| *worked).count()
        });
        assert_eq!(worked, 1);
    }
}

/// Runs the command as in a terminal. When it asks, `meanwhile` happens, and then this is typed. `script` comes with macOS
/// and with nearly every Linux.
#[cfg(unix)]
fn at_a_terminal(space: &Space, meanwhile: impl FnOnce(), typed: &str) -> (bool, String) {
    use std::io::{Read, Write};
    use std::process::{Command, Stdio};

    let mut command = Command::new("script");
    if cfg!(target_os = "macos") {
        command.args(["-q", "/dev/null", common::TESERACT, "trash_empty"]);
    } else {
        command.args(["-qec", &format!("'{}' trash_empty", common::TESERACT), "/dev/null"]);
    }
    command.env("TESERACT_DATA", &space.data).stdin(Stdio::piped()).stdout(Stdio::piped());
    let mut child = command.spawn().unwrap();
    let mut input = child.stdin.take().unwrap();
    let mut output = child.stdout.take().unwrap();
    let (mut said, mut byte) = (Vec::new(), [0]);
    while !said.ends_with(b"[y/N]") && output.read(&mut byte).unwrap() == 1 {
        said.push(byte[0]);
    }
    if said.ends_with(b"[y/N]") {
        meanwhile();
        input.write_all(typed.as_bytes()).unwrap();
    }
    output.read_to_end(&mut said).unwrap();
    let worked = child.wait().unwrap().success();
    // The input stays open until the command has ended, as at a real terminal.
    drop(input);
    (worked, String::from_utf8_lossy(&said).into_owned())
}

#[cfg(unix)]
#[test]
fn at_the_terminal_the_trash_is_emptied_after_a_question() {
    let (space, _game) = with_trash();
    let yes_file = space.data.join("yes.json");
    for no in ["\n", "n\n", "what\n"] {
        let (worked, said) = at_a_terminal(&space, || {}, no);
        assert!(!worked && said.contains("[y/N]"), "{said}");
        assert!(!yes_file.exists());
        assert_eq!(in_trash(&space), 1);
    }
    let (worked, said) = at_a_terminal(&space, || {}, "y\n");
    assert!(worked && said.contains("[y/N]") && said.contains("items: 1"), "{said}");
    assert!(!yes_file.exists());
    assert_eq!(in_trash(&space), 0);
    // With nothing in it there is nothing to ask.
    let (worked, said) = at_a_terminal(&space, || {}, "");
    assert!(worked && !said.contains("[y/N]") && said.contains("items: 0"), "{said}");
}

#[cfg(unix)]
#[test]
fn what_comes_into_the_trash_during_the_question_stays() {
    let (space, game) = with_trash();
    let shown = space.ok("x", "trash_list", json!({}))["items"][0]["id"].clone();
    let [second, third] = ["second", "third"].map(|name| space.record(&game, name, 1));
    let delete = |recording: &str| space.ok("x", "recording_delete", json!({ "recording_id": recording }));
    let (worked, said) = at_a_terminal(&space, || drop(delete(&second)), "y\n");
    assert!(worked && said.contains("items: 1") && said.contains("left: 1"), "{said}");
    let left = space.ok("x", "trash_list", json!({}))["items"].clone();
    assert_eq!((left.as_array().unwrap().len(), &left[0]["name"]), (1, &json!("second")));
    assert_ne!(left[0]["id"], shown);

    // One goes back and another takes its place: the number is the same, and nothing that was not shown is lost.
    let swap = || {
        space.ok("x", "trash_restore", json!({ "item_id": left[0]["id"] }));
        delete(&third);
    };
    let (worked, said) = at_a_terminal(&space, swap, "y\n");
    assert!(worked && said.contains("items: 0") && said.contains("left: 1"), "{said}");
    space.ok("x", "recording_info", json!({ "recording_id": second }));
    assert_eq!(space.ok("x", "trash_list", json!({}))["items"][0]["name"], "third");
}
