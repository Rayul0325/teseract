//! The complete tool table. Names, arguments and flags are a fixed contract: change the spec first.

use serde_json::{Value, json};

use crate::ArgType::{Flag, Id, Integer, Json, List, Number, OneOf, OrNull, Text};
use crate::tool::object_schema;
use crate::{
    Anchor, Arg, ArgType, CameraExportFormat, EaseShape, ExportFormat, Falls, Interpolation, Language,
    Settings, Surface, ToolGroup as G, ToolLevel, ToolSpec, TrackKind, Words,
};

const fn read(
    name: &'static str,
    group: G,
    ko: &'static str,
    en: &'static str,
    args: &'static [Arg],
) -> ToolSpec {
    let description = Words { ko, en };
    ToolSpec {
        name,
        group,
        level: ToolLevel::View,
        surfaces: Surface::ALL,
        needs_turn: false,
        destructive: false,
        open_world: false,
        asks_first: false,
        description,
        args,
    }
}

const fn change(
    name: &'static str,
    group: G,
    ko: &'static str,
    en: &'static str,
    args: &'static [Arg],
) -> ToolSpec {
    ToolSpec { level: ToolLevel::Full, ..read(name, group, ko, en, args) }
}

/// A tool that changes the content of a scene.
const fn edit(
    name: &'static str,
    group: G,
    ko: &'static str,
    en: &'static str,
    args: &'static [Arg],
) -> ToolSpec {
    ToolSpec { needs_turn: true, ..change(name, group, ko, en, args) }
}

/// A tool that takes away or replaces what `undo` does not bring back. The trash may, but whoever is asked to allow it
/// should know.
const fn loses(tool: ToolSpec) -> ToolSpec {
    ToolSpec { destructive: true, ..tool }
}

/// A tool whose work can reach beyond what Teseract has on this computer: the internet, or another program.
const fn reaches_out(tool: ToolSpec) -> ToolSpec {
    ToolSpec { open_world: true, ..tool }
}

const fn must(name: &'static str, kind: ArgType, ko: &'static str, en: &'static str) -> Arg {
    Arg { name, required: true, kind, description: Words { ko, en } }
}

const fn may(name: &'static str, kind: ArgType, ko: &'static str, en: &'static str) -> Arg {
    Arg { name, required: false, kind, description: Words { ko, en } }
}

const TICK: ArgType = Integer(0);
const SECONDS: ArgType = Number(0.0);

const CLIENT_ID: Arg = may(
    "client_id",
    Id,
    "녹화할 게임. 빼면 가장 최근에 조작한 게임",
    "The game to record. Left out: the one used last",
);
const RECORDING_ID: Arg = must("recording_id", Id, "녹화본", "The recording");
const SCENE_ID: Arg = must("scene_id", Id, "장면", "The scene");
const TRACK_ID: Arg = must("track_id", Id, "트랙", "The track");
const MARKER_ID: Arg = must("marker_id", Id, "마커", "The marker");
const JOB_ID: Arg = must("job_id", Id, "영상 작업", "The export job");
const CURSOR: Arg = may(
    "cursor",
    Text,
    "다음 쪽을 볼 때 앞 결과의 next_cursor를 넣는다",
    "For the next page: next_cursor of the previous answer",
);
const NEW_NAME: Arg = must("name", Text, "새 이름", "The new name");
const NAME: Arg = may("name", Text, "이름", "The name");
const COLOR: Arg = may("color", Text, "색. #ff8800처럼 쓴다", "The color, written like #ff8800");
const LABEL: Arg = may("label", Text, "짧은 이름", "A short name");
const FROM_TICK: Arg = must("from_tick", TICK, "처음 틱", "The first tick");
const TO_TICK: Arg = must("to_tick", TICK, "마지막 틱", "The last tick");
const TIMES: Arg =
    must("t", List(&SECONDS), "영상 시각(초). 여러 개 가능", "Moments of the video in seconds, one or more");

const WIDTH: Arg = may("width", Integer(1), "그림 너비(픽셀). 기본은 640", "Width in pixels. 640 by default");
const HEIGHT: Arg =
    may("height", Integer(1), "그림 높이(픽셀). 기본은 360", "Height in pixels. 360 by default");
const SCOUT_TICK: Arg = must("tick", TICK, "녹화 틱(1초에 20)", "The recording tick (20 per second)");

/// One entry of `views` in `scout_frames`.
pub const SCOUT_VIEW: &[Arg] = &[
    SCOUT_TICK,
    must("pos", Json(point), "카메라의 자리 [x, y, z]", "Where the camera is [x, y, z]"),
    may(
        "look_at",
        Json(point),
        "바라볼 자리 [x, y, z]. 이것이나 yaw와 pitch 가운데 하나를 준다",
        "The place to look at [x, y, z]. Give this, or yaw and pitch",
    ),
    may("yaw", Json(number), "도. 0은 남쪽, 90은 서쪽", "Degrees. 0 is south, 90 is west"),
    may("pitch", Json(number), "도. 아래를 볼 때 양수", "Degrees. Positive looks down"),
    may(
        "fov",
        Number(1.0),
        "세로 FOV(화각, 도). 기본은 70",
        "Vertical FOV (field of view) in degrees. 70 by default",
    ),
];

/// One entry of `checks` in `scout_sight`.
pub const SCOUT_CHECK: &[Arg] = &[
    SCOUT_TICK,
    must("from", Json(point), "카메라의 자리 [x, y, z]", "Where the camera is [x, y, z]"),
    may(
        "to",
        Json(point),
        "보고 싶은 자리 [x, y, z]. 그 자리의 블록은 가리는 것으로 치지 않는다. to와 to_uuid를 모두 빼면 블록 안인지만 본다",
        "The place to see [x, y, z]. The block at that place does not count as being in the way. Without to and to_uuid, only whether from is inside of a block",
    ),
    may(
        "to_uuid",
        Id,
        "보고 싶은 생물이나 플레이어. 그 틱의 눈까지 잰다",
        "The entity or player to see. Its eyes at that tick count",
    ),
];

/// The fields of one keyframe, shared by `keyframe_set` and `keyframes_set_bulk`.
macro_rules! keyframe_args {
    ($($first:expr)?) => {
        &[
            $($first,)?
            TRACK_ID,
            may(
                "keyframe_id",
                Id,
                "고치거나 옮길 키프레임. 빼면 t로 정한다",
                "The keyframe to change or move. Left out: chosen by t",
            ),
            must("t", SECONDS, "영상 시각(초)", "The moment of the video in seconds"),
            must("value", Json(keyframe_value), "트랙 종류에 맞는 값", "A value of the shape the track needs"),
            may(
                "interpolation",
                OneOf(Interpolation::NAMES),
                "다음 키프레임까지 잇는 방법. 기본은 smooth",
                "The way to the next keyframe. smooth by default",
            ),
            may(
                "tangent_in",
                Json(tangent),
                "들어올 때의 기울기(1초에 바뀌는 값). value와 같은 모양",
                "Slope on arrival (change per second), in the shape of value",
            ),
            may(
                "tangent_out",
                Json(tangent),
                "나갈 때의 기울기(1초에 바뀌는 값). value와 같은 모양",
                "Slope on departure (change per second), in the shape of value",
            ),
            may(
                "reach_in",
                Json(above_zero),
                "들어올 때 핸들의 길이. 앞 구간의 얼마만큼인지(0보다 크고 1 이하, 기본은 1/3). 길수록 이 키프레임 가까이에서 더 오래 천천히 바뀐다. hermite이거나 카메라의 길일 때 쓴다",
                "Length of the handle on arrival, as a part of the stretch before (above 0, up to 1, a third by default). The longer, the longer its slope or speed holds. Used with hermite, and along the path of a camera",
            ),
            may(
                "reach_out",
                Json(above_zero),
                "나갈 때 핸들의 길이. 뒤 구간의 얼마만큼인지. reach_in과 같다",
                "Length of the handle on departure, as a part of the stretch after it. Like reach_in",
            ),
            may(
                "pace_in",
                Number(0.0),
                "camera와 track_entity: 들어올 때 길을 가는 속도. 그 구간의 평균이 1, 멈추면 0. 길은 그대로다. 빼면 키프레임의 반대쪽과 같은 속도라 움찔하지 않는다",
                "camera and track_entity: speed along the path on arrival. 1 is the average of the stretch, 0 a standstill. The path stays. Left out: as fast as on the other side of the keyframe, so that nothing jerks",
            ),
            may(
                "pace_out",
                Number(0.0),
                "camera와 track_entity: 나갈 때 길을 가는 속도. pace_in과 같다",
                "camera and track_entity: speed along the path on departure. Like pace_in",
            ),
        ]
    };
}
const KEYFRAME: &[Arg] = keyframe_args!();

/// Every tool, in the order of the spec.
pub static TOOLS: &[ToolSpec] = &[
    read(
        "status",
        G::Status,
        "코어, 붙은 게임, 영상 작업, 메모리의 지금 상태를 본다.",
        "Shows the core, the connected games, the export jobs and the memory.",
        &[],
    ),
    // Recording
    change(
        "recording_start",
        G::Recording,
        "사람이 켜 둔 게임에서 녹화를 시작한다. 월드나 서버에 들어가 있어야 한다.",
        "Starts recording in the user's game. It must be in a world or on a server.",
        &[CLIENT_ID, may("name", Text, "녹화본 이름", "A name for the recording")],
    ),
    change(
        "recording_pause",
        G::Recording,
        "녹화를 잠시 멈춘다. 멈춘 동안은 녹화본에 들어가지 않는다.",
        "Pauses the recording. The paused time is not part of it.",
        &[CLIENT_ID],
    ),
    change(
        "recording_resume",
        G::Recording,
        "잠시 멈춘 녹화를 이어서 한다.",
        "Goes on with a paused recording.",
        &[CLIENT_ID],
    ),
    change(
        "recording_stop",
        G::Recording,
        "녹화를 끝내고 녹화본으로 남긴다.",
        "Ends the recording and keeps it.",
        &[CLIENT_ID],
    ),
    loses(change(
        "recording_cancel",
        G::Recording,
        "녹화를 취소한다. 휴지통으로 가며 되살릴 수 있다.",
        "Cancels the recording. It goes to the trash and can be restored.",
        &[CLIENT_ID],
    )),
    change(
        "marker_add",
        G::Recording,
        "녹화 중인 지금 순간에 마커를 찍는다.",
        "Marks the present moment of the recording in progress.",
        &[CLIENT_ID, LABEL, COLOR],
    ),
    // Saved recordings
    read("recordings_list", G::Recordings, "녹화본 목록을 본다.", "Lists the recordings.", &[CURSOR]),
    read(
        "recording_info",
        G::Recordings,
        "녹화본 하나의 정보를 본다.",
        "Shows the facts about one recording.",
        &[RECORDING_ID],
    ),
    change(
        "recording_import",
        G::Recordings,
        "플래시백이 만든 녹화본 파일(.zip, 마인크래프트 26.4 계열)을 가져와 새 녹화본으로 만든다. 원래 파일은 읽기만 한다. 바로 돌아오고, 뒤쪽 게임이 만드는 동안 import_status로 본다.",
        "Brings in a recording file of Flashback (.zip, Minecraft 26.4 and 26.4.1) as a new recording. The file is only read. Answers at once; a background game does the work, see import_status.",
        &[
            must(
                "path",
                Text,
                "이 컴퓨터에 있는 파일의 전체 경로",
                "The full path of the file on this computer",
            ),
            may(
                "name",
                Text,
                "새 녹화본의 이름. 빼면 원래 이름",
                "A name for the new recording. Left out: its old one",
            ),
        ],
    ),
    read(
        "import_status",
        G::Recordings,
        "가져오는 녹화본이 어디까지 됐는지, 무엇을 못 가져왔는지 본다.",
        "Shows how far recordings are that are being brought in, and what could not come along.",
        &[may("recording_id", Id, "하나만 볼 때 그 녹화본", "Only this one")],
    ),
    loses(change(
        "import_cancel",
        G::Recordings,
        "녹화본 가져오기를 그만둔다. 만들던 것은 남지 않는다.",
        "Stops bringing in a recording. Nothing of it is left.",
        &[RECORDING_ID],
    )),
    loses(change(
        "recording_rename",
        G::Recordings,
        "녹화본의 이름을 바꾼다.",
        "Renames a recording.",
        &[RECORDING_ID, NEW_NAME],
    )),
    loses(change(
        "recording_delete",
        G::Recordings,
        "녹화본을 그 장면들과 함께 휴지통으로 옮긴다. 되살릴 수 있다.",
        "Moves a recording and its scenes to the trash. They can be restored.",
        &[RECORDING_ID],
    )),
    change(
        "marker_insert",
        G::Recordings,
        "끝난 녹화본의 원하는 틱에 마커를 넣는다.",
        "Adds a marker at a chosen tick of a finished recording.",
        &[RECORDING_ID, must("tick", TICK, "녹화 틱", "The recording tick"), LABEL, COLOR],
    ),
    loses(change(
        "marker_update",
        G::Recordings,
        "마커의 이름이나 색을 바꾼다.",
        "Changes the name or color of a marker.",
        &[
            RECORDING_ID,
            MARKER_ID,
            may("label", OrNull(&Text), "짧은 이름. null이면 지운다", "A short name. null removes it"),
            COLOR,
        ],
    )),
    loses(change(
        "marker_remove",
        G::Recordings,
        "마커를 지운다.",
        "Removes a marker.",
        &[RECORDING_ID, MARKER_ID],
    )),
    // Summary
    read(
        "summary_at",
        G::Summary,
        "한 틱에 누가 어디 있었는지, 녹화한 사람의 눈과 월드의 상태를 본다. 게임이 꺼져 있어도 된다.",
        "Shows who was where at one tick, with the eyes of the recorder and the world. Works without the game.",
        &[RECORDING_ID, must("tick", TICK, "녹화 틱(1초에 20)", "The recording tick (20 per second)")],
    ),
    read(
        "summary_entity_path",
        G::Summary,
        "생물이나 플레이어 하나가 지나간 길을 본다.",
        "Shows the path of one entity or player.",
        &[
            RECORDING_ID,
            must("uuid", Id, "생물이나 플레이어의 uuid", "The uuid of the entity or player"),
            FROM_TICK,
            TO_TICK,
            may(
                "step",
                Integer(1),
                "몇 틱마다 하나씩 볼지. 기본은 1",
                "Ticks between two points. 1 by default",
            ),
        ],
    ),
    read(
        "summary_entities_in_range",
        G::Summary,
        "어떤 구간에 나온 생물과 플레이어를 본다. radius를 주면 그 구간에 누구에게서 그 거리 안까지 온 것만, 가장 가까웠던 거리와 그 틱(nearest)과 함께 본다.",
        "Shows the entities and players that appear in a range. With radius, only those that came so near to somebody in that range, with the smallest distance and its tick (nearest).",
        &[
            RECORDING_ID,
            FROM_TICK,
            TO_TICK,
            may(
                "near_uuid",
                Id,
                "누구에게서 잰 거리인지. 빼면 녹화한 사람",
                "Whose distance counts. Left out: the one who recorded",
            ),
            may(
                "radius",
                Number(0.0),
                "몇 블록 안까지 온 것만 볼지. near_uuid만 주고 빼면 모두를 거리와 함께 본다",
                "Only those that came within so many blocks. With near_uuid alone, all are shown with their distance",
            ),
        ],
    ),
    read(
        "summary_block_changes",
        G::Summary,
        "어떤 구간에 어느 자리의 블록이 무엇으로 바뀌었는지 틱과 함께 본다. 놓거나 부순 때를 찾을 때 쓴다. 누가 바꿨는지는 녹화본의 요약에 없다. before는 바뀌기 전의 블록이고, 확실히 알 때만 있다. 게임이 꺼져 있어도 된다.",
        "Shows which blocks changed in a range: the tick, the place and what the block became. Use it to find when something was placed or broken. The summary does not know who did it. before is the block that was there, only where that is certain. Works without the game.",
        &[
            RECORDING_ID,
            FROM_TICK,
            TO_TICK,
            may(
                "near",
                Json(point),
                "이 자리 [x, y, z] 둘레만 본다. radius와 함께 쓴다",
                "Only around this place [x, y, z]. Goes with radius",
            ),
            may("radius", Number(0.0), "near에서 몇 블록 안까지", "Within so many blocks of near"),
            CURSOR,
        ],
    ),
    read(
        "markers_list",
        G::Summary,
        "녹화본의 마커 목록을 본다.",
        "Lists the markers of a recording.",
        &[RECORDING_ID, CURSOR],
    ),
    // Scenes
    read(
        "scenes_list",
        G::Scenes,
        "녹화본의 장면 목록을 본다.",
        "Lists the scenes of a recording.",
        &[RECORDING_ID, CURSOR],
    ),
    read(
        "scene_get",
        G::Scenes,
        "장면 하나를 트랙과 키프레임까지 모두 본다.",
        "Shows one scene with all its tracks and keyframes.",
        &[SCENE_ID],
    ),
    change(
        "scene_create",
        G::Scenes,
        "녹화본에 빈 장면을 새로 만든다.",
        "Makes a new, empty scene for a recording.",
        &[
            RECORDING_ID,
            NAME,
            may(
                "start_tick",
                TICK,
                "영상 0초에 해당하는 녹화 틱. 기본은 0",
                "The recording tick at second 0 of the video. 0 by default",
            ),
        ],
    ),
    change(
        "scene_copy",
        G::Scenes,
        "장면을 복사해 새 작업 공간을 만든다. 차례가 없어도 된다.",
        "Copies a scene into a new place to work. No turn needed.",
        &[SCENE_ID, may("name", Text, "복사본 이름", "A name for the copy")],
    ),
    edit("scene_rename", G::Scenes, "장면의 이름을 바꾼다.", "Renames a scene.", &[SCENE_ID, NEW_NAME]),
    edit(
        "scene_set_range",
        G::Scenes,
        "장면이 시작하는 녹화 틱과 영상으로 내보낼 구간을 정한다. 뺀 것은 그대로 둔다.",
        "Sets where the scene starts in the recording and which part becomes the video. What is left out stays.",
        &[
            SCENE_ID,
            may(
                "start_tick",
                TICK,
                "영상 0초에 해당하는 녹화 틱",
                "The recording tick at second 0 of the video",
            ),
            may(
                "in_point",
                OrNull(&SECONDS),
                "인 점: 영상이 시작할 시각(초). null이면 첫 키프레임",
                "The in point: where the video begins, in seconds. null: the first keyframe",
            ),
            may(
                "out_point",
                OrNull(&SECONDS),
                "아웃 점: 영상이 끝날 시각(초). null이면 마지막 키프레임",
                "The out point: where the video ends, in seconds. null: the last keyframe",
            ),
        ],
    ),
    edit(
        "scene_set_export_settings",
        G::Scenes,
        "장면의 영상 설정을 바꾼다. 뺀 것은 그대로 둔다.",
        "Changes how the video of a scene is made. What is left out stays.",
        &[SCENE_ID, must("settings", Json(export_settings), "바꿀 설정", "The settings to change")],
    ),
    edit(
        "scene_set_visible",
        G::Scenes,
        "장면에서 무엇을 보이고 숨길지 정한다. 한 번 정하면 장면 내내 그렇다. 뺀 것은 그대로 두고, null이면 정하지 않은 것으로 되돌린다. 좁은 것이 이긴다: 하나가 그 종류를, 종류가 모두를 이긴다. 그래서 {\"players\": false, \"<주인공 uuid>\": true}는 주인공만 남긴다. 하나라도 틀리면 아무것도 바뀌지 않는다.",
        "Chooses what a scene shows and hides, for all of the scene. What is left out stays, null takes a choice back. The narrower entry wins: a single one over its kind, a kind over all. So {\"players\": false, \"<uuid of the hero>\": true} leaves only the hero. If one entry is wrong, nothing changes.",
        &[
            SCENE_ID,
            must(
                "visible",
                Json(visible),
                "이름마다 true(보이기), false(숨기기), null(정하지 않음). 쓸 수 있는 이름: blocks, entities(플레이어가 아닌 생물과 물건 모두), players, particles, beacon_beams, block:minecraft:oak_leaves처럼 블록 한 종류, entity:minecraft:zombie처럼 생물 한 종류, particle:minecraft:smoke처럼 입자 한 종류, 생물이나 플레이어의 uuid, nametag:<uuid>(그 하나의 이름표. show_nametags보다 앞선다)",
                "true (shown), false (hidden) or null (no choice) for each name. Names: blocks, entities (all creatures and things but players), players, particles, beacon_beams, one kind such as block:minecraft:oak_leaves, entity:minecraft:zombie or particle:minecraft:smoke, the uuid of an entity or player, nametag:<uuid> (the name of a single one; it goes before show_nametags)",
            ),
        ],
    ),
    loses(edit(
        "scene_delete",
        G::Scenes,
        "장면을 휴지통으로 옮긴다. 되살릴 수 있다.",
        "Moves a scene to the trash. It can be restored.",
        &[SCENE_ID],
    )),
    // Turn
    change(
        "turn_take",
        G::Turn,
        "장면을 고칠 차례를 가져온다. 사람이 되찾은 장면이나 다른 AI가 고치는 장면은 가져올 수 없다.",
        "Takes the turn to change a scene. Not possible while a person took it back or another AI has it.",
        &[SCENE_ID],
    ),
    change(
        "turn_release",
        G::Turn,
        "차례를 놓는다. 일이 끝나면 바로 놓는다.",
        "Lets go of the turn. Do this as soon as the work is done.",
        &[SCENE_ID],
    ),
    read(
        "turn_status",
        G::Turn,
        "지금 누가 장면을 고치는 중인지 본다.",
        "Shows who is working on a scene.",
        &[SCENE_ID],
    ),
    // Tracks
    edit(
        "track_add",
        G::Tracks,
        "장면에 트랙을 더한다. track_entity, orbit, camera_shake는 settings가 있어야 하고, 키프레임이 2개 이상 있어야 하며 첫 키프레임부터 마지막 키프레임까지만 작동한다. timelapse는 키프레임이 정확히 2개여야 하고, 그 사이에서만 작동하며, 둘째의 녹화 틱이 첫째보다 앞설 수 없다. 나머지 트랙은 키프레임 하나로도 장면 내내 작동한다. fog, fog_color, sky_color, weather, night_vision은 세상의 모습을 바꾼다. 하나면 설정이고 둘이면 서서히 바뀌며, 이 키프레임은 영상의 길이를 바꾸지 않는다.",
        "Adds a track to a scene. track_entity, orbit and camera_shake need settings and at least two keyframes: they work only from their first to their last keyframe. timelapse takes exactly two keyframes and works only between them, and the recording tick of the second cannot be earlier than the first. The other tracks work during the whole scene, also with one keyframe. fog, fog_color, sky_color, weather and night_vision change how the world looks: one keyframe is a setting, two make it change slowly, and they do not count for the length of the video.",
        &[
            SCENE_ID,
            must("kind", OneOf(TrackKind::NAMES), "트랙 종류", "The kind of track"),
            may("settings", Json(track_settings), "그 종류의 설정", "The settings of that kind"),
            NAME,
            COLOR,
        ],
    ),
    edit(
        "track_update",
        G::Tracks,
        "트랙의 이름, 색, 순서, 켜고 끄기, 설정을 바꾼다. 뺀 것은 그대로 둔다.",
        "Changes the name, color, order, on or off, or settings of a track. What is left out stays.",
        &[
            SCENE_ID,
            TRACK_ID,
            NAME,
            COLOR,
            may(
                "order",
                Integer(0),
                "위에서 몇 번째인지. 0이 맨 위이고, 겹치면 위가 이긴다",
                "The place from the top. 0 is the top, and the upper track wins",
            ),
            may("enabled", Flag, "켜기(true)나 끄기(false)", "On (true) or off (false)"),
            may("settings", Json(track_settings), "바꿀 설정", "The settings to change"),
        ],
    ),
    edit(
        "track_remove",
        G::Tracks,
        "트랙을 키프레임과 함께 지운다.",
        "Removes a track with its keyframes.",
        &[SCENE_ID, TRACK_ID],
    ),
    // Keyframes
    edit(
        "keyframe_set",
        G::Keyframes,
        "키프레임 하나를 넣는다. 같은 시각에 이미 있으면 바꿔 쓴다. keyframe_id를 주면 그 키프레임을 고치고 시각(t)도 옮긴다. 옮긴 자리에 같은 트랙의 다른 키프레임이 있으면 그것을 대신한다.",
        "Sets one keyframe. Replaces the one at the same moment. With keyframe_id, changes that keyframe and moves it to t; another keyframe of the track already at t is replaced.",
        keyframe_args!(SCENE_ID),
    ),
    edit(
        "keyframe_remove",
        G::Keyframes,
        "키프레임 하나를 지운다.",
        "Removes one keyframe.",
        &[SCENE_ID, must("keyframe_id", Id, "키프레임", "The keyframe")],
    ),
    edit(
        "keyframes_set_bulk",
        G::Keyframes,
        "키프레임 여러 개를 한 번에 넣는다. 되돌리기도 한 번에 된다. keyframe_id를 준 것은 그 키프레임을 고치고 시각(t)도 옮긴다. 옮긴 자리에 같은 트랙의 다른 키프레임이 있으면 그것을 대신한다.",
        "Sets many keyframes at once. One undo takes them all back. An item with keyframe_id changes that keyframe and moves it to t; another keyframe of the track already at t is replaced.",
        &[SCENE_ID, must("keyframes", List(&Json(keyframe)), "키프레임들", "The keyframes")],
    ),
    edit(
        "keyframes_stretch",
        G::Keyframes,
        "키프레임 여러 개의 간격을 한 번에 늘이거나 줄인다. pivot의 시각은 그대로 있고, 나머지는 거기서 떨어진 시간에 factor를 곱한 자리로 간다. 기울기도 맞춰 바꿔 곡선의 모양이 그대로다. 0초보다 앞이나 다른 키프레임 위로 가게 되면 아무것도 바꾸지 않는다.",
        "Stretches or shrinks the time between many keyframes at once. The moment pivot stays, and every keyframe goes to factor times its distance from it. Slopes change along, so the curves keep their shape. If one would land before second 0 or on another keyframe, nothing changes.",
        &[
            SCENE_ID,
            must("keyframe_ids", List(&Id), "키프레임들", "The keyframes"),
            must("pivot", SECONDS, "움직이지 않는 시각(초)", "The moment that stays, in seconds"),
            must(
                "factor",
                Number(0.01),
                "몇 배로 늘일지. 2면 두 배로 느려지고 0.5면 두 배로 빨라진다. 0.01에서 100",
                "How many times longer. 2 is half as fast, 0.5 twice as fast. 0.01 to 100",
            ),
        ],
    ),
    edit(
        "keyframes_ease",
        G::Keyframes,
        "키프레임 사이의 움직임에 미리 만든 모양을 준다. 한 트랙에서 이어진 키프레임들은 한 움직임이다: 첫 키프레임에서 출발하고 마지막에서 멈추며, 그 사이는 멈추지 않고 지나간다. 하나만 주면 그 키프레임에서 어떻게 들어오고 나가는지다(gentle_stop은 앞 구간, gentle_start는 뒤 구간, gentle은 양쪽, even과 sudden은 뒤 구간 전체, 마지막 키프레임이면 앞 구간 전체). camera와 track_entity에서는 언제 빠르고 느린지만 바뀌고 길은 그대로다.",
        "Gives the moves between keyframes a ready-made shape. Keyframes that follow each other on a track are one move: it starts at the first, stops at the last and passes those between without stopping. A single one means how the camera arrives at that keyframe and leaves it (gentle_stop the stretch before it, gentle_start the one after it, gentle both, even and sudden all of the stretch after it, or before the last one). On camera and track_entity only the speed changes, the path stays.",
        &[
            SCENE_ID,
            must("keyframe_ids", List(&Id), "키프레임들", "The keyframes"),
            must(
                "shape",
                OneOf(EaseShape::NAMES),
                "gentle_start: Ease In, 천천히 출발. gentle_stop: Ease Out, 천천히 멈춤. gentle: Ease In/Out, 둘 다. even: 등속, 구간마다 같은 속도. sudden: 홀드, 그대로 있다가 바로 바뀜. auto: 자동, 정한 것을 지움",
                "gentle_start: Ease In, starts slowly. gentle_stop: Ease Out, stops slowly. gentle: Ease In/Out, both. even: Constant, one speed in each stretch. sudden: Hold, stays, then jumps. auto: Auto, takes back what was chosen",
            ),
        ],
    ),
    edit(
        "keyframes_one_speed",
        G::Keyframes,
        "카메라가 이어진 키프레임들을 처음부터 끝까지 한 속도로 지나가게 한다. 그러려고 가운데 키프레임의 시각(t)이 움직인다. 처음과 마지막 키프레임의 시각과 길의 모양은 그대로다. camera와 track_entity에만 쓴다. 다른 트랙의 키프레임은 따라 움직이지 않는다.",
        "Makes the camera go over keyframes that follow each other at one speed from the first to the last. For that the moments (t) of those between them change. The first and the last keyframe and the path stay. Only for camera and track_entity. Keyframes of other tracks do not move along.",
        &[SCENE_ID, must("keyframe_ids", List(&Id), "키프레임들. 두 개 이상", "The keyframes, two or more")],
    ),
    // Undo
    edit(
        "undo",
        G::Undo,
        "누가 했든 마지막으로 고친 것 하나를 되돌린다.",
        "Takes back the last change, whoever made it.",
        &[SCENE_ID],
    ),
    edit("redo", G::Undo, "되돌린 것 하나를 다시 한다.", "Does the last undone change again.", &[SCENE_ID]),
    edit(
        "undo_ai_turn",
        G::Undo,
        "AI가 한 차례 동안 고친 것을 한 번에 되돌린다. 그 뒤에 다른 쪽이 고친 것은 그대로 둔다.",
        "Takes back everything an AI changed in one turn. What others changed after that stays.",
        &[
            SCENE_ID,
            may(
                "turn_id",
                Id,
                "되돌릴 차례. 빼면 가장 최근 AI 차례",
                "The turn to take back. Left out: the latest AI turn",
            ),
        ],
    ),
    // Camera
    read(
        "camera_at",
        G::Camera,
        "그 시각에 카메라가 어디서 어디를 보는지, 그때 화면에 나오는 녹화 틱(world_tick)이 몇인지 숫자로 본다. 영상의 초를 녹화 틱으로 바꿀 때도 쓴다. 게임이 꺼져 있어도 된다.",
        "Shows in numbers where the camera is and looks at those moments, and which recording tick is on screen then (world_tick). Also the way to turn seconds of the video into recording ticks. Works without the game.",
        &[SCENE_ID, TIMES],
    ),
    reaches_out(read(
        "scout_frames",
        G::Preview,
        "장면 없이 녹화본을 둘러본다. 정한 틱에 정한 자리에서 본 모습을 그림(PNG)으로 받는다. 장면을 만들지도 바꾸지도 않고 차례도 필요 없다. 키프레임을 넣기 전에 자리를 고를 때 쓴다. 뒤쪽 게임이 그리며, 다 그릴 때까지 기다린다.",
        "Looks around in a recording without a scene: PNG pictures from places you choose, at ticks you choose. Makes and changes no scene and needs no turn. Use it to find good places before you set keyframes. A background game draws them; the call waits for it.",
        &[
            RECORDING_ID,
            must("views", List(&Json(scout_view)), "볼 곳들. 32개까지", "What to look at. Up to 32"),
            WIDTH,
            HEIGHT,
        ],
    )),
    reaches_out(read(
        "scout_sight",
        G::Preview,
        "그림 없이 숫자로 시야를 확인한다. 카메라 자리가 블록 안인지, 두 자리 사이나 어떤 생물과의 사이를 무엇이 가리는지 알려 준다. 처음 가리는 것(obstacle)과 처음 만나는 단단한 블록(first_solid)이 따로 나온다. 생물은 가리는 것으로 치지 않는다. 장면이 필요 없다. 뒤쪽 게임이 답한다.",
        "Checks sight in numbers, without a picture: whether a camera place is inside of a block, and what stands between two places or between a place and an entity. The first thing in the way (obstacle) and the first solid block (first_solid) are told apart. Entities do not count as being in the way. Needs no scene. A background game answers.",
        &[
            RECORDING_ID,
            must("checks", List(&Json(scout_check)), "확인할 것들. 200개까지", "What to check. Up to 200"),
        ],
    )),
    reaches_out(read(
        "preview_frames",
        G::Preview,
        "그 시각의 장면을 그림(PNG)으로 받는다. 화면에 나온 녹화 틱(world_tick)도 함께 온다. 뒤쪽 게임이 그리며, 다 그릴 때까지 기다린다.",
        "Draws the scene at those moments as PNG pictures, each with the recording tick on it (world_tick). A background game draws them; the call waits for it.",
        &[SCENE_ID, TIMES, WIDTH, HEIGHT],
    )),
    // Video
    reaches_out(change(
        "export_start",
        G::Export,
        "장면들을 영상으로 내보내는 일을 맡긴다. 기다리지 않고 장면마다 job_id나 오류를 바로 돌려준다.",
        "Asks for videos of scenes. Answers at once with a job_id or an error for each scene.",
        &[
            must("scene_ids", List(&Id), "영상으로 내보낼 장면들", "The scenes to export as videos"),
            may(
                "settings",
                Json(export_settings),
                "이번에만 바꿔 쓸 설정. 뺀 것은 장면의 설정을 따른다",
                "Settings for this time only. What is left out follows the scene",
            ),
        ],
    )),
    read(
        "export_status",
        G::Export,
        "영상 작업이 어디까지 됐는지 본다.",
        "Shows how far export jobs are.",
        &[may(
            "job_id",
            Id,
            "영상 작업. 빼면 끝나지 않은 작업 모두",
            "The export job. Left out: all unfinished jobs",
        )],
    ),
    change("export_pause", G::Export, "영상 작업을 멈춘다.", "Pauses an export job.", &[JOB_ID]),
    reaches_out(change(
        "export_resume",
        G::Export,
        "멈췄거나 실패한 영상 작업을 이어서 한다. 이미 내보낸 부분은 살린다.",
        "Goes on with a paused or failed export job. What is done is kept.",
        &[JOB_ID],
    )),
    loses(change("export_cancel", G::Export, "영상 작업을 취소한다.", "Cancels an export job.", &[JOB_ID])),
    read("exports_list", G::Export, "영상 작업 목록을 본다.", "Lists the export jobs.", &[CURSOR]),
    loses(change(
        "export_delete",
        G::Export,
        "내보낸 영상 파일을 휴지통으로 옮긴다. 되살릴 수 있다.",
        "Moves the files of an export to the trash. They can be restored.",
        &[JOB_ID],
    )),
    // Camera data
    change(
        "camera_export",
        G::CameraExport,
        "카메라 움직임을 다른 프로그램에서 쓸 파일로 내보낸다. JSON은 언제나 함께 나온다. 게임이 꺼져 있어도 된다.",
        "Writes the camera movement to files for other programs. JSON is always included. Works without the game.",
        &[
            SCENE_ID,
            must(
                "formats",
                List(&OneOf(CameraExportFormat::NAMES)),
                "파일 종류. ae_jsx는 애프터이펙트, blender_glb는 블렌더",
                "The kinds of file. ae_jsx is for After Effects, blender_glb for Blender",
            ),
        ],
    ),
    // Trash
    read("trash_list", G::Trash, "휴지통에 든 것을 본다.", "Lists what is in the trash.", &[CURSOR]),
    change(
        "trash_restore",
        G::Trash,
        "휴지통에 든 것을 되살린다.",
        "Restores something from the trash.",
        &[must("item_id", Id, "휴지통 항목", "The trash item")],
    ),
    loses(ToolSpec {
        surfaces: &[Surface::Cli, Surface::Editor],
        asks_first: true,
        ..change(
            "trash_empty",
            G::Trash,
            "휴지통을 비운다. 되살릴 수 없다.",
            "Empties the trash. This cannot be undone.",
            &[],
        )
    }),
    // Settings
    read("settings_get", G::Settings, "설정을 모두 본다.", "Shows all settings.", &[]),
    reaches_out(loses(change(
        "settings_set",
        G::Settings,
        "설정 하나를 바꾼다.",
        "Changes one setting.",
        &[
            must("key", OneOf(Settings::KEYS), "설정 이름", "The name of the setting"),
            must(
                "value",
                Json(setting_value),
                "새 값. null이나 빈 글자는 폴더와 파일 설정을 기본으로 되돌린다",
                "The new value. null or empty text puts a folder or file setting back to its default",
            ),
        ],
    ))),
];

fn scout_view(lang: Language) -> Value {
    object_schema(SCOUT_VIEW, lang)
}

fn scout_check(lang: Language) -> Value {
    object_schema(SCOUT_CHECK, lang)
}

fn setting_value(_: Language) -> Value {
    json!({"type": ["string", "number", "boolean", "null"]})
}

fn keyframe(lang: Language) -> Value {
    object_schema(KEYFRAME, lang)
}

/// The names are read by `Thing`.
fn visible(_: Language) -> Value {
    json!({"type": "object", "additionalProperties": {"type": ["boolean", "null"]}})
}

fn point(_: Language) -> Value {
    json!({"type": "array", "items": {"type": "number"}, "minItems": 3, "maxItems": 3})
}

fn number(_: Language) -> Value {
    json!({"type": "number"})
}

fn above_zero(_: Language) -> Value {
    json!({"type": "number", "exclusiveMinimum": 0})
}

fn above_zero_or_null(_: Language) -> Value {
    json!({"type": ["number", "null"], "exclusiveMinimum": 0})
}

fn even(_: Language) -> Value {
    json!({"type": "integer", "minimum": 2, "multipleOf": 2})
}

fn whole_u32(_: Language) -> Value {
    json!({"type": "integer", "minimum": 0, "maximum": u32::MAX})
}

/// What a keyframe may hold. The tool does not know the kind of the track, so `speed` has an entry of its
/// own to show its limit; `KeyframeValue::fits` enforces it.
fn keyframe_value(lang: Language) -> Value {
    const SPEED: Words = Words {
        ko: "speed: 배율. 0이면 멈춤, 음수는 안 됨",
        en: "speed: how many times faster. 0 stops, never negative",
    };
    const NUMBER: Words = Words {
        ko: "fov와 roll은 도, time_of_day는 하루 중 틱(하루가 24000), timelapse는 녹화 틱(키프레임은 정확히 2개, 둘째가 첫째보다 앞설 수 없음)",
        en: "fov and roll: degrees. time_of_day: ticks of a 24000-tick day. timelapse: recording tick (exactly two keyframes, the second not earlier than the first)",
    };
    const BRIGHT: Words = Words {
        ko: "night_vision: 0이면 어두운 그대로, 1이면 가장 밝게",
        en: "night_vision: 0 is as dark as it is, 1 the brightest",
    };
    let numbers = [
        json!({"type": "number", "minimum": 0, "description": SPEED.get(lang)}),
        json!({"type": "number", "minimum": 0, "maximum": 1, "description": BRIGHT.get(lang)}),
        json!({"type": "number", "description": NUMBER.get(lang)}),
    ];
    let mut shapes = one_of_the_shapes(numbers.into(), lang);
    // A slope has the same shapes and no limits.
    for shape in shapes["anyOf"].as_array_mut().into_iter().flatten() {
        let Some(fields) = shape.get_mut("properties").and_then(Value::as_object_mut) else { continue };
        for (name, field) in fields {
            let kind = match name.as_str() {
                "start" | "end" => TrackKind::Fog,
                "red" | "green" | "blue" => TrackKind::SkyColor,
                "rain" | "thunder" => TrackKind::Weather,
                _ => continue,
            };
            if let Some((least, most)) = kind.limits() {
                field["minimum"] = json!(least);
                field["maximum"] = json!(most);
            }
        }
    }
    shapes
}

/// A slope in the shape of the value. Any number may be negative.
fn tangent(lang: Language) -> Value {
    one_of_the_shapes(vec![json!({"type": "number"})], lang)
}

/// The numbers given, or one of the object shapes of `KeyframeValue`.
fn one_of_the_shapes(mut shapes: Vec<Value>, lang: Language) -> Value {
    const CAMERA: &[Arg] = &[
        must(
            "pos",
            Json(point),
            "camera: 카메라 눈의 자리 [x, y, z]",
            "camera: the eye of the camera [x, y, z]",
        ),
        must("yaw", Json(number), "도. 0은 남쪽, 90은 서쪽", "Degrees. 0 is south, 90 is west"),
        must("pitch", Json(number), "도. 아래를 볼 때 양수", "Degrees. Positive looks down"),
    ];
    const FOLLOW: &[Arg] = &[
        must(
            "offset",
            Json(point),
            "track_entity: 대상에서 떨어진 거리. follow_rotation이 켜져 있으면 [오른쪽, 위, 앞], 꺼져 있으면 [x, y, z]",
            "track_entity: distance from the target. [right, up, forward] with follow_rotation, [x, y, z] without",
        ),
        may(
            "yaw",
            Json(number),
            "카메라를 오른쪽으로 더 돌리는 각도. 기본은 0. 앞에서 얼굴을 보려면 180",
            "Degrees the camera is turned to the right. 0 by default. 180 looks back at the face from in front",
        ),
        may(
            "pitch",
            Json(number),
            "아래로 더 숙이는 각도. 기본은 0",
            "Degrees the camera is turned down. 0 by default",
        ),
        may(
            "roll",
            Json(number),
            "더 기울이는 각도. 양수면 시계 방향. 기본은 0",
            "Degrees the camera is tilted, clockwise if positive. 0 by default",
        ),
    ];
    const ORBIT: &[Arg] = &[
        must("radius", Json(number), "orbit: 가운데에서 떨어진 거리", "orbit: distance from the center"),
        must("height", Json(number), "가운데보다 얼마나 높은지", "How far above the center"),
        must(
            "degrees_per_second",
            Json(number),
            "1초에 도는 각도. 양수면 위에서 볼 때 시계 방향",
            "Degrees per second. Positive is clockwise from above",
        ),
    ];
    const SHAKE: &[Arg] = &[
        must(
            "intensity",
            Json(number),
            "camera_shake: 가장 크게 흔들리는 각도",
            "camera_shake: the largest angle",
        ),
        must("frequency", Json(number), "1초에 흔들리는 횟수", "Shakes per second"),
    ];
    const FOG: &[Arg] = &[
        must(
            "start",
            Json(number),
            "fog: 카메라에서 몇 블록부터 흐려지는지",
            "fog: blocks from the camera to where it begins",
        ),
        must(
            "end",
            Json(number),
            "몇 블록부터 안개만 보이는지. start보다 커야 한다",
            "Blocks to where nothing but fog is seen. Larger than start",
        ),
    ];
    const COLOR: &[Arg] = &[
        must("red", Json(number), "fog_color와 sky_color: 빨강, 0에서 255", "fog_color, sky_color: 0 to 255"),
        must("green", Json(number), "초록, 0에서 255", "0 to 255"),
        must("blue", Json(number), "파랑, 0에서 255", "0 to 255"),
    ];
    const WEATHER: &[Arg] = &[
        must(
            "rain",
            Json(number),
            "weather: 비나 눈. 0은 맑음, 1은 가장 셈",
            "weather: rain or snow, 0 to 1",
        ),
        must(
            "thunder",
            Json(number),
            "천둥 구름. 0에서 1. 비가 오는 만큼만 보인다",
            "Dark thunder clouds, 0 to 1. Seen only as far as it rains",
        ),
    ];
    let all = [CAMERA, FOLLOW, ORBIT, SHAKE, FOG, COLOR, WEATHER];
    shapes.extend(all.map(|fields| object_schema(fields, lang)));
    json!({"anyOf": shapes})
}

/// The settings of every track kind in one object. `TrackSettings::new` checks them against the kind.
fn track_settings(lang: Language) -> Value {
    const FIELDS: &[Arg] = &[
        may(
            "target_uuid",
            Id,
            "track_entity와 orbit: 따라갈 생물이나 플레이어",
            "track_entity and orbit: the entity or player to follow",
        ),
        may(
            "anchor",
            OneOf(Anchor::NAMES),
            "track_entity: 대상의 어디를 따라갈지. head는 눈높이, body는 키의 절반, root는 발",
            "track_entity: the point to follow. head is the eyes, body half the height, root the feet",
        ),
        may(
            "follow_rotation",
            Flag,
            "track_entity: 대상이 보는 쪽을 함께 볼지. 기본은 켜짐",
            "track_entity: look where the target looks. On by default",
        ),
        may(
            "follow_pitch",
            Flag,
            "track_entity: 대상이 위아래로 고개를 움직일 때 함께 움직일지. 기본은 켜짐. 앞에서 얼굴을 볼 때는 끈다",
            "track_entity: look up and down with the target. On by default. Turn it off to look at a face from in front",
        ),
        may(
            "center",
            Json(point),
            "orbit: 가운데 자리 [x, y, z]. target_uuid와 함께 쓸 수 없다",
            "orbit: the place in the middle [x, y, z]. Not together with target_uuid",
        ),
        may(
            "start_angle",
            Json(number),
            "orbit: 시작 각도. 0은 남쪽. 기본은 0",
            "orbit: the angle at the start. 0 is south. 0 by default",
        ),
        may(
            "seed",
            Json(whole_u32),
            "camera_shake: 흔들림 번호. 같으면 똑같이 흔들린다",
            "camera_shake: the shake number. The same number shakes the same way",
        ),
        may(
            "falls",
            OneOf(Falls::NAMES),
            "weather: 무엇이 내리는지. by_biome(기본)은 그 땅의 규칙대로, rain과 snow는 사막에서도 내린다",
            "weather: what falls. by_biome (default) follows the biome, rain and snow fall everywhere, also in a desert",
        ),
    ];
    object_schema(FIELDS, lang)
}

/// The fields of `ExportSettings`, all of them optional.
fn export_settings(lang: Language) -> Value {
    const FIELDS: &[Arg] = &[
        may("width", Json(even), "너비(픽셀, 짝수)", "Width in pixels, even"),
        may("height", Json(even), "높이(픽셀, 짝수)", "Height in pixels, even"),
        may("fps", Json(above_zero), "1초에 몇 장", "Frames per second"),
        may("format", OneOf(ExportFormat::NAMES), "파일 종류", "The kind of file"),
        may(
            "bitrate_mbps",
            Json(above_zero_or_null),
            "화질(Mbps). null이면 크기와 fps에 맞춰 정한다",
            "Bitrate in Mbps. null: chosen from the size and fps",
        ),
        may(
            "show_hud",
            Flag,
            "녹화한 사람의 눈으로 볼 때 화면 표시를 모두 보이기",
            "Show everything on the screen of whoever recorded, while the camera is their eyes",
        ),
        may("show_hand", Flag, "손 보이기", "Show the hand"),
        may("show_nametags", Flag, "이름표 보이기", "Show name tags"),
        may(
            "show_chat",
            Flag,
            "채팅 보이기. show_hud가 꺼져 있어도, 어느 카메라에서나 보인다",
            "Show the chat, also without show_hud and with any camera",
        ),
        may("show_boss_bar", Flag, "보스 막대 보이기. 채팅처럼", "Show boss bars, like the chat"),
        may("show_scoreboard", Flag, "점수판 보이기. 채팅처럼", "Show the scoreboard, like the chat"),
        may("show_titles", Flag, "가운데 큰 글 보이기. 채팅처럼", "Show titles, like the chat"),
        may(
            "show_action_bar",
            Flag,
            "아이템 칸 위 한 줄 글 보이기. 채팅처럼",
            "Show the line above the hotbar, like the chat",
        ),
        may(
            "show_hotbar",
            Flag,
            "아이템 칸, 체력, 배고픔, 경험치 보이기. 녹화한 사람의 눈으로 볼 때만 보인다",
            "Show the hotbar with hearts, food and experience. Only while the camera is the eyes of whoever recorded",
        ),
        may("audio", Flag, "게임 소리 넣기", "Include the game sound"),
        may("game_music", Flag, "게임 배경음악 넣기", "Include the game music"),
    ];
    object_schema(FIELDS, lang)
}

const EDITOR: &[Surface] = &[Surface::Editor];

/// One entry of `tracks_put`: either `track_id`, or `kind` and what else a new track may have.
pub const TRACK_PUT: &[Arg] = &[
    may("track_id", Id, "이미 있는 트랙", "A track that is there"),
    may("kind", OneOf(TrackKind::NAMES), "새 트랙의 종류", "The kind of a new track"),
    may("settings", Json(track_settings), "새 트랙의 설정", "The settings of a new track"),
    NAME,
    COLOR,
    must("keyframes", List(&Json(keyframe)), "track_id를 뺀 키프레임들", "The keyframes, without track_id"),
    may(
        "stays_until",
        SECONDS,
        "이미 있는 트랙은 이 시각까지 그대로 둔다. 자리를 움직이는 트랙에는 못 쓴다",
        "A track that is there stays as it was up to this moment. Not for tracks that move from place to place",
    ),
    may(
        "holds",
        Flag,
        "넣는 첫 키프레임으로 서서히 가지 않고 그 순간에 바뀐다. stays_until이 있을 때만 쓴다",
        "The track jumps to the first of these keyframes instead of moving there. Only with stays_until",
    ),
    may("stays_from", SECONDS, "이 시각부터도 그대로 둔다", "And it stays as it was from this moment on"),
];

fn track_put(lang: Language) -> Value {
    object_schema(TRACK_PUT, lang)
}

/// What only the editor in the game needs, so that one move of the hand is one step in the history. Nobody else is
/// offered these: an AI does the same with the tools above, and the table for it stays as the spec has it.
pub const EDITOR_TOOLS: &[ToolSpec] = &[
    ToolSpec {
        surfaces: EDITOR,
        ..edit(
            "tracks_put",
            G::Tracks,
            "여러 트랙에 키프레임을 한 번에 넣는다. 없는 트랙은 함께 더한다. 하나라도 틀리면 아무것도 바뀌지 않고, 되돌리기도 한 번에 된다.",
            "Sets keyframes on several tracks at once, and adds the tracks that are not there yet. If one entry is wrong, nothing changes. One undo takes back all of it.",
            &[SCENE_ID, must("tracks", List(&Json(track_put)), "트랙들", "The tracks")],
        )
    },
    // The older way to say `tracks_put` with a single new track. Edits that a game could not send may still use it.
    ToolSpec {
        surfaces: EDITOR,
        ..edit(
            "track_add_with_keyframes",
            G::Tracks,
            "트랙을 첫 키프레임들과 함께 더한다. 되돌리기도 한 번에 된다.",
            "Adds a track together with its first keyframes. One undo takes back all of it.",
            &[
                SCENE_ID,
                must("kind", OneOf(TrackKind::NAMES), "트랙 종류", "The kind of track"),
                may("settings", Json(track_settings), "그 종류의 설정", "The settings of that kind"),
                NAME,
                COLOR,
                must(
                    "keyframes",
                    List(&Json(keyframe)),
                    "track_id를 뺀 키프레임들",
                    "The keyframes, without track_id",
                ),
            ],
        )
    },
    ToolSpec {
        surfaces: EDITOR,
        ..edit(
            "keyframes_remove_bulk",
            G::Keyframes,
            "키프레임 여러 개를 한 번에 지운다. 되돌리기도 한 번에 된다.",
            "Removes many keyframes at once. One undo brings them all back.",
            &[SCENE_ID, must("keyframe_ids", List(&Id), "키프레임들", "The keyframes")],
        )
    },
    ToolSpec {
        surfaces: EDITOR,
        ..edit(
            "keyframe_add",
            G::Keyframes,
            "키프레임이 있는 트랙에 하나를 더 넣는다. 값은 트랙이 그때 가진 값이고, 움직임은 그대로다.",
            "Puts one more keyframe on a track that has some, with the value it has there. Every movement stays.",
            &[SCENE_ID, TRACK_ID, must("t", SECONDS, "영상 시각(초)", "The moment of the video in seconds")],
        )
    },
    ToolSpec {
        surfaces: EDITOR,
        ..read(
            "track_graph",
            G::Keyframes,
            "한 트랙의 두 키프레임 사이를 그래프로 그릴 수 있게 값과 속도를 돌려준다. keyframes를 주면 그렇게 고쳤을 때의 모습이고, 장면은 바뀌지 않는다.",
            "Answers values and speeds between two keyframes of a track, to draw them as a graph. With keyframes it shows them as they would be after that change. The scene stays.",
            &[
                SCENE_ID,
                TRACK_ID,
                must("from", Id, "처음 키프레임", "The first keyframe"),
                must("to", Id, "마지막 키프레임", "The last keyframe"),
                may("picked", List(&Id), "모양을 물을 키프레임들", "The keyframes whose shape is asked for"),
                may(
                    "steps",
                    Integer(1),
                    "구간 하나를 몇으로 나눌지. 기본은 64",
                    "Parts per stretch. 64 by default",
                ),
                may(
                    "keyframes",
                    List(&Json(keyframe)),
                    "아직 저장하지 않은 키프레임들",
                    "Keyframes that are not saved yet",
                ),
            ],
        )
    },
];
