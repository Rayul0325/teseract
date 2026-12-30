#!/usr/bin/env python3
"""Runs every command of the guide as it is written there, one after another, and fails if one of them does.

  try-guide.py README.md <home> [<beginning>]     on a Mac the blocks marked sh, on Windows those marked bat and what works in both;
                                                  with a third word, only the lines that begin with it

<home> stands in for the folder of a user: on a Mac it has `Library/Application Support/Teseract`, on Windows it is what
%APPDATA% names and has `Teseract`. In it is a copy of a Teseract folder whose game has run once (`gradlew runInstalled`). Nothing
of the real user is touched. RECORDING, SCENE, TRACK and ITEM are replaced as the guide says, with the ids from the
answers before. The commands of Claude Code run if it is there, with settings of their own that are thrown away.
"""
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
from pathlib import Path

WINDOWS = os.name == "nt"
sys.stdout.reconfigure(line_buffering=True, encoding="utf-8")
guide, home = Path(sys.argv[1]).read_text("utf-8"), Path(sys.argv[2]).resolve()
folder = home / "Teseract" if WINDOWS else home / "Library/Application Support/Teseract"
program = folder / "bin" / ("teseract.exe" if WINDOWS else "teseract")
if not program.is_file():
    sys.exit(f"{program} is not there")
work = Path(tempfile.mkdtemp()).resolve()
# Claude Code starts programs only in a folder that its user trusts. This one is ours, and so are the settings.
(work / "claude").mkdir()
(work / "claude/.claude.json").write_text(json.dumps({"projects": {str(work): {"hasTrustDialogAccepted": True}}}), "utf-8")
(home / "Desktop").mkdir(exist_ok=True)
environment = dict(os.environ, HOME=str(home), CLAUDE_CONFIG_DIR=str(work / "claude"))
if WINDOWS:
    environment.update(APPDATA=str(home), HOME=os.environ.get("HOME", ""))

# What a user types once and has from then on in the same window.
kept = []


def run(line):
    if WINDOWS:
        script = work / "one.bat"
        script.write_text("@echo off\nchcp 65001 >nul\n" + "\n".join(kept + [line]) + "\n", "utf-8")
        command = ["cmd", "/c", str(script)]
    else:
        # The shell that a Mac opens. Line by line, as an alias counts only from the next line on.
        script = work / "one.sh"
        script.write_text("\n".join(kept + [line]) + "\n", "utf-8")
        command = ["zsh", "-f", str(script)]
    done = subprocess.run(command, env=environment, cwd=work, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    return done.returncode, done.stdout.decode("utf-8", "replace")


lines = []
only = sys.argv[3] if len(sys.argv) > 3 else ""
for kind, block in re.findall(r"^```(sh|bat)\n(.*?)^```", guide, re.S | re.M):
    # What needs a Mac's shell is for a Mac; the other blocks are the same everywhere.
    both = "'" not in block and "$" not in block
    for line in block.splitlines():
        if line.strip() and line.startswith(only) and (kind == ("bat" if WINDOWS else "sh") or WINDOWS and both):
            lines.append(line)

ids, count, skipped, failed = {}, 0, [], []
for line in lines:
    if line.startswith("claude ") and not shutil.which("claude"):
        skipped.append(line)
        continue
    if line.startswith(("alias ", "set ")):
        kept.append(line)
    for word, value in ids.items():
        line = re.sub(rf"\b{word}\b", value, line)
    left = re.search(r"\b(RECORDING|SCENE|TRACK|ITEM)\b", line)
    since = time.time()
    code, said = (1, f"no {left[0]} is known yet") if left else run(line)
    count += 1
    print(f"[{code}] {time.time() - since:5.1f} s  {line}")
    if code:
        failed.append(line)
        print("    " + said.strip().replace("\n", "\n    "))
    found = lambda name: next(iter(re.findall(rf"(?m)^[-\s]*{name}: (\S+)", said)), None)
    if "recordings_list" in line and found("id"):
        ids["RECORDING"] = found("id")
    if "scene_create" in line and found("id"):
        ids["SCENE"] = found("id")
    if "track_add" in line and found("track_id"):
        ids["TRACK"] = found("track_id")
    if "trash_list" in line:
        ids["ITEM"] = found("item_id") or found("id") or "none"
    if "export_start" in line:
        job = found("job_id")
        if not job:
            failed.append("no video was started")
            print("    " + said)
            continue
        # A person looks again now and then, too.
        for _ in range(200):
            state = re.findall(r"state: (\w+)", run(f"teseract export_status --job_id {job}")[1])
            if state and state[0] in ("done", "failed"):
                print(f"          the video is {state[0]} after {time.time() - since:.0f} s")
                failed += [] if state[0] == "done" else ["the video"]
                break
            time.sleep(2)
        else:
            failed.append("the video never ended")
if any(line.startswith("claude ") for line in lines) and not skipped:
    code, said = run("claude mcp list")
    print("claude mcp list:\n    " + said.strip().replace("\n", "\n    "))
    if len(re.findall(r"(?i)teseract.*connected", said)) < sum(line.startswith("claude mcp add") for line in lines):
        failed.append("claude mcp list")
shutil.rmtree(work, ignore_errors=True)
for line in skipped:
    print("not tried, there is no Claude Code here: " + line)
print(f"{count} commands, {len(failed)} failed" + ("" if not failed else ": " + "; ".join(failed)))
sys.exit(1 if failed else 0)
