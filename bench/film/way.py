"""A way for a horse between trees: over ground that rises or falls one block at most, under branches that leave room, not close to a trunk."""
from __future__ import annotations

import heapq
import math


class Land:
    def __init__(self, hand, from_x: int, from_z: int, to_x: int, to_z: int):
        self.x, self.z, self.wide, self.deep = from_x, from_z, to_x - from_x + 1, to_z - from_z + 1
        said = hand.do("ground", 60, from_x=from_x, from_z=from_z, to_x=to_x, to_z=to_z)
        self.ground, self.room = said["ground"], said["free"]

    def height(self, x: int, z: int) -> int:
        column, row = x - self.x, z - self.z
        return self.ground[row * self.wide + column] if 0 <= column < self.wide and 0 <= row < self.deep else -999

    def free(self, x: int, z: int) -> bool:
        return self.height(x, z) > -999 and self.room[(z - self.z) * self.wide + x - self.x] >= 4

    def fits(self, x: int, z: int) -> bool:
        """Two blocks around are open, and no cliff is there."""
        here = self.height(x, z)
        return all(self.free(x + i, z + j) and abs(self.height(x + i, z + j) - here) <= (1 if abs(i) + abs(j) < 2 else 2) for i in range(-1, 2) for j in range(-1, 2))

    def way(self, start: tuple[int, int], end: tuple[int, int]) -> list[tuple[int, int]]:
        heap, cost, before = [(0.0, start)], {start: 0.0}, {}
        while heap:
            _, here = heapq.heappop(heap)
            if math.dist(here, end) < 2:
                road = [here]
                while road[-1] in before:
                    road.append(before[road[-1]])
                return road[::-1]
            for i in range(-1, 2):
                for j in range(-1, 2):
                    there = (here[0] + i, here[1] + j)
                    if there == here or not self.fits(*there):
                        continue
                    step = cost[here] + math.hypot(i, j) + 2 * abs(self.height(*there) - self.height(*here))
                    if step < cost.get(there, math.inf):
                        cost[there], before[there] = step, here
                        heapq.heappush(heap, (step + math.dist(there, end), there))
        raise SystemExit(f"no way from {start} to {end}")

    def smooth(self, start: tuple[int, int], end: tuple[int, int], every: int = 6) -> list[list[float]]:
        """Few points of it, each in the middle of its neighbours, for a rider who sees where the way goes."""
        road = self.way(start, end)
        mean = lambda i: [sum(one[k] for one in road[max(0, i - 3): i + 4]) / len(road[max(0, i - 3): i + 4]) + 0.5 for k in (0, 1)]
        return [mean(i) for i in range(every, len(road) - 1, every)] + [[road[-1][0] + 0.5, road[-1][1] + 0.5]]
