#!/usr/bin/env python3
"""The short film at the top of the readme: a hand records a ride, opens it, sets two keyframes, plays them and exports the video. Everything on it is the
finished mod as people get it, without shaders, in the place of the sample film. The mouse is ours, because no real one is touched.

  readme.py film --mod <file> --ffmpeg <file> --lang ko_kr --out <folder>    starts the game and films; pictures and `marks.json` are in the folder
  readme.py ride --mod <file> --ffmpeg <file> --out <folder>                 only the ride, to look for the two places of the camera with previews
  readme.py cut --ffmpeg <file> --out <folder> --name first-video.ko         makes the .mp4 and the .webp of it
"""
from __future__ import annotations

import argparse
import json
import shutil
import subprocess
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from accept import game as games
from accept.game import DATA, FOLDER, Game, GameError, Hand
from film import place
from film.player import Orders

FPS = 20
EVENING = 12250
# Into the evening sun, past the hut, with the lake behind it.
RIDE = {"at": ["gamemode creative @p", "execute positioned 1226 0 -392 positioned over motion_blocking_no_leaves run tp @p ~ ~ ~ 90 0"],
        "set": [*place.AT_HOME, *place.DRESS, "execute positioned 1226 0 -392 positioned over motion_blocking_no_leaves run " + place.horse("~", "~", "~", 90), "ride @p mount @e[tag=horse,limit=1]"],
        "go": {"points": [[1213, -388], [1204, -385], [1195, -386], [1184, -390], [1172, -396]], "turn": 4, "near": 3}}
LEAVE = ("Leave and watch", "나가고 보기")
# In the pictures one reads where videos go. Somebody's own folder would have their name in it.
VIDEOS = Path("/Users/Shared/Movies/Teseract")
# The two places of the camera: x, y, z of the eye, yaw, pitch. Found with previews.
FROM, TO = (1229, 66.6, -394, 80, 2), (1195, 72.5, -398.5, 28, 12)
# What stands below the picture, never on it: nobody should take it for a part of the mod.
WORDS = {
    "en_us": {"ride": "1  Record: F7", "open": "2  Open: F6", "first": "3  Fly there, press C", "second": "3  Another moment, fly there, press C", "play": "4  Play: Space", "plays": "4  Play: Space", "export": "5  Export", "draws": "5  Export", "made": "The finished video"},
    "ko_kr": {"ride": "1  녹화: F7", "open": "2  열기: F6", "first": "3  날아가서 C", "second": "3  다른 순간으로, 날아가서 C", "play": "4  재생: 스페이스", "plays": "4  재생: 스페이스", "export": "5  내보내기", "draws": "5  내보내기", "made": "완성된 영상"},
}
# Of the finished video, so many seconds at the beginning and at the end.
BEFORE, AFTER = 2, 7
# How fast each part is shown. What is not here is left out.
SPEED = {"ride": 3, "open": 2.5, "first": 1.6, "second": 1.8, "play": 1.5, "plays": 1.5, "export": 2, "draws": 6}


class Title(Game):
    """As `Game`, but it stays at the title screen, and in the language that is asked for."""

    def __init__(self, mod: Path, ffmpeg: Path, language: str):
        super().__init__(mod, None, ffmpeg=ffmpeg)
        self.command = ["-Pbare" if word.startswith("-Pbare=") else word for word in self.command] + ["-Pplayer=Rider"]
        self.language = language

    def start(self) -> None:
        for one in (self.clock, FOLDER / "bench-hand.jsonl", FOLDER / "bench-hand-said.jsonl"):
            one.unlink(missing_ok=True)
        FOLDER.mkdir(parents=True, exist_ok=True)
        DATA.mkdir(parents=True, exist_ok=True)
        VIDEOS.mkdir(parents=True, exist_ok=True)
        (FOLDER / "options.txt").write_text(games.OPTIONS.replace("renderDistance:8", "renderDistance:16") + f"lang:{self.language}\ntutorialStep:none\n", encoding="utf-8")
        (DATA / "settings.toml").write_text(f"ffmpeg_path = {json.dumps(str(self.ffmpeg.resolve()))}\nexports_dir = {json.dumps(str(VIDEOS))}\n\n[advanced]\nhttp_port = 0\n", encoding="utf-8")
        with self.output.open("wb") as output:
            self.gradle = subprocess.Popen(self.command, cwd=games.MOD, env=self.environment, stdin=subprocess.DEVNULL, stdout=output, stderr=subprocess.STDOUT)
        self.pid = None
        until = time.monotonic() + 420
        while time.monotonic() < until and self.gradle.poll() is None:
            lines = self.lines()
            if lines:
                self.pid = lines[-1]["pid"]
                if lines[-1]["state"]["screen"] == "TitleScreen":
                    return
            time.sleep(0.5)
        raise GameError("the game does not come to its title:\n" + self.output.read_text(encoding="utf-8", errors="replace")[-1500:])


def recordings() -> set[str]:
    return {one.name for one in (DATA / "recordings").iterdir()} if (DATA / "recordings").exists() else set()


def film(mod: Path, ffmpeg: Path, language: str, out: Path, only_ride: bool = False) -> None:
    # Nothing of an earlier film may be in the lists.
    shutil.rmtree(DATA, ignore_errors=True)
    if VIDEOS.exists():
        raise SystemExit(f"{VIDEOS} is there already, and it may be somebody's")
    try:
        play(mod, ffmpeg, language, out, only_ride)
    finally:
        shutil.rmtree(VIDEOS, ignore_errors=True)


def play(mod: Path, ffmpeg: Path, language: str, out: Path, only_ride: bool) -> None:
    marks: list[tuple[str, float]] = []
    pictures = (out / "pictures").resolve()
    with Title(mod, ffmpeg, language) as game:
        hand, orders = game.hand, Orders(game.hand)
        orders.world(place.WORLD, place.SEED)
        orders.run(*place.RULES)
        orders.run("gamemode spectator @p", "tp @p 1205 80 -345 180 10", f"time set {EVENING}")
        orders.land()
        for command, said in zip(place.BUILD, orders.run(*place.BUILD)):
            if "error" in said.lower() or "HERE" in said or "Unknown" in said:
                raise SystemExit(f"{command}: {said}")
        orders.run(*place.CLEAR, *RIDE["at"])
        orders.land()
        for command in RIDE["set"]:
            for said in orders.run(command):
                if "HERE" in said or "nknown" in said or "Invalid" in said:
                    raise SystemExit(f"{command}: {said}")
        time.sleep(6)
        before, began = recordings(), time.monotonic()
        hand.do("film", folder=str(pictures), fps=FPS)

        def mark(name: str) -> None:
            marks.append((name, round(time.monotonic() - began, 2)))

        def key(name: str) -> None:
            hand.do("key", name=f"key.keyboard.{name}")

        def click(spot: str, seconds: float = 0.6) -> None:
            whole = hand.wait_for(spot)
            hand.do("move", spot=whole, seconds=seconds)
            time.sleep(0.25)
            hand.do("click", spot=whole)

        mark("ride")
        time.sleep(0.6)
        key("f7")
        time.sleep(0.2)
        hand.do("go", 120, **RIDE["go"])
        time.sleep(1)
        key("f7")
        time.sleep(1.5)
        new = (recordings() - before).pop()
        if only_ride:
            hand.do("film", 120)
            time.sleep(3)
            print("recording", new, flush=True)
            return
        mark("open")
        key("f6")
        click(new)
        time.sleep(0.8)
        click("open")
        time.sleep(1)
        for word in LEAVE:
            if f"button {word}" in hand.names():
                click(f"button {word}")
        mark("loads")
        hand.wait_for("ruler", 60)
        time.sleep(3)
        mark("first")
        left, top, width, height = hand.do("where", spot=hand.wait_for("ruler"))["place"]
        # The middle of the picture, between the panels at the sides and above the timeline.
        middle, high = left + width * 0.4, top * 0.52

        def fly(to: tuple) -> None:
            hand.do("move", to=[middle, high], seconds=0.5)
            print(hand.do("fly", 60, hold=[middle, high], to=to[:3], yaw=to[3], pitch=to[4])["why"], flush=True)

        fly(FROM)
        time.sleep(0.5)
        click("put")
        time.sleep(1.2)
        mark("second")
        hand.do("move", to=[left + width * 0.54, top + height / 2], seconds=0.8)
        hand.do("click", at=[left + width * 0.54, top + height / 2])
        time.sleep(1)
        fly(TO)
        time.sleep(0.5)
        click("put")
        time.sleep(1.2)
        mark("play")
        hand.do("move", to=[left, top + height / 2], seconds=0.7)
        hand.do("click", at=[left + 1, top + height / 2])
        # After a jump back the land is put together anew. That wait is left out, like the one for the world.
        mark("lands")
        time.sleep(2)
        mark("plays")
        time.sleep(0.3)
        key("space")
        time.sleep(6.6)
        mark("export")
        click("video")
        time.sleep(1.5)
        click("start", 0.9)
        time.sleep(1)
        mark("draws")
        until = time.monotonic() + 240
        while time.monotonic() < until and not [one for one in VIDEOS.glob("*.mp4") if one.stat().st_size > 1000]:
            time.sleep(0.5)
        mark("end")
        time.sleep(3)
        hand.do("picture", file=str((out / "done.png").resolve()), shown=True)
        print(hand.do("film", 120)["why"], flush=True)
        # The finished video closes the film.
        shutil.copyfile(max(VIDEOS.glob("*.mp4"), key=lambda one: one.stat().st_mtime), out / "made.mp4")
        (out / "marks.json").write_text(json.dumps(marks), encoding="utf-8")
    for one, (name, at) in enumerate(marks[:-1]):
        print(name, f"{marks[one + 1][1] - at:.1f} s,", f"shown in {(marks[one + 1][1] - at) / SPEED[name]:.1f} s" if name in SPEED else "left out")


def cut(ffmpeg: Path, out: Path, name: str, language: str, font: Path, width: int, quality: int) -> None:
    """Pictures that the game did not deliver in time are the ones before, shown longer."""
    marks = json.loads((out / "marks.json").read_text(encoding="utf-8"))
    there = sorted((out / "pictures").glob("*.png"), key=lambda one: int(one.stem))
    made = ["-i", str(out / "made.mp4")]
    # Each part with its input, its words and what is done to its time.
    parts = [(["-t", str(BEFORE), *made], "made", 1)]
    for (part, begins), (_, ends) in zip(marks, marks[1:]):
        inside = [one for one in there if begins * FPS <= int(one.stem) < ends * FPS]
        if part not in SPEED or not inside:
            continue
        lines = ["ffconcat version 1.0"]
        for one, after in zip(inside, [int(next_.stem) for next_ in inside[1:]] + [round(ends * FPS)]):
            lines += [f"file '{one.resolve()}'", f"duration {(after - int(one.stem)) / FPS:.4f}"]
        listed = out / f"cut-{part}.txt"
        listed.write_text("\n".join(lines) + "\n", encoding="utf-8")
        parts.append((["-f", "concat", "-safe", "0", "-i", str(listed)], part, SPEED[part]))
    parts.append((["-t", str(AFTER), *made], "made", 1))

    def make(fps: int, wide: int, *how: str) -> None:
        high, band = wide * 9 // 16 // 2 * 2, wide * 6 // 100 // 2 * 2
        graph = ""
        for i, (_, part, speed) in enumerate(parts):
            words = out / f"words-{part}.txt"
            words.write_text(WORDS[language][part], encoding="utf-8")
            graph += (f"[{i}:v]setpts=PTS/{speed},fps={fps},scale={wide}:{high}:flags=area,setsar=1,format=yuv420p,pad={wide}:{high + band}:0:0:0x18181b,"
                      f"drawtext=fontfile='{font}':textfile='{words}':fontcolor=white:fontsize={band * 6 // 10}:x=(w-text_w)/2:y={high}+({band}-text_h)/2[p{i}];")
        graph += "".join(f"[p{i}]" for i in range(len(parts))) + f"concat=n={len(parts)}:v=1[all]"
        source = [word for one, _, _ in parts for word in one]
        subprocess.run([str(ffmpeg), "-v", "error", "-y", *source, "-filter_complex", graph, "-map", "[all]", "-an", "-map_metadata", "-1", *how], check=True, stdin=subprocess.DEVNULL)

    make(30, 1280, "-c:v", "libx264", "-preset", "slow", "-crf", "26", "-movflags", "+faststart", str(out / f"{name}.mp4"))
    make(6, width, "-c:v", "libwebp", "-loop", "0", "-quality", str(quality), "-compression_level", "6", str(out / f"{name}.webp"))
    if more := kinds_in(out / f"{name}.webp") - {"VP8X", "ANIM", "ANMF", "ALPH", "VP8 ", "VP8L"}:
        raise SystemExit(f"the moving picture has more in it than pictures: {more}")
    for end in ("mp4", "webp"):
        print(f"{name}.{end}", f"{(out / f'{name}.{end}').stat().st_size / 1e6:.2f} MB")


def kinds_in(file: Path) -> set[str]:
    """The kinds of parts in a WebP, also of those in its single pictures. Notes about the camera, the computer or colors would be parts of their own."""
    whole, kinds = file.read_bytes(), set()

    def walk(at: int, end: int) -> None:
        while at + 8 <= end:
            kind, size = whole[at:at + 4].decode("latin1"), int.from_bytes(whole[at + 4:at + 8], "little")
            kinds.add(kind)
            if kind == "ANMF":
                walk(at + 8 + 16, at + 8 + size)
            at += 8 + size + size % 2

    walk(12, len(whole))
    return kinds


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("what", choices=("ride", "film", "cut"))
    parser.add_argument("--mod", type=Path)
    parser.add_argument("--ffmpeg", type=Path, required=True)
    parser.add_argument("--lang", default="en_us")
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--name", default="first-video")
    parser.add_argument("--font", type=Path, default=Path("/System/Library/Fonts/AppleSDGothicNeo.ttc"), help="for the line below the picture")
    parser.add_argument("--width", type=int, default=720)
    parser.add_argument("--quality", type=int, default=35)
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    if args.what in ("ride", "film"):
        film(args.mod, args.ffmpeg, args.lang, args.out, args.what == "ride")
    else:
        cut(args.ffmpeg, args.out, args.name, args.lang, args.font, args.width, args.quality)


if __name__ == "__main__":
    main()
