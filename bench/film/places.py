#!/usr/bin/env python3
"""Looks for a place for the film in many seeds, without making their land: asks a running game (`player.py play --plain`) for the biomes and the height
of the ground, and gives points for what the film needs close together: a high mountain, a lake or a river with much shore, a cherry grove, an
autumn forest (dappled forest) and a meadow.

  places.py search <first seed> <how many> [--half 1500]     the best places, best first, one line of JSON each
  places.py map <seed> <x> <z> <file.png> [--half 400] [--step 4]     a map with shaded slopes; a line of squares every 100 blocks
"""
from __future__ import annotations

import argparse
import json
import struct
import sys
import zlib
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from accept.game import FOLDER, Hand

SEA, STEP, REACH = 63, 32, 256
PEAKS = {"jagged_peaks", "frozen_peaks", "stony_peaks", "snowy_slopes", "grove"}


def rate(cells: list[tuple[str, int]]) -> tuple[float, dict]:
    """How good a square of land is. Every part has a limit, so that a place needs several of them and not much of one."""
    n = len(cells)
    share = lambda fine: sum(1 for cell in cells if fine(cell)) / n
    kinds = {
        "water": share(lambda c: c[1] < SEA and c[0] != "swamp"),
        "cherry": share(lambda c: c[0] == "cherry_grove" and c[1] >= SEA),
        "autumn": share(lambda c: c[0] == "dappled_forest" and c[1] >= SEA),
        "peaks": share(lambda c: c[0] in PEAKS),
        "meadow": share(lambda c: c[0] in ("meadow", "plains", "flower_forest", "sunflower_plains")),
        "shore": share(lambda c: SEA <= c[1] < SEA + 8),
    }
    top = max(height for _, height in cells)
    limits = {"water": 0.2, "cherry": 0.08, "autumn": 0.1, "peaks": 0.12, "meadow": 0.1, "shore": 0.15}
    points = sum(min(1, kinds[one] / limit) for one, limit in limits.items()) + min(1.5, max(0, (top - 110) / 70))
    # More water than land is a coast, and there the edge of the seen land shows.
    return points - max(0, kinds["water"] - 0.45) * 4, {**{one: round(value, 2) for one, value in kinds.items()}, "top": top}


def search(hand: Hand, seed: int, x: int, z: int, half: int) -> list[dict]:
    said = hand.do("survey", 300, seed=seed, x=x, z=z, half=half, step=STEP, heights=True)
    side = said["side"]
    cell = lambda column, row: (said["biomes"][row * side + column], said["ground"][row * side + column])
    reach, found = REACH // STEP, []
    for row in range(reach, side - reach, 2):
        for column in range(reach, side - reach, 2):
            points, about = rate([cell(c, r) for r in range(row - reach, row + reach + 1) for c in range(column - reach, column + reach + 1)])
            found.append({"points": round(points, 2), "seed": seed, "x": x - half + column * STEP, "z": z - half + row * STEP, **about})
    return sorted(found, key=lambda one: -one["points"])[:1]


COLORS = {"cherry_grove": (240, 150, 190), "dappled_forest": (215, 130, 40), "jagged_peaks": (245, 245, 255), "frozen_peaks": (225, 240, 255), "stony_peaks": (170, 170, 170), "snowy_slopes": (235, 235, 245), "grove": (190, 215, 215), "meadow": (150, 205, 110),
          "plains": (165, 200, 95), "sunflower_plains": (200, 205, 80), "flower_forest": (130, 190, 110), "forest": (70, 135, 60), "birch_forest": (120, 160, 90), "dark_forest": (45, 85, 40), "taiga": (70, 110, 85), "old_growth_pine_taiga": (75, 95, 65), "old_growth_spruce_taiga": (65, 95, 75), "beach": (235, 220, 160), "stony_shore": (150, 150, 150)}


def draw(hand: Hand, seed: int, x: int, z: int, half: int, step: int, file: Path, big: int = 4) -> None:
    said = hand.do("survey", 300, seed=seed, x=x, z=z, half=half, step=step, heights=True)
    side, biomes, ground = said["side"], said["biomes"], said["ground"]
    rows = []
    for row in range(side):
        line = bytearray()
        for column in range(side):
            here, height = row * side + column, ground[row * side + column]
            west, north = ground[here - (column > 0)], ground[here - side * (row > 0)]
            color = (50, 90 + max(0, 40 + height - SEA), 190) if height < SEA else COLORS.get(biomes[here], (120, 140, 90))
            light = 1 if height < SEA else max(0.45, min(1.3, 1 + ((height - west) + (height - north)) * 0.05 / step * 2)) * (0.75 + min(0.35, (height - SEA) / 350))
            wx, wz = x - half + column * step, z - half + row * step
            if (wx % 100 < step and wz % 20 < step) or (wz % 100 < step and wx % 20 < step):
                color, light = (0, 0, 0), 1
            line += bytes(min(255, int(one * light)) for one in color) * big
        rows += [b"\0" + bytes(line)] * big
    chunk = lambda kind, data: struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    file.write_bytes(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", side * big, side * big, 8, 2, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(b"".join(rows), 9)) + chunk(b"IEND", b""))


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    subs = parser.add_subparsers(dest="what", required=True)
    seeds, map_ = subs.add_parser("search"), subs.add_parser("map")
    seeds.add_argument("first", type=int)
    seeds.add_argument("many", type=int)
    seeds.add_argument("--half", type=int, default=1504)
    for one in ("seed", "x", "z"):
        map_.add_argument(one, type=int)
    map_.add_argument("file", type=Path)
    map_.add_argument("--half", type=int, default=400)
    map_.add_argument("--step", type=int, default=4)
    args = parser.parse_args()
    hand, best = Hand(FOLDER), []
    if args.what == "map":
        draw(hand, args.seed, args.x, args.z, args.half, args.step, args.file)
        return 0
    for seed in range(args.first, args.first + args.many):
        best += search(hand, seed, 0, 0, args.half)
    for one in sorted(best, key=lambda one: -one["points"])[:25]:
        print(json.dumps(one))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
