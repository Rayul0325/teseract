#!/usr/bin/env python3
"""Throw-away: two crowd.txt of ImportTest of the same minutes. compare.py <a> <b>"""
import collections
import re
import sys


def read(path):
    out = []
    for line in open(path):
        self_ = re.search(r" self,Self\[x=([-\d.E]+), y=([-\d.E]+), z=([-\d.E]+), yaw=([-\d.E]+)", line)
        crowd = {}
        for one in line.split(" self,")[0].split()[1:]:
            uuid, kind, x, y, z, yaw = one.split(",")
            crowd[uuid] = (kind, float(x), float(y), float(z), float(yaw))
        out.append((crowd, tuple(map(float, self_.groups())) if self_ else None))
    return out


def far(a, b):
    return sum((p - q) ** 2 for p, q in zip(a[1:4], b[1:4])) ** 0.5


a, b = read(sys.argv[1]), read(sys.argv[2])
best = None
for shift in range(-6, 7):
    total = count = 0
    for tick, (crowd, _) in enumerate(b):
        if not 0 <= tick + shift < len(a):
            continue
        for uuid, one in crowd.items():
            if uuid in a[tick + shift][0]:
                total += far(one, a[tick + shift][0][uuid])
                count += 1
    print(f"shift {shift:+d}: mean {total / max(1, count):.4f} blocks over {count}")
    if best is None or total / max(1, count) < best[0]:
        best = total / max(1, count), shift
shift = best[1]
missing, more, worst, spread, turned = collections.Counter(), collections.Counter(), [], collections.Counter(), collections.Counter()
for tick, (crowd, _) in enumerate(b):
    if not 0 <= tick + shift < len(a):
        continue
    other = a[tick + shift][0]
    for uuid, one in crowd.items():
        if uuid not in other:
            missing[one[0]] += 1
            continue
        d = far(one, other[uuid])
        spread["<0.001" if d < 0.001 else "<0.05" if d < 0.05 else "<0.25" if d < 0.25 else "<1" if d < 1 else "more"] += 1
        t = abs((one[4] - other[uuid][4] + 180) % 360 - 180)
        turned["<0.1" if t < 0.1 else "<3" if t < 3 else "<20" if t < 20 else "more"] += 1
        worst.append((d, tick, one[0], uuid[:8]))
    for uuid, one in other.items():
        if uuid not in crowd:
            more[one[0]] += 1
print("best shift", shift, "| places", dict(spread), "| turned", dict(turned))
print("in the second and not in the first (ticks):", dict(missing), "| the other way:", dict(more))
worst.sort(reverse=True)
print("farthest:", worst[:5])
selves = [far((0, *a[t + shift][1][:3]), (0, *b[t][1][:3])) for t in range(len(b)) if 0 <= t + shift < len(a) and a[t + shift][1] and b[t][1]]
print("the recorded player: farthest", max(selves) if selves else None)
