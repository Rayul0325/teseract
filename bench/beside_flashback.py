#!/usr/bin/env python3
"""Plays the rounds beside Flashback by itself, in games with both mods (docs/verification/flashback.md). It presses the
buttons that Flashback shows on its screens, as a person would, and measures only the sizes and times of files from outside.

  beside_flashback.py size --mod <mod .jar> --flashback <its .jar> --world <an ordinary world> --results size.jsonl [--rounds 8] [--seconds 180]
  beside_flashback.py time --mod <mod .jar> --flashback <its .jar> --world <the stage> --results time.jsonl [--rounds 8]

Only on a Mac with a screen of two pixels to one: the places of Flashback's buttons are those of its version 0.50.0 in a
window of 1280x720. In `time` every video is made in a game of its own, from the same recorded time and the same place of the
camera, with the settings that Flashback offers by itself. Pictures of its windows are kept beside the results, so that somebody can see that the settings were the same.
Then: against_flashback.py report size|time --results <file>
"""
from __future__ import annotations

import argparse
import subprocess
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from accept import game as games
from accept.game import Game, Hand, HandError
from against_flashback import growth, settle, sizes, video_time
from lib import measure, paired, process
from lib.core import Core

THEIRS, OURS = games.FOLDER / "flashback/replays", games.DATA / "recordings"
# In Flashback's editor, in pixels of the picture.
FILE, EXPORT, LEAVE = (46, 23), (102, 77), (91, 245)
# The boxes for sound and stereo, and the button that starts. They lie elsewhere if the sound was already on when the window opened.
SOUND_WAS_OFF, SOUND_WAS_ON = ((974, 1018), (974, 1070), (1118, 1244)), ((974, 946), (974, 997), (1103, 1171))
FIRST_REPLAY = (577, 622)
ADD, ADD_CAMERA, EMPTY, KEYFRAME, OF_KEYFRAME, APPLY = (104, 1092), (170, 1040), (1600, 1300), (446, 1092), (490, 1092), (688, 1344)
# Its fields for x, y, z, yaw and pitch, and what goes into them. It counts from the feet, Teseract from the eyes.
PLACE = {(584, 1032): "-9", (756, 1032): "101.38", (928, 1032): "-12", (700, 1084): "-20", (700, 1136): "-3"}
OUR_PLACE = {"pos": [-9, 103, -12], "yaw": -20, "pitch": -3}
COMMAND = 0x400
QUIET = 8
# How long a round waits for a quiet computer before the whole measurement gives up.
PATIENCE = 900


def core() -> Core:
    return Core(games.DATA / "bin" / ("teseract.exe" if process.WINDOWS else "teseract"), games.DATA)


def wait_until_quiet(below: float) -> float | None:
    """The load of the last minute, once it is below this. The game before has left some, and others may be at work."""
    until = time.monotonic() + PATIENCE
    while (load := measure.load()) is not None and load >= below:
        if time.monotonic() > until:
            raise SystemExit(f"the computer does not become quiet: load {load}")
        time.sleep(5)
    return load


def at(hand: Hand, place: tuple[int, int], then: float = 1) -> None:
    hand.do("click", at=list(place), button=1)
    time.sleep(then)


def begin(hand: Hand, kind: str) -> str | None:
    if kind == "ours":
        return core()("recording_start", name="beside")["recording_id"]
    hand.do("key", name="key.keyboard.escape")
    # Both mods have a button of this name. Flashback's is the small square one.
    hand.click("icon Start Recording")
    time.sleep(1)
    return None


def end(hand: Hand, kind: str) -> None:
    if kind == "ours":
        core()("recording_stop")
        return
    hand.do("key", name="key.keyboard.escape")
    hand.click("icon Finish Recording")
    hand.click("button Save Replay", 120)
    time.sleep(1)


def record_both(hand: Hand, order: tuple[str, str], during) -> str:
    """What begins first ends first, so both are equally long. Gives our recording."""
    ours = [begin(hand, kind) for kind in order]
    during()
    for kind in order:
        end(hand, kind)
    return next(one for one in ours if one)


def size_rounds(hand: Hand, args) -> None:
    for number in range(args.begin, args.begin + args.rounds):
        load, began = measure.load(), time.time()
        before = {"ours": sizes(OURS), "theirs": sizes(THEIRS)}
        order = ("ours", "theirs") if number % 2 else ("theirs", "ours")
        ours = record_both(hand, order, lambda: print(number, hand.do("walk", args.seconds + 60, seconds=args.seconds)["why"], flush=True))
        grown = {kind: growth(before[kind], settle(folder, QUIET, 600)[0]) for kind, folder in (("ours", OURS), ("theirs", THEIRS))}
        for kind, value in grown.items():
            paired.append(args.results, number, kind, value, seconds=args.seconds, first=order[0], load=load, began=round(began), ended=round(time.time()), **({"recordings": [ours]} if kind == "ours" else {}))
        print(f"{number}/{args.begin + args.rounds - 1}: {grown}", flush=True)


def is_ticked(ffmpeg: Path, picture: Path, place: tuple[int, int]) -> bool:
    """The mark in a box is blue, and the box itself is grey."""
    look = ["-vf", f"crop=24:24:{place[0] - 12}:{place[1] - 12},scale=1:1:flags=area", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"]
    red, _, blue = subprocess.run([str(ffmpeg), "-v", "error", "-i", str(picture), *look], capture_output=True, check=True).stdout[:3]
    return blue > red + 40


def open_theirs(hand: Hand) -> None:
    hand.click("icon Open Replays")
    time.sleep(2)
    at(hand, FIRST_REPLAY, 10)


def place_theirs(hand: Hand, args) -> None:
    """One keyframe holds the camera for the whole video. Flashback keeps it with its recording."""
    open_theirs(hand)
    for place in (ADD, ADD_CAMERA, EMPTY, KEYFRAME):
        at(hand, place)
    hand.do("click", at=list(OF_KEYFRAME), button=3)
    time.sleep(1)
    for place, value in PLACE.items():
        at(hand, place, 0.2)
        hand.do("key", name="key.keyboard.a", system=COMMAND)
        time.sleep(0.2)
        hand.do("type", text=value)
        time.sleep(0.2)
    hand.do("picture", file=str(args.pictures / "flashback-camera.png"), shown=True)
    at(hand, APPLY)
    at(hand, EMPTY, 3)
    # It keeps the camera when somebody leaves the replay.
    at(hand, FILE)
    at(hand, LEAVE, 5)


def export_theirs(hand: Hand, args, number: int) -> tuple[float, int]:
    open_theirs(hand)
    at(hand, FILE)
    at(hand, EXPORT, 2)
    picture = args.pictures / f"flashback-{number}-settings.png"
    hand.do("picture", file=str(picture), shown=True)
    places = SOUND_WAS_ON if is_ticked(args.ffmpeg, picture, SOUND_WAS_ON[0]) else SOUND_WAS_OFF
    for box in places[:2]:
        if not is_ticked(args.ffmpeg, picture, box):
            at(hand, box)
            # The box for stereo is there only once the sound is on. Before that a blue button is in its place, which looks like a tick.
            hand.do("picture", file=str(picture), shown=True)
    if not all(is_ticked(args.ffmpeg, picture, box) for box in places[:2]):
        raise HandError(f"the sound is not on, see {picture}")
    at(hand, places[2], 2)
    before = sizes(games.FOLDER, "*.mp4")
    pressed = hand.do("save", file=str(games.FOLDER / "video.mp4"))["acted"] / 1000
    took = video_time(games.FOLDER, QUIET, args.limit, [pressed], "*.mp4", before)
    hand.do("picture", file=str(args.pictures / f"flashback-{number}-done.png"), shown=True)
    return took


def export_ours(hand: Hand, args, number: str, recording: str, scene: str) -> tuple[float, int]:
    hand.click("button Recordings")
    hand.click(recording)
    hand.click(scene)
    hand.click("video", 120)
    hand.wait_for("start")
    time.sleep(2)
    hand.do("picture", file=str(args.pictures / f"teseract-{number}-settings.png"), shown=True)
    before = sizes(games.DATA / "exports")
    # The hand needs half a second to find the button and to get there. The time begins when it lets go of it, as for Flashback.
    pressed = hand.click("start")["acted"] / 1000
    took = video_time(games.DATA / "exports", QUIET, args.limit, [pressed], "*", before)
    hand.do("picture", file=str(args.pictures / f"teseract-{number}-done.png"), shown=True)
    return took


def to_title(hand: Hand) -> None:
    hand.do("key", name="key.keyboard.escape")
    hand.click("button Save and Quit to Title")
    hand.wait_for("icon Open Replays", 60)
    time.sleep(2)


def prepare(hand: Hand, args) -> tuple[str, str]:
    """Records with both, and puts both cameras at the same place."""
    # Both begin and end in the same pause, so they have the same ticks. Flashback makes a video of all that it has recorded.
    tool = core()
    hand.do("key", name="key.keyboard.escape")
    recording = tool("recording_start", name="beside")["recording_id"]
    hand.click("icon Start Recording")
    time.sleep(args.length)
    hand.do("key", name="key.keyboard.escape")
    hand.wait_for("icon Finish Recording")
    tool("recording_stop")
    hand.click("icon Finish Recording")
    hand.click("button Save Replay", 120)
    while (info := tool("recording_info", recording_id=recording))["state"] != "finished":
        time.sleep(0.5)
    length = info["duration_ticks"] / 20
    scene = tool("scene_create", recording_id=recording, name="beside")["id"]
    tool("turn_take", scene_id=scene)
    track = tool("track_add", scene_id=scene, kind="camera")["track_id"]
    tool("keyframe_set", scene_id=scene, track_id=track, t=0, value=OUR_PLACE)
    tool("scene_set_range", scene_id=scene, in_point=0, out_point=length)
    tool("scene_set_export_settings", scene_id=scene, settings={"width": 1920, "height": 1080, "fps": 60, "format": "mp4_h264", "bitrate_mbps": 20, "audio": True})
    tool("turn_release", scene_id=scene)
    to_title(hand)
    place_theirs(hand, args)
    print(f"both recorded, {length} s or {info['duration_ticks']} ticks. Flashback says its ticks at the end of the line of time in flashback-1-done.png", flush=True)
    return recording, scene


def time_rounds(args) -> None:
    def play(world: Path | None = None) -> Game:
        return Game(args.mod, world, shader_mods=[args.flashback], ffmpeg=args.ffmpeg)

    with play(args.world) as game:
        recording, scene = prepare(game.hand, args)
    for number in range(args.begin, args.begin + args.rounds):
        kinds = ["ours", "theirs"] if number % 2 else ["theirs", "ours"]
        if number % 3 == 2:
            kinds.append("ours2")
        for kind in kinds:
            load, began = wait_until_quiet(args.below), time.time()
            with play() as game:
                to_title(game.hand)
                seconds, size = export_theirs(game.hand, args, number) if kind == "theirs" else export_ours(game.hand, args, f"{number}-{kind}", recording, scene)
            paired.append(args.results, number, kind, round(seconds, 2), video_bytes=size, load=load, began=round(began), ended=round(time.time()))
            print(f"{number}/{args.begin + args.rounds - 1} {kind}: {seconds:.1f} s, {size / 1e6:.1f} MB, load {load}", flush=True)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("what", choices=("size", "time"))
    for name in ("--mod", "--flashback", "--results"):
        parser.add_argument(name, type=Path, required=True)
    parser.add_argument("--world", type=Path)
    parser.add_argument("--ffmpeg", type=Path)
    parser.add_argument("--rounds", type=int, default=8)
    parser.add_argument("--begin", type=int, default=1, help="the number of the first round, for more rounds in place of those under load")
    parser.add_argument("--seconds", type=float, default=180, help="of walking in each round of `size`")
    parser.add_argument("--length", type=int, default=30, help="seconds of the video of `time`")
    parser.add_argument("--limit", type=float, default=900)
    parser.add_argument("--below", type=float, default=4, help="begin, and make each video of `time`, only when the load is below this")
    args = parser.parse_args()
    if args.results.exists() and args.begin == 1:
        raise SystemExit(f"{args.results} is there already")
    args.results = args.results.resolve()
    args.pictures = args.results.parent / (args.results.stem + "-pictures")
    args.pictures.mkdir(parents=True, exist_ok=True)
    wait_until_quiet(args.below)
    if args.what == "time":
        if not (args.ffmpeg and args.world):
            raise SystemExit("`time` needs --ffmpeg and --world")
        time_rounds(args)
        return 0
    with Game(args.mod, args.world, shader_mods=[args.flashback], ffmpeg=args.ffmpeg) as game:
        size_rounds(game.hand, args)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
