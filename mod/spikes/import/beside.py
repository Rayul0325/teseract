#!/usr/bin/env python3
"""Throw-away: reads what Flashback says beside the packets, and tells whether it is understood to the last byte.  beside.py <file.zip>"""
import collections
import struct
import sys
import zipfile

import look


def moves(data):
    dims, at = look.varint(data, 0)
    out = []
    for _ in range(dims):
        dim, at = look.text(data, at)
        count, at = look.varint(data, at)
        for _ in range(count):
            number, at = look.varint(data, at)
            out.append((dim, number, *struct.unpack_from(">dddfff?", data, at)))
            at += 37
    assert at == len(data), (at, len(data))
    return out


if __name__ == "__main__":
    shown, whole, broken, ids = collections.Counter(), 0, 0, collections.Counter()
    with zipfile.ZipFile(sys.argv[1]) as file:
        tick = 0
        for piece, where, name, data in look.flashback(file):
            name = name.split("/")[-1]
            if name == "next_tick":
                tick += 1
            if name == "move_entities":
                try:
                    all_ = moves(data)
                    whole += 1
                    for one in all_:
                        ids[one[1]] += 1
                    if shown[name] < 3:
                        print(tick, name, all_[:3])
                except Exception as error:
                    broken += 1
                    print("not understood", error, data[:80].hex())
            elif name in ("create_local_player", "accurate_player_position_optional", "pov_changes_optional", "real_time_clock_optional"):
                if shown[name] < (4 if name != "real_time_clock_optional" else 6):
                    print(tick, where, name, len(data), data[:190].hex(" ", 4))
            shown[name] += 1
    print("moves understood", whole, "not", broken, "of entities", len(ids), ids.most_common(4))
