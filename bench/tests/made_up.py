"""Made-up videos of the stage: the same room, clock and bell, drawn with flat colors, so that the checks can be tested
without a game."""
from __future__ import annotations

import array
import math
import subprocess
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from lib import camera, media, stage

COLORS = {"red": (142, 33, 33), "yellow": (241, 175, 21), "lime": (94, 169, 24), "magenta": (169, 48, 159), "blue": (45, 47, 143)}
START = 1000  # what the clock says at tick 0 of the recording


def camera_data(frames: int = 240, width: int = 640, height: int = 360, fps: float = 60, still: bool = False) -> dict:
    """A turn through the room that also leans, zooms, and slows down to half the speed in the middle."""
    rows, tick = [], 3.0
    for i in range(frames):
        part = 0.0 if still else i / frames
        rows.append({"frame": i, "time": i / fps, "world_tick": round(tick, 9), "pos": [-6 + 9 * part, 103 + 2 * part, -8 + 3 * part], "yaw": -25 + 40 * part, "pitch": -4 + 3 * part, "roll": 8 * math.sin(part * 6), "fov": 80 - 15 * part})
        tick += (0.5 if frames / 3 < i < frames / 2 else 1.0) * 20 / fps
    return {"format": "teseract.camera.v1", "scene_id": "s", "recording_id": "r", "fps": fps, "frame_count": frames, "width": width, "height": height, "units": {"length": "block", "angle": "degree"}, "coordinate_system": "minecraft", "fov_axis": "vertical", "scene_start": 0.0, "frames": rows, "markers": []}


def fill(picture: bytearray, width: int, height: int, shape, color) -> None:
    """A polygon without holes or dents. A pixel belongs to it if its middle does."""
    for y in range(max(0, math.ceil(min(p[1] for p in shape) - 0.5)), min(height, math.ceil(max(p[1] for p in shape) - 0.5))):
        cuts = []
        for (ax, ay), (bx, by) in zip(shape, shape[1:] + shape[:1]):
            if (ay <= y + 0.5) != (by <= y + 0.5):
                cuts.append(ax + (y + 0.5 - ay) * (bx - ax) / (by - ay))
        if len(cuts) == 2:
            a, b = max(0, math.ceil(min(cuts) - 0.5)), min(width, math.ceil(max(cuts) - 0.5))
            if b > a:
                picture[(y * width + a) * 3 : (y * width + b) * 3] = bytes(color) * (b - a)


def tick_of(frame: dict) -> int:
    """As the game does it: the blocks of the tick that is on its way."""
    return math.ceil(frame["world_tick"] - 1e-6) + START


def draw(frame: dict, width: int, height: int, tick: int, tint=None) -> bytes:
    view = camera.View(frame, width, height)
    picture = bytearray(bytes((8, 10, 15)) * (width * height))
    for square in stage.squares():
        if shape := view.shape(square.corners, margin=-width):
            fill(picture, width, height, shape, COLORS[square.color])
    for wall in stage.WALLS:
        for corners, white in zip(stage.cells(wall), stage.clock_cells(tick % stage.CLOCK_TICKS)):
            if shape := view.shape(corners, margin=-width):
                fill(picture, width, height, shape, (207, 213, 214) if white else (8, 10, 15))
    if tint:
        for channel, (gain, lift) in enumerate(tint):
            picture[channel::3] = picture[channel::3].translate(bytes(min(255, int(lift + gain * value)) for value in range(256)))
    return bytes(picture)


def bell_sound(data: dict, late: float = 0.0, rate: int = 48_000) -> bytes:
    """A bell whenever the clock comes to a beat, above a deep hum like the sounds of animals."""
    samples = [2500 * math.sin(i * 2 * math.pi * 180 / rate) for i in range(round(data["frame_count"] / data["fps"] * rate))]
    before = None
    for frame in data["frames"]:
        tick = tick_of(frame)
        if before not in (None, tick) and tick % stage.BEAT == 0:
            begin = int((frame["time"] + late) * rate)
            for i in range(min(rate // 3, len(samples) - begin)):
                samples[begin + i] += 12000 * math.exp(-i / rate * 12) * math.sin(i * 2 * math.pi * 2960 / rate)
        before = tick
    return array.array("h", (int(one) for one in samples)).tobytes()


def write(file: Path, data: dict, shown: dict | None = None, tint=None, late: float = 0.0, sound: bool = True, clock_off: int = 0, uneven: tuple = (), stray: int = -1) -> None:
    """`shown` is what the video really shows, if that is not what `data` says. `clock_off` more ticks from the middle on. At the
    ticks `uneven` the world was still at the one before. The one frame `stray` shows the tick before its own."""
    shown, width, height = shown or data, data["width"], data["height"]
    command = [media.program(), "-v", "error", "-y", "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{width}x{height}", "-r", str(data["fps"]), "-i", "-"]
    if sound:
        raw = file.with_suffix(".s16")
        raw.write_bytes(bell_sound(shown, late))
        command += ["-f", "s16le", "-ar", "48000", "-ac", "1", "-i", str(raw), "-c:a", "aac", "-b:a", "192k"]
    command += ["-c:v", "libx264", "-preset", "veryfast", "-crf", "16", "-pix_fmt", "yuv420p", str(file)]
    with subprocess.Popen(command, stdin=subprocess.PIPE) as process:
        for i, frame in enumerate(shown["frames"]):
            tick = tick_of(frame) + (clock_off if i > len(shown["frames"]) // 2 else 0)
            tick -= (tick - START in uneven) + (i == stray)
            process.stdin.write(draw(frame, width, height, tick, tint))
        process.stdin.close()
    if process.returncode:
        raise RuntimeError("ffmpeg cannot write the made-up video")
