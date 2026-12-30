# How the core and the game talk

Protocol version 1. The Rust side is `core/crates/teseract-link`. A small game side in plain Java is in
`core/crates/teseract-link/java/Link.java`. Every message has an example in
`core/crates/teseract-link/examples-shared`, which the tests of both sides read.

One core runs for each user. One or more games connect to it: the user's own (`main`) and hidden ones the core started
(`worker`). Everything in here is independent of the Minecraft version. What belongs to a version (packets, start
states) travels as plain bytes that the core stores and never looks into.

## 1. Finding the core

The Teseract data folder has a folder `link`:

| File | Meaning |
|---|---|
| `lock` | The running core holds a system lock on it. The system lets go of it however the core ends. |
| `address` | One line of UTF-8: the full path of a socket, or the name of a pipe (`\\.\pipe\teseract-…`) |
| `socket` | Mac and Linux: the socket. If the path is longer than 102 bytes (what Java on the Mac accepts), the socket is in a private folder in the system's folder for temporary files instead. |
| `<number>.frames` | Pictures, see section 9 |

The game reads `address` and connects. If the file is missing, or connecting fails, no core is running, or one is just
starting: start the core and try again every 50 ms or so. It is fine if two games start a core at the same moment.
The second core cannot get the lock and ends, and both games find the first one.

**The core outlives the game.** `teseract core --data <folder>` only starts the real core, apart from the game and its
launcher, so that nobody who ends the game with everything it started ends the core too. It ends half a second after the
core answers. If no core comes to life, it ends at once with the exit code of the core. The process of the core itself is
`pid` in `endpoint.json` in the data folder. That core ends by itself when nobody needs it; the game then finds nobody and
starts it again.

**Exit codes of `teseract core`**

| Code | Meaning | What the game does |
|---|---|---|
| 0 | The core answers, see above. | Connects |
| 2 | Its options make no sense. | As for any other code |
| 3 | Another core holds the lock. | Goes on trying to connect. If nobody answers after a second, that core is just closing: start it again, for up to 10 seconds. |
| any other | It broke. | Tells the player, and tries again after a pause |

**Only the same user gets in.** On Mac and Linux only the user can enter the folder `link` (mode 700) and open the socket
(600). On Windows the pipe lets in this user's account and nobody else, refuses other computers, and has a new random
name each time, so that nobody can take the name first and pretend to be the core.

**Mac and Linux from Java:** `SocketChannel.open(UnixDomainSocketAddress.of(address))`. One thread may read while another
writes.

**Windows from Java:** `AsynchronousFileChannel.open(Path.of(address), READ, WRITE)`, always with position 0, waiting for each
`Future`. No other class of plain Java works. `RandomAccessFile`, `FileInputStream`/`FileOutputStream` and
`FileChannel` open the pipe in the simple way, where Windows runs one call at a time: a read that waits for the core
blocks every write, and both sides wait forever. `java/LinkCheck.java simple` shows this, `talk` shows that the right way
moves data in both directions at once. "All pipe instances are busy" means that another game connected at the same
moment: try again after 20 ms. Do not call `Files.exists` on the pipe, because that opens it too.

## 2. Messages

The game first sends the 8 letters `TESERACT`. After that both sides send messages:

| Bytes | Meaning |
|---|---|
| 4 | size of the head |
| 4 | size of the body, 0 if there is none |
| … | the head: a JSON object in UTF-8 with a field `type` |
| … | the body: plain bytes |

All numbers in this protocol are **little-endian**. In Java call `order(ByteOrder.LITTLE_ENDIAN)`.

- A head has at most 16 MB, a body at most 64 MB. Before the welcome it is 64 KB and no body. A larger size, or a head that is
  not a JSON object with a `type`, ends the link (`goodbye` with `bad_peer`) and the recording the game was making.
- Cut large things into pieces of about 1 MB, so that short messages get through in between.
- Ids are UUIDs as text. Times are `2026-12-24T01:02:03.004Z`. Codes, states and tool names are those of `contracts.md`.
- A field marked `?` is left out when there is nothing to say.

**Requests.** A message with an `id` wants an answer: `{"type": "reply", "id": 7, "result": …}` or
`{"type": "reply", "id": 7, "error": …}`. Each side counts its own ids and never uses one twice on a link. The core's errors are
`{error, message, hint}` and ready to show. A game answers with `{error, detail?}`, and the core finds the words.
**`id` always means "answer me"**; only `reply` uses it for the request it answers. A message that belongs to a request of the
other side names it in `order` (`preview_picture`, `restart_point`). It is never answered, not even if it cannot be read.
`cancel` says that the answer to the sender's own request `request` is no longer needed; the answer still comes.

**Never wait while sending.** Put messages into a queue and let one thread write them. The core drops a game that leaves
64 MB unread.

**Ending a link.** What was sent before the end counts. If a message cannot be written, stop writing but go on reading until the
other side's messages end: the last ones may still be there. The core does this too, so nothing is lost that a game wrote
before it closed. After a `goodbye` from the core the game stops sending and closes. If it does not, the core
closes as soon as nothing has come for half a second.

**A game that quits**

1. It ends its recording (`stopped`) and lets the other thread send what is left.
2. It stays connected until `recording_ack` covers the last step, or `recording_ended` comes, **and** every pack it offered is
   `done`.
3. It says `goodbye` with `closing` and closes.

It waits at most **10 seconds** for step 2 and then does step 3 anyway. The core ends a recording whose last step never came as
`recovered`: at once after a `goodbye`, and after `reconnect_wait_seconds` if the game just vanished. It never says
`finished` in that case. If the last step (`stopped` or `cancelled`) did arrive, it counts, even if the core is still saving it when
the game leaves, vanishes or sends rubbish: the recording ends the way that step says. A pack that did not get through stays marked as missing.

## 3. First words

Game: `hello` with `protocol_min`, `protocol_max`, `mc_version`, `adapter`, `adapter_version`, `core_version` (the core inside the
mod), `role`, `client_id`. The user's game makes up a `client_id` when it starts and keeps it until it closes. A hidden
game uses the one the core gave it when starting it. If a game connects again, the core first ends its old link.

The core has 5 seconds to get it and answers with one of these:

**`welcome`**: `protocol` (the newest version both know, used from now on), `core_version`, `reconnect_wait_seconds`, and maybe
`core_outdated`: the core is older than the one in the mod but still has work to do. Show the text; everything works. When
the work is done the core says `goodbye` with `replace_core`.

**`refused`**: `action`, `error` (`{error, message, hint}`), `core_version`, `protocol_min`, `protocol_max`, `retry_after_ms?`

| `action` | Why | What the game does |
|---|---|---|
| `start_yours` | The core is older than the one in the mod and has nothing to do. It is closing. | Wait until connecting fails, then start the core from the mod. |
| `retry_later` | It is older, has work to do, and the versions do not fit. | Show the text, try again after `retry_after_ms`. |
| `update_mod` | The mod is too old for this core. | Show the text and stop trying. |

A core that is newer than the one in the mod stays as long as the versions fit.

## 4. Later versions

- Both sides ignore fields they do not know.
- A message with an unknown `type` is ignored. If it has an `id`, the answer is the error `unsupported`.
- New messages, new values of a field and changed meanings need a higher protocol version. A side sends them only if
  `welcome.protocol` allows it.
- The shape of `hello`, `welcome`, `refused` and of the 8 bytes before each head never changes.
- The core raises its oldest version only when it can no longer serve old mods. They then hear `update_mod`.

## 5. All messages

### From the game to the core

| `type` | Fields | Body |
|---|---|---|
| `goodbye` | `reason`: `closing`. This game does not come back. The last message, see section 2. | |
| `game_state` | `place`: `menu`, `world`, `server`, `replay`; `open_recording?`, `open_scene?`, `used_ms_ago`, `language?`: what the player chose in the game, such as `ko_kr`. Errors for this game are in it, unless the settings name a language. After the welcome, on every change, and at most every 5 seconds while the player does something. The core uses it for `not_in_world`, `in_use`, letting go of a scene, and "the game used last". | |
| `worker_state` | `state`, `graphics?`: `vulkan` or `opengl`, how it really draws. Only hidden games, on every change. | |
| `launch_profile` | `profile`: `java`, `jvm_args`, `class_path`, `main_class`, `game_args`, `game_dir`, `started_at`. Once after the welcome, only the user's game. See section 11. | |
| `tool_call` | `id`, `tool`, `args`. Any tool of the editor. The answer is the tool's result or error. In `scene_get` each step of the history also has `parts` here: what it touched, as in the `kept` of `undo_ai_turn`, with `how` (`added`, `removed`, `moved`, `changed`) and the `name` of a track that came or went; `history` has the next steps for `undo` and `redo` among them, `ai_turn?` is the turn that `undo_ai_turn` would take back if that changes anything, and `by_ai` are the keyframes that an AI was the last to touch. Some more tools exist only here, so that one move of the hand is one step: `tracks_put` (`scene_id`, `tracks`: each has `keyframes` without their `track_id`, and either `track_id` or, for a new track, `kind`, `settings?`, `name?`, `color?`; a track that is there, unless it moves from place to place, can have `stays_until?` and `stays_from?`: up to the one moment and from the other on it looks as before, with keyframes added there and slopes written down, and `holds?`: it jumps to the first of the new keyframes and goes on as it was until one frame before; the result is `{tracks: [{track_id, keyframe_ids}]}`), `keyframes_remove_bulk` (`scene_id`, `keyframe_ids`) `keyframe_add` (`scene_id`, `track_id`, `t`), and, only to look, `track_graph` (`scene_id`, `track_id`, `from`, `to`: two keyframes, `picked?`: whose `shape` is asked for, `steps?`, `keyframes?`: as they would be, not saved; the result is `{stretches, shape}`, each stretch with `from`, `to`, `points` (`t`, `values`, `speed?`), `unit?` (`blocks`, `degrees`), `average?`, `leaves?` and `arrives?` (`slopes`, `reach`, `pace?`)). `track_add_with_keyframes` is the older way to say `tracks_put` with one new track and is only there for edits that a game could not send. Errors are in words for people, without names of tools and arguments. | |
| `cancel` | `request`: the `id` of a request of this side | |
| `recording` | `recording_id`, `seq`, `event`, … See section 6. | depends |
| `recording_continue` | `recording_id` | |
| `pack_offer` | `sha256`, `size` | |
| `pack_part` | `sha256`, `offset` | piece of the pack |
| `replay_open` | `id`, `recording_id`. Result: `{info, start_ticks, packs}` or an error such as `version_mismatch`. | |
| `replay_read` | `stream`, `recording_id`, `tick`, `credit` | |
| `import_read` | `stream`, `recording_id`, `credit`. Only hidden games. See section 12. | |
| `pack_read` | `stream`, `sha256`, `credit` | |
| `stream_credit` | `stream`, `bytes` | |
| `stream_close` | `stream` | |
| `keep_restart_point` | `id`, `recording_id`, `tick`. Only the user's game. See section 7. | |
| `restart_point` | `order`: the `id` of the `make_restart_points` or `keep_restart_point`, `tick`, `more` | state before `tick` |
| `thumbnails_get` | `id`, `recording_id`. One `thumbnail` comes for each scene that has one, then the result `{count}`. | |
| `camera_watch` | `watch`, `range`, `of`: `{"scene_id"}` or `{"job_id"}`, `start`, `fps`, `count`, `only`?, `draft`? | |
| `camera_unwatch` | `watch` | |
| `preview_picture` | `order`: the `id` of the `preview_request`, `index`, `incomplete?`, `land_from?`: as in section 9 | PNG |
| `export_frame` | `job_id`, `generation`, `slot`, `frame`, `bottom_up`, `incomplete?`, `land_from?` | sound |
| `export_state` | `job_id`, `generation`, `state`: `running`, `paused`, `done`, `failed`, `cancelled`; `next_frame`, `error?`, `without?`: with `running` and `done`, see section 9 | |
| `reply` | `id`, `result` or `error` | |

### From the core to the game

| `type` | Fields | Body |
|---|---|---|
| `goodbye` | `reason`: `closing`, `replace_core` (start the core from the mod as soon as connecting fails), `bad_peer` | |
| `cancel` | `request`: the `id` of a request of this side | |
| `recording_control` | `id`, `action`: `start`, `pause`, `resume`, `stop`, `cancel`, `marker`; `by`, `name?`, `label?`, `color?` | |
| `recording_ack` | `recording_id`, `next`, `resend` | |
| `recording_ended` | `recording_id`, `state` | |
| `recording_problem` | `recording_id`, `problem?`: `{error, message, hint}`, see rule 8 below | |
| `pack_next` | `sha256`, `offset`, `done` | |
| `open_recording` | `id`, `recording_id`, `by`. Open it and stop at the beginning. | |
| `close_recording` | `id`, `by` | |
| `make_restart_points` | `id`, `recording_id`, `ticks`. Only hidden games. | |
| `import_begin` | `id`, `recording_id`, `format`, `name`. Only hidden games. Result: `{without}`. See section 12. | |
| `stream_data` | `stream`, `item`, …, `more` | piece |
| `stream_end` | `stream`, `error?` | |
| `camera_frames` | `watch`, `range`, `revision`, `first`, `count`, `warnings?`, `eyes?`, `look?`, `falls?` | cameras |
| `camera_end` | `watch`, `range`, `error` | |
| `preview_request` | `id`, `recording_id`, `count`, `width`, `height`, `show_hud`, `show_hand`, `show_nametags`, `show_chat?`, `show_boss_bar?`, `show_scoreboard?`, `show_titles?`, `show_action_bar?`, `show_hotbar?` (left out: false), `visible?`, `eyes?`, `look?`, `falls?`. Result: `{without?}`, see section 9. Never to the user's game. | cameras |
| `sight_request` | `id`, `recording_id`, `tick`, `lines`: each `from` and `to?`, places `[x, y, z]`. Result: `{seen}`, one for each line, see section 8. Never to the user's game. | |
| `export_begin` | `id`, `by`, `order`. See section 9. | |
| `export_slot_free` | `job_id`, `generation`, `slot` | |
| `export_pause`, `export_cancel` | `job_id` | |
| `export_resume` | `job_id`, `by` | |
| `worker_stop` | Close the game. Only hidden games. | |
| `turn_changed` | `scene_id`, `turn` | |
| `scene_changed` | `scene_id`, `recording_id`, `revision`, `by` | |
| `export_changed` | `job`. Its `name` is that of the scene when the video was asked for. `error` and `note` are in the language of this game. Its `note?` is a text for the user that is no error, such as that the look of the video changes in the middle, or that it is still `queued` because there is not enough memory. | |
| `recording_notice` | `action`, `by`. Shown as a small note such as "AI(claude-code) started recording". | |
| `thumbnail` | `scene_id`, `by?`, `at?` (when it was made). After `thumbnails_get`, and whenever there is a new one. | PNG |
| `library_changed` | `what`: `recordings`, `scenes`, `trash`, `settings` | |
| `reply` | `id`, `result` or `error` | |

**What may go to which game.** A message that does not fit the game is refused before it is sent or handled:

| To | Allowed |
|---|---|
| the user's game | `open_recording`, `close_recording`, `export_begin`, `export_resume` only with `by: "human"`. Never `preview_request`, `sight_request`, `make_restart_points`, `import_begin`, `worker_stop`. |
| a hidden game | Everything but `recording_control` and `recording_notice`. It may not send `tool_call`, `recording_continue`, `keep_restart_point` or `launch_profile`, and `recording` only for the recording of an `import_begin`. |

`by` is who caused it: `human`, or `ai:<name>` for an AI, a script or the command line. It cannot be left out. So an AI never makes
the user's game draw or open anything. Recording is the only thing it may ask of that game. `export_pause` and
`export_cancel` need no `by`, because they only stop something.

## 6. Recording

**The game decides, the core stores.** A key press and a `recording_control` do the same thing in the game. It happens at once,
also while no core is connected. The game makes up the `recording_id` and the ids of markers. It answers
`recording_control` with `{recording_id, tick}`, for a marker also `marker_id`, or with `not_in_world`, `client_busy`,
`recording_active` or `not_recording`.

Everything that belongs to a recording is a numbered step: `recording` with `recording_id`, `seq` (0, 1, 2, …) and `event`.

| `event` | Fields | Body |
|---|---|---|
| `started` | `name?`, `world_kind`, `server_address?`, `at`, `by`. Always number 0. | |
| `start_state` | `tick`, `more` | the whole state before this tick, after the start and after every pause |
| `restart_point` | `tick`, `more` | the whole state before this tick, to jump to. See section 7. |
| `packets` | `from_tick`, `to_tick`, `more` | what the game received |
| `own_actions` | `from_tick`, `to_tick`, `more` | what the player did |
| `summary` | `from_tick`, `to_tick` | rows, see section 10 |
| `resource_pack` | `tick`, `sha256`, `size` | |
| `marker` | `marker`: `id`, `tick`, `label?`, `color`; `by` | |
| `paused`, `resumed` | `tick`, `by` | |
| `stopped` | `tick`, `by`, `complete`. The last step. | |
| `cancelled` | `tick`, `by`. The last step. | |

`to_tick` belongs to the range. Sending once a second is a good pace. Markers and summaries may come after packets of the same
ticks.

**Bodies in pieces.** `more: true` means that the next step continues the same body. Put all pieces into the list in one go, so
that nothing gets between them. All pieces together have at most 256 MB. **A body whose last piece did not come is thrown away
as a whole**, for example if another step follows instead. The core never acknowledges a number in the middle of a body.
So after any break the game sends such a body again from its first piece, and no core ever has half of one.

**Ranges.** Nobody can begin to play in the middle of a body. Cut `packets` and `own_actions` at the same ticks, and send both
before the next ones: for example packets 600 to 619, own actions 600 to 619, packets 620 to 639, and so on. Otherwise
there is no place for a restart point (section 7).

**Nothing lost, nothing doubled**

1. The thread that runs the game puts each step into a list and goes on. It never waits. Another thread sends.
2. The game keeps every step until `recording_ack` names a higher `next`. The core sends it when the steps are **on the
   disk**, about every 5 seconds. So a core that dies loses nothing that the game has already forgotten.
3. After a break, the game connects again and sends `recording_continue`. The core answers `recording_ack`, and the game
   sends everything from `next` on. What the core has already is recognized by its number and skipped. If the core never
   heard of the recording, `next` is 0.
4. `resend: true` means that a step was missing: send everything from `next` on again.
5. The core waits 60 seconds (`reconnect_wait_seconds`) for the game, also after it was started anew, and then ends the
   recording as `recovered`. Whoever comes later hears `recording_ended`.
6. The list has a limit; 256 MB is a good value (a minute needs about 30 MB). When it is full, add `stopped` with
   `complete: false`, drop what comes after, and tell the player. The core ends the recording as `recovered`.
7. If the core cannot use a step (it cannot be read, its body makes no sense, or it is missing a second time), it does not
   ask again, because the same bytes would come. It ends the recording as `recovered`, keeps everything before that step, and
   sends `recording_ended`. This also goes for a broken last step. The game stops recording, empties its list, and tells the
   player.

8. If the core cannot write a recording, for example because the disk is full, it says so with `recording_problem` within
   seconds, also when only the end cannot be saved. It keeps the steps in memory, does not acknowledge them, and tries again every
   few seconds. When it can write again, it sends the same message without `problem`. The game goes on and tells the player at
   once, and it does not say "finished" as long as there is a problem. This is about one recording: another one may end meanwhile.
   After a break the core says it again, also for recordings that were stopped before. It keeps the steps for as long as the game is
   there, and for 5 minutes after it has gone. If a recording cannot even begin, `recording_problem` and `recording_ended` come
   together. If the core ends a recording by itself and something of it still waits for room, `recording_ended` comes first.

`Outbox` (game) and `Inbox` (core) in `src/recording.rs` do exactly this.

**Resource packs** are kept once for all recordings. After a `resource_pack` step the game sends `pack_offer`. The core answers
`pack_next` with the `offset` it needs. The game sends one `pack_part` of about 1 MB, waits for the next `pack_next`, and so on
until `done`. After a break the offer starts it again, and the core says where to go on.

## 7. Playing a recording

`replay_open` gives the facts. `replay_read` opens a stream: `stream` is a number the game chooses and uses once. The core
finds the **best start at or before `tick`**, sends that state, and then everything after it, in order:

| `item` in `stream_data` | Fields |
|---|---|
| `start_state` | `tick` |
| `packets`, `own_actions` | `from_tick`, `to_tick` |
| `pack` (for `pack_read`) | `offset` |
| `import` (for `import_read`) | |

`more: true` continues the same item in the next piece. At the end comes `stream_end`.

`credit` is how many bytes the core may send. The game adds more with `stream_credit` as it uses them up. The core stops when the
credit is used up and may go over it by one piece. Around 32 MB is a good start. For a jump, send `stream_close` and a new
`replay_read` with a new number. Ignore pieces with an old number.

`stream_credit` and `stream_close` count from the moment `replay_read` was sent, also if the core has not begun to send yet.

**Restart points** make jumps quick: states of the world about every 30 seconds. Without them everything still works; jumps
just take longer. There are three ways to them:

1. **While recording.** The game cuts `packets` and `own_actions` at a tick and sends the state before it as a step
   `restart_point`. That may come some seconds later, among the packets of later ticks, because the game copies its world
   little by little; the core finds the place by the tick. It leaves a point out if it has no place for it, while the
   recording is paused, or when the disk is behind. A point never ends a recording. The game makes none while much waits
   in its list, and drops one that is not complete when the recording pauses or ends.
2. **While the user plays a recording.** Where points are missing, the user's game keeps the state of a tick at which it
   took something new from the stream. It sends `keep_restart_point` with `id` and `tick` and, without waiting, the state
   as `restart_point` with this `id` as `order`. The answer is `{}` once it is saved, or an error if it is not wanted, which
   means nothing to the user. The game sends the next one only after the answer.
3. **By a hidden game** that has nothing else to do, for recordings that still miss some. The core asks for these with
   `make_restart_points`. It never asks the user's game, whoever wants them.

**The core decides which ticks can have one**, because it knows where one body ends and the next begins. If packets cover 600 to 619, a
state before tick 610 would be useless: the core cannot cut that body, so it would lose ticks or play them twice. A tick is
allowed if a body begins with it, everything recorded earlier ends before it, and nothing recorded later begins before it.
For this the core saves `from_tick` **and `to_tick`** of every `packets` and `own_actions` body.
`make_restart_points` names such ticks, smallest first. The game sends a `restart_point` for each in that order, with the
`id` of the order in `order`, and then the `reply`. The core refuses any other tick: it sends `cancel`, keeps the points that were
complete, and forgets the order; to a `keep_restart_point` it answers with an error. `RestartTicks` and `RestartIntake` in `src/restart.rs` do this.

## 8. The camera

Only the core works out cameras. `camera_watch` asks for the frames `start + i / fps`, `i` from 0 to `count - 1`, in seconds of
the video. The answer is one or more `camera_frames`. When the scene changes, all of it comes again with a higher `revision`.

To move the range, send the same `watch` with a higher `range` (1, 2, 3, …). Every `camera_frames` and `camera_end` names the
`range` it answers. Ignore those with an older `range` than the last one asked for, and those with a lower `revision` than the
last one seen: they were on their way already. After a new connection the game forgets the last `range` and `revision`, because
the core may be another one that counts from the beginning, and sends its `camera_watch` again. `first` counts from the `start` of that range. `camera_unwatch` ends the watch.
With `only`, a list of track ids, the cameras are worked out as if the scene had no other tracks: somebody looks at one track alone.
Only this watch knows of it, not the scene, its videos or anybody else. Ids that the scene does not have are no error.
A core from before this field takes no notice of it and sends the whole scene, so the game does not ask an outdated one.
With `draft`, a list of keyframes as `keyframes_set_bulk` takes them, the cameras are worked out as if these were in the scene already:
somebody drags something and sees what it does. The scene, its history and its videos know nothing of it either. If the scene cannot
take them, the cameras are those of the scene as it is. So it is with a core from before this field.
With `job_id` it is the scene of an export as it was when the video was asked for, which never changes.

The body has 72 bytes for each frame: `x, y, z, yaw, pitch, roll, fov, world_tick, time_of_day`, each a 64-bit float.
`warnings` in the head is a list of `{from, to, track_id, kind}`, counted from the first frame in this body, `to` not included.

`eyes` in the head is a list of `{from, to, uuid}`, counted in the same way: in these frames the camera **is** the eyes of this
entity. That is so without a `camera` track, where it is the one who recorded, and when a `track_entity` track follows a head with
an offset of less than a quarter of a block. Only the core can know it: between two ticks it blends the height of the eyes and the
place, while the game may already have the new ones. The game leaves out the body around these eyes. Through the eyes of a
player it also shows what belongs to seeing, such as night vision and blindness, whatever `show_hud` and `show_hand` say.
Frames without an entry belong to a free camera, which has none of that. With `aside: true` the camera is in that head but a
keyframe turned it away from where the eyes look: then only the body is left out, and all the rest is as for a free camera.

**How the world looks.** If a scene has tracks for it, `look` in the head names them, always in this order: `fog` (2 numbers: start,
end), `fog_color` and `sky_color` (3 each: red, green, blue, from 0 to 255), `weather` (2: rain, thunder), `night_vision` (1). Such a
track works in every frame, so the list holds for the whole body. **Behind all cameras** come the numbers of the first frame, in
the order of `look`, then those of the second, and so on, each a 64-bit float: at most 88 more bytes for a frame. `falls` is `rain`
or `snow`; without it the biome decides. The game shows thunder only as far as it rains (`thunder * rain`). A scene without such
tracks has neither of the two fields and the same body as before.

`preview_request` brings its cameras along. The game draws them in the order of the recording, which is quickest, sends each as
`preview_picture` with its `index` in the request, then answers.

`sight_request` asks what is in the way of a look, in numbers. The game goes to the tick, as for a picture, takes none, and answers
`{seen}`. Each has `inside?`, the block in which `from` is; `obstacle?`, the first block that the line meets; `first_solid?`, the first
one of kind `solid`; and `no_land_at?`, the first place `[x, y, z]` on the line where the game has no land at this tick, behind which
nothing is known. A block is `block` (its name), `kind`, `pos` and `distance` from `from`, 0 for the one around it. `kind` is one of
`solid`, `leaves`, `plant`, `glass` (all one sees through: also ice and bars), `fluid` and `thin` (what nobody bumps into: torches, rails,
cobwebs). A block counts with the shape one points at. The block at `to` does not count, nor do entities and blocks nobody sees, such
as barriers. The core asks for one tick at a time.

## 9. Video

**Order.** `export_begin` has `order`: `job_id`, `recording_id`, `settings`, `start`, `first_frame`, `frames_total`, `ring`, `sound`, and
`visible?`, what the scene hides (`false`) and shows (`true`) by name, as in `contracts.md`; the narrower name wins.
Frame `i` shows `start + i / fps`; `first_frame` is above 0 when a video goes on. Frames are numbered from the beginning of
the whole video. The game opens the recording and the picture file, asks for the cameras of the job, answers, and draws.

**Pictures** go through one file that both programs map into memory. The core makes it and deletes it. `ring` says where
everything is:

| Place | Contents |
|---|---|
| 0 | `TSRFRAME`, then `generation` (8 bytes) |
| `first_slot + n * slot_step` | slot `n`: `generation` (8), frame number (8), width (4), height (4) |
| the slot + `pixels_at` | the picture, `width * height * 4` bytes: red, green, blue, and one to ignore |

1. The game takes a free slot, copies the picture, fills in the 24 bytes, and sends `export_frame`.
2. The core copies the picture out and answers `export_slot_free`. Until then the game must not touch the slot.
3. If no slot is free, the drawing waits. That is wanted: the encoder sets the pace.

`bottom_up: true` says that the first row in the file is the lowest one, as graphics cards give it. Frames come in order without
holes. `incomplete: true` says that something that belongs on the picture did not come in time, such as a piece of land; without it,
all is there. The core then mentions it in the `note` of the video, or of the previews and at the picture itself. Map the file only after checking that it is `file_size` long, because Java would make it longer.

**Land that was not recorded yet.** `land_from: tick` says that the camera looks at land which the recorded game did not have at this
moment, because the server had not sent it yet, and that the recording has all of it from this tick on. The picture is as complete as
the recording. The game says it only of land that does come within the next 600 ticks, that was near enough to the player to be sent
already, and that takes at least 2 % of the picture without the last row of land that the game draws. In a video it looks at the first
frame, after each cut and once for each second, and says it once. The core puts it into the `note`, in words. Without it, nothing is said.

**Sound** is the body of `export_frame`: left and right in turn, as `sound` says (`rate`, `channels`, `format`: `s16le` or `f32le`).
Sample `floor(i * rate / fps + 0.5)` is the first one of frame `i`, so frame `i` has the samples up to the first one of
frame `i + 1`. At 60 fps that is always 800. `sound: null` means no body.

**A long way to a picture.** The core gives up a video if it hears nothing about it for 5 minutes. A game that needs longer for a
picture but gets ahead says `export_state` with `running` at least once a minute.

**What a game cannot show.** A shader pack may draw the sky itself, another mod may have taken a place in the game, or this version
has no block of that name. The video goes on, and `without` lists what is missing, by the names of the core: a kind of track
(`fog`), an export setting (`show_chat`) or an entry of `visible` (`block:minecraft:grss`). The game says it with `running` as soon as
the first picture is drawn, and again with `done`; for previews it is in the answer to `preview_request`. The core puts it into the
`note`, in words. It skips names that it does not know.

**Pause and end.** After `export_pause` the game finishes the present frame, says `export_state` with `paused`, and keeps everything
ready for `export_resume`. After `export_cancel` it lets go of everything, the recording and the picture file too, and says `cancelled`.
After the last frame the game says `done`. It keeps the file open until the core has given back every slot.

**Which order a message is about.** The same job can come to the same game again, for example after a pause. So every
`export_frame` and `export_state` carries the `generation` of the `ring` in the `export_begin` it belongs to. It is different for
every order. The core ignores what is about an earlier one.

**Calling off a start.** Opening a long recording takes time. If somebody pauses the video meanwhile, or it takes longer than the
core waits (5 minutes), the core sends `export_cancel` before the answer to `export_begin` has come. The game then stops opening
as soon as it can. It says `cancelled` after **every** `export_cancel`, also if it refused the order or has nothing to stop, and
only then takes the next `export_begin`. The answer to the first one may still come or not; nobody waits for it.

**Getting a game back from a paused video.** A paused video keeps its game busy, and there may be only one hidden game. If somebody
else needs it, the core sends `export_cancel`. That ends the drawing in this game, not the job: the core keeps the
job as `paused` with the frames it has. Later it sends a new `export_begin` with a new picture file and `first_frame`, to this
game or another one. The game needs to know nothing about it: to it, this is a new video.

**Unmapping.** The game must let go of the picture file as soon as an export ends in any way, or Windows cannot delete it. A
`MappedByteBuffer` stays mapped until the garbage collector finds it. So use `FileChannel.map(READ_WRITE, 0, size, arena)` with
`Arena.ofShared()`, and close the arena. Close it only when no thread is writing a picture any more. `Link.Ring` in
`java/Link.java` does this.

**When something breaks**

| What | Then |
|---|---|
| The game dies, or the link breaks | The export stops. Every frame before the missing one is good. The core deletes the file and later sends a new `export_begin` with a new file and `first_frame`. |
| The core dies | The game stops drawing and closes the file. The next core deletes files that are left over. |
| Another size | A new file. A file never changes its size, and size and `generation` in the slot are checked for every frame. |
| The file is cut short or gone | On Mac and Linux an ordinary error for the core, which reads it like a file. Windows does not allow it. |
| Windows keeps the file because the game has it open | It is deleted later, at the latest when the next core starts. |

## 10. The summary

The body of a `summary` step is a row of rows. The core keeps it apart from the game data and never needs the game to read it.

- text: 2 bytes for the length, then UTF-8. (Not `DataOutputStream.writeUTF`.)
- uuid: 16 bytes in the order they are written in
- numbers: little-endian. Positions and angles are 64-bit floats.

| Row | Contents |
|---|---|
| `1` (1 byte): one tick | tick (8), recorder uuid, eye x y z, yaw, pitch, dimension (text), time of day (4), weather (1: 0 clear, 1 rain, 2 thunder), number of entities (4), then the entities |
| an entity | uuid, kind (1: 0 player, 1 mob, 2 other), type (text), name (text), x y z, yaw, pitch, head yaw, height, eye height |
| `2` (1 byte): a block | tick (8), x y z (4 each, whole numbers), block after the change (text) |

## 11. Starting another game

`launch_profile` tells the core how the user's game was started, so that it can start a hidden one. **It never contains login data.**
The mod leaves out these game options with their values: `--accessToken`, `--username`, `--uuid`, `--xuid`, `--clientId`, `--userType`,
`--userProperties`, `--profileProperties`, and any option, also of Java, with `token`, `password`, `secret`, `credential`,
`session`, `proxyUser` or `proxyPass` in its name. Capital letters do not matter. `login.json` in the shared examples shows it.
It also leaves out what was meant for that one start only: the world or server to open at once (`--quickPlay…`), the size of
the window, and `-Dteseract.…`. `--graphicsBackend` is always there and says how the user's game really draws. Every argument whose
whole value equals one that was left out goes too, whatever its option is called.

`started_at` is when this game was started, in milliseconds since 1970. Every game tells its profile again after a break. So the core
keeps the one with the highest `started_at` for each line of versions, not the one that came last.

The core removes the same options once more while reading, before any other part can see or log them, and counts them in
`login_args_removed`.

**To start a hidden game**, the core runs `java`, `jvm_args`, `-cp` with the `class_path`, `main_class` and `game_args`, with these
changes:

| Option | Why |
|---|---|
| `-Dteseract.worker=<client id>` before the class | This makes it a hidden game. It says `hello` with this `client_id`. |
| `-Dteseract.data=<data folder>` before the class | Where it finds the core |
| `--gameDir <folder>` instead of the old one | Its own folder below `workers/`, as a whole path like from any launcher; `.` only if Java on Windows could not read all letters of it. In any other folder it ends at once with code 4. |
| `--accessToken none` | The game insists on the option, but any word will do. |
| `--offlineDeveloperMode` | Without a login there is nothing to ask Mojang's services. |
| `--graphicsBackend VULKAN` instead of the old one | Only after a hidden game that drew with OpenGL crashed while it loaded or drew, until the user's game starts again. A video whose first part was drawn in the other way goes on in that way if possible, so `OPENGL` can stand here too. |

On Windows the class path is too long for a command line: put everything into a file and run `java @file`. The mod does the rest:
no window, no sound, no input. It calls no service of Mojang. Only the skins of recorded players come from `textures.minecraft.net`, and
stay in the `skins` folder beside the assets. It asks for the core for up to 30 seconds. It ends by itself after `worker_stop`, and as soon as
the link breaks; it never starts a core. If it hangs while ending, it is gone after 15 seconds.
Four exit codes say that the mod gave up, which is no crash: 4 the wrong folder, 5 it hung while ending, 6 no core answered, 7 its
background threads did not end, so that it could not close the graphics device.

Ending a program by force while the graphics card draws for it can take the whole computer along. So a hidden game waits for the
`welcome` of the core before it opens the graphics device. Until it has sent that, the core may end it at once, and then it does not
send it any more. After that the core always says
`worker_stop`, and uses force only if the game is still there 10 seconds later. Only the end of the core itself leaves less time:
about 2.8 seconds from the moment the user signs out, less what a video needs to let go of its game, and none if the core is killed.
A mod from before this rule does not wait for the `welcome`, so the core may still end it at once while it loads.

## 12. Threads

The core uses ordinary threads that sleep until something arrives, not an async runtime. There are a handful of links at most. Two
idle games cost no CPU time that can be measured in 20 seconds, and the stand-in core, which contains the whole link, is a
program of 1.3 MB. Each link has one thread that reads and one that
writes. While the core handles a message, it does not read the next one of the same game, so a slow core slows down one link
and nothing else. The local HTTP server can work the same way, with one thread for each of its few connections.

## 12. Bringing in a recording of another mod

The core takes the file apart, a hidden game makes a recording of ours out of the pieces, and the core stores that. The core knows
only where one thing ends and the next begins; what the things mean is for the game.

1. `import_begin` names the new recording and the `format` of the old one (`flashback`).
2. The game asks for the old one with `import_read`. It can be read once.
3. The game sends the new one as `recording` steps, exactly as in section 6, from `started` to `stopped`, with a `restart_point` about every 600 ticks. It cannot pause: a cut in the
   old recording is only another `start_state`. The core answers with `recording_ack`. Steps with any other `recording_id` are ignored.
4. The game answers the `import_begin` with `{without}`: a list of `{what, count}` for what could not come along. `what` is `packets`
   (could not be read), `resource_packs` (not in the file), `unknown` (kinds of notes that this version does not know) or `end` (the rest of
   the file is damaged; `count` is the length that was good, in ticks).

If the core sends `cancel`, the link breaks, or the answer is an error, nothing is kept. Until all of it is there nobody sees the new
recording.

**The items of the stream.** Each body holds whole things, one after the other: a kind (1 byte), a length (4 bytes), so many bytes.

| Kind | Meaning | Bytes |
|---|---|---|
| 1 | a whole new state begins | 1 if it is the first one of the recording, 0 after a cut |
| 2 | the state is complete | |
| 3, 4 | a packet of the configuration or of the game | the packet with its number, as Minecraft writes it |
| 5 | something that the other mod writes down in its own way | its name in UTF-8, a 0, the rest |
| 6 | a tick ends | |
| 7 | the file is damaged from here on. The last one | |
