#!/usr/bin/env python3
"""Throw-away: turns a recording of any version into a plain list of what a 26.4.1 game would have been told, tick by tick.
26.4 and 26.4.1 are only taken apart; everything else goes through ViaProxy: file -> feed.py -> ViaProxy -> here.
  translate.py <file> <out> [--fill] [--ticks <n>]
The list: a letter, a length (4) and the bytes. C a packet of the configuration, P one of the game, T the end of a tick, A what Flashback says beside the packets: name, 0, contents."""
from __future__ import annotations

import argparse
import json
import os
import re
import socket
import struct
import subprocess
import sys
import time
import zipfile
from pathlib import Path

import feed
import lab
from fill import Fill
from wire import Client, Gone, ids, small, unsmall

HERE = Path(__file__).resolve().parent


def free() -> int:
    with socket.socket() as one:
        one.bind(("127.0.0.1", 0))
        return one.getsockname()[1]


class Out:
    def __init__(self, path: str):
        self.file, self.count = open(path, "wb"), {"C": 0, "P": 0, "T": 0, "A": 0}

    def put(self, kind: str, data: bytes) -> None:
        self.file.write(kind.encode() + struct.pack(">I", len(data)) + data)
        self.count[kind] += 1

    def beside(self, moves) -> None:
        for name, data in moves or []:
            self.put("A", name.encode() + b"\0" + bytes.fromhex(data))


def through(args, version: str, out: Out) -> None:
    back, front = free(), free()
    moves = Path(args.out + ".moves")
    said = open(args.out + ".feed.txt", "w")
    more = (["--fill"] if args.fill else []) + (["--ticks", str(args.ticks)] if args.ticks else [])
    server = subprocess.Popen([sys.executable, str(HERE / "feed.py"), args.file, str(back), "--moves", str(moves), "--fast", "40", *more], stdout=said, stderr=said, cwd=HERE)
    home = HERE / "run/viaproxy"
    # It throws out whoever sends more than 800 packets a second, and we answer every tick.
    guard = home / "viaversion.yml"
    if guard.exists():
        guard.write_text(re.sub(r"(?m)^(\s*(?:sustained-)?max-per-second): .*$", r"\1: -1", guard.read_text(encoding="utf-8")), encoding="utf-8")
    java = str(lab.java(25)) + (".exe" if os.name == "nt" else "")
    began = time.monotonic()
    proxy = subprocess.Popen([java, f"-Xmx{args.memory}", "-Djava.awt.headless=true", "-jar", "v.jar", "cli", "--bind-address", f"127.0.0.1:{front}", "--backend-address", f"127.0.0.1:{back}", "--backend-version", f"'{version}'",  # Without the quotes it takes 26.3 for a number and ends.
        "--auth-method", "NONE", "--log-ips", "false", "--chat-signing", "false", "--compression-threshold=-1"], cwd=home, stdin=subprocess.DEVNULL, stdout=open(args.out + ".proxy.txt", "w"), stderr=subprocess.STDOUT)
    tick, most = -1, 0
    with zipfile.ZipFile(args.file) as file:
        own = feed.own_number(file)

    def heard(state, number, data, name):
        nonlocal tick
        if name in ("keep_alive", "bundle_delimiter") or state == "login":
            if name == "keep_alive" and state == "play":
                now = struct.unpack(">q", data)[0]
                if now != tick + 1:
                    print("OUT OF ORDER", tick, now)
                tick = now
                out.put("T", data)
            return
        if own is not None and state == "play" and name == "login":
            assert struct.unpack_from(">i", data)[0] == feed.NOBODY
            data = struct.pack(">i", own) + data[4:]
        out.put("C" if state == "configuration" else "P", small(number) + data)

    try:
        while True:
            try:
                client = Client("26.4.1", front, heard)
                break
            except ConnectionRefusedError:
                if time.monotonic() > began + 60 or proxy.poll() is not None:
                    raise
                time.sleep(0.2)
        print(f"the translator needed {time.monotonic() - began:.1f} s to start", flush=True)
        began = time.monotonic()
        try:
            while True:
                client.step()
        except (Gone, OSError) as gone:
            if str(gone):
                print("end:", str(gone)[:1500])
        if sys.platform == "linux":
            most = next(line for line in Path(f"/proc/{proxy.pid}/status").read_text().splitlines() if "VmHWM" in line)
        print(f"{tick + 1} ticks in {time.monotonic() - began:.1f} s, memory of the translator {most}")
    finally:
        proxy.kill()
        server.kill()
        proxy.wait()
        server.wait()
    print(Path(args.out + ".feed.txt").read_text()[-600:])
    errors = [line for line in Path(args.out + ".proxy.txt").read_text(errors="replace").splitlines() if "WARN" in line or "ERROR" in line]
    print(len(errors), "lines of trouble in the translator", *errors[:8], sep="\n  ")
    # What stood beside the packets comes to its tick again.
    if moves.exists():
        beside = {}
        for line in moves.read_text().splitlines():
            number, what = json.loads(line)
            beside[number] = what
        out.file.close()
        old = Path(args.out).read_bytes()
        again, at = Out(args.out), 0
        while at < len(old):
            kind, size = chr(old[at]), struct.unpack_from(">I", old, at + 1)[0]
            data = old[at + 5:at + 5 + size]
            if kind == "T":
                again.beside(beside.get(struct.unpack(">q", data)[0]))
            again.put(kind, data)
            at += 5 + size
        out.count = again.count
        again.file.close()


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("file")
    parser.add_argument("out")
    parser.add_argument("--fill", action="store_true")
    parser.add_argument("--ticks", type=int, default=0)
    parser.add_argument("--memory", default="1G")
    args = parser.parse_args()
    out = Out(args.out)
    with zipfile.ZipFile(args.file) as file:
        about = json.loads(file.read("metaData.json" if "metaData.json" in file.namelist() else "metadata.json"))
        version = feed.NAMES[about.get("protocol") or about["protocol_version"]]
        print("recorded with", version, flush=True)
        if version in ("26.4", "26.4.1"):
            fill = Fill(version) if args.fill else None
            for kind, what, data in feed.steps(file):
                if kind == "tick":
                    out.beside(data)
                    out.put("T", struct.pack(">q", what))
                elif what != "login":
                    number = unsmall(data)[0]
                    if what == "configuration" and fill and number == ids(version)[what]["clientbound"]["registry_data"]:
                        data = fill(data)
                    if not (what == "play" and number == ids(version)[what]["clientbound"]["bundle_delimiter"]):
                        out.put("C" if what == "configuration" else "P", data)
            out.file.close()
        else:
            through(args, version, out)
    print(out.count, Path(args.out).stat().st_size, "bytes")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
