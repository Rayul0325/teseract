#!/usr/bin/env python3
"""Throw-away: the land of a stand-in again and again, for the speed of the translator with much land. heavy.py <in.mcpr> <out.mcpr> <seconds> <pieces of land a second>"""
import json
import struct
import sys
import zipfile

import feed
import look
from wire import ids, unsmall

file = zipfile.ZipFile(sys.argv[1])
about = json.loads(file.read("metaData.json"))
number = ids(feed.NAMES[about["protocol"]])["play"]["clientbound"]["level_chunk_with_light"]
every = list(look.replaymod(file))
land = [data for _, data in every if unsmall(data)[0] == number and len(data) > 5000]
last, seconds, rate = every[-1][0], int(sys.argv[3]), int(sys.argv[4])
with zipfile.ZipFile(sys.argv[2], "w", zipfile.ZIP_DEFLATED, compresslevel=1) as out:
    out.writestr("metaData.json", json.dumps(about))
    with out.open("recording.tmcpr", "w", force_zip64=True) as to:
        for at, data in every:
            to.write(struct.pack(">II", at, len(data)) + data)
        for i in range(seconds * rate):
            data = land[i % len(land)]
            to.write(struct.pack(">II", last + i * 1000 // rate, len(data)) + data)
print(len(land), "pieces,", seconds * rate, "sent again,", sum(map(len, land)) / len(land), "bytes each")
