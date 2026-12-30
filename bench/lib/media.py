"""Asks ffmpeg. Nothing else is needed, so the one that Teseract gets for itself is enough. `TESERACT_BENCH_FFMPEG` names the
program if it is not on the path."""
from __future__ import annotations

import array
import os
import re
import shutil
import subprocess
from pathlib import Path
from typing import Iterator


def program() -> str:
    found = os.environ.get("TESERACT_BENCH_FFMPEG") or shutil.which("ffmpeg")
    if not found:
        raise SystemExit("ffmpeg is missing. Set TESERACT_BENCH_FFMPEG to the program.")
    return found


def facts(file: Path) -> dict:
    """What is in the file, with every frame counted."""
    done = subprocess.run([program(), "-hide_banner", "-nostats", "-i", str(file), "-map", "0:v:0", "-c", "copy", "-f", "framecrc", "-"], capture_output=True, stdin=subprocess.DEVNULL)
    said = done.stderr.decode("utf-8", "replace").split("Output #0")[0]
    result: dict = {"seconds": 0.0, "bytes": Path(file).stat().st_size, "video": None, "audio": None}
    if length := re.search(r"Duration: (\d+):(\d+):([\d.]+)", said):
        result["seconds"] = round(int(length[1]) * 3600 + int(length[2]) * 60 + float(length[3]), 2)
    if done.returncode == 0 and (video := re.search(r"Video: (\w+).*?, (\d+)x(\d+)[ ,].*?([\d.]+)(k?) fps", said)):
        count = sum(1 for line in done.stdout.splitlines() if line and not line.startswith(b"#"))
        result["video"] = {"codec": video[1], "width": int(video[2]), "height": int(video[3]), "fps": float(video[4]) * (1000 if video[5] else 1), "frames": count}
    if audio := re.search(r"Audio: (\w+).*?, (\d+) Hz, (\w+)", said):
        result["audio"] = {"codec": audio[1], "rate": int(audio[2]), "channels": audio[3]}
    return result


def frames(file: Path, width: int, height: int) -> Iterator[bytes]:
    """Every frame as red, green, blue, rows from the top. In its own size: another one would move the points."""
    size = width * height * 3
    command = [program(), "-v", "error", "-i", str(file), "-map", "0:v:0", "-fps_mode", "passthrough", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"]
    with subprocess.Popen(command, stdout=subprocess.PIPE, stdin=subprocess.DEVNULL) as process:
        try:
            while len(picture := process.stdout.read(size)) == size:
                yield picture
            if picture or process.wait() != 0:
                raise ValueError(f"{file} cannot be read to its end as {width}x{height}")
        finally:
            process.kill()


def sound(file: Path, rate: int = 48_000, above: int | None = None) -> array.array:
    """All sound as one channel of 16-bit numbers. `above` leaves out everything below that many hertz."""
    chain = ["-af", f"highpass=f={above},highpass=f={above}"] if above else []
    command = [program(), "-v", "error", "-i", str(file), "-map", "0:a:0", *chain, "-ac", "1", "-ar", str(rate), "-f", "s16le", "-"]
    samples = array.array("h")
    samples.frombytes(subprocess.run(command, stdout=subprocess.PIPE, stdin=subprocess.DEVNULL, check=True).stdout)
    return samples
