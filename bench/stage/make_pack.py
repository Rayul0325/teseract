#!/usr/bin/env python3
"""Writes the stage (bench/lib/stage.py) as a data pack for Minecraft 26.4: make_pack.py <folder>

Put it into `datapacks` of a world. As soon as the world is open, the room is there, the clock runs, a bell rings every
two seconds and animals walk around. Every player who comes in is put into the room.
"""
from __future__ import annotations

import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from lib import stage

DATA_FORMAT = 129  # `pack_version.data_major` in version.json of 26.4.1
ANIMALS = (("cow", 5, 5, "Star"), ("pig", -5, 5, "Pearl"), ("sheep", 5, -5, "Cloud"), ("chicken", -5, -5, "Dot"), ("cow", 0, 8, "Moon"))


def functions() -> dict[str, list[str]]:
    h, floor, top = stage.HALF, stage.FLOOR, stage.FLOOR + stage.HEIGHT
    build = [
        "forceload add -17 -17 16 16",
        "scoreboard objectives add stage dummy",
        "scoreboard players set #2 stage 2",
        f"scoreboard players set #beat stage {stage.BEAT}",
        "kill @e[tag=stage]",
        f"fill {-h - 1} {floor - 1} {-h - 1} {h} {top} {h} minecraft:black_concrete outline",
        f"fill {-h} {floor} {-h} {h - 1} {top} {h - 1} minecraft:air",
        f"fill {-h} {floor - 1} {-h} {h - 1} {floor - 1} {h - 1} minecraft:gray_concrete",
    ]
    for wall in stage.WALLS:
        for along, y, color in stage.SQUARES:
            a, b = stage.block(wall, along, y), stage.block(wall, along + 1, y + 1)
            build.append(f"fill {a[0]} {a[1]} {a[2]} {b[0]} {b[1]} {b[2]} minecraft:{color}_concrete")
        a, b = stage.block(wall, -8, stage.CLOCK_Y), stage.block(wall, -8, stage.CLOCK_Y + 1)
        build.append(f"fill {a[0]} {a[1]} {a[2]} {b[0]} {b[1]} {b[2]} minecraft:white_concrete")
    build += [f'summon minecraft:{kind} {x} {floor} {z} {{Tags:["stage"],PersistenceRequired:1b,Invulnerable:1b,CustomName:"{name}"}}' for kind, x, z, name in ANIMALS]
    build += ["time set 4000", "weather clear 1000000", "scoreboard players set #t stage 0", "scoreboard players set #on stage 1"]

    def cell(number: int, color: str) -> list[str]:
        lines = []
        for wall in stage.WALLS:
            a, b = stage.block(wall, number - 8, stage.CLOCK_Y), stage.block(wall, number - 8, stage.CLOCK_Y + 1)
            lines.append(f"fill {a[0]} {a[1]} {a[2]} {b[0]} {b[1]} {b[2]} minecraft:{color}_concrete")
        return lines

    clock = ["scoreboard players add #t stage 1", f"execute if score #t stage matches {stage.CLOCK_TICKS}.. run scoreboard players set #t stage 0", "scoreboard players operation #v stage = #t stage", "scoreboard players set #p stage 0"]
    everything = {"build": build, "clock": clock}
    for number in range(1, stage.BITS + 2):
        if number <= stage.BITS:
            clock += ["scoreboard players operation #b stage = #v stage", "scoreboard players operation #b stage %= #2 stage", "scoreboard players operation #v stage /= #2 stage", "scoreboard players operation #p stage += #b stage"]
        else:
            clock += ["scoreboard players operation #b stage = #p stage", "scoreboard players operation #b stage %= #2 stage"]
        for bit, color in ((0, "black"), (1, "white")):
            everything[f"cell_{number}_{bit}"] = cell(number, color)
            clock.append(f"execute if score #b stage matches {bit} run function stage:cell_{number}_{bit}")
    clock += ["scoreboard players operation #m stage = #t stage", "scoreboard players operation #m stage %= #beat stage", f"execute if score #m stage matches 0 run playsound minecraft:block.note_block.bell block @a 0 {floor + 4} 0 4 2"]
    everything["load"] = ["scoreboard objectives add stage dummy", "forceload add -17 -17 16 16", "execute unless score #on stage matches 1 run schedule function stage:build 40t"]
    everything["tick"] = ["execute if score #on stage matches 1 run function stage:clock", "execute if score #on stage matches 1 as @a[tag=!stage_guest] run function stage:welcome"]
    everything["welcome"] = [f"tp @s 0 {floor} -10 0 0", "gamemode creative @s", "tag @s add stage_guest"]
    return everything


def write(folder: Path) -> None:
    def put(name: str, text: str) -> None:
        (folder / name).parent.mkdir(parents=True, exist_ok=True)
        (folder / name).write_text(text, encoding="utf-8", newline="\n")

    put("pack.mcmeta", json.dumps({"pack": {"description": "Teseract stage", "min_format": DATA_FORMAT, "max_format": DATA_FORMAT}}))
    for name in ("load", "tick"):
        put(f"data/minecraft/tags/function/{name}.json", json.dumps({"values": [f"stage:{name}"]}))
    for name, lines in functions().items():
        put(f"data/stage/function/{name}.mcfunction", "\n".join(lines) + "\n")


if __name__ == "__main__":
    if len(sys.argv) != 2 or sys.argv[1].startswith("-"):
        raise SystemExit(__doc__)
    write(Path(sys.argv[1]))
    print(f"{sys.argv[1]}: written")
