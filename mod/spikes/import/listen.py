#!/usr/bin/env python3
"""Throw-away: a client that only checks: do the ticks come in order, and is the registry data whole?
  listen.py <version> <port>"""
import collections
import struct
import sys
import time

import look
from wire import Client, Gone

ticks, kinds, wrong, began = [], collections.Counter(), 0, time.monotonic()


def heard(state, number, data, name):
    kinds[f"{state} {name}"] += 1
    if state == "play" and name == "keep_alive":
        ticks.append(struct.unpack(">q", data)[0])
    if name == "registry_data":
        print("  ", look.registry(data, 0))


client = Client(sys.argv[1], int(sys.argv[2]), heard)
try:
    while True:
        client.step()
except (Gone, OSError) as gone:
    print("end:", gone)
print(f"{len(ticks)} ticks, in order without a gap: {ticks == list(range(len(ticks)))}, {time.monotonic() - began:.1f} s")
print(dict(kinds.most_common(45)))
