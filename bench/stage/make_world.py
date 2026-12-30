#!/usr/bin/env python3
"""Makes the world with the stage, and checks it in a real Minecraft server without a screen.

  make_world.py --server <minecraft-server.jar> --java <java> --folder <new folder> --i-agreed-to-the-eula

The world is <folder>/world afterwards; copy it into `saves` of a game. The server listens on 127.0.0.1 only. The last
option says that the owner of this computer has agreed to https://aka.ms/MinecraftEULA. For Teseract that was said on
2026-12-24, for local servers on the test computers only.
"""
from __future__ import annotations

import argparse
import queue
import subprocess
import sys
import threading
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from lib import measure, stage
from stage import make_pack

SETTINGS = "server-ip=127.0.0.1\nserver-port=47911\nonline-mode=false\nlevel-type=minecraft\\:flat\nlevel-seed=20261224\ngenerate-structures=false\nspawn-protection=0\nview-distance=6\nmax-tick-time=-1\npause-when-empty-seconds=-1\ngamemode=creative\n"


class Server:
    def __init__(self, java: str, jar: Path, folder: Path):
        self.lines: queue.Queue[str] = queue.Queue()
        self.all: list[str] = []
        self.process = subprocess.Popen([java, "-Xmx1G", "-XX:ActiveProcessorCount=4", "-jar", str(jar), "--nogui"], cwd=folder, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace")
        threading.Thread(target=self._read, daemon=True).start()

    def _read(self) -> None:
        for line in self.process.stdout:
            self.all.append(line.rstrip())
            self.lines.put(line.rstrip())

    def say(self, command: str) -> None:
        self.process.stdin.write(command + "\n")
        self.process.stdin.flush()

    def wait(self, text: str, seconds: float) -> str:
        until = time.monotonic() + seconds
        while (left := until - time.monotonic()) > 0:
            try:
                line = self.lines.get(timeout=min(left, 1))
            except queue.Empty:
                if self.process.poll() is not None:
                    break
                continue
            if text in line:
                return line
        raise SystemExit("in vain: " + text + "\n" + "\n".join(self.all[-30:]))


def is_block(server: Server, place: tuple[int, int, int], kind: str) -> bool:
    server.say(f"execute if block {place[0]} {place[1]} {place[2]} minecraft:{kind}")
    return "passed" in server.wait("Test ", 20)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--server", type=Path, required=True)
    parser.add_argument("--java", default="java")
    parser.add_argument("--folder", type=Path, required=True)
    parser.add_argument("--ordinary", action="store_true", help="land as in any new world instead of the stage, always the same")
    parser.add_argument("--i-agreed-to-the-eula", action="store_true", required=True)
    args = parser.parse_args()
    folder = args.folder.resolve()
    if folder.exists():
        raise SystemExit(f"{folder} is there already")
    if not args.ordinary:
        make_pack.write(folder / "world/datapacks/stage")
    folder.mkdir(parents=True, exist_ok=True)
    (folder / "eula.txt").write_text("eula=true\n")
    (folder / "server.properties").write_text(SETTINGS.replace("minecraft\\:flat", "minecraft\\:normal").replace("generate-structures=false", "generate-structures=true") if args.ordinary else SETTINGS)
    server = Server(args.java, args.server.resolve(), folder)
    wrong: list[str] = []
    try:
        server.wait("Done (", 300)
        if args.ordinary:
            server.say("stop")
            server.process.wait(120)
            print(f"{folder / 'world'}: made")
            return 0
        # The room is built two seconds after the start. Then the time stands still for the look.
        time.sleep(8)
        server.say("tick freeze")
        time.sleep(1)
        server.say("scoreboard players get #t stage")
        tick = int(server.wait("#t has ", 20).split("#t has ")[1].split()[0])
        if not 20 < tick < 400:
            wrong.append(f"the clock says {tick}")
        for wall in stage.WALLS:
            for along, y, color in stage.SQUARES:
                if not all(is_block(server, stage.block(wall, along + i, y + i), f"{color}_concrete") for i in (0, 1)):
                    wrong.append(f"{color} on the {wall} wall")
            white = [is_block(server, stage.block(wall, number - 8, stage.CLOCK_Y), "white_concrete") for number in range(16)]
            if stage.read_cells(white) != tick:
                wrong.append(f"the clock on the {wall} wall reads {stage.read_cells(white)} instead of {tick}")
        server.say("execute if entity @e[tag=stage]")
        if "Count: 5" not in server.wait("Test ", 20):
            wrong.append("the animals")
        server.say("tick unfreeze")
        wrong += [line for line in server.all if "Failed to load function" in line or "Couldn't parse" in line or "Couldn't load" in line]
        server.say("stop")
        server.process.wait(60)
    finally:
        if server.process.poll() is None:
            server.process.kill()
    verdict = measure.FAIL if wrong else measure.PASS
    return measure.emit({"what": "stage", "verdict": verdict, "wrong": wrong, "clock": tick, "world": str(folder / "world"), "conditions": measure.conditions()}, f"시험 무대: {'잘못된 것 ' + str(len(wrong)) + '개' if wrong else '월드에 제대로 섰음'} (시계 {tick}틱)")


if __name__ == "__main__":
    raise SystemExit(main())
