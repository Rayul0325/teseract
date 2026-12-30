"""The frame rate measurement with a pretend game and a pretend clock."""
from __future__ import annotations

import json
import subprocess
import sys
import tempfile
import types
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from fps import fps
from lib import process
from pretend_time import Clock


class Game:
    """Takes the place of `subprocess.Popen`. Reads its arguments from the file as Java does, says how it draws, and writes
    a line for each of `seconds` seconds. Then it ends, or before that when it is asked to close, as the game with the frame clock does."""

    # No number of a program: whoever tried to end this one by force would hit another.
    pid = None

    def __init__(self, clock: Clock, seconds: int, command: list[str], stdout, **_):
        words = [json.loads(line) for line in Path(command[1][1:]).read_text(encoding="utf-8").splitlines()]
        self.file = Path(words[words.index("--gameDir") + 1]) / "bench-clock.jsonl"
        self.ended = False
        stdout.write(f"Using graphics backend {words[words.index('--graphicsBackend') + 1].title()}\n".encode())
        for second in range(1, seconds + 1):
            clock.at(second, lambda second=second: self.write(second))
        clock.at(seconds + 1, self.kill)

    def write(self, second: int) -> None:
        if not self.ended:
            line = {"played": second, "frames": 90 if second < 45 else 120, "seconds": 1.0, "slow_ms": 12}
            with self.file.open("a", encoding="utf-8") as file:
                file.write(json.dumps(line) + "\n")

    def poll(self) -> int | None:
        if (self.file.parent / process.QUIT).exists():
            self.kill()
        return 0 if self.ended else None

    def kill(self) -> None:
        self.ended = True

    def wait(self) -> int:
        return 0


class Fps(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.folder, self.clock = Path(temporary.name), Clock()
        config = self.folder / "launch.cfg"
        config.write_text("commonProperties\n\tfabric.development=true\nclientArgs\n\t--assetIndex\n\t26.4.1-36\n", encoding="utf-8")
        self.launch = {"java": "java", "config": str(config), "clock": "c.jar", "game": ["a.jar", "b.jar"], "teseract": ["t"]}

    def play(self, seconds: int = 200, graphics: str = "opengl") -> dict:
        starter = types.SimpleNamespace(Popen=lambda command, **how: Game(self.clock, seconds, command, **how), DEVNULL=subprocess.DEVNULL, STDOUT=subprocess.STDOUT)
        with mock.patch.object(fps, "time", self.clock), mock.patch.object(fps, "subprocess", starter):
            return fps.play(self.launch, self.folder / "game", graphics, None)

    def test_command(self):
        words = fps.command(self.launch, Path("g"), "opengl", None)
        self.assertIn("-Dfabric.development=true", words)
        self.assertNotIn("t", words[words.index("-cp") + 1].replace(";", ":").split(":"))

    def test_counts_only_after_warming_up(self):
        self.assertAlmostEqual(self.play()["fps"], (2 * 90 + 38 * 120) / 40)

    def test_a_game_that_ends_early_gives_no_number(self):
        with self.assertRaisesRegex(SystemExit, "does not play"):
            self.play(seconds=60)

    def test_the_wrong_way_of_drawing_gives_no_number(self):
        command = fps.command
        with mock.patch.object(fps, "command", lambda launch, folder, _, core: command(launch, folder, "vulkan", core)):
            with self.assertRaisesRegex(SystemExit, "does not draw with opengl"):
                self.play()



class Limit(unittest.TestCase):
    """Frame rates of the night of 2026-12-28: pieces of eight seconds, in a window on a Mac."""

    VULKAN = [(301.25, 300.25), (301.7, 301.7), (299.2, 301.2), (300.9, 300.7), (300.85, 300.3), (300.5, 300.55), (300.9, 299.0), (298.75, 298.55)]
    OPENGL = [(128.05, 123.75), (129.55, 124.35), (124.7, 126.4), (124.85, 123.35), (123.95, 121.4), (122.7, 121.25), (122.15, 122.85), (126.5, 122.2)]

    def report(self, pairs, graphics: str, system: str = "linux") -> tuple[dict, str]:
        rounds = [{"without": {"fps": a, "slow_ms": 8}, "with": {"fps": b, "slow_ms": 8}} for a, b in pairs]
        return fps.report(rounds, graphics, False, {}, system)

    def test_a_limit_gives_no_percentage(self):
        result, plain = self.report(self.VULKAN, "vulkan")
        self.assertEqual(result["verdict"], "not_measured")
        self.assertAlmostEqual(result["held_back_at_fps"], 300.9, places=1)
        self.assertNotIn("%", plain)

    def test_without_a_limit_it_is_judged(self):
        result, plain = self.report(self.OPENGL, "opengl")
        self.assertEqual((result["verdict"], result["held_back_at_fps"]), ("pass", None))
        self.assertIn("% 떨어짐", plain)

    def test_close_to_the_known_limit_of_a_mac(self):
        self.assertEqual(self.report([(291.5, 280.3)], "vulkan", "darwin")[0]["verdict"], "not_measured")
        self.assertIsNone(self.report([(291.5, 280.3)], "vulkan", "win32")[0]["held_back_at_fps"])
        self.assertIsNone(self.report([(133.3, 131.1)], "opengl", "darwin")[0]["held_back_at_fps"])

    def test_a_loss_that_is_too_large_counts_at_a_limit_too(self):
        result, plain = self.report([(a, 0.8 * b) for a, b in self.VULKAN], "vulkan", "darwin")
        self.assertEqual(result["verdict"], "fail")
        self.assertIn("적어도 ", plain)


if __name__ == "__main__":
    unittest.main()
