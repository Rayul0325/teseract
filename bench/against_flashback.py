#!/usr/bin/env python3
"""Row 4 and 6 of spec 18: the size of a recording and the time a video takes, beside Flashback. How to play a round is
in docs/verification/flashback.md. This program only looks at sizes and times of files from outside. It never opens one.

  against_flashback.py size --round 1 --ours <folder> --theirs <folder> --results size.jsonl
        Both mods record the same minutes in the same game. Press Enter before the first begins, and again after both
        have ended. What each folder has grown by is the size.
  against_flashback.py again --ours <folder> --results size.jsonl --out size-later.jsonl
        Looks once more at our recordings of all rounds. They grow when a hidden game adds places to begin at.
  against_flashback.py time --round 1 --kind ours|theirs|ours2 --folder <folder of the videos> --results time.jsonl
        Press the button for the video when it says so. From that click to the last change of the file is the time.
  against_flashback.py report size|time --results <file>

Ours may not be larger or longer. The interval for the median of ours / theirs over all rounds has to be on one side of 1;
that takes at least 6 rounds.
"""
from __future__ import annotations

import argparse
import json
import sys
import threading
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from lib import desktop, measure, paired


def sizes(folder: Path, name: str = "*") -> dict[str, tuple[int, int]]:
    """Size and time of the last change of every file."""
    found = {}
    for one in folder.rglob(name):
        try:
            state = one.stat()
        except FileNotFoundError:
            continue
        if one.is_file():
            found[str(one)] = (state.st_size, state.st_mtime_ns)
    return found


def growth(before: dict, after: dict) -> int:
    return sum(size for size, _ in after.values()) - sum(size for size, _ in before.values())


def settle(folder: Path, quiet: float, limit: float, name: str = "*") -> tuple[dict, float]:
    """Waits until nothing has changed for `quiet` seconds. Gives the files and when the last change was."""
    last, changed, end = sizes(folder, name), time.time(), time.time() + limit
    while time.time() - changed < quiet:
        time.sleep(0.05)
        now = sizes(folder, name)
        if now != last:
            last, changed = now, time.time()
        if time.time() > end:
            raise SystemExit(f"{folder} does not come to rest")
    return last, changed


def record_size(args) -> int:
    folders = {"ours": args.ours, "theirs": args.theirs}
    before = {kind: sizes(folder) for kind, folder in folders.items()}
    input("Enter를 누르고 두 녹화를 시작하세요: ")
    begun = time.time()
    input("두 녹화를 모두 끝낸 뒤 Enter를 누르세요: ")
    seconds = time.time() - begun
    grown = {kind: growth(before[kind], settle(folder, args.quiet, args.limit)[0]) for kind, folder in folders.items()}
    if min(grown.values()) <= 0:
        raise SystemExit(f"nothing was recorded: {grown}")
    new = sorted({Path(one).relative_to(args.ours).parts[0] for one in sizes(args.ours).keys() - before["ours"].keys()})
    for kind, value in grown.items():
        paired.append(args.results, args.round, kind, value, seconds=round(seconds), **({"recordings": new} if kind == "ours" else {}))
    print(f"{args.round}번째: 테서랙트 {grown['ours'] / 1e6:.2f}MB, 플래시백 {grown['theirs'] / 1e6:.2f}MB")
    return 0


def size_again(args) -> int:
    for line in args.results.read_text(encoding="utf-8").splitlines():
        row = json.loads(line)
        if row["kind"] == "ours":
            row["value"] = sum(size for name in row["recordings"] for size, _ in sizes(args.ours / name).values())
        paired.append(args.out, row["round"], row["kind"], row["value"])
    print(f"{args.out}: 우리 녹화본을 다시 쟀음")
    return 0


def last_click(stop: threading.Event, clicks: list[float]) -> None:
    for look in desktop.looks(0.05):
        clicks.append(look["at"] - look["click_ago"])
        if stop.is_set():
            return


def video_time(folder: Path, quiet: float, limit: float, clicks: list[float], name: str = "*", before: dict | None = None) -> tuple[float, int]:
    """From the click that began it to the last change in the folder, and by how much the folder grew. `before` is what was in it before the click."""
    before, end = sizes(folder, name) if before is None else before, time.time() + limit
    while sizes(folder, name) == before:
        if time.time() > end:
            raise SystemExit(f"nothing appears in {folder}")
        time.sleep(0.02)
    appeared = time.time()
    # The last click before the file came. Clicks after it do not count.
    begun = max((one for one in clicks if one <= appeared), default=None)
    if begun is None or appeared - begun > 120:
        raise SystemExit("no click was seen before the video began")
    after, done = settle(folder, quiet, limit, name)
    return done - begun, growth(before, after)


def record_time(args) -> int:
    clicks: list[float] = []
    stop = threading.Event()
    threading.Thread(target=last_click, args=(stop, clicks), daemon=True).start()
    while not clicks:
        time.sleep(0.05)
    print("이제 게임에서 영상 뽑기 단추를 누르세요. 끝날 때까지 다른 곳을 누르지 마세요.", flush=True)
    load = measure.load()
    seconds, size = video_time(args.folder, args.quiet, args.limit, clicks)
    stop.set()
    paired.append(args.results, args.round, args.kind, round(seconds, 2), video_bytes=size, load=load)
    print(f"{args.round}번째 {args.kind}: {seconds:.1f}초, 영상 {size / 1e6:.1f}MB")
    return 0


def report(args) -> int:
    # Only for rounds under load, whatever came out of them (docs/verification/flashback.md).
    result = paired.report({number: row for number, row in paired.load(args.results).items() if number not in args.without})
    name, unit = {"size": ("녹화 파일 크기", 1e6), "time": ("영상 뽑는 시간", 1)}[args.what]
    plain = f"{name}: {measure.PLAIN_WORD[result['verdict']]}"
    if "ratio" in result:
        word = "MB" if args.what == "size" else "초"
        plain += f". 테서랙트 {result['ours_median'] / unit:.2f}{word}, 플래시백 {result['theirs_median'] / unit:.2f}{word}, 비율 {result['ratio']['median']}배({result['ratio']['low']}~{result['ratio']['high']}, 목표 1 이하, {result['rounds']}번)"
    return measure.emit({"what": f"{args.what}_beside_flashback", **result, "rounds_under_load": args.without, "conditions": measure.conditions(results=str(args.results))}, plain)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(required=True)
    size, time_, both = commands.add_parser("size"), commands.add_parser("time"), commands.add_parser("report")
    size.add_argument("--ours", type=Path, required=True)
    size.add_argument("--theirs", type=Path, required=True)
    time_.add_argument("--kind", choices=paired.KINDS, required=True)
    time_.add_argument("--folder", type=Path, required=True)
    for one, work in ((size, record_size), (time_, record_time)):
        one.add_argument("--round", type=int, required=True)
        one.add_argument("--quiet", type=float, default=8, help="seconds without a change that mean the end")
        one.add_argument("--limit", type=float, default=3600)
        one.set_defaults(work=work)
    again = commands.add_parser("again")
    again.add_argument("--ours", type=Path, required=True)
    again.add_argument("--out", type=Path, required=True)
    again.set_defaults(work=size_again)
    both.add_argument("what", choices=("size", "time"))
    both.add_argument("--without", type=int, nargs="*", default=[], help="rounds that do not count, because others used the computer")
    both.set_defaults(work=report)
    for one in (size, time_, both, again):
        one.add_argument("--results", type=Path, required=True)
    args = parser.parse_args()
    return args.work(args)


if __name__ == "__main__":
    raise SystemExit(main())
