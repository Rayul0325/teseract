#!/usr/bin/env python3
"""The game that is recorded for the sample film: the finished mod file, installed as people do it (`gradlew runInstalled -Pbare`), without a window,
with the shader pack and a wide view, and the hand of bench/fps that makes worlds, runs commands and walks.

  player.py play --mod <mod .jar> --pack <shader pack> --shader-mods <sodium.jar> <iris.jar> [--view 32] [--plain] [--init <gradle script>] [--minutes 30]
        starts it and keeps it until `player.py stop`, or until the time is over
  player.py do '<order as JSON>' [<seconds to wait>]
  player.py stop

`film.py` uses the same class. Python 3.9, nothing else needed.
"""
from __future__ import annotations

import argparse
import json
import os
import shutil
import subprocess
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from accept.game import DATA, FOLDER, HOME, MOD, Hand
from lib import process

# 50 degrees, the calm lens of most of the film, also for looking around. Silent: other people sit beside the computer.
OPTIONS = "soundCategory_master:0.0\noverrideWidth:1920\noverrideHeight:1080\npauseOnLostFocus:false\nonboardAccessibility:false\nmaxFps:60\ninactivityFpsLimit:\"minimized\"\nenableVsync:false\nfov:-0.5\nbobView:false\ntutorialStep:none\nsimulationDistance:12\nentityDistanceScaling:2.0\nrenderDistance:{view}\n"
STOP = HOME / "stop"


class Player:
    def __init__(self, mod: Path, pack: Path, shader_mods: list[Path], view: int = 32, plain: bool = False, init: Path | None = None, ffmpeg: Path | None = None, memory_gb: int = 6):
        self.clock, self.output, self.view, self.ffmpeg, self.plain = FOLDER / "bench-clock.jsonl", HOME / "gradle.txt", view, ffmpeg, plain
        beside = os.pathsep.join(str(Path(one).resolve()) for one in [MOD / "build/bench/teseract-bench-clock.jar", *([] if plain else shader_mods)])
        words = ["-I", str(Path(__file__).resolve().parents[1] / "fps/clock.gradle"), *(["-I", str(init.resolve())] if init else []), "runInstalled", "-Pbare", f"-PmodFile={mod.resolve()}", "-Pshaders",
                 f"-PshaderModFiles={beside}", *([] if plain else [f"-PshaderPack={pack.resolve()}"]), "-Pwindowless", "--console=plain"]
        # A game with a wide view needs room. Its hidden games get their own limit from the core, which counts more than this.
        self.environment = {**os.environ, "SDL_VIDEO_DRIVER": "offscreen", "JAVA_TOOL_OPTIONS": f"-Xmx{memory_gb}g -XX:ActiveProcessorCount=8" + (" -XX:+IgnoreUnrecognizedVMOptions -XX:+UnlockDiagnosticVMOptions -XX:+AlwaysPreTouchStacks" if os.name == "nt" else "")}
        self.command = [*(["cmd", "/c", "gradlew.bat", "--offline"] if process.WINDOWS else ["./gradlew"]), *words]
        self.pid: int | None = None
        self.hand: Hand | None = None

    def start(self) -> "Player":
        FOLDER.mkdir(parents=True, exist_ok=True)
        DATA.mkdir(parents=True, exist_ok=True)
        for one in (self.clock, FOLDER / "bench-hand.jsonl", FOLDER / "bench-hand-said.jsonl", STOP):
            one.unlink(missing_ok=True)
        (FOLDER / "options.txt").write_text(OPTIONS.format(view=self.view), encoding="utf-8")
        settings = f"ffmpeg_path = {json.dumps(str(self.ffmpeg.resolve()))}\n" if self.ffmpeg else ""
        (DATA / "settings.toml").write_text(settings + "worker_memory_gb = 7\n\n[advanced]\nhttp_port = 0\nworker_idle_seconds = 40\n", encoding="utf-8")
        with self.output.open("wb") as output:
            self.gradle = subprocess.Popen(self.command, cwd=MOD, env=self.environment, stdin=subprocess.DEVNULL, stdout=output, stderr=subprocess.STDOUT)
        until = time.monotonic() + 420
        while time.monotonic() < until and self.gradle.poll() is None:
            lines = self.clock.read_text(encoding="utf-8").split("\n")[:-1] if self.clock.exists() else []
            if lines:
                last = json.loads(lines[-1])
                self.pid = last["pid"]
                if last["state"]["screen"] == "TitleScreen":
                    self.hand = Hand(FOLDER)
                    return self
            time.sleep(0.5)
        self.close()
        raise SystemExit("the game does not start:\n" + self.output.read_text(encoding="utf-8", errors="replace")[-3000:])

    def close(self) -> None:
        if self.pid and process.is_alive(self.pid):
            process.leave(self.pid, FOLDER)
        try:
            self.gradle.wait(60)
        except subprocess.TimeoutExpired:
            self.gradle.kill()


class Orders:
    """The same words for whoever has a hand in a running game."""

    def __init__(self, hand: Hand):
        self.hand = hand

    def run(self, *commands: str) -> list[str]:
        return self.hand.do("run", 60, commands=list(commands))["said"]

    def world(self, name: str, seed: int) -> None:
        self.hand.do("world", 60, name=name, seed=seed)
        time.sleep(3)
        until = time.monotonic() + 120
        while time.monotonic() < until:
            if self.hand.do("names", 60)["screen"] == "":
                return
            time.sleep(1)
        raise SystemExit("the world does not open")

    def land(self, seconds: float = 240, quiet: float = 6) -> dict:
        """Waits until no more land arrives."""
        until, last, since = time.monotonic() + seconds, -1, time.monotonic()
        while time.monotonic() < until:
            now = self.hand.do("land", 60)
            if now["chunks"] != last:
                last, since = now["chunks"], time.monotonic()
            elif time.monotonic() - since > quiet:
                return now
            time.sleep(1)
        return now


def options(parser: argparse.ArgumentParser) -> None:
    parser.add_argument("--mod", type=Path, required=True)
    parser.add_argument("--pack", type=Path, required=True)
    parser.add_argument("--shader-mods", type=Path, nargs=2, required=True)
    parser.add_argument("--view", type=int, default=32)
    parser.add_argument("--plain", action="store_true", help="without shaders, for looking around")
    parser.add_argument("--init", type=Path, help="one more script for Gradle")
    parser.add_argument("--ffmpeg", type=Path)


def of(args) -> Player:
    return Player(args.mod, args.pack, args.shader_mods, args.view, args.plain, args.init, args.ffmpeg)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    subs = parser.add_subparsers(dest="what", required=True)
    play = subs.add_parser("play")
    options(play)
    play.add_argument("--minutes", type=float, default=30)
    do = subs.add_parser("do")
    do.add_argument("order")
    do.add_argument("seconds", type=float, nargs="?", default=60)
    subs.add_parser("stop")
    args = parser.parse_args()
    if args.what == "stop":
        STOP.write_text("")
    elif args.what == "do":
        order = json.loads(args.order)
        print(json.dumps(Hand(FOLDER).do(order.pop("do"), args.seconds, **order), ensure_ascii=False))
    else:
        player = of(args)
        try:
            player.start()
            print("ready", player.pid, flush=True)
            until = time.monotonic() + args.minutes * 60
            while time.monotonic() < until and process.is_alive(player.pid) and not STOP.exists():
                time.sleep(1)
        finally:
            player.close()
        print("ended", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
