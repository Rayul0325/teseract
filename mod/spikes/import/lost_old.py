#!/usr/bin/env python3
"""Throw-away: lost.py for the versions that had several packets for a new creature. lost_old.py <file.mcpr> <list.bin>"""
import struct, sys, zipfile
import feed
from wire import unsmall
# Of the packets that bring something with a UUID. From 1.16.5 and 1.20.1 themselves (protocols 754 and 763).
KINDS = {754: {0: "thing", 2: "creature", 3: "painting", 4: "player"}, 763: {1: "thing or creature", 3: "player"}}
import json
file = zipfile.ZipFile(sys.argv[1])
kinds = KINDS[json.loads(file.read("metaData.json"))["protocol"]]
old, new = {}, {}
for kind, what, data in feed.steps(file):
    if kind == "packet" and what == "play" and len(data) > 18:
        number, at = unsmall(data)
        if number in kinds: _, at = unsmall(data, at); old[data[at:at + 16].hex()] = kinds[number]
data, at = open(sys.argv[2], "rb").read(), 0
while at < len(data):
    size = struct.unpack_from(">I", data, at + 1)[0]; one = data[at + 5:at + 5 + size]
    if data[at:at + 1] == b"P" and len(one) >= 45 and unsmall(one)[0] == 1:
        _, a = unsmall(one, unsmall(one)[1]); new[one[a:a + 16].hex()] = unsmall(one, a + 16)[0]
    at += 5 + size
print("in the file", len(old), {k: list(old.values()).count(k) for k in set(old.values())}, "in the translation", len(new), "lost", [old[u] for u in old if u not in new], "made up", [new[u] for u in new if u not in old])
