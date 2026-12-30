#!/usr/bin/env python3
"""Throw-away: how many packets of each kind two lists hold, only where they differ. kinds.py <a.bin> <b.bin>"""
import collections, struct, sys
from wire import ids, unsmall
names = {v: k for k, v in ids("26.4.1")["play"]["clientbound"].items()}
def count(path):
    data, at, out = open(path, "rb").read(), 0, collections.Counter()
    while at < len(data):
        size = struct.unpack_from(">I", data, at + 1)[0]
        if data[at:at + 1] == b"P": out[names[unsmall(data, at + 5)[0]]] += 1
        at += 5 + size
    return out
a, b = count(sys.argv[1]), count(sys.argv[2])
print(sys.argv[2].split("/")[-1], {k: (a[k], b[k]) for k in sorted(set(a) | set(b)) if a[k] != b[k]})
