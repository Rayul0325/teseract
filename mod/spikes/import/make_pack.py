#!/usr/bin/env python3
"""Throw-away: a resource pack of our own, stone in violet, for the test of server packs. make_pack.py <out.zip>"""
import json, struct, sys, zipfile, zlib


def png(size, color):
    rows = b"".join(b"\0" + b"".join(bytes(color if (x // 4 + y // 4) % 2 else [c // 2 for c in color]) for x in range(size)) for y in range(size))
    part = lambda kind, data: struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    return b"\x89PNG\r\n\x1a\n" + part(b"IHDR", struct.pack(">IIBBBBB", size, size, 8, 2, 0, 0, 0)) + part(b"IDAT", zlib.compress(rows)) + part(b"IEND", b"")


with zipfile.ZipFile(sys.argv[1], "w") as out:
    for name, data in (("pack.mcmeta", json.dumps({"pack": {"description": "test", "min_format": 1, "max_format": 9999, "pack_format": 90, "supported_formats": [1, 9999]}})),
                       ("assets/minecraft/textures/block/stone_bricks.png", png(16, [200, 60, 220]))):
        out.writestr(zipfile.ZipInfo(name, (2026, 1, 1, 0, 0, 0)), data)
