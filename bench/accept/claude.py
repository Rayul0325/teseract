"""Runs Claude Code with nothing but the Teseract tools, and reads what it did.

It gets no built-in tool, no other MCP server, and none of the owner's settings, hooks, skills or instructions
(`--setting-sources ""`), works in an empty folder, and leaves no session behind. Only the sign-in is the owner's: a
folder of settings of its own (CLAUDE_CONFIG_DIR) would need another one.

Where nobody is signed in, another computer can lend its Claude Code: the last check runs with `--claude elsewhere` and leaves its
requests in its work folder, and meanwhile this program runs on the computer with the sign-in:

  claude.py --ssh <host> --python <python there> --work <the work folder there>

It fetches each request, starts Claude Code here with the Teseract server there, over SSH, and brings the output back.
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import json
import os
import subprocess
import tempfile
import time
from dataclasses import dataclass, field
from pathlib import Path

SERVER = "teseract"
PREFIX = f"mcp__{SERVER}__"


def command(claude: str, request: str, config: Path, turns: int, model: str) -> list[str]:
    return [claude, "-p", request, "--model", model, "--max-turns", str(turns), "--output-format", "stream-json", "--verbose", "--mcp-config", str(config), "--strict-mcp-config", "--setting-sources", "", "--tools", "", "--allowedTools", f"mcp__{SERVER}", "--permission-mode", "dontAsk", "--disable-slash-commands", "--no-session-persistence"]


ELSEWHERE = "elsewhere"
# Starts the server from a path without spaces or letters that a shell on the way could spoil.
SERVE = "import subprocess, sys\nsys.exit(subprocess.call({command!r}))\n"


class Elsewhere:
    """Claude Code on another computer, as far as this one can see: a file says when it has ended."""

    def __init__(self, work: Path):
        self.ended = work / "ended"

    def wait(self, seconds: float) -> None:
        until = time.monotonic() + seconds
        while not self.ended.exists():
            if time.monotonic() > until:
                raise SystemExit(f"nobody has done {self.ended.parent}. Is claude.py --ssh running?")
            time.sleep(0.5)

    def kill(self) -> None:
        if not self.ended.exists():
            self.ended.write_text("nobody", encoding="utf-8")

    @property
    def left_settings_alone(self) -> bool:
        """Of the owner of the other computer."""
        return self.ended.read_text(encoding="utf-8") == "same"


def surroundings() -> dict[str, str]:
    # Whoever runs this may be inside Claude Code already. That must not reach the new one. Without a key in the
    # environment it uses the owner's subscription, never a paid key.
    outside = {name: value for name, value in os.environ.items() if name == "CLAUDE_CONFIG_DIR" or not name.startswith(("CLAUDE", "TESERACT", "ANTHROPIC_API_KEY"))}
    return {**outside, "CLAUDE_CODE_DISABLE_AUTO_MEMORY": "1"}


def launch(claude: str, request: str, work: Path, server: dict, turns: int, model: str) -> subprocess.Popen:
    (work / "empty").mkdir(parents=True, exist_ok=True)
    config = work / "mcp.json"
    config.write_text(json.dumps({"mcpServers": {SERVER: {"type": "stdio", **server}}}), encoding="utf-8")
    with (work / "output.jsonl").open("wb") as out, (work / "errors.txt").open("wb") as errors:
        return subprocess.Popen(command(claude, request, config, turns, model), cwd=work / "empty", env=surroundings(), stdin=subprocess.DEVNULL, stdout=out, stderr=errors)


def start(claude: str, request: str, work: Path, program: Path, data: Path, turns: int = 80, model: str = "opus"):
    """`work` is a new folder: the request, the output and an empty folder to work in."""
    work.mkdir(parents=True)
    (work / "request.txt").write_text(request, encoding="utf-8")
    server = [str(program), "mcp", "--data", str(data)]
    if claude != ELSEWHERE:
        return launch(claude, request, work, {"command": server[0], "args": server[1:]}, turns, model)
    (work / "serve.py").write_text(SERVE.format(command=server), encoding="utf-8")
    # The last file, so that everything is there when the other computer sees it.
    (work / "asked.json").write_text(json.dumps({"request": request, "turns": turns, "model": model}), encoding="utf-8")
    return Elsewhere(work)


# Everything that this computer wants of the other one goes through this, as base64 on one line.
FAR = """import base64, json, pathlib, sys
work = pathlib.Path(sys.argv[1])
if sys.argv[2] == "look":
    new = [one.parent for one in work.glob("*/asked.json") if not (one.parent / "taken").exists()]
    for one in new:
        (one / "taken").touch()
    print(base64.b64encode(json.dumps([[str(one), json.loads((one / "asked.json").read_text(encoding="utf-8"))] for one in new]).encode()).decode())
else:
    folder = pathlib.Path(base64.b64decode(sys.argv[3]).decode())
    (folder / "output.jsonl").write_bytes(sys.stdin.buffer.read())
    (folder / "ended").write_text(sys.argv[4])
"""


def lend(host: str, python: str, work: str, claude: str, minutes: float) -> int:
    """Looks for requests until `minutes` have passed without one."""
    far = "exec(__import__('base64').b64decode('" + base64.b64encode(FAR.encode()).decode() + "'))"

    def ask(*words: str, given: bytes = b"") -> bytes:
        line = " ".join([python, "-c", f'"{far}"', *words])
        return subprocess.run(["ssh", "-o", "BatchMode=yes", "-o", "ConnectTimeout=10", host, line], input=given, stdout=subprocess.PIPE, check=True).stdout

    settings = owners_settings()
    running: list[tuple[str, Path, subprocess.Popen]] = []
    until = time.monotonic() + minutes * 60
    while time.monotonic() < until or running:
        for folder, what in json.loads(base64.b64decode(ask(work, "look"))):
            here = Path(tempfile.mkdtemp(prefix="tsr-claude-"))
            server = {"command": "ssh", "args": ["-o", "BatchMode=yes", host, f"{python} {folder}/serve.py"]}
            running.append((folder, here, launch(claude, what["request"], here, server, what["turns"], what["model"])))
            print(f"{folder}: began, output in {here}", flush=True)
        for one in [one for one in running if one[2].poll() is not None]:
            running.remove(one)
            ask(work, "bring", base64.b64encode(one[0].encode()).decode(), "same" if owners_settings() == settings else "changed", given=(one[1] / "output.jsonl").read_bytes())
            print(f"{one[0]}: brought back", flush=True)
            until = time.monotonic() + minutes * 60
        time.sleep(2)
    return 0


@dataclass
class Call:
    tool: str
    args: dict
    failed: bool = False
    pictures: int = 0


@dataclass
class Story:
    tools: list[str] = field(default_factory=list)
    model: str = ""
    calls: list[Call] = field(default_factory=list)
    result: dict = field(default_factory=dict)

    @property
    def finished(self) -> bool:
        return self.result.get("subtype") == "success" and not self.result.get("is_error")

    @property
    def only_teseract(self) -> bool:
        return bool(self.tools) and all(name.startswith(PREFIX) for name in self.tools) and all(call.tool.startswith(PREFIX) for call in self.calls)

    def did(self, *names: str) -> list[int]:
        """Where in the story these tools worked."""
        return [i for i, call in enumerate(self.calls) if call.tool.removeprefix(PREFIX) in names and not call.failed]


def read(work: Path) -> Story:
    """Reads the output, and puts the pictures that Claude saw beside it, for eyes."""
    story, waiting, pictures = Story(), {}, 0
    for line in (work / "output.jsonl").read_text(encoding="utf-8").splitlines():
        try:
            message = json.loads(line)
        except ValueError:
            continue
        if message.get("type") == "system" and message.get("subtype") == "init":
            story.tools, story.model = message.get("tools", []), message.get("model", "")
        elif message.get("type") == "result":
            story.result = {name: message.get(name) for name in ("subtype", "is_error", "num_turns", "duration_ms", "result", "permission_denials")}
        elif message.get("type") in ("assistant", "user") and isinstance(message["message"]["content"], list):
            for part in message["message"]["content"]:
                if part["type"] == "tool_use":
                    waiting[part["id"]] = call = Call(part["name"], part["input"])
                    story.calls.append(call)
                elif part["type"] == "tool_result" and part["tool_use_id"] in waiting:
                    call = waiting[part["tool_use_id"]]
                    call.failed = bool(part.get("is_error"))
                    for piece in part["content"] if isinstance(part["content"], list) else []:
                        if piece["type"] == "image" and piece["source"]["type"] == "base64":
                            pictures += 1
                            call.pictures += 1
                            (work / f"seen-{pictures:02}.png").write_bytes(base64.b64decode(piece["source"]["data"]))
    return story


def owners_settings() -> dict[str, str]:
    """Fingerprints of what the owner set up, to show that nothing of it changes. `~/.claude.json` is left out: every
    Claude Code on the computer writes its counters there."""
    folder = Path(os.environ.get("CLAUDE_CONFIG_DIR") or Path.home() / ".claude")
    names = ("settings.json", "settings.local.json", "CLAUDE.md", "keybindings.json")
    return {name: hashlib.sha256((folder / name).read_bytes()).hexdigest() for name in names if (folder / name).is_file()}


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--ssh", required=True)
    parser.add_argument("--python", default="python3")
    parser.add_argument("--work", required=True, help="a whole path, without spaces")
    parser.add_argument("--claude", default="claude")
    parser.add_argument("--minutes", type=float, default=15, help="ends when there was no request for so long")
    args = parser.parse_args()
    if any(letter.isspace() for letter in args.work + args.python):
        parser.error("no spaces: they do not come through every shell")
    return lend(args.ssh, args.python, args.work, args.claude, args.minutes)


if __name__ == "__main__":
    raise SystemExit(main())
