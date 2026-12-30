//! MCP: the Model Context Protocol, for AI programs. Speaks two generations of it.
//!
//! - **2026-07-28**, the present one: every request stands alone and says in `_meta` which version it speaks and which
//!   program it comes from. `server/discover` tells what this server is.
//! - **2025-11-25 and earlier**: the client says hello with `initialize` first. Many programs still do.
//!
//! This part knows JSON-RPC and MCP but no transport. `http.rs` brings the messages, from the local address `/mcp` or
//! from a `teseract mcp`.

use std::sync::Arc;

use base64::Engine;
use base64::engine::general_purpose::STANDARD as BASE64;
use serde_json::{Map, Value, json};
use teseract_core::{Actor, AiName, Error, Language, Surface, TOOLS, ToolLevel, ToolSpec, Words, tool};
use teseract_timeline::Presence;

use crate::VERSION;
use crate::service::Core;
use crate::tools::Caller;

/// The present version, in which no request depends on another.
pub(crate) const MODERN: &str = "2026-07-28";
/// Versions that begin with `initialize`, the latest first. For tools they are all the same.
pub(crate) const LEGACY: &[&str] = &["2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05"];

pub(crate) const PARSE_ERROR: i64 = -32700;
pub(crate) const INVALID_REQUEST: i64 = -32600;
pub(crate) const METHOD_NOT_FOUND: i64 = -32601;
pub(crate) const INVALID_PARAMS: i64 = -32602;
const INTERNAL_ERROR: i64 = -32603;
pub(crate) const HEADER_MISMATCH: i64 = -32020;
pub(crate) const UNSUPPORTED_VERSION: i64 = -32022;

const VERSION_KEY: &str = "io.modelcontextprotocol/protocolVersion";
const CLIENT_KEY: &str = "io.modelcontextprotocol/clientInfo";
const CAPABILITIES_KEY: &str = "io.modelcontextprotocol/clientCapabilities";
const SERVER_KEY: &str = "io.modelcontextprotocol/serverInfo";
/// In the `_meta` of every tool result: the name the AI program has here. `teseract mcp` keeps it for the next core.
pub(crate) const NAME_KEY: &str = "teseract.local/you_are";
/// The tools change only with the program and its language.
const FRESH_MS: u64 = 300_000;

/// What an AI has to know before it uses the first tool.
const INSTRUCTIONS: Words = Words {
    en: "Teseract records Minecraft, replays it, and turns it into videos with a directed camera.\n\
\n\
Words: A recording is what a game received while it was recorded. A scene is one piece of directing made from a recording: tracks with keyframes that move the camera and the time. One recording can have many scenes.\n\
\n\
Usual way: recordings_list, then summary_entities_in_range and summary_at to learn who is where, look around, scene_create, turn_take, track_add and keyframes_set_bulk, camera_at to check numbers, preview_frames to look at pictures, export_start for the video, export_status until it is done, turn_release.\n\
\n\
Look around first, set keyframes afterwards: the numbers of the summary do not show walls, trees and hills. scout_sight tells whether a camera place is inside of a block and what stands between it and what you want to show. scout_frames draws pictures from any place at any tick, without a scene and without a turn, and gives the yaw and pitch for the keyframe. Check the places along the way of a moving camera too, not only its ends. summary_block_changes finds when something was built or broken there; summary_entities_in_range with radius finds who came near.\n\
\n\
Turns: To change a scene you need its turn: turn_take gives it to you at once. Keep it while you work and let go with turn_release when you are done. A person can take a scene back at any moment. Then your changes fail with taken_over and your videos of that scene pause until the person lets go. Do not try again and again: tell the person, or work on a copy (scene_copy). turn_held means that another AI has the scene. Reading, copying, previews and exports need no turn.\n\
\n\
Time and units: Keyframe times (t) are seconds of the finished video. Recordings count in ticks, 20 per second. Second 0 of a scene shows its start_tick, and from there the speed track (1 by default, 0 stops the world) decides how the recording goes on. world_tick in camera_at and preview_frames is the recording tick on screen at that second. Positions are blocks: x east, y up, z south. Angles are degrees: yaw 0 looks south, 90 west, 180 north, -90 east; a positive pitch looks down. Without a camera track the camera is at the eyes of the person who recorded. The vertical field of view is 70 degrees without a fov track.\n\
\n\
Following something: an orbit track with target_uuid always looks at its target and moves along with it. With degrees_per_second 0 it stays at start_angle, which gives a shot from the side; 0 is south of the target, 90 west, 180 north, 270 east. track_entity keeps the camera at an offset instead and looks where the target looks, or, with follow_rotation off, where the camera track looks. A keyframe of it can also turn the camera away from there by yaw, pitch and roll: offset [0, 0, 3] with yaw 180 and follow_pitch off stays in front of the face. Both need two keyframes, and they work between the first and the last one.\n\
\n\
How the world looks: The tracks fog, fog_color, sky_color, weather and night_vision need only one keyframe to hold for the whole scene; more of them make it change slowly. scene_set_visible hides and shows blocks, creatures, players and particles, all of them, by kind or one by one: {\"players\": false, \"<uuid of the hero>\": true} leaves only the hero. For a green screen use sky_color 0/177/64 (red, green, blue) and weather with rain 0 and thunder 0. Hiding, weather and night_vision usually work with a shader pack too, but packs draw their own sky and fog, so fog, fog_color and sky_color may not show there: look at preview_frames.\n\
\n\
Pictures and videos are drawn by a hidden background game, never in the person's own game. The first one takes a minute or so while that game starts. Only the recording tools and marker_add act on the person's game, so use them only when the person wants to record.\n\
\n\
Nothing is lost by accident: deleted things go to a trash (trash_list, trash_restore) and every change of a scene can be undone. Errors have error, message and hint; the hint says what to do next. Use ids exactly as the lists show them.",
    ko: "Teseract는 마인크래프트를 녹화하고, 다시 틀고, 카메라를 연출해 영상으로 만든다.\n\
\n\
말: 녹화본은 녹화하는 동안 게임이 받은 것이다. 장면은 녹화본으로 짠 연출 한 편이고, 카메라와 시간을 움직이는 트랙과 키프레임으로 되어 있다. 녹화본 하나에 장면을 여러 개 둘 수 있다.\n\
\n\
보통 순서: recordings_list, summary_entities_in_range와 summary_at으로 누가 어디 있는지 보기, 둘러보기, scene_create, turn_take, track_add와 keyframes_set_bulk, camera_at으로 숫자 확인, preview_frames로 그림 확인, export_start로 영상 맡기기, 끝날 때까지 export_status, turn_release.\n\
\n\
먼저 둘러보고 키프레임은 그다음에 넣는다: 요약의 숫자에는 벽, 나무, 언덕이 나오지 않는다. scout_sight는 카메라 자리가 블록 안인지, 보여 주려는 것과의 사이를 무엇이 가리는지 알려 준다. scout_frames는 장면도 차례도 없이 아무 자리, 아무 틱의 그림을 그리고, 키프레임에 넣을 yaw와 pitch도 준다. 움직이는 카메라는 양 끝만이 아니라 지나는 자리도 확인한다. summary_block_changes는 거기서 무언가를 짓거나 부순 때를, radius를 준 summary_entities_in_range는 누가 가까이 왔는지를 찾아 준다.\n\
\n\
차례: 장면을 고치려면 그 장면의 차례가 있어야 한다. turn_take를 부르면 바로 받는다. 일하는 동안 갖고 있다가 끝나면 turn_release로 놓는다. 사람은 언제든 장면을 되찾을 수 있다. 그러면 고치는 도구가 taken_over로 거절되고, 맡긴 그 장면의 영상은 사람이 놓을 때까지 멈춘다. 되풀이해서 시도하지 말고 사람에게 알리거나 복사본(scene_copy)에서 일한다. turn_held는 다른 AI가 그 장면을 갖고 있다는 뜻이다. 읽기, 복사, 미리보기, 영상 맡기기에는 차례가 필요 없다.\n\
\n\
시간과 단위: 키프레임의 시각(t)은 완성된 영상의 초다. 녹화본은 틱으로 세고 1초가 20틱이다. 장면의 0초는 start_tick이고, 그 뒤로 speed 트랙(기본 1, 0이면 세상이 멈춤)에 따라 녹화가 흐른다. camera_at과 preview_frames의 world_tick이 그 초에 화면에 나오는 녹화 틱이다. 자리는 블록 단위이고 x는 동쪽, y는 위, z는 남쪽이다. 각도는 도 단위이고 yaw 0은 남쪽, 90은 서쪽, 180은 북쪽, -90은 동쪽을 본다. pitch가 양수면 아래를 본다. camera 트랙이 없으면 카메라는 녹화한 사람의 눈에 있다. fov 트랙이 없으면 세로 시야각은 70도다.\n\
\n\
따라가기: orbit 트랙에 target_uuid를 주면 카메라가 늘 대상을 바라보며 함께 움직인다. degrees_per_second가 0이면 start_angle 자리에 머물러서 옆에서 찍는 장면이 된다. 0은 대상의 남쪽, 90은 서쪽, 180은 북쪽, 270은 동쪽이다. track_entity는 대상에서 offset만큼 떨어져 따라가며 대상이 보는 쪽을 보고, follow_rotation을 끄면 camera 트랙의 방향을 본다. 키프레임에 yaw, pitch, roll을 더하면 거기서 그만큼 더 돌아본다. offset [0, 0, 3]에 yaw 180을 주고 follow_pitch를 끄면 늘 얼굴 앞에 있다. 둘 다 키프레임이 두 개 있어야 하고 첫 키프레임부터 마지막 키프레임까지 작동한다.\n\
\n\
세상의 모습: fog, fog_color, sky_color, weather, night_vision 트랙은 키프레임 하나로 장면 내내 작동하고, 여러 개면 서서히 바뀐다. scene_set_visible은 블록, 생물, 플레이어, 입자를 모두, 종류로, 하나씩 숨기거나 보인다. {\"players\": false, \"<주인공 uuid>\": true}는 주인공만 남긴다. 초록 배경은 sky_color 0/177/64(red, green, blue)와 rain 0, thunder 0인 weather로 만든다. 숨기기, 날씨, night_vision은 셰이더 팩을 써도 대개 되지만, 팩은 하늘과 안개를 스스로 그려서 fog, fog_color, sky_color가 안 보일 수 있다. preview_frames로 확인한다.\n\
\n\
그림과 영상은 숨은 뒤쪽 게임이 그리고, 사람의 게임에는 아무것도 나타나지 않는다. 처음에는 그 게임이 켜지느라 1분쯤 걸린다. 녹화 도구와 marker_add만 사람의 게임을 움직이므로, 사람이 녹화를 원할 때만 쓴다.\n\
\n\
실수로 잃는 것은 없다. 지운 것은 휴지통으로 가고(trash_list, trash_restore), 장면을 고친 것은 모두 되돌릴 수 있다. 오류에는 error, message, hint가 있고, hint가 다음에 할 일을 알려 준다. 아이디는 목록에서 본 그대로 쓴다.",
};

/// More for a program that nobody can tell apart from others of its name: see [`Peer::is_shared`].
const SHARED: Words = Words {
    en: "\n\n\
Your name: You use HTTP without a session, so every window and every program that calls itself the same as you counts as one AI with you here, and one can change what the other is working on. If more than one may be at work, each needs its own name in the HTTP header X-Teseract-As, or a connection through the command teseract mcp, which tells windows apart by itself; the person sets this up in the configuration of the MCP server. After Teseract was started anew, a scene can still be held under your old name while you have a new one. Then wait until that turn ends, or work on a copy (scene_copy).",
    ko: "\n\n\
이름: 지금은 세션이 없는 HTTP로 붙어 있어서, 같은 이름을 쓰는 창과 프로그램이 모두 AI 하나로 여겨지고 서로 일하는 장면을 고칠 수 있다. 둘 이상이 함께 일할 수 있으면 HTTP 머리글 X-Teseract-As로 저마다 다른 이름을 주거나, 창을 스스로 구별하는 teseract mcp 명령으로 붙어야 한다. 이것은 사람이 MCP 서버 설정에서 정한다. Teseract가 다시 켜진 뒤에는 장면이 예전 이름으로 잡혀 있고 이쪽은 새 이름일 수 있다. 그러면 그 차례가 끝나기를 기다리거나 복사본(scene_copy)에서 일한다.",
};

/// Where a message came from, as far as this part has to know.
pub(crate) trait Peer {
    /// The name of a program that says it is called this. Asked for every tool call.
    fn name(&self, program: &str) -> Result<AiName, Error>;
    /// Whether everybody with the name of this program counts as one, because nothing else says who asks.
    fn is_shared(&self) -> bool;
    /// How the core notices that it is gone.
    fn presence(&self) -> Presence;
    /// Whether nobody waits for the answer to this request any more.
    fn gone(&self, id: &Value) -> Arc<dyn Fn() -> bool + Send + Sync>;
    /// `initialize` arrived from a program with this name.
    fn begin(&self, program: &str) -> Result<(), Error>;
    /// The program that said `initialize`. `None` if nobody did.
    fn begun(&self) -> Option<String>;
}

/// One message from a client.
#[derive(Debug, Clone, PartialEq)]
pub(crate) enum Message {
    Request {
        id: Value,
        method: String,
        params: Map<String, Value>,
    },
    /// Nobody waits for an answer.
    Notification {
        method: String,
        params: Map<String, Value>,
    },
    /// An answer to something this server never asks.
    Response,
}

impl Message {
    /// Reads one message. The error is what to answer.
    pub(crate) fn read(text: &[u8]) -> Result<Self, Value> {
        let value: Value = serde_json::from_slice(text)
            .map_err(|error| failure(None, PARSE_ERROR, &format!("This is not JSON: {error}"), None))?;
        let bad = |why: &str, id: Option<&Value>| Err(failure(id, INVALID_REQUEST, why, None));
        let Value::Object(mut message) = value else {
            return bad("Send one JSON-RPC message at a time, as an object.", None);
        };
        let id = message.remove("id");
        let usable = id.as_ref().filter(|id| id.is_string() || id.is_i64() || id.is_u64());
        if message.get("jsonrpc").and_then(Value::as_str) != Some("2.0") {
            return bad("\"jsonrpc\" must be \"2.0\".", usable);
        }
        let Some(method) = message.get("method") else {
            let is_response = message.contains_key("result") || message.contains_key("error");
            return if is_response { Ok(Self::Response) } else { bad("\"method\" is missing.", usable) };
        };
        let Some(method) = method.as_str().map(str::to_owned) else {
            return bad("\"method\" must be text.", usable);
        };
        let params = match message.remove("params") {
            None | Some(Value::Null) => Map::new(),
            Some(Value::Object(params)) => params,
            Some(_) => return Err(failure(usable, INVALID_PARAMS, "\"params\" must be an object.", None)),
        };
        match (&id, usable) {
            (None, _) => Ok(Self::Notification { method, params }),
            (Some(_), Some(id)) => Ok(Self::Request { id: id.clone(), method, params }),
            (Some(_), None) => bad("\"id\" must be text or a whole number.", None),
        }
    }
}

/// The version a request says it speaks, if it is of the present generation.
pub(crate) fn version_in(params: &Map<String, Value>) -> Option<&Value> {
    params.get("_meta")?.get(VERSION_KEY)
}

/// Whether a request lacks what every request must have, apart from what its method wants.
pub(crate) fn is_malformed(params: &Map<String, Value>, has_session: bool) -> bool {
    match version_in(params) {
        Some(_) => {
            !params.get("_meta").and_then(|meta| meta.get(CAPABILITIES_KEY)).is_some_and(Value::is_object)
        }
        None => !has_session,
    }
}

pub(crate) fn failure(id: Option<&Value>, code: i64, message: &str, data: Option<Value>) -> Value {
    let mut error = json!({ "code": code, "message": message });
    let mut answer = json!({ "jsonrpc": "2.0" });
    if let (Value::Object(error), Some(data)) = (&mut error, data) {
        error.insert("data".to_owned(), data);
    }
    if let Value::Object(answer) = &mut answer {
        if let Some(id) = id {
            answer.insert("id".to_owned(), id.clone());
        }
        answer.insert("error".to_owned(), error);
    }
    answer
}

/// Why a request got no result.
struct Failure {
    code: i64,
    message: String,
    data: Option<Value>,
}

impl Failure {
    fn new(code: i64, message: impl Into<String>) -> Self {
        Self { code, message: message.into(), data: None }
    }
}

/// Which generation a request belongs to.
#[derive(Debug, Clone, PartialEq, Eq)]
enum Era {
    /// With the name of the program, if it says one.
    Modern(String),
    Legacy(String),
}

/// Answers one request.
pub(crate) fn answer(
    core: &Core,
    peer: &dyn Peer,
    id: &Value,
    method: &str,
    params: &Map<String, Value>,
) -> Value {
    match result(core, peer, id, method, params) {
        Ok(result) => json!({ "jsonrpc": "2.0", "id": id, "result": result }),
        Err(Failure { code, message, data }) => failure(Some(id), code, &message, data),
    }
}

fn result(
    core: &Core,
    peer: &dyn Peer,
    id: &Value,
    method: &str,
    params: &Map<String, Value>,
) -> Result<Value, Failure> {
    let lang = core.language();
    if method == "initialize" && version_in(params).is_none() {
        return initialize(peer, params, lang);
    }
    let era = era_of(peer, params)?;
    let shared = peer.is_shared();
    let mut result = match (method, &era) {
        ("server/discover", Era::Modern(_)) => {
            let mut about = json!({
                "supportedVersions": [MODERN],
                "capabilities": { "tools": {} },
                "instructions": INSTRUCTIONS.get(lang).to_owned() + if shared { SHARED.get(lang) } else { "" },
            });
            cacheable(&mut about);
            about
        }
        ("ping", Era::Legacy(_)) => json!({}),
        ("tools/list", _) => {
            if params.get("cursor").is_some_and(|cursor| !cursor.is_null()) {
                return Err(Failure::new(
                    INVALID_PARAMS,
                    "There is only one page of tools, so leave out cursor.",
                ));
            }
            let mut list = json!({ "tools": tools(lang, shared) });
            if matches!(era, Era::Modern(_)) {
                cacheable(&mut list);
            }
            list
        }
        ("tools/call", Era::Modern(program) | Era::Legacy(program)) => {
            call(core, peer, id, program, params, lang)?
        }
        _ => return Err(Failure::new(METHOD_NOT_FOUND, format!("Method not found: {method}"))),
    };
    if let (Era::Modern(_), Value::Object(result)) = (&era, &mut result) {
        result.insert("resultType".to_owned(), "complete".into());
        let meta = result.entry("_meta").or_insert_with(|| json!({}));
        if let Value::Object(meta) = meta {
            meta.insert(SERVER_KEY.to_owned(), server_info());
        }
    }
    Ok(result)
}

fn server_info() -> Value {
    json!({ "name": "teseract", "title": "Teseract", "version": VERSION })
}

fn cacheable(result: &mut Value) {
    if let Value::Object(result) = result {
        result.insert("ttlMs".to_owned(), FRESH_MS.into());
        result.insert("cacheScope".to_owned(), "private".into());
    }
}

/// The present generation says its version with every request. Everybody else has to say `initialize` first.
fn era_of(peer: &dyn Peer, params: &Map<String, Value>) -> Result<Era, Failure> {
    let Some(version) = version_in(params) else {
        return match peer.begun() {
            Some(program) => Ok(Era::Legacy(program)),
            None => Err(Failure::new(
                INVALID_PARAMS,
                format!(
                    "Every request needs {VERSION_KEY} (\"{MODERN}\") and {CAPABILITIES_KEY} in params._meta. \
                     Clients of earlier versions ({}) begin with initialize.",
                    LEGACY.join(", ")
                ),
            )),
        };
    };
    if version.as_str() != Some(MODERN) {
        return Err(Failure {
            code: UNSUPPORTED_VERSION,
            message: "Unsupported protocol version".to_owned(),
            data: Some(json!({ "supported": [MODERN], "requested": version })),
        });
    }
    let meta = params.get("_meta").and_then(Value::as_object);
    if is_malformed(params, false) {
        return Err(Failure::new(INVALID_PARAMS, format!("{CAPABILITIES_KEY} is missing in params._meta.")));
    }
    let name = meta.and_then(|meta| meta.get(CLIENT_KEY)?.get("name")?.as_str());
    Ok(Era::Modern(name.unwrap_or_default().to_owned()))
}

fn initialize(peer: &dyn Peer, params: &Map<String, Value>, lang: Language) -> Result<Value, Failure> {
    let wanted = params.get("protocolVersion").and_then(Value::as_str).unwrap_or_default();
    let version = LEGACY.iter().find(|version| **version == wanted).or(LEGACY.first()).copied();
    let program = params.get("clientInfo").and_then(|info| info.get("name")).and_then(Value::as_str);
    peer.begin(program.unwrap_or_default())
        .map_err(|error| Failure::new(INTERNAL_ERROR, error.message(lang)))?;
    Ok(json!({
        "protocolVersion": version,
        "capabilities": { "tools": {} },
        "serverInfo": server_info(),
        "instructions": INSTRUCTIONS.get(lang),
    }))
}

/// The tools that AI programs may use, always in the order of the table.
fn tools(lang: Language, shared: bool) -> Vec<Value> {
    TOOLS
        .iter()
        .filter(|tool| tool.surfaces.contains(&Surface::Mcp))
        .map(|tool| describe(tool, lang, shared))
        .collect()
}

fn describe(tool: &ToolSpec, lang: Language, shared: bool) -> Value {
    const TURN: Words = Words {
        ko: " 이 장면의 차례가 있어야 한다(turn_take).",
        en: " Needs the turn of the scene (turn_take).",
    };
    const SHARED_TURN: Words = Words {
        ko: " 세션이 없는 HTTP에서는 같은 이름을 쓰는 창과 프로그램이 이 차례를 함께 갖는다. 둘 이상이 일하면 HTTP 머리글 X-Teseract-As로 저마다 다른 이름을 준다.",
        en: " Over HTTP without a session, every window and program with your name shares this turn. If more than one is at work, give each its own name in the HTTP header X-Teseract-As.",
    };
    let mut description = tool.description.get(lang).to_owned();
    if shared && tool.name == "turn_take" {
        description += SHARED_TURN.get(lang);
    }
    if tool.needs_turn {
        description += TURN.get(lang);
    }
    let hints = json!({
        "readOnlyHint": tool.level == ToolLevel::View,
        "destructiveHint": tool.destructive,
        "openWorldHint": tool.open_world,
    });
    json!({
        "name": tool.name,
        "description": description,
        "inputSchema": tool.input_schema(lang),
        "annotations": hints,
    })
}

fn call(
    core: &Core,
    peer: &dyn Peer,
    id: &Value,
    program: &str,
    params: &Map<String, Value>,
    lang: Language,
) -> Result<Value, Failure> {
    let Some(name) = params.get("name").and_then(Value::as_str) else {
        return Err(Failure::new(INVALID_PARAMS, "The name of the tool is missing."));
    };
    if tool(name).is_none() {
        return Err(Failure::new(INVALID_PARAMS, format!("Unknown tool: {name}")));
    }
    let given = params.get("arguments").cloned().unwrap_or_default();
    if !(given.is_object() || given.is_null()) {
        return Err(Failure::new(INVALID_PARAMS, "\"arguments\" must be an object."));
    }
    let name_here = peer.name(program);
    let outcome = name_here.clone().and_then(|ai| {
        let caller = Caller {
            who: Actor::Ai(ai),
            presence: peer.presence(),
            way: Surface::Mcp,
            game: None,
            gone: peer.gone(id),
            agreed: None,
        };
        core.call(&caller, name, given)
    });
    let mut result = match outcome {
        Ok(answer) => {
            let mut content = vec![text(&answer.value)];
            content.extend(answer.pictures.iter().map(|picture| {
                json!({ "type": "image", "data": BASE64.encode(&picture.png), "mimeType": "image/png" })
            }));
            json!({ "content": content, "structuredContent": answer.value, "isError": false })
        }
        Err(error) => tool_error(&error, lang),
    };
    if let (Ok(ai), Value::Object(result)) = (name_here, &mut result) {
        result.insert("_meta".to_owned(), json!({ NAME_KEY: ai }));
    }
    Ok(result)
}

/// A tool that failed is a result, not an error of the protocol: the AI should read it and do better.
fn tool_error(error: &Error, lang: Language) -> Value {
    let body = json!(error.body(lang));
    json!({ "content": [text(&body)], "structuredContent": body, "isError": true })
}

fn text(value: &Value) -> Value {
    json!({ "type": "text", "text": value.to_string() })
}

/// The name in a tool result.
pub(crate) fn name_in(message: &Value) -> Option<AiName> {
    serde_json::from_value(message.get("result")?.get("_meta")?.get(NAME_KEY)?.clone()).ok()
}

/// What a `teseract mcp` answers by itself while no core can be started.
pub(crate) fn no_core(id: &Value, is_call: bool, error: &Error, lang: Language) -> Value {
    if is_call {
        return whole_result(id, tool_error(error, lang));
    }
    let text = format!("{} {}", error.message(lang), error.hint(lang));
    failure(Some(id), INTERNAL_ERROR, &text, None)
}

/// `resultType` belongs to the present generation. Earlier ones ignore it.
fn whole_result(id: &Value, mut result: Value) -> Value {
    if let Value::Object(result) = &mut result {
        result.insert("resultType".to_owned(), "complete".into());
    }
    json!({ "jsonrpc": "2.0", "id": id, "result": result })
}

/// What a `teseract mcp` answers by itself for a request that got lost when the core ended in the middle of it.
pub(crate) fn lost_answer(id: &Value, was_call: bool, lang: Language) -> Value {
    if !was_call {
        return failure(
            Some(id),
            INTERNAL_ERROR,
            "The Teseract core ended before it answered. Try again.",
            None,
        );
    }
    const LOST: Words = Words {
        ko: "Teseract가 답하기 전에 다시 켜졌어요. 부른 일이 됐는지 알 수 없어요.",
        en: "Teseract was started anew before it answered. It is not known whether the call did its work.",
    };
    const FIX: Words = Words {
        ko: "지금 상태를 보고(status, scene_get), 안 됐으면 다시 불러 주세요. 차례도 다시 가져가야 해요(turn_take).",
        en: "Look at the present state (status, scene_get) and call again if it was not done. Take the turn again too (turn_take).",
    };
    let body = json!({ "error": "internal", "message": LOST.get(lang), "hint": FIX.get(lang) });
    whole_result(id, json!({ "content": [text(&body)], "structuredContent": body, "isError": true }))
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;

    #[test]
    fn messages_are_told_apart() {
        let read = |text: &str| Message::read(text.as_bytes());
        let code = |text: &str| read(text).unwrap_err()["error"]["code"].as_i64().unwrap();
        assert!(matches!(
            read(r#"{"jsonrpc":"2.0","id":1,"method":"ping"}"#),
            Ok(Message::Request { id, .. }) if id == 1
        ));
        assert!(matches!(
            read(r#"{"jsonrpc":"2.0","method":"notifications/initialized"}"#),
            Ok(Message::Notification { .. })
        ));
        assert_eq!(read(r#"{"jsonrpc":"2.0","id":1,"result":{}}"#), Ok(Message::Response));
        assert_eq!(code("{"), PARSE_ERROR);
        assert_eq!(code("[]"), INVALID_REQUEST);
        assert_eq!(code(r#"{"id":1,"method":"ping"}"#), INVALID_REQUEST);
        assert_eq!(code(r#"{"jsonrpc":"2.0","id":null,"method":"ping"}"#), INVALID_REQUEST);
        assert_eq!(code(r#"{"jsonrpc":"2.0","id":1.5,"method":"ping"}"#), INVALID_REQUEST);
        assert_eq!(code(r#"{"jsonrpc":"2.0","id":1,"method":"ping","params":[]}"#), INVALID_PARAMS);
        let error = read(r#"{"jsonrpc":"2.0","id":"a","method":5}"#).unwrap_err();
        assert_eq!(error["id"], "a");
        assert!(read("{").unwrap_err().get("id").is_none());
    }

    #[test]
    fn the_descriptions_stand_on_their_own() {
        for lang in [Language::Ko, Language::En] {
            let tools = tools(lang, true);
            assert_eq!(tools.len(), TOOLS.len() - 1);
            assert!(tools.iter().all(|tool| tool["name"] != "trash_empty"));
            for described in &tools {
                let name = described["name"].as_str().unwrap();
                let text = described["description"].as_str().unwrap();
                assert_eq!(text.contains("turn_take)"), tool(name).unwrap().needs_turn, "{name}: {text}");
                assert_eq!(described["inputSchema"]["type"], "object");
            }
            // Every tool the instructions name exists.
            let instructions = INSTRUCTIONS.get(lang).to_owned() + SHARED.get(lang);
            let words = instructions.split(|c: char| !c.is_ascii_alphanumeric() && c != '_');
            const NO_TOOLS: &[&str] = &[
                "taken_over",
                "turn_held",
                "start_tick",
                "target_uuid",
                "degrees_per_second",
                "start_angle",
                "track_entity",
                "follow_rotation",
                "follow_pitch",
                "fog_color",
                "sky_color",
                "night_vision",
                "world_tick",
            ];
            for word in words.filter(|word| word.contains('_') && !NO_TOOLS.contains(word)) {
                assert!(tool(word).is_some(), "{word}");
            }
        }
    }
}
