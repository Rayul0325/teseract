#!/usr/bin/env python3
"""Throw-away: keeps what a server of a version tells a client, laid out like recording.tmcpr. Not a recording of Replay Mod: a stand-in until there is one.
  capture.py <version> <port> <seconds> <out.mcpr>"""
import json
import struct
import sys
import time
import zipfile

from wire import PROTOCOL, Client, Gone, small

version, port, seconds, out = sys.argv[1], int(sys.argv[2]), float(sys.argv[3]), sys.argv[4]
kept, began = [], time.monotonic()


def heard(state, number, data, name):
    kept.append((int((time.monotonic() - began) * 1000), small(number) + data))
    if name in ("game_profile", "login_finished"):
        print(name, data.hex())


client = Client(version, port, heard)
try:
    while time.monotonic() < began + seconds:
        client.step()
except Gone as gone:
    print("gone", gone)
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as file:
    file.writestr("metaData.json", json.dumps({"singleplayer": False, "duration": kept[-1][0], "mcversion": version, "fileFormat": "MCPR", "fileFormatVersion": 14, "protocol": PROTOCOL[version], "generator": "stand-in", "selfId": -1, "players": []}))
    file.writestr("recording.tmcpr", b"".join(struct.pack(">II", at, len(data)) + data for at, data in kept))
print(len(kept), "packets")
