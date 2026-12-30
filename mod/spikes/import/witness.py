#!/usr/bin/env python3
"""Throw-away: the server writes down where everybody is in every tick, with commands of the game itself. For versions that our recorder does not exist for.
  witness.py pack <server.jar> <server folder>          puts a data pack into the world, and forgets what an earlier run wrote
  witness.py beside <file.zip> <server folder> [name]   a file of Flashback against it: the recorded player exactly, creatures nearly (a client moves them smoothly)"""
from __future__ import annotations

import gzip
import json
import struct
import sys
import zipfile
from pathlib import Path

import look

TICK = """scoreboard players add tick trial 1
execute unless entity {name} run return 0
data modify storage trial:way now set value {{all:[]}}
execute store result storage trial:way now.t int 1 run scoreboard players get tick trial
data modify storage trial:way now.p set from entity {name} Pos
data modify storage trial:way now.r set from entity {name} Rotation
data modify storage trial:way now.d set from entity {name} Dimension
execute at {name} as @e[type=!player,distance=..48] run function trial:one
data modify storage trial:way rows append from storage trial:way now
"""
ONE = """data modify storage trial:way one set value {}
data modify storage trial:way one.u set from entity @s UUID
data modify storage trial:way one.p set from entity @s Pos
data modify storage trial:way now.all append from storage trial:way one
"""
LOAD = """scoreboard objectives add trial dummy
data modify storage trial:way rows set value []
"""


def pack(jar: Path, folder: Path, name: str = "Tester") -> None:
    about = json.loads(zipfile.ZipFile(jar).read("version.json"))["pack_version"]
    # Two spellings of the same: one number, or a larger and a smaller one.
    number = about.get("data") or [about["data_major"], about["data_minor"]]
    meta = {"description": "trial", "pack_format": number} if isinstance(number, int) else {"description": "trial", "min_format": number, "max_format": number}
    world = folder / "world"
    for old in world.rglob("*command_storage*"):
        if old.is_file() and (old.stem.endswith("trial") or old.parent.name == "trial"):
            old.unlink()
    to = world / "datapacks/trial"
    for file, text in {"pack.mcmeta": json.dumps({"pack": meta}), "data/trial/function/tick.mcfunction": TICK.format(name=name), "data/trial/function/one.mcfunction": ONE, "data/trial/function/load.mcfunction": LOAD,
                       "data/minecraft/tags/function/tick.json": '{"values": ["trial:tick"]}', "data/minecraft/tags/function/load.json": '{"values": ["trial:load"]}'}.items():
        (to / file).parent.mkdir(parents=True, exist_ok=True)
        (to / file).write_text(text)
    print("witness for data", number)


def value(data: bytes, at: int, kind: int):
    """One value of NBT, and where it ends."""
    if kind in (1, 2, 3, 4, 5, 6):
        size, form = {1: (1, ">b"), 2: (2, ">h"), 3: (4, ">i"), 4: (8, ">q"), 5: (4, ">f"), 6: (8, ">d")}[kind]
        return struct.unpack_from(form, data, at)[0], at + size
    if kind == 8:
        size = struct.unpack_from(">H", data, at)[0]
        return data[at + 2:at + 2 + size].decode(errors="replace"), at + 2 + size
    if kind in (7, 11, 12):
        count = struct.unpack_from(">i", data, at)[0]
        size, form = {7: (1, "b"), 11: (4, "i"), 12: (8, "q")}[kind]
        return list(struct.unpack_from(f">{count}{form}", data, at + 4)), at + 4 + count * size
    if kind == 9:
        inner, count = struct.unpack_from(">bi", data, at)
        at, out = at + 5, []
        for _ in range(count):
            one, at = value(data, at, inner)
            out.append(one)
        return out, at
    if kind == 10:
        out = {}
        while (inner := data[at]) != 0:
            name, at = value(data, at + 1, 8)
            out[name], at = value(data, at, inner)
        return out, at + 1
    raise ValueError(f"kind {kind} at {at}")


def find(what, name: str):
    """The first thing of this name, however deep: where the game keeps it differs between the versions."""
    if isinstance(what, dict):
        if name in what:
            return what[name]
        for one in what.values():
            if (found := find(one, name)) is not None:
                return found
    return None


def rows(folder: Path) -> list[dict]:
    for file in sorted((folder / "world").rglob("*.dat")):
        if "command_storage" not in file.name or not (file.stem.endswith("trial") or file.parent.name == "trial"):
            continue
        data = gzip.decompress(file.read_bytes())
        _, at = value(data, 1, 8)
        if (found := find(value(data, at, data[0])[0], "rows")) is not None:
            return found
    raise SystemExit(f"the server in {folder} wrote nothing down")


def recorded(file: Path) -> tuple[list[dict], list[int], int]:
    """For every tick the places by number of the entity, where the pieces begin, and the number of the recorded player."""
    ticks, now, cuts, zipped = [], {}, [], zipfile.ZipFile(file)
    seen = me = world = None
    for piece, where, name, data in look.flashback(zipped):
        if piece != seen:
            seen = piece
            cuts.append(len(ticks))
            # Only who moves is said again and again, so nobody from the piece before may stay.
            now = {}
        if name.endswith("/game_packet") and me is None:
            # The first one is the login, and it begins with the number of the player.
            me = struct.unpack_from(">i", data, look.varint(data, 0)[1])[0]
        elif name.endswith("/create_local_player"):
            now = dict(now)
            now[me] = (None, *struct.unpack_from(">dddff", data, 16))
        elif where != "stream":
            continue
        elif name.endswith("/next_tick"):
            ticks.append(now)
            now = dict(now)
        elif name.endswith("/move_entities"):
            now = dict(now)
            count, at = look.varint(data, 0)
            for _ in range(count):
                world, at = look.text(data, at)
                every, at = look.varint(data, at)
                for _ in range(every):
                    number, at = look.varint(data, at)
                    now[number] = (world, *struct.unpack_from(">dddff", data, at))
                    at += 37
    return ticks, [*cuts, len(ticks)], me


def far(a, b) -> float:
    return max(abs(p - q) for p, q in zip(a, b))


def beside(file: Path, folder: Path) -> bool:
    ticks, cuts, me = recorded(file)
    said = rows(folder)
    print(f"{file.name}: {len(ticks)} ticks in {len(cuts) - 1} pieces; the server wrote down {len(said)} ticks")
    fine, least = True, 0
    for part, (begin, end) in enumerate(zip(cuts, cuts[1:]), 1):
        if end - begin < 5:
            print(f"  piece {part}: only {end - begin} ticks")
            continue
        some = range(begin, end, max(1, (end - begin) // 40))

        def misses(offset: int) -> float:
            """How far things in the file are from the nearest thing on the server, on average."""
            total = 0.0
            for tick in some:
                row = tick + offset
                if not 0 <= row < len(said):
                    return 1e9
                there = [said[row]["p"], *(one["p"] for one in said[row]["all"])]
                total += sum(min(1.0, min(far(place[1:4], p) for p in there)) for place in ticks[tick].values())
                if me in ticks[tick]:
                    _, x, y, z, yaw, pitch = ticks[tick][me]
                    total += 5 * min(1.0, far((x, y, z), said[row]["p"])) + min(1.0, abs((yaw - said[row]["r"][0] + 180) % 360 - 180) + abs(pitch - said[row]["r"][1]))
            return total

        offset = min(range(max(least, 0) - begin, len(said) - end + 1), key=misses, default=None)
        if offset is None:
            print(f"  piece {part}: it does not fit into what the server wrote down")
            fine = False
            continue
        least = end + offset
        numbers = set().union(*(ticks[tick].keys() for tick in range(begin, end)))
        player, off, turned, worlds = 0, [], 0, 0
        for tick in range(begin, end):
            if me not in ticks[tick]:
                continue
            world, x, y, z, yaw, pitch = ticks[tick][me]
            player += 1
            # What a client says arrives in this tick of the server or in one of its neighbours.
            near = [said[row] for row in range(max(0, tick + offset - 2), min(len(said), tick + offset + 3))]
            best = min(far((x, y, z), row["p"]) for row in near)
            if best > 0.001:
                off.append((best, tick))
            turned += any(abs((yaw - row["r"][0] + 180) % 360 - 180) < 0.02 and abs(pitch - row["r"][1]) < 0.02 for row in near)
            worlds += any(world in (None, row["d"]) for row in near)
        creatures = same = 0
        for number in numbers - {me}:
            of = [(tick, ticks[tick][number][1:4]) for tick in range(begin, end) if number in ticks[tick]]
            uuids = {}
            for tick, place in of[:: max(1, len(of) // 20)]:
                near = min(said[tick + offset]["all"], key=lambda one: far(one["p"], place), default=None)
                if near:
                    uuids[tuple(near["u"])] = uuids.get(tuple(near["u"]), 0) + 1
            if not uuids:
                continue
            who = max(uuids, key=uuids.get)
            way = {row: one["p"] for row in range(begin + offset, end + offset) for one in said[row]["all"] if tuple(one["u"]) == who}
            for tick, place in of:
                near = [way[row] for row in range(tick + offset - 4, tick + offset + 2) if row in way]
                if near:
                    creatures += 1
                    same += min(far(place, one) for one in near) < 0.25
        good = player >= (end - begin) * 0.95 and len(off) <= 3 and worlds >= player - 3
        fine &= good
        print(f"  piece {part}: ticks {begin} to {end}, on the server {offset:+d}. The player (number {me}) is there in {player}, at the same place in {player - len(off)}"
              f"{', worst %.3f at tick %d' % max(off) if off else ''}, looks the same way in {turned}, in the same world in {worlds}. Creatures: {same} of {creatures} within 0.25. {'' if good else 'NOT AS IT SHOULD BE'}")
    return fine


if __name__ == "__main__":
    if sys.argv[1] == "pack":
        pack(Path(sys.argv[2]), Path(sys.argv[3]))
    else:
        raise SystemExit(0 if beside(Path(sys.argv[2]), Path(sys.argv[3])) else 1)
