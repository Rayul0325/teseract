#!/usr/bin/env python3
"""Is the shader pack really in the video? (spec 19, steps 4 and 5)

  check_shaders.py --with a.mp4 --without b.mp4 --again c.mp4

Three videos of the same scene with the same settings: with the pack, without it, and without it once more. How much the
last two differ is chance (the encoder, animals of the game are the same). The pack counts as there if in every one of
five moments at least 30 % of the pixels differ, and at least five times as many as by chance. Pictures work as well.
"""
from __future__ import annotations

import argparse
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from lib import measure, media

MOMENTS = (0.05, 0.25, 0.5, 0.75, 0.95)


def moments(file: Path) -> tuple[tuple, list[bytes]]:
    video = media.facts(file)["video"]
    wanted = sorted({int(part * video["frames"]) for part in MOMENTS})
    size = (video["width"], video["height"], video["frames"])
    return size, [frame for i, frame in enumerate(media.frames(file, *size[:2])) if i in wanted]


def difference(a: bytes, b: bytes) -> float:
    """The part of the pixels in which a color is more than 16 of 255 off. Looks at every seventh pixel."""
    spots = range(0, len(a) - 2, 21)
    return sum(1 for at in spots if abs(a[at] - b[at]) > 16 or abs(a[at + 1] - b[at + 1]) > 16 or abs(a[at + 2] - b[at + 2]) > 16) / len(spots)


def check(with_: Path, without: Path, again: Path) -> dict:
    (size, a), (size_b, b), (size_c, c) = moments(with_), moments(without), moments(again)
    if not size == size_b == size_c:
        return {"verdict": measure.NOT_MEASURED, "why": f"not the same kind of video: {size}, {size_b}, {size_c}"}
    packs, chance = [round(difference(x, y), 4) for x, y in zip(a, b)], [round(difference(x, y), 4) for x, y in zip(b, c)]
    fine = all(one >= 0.3 and one >= 5 * other for one, other in zip(packs, chance))
    return {"pixels_that_differ": packs, "by_chance": chance, "verdict": measure.PASS if fine else measure.FAIL}


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--with", dest="with_", type=Path, required=True)
    parser.add_argument("--without", type=Path, required=True)
    parser.add_argument("--again", type=Path, required=True)
    args = parser.parse_args()
    result = check(args.with_, args.without, args.again)
    least = f" (가장 적게 다른 순간 {min(result['pixels_that_differ']) * 100:.0f}%)" if "pixels_that_differ" in result else ""
    return measure.emit({"what": "shaders", **result}, f"셰이더가 영상에 있나: {measure.PLAIN_WORD[result['verdict']]}{least}")


if __name__ == "__main__":
    raise SystemExit(main())
