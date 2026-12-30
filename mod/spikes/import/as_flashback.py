#!/usr/bin/env python3
"""Throw-away: a stand-in laid out as Flashback lays out its files, to try whether a file without a login can be translated. as_flashback.py <in.mcpr> <out.zip>
The registry data is whole, as in the real ones; there is no login and no end of the configuration, land lies apart, and creatures move beside the packets."""
import json
import struct
import sys
import zipfile

import feed
import look
from fill import Fill
from wire import ids, small, unsmall, word

NAMES = ["next_tick", "game_packet", "configuration_packet", "create_local_player", "move_entities", "level_chunk_cached"]
with zipfile.ZipFile(sys.argv[1]) as file:
    about = json.loads(file.read("metaData.json"))
    version = feed.NAMES[about["protocol"]]
    numbers, fill, land, ticks, snapshot, stream, selfs = ids(version), Fill(version), [], 0, b"", b"", None
    play, conf = numbers["play"]["clientbound"], numbers["configuration"]["clientbound"]
    leave = {play[n] for n in ("set_chunk_cache_center", "forget_level_chunk", "player_position", "ticking_state", "ticking_step", "bundle_delimiter")}

    def action(name, data=b""):
        global snapshot, stream
        one = small(NAMES.index(name)) + struct.pack(">i", len(data)) + data
        if ticks == 0:
            snapshot += one
        else:
            stream += one

    for kind, what, data in feed.steps(file):
        if kind == "tick":
            if ticks == 0 and not land:
                continue
            if ticks == 0:
                who = bytes.fromhex("f3d28cb072253cb1baeb2dadd2be89ae")
                action("create_local_player", who + struct.pack(">dddfff", 0.5, 100, -7.5, 0, 0, 0) + struct.pack(">ddd", 0, 0, 0) + who + word("Tester") + small(0) + small(1))
            ticks += 1
            action("next_tick")
            continue
        number, at = unsmall(data)
        if what == "configuration":
            if number == conf["finish_configuration"] or number == conf["select_known_packs"]:
                continue
            action("configuration_packet", fill(data) if number == conf["registry_data"] else data)
        elif what == "play" and number not in leave:
            if number == play["level_chunk_with_light"]:
                land.append(data)
                action("level_chunk_cached", small(len(land) - 1))
            else:
                action("game_packet", data)
with zipfile.ZipFile(sys.argv[2], "w", zipfile.ZIP_DEFLATED) as out:
    out.writestr("metadata.json", json.dumps({"uuid": "00000000-0000-4000-8000-000000000002", "name": "stand-in", "version_string": version, "world_name": "world", "data_version": 0, "protocol_version": about["protocol"], "total_ticks": ticks, "chunks": {"c0.flashback": {"duration": ticks, "forcePlaySnapshot": False}}}))
    head = bytes.fromhex("d780e884") + small(len(NAMES)) + b"".join(word("flashback:action/" + name) for name in NAMES)
    out.writestr("c0.flashback", head + struct.pack(">i", len(snapshot)) + snapshot + stream)
    out.writestr("level_chunk_caches/0", b"".join(struct.pack(">i", len(one)) + one for one in land))
print(version, ticks, "ticks", len(land), "pieces of land")
