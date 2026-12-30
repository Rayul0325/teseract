"""The comparison with files that a plan writes at certain moments of a pretend clock, instead of two mods."""
from __future__ import annotations

import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import against_flashback as compare
from pretend_time import Clock


class Files(unittest.TestCase):
    def setUp(self):
        self.clock = Clock()
        patch = mock.patch.object(compare, "time", self.clock)
        patch.start()
        self.addCleanup(patch.stop)

    def test_growth_and_time(self):
        with tempfile.TemporaryDirectory() as name:
            folder = Path(name)
            (folder / "old.mp4").write_bytes(bytes(500))
            begun = self.clock.time()

            def write():
                with (folder / "new.mp4").open("ab") as file:
                    file.write(bytes(1000))

            for moment in (0.3, 0.5, 0.7, 0.9, 1.1):
                self.clock.at(moment, write)
            # A later click, somewhere else, must not count.
            seconds, size = compare.video_time(folder, 0.6, 20, [begun - 50, begun, begun + 9])
            self.assertEqual(size, 5000)
            # The time ends with the last write, not with the wait after it. It is seen at the next look, 0.05 s later at most.
            self.assertGreaterEqual(seconds, 1.1 - 1e-6)
            self.assertLessEqual(seconds, 1.15 + 1e-6)

    def test_sizes_of_a_round_and_later(self):
        with tempfile.TemporaryDirectory() as name:
            ours, theirs, results, later = (Path(name) / one for one in ("ours", "theirs", "size.jsonl", "later.jsonl"))
            (ours / "old").mkdir(parents=True)
            (ours / "old/data").write_bytes(bytes(99))
            theirs.mkdir()

            def answers(text):
                if "끝낸" in text:
                    (ours / "new").mkdir()
                    (ours / "new/data").write_bytes(bytes(3000))
                    (theirs / "one.file").write_bytes(bytes(4000))

            words = ["x", "size", "--round", "1", "--ours", str(ours), "--theirs", str(theirs), "--results", str(results), "--quiet", "0.1"]
            with mock.patch("builtins.input", answers), mock.patch.object(sys, "argv", words):
                compare.main()
            self.assertEqual(compare.paired.load(results), {1: {"ours": 3000, "theirs": 4000}})
            (ours / "new/points").write_bytes(bytes(1500))
            with mock.patch.object(sys, "argv", ["x", "again", "--ours", str(ours), "--results", str(results), "--out", str(later)]):
                compare.main()
            self.assertEqual(compare.paired.load(later), {1: {"ours": 4500, "theirs": 4000}})

    def test_without_a_click(self):
        with tempfile.TemporaryDirectory() as name:
            self.clock.at(0.2, lambda: (Path(name) / "a").write_bytes(b"1"))
            with self.assertRaisesRegex(SystemExit, "no click"):
                compare.video_time(Path(name), 0.1, 5, [self.clock.time() - 500])


if __name__ == "__main__":
    unittest.main()
