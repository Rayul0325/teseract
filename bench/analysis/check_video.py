#!/usr/bin/env python3
"""Does a finished video of the stage show what the camera data says? (spec 19, step 5)

  check_video.py <video> <camera data .json> [--sound] [--limit 2.0]

- size, fps and number of frames are those of the camera data, and every frame can be read
- the camera: the colored squares are where the camera data puts them, and the video is not a frame early or late
- the time: the clock on the wall goes with `world_tick`, in every frame
- with --sound: a bell rings in the sound whenever the clock on the wall says so

The first frame of a video is frame 0. Takes about a second for 30 frames of 1920x1080.
"""
from __future__ import annotations

import argparse
import math
import statistics
import sys
from collections import Counter
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from lib import camera, look, measure, media, stage

# Squares are looked for in every fifth frame, the clock is read in all of them.
EVERY = 5


def distance(a, b) -> float:
    return math.hypot(a[0] - b[0], a[1] - b[1])


def compare_places(found: list[tuple[int, look.Spot]], views: list[camera.View], limit: float) -> dict:
    """How far the squares are from where they should be, in pixels."""
    seen = [(i, spot) for i, spot in found if spot.middle]
    result: dict = {"looked_for": len(found), "found": len(seen), "limit_px": limit}
    if len(found) < 30:
        return {**result, "verdict": measure.UNDECIDED, "why": "too few squares are in the picture"}
    if len(seen) < 0.8 * len(found):
        return {**result, "verdict": measure.FAIL, "why": "too many squares are not where they should be"}
    off = sorted(distance(spot.wanted, spot.middle) for _, spot in seen)
    result.update(middle_px=round(statistics.median(off), 3), most_of_95_percent_px=round(off[int(len(off) * 0.95)], 3), worst_px=round(off[-1], 3))
    if result["most_of_95_percent_px"] > limit:
        return {**result, "verdict": measure.FAIL, "why": "the squares are elsewhere"}
    # Is the video early or late? Each square moves by `step` from frame to frame. The one lateness that explains all
    # offsets best, in frames, by least squares. The squares of one frame are off together, so a frame counts once.
    sums: dict[int, list[float]] = {}
    for i, spot in seen:
        if 0 < i < len(views) - 1:
            before, after = (views[j].shape(spot.square.corners) for j in (i - 1, i + 1))
            if before and after:
                (ax, ay), (bx, by) = camera.area_and_middle(before)[1], camera.area_and_middle(after)[1]
                x, y = (bx - ax) / 2, (by - ay) / 2
                part = sums.setdefault(i, [0.0, 0.0])
                part[0] += (spot.wanted[0] - spot.middle[0]) * x + (spot.wanted[1] - spot.middle[1]) * y
                part[1] += x * x + y * y
    moved = sum(part[1] for part in sums.values())
    if len(sums) < 10 or moved == 0:
        return {**result, "verdict": measure.UNDECIDED, "why": "the camera does not move"}
    late = sum(part[0] for part in sums.values()) / moved
    unsure = 2 * math.sqrt(sum((part[0] - late * part[1]) ** 2 for part in sums.values())) / moved
    result["late_by_frames"], result["give_or_take"] = round(late, 3), round(unsure, 3)
    if unsure > 0.25:
        return {**result, "verdict": measure.UNDECIDED, "why": "the camera moves too little to tell one frame from the next"}
    if abs(late) > 0.5:
        return {**result, "verdict": measure.FAIL, "why": "the camera of another frame fits better"}
    return {**result, "verdict": measure.PASS}


def tick_of(frame: dict) -> int:
    """The tick whose blocks are seen. Between two ticks the game shows creatures on their way, but blocks as they are after the
    second one."""
    return math.ceil(frame["world_tick"] - 1e-6)


MANY = "many ticks are one off, in the recording or in the video"


def moments(time: dict) -> dict[int, int]:
    ticks = time.get("ticks")
    return {ticks["first"] + i: ticks["usual"] + "abc".index(one) - 1 for i, one in enumerate(ticks["off"]) if one != "-"} if ticks else {}


def beside_another(result: dict, other: dict) -> dict:
    """Another video of the same recording, drawn by itself, decides about uneven ticks. If both have them at the same ticks, they
    come from the recording. If not, the drawing makes them. This does not say whether the recording has them as the player saw them."""
    if result.get("time", {}).get("why") != MANY:
        return result
    ours, theirs = moments(result["time"]), moments(other.get("time", {}))
    both = ours.keys() & theirs.keys()
    if len(both) < 20:
        return result
    differ = sum(ours[one] != theirs[one] for one in both)
    time = {**{name: value for name, value in result["time"].items() if name != "why"}, "ticks_beside_another_video": len(both), "that_differ": differ, "verdict": measure.FAIL if differ else measure.PASS}
    if differ:
        time["why"] = "two videos of the same recording show other moments"
    result = {**result, "time": time}
    return {**result, "verdict": measure.worst([part["verdict"] for part in result.values() if isinstance(part, dict)])}


def compare_time(read: list[tuple[int, bool, int | None]], frames: list[dict]) -> dict:
    """The clock of the stage counts from another start than the recording, but the difference has to stay the same.

    The clock belongs to the world, and the recording has what the game got from it. In a game that is busy, a tick of the world now
    and then comes too late for its picture, and then two at once. The video has to show that as it was: so a whole tick may be one
    off, but never single frames of it. If that happens often, one video alone cannot say whose fault it is: see `beside_another`."""
    visible = [(i, tick) for i, seen, tick in read if seen]
    ticks = [(i, tick) for i, tick in visible if tick is not None]
    result: dict = {"frames_with_a_clock": len(visible), "read": len(ticks)}
    if len(visible) < 30:
        return {**result, "verdict": measure.UNDECIDED, "why": "the clock is hardly in the picture"}
    if len(ticks) < 0.9 * len(visible):
        return {**result, "verdict": measure.FAIL, "why": "the clock cannot be read"}
    start = Counter((tick - tick_of(frames[i])) % stage.CLOCK_TICKS for i, tick in ticks).most_common(1)[0][0]
    seen: dict[int, set[int]] = {}
    for i, tick in ticks:
        seen.setdefault(tick_of(frames[i]), set()).add((tick - tick_of(frames[i]) - start + 1) % stage.CLOCK_TICKS - 1)
    mixed, uneven, wrong = ([number for number, off in sorted(seen.items()) if fits(off)] for fits in (lambda off: len(off) > 1, lambda off: len(off) == 1 and off <= {-1, 1}, lambda off: not off <= {-1, 0, 1}))
    passed = frames[ticks[-1][0]]["world_tick"] - frames[ticks[0][0]]["world_tick"]
    result.update(ticks_passed=round(passed, 2), ticks_with_frames_of_two_moments=mixed[:5], ticks_at_another_moment=wrong[:5], ticks_uneven_in_the_recording=len(uneven))
    # How far the clock is from the tick, for every tick of the video: a letter for each, `a` for one less than usual, `-` if one cannot see it.
    first, last = min(seen), max(seen)
    result["ticks"] = {"first": first, "usual": start, "off": "".join("abc"[min(seen[one]) + 1] if one in seen and len(seen[one]) == 1 and seen[one] <= {-1, 0, 1} else "-" for one in range(first, last + 1))}
    if mixed or wrong:
        return {**result, "verdict": measure.FAIL, "why": "some frames show another moment"}
    if len(uneven) > 0.1 * len(seen):
        return {**result, "verdict": measure.UNDECIDED, "why": MANY}
    return {**result, "verdict": measure.PASS if passed >= 20 else measure.UNDECIDED}


def bells(read: list[tuple[int, bool, int | None]], fps: float) -> list[float]:
    """The times at which the clock comes to a bell while one can see it."""
    known = {i: tick for i, _, tick in read if tick is not None}
    return [i / fps for i, tick in known.items() if i - 1 in known and known[i - 1] != tick and tick % stage.BEAT == 0]


def onsets(samples, rate: int) -> list[float]:
    """When something begins to sound, to 2 ms."""
    size = rate // 500
    loud = [max(abs(min(part)), max(part)) for part in (samples[at : at + size] for at in range(0, len(samples) - size + 1, size))]
    if not loud or max(loud) < 100:
        return []
    enough = max(max(loud) * 0.15, statistics.median(loud) * 4)
    begins = []
    for i, now in enumerate(loud):
        before = loud[max(0, i - 25) : i]
        if now >= enough and (not before or max(before) < now / 2) and (not begins or i * size / rate - begins[-1] > 0.1):
            begins.append(i * size / rate)
    return begins


def compare_sound(wanted: list[float], heard: list[float], seconds: float, fps: float) -> dict:
    """Every bell that can be seen can be heard, at the same moment."""
    wanted = [t for t in wanted if 0.1 < t < seconds - 0.1]
    result: dict = {"bells_seen": len(wanted), "sounds_heard": len(heard)}
    if len(wanted) < 3:
        return {**result, "verdict": measure.UNDECIDED, "why": "fewer than three bells are in the video"}
    late = [min((h - t for h in heard), key=abs, default=math.inf) for t in wanted]
    there = [one for one in late if abs(one) <= 0.2]
    limit = 0.05 + 1 / fps
    result.update(bells_heard=len(there), limit_ms=round(limit * 1000, 1))
    if there:
        result.update(middle_late_ms=round(statistics.median(there) * 1000, 1), worst_ms=round(max(there, key=abs) * 1000, 1))
    fine = len(there) == len(wanted) and all(abs(one) <= limit for one in there)
    return {**result, "verdict": measure.PASS if fine else measure.FAIL}


def check(video: Path, data: dict, sound: bool, limit: float) -> dict:
    facts = media.facts(video)
    picture = facts["video"]
    wanted = {"width": data["width"], "height": data["height"], "fps": data["fps"], "frames": data["frame_count"]}
    file_fits = picture is not None and all(abs(picture[name] - value) < 0.01 for name, value in wanted.items())
    result: dict = {"file": {**facts, "wanted": wanted, "verdict": measure.PASS if file_fits else measure.FAIL}}
    if not file_fits:
        return {**result, "verdict": measure.FAIL}
    views = [camera.View(frame, data["width"], data["height"]) for frame in data["frames"]]
    found, read = [], []
    for i, frame in enumerate(media.frames(video, data["width"], data["height"])):
        if i % EVERY == 0:
            found += [(i, spot) for spot in look.squares(frame, views[i])]
        read.append((i, *look.clock(frame, views[i])))
    result["camera"] = compare_places(found, views, limit)
    result["time"] = compare_time(read, data["frames"])
    if sound:
        rate = 48_000
        heard = onsets(media.sound(video, rate, above=1500), rate) if facts["audio"] else []
        result["sound"] = compare_sound(bells(read, data["fps"]), heard, facts["seconds"], data["fps"])
    return {**result, "verdict": measure.worst([part["verdict"] for part in result.values()])}


def plain(result: dict) -> str:
    says = {measure.PASS: "맞음", measure.FAIL: "틀림", measure.UNDECIDED: "모름"}
    words = {"file": "파일", "camera": "카메라", "time": "시각", "sound": "소리"}
    parts = [f"{words[name]} {says[part['verdict']]}" + (f"({part['middle_px']}픽셀 차이)" if "middle_px" in part else "") for name, part in result.items() if name in words]
    return ", ".join(parts)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("video", type=Path)
    parser.add_argument("camera", type=Path)
    parser.add_argument("--sound", action="store_true")
    parser.add_argument("--limit", type=float, default=2.0, help="pixels that 95 of 100 squares may be off")
    args = parser.parse_args()
    result = check(args.video, camera.read(args.camera), args.sound, args.limit)
    return measure.emit({"what": "video", "video": str(args.video), **result}, "영상 확인: " + plain(result))


if __name__ == "__main__":
    raise SystemExit(main())
