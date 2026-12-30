"""The parts of the last check that judge: whether the user's game was left alone, and what Claude Code did."""
from __future__ import annotations

import base64
import contextlib
import io
import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from accept import claude, undisturbed
from lib import process

GAME, HIDDEN = 100, 200


def looks(start: int, **other) -> list[dict]:
    """A minute in which nobody touches anything; the last input was at second -30."""
    return [{"at": start + i, "front": GAME, "windows": {"100": 1}, "mouse": [5, 5], "input_ago": start + i + 30.0, **other} for i in range(60)]


def clock(start: int, frames: int = 60, **other) -> list[dict]:
    return [{"at": start + i, "seconds": 1.0, "frames": frames, "slow_ms": 17.0, "longest_ms": 20.0, "state": {"screen": "", "volume": 1.0, **other}} for i in range(60)]


class LeftAlone(unittest.TestCase):
    def judge(self, busy=None, clock_busy=None, changed=(), loud=(set(), {GAME}), calm_changed=()):
        return undisturbed.judge(looks(0), busy or looks(60), {HIDDEN}, list(loud), clock(0), clock_busy or clock(60), set(calm_changed), {"saves/open/level.dat", "logs/latest.log", *changed}, "open")

    def test_nothing_happened(self):
        self.assertEqual(self.judge()["verdict"], "pass")

    def test_every_kind_of_trace_is_seen(self):
        last = looks(60)
        last[30]["front"] = HIDDEN
        cases = {
            "window": {"busy": looks(60, windows={"100": 1, "200": 1})},
            "focus": {"busy": last},
            "input": {"busy": looks(60, mouse=[9, 9])},
            "speakers": {"loud": [set(), {HIDDEN}]},
            "game_itself": {"clock_busy": clock(60, screen="PauseScreen")},
            "frames": {"clock_busy": clock(60, frames=50)},
            "files": {"changed": ["options.txt"]},
        }
        for name, how in cases.items():
            with self.subTest(name=name):
                result = self.judge(**how)
                self.assertEqual({part for part, one in result.items() if isinstance(one, dict) and one["verdict"] == "fail"}, {name})
        self.assertEqual(self.judge(changed=["saves/other/level.dat"])["files"]["changed"], ["saves/other/level.dat"])
        self.assertEqual(self.judge(changed=["usercache.json"], calm_changed=["usercache.json"])["verdict"], "pass")

    def test_input_by_somebody(self):
        busy = looks(60)
        for look in busy[20:]:
            look["input_ago"] = look["at"] - 80
        self.assertEqual(self.judge(busy=busy)["input"]["verdict"], "fail")

    def test_without_hidden_games_or_clock_nothing_is_shown(self):
        result = undisturbed.judge(looks(0), looks(60), set(), [None], [], [], set(), set(), "open")
        self.assertEqual({name for name, one in result.items() if isinstance(one, dict) and one["verdict"] == "undecided"}, {"window", "speakers", "game_itself", "frames"})

    def test_finds_programs_of_programs(self):
        # Both stay until this test closes their input, however long it takes to get there.
        inner = "import sys; sys.stdin.read()"
        outer = subprocess.Popen([sys.executable, "-c", f"import subprocess, sys; one = subprocess.Popen([sys.executable, '-c', {inner!r}]); print(one.pid, flush=True); one.wait()"], stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)
        try:
            child = int(outer.stdout.readline())
            self.assertIn(child, process.started_by(os.getpid()))
            process.end(child)
        finally:
            outer.kill()
            outer.communicate()

    def test_a_game_is_asked_to_close_before_force(self):
        waits = "import pathlib, sys, time\nwhile not pathlib.Path(sys.argv[1]).exists(): time.sleep(0.02)"
        with tempfile.TemporaryDirectory() as name:
            for program, listens in ((waits, True), ("import time; time.sleep(600)", False)):
                game = subprocess.Popen([sys.executable, "-c", program, str(Path(name) / process.QUIT)])
                try:
                    with contextlib.redirect_stderr(io.StringIO()) as said:
                        self.assertEqual(process.leave(game.pid, Path(name), lambda: game.poll() is None, 60 if listens else 0.3), listens)
                    self.assertEqual("by force" in said.getvalue(), not listens)
                    self.assertEqual(game.wait(30) == 0, listens)
                finally:
                    game.kill()
                    game.wait()
                self.assertFalse((Path(name) / process.QUIT).exists(), "the next game would close at once")

    def test_fingerprints(self):
        with tempfile.TemporaryDirectory() as name:
            folder = Path(name)
            (folder / "options.txt").write_text("a")
            (folder / "saves").mkdir()
            before = undisturbed.files(folder)
            (folder / "options.txt").write_text("b")
            (folder / "saves/new").write_text("")
            self.assertEqual(undisturbed.changes(before, undisturbed.files(folder)), {"options.txt", "saves/new"})


class Story(unittest.TestCase):
    def read(self, *more, tools=("mcp__teseract__status",)):
        lines = [{"type": "system", "subtype": "init", "tools": list(tools), "model": "m"}, *more, {"type": "result", "subtype": "success", "is_error": False, "num_turns": 3, "result": "SCENE x"}]
        with tempfile.TemporaryDirectory() as folder:
            (Path(folder) / "output.jsonl").write_text("no json\n" + "\n".join(map(json.dumps, lines)), encoding="utf-8")
            story = claude.read(Path(folder))
            return story, sorted(one.name for one in Path(folder).glob("*.png"))

    @staticmethod
    def call(number: int, tool: str, failed=False, picture=False) -> list[dict]:
        content = [{"type": "image", "source": {"type": "base64", "data": base64.b64encode(b"png").decode()}}] if picture else [{"type": "text", "text": "{}"}]
        return [{"type": "assistant", "message": {"content": [{"type": "tool_use", "id": str(number), "name": tool, "input": {}}]}}, {"type": "user", "message": {"content": [{"type": "tool_result", "tool_use_id": str(number), "is_error": failed, "content": content}]}}]

    def test_reads_what_happened(self):
        story, pictures = self.read(*self.call(1, "mcp__teseract__summary_at"), *self.call(2, "mcp__teseract__track_add", failed=True), *self.call(3, "mcp__teseract__preview_frames", picture=True), *self.call(4, "mcp__teseract__track_add"))
        self.assertTrue(story.finished and story.only_teseract)
        self.assertEqual((story.did("track_add"), story.did("summary_at"), story.calls[2].pictures, pictures), ([3], [0], 1, ["seen-01.png"]))

    def test_another_tool_is_noticed(self):
        self.assertFalse(self.read(tools=("mcp__teseract__status", "Bash"))[0].only_teseract)

    def test_the_command_leaves_out_everything_else(self):
        words = claude.command("claude", "hello", Path("c.json"), 5, "opus")
        for option, value in (("--tools", ""), ("--setting-sources", ""), ("--max-turns", "5"), ("--allowedTools", "mcp__teseract")):
            self.assertEqual(words[words.index(option) + 1], value)
        self.assertIn("--strict-mcp-config", words)


if __name__ == "__main__":
    unittest.main()
