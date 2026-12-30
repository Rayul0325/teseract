#!/usr/bin/env python3
"""Throw-away: says what is in a recording of Flashback (.zip) or Replay Mod (.mcpr) that we made ourselves.
  look.py <file> [--registries]"""
from __future__ import annotations

import collections
import json
import struct
import sys
import zipfile


def varint(data: bytes, at: int) -> tuple[int, int]:
    value = shift = 0
    while True:
        byte = data[at]
        at += 1
        value |= (byte & 127) << shift
        if byte < 128:
            return value, at
        shift += 7
        if shift > 34:
            raise ValueError("no number")


def text(data: bytes, at: int) -> tuple[str, int]:
    size, at = varint(data, at)
    return data[at:at + size].decode("utf-8"), at + size


def flashback(file: zipfile.ZipFile):
    """Gives (piece, 'snapshot' or 'stream', name of the action, contents)."""
    about = json.loads(file.read("metadata.json"))
    for piece in about["chunks"]:
        data = file.read(piece)
        count, at = varint(data, 4)
        names = []
        for _ in range(count):
            name, at = text(data, at)
            names.append(name)
        size = struct.unpack_from(">i", data, at)[0]
        at += 4
        end = at + size
        yield piece, "names", ",".join(names), data[:4]
        while at < len(data):
            where = "snapshot" if at < end else "stream"
            number, at = varint(data, at)
            size = struct.unpack_from(">i", data, at)[0]
            at += 4
            yield piece, where, names[number], data[at:at + size]
            at += size


def replaymod(file: zipfile.ZipFile):
    """Gives (milliseconds, contents)."""
    with file.open("recording.tmcpr") as stream:
        while len(head := stream.read(8)) == 8:
            time, size = struct.unpack(">II", head)
            yield time, stream.read(size)


def nbt(data: bytes, at: int, kind: int) -> int:
    """The end of a value."""
    if kind in (1, 2, 3, 4, 5, 6):
        return at + (0, 1, 2, 4, 8, 4, 8)[kind]
    if kind == 7:
        return at + 4 + struct.unpack_from(">i", data, at)[0]
    if kind == 8:
        return at + 2 + struct.unpack_from(">H", data, at)[0]
    if kind == 9:
        inner, count = struct.unpack_from(">bi", data, at)
        at += 5
        for _ in range(count):
            at = nbt(data, at, inner)
        return at
    if kind == 10:
        while data[at]:
            inner = data[at]
            at = nbt(data, nbt(data, at + 1, 8), inner)
        return at + 1
    if kind in (11, 12):
        return at + 4 + struct.unpack_from(">i", data, at)[0] * (4 if kind == 11 else 8)
    raise ValueError(f"kind {kind}")


def registry(data: bytes, at: int) -> str | None:
    """If this is registry data to the last byte: its name, and how many entries have contents."""
    try:
        name, at = text(data, at)
        count, at = varint(data, at)
        full = 0
        for _ in range(count):
            entry, at = text(data, at)
            at += 1
            if data[at - 1] == 1:
                full, at = full + 1, nbt(data, at + 1, data[at])
            elif data[at - 1]:
                return None
        return f"{name}: {full} of {count} entries in full, {len(data)} bytes" if at == len(data) and count else None
    except (IndexError, ValueError, UnicodeDecodeError, struct.error):
        return None


def main() -> int:
    path = sys.argv[1]
    with zipfile.ZipFile(path) as file:
        for one in file.infolist():
            print(f"{one.file_size:>12} {one.compress_size:>12} {one.filename}")
        for one in file.namelist():
            if one.endswith(".json") and file.getinfo(one).file_size < 6000:
                print("==", one, file.read(one).decode()[:3000])
        if "recording.tmcpr" in file.namelist():
            kinds, last = collections.Counter(), 0
            for index, (time, data) in enumerate(replaymod(file)):
                number, at = varint(data, 0)
                kinds[number] += 1
                last = time
                if index < 60:
                    print(f"{time:>7} ms  packet {number:#04x} {len(data):>7} bytes  {registry(data, at) or data[at:at + 40]!r}")
            print("last", last, "ms;", sum(kinds.values()), "packets;", dict(kinds.most_common(12)))
            return 0
        seen: dict = {}
        for piece, where, name, data in flashback(file):
            if where == "names":
                print("==", piece, "starts with", data.hex(), "names:", name.replace(",", "\n     "))
                continue
            count = seen.setdefault((piece, where, name), [0, 0])
            count[0] += 1
            count[1] += len(data)
            if name.endswith("configuration_packet"):
                number, at = varint(data, 0)
                print("  ", piece, where, f"configuration packet {number:#04x} {len(data)} bytes", registry(data, at) or repr(data[at:at + 60]))
        for (piece, where, name), (count, size) in seen.items():
            print(f"{piece} {where:8} {name:60} {count:>7} times {size:>10} bytes")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
