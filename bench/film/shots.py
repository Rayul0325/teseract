"""What is played for the sample film, and how the camera sees it. Places are blocks, times are seconds of the shot, ticks are twentieths of a second.

The evening of a traveller: the lake, the ride home through the cherry grove, a look over the valley, the last meadow, the sun goes down, the fire, the night.
"""
import random

from film import place

VIDEO = {"width": 1920, "height": 1080, "fps": 60, "format": "mp4_h264", "bitrate_mbps": 30, "show_hud": False, "show_hand": False, "show_nametags": False, "audio": True, "game_music": False}



def air(seconds: float, *sounds: tuple) -> list[list]:
    """What is heard around: the game is nearly silent where nobody walks. All of it are sounds of the game, played in the world while it is recorded.
    Each is (sound, places, volume, seconds between two)."""
    dice, all_ = random.Random(place.SEED), []
    for sound, places, volume, every in sounds:
        t = dice.uniform(0, every / 2)
        while t < seconds:
            all_.append([round(t * 20), f"execute at @p run playsound {sound} ambient @a {dice.choice(places)} {volume} {dice.uniform(0.92, 1.08):.2f}"])
            t += every * dice.uniform(0.7, 1.3)
    return sorted(all_)


LEAVES, WATER, CRICKETS = "block.poplar_leaves.ambient", "block.water.ambient", "block.firefly_bush.idle"

AT_THE_FIRE = {"at": ["gamemode creative @p", "tp @p 1201.5 64 -371.5 0 10"],
               "set": [*place.ANIMALS, place.person("fisher", 1199.9, 63.5, -349.2, -20, 12, "fishing_rod"), place.person("keeper", 1199.5, 64, -367, -100, 14), *place.DRESS, place.horse(1203.4, 63, -377.5, 60, stays=True),
                       *place.sits("traveller", "@p", 1201.5, 64, -371.6, 0), *place.sits("keeper", "@e[tag=keeper,limit=1]", 1199.6, 64, -367, -100)], "settle": 12}

RECORDINGS = {
    "lake": {"at": ["gamemode spectator @p", "tp @p 1205 68 -320 180 10"], "set": place.AT_HOME, "settle": 12, "seconds": 14,
             "air": air(16, (WATER, ["1208 63 -318", "1201 63 -322", "1212 63 -328"], 1, 0.6), (LEAVES, ["1217 70 -322", "1214 68 -330", "1218 70 -314"], 1, 0.7), ("entity.sheep.ambient", ["1194 66 -380"], 4.5, 6), ("entity.fishing_bobber.splash", ["1201 63 -332"], 0.12, 5))},
    "ride": {"at": ["gamemode creative @p", "tp @p 1330.5 121 -592.5 90 0"], "set": [*place.DRESS, place.horse(1330.5, 121, -592.5, 90), "ride @p mount @e[tag=horse,limit=1]"], "settle": 3,
             "from": (1330, -593), "go": {"points": [[1294, -606], [1255, -630]], "turn": 4, "near": 2.5}, "seconds": 22,
             "air": air(45, (LEAVES, ["~5 ~4 ~-5", "~-6 ~4 ~3", "~-3 ~5 ~-7"], 1, 0.6), ("entity.bee.loop", ["~-6 ~1 ~-4", "~5 ~2 ~-6"], 0.14, 2.5), ("entity.horse.breathe", ["~ ~ ~"], 0.8, 3.5))},
    "meadow": {"at": ["gamemode creative @p", "tp @p 1160.5 70 -399.5 -90 0"], "set": [*place.AT_HOME, *place.DRESS, place.horse(1160.5, 70, -399.5, -90), "ride @p mount @e[tag=horse,limit=1]"], "settle": 6,
               "go": {"points": [[1172, -396], [1184, -390], [1195, -386], [1204, -385], [1213, -388], [1222, -391]], "turn": 4, "near": 3}, "seconds": 3,
               "air": air(25, (LEAVES, ["1190 66 -380", "1181 66 -378", "1187 67 -371"], 4, 0.6), (WATER, ["1187 63 -366"], 4, 1.2), ("entity.sheep.ambient", ["1194 65 -392"], 2, 3.5))},
    "evening": {**AT_THE_FIRE, "seconds": 100,
                # In the film it runs sixteen times as fast.
                "air": air(104, (CRICKETS, ["1212 63 -366", "1207 63 -363", "1204 63 -372"], 1, 7), (LEAVES, ["1210 65 -368"], 1, 12))},
    "night": {**AT_THE_FIRE, "seconds": 28,
              "air": air(32, (CRICKETS, ["1207 63 -367", "1196 63 -364", "1204 63 -361"], 1, 1.3), (CRICKETS, ["1212 63 -314", "1198 64 -318", "1207 64 -322"], 4, 0.8), (WATER, ["1206 63 -322", "1198 63 -328"], 4, 0.8), ("entity.frog.ambient", ["1190 63 -362", "1222 63 -350"], 4, 4))},
}


def eye(x: float, y: float, z: float, yaw: float, pitch: float) -> dict:
    return {"pos": [x, y, z], "yaw": yaw, "pitch": pitch}


SHOTS = {
    "1-lake": {"recording": "lake", "start": 20, "seconds": 6, "tracks": [
        ("camera", {}, [(0, eye(1207.5, 64.4, -312, -165, -5), "smooth"), (6, eye(1203.5, 65, -327.5, -167, -5), "smooth")]),
        ("fov", {}, [(0, 48, "hold")]),
        ("time_of_day", {}, [(0, 11650, "linear"), (6, 11700, "linear")])]},
    "2-grove": {"recording": "ride", "start": 255, "seconds": 4, "tracks": [
        # Beside and before the rider, who has the sun in the face, on a parallel way: the hand that holds the camera walks too.
        ("track_entity", {"target_uuid": "player", "anchor": "head", "follow_rotation": False}, [(0, {"offset": [-4.6, 0.7, -4.6]}, "smooth"), (4, {"offset": [-2.6, 0.7, -5.6]}, "smooth")]),
        ("camera", {}, [(0, eye(0, 0, 0, -53, 5), "smooth"), (4, eye(0, 0, 0, -32, 5), "smooth")]),
        ("camera_shake", {"seed": 7}, [(0, {"intensity": 0.6, "frequency": 0.7}, "linear"), (4, {"intensity": 0.6, "frequency": 0.7}, "linear")]),
        ("fov", {}, [(0, 48, "hold")]),
        ("time_of_day", {}, [(0, 11750, "linear"), (4, 11770, "linear")])]},
    "3-rim": {"recording": "ride", "start": 380, "seconds": 6, "tracks": [
        ("orbit", {"target_uuid": "player", "start_angle": 200}, [(0, {"radius": 6.5, "height": 0.6, "degrees_per_second": 12}, "smooth"), (6, {"radius": 7.5, "height": 1.0, "degrees_per_second": 12}, "smooth")]),
        ("fov", {}, [(0, 54, "hold")]),
        ("time_of_day", {}, [(0, 11960, "linear"), (6, 12010, "linear")])]},
    "4-meadow": {"recording": "meadow", "start": 84, "seconds": 5, "tracks": [
        ("camera", {}, [(0, eye(1185.5, 65, -374, -184, -7), "smooth"), (5, eye(1187.5, 65, -373.6, -143, -7), "smooth")]),
        ("fov", {}, [(0, 34, "hold")]),
        ("time_of_day", {}, [(0, 12050, "linear"), (5, 12080, "linear")])]},
    "5-sunset": {"recording": "evening", "start": 40, "seconds": 6.5, "tracks": [
        ("camera", {}, [(0, eye(1219, 65.6, -365.2, 92, 1), "smooth"), (6.5, eye(1209.5, 64.7, -366.2, 101, 0), "smooth")]),
        ("fov", {}, [(0, 48, "hold")]),
        ("timelapse", {}, [(0, 40, "linear"), (6.5, 1900, "linear")]),
        ("time_of_day", {}, [(0, 12090, "linear"), (6.5, 13500, "linear")])]},
    "6-fire": {"recording": "night", "start": 200, "seconds": 4.5, "tracks": [
        # From where the smoke goes up between the two and not before a face.
        ("camera", {}, [(0, eye(1206.3, 64.5, -364.4, 130, 1), "smooth"), (4.5, eye(1205.5, 64.4, -365.1, 130, 1), "smooth")]),
        ("fov", {}, [(0, 46, "hold")]),
        ("time_of_day", {}, [(0, 14500, "linear"), (4.5, 14550, "linear")])]},
    "7-night": {"recording": "night", "start": 340, "seconds": 7, "tracks": [
        ("camera", {}, [(0, eye(1204, 64.6, -327, -168, -4), "smooth"), (7, eye(1206.5, 71.5, -309, -165, -3), "smooth")]),
        ("fov", {}, [(0, 48, "hold")]),
        ("time_of_day", {}, [(0, 22930, "smooth"), (5, 23490, "smooth")])]},
}
