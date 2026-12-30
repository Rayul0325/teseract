//! MCP as the specification has it, in both generations and over both transports.
#![allow(clippy::unwrap_used, clippy::expect_used, clippy::panic)]

mod common;

use std::time::Duration;

use common::{MODERN, Mcp, Space, meta};
use serde_json::{Value, json};

fn message(method: &str, params: Value) -> Value {
    json!({ "jsonrpc": "2.0", "id": 7, "method": method, "params": params })
}

#[test]
fn the_present_generation_over_the_standard_streams() {
    let space = Space::new();
    // Nothing runs yet: the program starts the core.
    let mut mcp = Mcp::modern(&space, "tester");
    let about = mcp.ask("server/discover", json!({}))["result"].clone();
    assert_eq!(about["resultType"], "complete");
    assert_eq!(about["supportedVersions"], json!([MODERN]));
    assert_eq!(about["capabilities"], json!({ "tools": {} }));
    assert_eq!(about["_meta"]["io.modelcontextprotocol/serverInfo"]["name"], "teseract");
    assert!(about["instructions"].as_str().unwrap().contains("turn_take"));
    assert!(about["ttlMs"].is_u64() && about["cacheScope"] == "private");
    let list = mcp.ask("tools/list", json!({}))["result"].clone();
    assert_eq!(list["resultType"], "complete");
    assert!(list["ttlMs"].is_u64());
    let tools = list["tools"].as_array().unwrap();
    assert!(tools.len() > 40);
    let reads = |name: &str| {
        tools.iter().find(|tool| tool["name"] == name).unwrap()["annotations"]["readOnlyHint"].clone()
    };
    assert_eq!((reads("scene_get"), reads("scene_delete")), (json!(true), json!(false)));
    let hints = |name: &str| {
        let hints = &tools.iter().find(|tool| tool["name"] == name).unwrap()["annotations"];
        (hints["destructiveHint"].as_bool().unwrap(), hints["openWorldHint"].as_bool().unwrap())
    };
    // It may start a program and move folders.
    assert_eq!(hints("settings_set"), (true, true));
    assert_eq!(hints("recording_delete"), (true, false));
    assert_eq!(hints("scene_create"), (false, false));
    // Every tool says what the table says.
    for tool in tools {
        let name = tool["name"].as_str().unwrap();
        let spec = teseract_core::tool(name).unwrap();
        assert_eq!(hints(name), (spec.destructive, spec.open_world), "{name}");
    }
    let result = mcp.result("status", json!({}));
    assert_eq!((&result["resultType"], &result["isError"]), (&json!("complete"), &json!(false)));

    let code = |answer: &Value| answer["error"]["code"].as_i64().unwrap_or_else(|| panic!("{answer}"));
    assert_eq!(code(&mcp.ask("resources/list", json!({}))), -32601);
    assert_eq!(code(&mcp.ask("ping", json!({}))), -32601);
    assert_eq!(code(&mcp.ask("tools/call", json!({ "name": "nonsense" }))), -32602);
    assert_eq!(code(&mcp.ask("tools/call", json!({ "name": "status", "arguments": [] }))), -32602);
    // Requests that do not say what they have to.
    let mut say = |params: Value| {
        mcp.say(&message("tools/list", params));
        mcp.answer(7)
    };
    assert_eq!(code(&say(json!({}))), -32602);
    let mut poor = meta("x");
    poor.as_object_mut().unwrap().remove("io.modelcontextprotocol/clientCapabilities");
    assert_eq!(code(&say(json!({ "_meta": poor }))), -32602);
    let mut future = meta("x");
    future["io.modelcontextprotocol/protocolVersion"] = "2099-01-01".into();
    let answer = say(json!({ "_meta": future }));
    assert_eq!(code(&answer), -32022);
    assert_eq!(answer["error"]["data"], json!({ "supported": [MODERN], "requested": "2099-01-01" }));
    mcp.close();
    assert!(space.is_running(), "the core outlives the program that started it");
}

#[test]
fn the_earlier_generation_over_the_standard_streams() {
    let space = Space::new();
    let mut mcp = Mcp::legacy(&space, "tester");
    assert_eq!(mcp.ask("ping", json!({}))["result"], json!({}));
    let list = mcp.ask("tools/list", json!({}))["result"].clone();
    assert!(list.get("resultType").is_none() && list["tools"].as_array().unwrap().len() > 40);
    assert_eq!(mcp.tool("status", json!({})).unwrap()["you_are"], "ai:tester");
    // A version nobody knows gets the latest of that generation.
    let hello = json!({ "protocolVersion": "1999-01-01", "capabilities": {}, "clientInfo": { "name": "x" } });
    let answer = mcp.ask("initialize", hello)["result"].clone();
    assert_eq!(answer["protocolVersion"], "2025-11-25");
    assert!(answer["instructions"].as_str().unwrap().len() > 500);
}

#[test]
fn a_call_that_is_taken_back_gets_no_answer() {
    let space = Space::new();
    space.manners(json!({ "preview_ms": 1500 }));
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 1);
    let mut mcp = Mcp::modern(&space, "x");
    let scene = mcp.tool("scene_create", json!({ "recording_id": recording })).unwrap()["id"].clone();
    let preview = json!({ "name": "preview_frames", "arguments": { "scene_id": scene, "t": [0] } });
    // The first one is being drawn, the second waits in line.
    let first = mcp.send("tools/call", preview.clone());
    std::thread::sleep(Duration::from_millis(300));
    let second = mcp.send("tools/call", preview);
    // Quick calls do not wait for it.
    mcp.tool("status", json!({})).unwrap();
    mcp.say(&json!({
        "jsonrpc": "2.0", "method": "notifications/cancelled", "params": { "requestId": second },
    }));
    assert!(mcp.answer(first)["result"]["content"][1]["data"].is_string());
    assert_eq!(mcp.answer_within(second, Duration::from_secs(3)), None);
}

#[test]
fn over_http() {
    let space = Space::new();
    space.start();
    let post = |headers: &[(&str, &str)], body: &Value| space.post("/mcp", headers, body);
    let modern = |method: &str, name: Option<&str>, params: Value| {
        let mut params = params;
        params["_meta"] = meta("tester");
        let mut headers = vec![("MCP-Protocol-Version", MODERN), ("Mcp-Method", method)];
        headers.extend(name.map(|name| ("Mcp-Name", name)));
        let (status, _, answer) = post(&headers, &message(method, params));
        (status, answer)
    };
    let status = json!({ "name": "status" });
    let (code, answer) = modern("tools/call", Some("status"), status.clone());
    assert_eq!((code, &answer["result"]["structuredContent"]["you_are"]), (200, &json!("ai:tester")));
    assert_eq!(modern("tools/call", Some("=?base64?c3RhdHVz?="), status.clone()).0, 200);
    assert_eq!(modern("server/discover", None, json!({})).0, 200);
    let mismatch =
        |(code, answer): (u16, Value)| assert_eq!((code, &answer["error"]["code"]), (400, &json!(-32020)));
    mismatch(modern("tools/call", Some("scene_get"), status.clone()));
    mismatch(modern("tools/call", None, status));
    let (code, answer) = modern("resources/list", None, json!({}));
    assert_eq!((code, &answer["error"]["code"]), (404, &json!(-32601)));
    let mut params = json!({ "_meta": meta("tester") });
    let (code, _, answer) = post(&[], &message("tools/list", params.clone()));
    mismatch((code, answer));
    params["_meta"]["io.modelcontextprotocol/protocolVersion"] = "2099-01-01".into();
    let headers = [("MCP-Protocol-Version", "2099-01-01"), ("Mcp-Method", "tools/list")];
    let (code, _, answer) = post(&headers, &message("tools/list", params));
    assert_eq!((code, &answer["error"]["code"]), (400, &json!(-32022)));
    let (code, _, answer) = post(&[], &message("tools/list", json!({})));
    assert_eq!((code, &answer["error"]["code"]), (400, &json!(-32602)));
    assert_eq!(post(&[], &json!([1])).0, 400);
    let (code, _, answer) = post(&[], &json!({ "jsonrpc": "2.0", "method": "notifications/initialized" }));
    assert_eq!((code, answer), (202, Value::Null));

    // The earlier generation has sessions, and with them names that tell two windows apart.
    let hello =
        json!({ "protocolVersion": "2025-11-25", "capabilities": {}, "clientInfo": { "name": "tester" } });
    let begin = || {
        let (code, head, answer) = post(&[], &message("initialize", hello.clone()));
        assert_eq!((code, &answer["result"]["protocolVersion"]), (200, &json!("2025-11-25")));
        let line = head.lines().find_map(|line| line.strip_prefix("Mcp-Session-Id: "));
        line.unwrap().to_owned()
    };
    let (one, two) = (begin(), begin());
    let who = |session: &str| {
        let headers = [("Mcp-Session-Id", session), ("MCP-Protocol-Version", "2025-11-25")];
        let (code, _, answer) = post(&headers, &message("tools/call", json!({ "name": "status" })));
        (code, answer["result"]["structuredContent"]["you_are"].clone())
    };
    assert_eq!(who(&one), (200, json!("ai:tester-2")));
    assert_eq!(who(&two), (200, json!("ai:tester-3")));
    let head = format!(
        "DELETE /mcp HTTP/1.1\r\nHost: 127.0.0.1:{}\r\nX-Teseract-Key: {}\r\nMcp-Session-Id: {one}\r\n\r\n",
        space.port(),
        space.key()
    );
    assert_eq!(common::status_in(&common::raw(space.port(), head.as_bytes())), 200);
    assert_eq!(who(&one).0, 404);
    assert_eq!(who(&two).0, 200);
    // A name of its own choice counts instead.
    let headers = [("Mcp-Session-Id", two.as_str()), ("X-Teseract-As", "left window")];
    let (_, _, answer) = post(&headers, &message("tools/call", json!({ "name": "status" })));
    assert_eq!(answer["result"]["structuredContent"]["you_are"], "ai:left window");
}

/// One request of the present generation over HTTP, which has no session.
fn loose(space: &Space, program: &str, method: &str, params: Value) -> Value {
    let mut params = params;
    params["_meta"] = meta(program);
    let name = params["name"].as_str().unwrap_or_default().to_owned();
    let mut headers = vec![("MCP-Protocol-Version", MODERN), ("Mcp-Method", method)];
    if !name.is_empty() {
        headers.push(("Mcp-Name", &name));
    }
    let (status, _, answer) = space.post("/mcp", &headers, &message(method, params));
    assert_eq!(status, 200, "{answer}");
    answer["result"].clone()
}

#[test]
fn a_program_over_http_without_a_session_never_gets_the_scene_of_another() {
    let space = Space::new();
    space.start();
    let game = space.game();
    let recording = space.record(&game, "a", 1);
    let scene = space.ok("tester", "scene_create", json!({ "recording_id": recording }))["id"].clone();
    space.ok("tester", "turn_take", json!({ "scene_id": scene }));
    // While it runs, and after a crash.
    for crash in [false, true] {
        if crash {
            space.kill();
            space.start();
        }
        let call = |tool: &str| {
            let given = json!({ "name": tool, "arguments": { "scene_id": scene, "name": "x" } });
            loose(&space, "tester", "tools/call", given)
        };
        let status = loose(&space, "tester", "tools/call", json!({ "name": "status" }));
        assert_eq!(status["structuredContent"]["you_are"], "ai:tester-2");
        assert_eq!(call("scene_rename")["structuredContent"]["error"], "turn_required");
        let take = json!({ "name": "turn_take", "arguments": { "scene_id": scene } });
        let refused = loose(&space, "tester", "tools/call", take);
        assert_eq!(refused["structuredContent"]["error"], "turn_held");
        space.ok("tester", "scene_rename", json!({ "scene_id": scene, "name": "mine" }));
    }
}

#[test]
fn who_has_no_session_hears_how_to_be_told_apart() {
    let space = Space::new();
    space.start();
    let turn_take = |list: &Value| {
        let tools = list["tools"].as_array().unwrap();
        let tool = tools.iter().find(|tool| tool["name"] == "turn_take").unwrap();
        tool["description"].as_str().unwrap().to_owned()
    };
    let about = loose(&space, "tester", "server/discover", json!({}));
    assert!(about["instructions"].as_str().unwrap().contains("X-Teseract-As"));
    assert!(turn_take(&loose(&space, "tester", "tools/list", json!({}))).contains("X-Teseract-As"));
    // Whoever has a connection or a name of its own is told apart already.
    let mut mcp = common::Mcp::modern(&space, "tester");
    assert!(!mcp.ask("server/discover", json!({})).to_string().contains("X-Teseract-As"));
    assert!(!mcp.ask("tools/list", json!({})).to_string().contains("X-Teseract-As"));
    let headers = [("MCP-Protocol-Version", MODERN), ("Mcp-Method", "tools/list"), ("X-Teseract-As", "left")];
    let (_, _, named) = space.post("/mcp", &headers, &message("tools/list", json!({ "_meta": meta("t") })));
    assert!(!turn_take(&named["result"]).contains("X-Teseract-As"));
}
