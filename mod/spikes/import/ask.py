#!/usr/bin/env python3
"""Throw-away: asks a world of the trial something, on the server's own command line. ask.py <version> <command> ..."""
import sys
import time

import lab

folder = lab.RUN / f"servers/{sys.argv[1]}-stage"
one = lab.server(sys.argv[1], folder, 25598)
lab.until_ready(one, folder)
before = len((folder / "said.txt").read_text(errors="replace"))
for line in sys.argv[2:]:
    lab.tell(one, line)
    time.sleep(1)
print((folder / "said.txt").read_text(errors="replace")[before:])
lab.tell(one, "stop")
one.wait(60)
