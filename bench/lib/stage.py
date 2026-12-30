"""The stage: a room of black concrete with colored squares and a clock at known places. `stage.py` in the folder above
turns it into a data pack; the checks of a video look for the same squares. Nothing here depends on the light, so it
also works with a shader pack.

The room is 32 x 32 blocks, open to the sky, with its middle at x = 0, z = 0 and its floor at y = 100.
"""
from __future__ import annotations

from dataclasses import dataclass

HALF, FLOOR, HEIGHT = 16, 100, 13
BEAT = 40  # ticks from one bell to the next
BITS = 13
CLOCK_TICKS = 2**BITS
CLOCK_Y = 109
# Hue in degrees, as the game draws these blocks without a shader pack.
HUES = {"red": 0.0, "yellow": 41.0, "lime": 91.0, "magenta": 305.0, "blue": 239.0}
# The place along the wall and the height of the lower left block, and the color. Every square is 2 x 2 blocks.
SQUARES = ((-14, 102, "red"), (-7, 105, "lime"), (-1, 102, "magenta"), (5, 105, "yellow"), (12, 102, "blue"))
# Each wall: what stays the same on it, the block of the wall, and the plane that one sees from inside.
WALLS = {"south": ("z", HALF, HALF), "north": ("z", -HALF - 1, -HALF), "east": ("x", HALF, HALF), "west": ("x", -HALF - 1, -HALF)}


def block(wall: str, along: int, y: int) -> tuple[int, int, int]:
    axis, at, _ = WALLS[wall]
    return (along, y, at) if axis == "z" else (at, y, along)


def corners(wall: str, along: float, y: float, wide: float, high: float) -> list[tuple[float, float, float]]:
    """Around a rectangle on the inside of a wall."""
    axis, _, at = WALLS[wall]
    flat = [(along, y), (along + wide, y), (along + wide, y + high), (along, y + high)]
    return [(a, b, at) if axis == "z" else (at, b, a) for a, b in flat]


@dataclass(frozen=True)
class Square:
    wall: str
    color: str
    corners: tuple


def squares() -> list[Square]:
    return [Square(wall, color, tuple(corners(wall, along, y, 2, 2))) for wall in WALLS for along, y, color in SQUARES]


def cells(wall: str) -> list[list[tuple[float, float, float]]]:
    """The clock: always white, 13 bits from the lowest one, their parity, always black. Each cell is 1 wide and 2 high."""
    return [corners(wall, along, CLOCK_Y, 1, 2) for along in range(-8, 8)]


def clock_cells(tick: int) -> list[bool]:
    """Which cells are white."""
    bits = [bool(tick >> i & 1) for i in range(BITS)]
    return [True, *bits, sum(bits) % 2 == 1, False]


def read_cells(white: list[bool]) -> int | None:
    """The other way around. None if this is no clock."""
    tick = sum(1 << i for i, on in enumerate(white[1 : BITS + 1]) if on)
    return tick if white == clock_cells(tick) else None
