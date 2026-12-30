#!/usr/bin/env python3
"""Looks around in the running game (`player.py play`) before anything is recorded: goes to each place and keeps a small picture.

  look.py <folder> --ffmpeg <file> [--time 12000] [--wait 5] <name>=<x>,<y>,<z>,<yaw>,<pitch> ...
"""
from __future__ import annotations

import argparse
import subprocess
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from accept.game import FOLDER, Hand
from film.player import Orders


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("folder", type=Path)
    parser.add_argument("--ffmpeg", required=True)
    parser.add_argument("--time", type=int)
    parser.add_argument("--wait", type=float, default=5)
    parser.add_argument("places", nargs="+")
    args = parser.parse_args()
    args.folder.mkdir(parents=True, exist_ok=True)
    orders = Orders(Hand(FOLDER))
    if args.time is not None:
        orders.run(f"time set {args.time}")
    for place in args.places:
        name, _, where = place.partition("=")
        orders.run("tp @a " + where.replace(",", " "))
        time.sleep(1)
        orders.land(120, 3)
        time.sleep(args.wait)
        big, small = args.folder / f"{name}.png", args.folder / f"{name}.jpg"
        orders.hand.do("picture", 30, file=str(big.resolve()))
        subprocess.run([args.ffmpeg, "-v", "error", "-y", "-i", str(big), "-vf", "scale=960:-2", "-q:v", "4", str(small)], check=True)
        big.unlink()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
