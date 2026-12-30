"""Throw-away: puts the contents back into registry data that a server sent by reference, out of Mojang's own file of that version."""
from __future__ import annotations

import json
import struct
import zipfile

import lab
import look
from wire import small, unsmall, word


def tag(value) -> tuple[int, bytes]:
    if isinstance(value, bool):
        return 1, bytes([value])
    if isinstance(value, int):
        return (3, struct.pack(">i", value)) if -(1 << 31) <= value < 1 << 31 else (4, struct.pack(">q", value))
    if isinstance(value, float):
        return 6, struct.pack(">d", value)
    if isinstance(value, str):
        data = value.encode()
        return 8, struct.pack(">H", len(data)) + data
    if isinstance(value, list):
        if any(isinstance(one, float) for one in value):
            value = [float(one) for one in value]
        parts = [tag(one) for one in value]
        kinds = {kind for kind, _ in parts}
        if len(kinds) > 1:
            # Lists hold one kind. Others are wrapped, as the game does it since 1.21.5.
            parts = [(10, data) if kind == 10 else (10, bytes([kind]) + b"\0\0" + data + b"\0") for kind, data in parts]
            kinds = {10}
        return 9, bytes([kinds.pop() if kinds else 0]) + struct.pack(">i", len(parts)) + b"".join(data for _, data in parts)
    out = b""
    for name, one in value.items():
        kind, data = tag(one)
        key = name.encode()
        out += bytes([kind]) + struct.pack(">H", len(key)) + key + data
    return 10, out + b"\0"


class Fill:
    def __init__(self, version: str):
        self.jar, self.filled, self.missing = zipfile.ZipFile(lab.client(version)), 0, []

    def __call__(self, packet: bytes) -> bytes:
        """A whole registry packet, with its number."""
        _, at = unsmall(packet)
        start = at
        registry, at = look.text(packet, at)
        count, at = unsmall(packet, at)
        out = packet[:start] + word(registry) + small(count)
        for _ in range(count):
            name, at = look.text(packet, at)
            has, at = packet[at], at + 1
            if has:
                end = look.nbt(packet, at + 1, packet[at])
                out, at = out + word(name) + b"\1" + packet[at:end], end
                continue
            space, _, path = name.rpartition(":")
            try:
                kind, data = tag(json.loads(self.jar.read(f"data/{space or 'minecraft'}/{registry.split(':')[-1]}/{path}.json")))
                out += word(name) + b"\1" + bytes([kind]) + data
                self.filled += 1
            except KeyError:
                out += word(name) + b"\0"
                self.missing.append(f"{registry}/{name}")
        return out
