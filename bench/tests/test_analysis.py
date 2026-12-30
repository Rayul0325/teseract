"""python3 -m unittest discover -s bench/tests    Needs ffmpeg. Takes about half a minute."""
from __future__ import annotations

import copy
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import made_up
import size
from analysis import check_shaders, check_video
from lib import camera, look, measure, paired, stage

GRADE = ((0.7, 40), (0.75, 25), (0.65, 10))  # warm and pale, as a shader pack may do


def moved(data: dict, **by) -> dict:
    other = copy.deepcopy(data)
    for frame in other["frames"]:
        for name, more in by.items():
            frame[name] += more
    return other


def one_late(data: dict) -> dict:
    """Every frame shows what belongs to the one before."""
    other = copy.deepcopy(data)
    for i, frame in enumerate(other["frames"]):
        source = data["frames"][max(0, i - 1)]
        frame.update({name: source[name] for name in ("pos", "yaw", "pitch", "roll", "fov", "world_tick")})
    return other


class Video(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temporary = tempfile.TemporaryDirectory(prefix="tsr")
        cls.folder = Path(cls.temporary.name)
        cls.data = made_up.camera_data(frames=600)

    @classmethod
    def tearDownClass(cls):
        cls.temporary.cleanup()

    def look(self, name: str, data=None, sound=False, **how) -> dict:
        file = self.folder / f"{name}.mp4"
        made_up.write(file, data or self.data, sound=sound, **how)
        return check_video.check(file, data or self.data, sound, 2.0)

    def test_right(self):
        result = self.look("right", sound=True)
        self.assertEqual(result["verdict"], "pass", result)
        self.assertGreaterEqual(result["sound"]["bells_seen"], 3)
        self.assertLess(result["camera"]["middle_px"], 0.5)

    def test_right_with_other_colors(self):
        result = self.look("graded", tint=GRADE)
        self.assertEqual(result["verdict"], "pass", result)

    def test_camera_elsewhere(self):
        for by in ({"yaw": 0.6}, {"pitch": -0.6}, {"roll": 3.0}, {"fov": 2.0}):
            with self.subTest(by=by):
                self.assertEqual(self.look("elsewhere", shown=moved(self.data, **by))["camera"]["verdict"], "fail")

    def test_one_frame_late(self):
        quick = made_up.camera_data(frames=240)
        result = self.look("late", data=quick, shown=one_late(quick))
        self.assertEqual(result["camera"]["verdict"], "fail", result)

    def test_the_world_is_at_another_moment(self):
        result = self.look("clock-2", clock_off=2)
        self.assertEqual((result["camera"]["verdict"], result["time"]["verdict"]), ("pass", "fail"), result)

    def test_many_uneven_ticks_need_another_video(self):
        many = tuple(range(42, 120, 2))
        first, same, other = self.look("many", uneven=many), self.look("many-again", uneven=many), self.look("even")
        self.assertEqual(first["time"]["verdict"], "undecided", first)
        settled = check_video.beside_another(first, same)
        self.assertEqual((settled["verdict"], settled["time"]["that_differ"]), ("pass", 0), settled)
        self.assertEqual(check_video.beside_another(first, other)["verdict"], "fail")
        self.assertEqual(check_video.beside_another(first, {})["time"]["verdict"], "undecided")
        # One tick too many for half of the video.
        self.assertEqual(check_video.beside_another(self.look("clock", clock_off=1), other)["verdict"], "fail")

    def test_a_world_that_was_uneven_is_no_mistake_of_the_video(self):
        result = self.look("uneven", uneven=(50, 91))["time"]
        self.assertEqual((result["verdict"], result["ticks_uneven_in_the_recording"]), ("pass", 2), result)
        result = self.look("stray", stray=200)["time"]
        self.assertEqual((result["verdict"], len(result["ticks_with_frames_of_two_moments"])), ("fail", 1), result)

    def test_sound_too_late_or_missing(self):
        self.assertEqual(self.look("late-sound", sound=True, late=0.12)["sound"]["verdict"], "fail")
        file = self.folder / "silent.mp4"
        made_up.write(file, self.data, sound=False)
        self.assertEqual(check_video.check(file, self.data, True, 2.0)["sound"]["verdict"], "fail")

    def test_standing_still_proves_nothing(self):
        self.assertEqual(self.look("still", data=made_up.camera_data(still=True))["camera"]["verdict"], "undecided")

    def test_a_frame_is_missing(self):
        short = made_up.camera_data(frames=120)
        file = self.folder / "short.mp4"
        made_up.write(file, short, sound=False)
        longer = made_up.camera_data(frames=121)
        self.assertEqual(check_video.check(file, longer, False, 2.0)["file"]["verdict"], "fail")

    def test_shaders(self):
        short, files = made_up.camera_data(frames=60), [self.folder / f"s{i}.mp4" for i in range(3)]
        for file, tint in zip(files, (GRADE, None, None)):
            made_up.write(file, short, tint=tint, sound=False)
        self.assertEqual(check_shaders.check(*files)["verdict"], "pass")
        self.assertEqual(check_shaders.check(files[1], files[2], files[1])["verdict"], "fail")


class Numbers(unittest.TestCase):
    def test_interval(self):
        # From tables of the sign test: 6 values reach 96.9 %, 10 values use the second smallest and largest.
        self.assertEqual((measure.median_interval(range(6))["low"], measure.median_interval(range(6))["coverage"]), (0, 0.9688))
        ten = measure.median_interval(range(10))
        self.assertEqual((ten["low"], ten["high"], ten["coverage"]), (1, 8, 0.9785))

    def test_too_few_rounds_decide_nothing(self):
        for values in ([1.0], [1.0] * 5, [9.0] * 5):
            self.assertEqual(measure.decide_at_most(5, measure.median_interval(values)), "undecided")
        self.assertEqual(measure.decide_at_most(5, measure.median_interval([1.0] * 6)), "pass")
        self.assertEqual(measure.decide_at_most(5, measure.median_interval([9.0] * 6)), "fail")
        self.assertEqual(measure.decide_at_most(5, measure.median_interval([4, 4, 4, 6, 6, 6])), "undecided")

    def test_pairs(self):
        def rounds(*ratios):
            return {i: {"ours": 10 * r, "theirs": 10.0, "ours2": 10.1 * r} for i, r in enumerate(ratios)}

        self.assertEqual(paired.report(rounds(0.8, 0.9, 0.85, 0.7, 0.9, 0.95))["verdict"], "pass")
        self.assertEqual(paired.report(rounds(1.2, 1.1, 1.3, 1.2, 1.1, 1.2))["verdict"], "fail")
        self.assertEqual(paired.report(rounds(0.9, 1.1, 0.95, 1.05, 1.0, 1.02))["verdict"], "undecided")
        self.assertEqual(paired.report({1: {"ours": 1.0}})["verdict"], "not_measured")
        with tempfile.TemporaryDirectory() as folder:
            file = Path(folder) / "r.jsonl"
            paired.append(file, 1, "ours", 3.0)
            with self.assertRaises(ValueError):
                paired.append(file, 1, "ours", 2.0)

    def test_camera(self):
        # Worked out by hand: 90 degrees over 1000 pixels, so one block to the side at one block of depth is 500 pixels.
        def pixel(point, **camera_):
            frame = {"pos": [0, 0, 0], "yaw": 0, "pitch": 0, "roll": 0, "fov": 90, **camera_}
            return tuple(round(one, 6) for one in camera.View(frame, 2000, 1000).pixel(point))

        self.assertEqual(pixel((0, 0, 2)), (1000, 500))
        self.assertEqual(pixel((-1, 0, 2)), (1250, 500))  # facing south, west is on the right
        self.assertEqual(pixel((0, 1, 2)), (1000, 250))
        self.assertEqual(pixel((-2, 0, -1), yaw=90), (1250, 500))  # facing west, north is on the right
        self.assertEqual(pixel((0, -2, 1), pitch=90), (1000, 250))  # facing down, the top is south
        self.assertEqual(pixel((0, 1, 2), roll=90), (750, 500))  # leaning right, the world leans left

    def test_clock(self):
        for tick in (0, 1, 77, 8191):
            self.assertEqual(stage.read_cells(stage.clock_cells(tick)), tick)
        wrong = stage.clock_cells(77)
        wrong[4] = not wrong[4]
        self.assertIsNone(stage.read_cells(wrong))
        for name, rgb in made_up.COLORS.items():
            self.assertLess(abs((look.hue_of(*rgb) - stage.HUES[name] + 180) % 360 - 180), 3, name)

    def test_size_of_the_mod(self):
        with tempfile.TemporaryDirectory() as folder:
            jar = Path(folder) / "mod.jar"

            def make(systems, more=()):
                with zipfile.ZipFile(jar, "w") as file:
                    file.writestr("teseract/A.class", b"\xca\xfe\xba\xbe" + bytes(9))
                    for system in systems:
                        file.writestr(f"teseract-core/{system}/teseract{'.exe' if 'win' in system else ''}", (b"MZ" if "win" in system else b"\x7fELF") + bytes(2_000_000))
                    for name in more:
                        file.writestr(name, b"MZ" + bytes(9))
                return size.of_mod(jar)

            self.assertEqual((make(size.SYSTEMS)["mod_verdict"], make(size.SYSTEMS)["programs_verdict"]), ("pass", "pass"))
            self.assertEqual(make(size.SYSTEMS[:3])["mod_verdict"], "not_measured")
            self.assertEqual(make(size.SYSTEMS, ["x/pretend.exe"])["other_programs_inside"], ["x/pretend.exe"])


if __name__ == "__main__":
    unittest.main()
