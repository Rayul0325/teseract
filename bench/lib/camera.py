"""The camera data JSON (spec 13), and where a point of the world is in the picture (spec 6.5)."""
from __future__ import annotations

import json
import math
from pathlib import Path


def read(path: Path) -> dict:
    data = json.loads(Path(path).read_text(encoding="utf-8"))
    if data.get("format") != "teseract.camera.v1" or data.get("coordinate_system") != "minecraft" or data.get("fov_axis") != "vertical":
        raise ValueError(f"{path} is not camera data of Teseract")
    if len(data["frames"]) != data["frame_count"] or any(one["frame"] != i for i, one in enumerate(data["frames"])):
        raise ValueError(f"{path}: the frames are not complete")
    return data


class View:
    """One frame of the camera data."""

    def __init__(self, frame: dict, width: int, height: int):
        yaw, pitch, roll = (math.radians(frame[name]) for name in ("yaw", "pitch", "roll"))
        self.pos = frame["pos"]
        self.ahead = (-math.sin(yaw) * math.cos(pitch), -math.sin(pitch), math.cos(yaw) * math.cos(pitch))
        right = (-math.cos(yaw), 0.0, -math.sin(yaw))
        a = self.ahead
        up = (right[1] * a[2] - right[2] * a[1], right[2] * a[0] - right[0] * a[2], right[0] * a[1] - right[1] * a[0])
        # Clockwise, seen from behind: the top of the camera goes to the right.
        self.up = tuple(math.cos(roll) * u + math.sin(roll) * r for u, r in zip(up, right))
        self.right = tuple(math.cos(roll) * r - math.sin(roll) * u for u, r in zip(up, right))
        self.zoom = height / 2 / math.tan(math.radians(frame["fov"]) / 2)
        self.width, self.height = width, height

    def pixel(self, point) -> tuple[float, float] | None:
        """From the top left corner of the picture. None if it is behind the camera or almost beside it."""
        to = [p - q for p, q in zip(point, self.pos)]
        depth = sum(x * y for x, y in zip(to, self.ahead))
        if depth < 0.1:
            return None
        return (self.width / 2 + self.zoom * sum(x * y for x, y in zip(to, self.right)) / depth, self.height / 2 - self.zoom * sum(x * y for x, y in zip(to, self.up)) / depth)

    def shape(self, corners, margin: float = 0.0) -> list[tuple[float, float]] | None:
        """The corners in the picture. None unless all of them are inside, `margin` pixels from the edge."""
        spots = [self.pixel(corner) for corner in corners]
        if any(s is None or not (margin <= s[0] <= self.width - margin and margin <= s[1] <= self.height - margin) for s in spots):
            return None
        return spots


def area_and_middle(shape) -> tuple[float, tuple[float, float]]:
    """Of a polygon."""
    area = x = y = 0.0
    for (ax, ay), (bx, by) in zip(shape, shape[1:] + shape[:1]):
        cross = ax * by - bx * ay
        area, x, y = area + cross / 2, x + (ax + bx) * cross / 6, y + (ay + by) * cross / 6
    return abs(area), (x / area, y / area) if area else shape[0]
