"""Was the user's game left alone while an AI worked? (spec 19, step 6)

Compares two stretches of time in which nobody touches the computer: first nothing happens, then the AI works. What
changes in both comes from the game itself. Seen from outside: windows, the front program, the mouse, sound and files.
From inside the game, by the frame clock (bench/fps): frames, screen, keys that would move the player, volume, settings.
"""
from __future__ import annotations

import hashlib
import json
import statistics
import threading
from pathlib import Path

from lib import desktop, measure, process

# The user's game may lose this much of its frames, as in the first row of spec 18. That is a choice of this check: spec 19 gives no number.
FRAMES_LOST_PERCENT = 5.0


class Watch(threading.Thread):
    """Looks at the desktop four times a second until `stop`."""

    def __init__(self, core_pid):
        super().__init__(daemon=True)
        self.core_pid, self.looks, self.hidden, self.loud = core_pid, [], set(), []
        self.over = threading.Event()

    def run(self) -> None:
        next_slow = 0.0
        for look in desktop.looks(0.25):
            self.looks.append(look)
            if look["at"] >= next_slow:
                next_slow = look["at"] + 2
                # A hidden game is started by the core.
                if pid := self.core_pid():
                    self.hidden |= process.started_by(pid)
                self.loud.append(desktop.with_sound())
            if self.over.is_set():
                return

    def stop(self) -> None:
        self.over.set()
        self.join(10)


def _fingerprint(content) -> str:
    whole = hashlib.sha256()
    while part := content.read(1 << 20):
        whole.update(part)
    return whole.hexdigest()


def files(folder: Path) -> dict[str, str]:
    """A fingerprint of every file. Of one that the game keeps locked, size and time."""
    found = {}
    for one in sorted(folder.rglob("*")):
        if one.is_symlink() or not one.is_file():
            continue
        name = one.relative_to(folder).as_posix()
        try:
            with one.open("rb") as content:
                found[name] = _fingerprint(content)
        except FileNotFoundError:
            continue
        except OSError:
            state = one.stat()
            found[name] = f"{state.st_size} {state.st_mtime_ns}"
    return found


def changes(before: dict, after: dict) -> set[str]:
    return {name for name in before.keys() | after.keys() if before.get(name) != after.get(name)}


def clock_lines(file: Path, since: float, until: float) -> list[dict]:
    lines = [json.loads(line) for line in file.read_text(encoding="utf-8").split("\n")[:-1]]
    return [one for one in lines if since <= one["at"] - one["seconds"] and one["at"] <= until]


def in_open_world(name: str, open_world: str) -> bool:
    return name.startswith(f"saves/{open_world}/")


def judge(calm: list[dict], busy: list[dict], hidden: set[int], loud: list, clock_calm: list[dict], clock_busy: list[dict], changed_calm: set[str], changed_busy: set[str], open_world: str) -> dict:
    """`calm` and `busy` are looks at the desktop. Every part has its own verdict and what it saw."""
    parts: dict[str, dict] = {}

    def part(name: str, fine: bool | None, **seen) -> None:
        parts[name] = {"verdict": measure.UNDECIDED if fine is None else measure.PASS if fine else measure.FAIL, **seen}

    # Somebody at the mouse would spoil the comparison. The system counts input by itself, whoever makes it.
    start = calm[0]["at"] if calm else 0
    touched = [round(look["at"] - start, 1) for look in calm + busy if look["at"] - look["input_ago"] > start + 0.5]
    places = {tuple(look["mouse"]) for look in calm + busy}
    part("input", not touched and len(places) == 1, times_of_input_s=touched[:5], places_of_the_mouse=len(places))
    shown = max((look["windows"].get(str(pid), 0) for look in busy for pid in hidden), default=0)
    part("window", shown == 0 if hidden else None, programs_of_the_core=len(hidden), windows_of_them_seen=shown)
    fronts = {look["front"] for look in calm + busy}
    part("focus", len(fronts) == 1 and not fronts & hidden, front_programs=len(fronts))
    known = [one for one in loud if one is not None]
    part("speakers", all(not one & hidden for one in known) if known and hidden else None, times_asked=len(known))
    if clock_calm and clock_busy:
        states = [json.dumps(one["state"], sort_keys=True) for one in clock_calm + clock_busy]
        part("game_itself", len(set(states)) == 1, states=sorted(set(states))[:4])
        before, during = (statistics.median(one["frames"] / one["seconds"] for one in lines) for lines in (clock_calm, clock_busy))
        slow_before, slow_during = (statistics.median(one["slow_ms"] for one in lines) for lines in (clock_calm, clock_busy))
        lost = 100 * (1 - during / before)
        enough = min(len(clock_calm), len(clock_busy)) >= 30
        part("frames", lost <= FRAMES_LOST_PERCENT if enough else None, fps_before=round(before, 1), fps_during=round(during, 1), lost_percent=round(lost, 2), slowest_of_100_ms=[round(slow_before, 2), round(slow_during, 2)], longest_ms=[round(max(one["longest_ms"] for one in lines), 1) for lines in (clock_calm, clock_busy)])
    else:
        part("game_itself", None, why="the frame clock is not in the game")
        part("frames", None, why="the frame clock is not in the game")
    # The game saves its open world by itself, and writes its log. Everything else has to stay.
    own = {name for name in changed_busy if in_open_world(name, open_world) or name.startswith("logs/") or name == "bench-clock.jsonl"}
    strange = sorted(changed_busy - own - changed_calm)
    part("files", not strange, changed=strange[:10], changed_by_the_game_itself=len(own))
    return {**parts, "verdict": measure.worst([one["verdict"] for one in parts.values()])}


