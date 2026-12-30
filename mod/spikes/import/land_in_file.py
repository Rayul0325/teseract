#!/usr/bin/env python3
"""Throw-away: which pieces of land a file brings, and which of them the game had. land_in_file.py <file> <version> <land-N.txt> <tick>"""
import struct, sys, zipfile
import feed
from wire import ids, unsmall
names = {v: k for k, v in ids(sys.argv[2])["play"]["clientbound"].items()}
tick, have, gone, center = 0, {}, {}, None
for kind, what, data in feed.steps(zipfile.ZipFile(sys.argv[1])):
    if kind == "tick": tick = what
    if kind == "tick" and tick > int(sys.argv[4]): break
    if kind != "packet" or what != "play": continue
    number, at = unsmall(data)
    name = names[number]
    if name == "level_chunk_with_light": have[struct.unpack_from(">ii", data, at)] = tick
    if name == "forget_level_chunk":
        where = struct.unpack_from(">ii", data, at)[::-1]; have.pop(where, None); gone[where] = tick
    if name == "set_chunk_cache_center": x, at = unsmall(data, at); z, at = unsmall(data, at); center = (x, z)
game = {tuple(map(int, line.split()[:2])) for line in open(sys.argv[3])}
print("center", center, "file has", len(have), "game has", len(game), "missing in the game", sorted(set(have) - game)[:30], "more in the game", len(game - set(have)))
