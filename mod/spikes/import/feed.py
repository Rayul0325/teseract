#!/usr/bin/env python3
"""Throw-away: plays a recording as a server on this computer, in the protocol it was recorded in. After every tick comes a keep-alive with the number of the tick,
and it goes on only when the client has answered: no clock has a say.
  feed.py <file> <port> [--fast <ticks that may be on their way>] [--moves <file>] [--ticks <n>]"""
from __future__ import annotations

import argparse
import json
import socket
import struct
import sys
import time
import zipfile

import look
from fill import Fill
from wire import PROTOCOL, Gone, Wire, ids, small, unsmall, word

NAMES = {number: name for name, number in PROTOCOL.items()}
# What a login says at its end, after UUID, name and no properties. Seen from the servers of these versions.
AFTER_NAME = {766: b"\x01", 767: b"\x01", 776: bytes(16), 777: bytes(16)}  # 26.2 is a guess from 26.3


# In a file of Replay Mod the recorded player walks among the others under the number of the login. A translator takes packets with that number for ones to
# the client itself and drops some (1.16.5: every teleport). So we log in as somebody else; translate.py puts the number back.
NOBODY = 0x7FFFFFF0


def own_number(file: zipfile.ZipFile) -> int | None:
    if "recording.tmcpr" not in file.namelist():
        return None
    login = ids(NAMES[json.loads(file.read("metaData.json"))["protocol"]])["play"]["clientbound"]["login"]
    for kind, what, data in steps(file):
        if kind == "packet" and what == "play" and unsmall(data)[0] == login:
            return struct.unpack_from(">i", data, unsmall(data)[1])[0]


def steps(file: zipfile.ZipFile):
    """('packet', state, bytes), ('tick', number, moves)."""
    if "recording.tmcpr" in file.namelist():
        about = json.loads(file.read("metaData.json"))
        numbers = ids(NAMES[about["protocol"]])
        # The first ticks are those before the login: there is no world yet to count in.
        state, tick, world = "login", 0, False
        for at, data in look.replaymod(file):
            number, _ = unsmall(data)
            if state == "play" and not world and number == numbers[state]["clientbound"]["login"]:
                world, start = True, at // 50
            while world and state == "play" and tick < at // 50 - start:
                yield "tick", tick, None
                tick += 1
            if number == numbers[state]["clientbound"].get("keep_alive"):
                continue
            yield "packet", state, data
            if state == "login" and number == 2:
                state = "configuration" if about["protocol"] >= 764 else "play"
            elif state == "configuration" and number == numbers[state]["clientbound"]["finish_configuration"]:
                state = "play"
            elif state == "play" and number == numbers[state]["clientbound"].get("start_configuration"):
                state = "configuration"
        return
    about = json.loads(file.read("metadata.json"))
    numbers = ids(NAMES[about["protocol_version"]])
    land = {}

    def chunk(index: int) -> bytes:
        if index not in land:
            data, at, first = file.read(f"level_chunk_caches/{index // 10000}"), 0, index // 10000 * 10000
            while at < len(data):
                size = struct.unpack_from(">i", data, at)[0]
                land[first] = data[at + 4:at + 4 + size]
                at, first = at + 4 + size, first + 1
        return land[index]

    who = bytes.fromhex("7e5e7ac7000000000000000000000001")
    yield "packet", "login", small(2) + who + word("viewer") + small(0) + AFTER_NAME.get(about["protocol_version"], b"")
    state, tick, first, moves = "configuration", 0, True, []
    for piece, where, name, data in look.flashback(file):
        if where == "names":
            again = about["chunks"][piece]["forcePlaySnapshot"]
            continue
        if where == "snapshot" and not first and not again:
            continue
        if where == "stream":
            first = False
        name = name.split("/")[-1]
        if name == "configuration_packet":
            yield "packet", "configuration", data
        elif name in ("game_packet", "level_chunk_cached"):
            if state == "configuration":
                yield "packet", state, small(numbers[state]["clientbound"]["finish_configuration"])
                state = "play"
            yield "packet", "play", data if name == "game_packet" else chunk(unsmall(data)[0])
        elif name == "next_tick":
            yield "tick", tick, moves
            tick, moves = tick + 1, []
        else:
            moves.append((name, data.hex()))


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("file")
    parser.add_argument("port", type=int)
    parser.add_argument("--fast", type=int, default=4)
    parser.add_argument("--moves")
    parser.add_argument("--fill", action="store_true", help="put back what the server left out")
    parser.add_argument("--ticks", type=int, default=1 << 40)
    args = parser.parse_args()
    with zipfile.ZipFile(args.file) as file:
        about = json.loads(file.read("metaData.json" if "metaData.json" in file.namelist() else "metadata.json"))
        protocol = about.get("protocol") or about["protocol_version"]
        numbers = ids(NAMES[protocol])
        fill = Fill(NAMES[protocol]) if args.fill else None
        own = own_number(file)
        beside = open(args.moves, "w") if args.moves else None
        with socket.socket() as door:
            door.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            door.bind(("127.0.0.1", args.port))
            door.listen(1)
            print("waiting", protocol, flush=True)
            while True:
                link, _ = door.accept()
                wire = Wire(link)
                try:
                    _, hello = wire.take()
                    if hello[-1] != 1:
                        break
                    wire.take()
                    wire.give(0, word(json.dumps({"version": {"name": NAMES[protocol], "protocol": protocol}, "players": {"max": 1, "online": 0}, "description": {"text": "trial"}})))
                    number, data = wire.take()
                    wire.give(1, data)
                except Gone:
                    pass
                link.close()
        said, _ = unsmall(hello)
        print("joined with protocol", said, flush=True)
        wire.take()
        answered, tick, began, sent, last = -1, 0, time.monotonic(), 0, "login"
        serverbound = {state: {number: name for name, number in sides["serverbound"].items()} for state, sides in numbers.items() if "serverbound" in sides}

        def wait(state: str, name: str, most: int = 0) -> None:
            nonlocal answered
            while True:
                number, data = wire.take()
                got = serverbound.get(state, {}).get(number)
                if got == "keep_alive" and state == "play":
                    answered = struct.unpack(">q", data)[0]
                    if name == "keep_alive" and answered >= most:
                        return
                elif got == name:
                    return

        try:
            for kind, what, data in steps(file):
                if kind == "packet":
                    if what != last:
                        if last == "login" and protocol >= 764:
                            wait("login", "login_acknowledged")
                        elif last == "configuration":
                            wait("configuration", "finish_configuration")
                        elif last == "play":
                            wait("play", "configuration_acknowledged")
                        last = what
                    if fill and what == "configuration" and unsmall(data)[0] == numbers[what]["clientbound"]["registry_data"]:
                        data = fill(data)
                    if own is not None and what == "play" and unsmall(data)[0] == numbers[what]["clientbound"]["login"]:
                        at = unsmall(data)[1]
                        data = data[:at] + struct.pack(">i", NOBODY) + data[at + 4:]
                    wire.raw(data)
                    sent += 1
                    continue
                tick = what
                if beside:
                    beside.write(json.dumps([what, data or []]) + "\n")
                    beside.flush()
                wire.give(numbers["play"]["clientbound"]["keep_alive"], struct.pack(">q", what))
                if what - answered >= args.fast:
                    wait("play", "keep_alive", what - args.fast + 1)
                if what % 1200 == 0:
                    print(f"tick {what}, {sent} packets, {time.monotonic() - began:.1f} s", flush=True)
                if what >= args.ticks:
                    break
            wait("play", "keep_alive", tick)
            if fill:
                print("filled", fill.filled, "missing", fill.missing, flush=True)
            print(f"all sent: tick {tick}, {sent} packets, {time.monotonic() - began:.1f} s", flush=True)
            time.sleep(1 if args.ticks > 1 << 30 else 3600)
        except (Gone, OSError) as error:
            print(f"the client is gone while in {last}, after {sent} packets, answered tick {answered}", error, flush=True)
            return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
