"""A clock that goes on only when somebody sleeps. With it a test takes no time and comes out the same on a computer that is
busy with other things. Put it in the place of the `time` module of the code that is tested."""
from __future__ import annotations

from typing import Callable


class Clock:
    def __init__(self, now: float = 1_000_000.0):
        self.now = now
        self.plans: list[tuple[float, Callable[[], None]]] = []

    def time(self) -> float:
        return self.now

    monotonic = perf_counter = time

    def at(self, seconds: float, what: Callable[[], None]) -> None:
        """Does this so many seconds from now, while somebody sleeps."""
        self.plans.append((self.now + seconds, what))
        self.plans.sort(key=lambda plan: plan[0])

    def sleep(self, seconds: float) -> None:
        until = self.now + seconds
        while self.plans and self.plans[0][0] <= until:
            self.now, what = self.plans.pop(0)
            what()
        self.now = until
