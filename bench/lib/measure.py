"""Shared by the measurements (spec 18): statistics without outside packages, and the two lines of output.

Every measuring script prints one line of JSON and one plain line in Korean for the owner.
"""
from __future__ import annotations

import json
import math
import os
import platform
import statistics
import sys
import time
from typing import Sequence

# "undecided": chance could still explain it, or there were too few rounds.
PASS, FAIL, UNDECIDED, NOT_MEASURED = "pass", "fail", "undecided", "not_measured"
PLAIN_WORD = {PASS: "넘음", FAIL: "못 넘음", UNDECIDED: "판정 못 함(더 재야 함)", NOT_MEASURED: "못 쟀음"}
SURE = 0.95
# Below this many rounds no interval reaches 95 %, however clear the numbers look.
LEAST_ROUNDS = 6


def _binomial_cdf(n: int, k: int) -> float:
    """P(X <= k) for X ~ Binomial(n, 1/2)."""
    return sum(math.comb(n, i) for i in range(0, min(k, n) + 1)) / 2**n


def median_interval(values: Sequence[float]) -> dict:
    """An interval for the true median that assumes nothing about the shape of the data.

    It reaches from the k-th smallest to the k-th largest value, with the largest k that still misses the true median in
    at most 5 % of all cases. With fewer than six values even k = 1 misses it more often; `coverage` says how sure it is.
    """
    ordered = sorted(values)
    n = len(ordered)
    if n == 0:
        raise ValueError("no values")
    k = 1
    while k + 1 <= n // 2 and 2 * _binomial_cdf(n, k) <= 1 - SURE:
        k += 1
    coverage = 1 - 2 * _binomial_cdf(n, k - 1)
    return {"median": round(statistics.median(ordered), 4), "low": round(ordered[k - 1], 4), "high": round(ordered[n - k], 4), "coverage": round(coverage, 4), "n": n}


def decide_at_most(limit: float, interval: dict) -> str:
    """The goal is "not above limit". Decided only when the whole interval is on one side and sure enough."""
    if interval["coverage"] < SURE:
        return UNDECIDED
    if interval["high"] <= limit:
        return PASS
    return FAIL if interval["low"] > limit else UNDECIDED


def worst(verdicts: Sequence[str]) -> str:
    """Of several goals that all have to be reached."""
    return next((one for one in (FAIL, NOT_MEASURED, UNDECIDED) if one in verdicts), PASS if verdicts else NOT_MEASURED)


def load() -> float | None:
    """How busy the computer is (last minute). Windows does not have this number."""
    return round(os.getloadavg()[0], 2) if hasattr(os, "getloadavg") else None


def conditions(**more) -> dict:
    """Where and when it was measured, so that a number is never found without its conditions."""
    computer = os.environ.get("TESERACT_BENCH_HOST") or platform.node()
    return {"computer": computer, "system": f"{platform.system()} {platform.release()} {platform.machine()}", "load": load(), "date": time.strftime("%Y-%m-%dT%H:%M:%S%z"), **more}


def emit(result: dict, plain: str) -> int:
    """Line one: JSON. Line two: the same in plain Korean. Gives the exit code: 0 reached, 1 missed, 3 not known."""
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    print(json.dumps(result, ensure_ascii=False, separators=(",", ":")))
    print(plain, flush=True)
    return {PASS: 0, FAIL: 1}.get(result["verdict"], 3)
