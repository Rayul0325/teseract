# Shared examples

The Rust side (`tests/examples.rs`) and the Java side read these same files. If one side changes how it writes or
reads something, its test fails. `docs/protocol.md` says what the messages mean.

The Rust tests write the files: `TESERACT_WRITE_EXAMPLES=1 cargo test -p teseract-link --test examples`. Never edit
them by hand. Adding files is fine. Once a mod is out, a change to an existing one breaks it and needs a new protocol
version.

## Files

| File | Contents |
|---|---|
| `handshake/*.json` | the first words of both sides, with every kind of refusal |
| `to-core/*.json` | at least one example of every message a game sends |
| `to-game/*.json` | at least one example of every message a game gets |
| `later/*.json` | things a later version might send, and in `then` what to do with them |
| `wire/game-talks.bin`, `wire/core-talks.bin` | whole conversations, byte by byte; the `.json` beside each lists the messages in it |
| `bodies/cameras.*`, `bodies/summary.*` | the two bodies with a fixed layout, as bytes and as JSON |
| `ring/ring.frames`, `ring/ring.json` | a picture file with two tiny pictures, and what was written into it |
| `sound.json` | how many samples belong to each frame, for several frame rates |
| `login.json` | start options as Java reports them, and what may be sent |

A message file is `{"head": …, "body": "hex"}`. Without a body, `body` is missing.

## How the mod uses them

Point the unit tests at this folder, for example with a system property set in `build.gradle`. Then:

1. For each file in `to-game` and `handshake`: read `head` into the mod's own type and check the fields.
2. For each file in `to-core`: build the same message from the mod's own types, write it, read both as JSON and compare.
   The order of fields does not matter, so do not compare text.
3. Take `wire/*.bin` apart and compare with the list. Writing the same head and body gives the same bytes.
4. Write `summary.bin` from `summary.json`, `ring.frames` from `ring.json`, and the lists in `sound.json` and `login.json`.

`java/LinkCheck.java` does all of this with plain Java 25, and `java/Link.java` is a small working game side.

## The stand-in core

A pretend core for the mod's tests. It lets games in like the real one, keeps recordings on the disk, writes down what
it hears, and otherwise follows a script.

```
cd core && cargo build -p teseract-link --bin teseract-stand-in-core
teseract-stand-in-core --data <data folder> --out <results folder> [--script <file>]
```

Each option can also be an environment variable: `TESERACT_STAND_IN_DATA`, `TESERACT_STAND_IN_OUT`,
`TESERACT_STAND_IN_SCRIPT`. Options it does not know are ignored, so the mod can start it with the command line of the
real core. It is ready when `<data folder>/link/address` can be connected to.

It ends with 0 after `stop` or after making room for a newer core, 2 without its options, 3 if another core runs for
this folder, and 9 after `die`.

**Results folder**

- `received.jsonl`: one line for everything that happened:
  `{"at", "what", "client_id", "role", "head", "body_bytes", "body"}`. `what` is `started`, `connected`, `message`,
  `bad_message`, `gone`, `recovered`, `answer`, `gave_way`, `failed`, `bad_control`, `died` or `stopped`. `body` is hex, or `null`
  above 64 KB. Login data is removed before anything is written; `login_args_removed` in the `launch_profile` message
  must be 0, otherwise the mod sent some.
- `recording-<id>.steps`: the steps of a recording, in order, in the form they had on the wire. Bodies that came in pieces are
  put together, under the number of the last piece. Started again with the same folders, the stand-in goes on with them.
- `recording-<id>.recovered`: it ended without its last step, because its game did not come back in time, said `goodbye`
  too early, or sent something unusable. `received.jsonl` has a line `recovered` for it.
- `control.jsonl`: write lines into this file to make it act now, for all games. Each line is one action.

**Script**

```json
{
  "version": "0.1.0", "protocol_min": 1, "protocol_max": 1, "busy": false,
  "reconnect_wait_seconds": 60, "ack_every": 1,
  "rules": [
    { "on": "connected", "where": { "role": "main" }, "times": 1,
      "do": [ { "wait_ms": 200 }, { "send": { "head": { "type": "library_changed", "what": "scenes" } } } ] },
    { "on": "tool_call", "where": { "tool": "settings_get" }, "do": [ { "reply": { "auto_record": false } } ] },
    { "on": "recording", "where": { "seq": 40 }, "times": 1, "do": [ "die" ] }
  ]
}
```

Everything in it can be left out. `on` is the `type` of a message, or `connected`. `where` compares fields of the head.
`times` also counts across restarts, so a core that dies once does not die again. Actions: `{"send": {"head", "body"}}`,
`{"ask": {"head", "body"}}` (sends a request; leave out its `id`; the answer becomes a line with `what` = `answer` and
`{"to", "id", "result" or "error"}` as its `head`),
`{"reply": result}`, `{"reply_error": error}`, `{"wait_ms": n}`, `"cut"` (the link breaks), `"die"` (the program ends
as if it had been killed) and, only in `control.jsonl`, `"stop"`.

Without a rule, `tool_call` with a real tool name gets `{}`, `thumbnails_get` gets `{"count": 0}`, an unknown tool and
`replay_open` get `not_found`, and
recordings are acknowledged after every `ack_every` steps.
