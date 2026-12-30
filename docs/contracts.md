# 바깥과의 약속

쓰는 쪽은 넷이다: MCP로 붙는 AI 프로그램, HTTP를 부르는 스크립트, 명령을 치는 사람, 그리고 내보낸 카메라 파일을 읽는 프로그램. 게임 쪽 모드를 새로 짜는 사람을 위한 통로도 맨 아래에 있다.

## 모든 길에 똑같은 것

- 도구는 이름, 인자, 결과, 오류가 어느 길에서나 같다. 인자는 JSON 객체 하나이고 결과도 JSON 객체 하나다.
- 모르는 인자, 빠진 인자, 모양이 틀린 값은 아무것도 바꾸지 않고 `invalid_argument`가 된다.
- 아이디는 UUID 글자다. 시각은 `2026-12-24T01:02:03.004Z`다. 자리는 블록, 각도는 도, 녹화 시각은 틱(1초에 20), 장면 시각은 영상의 초다.
- 부르는 쪽은 `human`(편집기만) 아니면 `ai:<이름>`이다. 명령과 스크립트도 `ai:`다.
- 목록은 `{"items": […], "next_cursor": …}`다. 한 쪽에 100개이고, `next_cursor`가 `null`이 아니면 그 값을 `cursor`로 넣어 다음 쪽을 받는다.
- 문구의 언어는 설정 `language`를 따르고, `auto`면 컴퓨터의 언어다. 한국어가 아니면 영어다. 코드(`error`)는 언어와 상관없이 같다.
- 읽기만 하는 도구는 다시 불러도 안전하다. 바꾸는 도구가 `internal`로 "답하기 전에 다시 켜졌다"고 하면, 됐는지 먼저 확인하고 다시 부른다.

**오류의 모양:** `{"error": "<코드>", "message": "무슨 일인지", "hint": "무엇을 하면 되는지"}`

| 코드 | 언제 | HTTP |
|---|---|---|
| `invalid_argument`, `unsupported` | 인자가 틀렸다 / 이 판이나 이 길에서 할 수 없다 | 400 |
| `unauthorized` | 열쇠가 없거나 틀렸다 / 웹페이지에서 왔다 | 401 / 403 |
| `not_found` | 그런 것이 없다. 폴더의 디스크가 빠졌을 때도 | 404 |
| `turn_required`, `turn_held`, `taken_over` | 차례가 없다 / 다른 AI가 쥐었다 / 사람이 되찾아 쥐고 있다 | 409 |
| `no_client`, `not_in_world`, `recording_active`, `not_recording` | 사람의 게임이 없다 / 월드 밖이다 / 이미 녹화 중이다 / 녹화 중이 아니다 | 409 |
| `in_use` | 사람이 열어 두었거나 영상으로 뽑고 있는 것을 지우려 했다 | 409 |
| `version_mismatch`, `no_game_profile` | 다른 계열의 녹화본이다 / 모드를 넣은 게임을 한 번도 안 켰다 | 409 |
| `client_busy`, `not_enough_memory`, `core_outdated` | 지금은 안 된다. 나중에 다시 하면 될 수 있다 | 503 |
| `ffmpeg_unavailable`, `export_failed`, `disk_full`, `internal` | 하다가 실패했다 | 500 |

HTTP에는 도구의 오류가 아닌 상태도 있다: 405(POST가 아님), 408(너무 늦음), 411(`Content-Length`가 없음. 본문이 비어도 `Content-Length: 0`을 보낸다), 413(본문 8MB 넘음), 431(머리글 16KB 넘음). **410은 본문이 없고, 코어가 닫히는 중이라 아무것도 하지 않았다는 뜻이다.** 다음 코어에게 그대로 다시 보내도 된다.

## 붙는 길

### MCP, 표준입출력 (권하는 길)

`<Teseract 폴더>/bin/teseract mcp`를 AI 프로그램이 켠다. 코어가 없으면 켜고, 바뀌면 새 코어에 다시 붙는다. 열쇠는 알아서 읽는다. 연결이 끝나면 쥐고 있던 차례가 바로 풀린다.

- 판은 `2026-07-28`(요청마다 `_meta`에 판과 프로그램을 적음)과, `initialize`로 시작하는 `2025-11-25`·`2025-06-18`·`2025-03-26`·`2024-11-05`를 받는다.
- 실패한 도구는 프로토콜 오류가 아니라 `isError: true`인 결과다. 오류 객체는 `structuredContent`에 있다.
- 그림은 `image/png` 내용으로 온다. `_meta`의 `teseract.local/you_are`가 이 프로그램이 받은 이름이다.
- `trash_empty`는 목록에 없다.
- 도구마다 `annotations`가 있다. `readOnlyHint`는 읽기만 하는 도구, `destructiveHint`는 `undo`로 돌아오지 않게 치우거나 바꾸는 도구(지우기, 취소, 이름과 마커 바꾸기, `settings_set`), `openWorldHint`는 인터넷이나 다른 프로그램에 닿을 수 있는 도구(`settings_set`, `scout_frames`, `scout_sight`, `preview_frames`, `export_start`, `export_resume`)다. 도구 표(`tool_table.rs`)에 적힌 그대로다.

### MCP, HTTP

`POST http://127.0.0.1:<포트>/mcp`. 주소는 `endpoint.json`의 `mcp`에 있다. 코어를 켜 주지 않으므로 이미 돌고 있을 때만 답한다.

- `X-Teseract-Key`: `key` 파일의 값. 꼭 있어야 한다.
- `X-Teseract-As`: 이 창의 이름. 없으면 같은 프로그램의 창이 모두 한 이름이 되어 서로의 차례를 쓴다.
- 새 판은 `MCP-Protocol-Version`, `Mcp-Method`, `Mcp-Name` 머리글이 본문과 같아야 한다. 다르면 400이다.
- 옛 판은 `initialize`의 답에 온 `Mcp-Session-Id`를 계속 보낸다. 404를 받으면 처음부터 다시 한다.

### API

`POST http://127.0.0.1:<포트>/v1/tools/<도구>`. 본문은 인자 객체이고 비워도 된다. 그래도 `Content-Length`는 있어야 한다(`curl`이면 `-d '{}'`). 머리글은 위와 같다. `X-Teseract-As`가 없으면 `api`다. 결과는 200에 그대로 온다. 그림은 항목마다 `png`에 base64로 들어 있다. `Transfer-Encoding: chunked`는 받지 않는다. 브라우저에서는 부를 수 없다.

`endpoint.json`: `api`, `mcp`, `port`, `version`, `pid`, `started_at`. 갑자기 죽은 코어의 것이 남아 있을 수 있다.

### 명령

`teseract <도구> --<인자> <값>`

- 목록은 `--t 0,1,2`처럼 쉼표로 쓰거나 여러 번 쓴다. 객체는 JSON 글로 쓴다. 이름의 `_` 대신 `-`도 된다.
- `--json`: 결과와 오류를 JSON으로 표준출력에. 없으면 사람이 읽을 글로 나오고 오류는 표준오류로 간다.
- `--as <이름>`: 부르는 이름. 없으면 `cli`. `--out <폴더>`: 그림을 `preview-001.png`부터 저장한다. 없으면 지금 폴더다. 결과에는 `path`가 들어간다.
- `--help`: 모든 도구, 또는 그 도구의 인자.
- `--data <폴더>`나 환경 변수 `TESERACT_DATA`: 다른 Teseract 폴더를 쓴다.
- 끝날 때의 번호: 0 됐다, 1 도구가 실패했다, 2 명령을 잘못 썼다.

`teseract core`는 코어를 켜고 그것이 답하면 0으로 끝난다. 2는 옵션이 틀림, 3은 다른 코어가 이미 있음, 그 밖은 켜지 못함이다. `--stay`를 붙이면 그 프로그램이 코어로 남는다.

## 도구

●는 차례가 있어야 한다. `?`는 빼도 된다. 아래에 없는 오류는 모두 공통 표를 따른다.

| 도구와 인자 | 돌려주는 것 | 따로 알아 둘 오류와 한도 |
|---|---|---|
| `status` | `core`, `you_are`, `games`, `recording`, `background_games`, `exports`, `memory`, `problems`. ffmpeg를 받는 중이면 `getting_ffmpeg` | `problems`는 사람이 고칠 일(틀린 설정, 빠진 디스크)이다 |
| `recording_start` (`name`?), `recording_pause`, `recording_resume`, `recording_stop`, `recording_cancel`, `marker_add` (`label`?, `color`?). 모두 `client_id`? | `{recording_id, tick}`. 마커는 `marker_id`도, 끝낼 때와 취소할 때는 `state`도 | `no_client`, `not_in_world`, 다시보기 중이면 `client_busy`. `client_id`가 없으면 가장 최근에 쓴 게임 |
| `recordings_list` (`cursor`?), `recording_info` (`recording_id`), `recording_rename` (`recording_id`, `name`) | 녹화본 정보: `id`, `name`, `state`, `duration_ticks`, `mc_version`, `world_kind`, `markers`, 가져온 것이면 `imported_from` 등 | |
| `recording_import` (`path`, `name`?) | 가져오기 하나: `recording_id`(새 녹화본의 것), `name`, `file_name`, `requested_by`, `state`(`waiting`·`running`·`done`·`failed`·`cancelled`), `progress`(0~1), `without`, `error`? | 기다리지 않는다. 플래시백이 26.4, 26.4.1에서 만든 `.zip`만 된다. 다른 판은 `unsupported`, 다른 파일과 깨진 파일은 `invalid_argument`. `path`는 이 컴퓨터의 디스크에 있는 전체 경로다. 원래 파일은 읽기만 한다 |
| `import_status` (`recording_id`?), `import_cancel` (`recording_id`) | 위와 같다. `recording_id`를 빼면 `items`에 새것부터 | `without`은 못 가져온 것: `what`(`packets`·`resource_packs`·`unknown`·`end`), `count`, `message`. `end`의 `count`는 쓸 수 있던 틱 수다. 끝난 것은 스무 개까지, 코어가 도는 동안만 기억한다 |
| `recording_delete` (`recording_id`) | `{item}`. 되살릴 때 쓸 휴지통 항목 | `recording_active`, `in_use` |
| `marker_insert` (`recording_id`, `tick`, `label`?, `color`?), `marker_update` (`recording_id`, `marker_id`, `label`?, `color`?), `marker_remove` (`recording_id`, `marker_id`), `markers_list` (`recording_id`, `cursor`?) | 마커 `{id, tick, label?, color}`. 지우면 `{marker_id, removed}` | 끝난 녹화본에만 넣는다. `label: null`은 이름 지우기. 색은 `#ff8800` 꼴 |
| `summary_at` (`recording_id`, `tick`) | `tick`, `recorder`(눈의 자리와 방향), `world`, `entities` | 끝을 넘은 틱과 깨진 부분은 `invalid_argument` |
| `summary_entity_path` (`recording_id`, `uuid`, `from_tick`, `to_tick`, `step`?) | `{uuid, points}` | 5000점까지. 넘으면 필요한 `step`을 알려 준다 |
| `summary_entities_in_range` (`recording_id`, `from_tick`, `to_tick`, `near_uuid`?, `radius`?) | `items`: `uuid`, `kind`, `type`, `name`, `appeared_tick`, `vanished_tick`(끝까지 있었으면 `null`). `near_uuid`나 `radius`를 주면 `nearest`(`distance`, `tick`: 구간 안에서 가장 가까웠던 거리와 처음 그랬던 틱. 함께 있은 적이 없으면 `null`)도 | 거리는 발에서 발까지다. `near_uuid`가 없으면 녹화한 사람에게서 잰다. 그 자신은 빠진다. `radius`는 그 안까지 온 것만 남긴다. 너무 많으면 `invalid_argument`이고, 구간을 줄이면 된다 |
| `summary_block_changes` (`recording_id`, `from_tick`, `to_tick`, `near`?, `radius`?, `cursor`?) | `items`: `tick`, `dimension`, `pos`, `block`, `before`? | `near`와 `radius`는 함께 준다. 거리는 블록 한가운데까지다. **누가 바꿨는지는 요약에 없다.** `before`는 확실할 때만 있다: 같은 자리가 앞에서 바뀐 적이 있고, 그 뒤로 녹화한 사람이 줄곧 그 둘레(청크 2개)에 있었고 멈춘 적이 없을 때. 답이 256MB를 넘을 만큼 많으면 `invalid_argument`이고, 구간을 줄이거나 `near`와 `radius`를 주면 된다 |
| `scenes_list` (`recording_id`, `cursor`?) | 짧은 장면: `id`, `recording_id`, `name`, `created_by`, `start_tick`, `in_point`, `out_point`, `track_count`, `turn` | |
| `scene_get` (`scene_id`), `scene_create` (`recording_id`, `name`?, `start_tick`?), `scene_copy` (`scene_id`, `name`?) | 온전한 장면: 위에 더해 `tracks`(키프레임까지), `visible`, `export_settings`, `history`(마지막 50칸), `history_count` | 만들거나 복사해도 차례는 생기지 않는다. `turn_take`를 따로 부른다 |
| `scene_rename` ●, `scene_set_range` ● (`start_tick`?, `in_point`?, `out_point`?) | 짧은 장면 | 뺀 것은 그대로, `null`은 처음대로 |
| `scene_set_export_settings` ● (`settings`) | `{scene_id, export_settings}` | 모르는 항목, 홀수 크기, 0 이하의 fps는 거절 |
| `scene_set_visible` ● (`visible`: 이름마다 `true`·`false`·`null`) | `{scene_id, visible}`. 정해 둔 것 모두 | 뺀 것은 그대로, `null`은 정하지 않은 것으로. 하나라도 틀리면 아무것도 안 바뀌고 틀린 이름을 알려 준다. 한 장면에 500개까지. 녹화본에 없는 `uuid`는 `not_found` |
| `scene_delete` ● | `{item}` | `in_use` |
| `turn_take`, `turn_release`, `turn_status` (`scene_id`) | `{scene_id, turn_id, holder, since, taken_back}`. `holder`는 `none`, `human`, `ai:<이름>` | 이미 가졌으면 그대로 성공. 남의 차례를 놓아도 아무 일 없다 |
| `track_add` ● (`kind`, `settings`?, `name`?, `color`?), `track_update` ● (`track_id`, 바꿀 것) | `track_id`, `kind`, `name`, `color`, `order`(0이 맨 위), `enabled`, `settings`, `keyframe_count` | `track_entity`는 `target_uuid`가, `orbit`은 `center`와 `target_uuid` 가운데 하나가 있어야 한다 |
| `track_remove` ● (`track_id`) | `{track_id, removed}` | |
| `keyframe_set` ● (`track_id`, `t`, `value`, `keyframe_id`?, `interpolation`?, `tangent_in`?, `tangent_out`?, `reach_in`?, `reach_out`?, `pace_in`?, `pace_out`?) | `{keyframe_id, track_id, keyframe}` | 같은 시각이면 바꿔 쓴다. `keyframe_id`를 주면 그것을 옮기고, 뺀 것은 그대로 둔다. `reach_…`는 0보다 크고 1 이하(핸들이 구간의 얼마만큼인지), `pace_…`는 0~1000(구간의 평균이 1. 빼면 키프레임의 반대쪽과 같은 속도)이고 `camera`와 `track_entity`에만 쓴다 |
| `keyframes_set_bulk` ● (`keyframes`), `keyframe_remove` ● (`keyframe_id`) | `{keyframe_ids}`, `{keyframe_id, removed}` | 묶음은 하나라도 틀리면 모두 안 들어가고, 몇 번째가 틀렸는지 알려 준다 |
| `keyframes_stretch` ● (`keyframe_ids`, `pivot`, `factor`) | `{keyframe_ids}` | 시각은 `pivot + (t − pivot) × factor`가 되고 기울기는 `factor`로 나눈다. `factor`는 0.01~100. 0초보다 앞이나 다른 키프레임 위로 가면 `invalid_argument`이고 아무것도 안 바뀐다 |
| `keyframes_ease` ● (`keyframe_ids`, `shape`) | `{keyframe_ids, shape}`. 모양이 바뀐 움직임에 든 것 | `shape`는 `gentle_start`, `gentle_stop`, `gentle`, `even`, `sudden`, `auto`. 한 트랙에서 이어진 키프레임은 한 움직임이다: 처음에서 출발하고 끝에서 멈추며 가운데는 지나간다. 하나면 그 키프레임이다: `gentle_stop`은 앞 구간의 끝, `gentle_start`는 뒤 구간의 처음, `gentle`은 양쪽. `even`과 `sudden`은 뒤 구간 전체(마지막 키프레임이면 앞 구간 전체)이고, `auto`는 양쪽에 정한 것과 뒤 구간을 지운다. 트랙의 처음과 끝에서는 있는 쪽만. `camera`와 `track_entity`는 길이 그대로다. 움직임이 없으면(키프레임 하나, `timelapse`, 첫 키프레임에서 멈추기, 마지막에서 출발하기) `invalid_argument` |
| `keyframes_one_speed` ● (`keyframe_ids`) | `{keyframes: [{keyframe_id, t}]}`. 옮긴 뒤의 시각 | `camera`와 `track_entity`에서 이어진 키프레임 둘 이상. 처음과 마지막의 시각과 길은 그대로이고, 가운데 것의 시각이 길의 길이만큼 나뉜다. 다른 트랙의 키프레임은 안 움직인다. 카메라가 서 있는 구간이 끼어 있으면 `invalid_argument` |
| `undo` ●, `redo` ● | `{step}` | 되돌리거나 다시 할 것이 없으면 `invalid_argument` |
| `undo_ai_turn` ● (`turn_id`?) | `{turn_id, changed, kept, partial}` | |
| `camera_at` (`scene_id`, `t` 목록) | `items`: `t`, `pos`, `yaw`, `pitch`, `roll`, `fov`, `world_tick`, `time_of_day`, `warnings`, `look`? | 5000개까지. `look`은 세상의 모습을 바꾸는 트랙이 있을 때만 있다: `fog`, `fog_color`, `sky_color`, `weather`(`rain`, `thunder`, `falls`), `night_vision` |
| `scout_frames` (`recording_id`, `views` 목록, `width`?, `height`?) | `items`: `tick`, `pos`, `yaw`, `pitch`, `fov`, `width`, `height`와 그림. `incomplete`와 `note`는 `preview_frames`와 같다 | `views` 하나는 `tick`, `pos`와, `look_at` 또는 `yaw`·`pitch`, `fov`?(1~170, 기본은 70)다. 장면을 만들지도 바꾸지도 않고 차례도 필요 없다. 화면 글자와 손은 나오지 않는다. 한도는 `preview_frames`와 같다 |
| `scout_sight` (`recording_id`, `checks` 목록) | `items`: `tick`, `from`, `inside`(카메라 자리의 블록. 없으면 `null`). 볼 곳을 주었으면 `to`, `distance`, `clear`, `obstacle`(처음 만나는 것), `first_solid`(처음 만나는 단단한 것), `no_land_at`? | `checks` 하나는 `tick`, `from`과 `to`? 또는 `to_uuid`?(그 틱의 눈)다. 200개, 서로 다른 틱 32개, 1024블록까지. 블록은 `block`, `kind`, `pos`, `distance`다. `kind`: `solid`, `leaves`, `plant`, `glass`(얼음과 철창처럼 비치는 것도), `fluid`, `thin`(횃불, 레일, 거미줄처럼 부딪히지 않는 것). `to`의 블록과 생물, 방벽처럼 안 보이는 블록은 가리는 것으로 치지 않는다. `no_land_at`은 그 틱에 땅이 없는 첫 자리이고, 그 뒤는 알 수 없어 `clear`가 거짓이다 |
| `preview_frames` (`scene_id`, `t` 목록, `width`?, `height`?) | `items`: `t`, `world_tick`(화면에 나온 녹화 틱), `width`, `height`와 그림. 30초 안에 다 못 그린 그림에는 `incomplete: true`. 빠진 것(아직 녹화되지 않은 땅, 시간 안에 못 그린 것)이나 게임이 못 보여 준 것이 있으면 `note` 하나에 모두 | 32장, 한 변 4096까지. 그릴 때까지 기다린다. 차례를 30초 못 얻으면 `client_busy` |
| `export_start` (`scene_ids`, `settings`?) | `items`: 장면마다 `{scene_id, job_id}` 또는 `{scene_id, error}` | 기다리지 않는다. 한 장면이 안 되어도 나머지는 맡는다 |
| `export_status` (`job_id`?), `exports_list` (`cursor`?), `export_pause`, `export_resume`, `export_cancel` (`job_id`) | 영상 작업: `id`, `scene_id`, `name`, `requested_by`, `drawn_by`, `state`, `pause_reason`, `progress`, `frames_done`, `frames_total`, `output_paths`, `error`, `created_at`, `note`? | `job_id` 없는 `export_status`는 안 끝난 것만. 사람이 맡긴 안 끝난 영상은 사람만 취소하고, 사람의 게임이 그리는 것은 사람만 멈춘다(`unsupported`) |
| `export_delete` (`job_id`) | `{job_id, item, kept, note?}` | `kept`는 뽑은 뒤 바뀌어서 지우지 않은 파일. 사람이 맡긴 안 끝난 영상은 `unsupported` |
| `camera_export` (`scene_id`, `formats`: `json`·`ae_jsx`·`blender_glb`) | `{scene_id, files: [{format, path}], frame_count, fps}` | JSON은 안 골라도 나온다 |
| `trash_list` (`cursor`?), `trash_restore` (`item_id`) | 휴지통 항목 / `{items, files}`: 함께 돌아온 것과 파일의 지금 자리 | |
| `trash_empty` | `{items, bytes, left}`. `left`는 남은 것: 다른 프로그램이 쓰고 있거나, 명령이 물은 뒤에 들어왔다 | 명령과 편집기에만 있다. 명령은 터미널에서만 되고, 녹화본의 수와 크기를 보인 뒤 묻고, 그때 있던 것만 지운다. 터미널이 아니거나 HTTP 열쇠만 있으면 `unsupported`다. 되돌릴 수 없다 |
| `settings_get`, `settings_set` (`key`, `value`) | 설정 전체 / `{key, value, left?}` | `composition_lines`는 `none`·`thirds`·`center`·`both`, `frame_lines`는 `none`·`16:9`·`9:16`·`1:1`·`4:5`·`4:3`·`2.39:1`. 폴더를 바꾸면 파일을 다 옮긴 뒤 답한다. `left`는 못 옮긴 것과 까닭. 폴더와 `ffmpeg_path`는 이 컴퓨터의 디스크에 있는 전체 경로만 받는다. 네트워크 주소와 장치는 `invalid_argument`다. **`ffmpeg_path`에 넣은 파일은 바로 한 번 켜 본다** |

**요약이 녹화보다 먼저 끝난 녹화본.** 이름이 너무 많이 나오면 그렇다(`file-format.md` 3절). 그 뒤의 틱에서 `summary_at`은 `invalid_argument`다. 다른 도구는 알려 주지 않는다: `summary_block_changes`와 `summary_entity_path`는 거기까지만 있고, `summary_entities_in_range`의 `vanished_tick`은 요약 끝까지 있던 것이면 `null`이다. `summary_at`에 마지막 틱을 물으면 그런 녹화본인지 알 수 있다.

키프레임의 `value`는 트랙 종류를 따른다: `camera` `{pos: [x, y, z], yaw, pitch}`, `track_entity` `{offset: [x, y, z], yaw?, pitch?, roll?}`, `orbit` `{radius, height, degrees_per_second}`, `camera_shake` `{intensity, frequency}`, `fog` `{start, end}`, `fog_color`와 `sky_color` `{red, green, blue}`, `weather` `{rain, thunder}`, 나머지는 수 하나. 방향은 마크와 같다. yaw 0은 남쪽, 90은 서쪽, pitch는 아래가 양수다.

`export_settings`: `width`·`height`(짝수, 1920×1080), `fps`(60), `format`(`mp4_h264`·`mp4_h265`·`png_sequence`), `bitrate_mbps`(`null`이면 1080p60의 40에 맞춰 셈), `show_hud`·`show_hand`·`show_nametags`·`show_chat`·`show_boss_bar`·`show_scoreboard`·`show_titles`·`show_action_bar`·`show_hotbar`(끔), `audio`(켬), `game_music`(끔).

`visible`의 이름: `blocks`, `entities`, `players`, `particles`, `beacon_beams`, `block:<id>`, `entity:<id>`, `particle:<id>`, `<uuid>`, `nametag:<uuid>`. 코어는 게임에 그런 `<id>`가 있는지 모른다. 모양만 본다.

편집기만 쓰는 도구도 있다(`EDITOR_TOOLS`). AI와 스크립트에는 보이지 않고, 약속도 아니다.

일이 끝나면 `turn_release`를 부른다. 안 부르면 표준입출력은 연결이 끝날 때, 나머지는 10분 뒤에 풀린다.

## 나오는 파일

**영상.** MP4(H.264나 H.265, 소리는 스테레오 48kHz)이거나, 폴더 속의 `000000.png`부터의 그림과 그 옆의 WAV다. 번호는 카메라 데이터의 프레임 번호와 같다.

**카메라 JSON.** `format`이 `teseract.camera.v1`이다. 뜻이 바뀌면 이 글자가 바뀐다.

| 자리 | 뜻 |
|---|---|
| `scene_id`, `recording_id`, `fps`, `frame_count`, `width`, `height` | 영상과 같다 |
| `units`, `coordinate_system`, `fov_axis` | `block`과 `degree`, `minecraft`, `vertical` |
| `scene_start` | 첫 프레임이 장면 시간으로 몇 초인지 |
| `frames[]` | `frame`, `time`(첫 프레임이 0), `world_tick`, `pos`, `yaw`, `pitch`, `roll`, `fov` |
| `markers[]` | `time`, `label`. 영상에 나오는 것만, 나오는 때마다 |

**애프터이펙트 `.jsx`.** CC 2017(14.0) 이상에서 스크립트로 돌린다. 1블록은 100픽셀이다. **블렌더 `.glb`.** 1블록은 1m다. 움직이는 시야각은 `KHR_animation_pointer`라 블렌더 4.2 이상이 읽고, 그 아래는 첫 프레임의 시야각을 쓴다. glTF는 fps와 그림 크기를 알려 줄 수 없으므로 여는 쪽이 먼저 맞춘다. 두 파일 모두 카메라가 원점에서 2048블록보다 멀면 그 축에서 정수만큼을 빼고, 뺀 값을 파일 안에 적는다.

## 게임 쪽 모드를 만드는 사람에게

- `link/address`에 적힌 소켓이나 파이프로 붙는다. 먼저 글자 8개 `TESERACT`를 보내고, 그 뒤로는 머리 크기(4바이트), 몸통 크기(4바이트), JSON 머리, 바이트 몸통이 이어진다. 수는 모두 작은 자리부터다.
- 5초 안에 `hello`로 아는 판의 범위, 마크 버전, 역할을 말한다. 답은 `welcome`(함께 쓸 판)이나 `refused`(까닭과 할 일)다. 지금 판은 1이다.
- `id`가 있는 메시지에는 `reply`로 꼭 답한다. 모르는 항목과 모르는 메시지는 무시한다. `id`가 있는 모르는 메시지에는 `unsupported`로 답한다.
- 머리 16MB, 몸통 64MB를 넘거나 읽을 수 없는 머리를 보내면 연결과 녹화가 끝난다. 읽지 않은 것이 64MB 쌓여도 끊긴다.
- 녹화 단계는 코어가 디스크에 썼다고 할 때까지 들고 있어야 한다. 다시 붙으면 코어가 말한 번호부터 다시 보낸다.
- 메시지마다 보기 파일이 `core/crates/teseract-link/examples-shared`에 있다. 새 모드는 이것을 모두 읽고 쓸 수 있어야 한다.
