#!/usr/bin/env python3
"""Throw-away: a .views with the eyes of the recorded player at some ticks, out of the crowd.txt of an earlier run. along.py <crowd.txt> <from> <to> <step>"""
import re, sys
from math import cos, radians, sin
a, b, step = map(int, sys.argv[2:5])
for line in open(sys.argv[1]):
    tick = int(line.split()[0])
    if a <= tick <= b and (tick - a) % step == 0:
        at = {k: float(v) for k, v in re.findall(r"(\w+)=([-\d.E]+)", line[line.index("Self["):])}
        yaw = radians(at["headYaw"])
        print(f"p{tick}", tick, at["x"] - sin(yaw) * 0.35, at["y"] + 1.62, at["z"] + cos(yaw) * 0.35, at["headYaw"], at["pitch"], 70)
