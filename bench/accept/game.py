#!/usr/bin/env python3
"""The user's game for the last check: the finished mod file, installed as people do it (`gradlew runInstalled -Pbare`), with
the frame clock of bench/fps beside it, in the world of the stage. And a hand that presses its keys and buttons.

  game.py --mod <mod .jar> --world <folder> [--pack <shader pack> --shader-mods <sodium.jar> <iris.jar>] [--windowless] -- <orders>

starts the game, does the orders and ends it. An order is `key:key.keyboard.f6`, `click:<name>`, `at:<x>,<y>` in the picture, `names`, `picture:<file>`
`walk:<seconds>` or
`wait:<seconds>`. On a Mac it has to run on the desktop (`remote.sh gui`). Without a screen: --windowless, only Vulkan.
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
from lib import process

MOD = Path(__file__).resolve().parents[2] / "mod/fabric-26.4"
HOME = MOD / "build/run/설치 시험"
FOLDER, DATA = HOME / "마크 폴더", HOME / "테서렉트 folder"
# `runInstalled -Pbare` opens a world of this name.
WORLD = "New World"
# As somebody plays, but silent: other people sit beside these computers. Without `inactivityFpsLimit` the game draws only 30 frames a
# second as soon as nobody has touched it for a minute, and step 6 would not notice much.
OPTIONS = "soundCategory_master:0.0\noverrideWidth:1280\noverrideHeight:720\npauseOnLostFocus:false\nonboardAccessibility:false\nmaxFps:60\ninactivityFpsLimit:\"minimized\"\nenableVsync:false\nrenderDistance:8\nsimulationDistance:5\n"


class HandError(Exception):
    pass


class GameError(Exception):
    pass


class Hand:
    """Writes orders for the hand in the bench mod and waits for its answers."""

    def __init__(self, folder: Path):
        self.orders, self.said = folder / "bench-hand.jsonl", folder / "bench-hand-said.jsonl"
        self.number = len(self.orders.read_text(encoding="utf-8").splitlines()) if self.orders.exists() else 0

    def do(self, what: str, patience: float = 20, **more) -> dict:
        self.number += 1
        with self.orders.open("a", encoding="utf-8", newline="\n") as file:
            file.write(json.dumps({"id": self.number, "do": what, **more}, ensure_ascii=False) + "\n")
        until = time.monotonic() + patience
        while time.monotonic() < until:
            for line in self.said.read_text(encoding="utf-8").split("\n")[:-1] if self.said.exists() else []:
                answer = json.loads(line)
                if answer["id"] == self.number:
                    if answer["result"] != "done":
                        raise HandError(f"{what} {more}: {answer['result']} {answer.get('why')}")
                    return answer
            time.sleep(0.05)
        raise HandError(f"{what} {more}: no answer")

    def names(self) -> list[str]:
        return self.do("names")["names"]

    def wait_for(self, name: str, seconds: float = 60) -> str:
        """Waits until something with this name, or with this end of a name, can be clicked. Gives the whole name."""
        until, seen = time.monotonic() + seconds, []
        while time.monotonic() < until:
            seen = self.names()
            if found := [one for one in seen if one == name or one.endswith("/" + name)]:
                return found[0]
            time.sleep(0.3)
        raise HandError(f"{name} does not come. There are {seen}")

    def click(self, name: str, seconds: float = 60) -> dict:
        return self.do("click", spot=self.wait_for(name, seconds))


class Game:
    """One start of the installed game. `with Game(...) as game:` ends exactly this one afterwards."""

    def __init__(self, mod: Path, world: Path | None, pack: Path | None = None, shader_mods: list[Path] = (), windowless: bool = False, ffmpeg: Path | None = None):
        self.clock, self.output, self.world, self.ffmpeg = FOLDER / "bench-clock.jsonl", HOME / "gradle.txt", world, ffmpeg
        clock = MOD / "build/bench/teseract-bench-clock.jar"
        # The option for the shader mods takes any mod.
        beside = os.pathsep.join(str(Path(one).resolve()) for one in [clock, *shader_mods])
        words = ["-I", str(Path(__file__).resolve().parents[1] / "fps/clock.gradle"), "runInstalled", f"-Pbare={WORLD}", f"-PmodFile={mod.resolve()}", "-Pshaders", f"-PshaderModFiles={beside}", "--console=plain"]
        if pack:
            words.append(f"-PshaderPack={pack.resolve()}")
        self.environment = dict(os.environ)
        if windowless:
            words.append("-Pwindowless")
            self.environment["SDL_VIDEO_DRIVER"] = "offscreen"
        self.command = [*(["cmd", "/c", "gradlew.bat", "--offline"] if process.WINDOWS else ["./gradlew"]), *words]

    def start(self) -> None:
        for one in (self.clock, FOLDER / "bench-hand.jsonl", FOLDER / "bench-hand-said.jsonl", FOLDER / process.QUIT):
            one.unlink(missing_ok=True)
        FOLDER.mkdir(parents=True, exist_ok=True)
        DATA.mkdir(parents=True, exist_ok=True)
        (FOLDER / "options.txt").write_text(OPTIONS, encoding="utf-8")
        settings = f"ffmpeg_path = {json.dumps(str(self.ffmpeg.resolve()))}\n" if self.ffmpeg else ""
        # Any free port, and hidden games that close soon, so that a change of the shader pack does not take five minutes.
        (DATA / "settings.toml").write_text(settings + "\n[advanced]\nhttp_port = 0\nworker_idle_seconds = 45\n", encoding="utf-8")
        if self.world:
            shutil.rmtree(FOLDER / "saves" / WORLD, ignore_errors=True)
            shutil.copytree(self.world, FOLDER / "saves" / WORLD, ignore=shutil.ignore_patterns("session.lock"))
        with self.output.open("wb") as output:
            self.gradle = subprocess.Popen(self.command, cwd=MOD, env=self.environment, stdin=subprocess.DEVNULL, stdout=output, stderr=subprocess.STDOUT)
        self.pid: int | None = None
        until, stuck = time.monotonic() + 420, 0
        while stuck < 40:
            lines = self.lines()
            if lines:
                self.pid = lines[-1]["pid"]
                if lines[-1]["state"]["in_world"]:
                    return
                # On the way into the world, no screen but those of loading stays for long.
                stuck = stuck + 1 if lines[-1]["state"]["screen"] in ("DisconnectedScreen", "TitleScreen") else 0
            if self.gradle.poll() is not None or time.monotonic() > until:
                break
            time.sleep(0.5)
        raise GameError(f"the game does not come into its world: {lines[-1]['state'] if lines else 'it never drew a picture'}\n" + self.output.read_text(encoding="utf-8", errors="replace")[-1500:])

    def lines(self) -> list[dict]:
        return [json.loads(line) for line in self.clock.read_text(encoding="utf-8").split("\n")[:-1]] if self.clock.exists() else []

    def __enter__(self) -> "Game":
        try:
            try:
                self.start()
            except GameError:
                # The very first time Gradle empties the folder of the game before it starts it, and the world is gone.
                if (FOLDER / "saves" / WORLD).exists():
                    raise
                self.close()
                self.start()
            # The land around, and the room of the stage, which is built two seconds after the start of the world.
            time.sleep(15)
        except BaseException:
            self.close()
            raise
        self.hand = Hand(FOLDER)
        return self

    def __exit__(self, *_) -> None:
        self.close()

    def close(self) -> None:
        if self.pid and process.is_alive(self.pid):
            process.leave(self.pid, FOLDER)
        # Gradle notices that its game is gone. It is the client that ends then, not the daemon that others use too.
        try:
            self.gradle.wait(60)
        except subprocess.TimeoutExpired:
            self.gradle.kill()
        try:
            core = json.loads((DATA / "endpoint.json").read_text(encoding="utf-8"))["pid"]
        except (OSError, ValueError):
            return
        if process.is_alive(core):
            process.end_core(core)


def options(parser: argparse.ArgumentParser, required: bool = True) -> None:
    parser.add_argument("--mod", type=Path, required=required, help="the finished mod file")
    parser.add_argument("--world", type=Path, help="a world with the stage, copied into the game. Without it, that of the last time")
    parser.add_argument("--pack", type=Path)
    parser.add_argument("--shader-mods", type=Path, nargs="*", default=[])
    parser.add_argument("--windowless", action="store_true")
    parser.add_argument("--ffmpeg", type=Path)


def of(args) -> Game:
    return Game(args.mod, args.world, args.pack, args.shader_mods, args.windowless, args.ffmpeg)


def obey(game: Game, order: str) -> None:
    what, _, value = order.partition(":")
    said: object = ""
    try:
        if what == "wait":
            time.sleep(float(value))
        elif what == "click":
            game.hand.click(value, 10)
        elif what in ("at", "right"):
            said = game.hand.do("click", at=[float(one) for one in value.split(",")], button=3 if what == "right" else 1)
        elif what == "system":
            # `system:key.keyboard.a+1024` is Command and A.
            name, _, more = value.partition("+")
            said = game.hand.do("key", name=name, system=int(more or 0))
        elif what == "save":
            said = game.hand.do("save", file=str(Path(value).resolve()))
        elif what == "type":
            said = game.hand.do("type", text=value)
        elif what == "window":
            said = game.hand.do("picture", file=str(Path(value).resolve()), shown=True)
        elif what == "walk":
            said = game.hand.do("walk", float(value) + 30, seconds=float(value))
        else:
            said = game.hand.do(what, **({"name": value} if what == "key" else {"file": str(Path(value).resolve())} if what == "picture" else {}))
    except HandError as error:
        said = f"FAILED {error}"
    print(order, json.dumps(said, ensure_ascii=False), flush=True)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    options(parser)
    parser.add_argument("--listen", type=Path, help="goes on with the lines that somebody writes into this file, until there is none for 100 seconds")
    parser.add_argument("orders", nargs="*")
    args = parser.parse_args()
    if args.listen:
        args.listen.write_text("", encoding="utf-8")
    with of(args) as game:
        print("in the world:", json.dumps(game.lines()[-1]), flush=True)
        for order in args.orders:
            obey(game, order)
        done, last = 0, time.monotonic()
        while args.listen and time.monotonic() < last + 100 and process.is_alive(game.pid):
            for order in args.listen.read_text(encoding="utf-8").split("\n")[done:-1]:
                done, last = done + 1, time.monotonic()
                obey(game, order)
            time.sleep(0.2)
        print("at the end:", json.dumps(game.lines()[-1]), flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
