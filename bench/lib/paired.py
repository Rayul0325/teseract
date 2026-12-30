"""Rounds of two things, "ours" and "theirs", that take turns, so that whatever else the computer does lands on both.

A results file holds one JSON object per line: {"round": 1, "kind": "ours", "value": 12.3}. "ours2" is a second run of
ours in the same round. It only shows how far apart two identical runs land.
"""
from __future__ import annotations

import json
import statistics
from pathlib import Path

from . import measure

KINDS = ("ours", "theirs", "ours2")


def append(path: Path, round_: int, kind: str, value: float, **more) -> None:
    if kind not in KINDS or value <= 0:
        raise ValueError(f"{kind} {value}")
    if path.exists() and kind in load(path).get(round_, {}):
        raise ValueError(f"round {round_} already has {kind}: a second try needs a round of its own, so that nobody picks the nicer one")
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("a", encoding="utf-8") as file:
        file.write(json.dumps({"round": round_, "kind": kind, "value": value, **more}, ensure_ascii=False) + "\n")


def load(path: Path) -> dict[int, dict[str, float]]:
    rounds: dict[int, dict[str, float]] = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if line.strip():
            row = json.loads(line)
            rounds.setdefault(int(row["round"]), {})[row["kind"]] = float(row["value"])
    return rounds


def report(rounds: dict[int, dict[str, float]]) -> dict:
    """The goal: ours is not larger than theirs. Decided on ours / theirs of each whole round."""
    whole = [row for _, row in sorted(rounds.items()) if "ours" in row and "theirs" in row]
    result: dict = {"rounds": len(whole), "unfinished_rounds": len(rounds) - len(whole)}
    if not whole:
        return {**result, "verdict": measure.NOT_MEASURED}
    interval = measure.median_interval([row["ours"] / row["theirs"] for row in whole])
    result.update(ours_median=statistics.median(row["ours"] for row in whole), theirs_median=statistics.median(row["theirs"] for row in whole), ratio=interval)
    twice = [abs(row["ours2"] / row["ours"] - 1) for row in whole if "ours2" in row]
    if twice:
        result["same_thing_twice_differs_by"] = {"median": round(statistics.median(twice), 4), "most": round(max(twice), 4), "n": len(twice)}
    return {**result, "verdict": measure.decide_at_most(1.0, interval)}
