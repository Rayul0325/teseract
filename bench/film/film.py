#!/usr/bin/env python3
"""The sample film: what Teseract can do, made only with its commands, as an AI would do it for somebody.

  film.py record [<recording>...]          in the running game (`player.py play`): builds the place, plays every part and records it
  film.py stills <folder> [<shot>...]      pictures of every shot, from its beginning to its end
  film.py film <film.mp4> [<shot>...]      the shots as videos of Teseract, put behind each other with ffmpeg

The place is in `place.py`, the shots are in `shots.py`.
"""
from __future__ import annotations

import argparse
import json
import subprocess
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from accept.game import DATA, FOLDER, HOME, Hand
from film import place, shots
from film.player import Orders
from film.way import Land
from lib import process
from lib.core import Core

KNOWN = HOME / "film.json"


def core() -> Core:
    return Core(DATA / "bin" / ("teseract.exe" if process.WINDOWS else "teseract"), DATA, "director")


def roomy(tools: Core) -> Core:
    """A hidden game with the usual 4 GB runs out of memory with land of 32 chunks around: it ends and begins again, and a picture takes three minutes."""
    if tools("settings_get")["worker_memory_gb"] != 7:
        tools("settings_set", key="worker_memory_gb", value=7)
    return tools


def known() -> dict:
    return json.loads(KNOWN.read_text(encoding="utf-8")) if KNOWN.exists() else {}


def record(names: list[str]) -> None:
    orders, tools = Orders(Hand(FOLDER)), core()
    if orders.hand.do("names", 60)["screen"] == "TitleScreen":
        orders.world(place.WORLD, place.SEED)
    orders.run(*place.RULES)
    # No arms and no bars in the pictures are asked for in the scenes; here only the land counts.
    orders.run("gamemode spectator @p", "tp @p 1205 80 -345 180 10")
    orders.land()
    for command, said in zip(place.BUILD, orders.run(*place.BUILD)):
        if "error" in said.lower() or "HERE" in said or "Unknown" in said:
            raise SystemExit(f"{command}: {said}")
    for name in names or list(shots.RECORDINGS):
        part = shots.RECORDINGS[name]
        orders.run(*place.CLEAR)
        orders.run(*part.get("at", ()))
        print(name, orders.land(), flush=True)
        for command in part["set"]:
            for said in orders.run(command):
                if "HERE" in said or "nknown" in said or "Invalid" in said or "nable" in said:
                    raise SystemExit(f"{command}: {said}")
        if "go" in part:
            way = part["go"]["points"]
            if "from" in part:
                # Between the trees, as they really stand there.
                xs, zs = zip(part["from"], *way)
                land = Land(orders.hand, int(min(xs)) - 12, int(min(zs)) - 12, int(max(xs)) + 12, int(max(zs)) + 12)
                way = [point for start, end in zip([part["from"], *way], way) for point in land.smooth(tuple(start), tuple(end))]
                print([[round(one) for one in point] for point in way])
        time.sleep(part.get("settle", 4))
        orders.hand.do("later", commands=part.get("air", []))
        started = tools("recording_start", name=f"film {name}")
        if "go" in part:
            time.sleep(part.get("before", 1))
            print(orders.hand.do("go", 120, **{**part["go"], "points": way})["why"], flush=True)
        time.sleep(part["seconds"])
        tools("recording_stop")
        of = started.get("recording_id") or started.get("id")
        until = time.monotonic() + 120
        while tools("recording_info", recording_id=of)["state"] != "finished":
            if time.monotonic() > until:
                raise SystemExit("the recording is not saved")
            time.sleep(0.5)
        info = tools("recording_info", recording_id=of)
        KNOWN.write_text(json.dumps({**known(), name: of}), encoding="utf-8")
        print(name, of, info["duration_ticks"], "ticks", flush=True)


def targets(tools: Core, recording: str, tick: int) -> dict[str, str]:
    """Who can be followed: the traveller, who recorded, and the horse."""
    here = tools("summary_at", recording_id=recording, tick=tick)["entities"]
    found = {}
    for one in here:
        found.setdefault(one["kind"].split(":")[-1], one["uuid"])
    return found


def scene(tools: Core, name: str, more: float = 0) -> str:
    """Makes the scene of a shot anew from its description. `more` seconds behind its end are for the sound, which goes on a little below the next shot."""
    shot = shots.SHOTS[name]
    recording = known()[shot["recording"]]
    made = tools("scene_create", recording_id=recording, name=name, start_tick=shot.get("start", 0))["id"]
    tools("turn_take", scene_id=made)
    who = targets(tools, recording, shot.get("start", 0))
    for kind, settings, keys in shot["tracks"]:
        settings = {key: who[value] if key == "target_uuid" else value for key, value in settings.items()}
        track = tools("track_add", scene_id=made, kind=kind, **({"settings": settings} if settings else {}))["track_id"]
        tools("keyframes_set_bulk", scene_id=made, keyframes=[{"track_id": track, "t": t, "value": value, "interpolation": how} for t, value, how in keys])
    tools("scene_set_range", scene_id=made, in_point=0, out_point=shot["seconds"] + more)
    tools("turn_release", scene_id=made)
    return made


def small(ffmpeg: str, picture: Path, to: Path, width: int) -> None:
    subprocess.run([ffmpeg, "-v", "error", "-y", "-i", str(picture), "-vf", f"scale={width}:-2:flags=area", "-q:v", "3", str(to)], check=True, stdin=subprocess.DEVNULL, timeout=60)


def stills(folder: Path, names: list[str], many: int, width: int, ffmpeg: str, at: list[float]) -> None:
    folder.mkdir(parents=True, exist_ok=True)
    tools = roomy(core())
    for name in names or list(shots.SHOTS):
        since, seconds = time.monotonic(), shots.SHOTS[name]["seconds"]
        moments = at or [round(seconds * i / (many - 1) - (0.02 if i == many - 1 else 0), 3) for i in range(many)]
        made = scene(tools, name)
        answer = tools("preview_frames", scene_id=made, t=",".join(map(str, moments)), width=1920, height=1080, out=folder / "big")
        for moment, one in zip(moments, answer["items"]):
            small(ffmpeg, Path(one["path"]), folder / f"{name}-{moment:05.2f}.jpg", width)
        print(name, f"{time.monotonic() - since:.0f} s", answer.get("warnings", ""), flush=True)


def export(tools: Core, names: list[str], settings: dict, more: float, folder: Path) -> None:
    folder.mkdir(parents=True, exist_ok=True)
    jobs = tools("export_start", scene_ids=[scene(tools, name, more) for name in names], settings=settings)["items"]
    for name, one in zip(names, jobs):
        since = time.monotonic()
        if "job_id" not in one:
            raise SystemExit(f"{name}: {one}")
        done = tools.wait_job(one["job_id"], ("done", "failed", "cancelled"), 1800)
        while done["state"] == "failed" and done["error"]["error"] == "not_enough_memory" and time.monotonic() - since < 1800:
            # Others work on this computer too.
            time.sleep(20)
            tools("export_resume", job_id=one["job_id"])
            done = tools.wait_job(one["job_id"], ("done", "failed", "cancelled"), 1800)
        if done["state"] != "done":
            raise SystemExit(f"{name}: {done}")
        Path(done["output_paths"][0]).replace(folder / f"{name}.mp4")
        print(name, done["frames_done"], "pictures,", f"{time.monotonic() - since:.0f} s", done.get("warnings", ""), flush=True)


def film(to: Path, names: list[str], ffmpeg: str) -> None:
    tools, names = roomy(core()), names or list(shots.SHOTS)
    export(tools, names, shots.VIDEO, 0, to.parent / "parts")
    export(tools, names, {**shots.VIDEO, "width": 320, "height": 180, "fps": 20}, OVER, to.parent / "sound")
    join(to, ffmpeg)


# Seconds that the sound of a shot goes on while that of the next one comes.
OVER = 0.6


def join(to: Path, ffmpeg: str) -> None:
    """Behind each other. The pictures stay bit for bit what Teseract made; only the sound of two neighbours overlaps for a moment."""
    names, pictures = list(shots.SHOTS), to.with_suffix(".txt")
    pictures.write_text("".join(f"file '{(to.parent / 'parts' / f'{name}.mp4').resolve().as_posix()}'\n" for name in names), encoding="utf-8")
    words, chain, at = [], "", 0.0
    for i, name in enumerate(names):
        seconds, last = shots.SHOTS[name]["seconds"], i == len(names) - 1
        words += ["-i", str(to.parent / "sound" / f"{name}.mp4")]
        # The film ends softly.
        end = f"afade=t=out:st={seconds - 1.5}:d=1.5" if last else f"afade=t=out:st={seconds}:d={OVER}"
        chain += f"[{i + 1}:a]atrim=0:{seconds + (0 if last else OVER)},afade=t=in:d={OVER},{end},adelay={round(at * 1000)}:all=1[a{i}];"
        at += seconds
    chain += "".join(f"[a{i}]" for i in range(len(names))) + f"amix=inputs={len(names)}:normalize=0:duration=longest,apad=whole_dur={at},atrim=0:{at}[a]"
    subprocess.run([ffmpeg, "-v", "error", "-y", "-f", "concat", "-safe", "0", "-i", str(pictures), *words, "-filter_complex", chain, "-map", "0:v", "-map", "[a]", "-c:v", "copy", "-c:a", "aac", "-b:a", "256k", "-movflags", "+faststart", str(to)], check=True, stdin=subprocess.DEVNULL, timeout=300)
    print(to, to.stat().st_size, "bytes")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    subs = parser.add_subparsers(dest="what", required=True)
    recorded, looked, made = subs.add_parser("record"), subs.add_parser("stills"), subs.add_parser("film")
    recorded.add_argument("names", nargs="*")
    looked.add_argument("folder", type=Path)
    looked.add_argument("--many", type=int, default=4)
    looked.add_argument("--width", type=int, default=960)
    looked.add_argument("--at", type=float, nargs="*", default=[])
    made.add_argument("file", type=Path)
    made.add_argument("--join", action="store_true", help="only put the parts behind each other that are there")
    for one in (looked, made):
        one.add_argument("--ffmpeg", required=True)
        one.add_argument("--shots", nargs="*", default=[])
    args = parser.parse_args()
    if args.what == "record":
        record(args.names)
    elif args.what == "stills":
        stills(args.folder, args.shots, args.many, args.width, args.ffmpeg, args.at)
    elif args.join:
        join(args.file, args.ffmpeg)
    else:
        film(args.file, args.shots, args.ffmpeg)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
