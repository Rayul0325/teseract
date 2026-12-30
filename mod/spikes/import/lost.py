#!/usr/bin/env python3
"""Throw-away: which things were in a file and are not in its translation. lost.py <file.mcpr> <list.bin>"""
import struct
import sys
import zipfile

import feed
import look
from wire import unsmall


def adds(packets, old=False):
    out = {}
    for data in packets:
        number, at = unsmall(data)
        if number != 1 or len(data) < 45:
            continue
        _, at = unsmall(data, at)
        who = data[at:at + 16].hex()
        kind, at = unsmall(data, at + 16)
        out[who] = (kind, struct.unpack_from(">ddd", data, at))
    return out


def listed(path):
    data, at = open(path, "rb").read(), 0
    while at < len(data):
        size = struct.unpack_from(">I", data, at + 1)[0]
        if data[at:at + 1] == b"P":
            yield data[at + 5:at + 5 + size]
        at += 5 + size


# Only of the game: the same number means something else before it.
before = adds(data for kind, what, data in feed.steps(zipfile.ZipFile(sys.argv[1])) if kind == "packet" and what == "play")
after = adds(listed(sys.argv[2]))
near = {k: v for k, v in before.items() if all(abs(v[1][i]) < 15 for i in (0, 2))}
print(sys.argv[1], "added in the file:", len(before), "in the translation:", len(after), "lost:", len(set(before) - set(after)), "made up:", len(set(after) - set(before)), "| near the scene in the file:", len(near))
