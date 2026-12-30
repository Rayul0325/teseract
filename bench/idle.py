#!/usr/bin/env python3
"""Row 5 of spec 18: what the core costs while it has nothing to do, and how fast it starts.

  idle.py <teseract program> [--rounds 10] [--seconds 20]

Every round begins with no core: the time from calling `teseract settings_get` to its answer is the start, because that
is what somebody waits for. Then nobody uses the core; after three seconds its processor time is measured, and its memory
at the end. In a folder of its own, so the user's core is left alone. The interval for the median over all rounds tells
chance from a real miss. 10 rounds take 4 minutes. The computer should have nothing else to do.

core/crates/teseract/tests/weight.rs measures the same and also a core with 500 scenes, but needs cargo, and on Windows
PowerShell. This one needs only the finished program.
"""
from __future__ import annotations

import argparse
import sys
import tempfile
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from lib import measure, process
from lib.core import Core

MEMORY_MB, PROCESSOR_PERCENT, START_SECONDS = 50.0, 1.0, 1.0


def one_round(core: Core, seconds: float) -> tuple[float, float, float]:
    begun = time.perf_counter()
    core("settings_get")
    start = time.perf_counter() - begun
    pid = core.pid()
    try:
        time.sleep(3)
        _, before = process.weight(pid)
        begun = time.perf_counter()
        time.sleep(seconds)
        memory, after = process.weight(pid)
        return memory, (after - before) / (time.perf_counter() - begun) * 100, start
    finally:
        process.end(pid)
        while process.is_alive(pid):
            time.sleep(0.01)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("program", type=Path)
    parser.add_argument("--rounds", type=int, default=10)
    parser.add_argument("--seconds", type=float, default=20)
    args = parser.parse_args()
    conditions = measure.conditions(program_mb=round(args.program.stat().st_size / 1e6, 2), seconds=args.seconds)
    with tempfile.TemporaryDirectory(prefix="tsr") as folder:
        data = Path(folder) / "data"
        data.mkdir()
        # Any free port, so that a core of the user keeps its own.
        (data / "settings.toml").write_text("[advanced]\nhttp_port = 0\n", encoding="utf-8")
        core = Core(args.program, data)
        rounds = [one_round(core, args.seconds) for _ in range(args.rounds)]
    parts = {}
    for name, limit, values in zip(("memory_mb", "processor_percent", "start_seconds"), (MEMORY_MB, PROCESSOR_PERCENT, START_SECONDS), zip(*rounds)):
        interval = measure.median_interval(values)
        parts[name] = {"limit": limit, **interval, "worst": round(max(values), 4), "verdict": measure.decide_at_most(limit, interval)}
    verdict = measure.worst([part["verdict"] for part in parts.values()])
    plain = f"쉬는 코어: 메모리 {parts['memory_mb']['median']}MB(목표 50 이하), CPU {parts['processor_percent']['median']}%(1 미만), 켜지는 데 {parts['start_seconds']['median']}초(1 이내): {measure.PLAIN_WORD[verdict]}"
    return measure.emit({"what": "idle_core", **parts, "verdict": verdict, "conditions": conditions}, plain)


if __name__ == "__main__":
    raise SystemExit(main())
