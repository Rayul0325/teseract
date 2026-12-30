#!/usr/bin/env python3
"""Throw-away: how many registry entries a file holds with their contents. full.py <file>..."""
import re, subprocess, sys, pathlib
for one in sys.argv[1:]:
    said = subprocess.run([sys.executable, pathlib.Path(__file__).with_name("look.py"), one], capture_output=True, text=True).stdout
    found = [tuple(map(int, two)) for two in re.findall(r"(\d+) of (\d+) entries in full", said)]
    print(pathlib.Path(one).name, "registries:", len(found), "entries in full:", sum(a for a, _ in found), "of", sum(b for _, b in found))
