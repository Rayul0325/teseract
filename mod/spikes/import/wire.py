"""Throw-away: the outside of Minecraft's network protocol, 1.16.5 to 26.3 as a client and any version as a server. Packet numbers come from run/ids (ids.sh)."""
from __future__ import annotations

import json
import socket
import struct
import uuid
import zlib
from pathlib import Path

IDS = Path(__file__).resolve().parent / "run/ids"
# Before 1.21 the server writes no such report. Known from the public description of the protocol.
OLD = {
    "1.20.1": {"play": {"clientbound": {"keep_alive": 0x23, "login": 0x28, "player_position": 0x3C, "add_entity": 0x01, "ping": 0x32, "level_chunk_with_light": 0x24, "disconnect": 0x1A}, "serverbound": {"keep_alive": 0x12, "accept_teleportation": 0x00, "pong": 0x20, "client_information": 0x08}}},
    "1.16.5": {"play": {"clientbound": {"keep_alive": 0x1F, "login": 0x24, "player_position": 0x34, "disconnect": 0x19}, "serverbound": {"keep_alive": 0x10, "accept_teleportation": 0x00, "client_information": 0x05}}},
}
for one in OLD.values():
    one["login"] = {"clientbound": {"login_disconnect": 0, "hello": 1, "game_profile": 2, "login_compression": 3}, "serverbound": {"hello": 0}}
PROTOCOL = {"1.16.5": 754, "1.20.1": 763, "1.21.1": 767, "1.21.11": 774, "26.1": 775, "26.2": 776, "26.3": 777, "26.4": 778, "26.4.1": 779}


def ids(version: str) -> dict:
    if version in OLD:
        return OLD[version]
    every = json.loads((IDS / f"{'26.4.1' if version == '26.4' else version}.json").read_text())
    return {state: {side: {name.split(":")[1]: one["protocol_id"] for name, one in packets.items()} for side, packets in sides.items()} for state, sides in every.items()}


def small(value: int) -> bytes:
    value &= 0xFFFFFFFF
    out = b""
    while value > 127:
        out += bytes([value & 127 | 128])
        value >>= 7
    return out + bytes([value])


def word(text: str) -> bytes:
    data = text.encode()
    return small(len(data)) + data


def unsmall(data: bytes, at: int = 0) -> tuple[int, int]:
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


class Gone(Exception):
    pass


class Wire:
    def __init__(self, link: socket.socket):
        self.link, self.threshold, self.rest = link, -1, b""
        link.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)

    def read(self, count: int) -> bytes:
        while len(self.rest) < count:
            more = self.link.recv(1 << 18)
            if not more:
                raise Gone
            self.rest += more
        out, self.rest = self.rest[:count], self.rest[count:]
        return out

    def take(self) -> tuple[int, bytes]:
        """The number of a packet and what follows it."""
        size = shift = 0
        while True:
            byte = self.read(1)[0]
            size |= (byte & 127) << shift
            shift += 7
            if byte < 128:
                break
        data = self.read(size)
        if self.threshold >= 0:
            plain, at = unsmall(data)
            data = zlib.decompress(data[at:]) if plain else data[at:]
        number, at = unsmall(data)
        return number, data[at:]

    def give(self, number: int, data: bytes = b"") -> None:
        self.raw(small(number) + data)

    def raw(self, packet: bytes) -> None:
        if self.threshold >= 0:
            packet = small(0) + packet if len(packet) < self.threshold else small(len(packet)) + zlib.compress(packet, 1)
        self.link.sendall(small(len(packet)) + packet)


class Client:
    """Joins a server without an account and does what a client must do. `heard(state, number, data)` gets every packet from the server."""

    def __init__(self, version: str, port: int, heard, name: str = "Tester"):
        self.version, self.ids, self.heard = version, ids(version), heard
        self.wire = Wire(socket.create_connection(("127.0.0.1", port)))
        self.protocol = PROTOCOL[version]
        self.state = "login"
        self.wire.give(0, small(self.protocol) + word("127.0.0.1") + struct.pack(">H", port) + small(2))
        who = uuid.UUID("00000000-0000-4000-8000-000000000001").bytes
        self.wire.give(0, word(name) + (b"" if self.protocol < 759 else b"\x01" + who if self.protocol < 764 else who))
        self.names = {state: {number: name for name, number in sides.get("clientbound", {}).items()} for state, sides in self.ids.items()}

    def back(self, name: str, data: bytes = b"") -> None:
        self.wire.give(self.ids[self.state]["serverbound"][name], data)

    def about(self) -> bytes:
        return word("en_us") + b"\x08" + small(0) + b"\x01\x7f" + small(1) + (b"\x00" if self.protocol >= 755 else b"") + (b"\x01" if self.protocol >= 757 else b"") + (small(0) if self.protocol >= 768 else b"")

    def step(self) -> str:
        number, data = self.wire.take()
        name, state = self.names[self.state].get(number, hex(number)), self.state
        if name in ("login_compression", "setup_compression"):
            self.wire.threshold = unsmall(data)[0]
            return name
        self.heard(state, number, data, name)
        if name in ("game_profile", "login_finished"):
            if self.protocol >= 764:
                self.back("login_acknowledged")
                self.state = "configuration"
                self.back("client_information", self.about())
            else:
                self.state = "play"
        elif name == "login" and self.protocol < 764:
            self.back("client_information", self.about())
        elif name == "apply_options":  # New in 26.4.
            self.back("options_applied")
        elif name == "select_known_packs":
            # A real client knows the pack of its own version, and answers with it.
            self.back(name, data if self.known else small(0))
        elif name == "finish_configuration":
            self.back(name)
            self.state = "play"
        elif name == "start_configuration":
            self.back("configuration_acknowledged")
            self.state = "configuration"
        elif name == "keep_alive":
            self.back(name, data)
        elif name == "ping":
            self.back("pong", data)
        elif name == "player_position" and self.protocol < 777:  # 26.3 wants more in the answer, and nobody waits for it
            self.back("accept_teleportation", small(unsmall(data)[0]) if self.protocol >= 768 else data[33:])
        elif name == "chunk_batch_finished":
            self.back("chunk_batch_received", struct.pack(">f", 20))
        elif "disconnect" in name:
            raise Gone(data[:400])
        return name

    known = True
