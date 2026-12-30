"""The place of the sample film and what was put there: a hut with a jetty and a campfire at a small lake, below an autumn forest, a cherry grove and a
snowy mountain. Everything else is as the seed made it.
"""
SEED = 59
WORLD = "film59"

RULES = ["gamerule advance_time false", "gamerule advance_weather false", "gamerule spawn_mobs false", "gamerule random_tick_speed 0", "gamerule show_advancement_messages false", "gamerule fire_spread_radius_around_player 0", "difficulty peaceful", "weather clear", "time set 11600"]

# The hut: seven wide, six deep, the door to the lake.
HUT = [
    "fill 1202 63 -382 1214 72 -371 air",
    "fill 1203 62 -382 1213 62 -372 grass_block",
    "fill 1205 62 -379 1211 62 -374 spruce_planks",
    "fill 1205 63 -379 1211 65 -374 spruce_planks hollow",
    "fill 1206 65 -378 1210 65 -375 air",
    "fill 1206 63 -378 1210 64 -375 air",
    "fill 1206 62 -378 1210 62 -375 spruce_planks",
    *[f"fill {x} 63 {z} {x} 65 {z} stripped_dark_oak_log" for x in (1205, 1211) for z in (-379, -374)],
    "fill 1206 63 -374 1210 63 -374 cobblestone",
    "setblock 1206 63 -373 spruce_trapdoor[facing=south,half=bottom,open=true]",
    "setblock 1210 63 -373 spruce_trapdoor[facing=south,half=bottom,open=true]",
    "setblock 1208 63 -374 spruce_door[facing=north,half=lower,hinge=left]",
    "setblock 1208 64 -374 spruce_door[facing=north,half=upper,hinge=left]",
    "setblock 1206 64 -374 glass_pane[east=true,west=true]",
    "setblock 1210 64 -374 glass_pane[east=true,west=true]",
    "setblock 1205 64 -376 glass_pane[north=true,south=true]",
    "setblock 1205 64 -377 glass_pane[north=true,south=true]",
    # The two gables and the roof, from the eaves up.
    *[f"fill {1205 + up} {65 + up} {z} {1211 - up} {65 + up} {z} spruce_planks" for up in (1, 2, 3) for z in (-379, -374)],
    "setblock 1208 67 -374 glass_pane[east=true,west=true]",
    *[f"fill {1204 + up} {65 + up} -380 {1204 + up} {65 + up} -373 dark_oak_stairs[facing=east]" for up in range(4)],
    *[f"fill {1212 - up} {65 + up} -380 {1212 - up} {65 + up} -373 dark_oak_stairs[facing=west]" for up in range(4)],
    "fill 1208 69 -380 1208 69 -373 dark_oak_slab[type=bottom]",
    "fill 1208 68 -379 1208 68 -374 dark_oak_planks",
    # Light inside, seen through the windows.
    "setblock 1206 63 -375 barrel", "setblock 1206 64 -375 lantern[hanging=false]",
    "setblock 1210 63 -375 barrel", "setblock 1210 64 -375 lantern[hanging=false]",
    "setblock 1206 63 -377 barrel", "setblock 1206 64 -377 lantern[hanging=false]",
    "setblock 1209 66 -376 lantern[hanging=true]",
    "setblock 1209 67 -376 dark_oak_planks",
    "setblock 1208 66 -376 lantern[hanging=true]",
    "setblock 1208 67 -376 dark_oak_planks",
    # The chimney smokes.
    "fill 1210 63 -378 1210 70 -378 cobblestone",
    "setblock 1210 71 -378 campfire[lit=true]",
    *[f"setblock {x} 71 {z} dark_oak_trapdoor[facing={side},half=bottom,open=true]" for x, z, side in ((1211, -378, "east"), (1209, -378, "west"), (1210, -377, "south"), (1210, -379, "north"))],
    # In front of the door
    "setblock 1207 65 -373 lantern[hanging=true]",
    "setblock 1212 63 -375 barrel[facing=up]",
    "setblock 1212 63 -376 spruce_log[axis=x]",
    "setblock 1212 63 -377 spruce_log[axis=x]",
    "setblock 1212 64 -377 spruce_log[axis=x]",
    "setblock 1204 63 -374 composter",
]

JETTY = [
    "fill 1199 63 -362 1200 63 -349 spruce_slab[type=bottom]",
    *[f"fill 1198 58 {z} 1198 64 {z} spruce_fence" for z in (-349, -355)],
    "fill 1201 58 -361 1201 64 -361 spruce_fence",
    "setblock 1198 65 -349 lantern", "setblock 1198 65 -355 lantern", "setblock 1201 65 -361 lantern",
    "setblock 1199 64 -361 barrel[facing=up]",
]

FIRE = [
    "fill 1196 63 -376 1204 66 -364 air replace short_grass",
    "setblock 1201 63 -369 campfire[lit=true]",
    "fill 1199 63 -370 1199 63 -366 air", "fill 1199 63 -368 1199 63 -366 spruce_log[axis=z]",
    "fill 1200 63 -372 1202 63 -372 spruce_log[axis=x]",
    "fill 1204 63 -366 1204 64 -366 air", "fill 1196 63 -372 1196 64 -372 air",
    "setblock 1200 62 -365 dirt_path", "setblock 1200 62 -364 dirt_path", "setblock 1199 62 -363 dirt_path", "setblock 1200 62 -366 dirt_path", "setblock 1204 62 -370 dirt_path", "setblock 1205 62 -371 dirt_path", "setblock 1207 62 -372 dirt_path", "setblock 1206 62 -371 dirt_path", "setblock 1208 62 -373 dirt_path", "setblock 1208 62 -372 dirt_path",
]


CLOTHES = {"traveller": (0x2F4F4A, 0x5A4632), "fisher": (0x3B5D6B, 0x4A3B2A), "keeper": (0x8A3B2A, 0x3A3A3A)}


def person(name: str, x: float, y: float, z: float, yaw: float, pitch: float, hand: str = "") -> str:
    """Somebody who stays where they are."""
    coat, trousers = CLOTHES[name]
    held = f'mainhand:{{id:"{hand}",count:1}},' if hand else ""
    return f'summon mannequin {x} {y} {z} {{Tags:["set","{name}"],Rotation:[{yaw}f,{pitch}f],hide_description:true,immovable:true,equipment:{{{held}chest:{{id:"leather_chestplate",count:1,components:{{dyed_color:{coat}}}}},legs:{{id:"leather_leggings",count:1,components:{{dyed_color:{trousers}}}}}}}}}'


def sits(name: str, who: str, x: float, y: float, z: float, yaw: float) -> list[str]:
    """On something that nobody sees: `y` is the top of the seat."""
    return [f'summon item_display {x} {y} {z} {{Tags:["set","seat-{name}"],Rotation:[{yaw}f,0f]}}', f"ride {who} mount @e[tag=seat-{name},limit=1]", f"rotate {who} {yaw} 14"]


CLEAR = ["ride @p dismount", "kill @e[tag=set]", "kill @e[type=item]"]
DRESS = ["clear @p", *[f"item replace entity @p armor.{part} with leather_{what}[dyed_color={color}]" for part, what, color in (("chest", "chestplate", CLOTHES["traveller"][0]), ("legs", "leggings", CLOTHES["traveller"][1]))]]
ANIMALS = [
    'summon wolf 1203.7 63 -370.4 {Tags:["set"],variant:"woods",Sitting:1b,Rotation:[75f,0f],CollarColor:14b,Owner:[I;1,2,3,4]}',
    'summon spruce_boat 1202.2 63 -352.5 {Tags:["set"],Rotation:[172f,0f]}',
    *[f'summon sheep {x} 66 {z} {{Tags:["set"],Color:{color}b,attributes:[{{id:"movement_speed",base:0.12}}],Rotation:[{yaw}f,0f]}}' for x, z, color, yaw in ((1192, -396, 0, 40), (1196, -399, 0, 130), (1189, -401, 12, -60), (1200, -395, 0, 90))],
    'summon sheep 1194 66 -397 {Tags:["set"],Age:-24000}',
    *[f'summon cow {x} 66 {z} {{Tags:["set"],Rotation:[{yaw}f,0f]}}' for x, z, yaw in ((1173, -384, 20), (1170, -389, 100))],
]
AT_HOME = [*ANIMALS, person("fisher", 1199.9, 63.5, -349.2, -20, 12, "fishing_rod"), person("keeper", 1202.9, 63, -370.6, 45, 18)]


def horse(x: float, y: float, z: float, yaw: float, speed: float = 0.14, stays: bool = False) -> str:
    return f'summon horse {x} {y} {z} {{Tags:["set","horse"],Tame:1b,NoAI:{int(stays)}b,Variant:1027,Rotation:[{yaw}f,0f],attributes:[{{id:"movement_speed",base:{speed}}}],equipment:{{saddle:{{id:"saddle",count:1}}}}}}'


BUSHES = [f"setblock {x} 63 {z} firefly_bush" for x, z in ((1196, -363), (1207, -365), (1211, -367), (1194, -379), (1190, -369), (1204, -361), (1198, -376))]

BUILD = [*HUT, *JETTY, *FIRE, *BUSHES]
