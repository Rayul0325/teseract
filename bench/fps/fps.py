#!/usr/bin/env python3
"""Row 1 of spec 18: what recording costs a player, against a game without the mod.

  1. in mod/fabric-26.4:  gradlew -I ../../bench/fps/clock.gradle benchLaunch
  2. fps/fps.py --launch mod/fabric-26.4/build/bench/launch.json --mod <the finished mod .jar> --program <teseract> --work <new folder>

One round starts the game twice, once without Teseract and once with it and recording; which comes first changes from
round to round. Both games do the same (fps/src): the same new world, 150 animals, 1280x720, 12 chunks, no limit of
frames, a player who turns slowly. After 40 seconds of warming up, the frames of 40 seconds are counted. Fabric API is in
both games, since players of any mod have it.

Chance: the interval for the median loss over all rounds has to be on one side of 5 %. `--same` puts Teseract and the
recording into both games; what is left is chance alone. 10 rounds take about 45 minutes. It needs a screen that is signed
in and a quiet computer (a load below 4). Do it with both ways of drawing: --graphics vulkan, --graphics opengl.

A limit: if something other than the game holds the frames back, both games run into it and look the same, whatever the
recording costs. Then this says so and gives no percentage, see `limit_of`. Only a loss that is too large even so counts.

RecordBench in the mod (`gradlew runRecordBench`) compares recording with not recording inside one game that has the
mod. That is much finer and good for finding causes, but it cannot see what the mod costs by just being there.
"""
from __future__ import annotations

import argparse
import json
import os
import shutil
import statistics
import subprocess
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from lib import measure, process
from lib.core import Core

LIMIT_PERCENT, WARM_UP, COUNTED = 5.0, 40, 40
OPTIONS = 'soundCategory_master:0.0\nonboardAccessibility:false\npauseOnLostFocus:false\nrenderDistance:12\nsimulationDistance:8\nenableVsync:false\nmaxFps:260\ninactivityFpsLimit:"minimized"\n'


# In a window, macOS takes no more than about so many pictures in a second from a game with Vulkan, without any limit in the
# game (seen on 2026-12-28). Close below it, some of the frames are held back already.
KNOWN_LIMITS = {("darwin", "vulkan"): 300.0}
CLOSE = 0.93
# Rounds that nothing holds back differ: with OpenGL their middle half was 1.6 to 7.7 % wide, at the limit 0.3 to 0.9 %.
ALIKE_PERCENT, ROUNDS_TO_TELL = 1.0, 4


def limit_of(rounds: list[dict], graphics: str, system: str = sys.platform) -> float | None:
    """The frame rate at which something else than the game seems to hold it back, or None. A computer that is as steady as
    that by itself is taken for one, too: then nothing is known, which is better than a wrong number."""
    fps = [one["without"]["fps"] for one in rounds]
    usual = statistics.median(fps)
    known = KNOWN_LIMITS.get((system, graphics))
    if known and usual >= CLOSE * known:
        return known
    if len(fps) < ROUNDS_TO_TELL:
        return None
    low, _, high = statistics.quantiles(fps, n=4)
    return round(usual, 1) if 100 * (high - low) / usual < ALIKE_PERCENT else None


def report(rounds: list[dict], graphics: str, same: bool, conditions: dict, system: str = sys.platform) -> tuple[dict, str]:
    """What the rounds say: as JSON, and in plain words."""
    loss = measure.median_interval([100 * (1 - one["with"]["fps"] / one["without"]["fps"]) for one in rounds])
    without, with_ = (round(measure.median_interval([one[kind]["fps"] for one in rounds])["median"], 1) for kind in ("without", "with"))
    slow = {kind: round(measure.median_interval([one[kind]["slow_ms"] for one in rounds])["median"], 2) for kind in ("without", "with")}
    verdict, limit = measure.decide_at_most(LIMIT_PERCENT, loss), limit_of(rounds, graphics, system)
    # Without the limit the game without the mod would be faster still, so the real loss is not smaller than this one.
    if limit and verdict != measure.FAIL:
        verdict = measure.NOT_MEASURED
    result = {"what": "chance_of_fps" if same else "fps_while_recording", "loss_percent": loss, "limit_percent": LIMIT_PERCENT, "held_back_at_fps": limit, "fps_without": without, "fps_with": with_, "slowest_of_100_frames_ms": slow, "rounds": len(rounds), "verdict": verdict, "conditions": conditions}
    plain = f"{'같은 게임끼리 견준 우연' if same else '녹화 중 FPS'}({graphics}): 모드 없이 {without}, 녹화하며 {with_}. "
    if limit and verdict != measure.FAIL:
        return result, plain + f"{limit:g}fps쯤에서 게임 밖의 무엇에 걸린 것으로 보여, 얼마나 떨어지는지 알 수 없음: {measure.PLAIN_WORD[verdict]}"
    return result, plain + f"{'적어도 ' if limit else ''}{loss['median']}% 떨어짐({loss['low']}~{loss['high']}%, 목표 5% 이하): {measure.PLAIN_WORD[verdict]}"


def command(launch: dict, folder: Path, graphics: str, core: Core | None) -> list[str]:
    """As Loom starts the game while the mod is being built."""
    words, game, section = ["-Xmx3G", "--enable-native-access=ALL-UNNAMED", "-Dteseract.bench.play=true"], [], ""
    if sys.platform == "darwin":
        words.append("-XstartOnFirstThread")
    for line in Path(launch["config"]).read_text(encoding="utf-8").splitlines():
        if line.strip() and not line[0].isspace():
            section = line.strip()
        elif section.endswith("Args") and line.strip():
            game.append(line.strip())
        elif section.endswith("Properties") and line.strip():
            words.append("-D" + line.strip())
    paths = [launch["clock"], *launch["game"]]
    if core:
        words += [f"-Dteseract.data={core.data}", f"-Dteseract.core.command={core.program}"]
        if len(launch["teseract"]) > 1:
            # Tells the loader that these folders are one mod. It takes the place of the one that Loom wrote down.
            words.append("-Dfabric.classPathGroups=" + os.pathsep.join(launch["teseract"]))
        paths = [*launch["teseract"], *paths]
    words += ["-cp", os.pathsep.join(paths), "net.fabricmc.loader.impl.launch.knot.KnotClient", *game]
    return words + ["--version", "26.4.1", "--gameDir", str(folder), "--accessToken", "none", "--offlineDeveloperMode", "--graphicsBackend", graphics.upper(), "--width", "1280", "--height", "720"]


def seconds_of(file: Path) -> list[dict]:
    if not file.exists():
        return []
    # The last line may still be on its way.
    return [json.loads(line) for line in file.read_text(encoding="utf-8").split("\n")[:-1]]


def play(launch: dict, folder: Path, graphics: str, core: Core | None, warm_up: float = WARM_UP, count: float = COUNTED) -> dict:
    """One game from its start to its end. With a core it records while the frames are counted."""
    shutil.rmtree(folder, ignore_errors=True)
    folder.mkdir(parents=True)
    (folder / "options.txt").write_text(OPTIONS, encoding="utf-8")
    # The list of files is too long for a command line on Windows.
    words = folder / "args.txt"
    words.write_text("\n".join('"' + one.replace("\\", "\\\\") + '"' for one in command(launch, folder, graphics, core)), encoding="utf-8")
    clock = folder / "bench-clock.jsonl"
    if core:
        core("settings_get")
    with (folder / "output.txt").open("wb") as output:
        game = subprocess.Popen([launch["java"], f"@{words}"], cwd=folder, stdin=subprocess.DEVNULL, stdout=output, stderr=subprocess.STDOUT)

    def until(played: float, seconds: float) -> None:
        end = time.monotonic() + seconds
        while not (lines := seconds_of(clock)) or lines[-1]["played"] < played:
            if game.poll() is not None or time.monotonic() > end:
                raise SystemExit(f"the game does not play, see {folder / 'output.txt'}")
            time.sleep(0.5)

    try:
        until(warm_up, warm_up + 240)
        if core:
            recording = core("recording_start", name="bench")["recording_id"]
        until(warm_up + 2 + count, count + 60)
        counted = [one for one in seconds_of(clock) if warm_up + 2 < one["played"] <= warm_up + 2 + count]
        if core:
            core("recording_stop")
            # The core may still write the end of it.
            deadline = time.monotonic() + 30
            while (info := core("recording_info", recording_id=recording))["state"] != "finished" and time.monotonic() < deadline:
                time.sleep(0.2)
            if info["duration_ticks"] < count * 20 * 0.9:
                raise SystemExit(f"only {info['duration_ticks']} ticks were recorded in {count} s, so the game does not play in real time")
    finally:
        process.leave(game.pid, folder, lambda: game.poll() is None)
        game.wait()
        if core and (pid := core.pid()) and process.is_alive(pid):
            process.end_core(pid)
    log = (folder / "output.txt").read_text(encoding="utf-8", errors="replace")
    if f"using graphics backend {graphics}" not in log.lower():
        raise SystemExit(f"the game does not draw with {graphics}, see {folder / 'output.txt'}")
    return {"fps": sum(one["frames"] for one in counted) / sum(one["seconds"] for one in counted), "slow_ms": sum(one["slow_ms"] for one in counted) / len(counted)}


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--launch", type=Path, required=True)
    parser.add_argument("--program", type=Path, required=True)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--graphics", choices=("vulkan", "opengl"), default="vulkan")
    parser.add_argument("--rounds", type=int, default=10)
    parser.add_argument("--same", action="store_true")
    parser.add_argument("--mod", type=Path, help="the finished mod file. Without it, what was just compiled")
    parser.add_argument("--warm-up", type=float, default=WARM_UP)
    parser.add_argument("--count", type=float, default=COUNTED)
    args = parser.parse_args()
    launch, work = json.loads(args.launch.read_text(encoding="utf-8")), args.work.resolve()
    if work.exists():
        raise SystemExit(f"{work} is there already")
    if args.mod:
        launch["teseract"] = [str(args.mod.resolve())]
    conditions = measure.conditions(graphics=args.graphics, warm_up_s=args.warm_up, counted_s=args.count, mod=args.mod.name if args.mod else "compiled", size="1280x720", chunks=12)
    rounds = []
    for number in range(args.rounds):
        took = {}
        for kind in ("without", "with") if number % 2 == 0 else ("with", "without"):
            data = work / f"{number}-{kind}-data"
            core = None
            if kind == "with" or args.same:
                data.mkdir(parents=True)
                (data / "settings.toml").write_text("[advanced]\nhttp_port = 0\n", encoding="utf-8")
                core = Core(args.program, data)
            took[kind] = play(launch, work / f"{number}-{kind}", args.graphics, core, args.warm_up, args.count)
        rounds.append(took)
        with (work / "rounds.jsonl").open("a", encoding="utf-8") as file:
            file.write(json.dumps(took) + "\n")
        print(f"{number + 1}/{args.rounds}: {took['without']['fps']:.1f} {took['with']['fps']:.1f} fps, load {measure.load()}", file=sys.stderr, flush=True)
    return measure.emit(*report(rounds, args.graphics, args.same, conditions))


if __name__ == "__main__":
    raise SystemExit(main())
