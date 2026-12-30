"""Finds the stage in a finished video: where the colored squares are and what the clock says. The camera data only says
where to look; what is found there comes from the picture alone."""
from __future__ import annotations

import math
from dataclasses import dataclass

from . import stage
from .camera import View, area_and_middle

# How far a color may be from its hue. Shader packs tint and brighten, so this is wide; the next hue is 41 degrees away.
HUE_ROOM = 40.0


@dataclass
class Spot:
    """A square of the stage in one frame. `middle` is None if it was not found where it should be."""

    square: stage.Square
    wanted: tuple[float, float]
    middle: tuple[float, float] | None


def in_room(pos) -> bool:
    return abs(pos[0]) < stage.HALF and abs(pos[2]) < stage.HALF and pos[1] > stage.FLOOR


def hue_of(r: int, g: int, b: int) -> float | None:
    """In degrees. None for gray and for almost black."""
    most, least = max(r, g, b), min(r, g, b)
    if most < 30 or (most - least) * 10 < most * 3:
        return None
    if most == r:
        return 60 * (g - b) / (most - least) % 360
    return 60 * (b - r) / (most - least) + 120 if most == g else 60 * (r - g) / (most - least) + 240


def usual(picture: bytes, spots: list[int]) -> list[int]:
    """The median of each color channel."""
    return [sorted(picture[at + channel] for at in spots)[len(spots) // 2] for channel in range(3)]


def find(picture: bytes, width: int, height: int, shape, color: str) -> tuple[float, float] | None:
    """The middle of the square that is near `shape`. What belongs to it is closer to the color in its middle than to the
    color around it, so light, shadow and the tint of a shader pack do not matter."""
    area, middle = area_and_middle(shape)
    side = math.sqrt(area)
    room = max(6.0, side / 2)
    left, right = max(0, int(min(x for x, _ in shape) - room)), min(width, int(max(x for x, _ in shape) + room))
    top, bottom = max(0, int(min(y for _, y in shape) - room)), min(height, int(max(y for _, y in shape) + room))
    near = [int(side * part / 8) for part in (-1, 0, 1)]
    inside = usual(picture, [((int(middle[1]) + dy) * width + int(middle[0]) + dx) * 3 for dy in near for dx in near])
    hue = hue_of(*inside)
    if hue is None or abs((hue - stage.HUES[color] + 180) % 360 - 180) > HUE_ROOM:
        return None
    edge = [(y * width + x) * 3 for y in (top, bottom - 1) for x in range(left, right, 2)] + [(y * width + x) * 3 for x in (left, right - 1) for y in range(top, bottom, 2)]
    outside = usual(picture, edge)
    red, green, blue = (a - b for a, b in zip(inside, outside))
    enough = sum(a * a - b * b for a, b in zip(inside, outside)) / 2
    long = red * red + green * green + blue * blue or 1
    step = max(1, int(side) // 40)
    count = sum_x = sum_y = 0
    for y in range(top, bottom, step):
        row = y * width * 3
        for x in range(left, right, step):
            at = row + x * 3
            if red * picture[at] + green * picture[at + 1] + blue * picture[at + 2] > enough:
                # An animal beside the square has other colors than anything between the two.
                a, b, c = picture[at] - outside[0], picture[at + 1] - outside[1], picture[at + 2] - outside[2]
                along = min(1.0, (red * a + green * b + blue * c) / long)
                if (a - along * red) ** 2 + (b - along * green) ** 2 + (c - along * blue) ** 2 > 0.12 * long:
                    continue
                count, sum_x, sum_y = count + 1, sum_x + x, sum_y + y
    # Much more or less than the square: something stands in front of it, or this is something else.
    if not 0.8 * area <= count * step * step <= 1.25 * area:
        return None
    return sum_x / count + 0.5, sum_y / count + 0.5


def squares(picture: bytes, view: View) -> list[Spot]:
    if not in_room(view.pos):
        return []
    spots = []
    for square in stage.squares():
        shape = view.shape(square.corners, margin=8)
        # Too small or seen too much from the side to say where its middle is.
        if shape is None or area_and_middle(shape)[0] < 120:
            continue
        spots.append(Spot(square, area_and_middle(shape)[1], find(picture, view.width, view.height, shape, square.color)))
    return spots


def clock(picture: bytes, view: View) -> tuple[bool, int | None]:
    """Whether a clock is in the picture, and what it says."""
    if not in_room(view.pos):
        return False, None
    seen = False
    for wall in stage.WALLS:
        shapes = [view.shape(corners, margin=1) for corners in stage.cells(wall)]
        if any(shape is None or area_and_middle(shape)[0] < 24 for shape in shapes):
            continue
        seen = True
        light = []
        for shape in shapes:
            total = 0
            for u in (0.35, 0.5, 0.65):
                for v in (0.3, 0.5, 0.7):
                    low = [a + (b - a) * u for a, b in zip(shape[0], shape[1])]
                    high = [a + (b - a) * u for a, b in zip(shape[3], shape[2])]
                    x, y = (int(a + (b - a) * v) for a, b in zip(low, high))
                    at = (y * view.width + x) * 3
                    total += 2 * picture[at] + 5 * picture[at + 1] + picture[at + 2]
            light.append(total / 72)
        if light[0] - light[-1] < 30:
            continue
        middle = (light[0] + light[-1]) / 2
        tick = stage.read_cells([one > middle for one in light])
        if tick is not None:
            return True, tick
    return seen, None
