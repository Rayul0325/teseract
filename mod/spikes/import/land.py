#!/usr/bin/env python3
"""Throw-away: two land-<tick>.txt of ImportTest. land.py <a> <b>"""
import sys


def read(path):
    return {tuple(map(int, line.split()[:2])): line.split()[2:] for line in open(path)}


a, b = read(sys.argv[1]), read(sys.argv[2])
both = a.keys() & b.keys()
print("only in the first:", len(a.keys() - b.keys()), "| only in the second:", len(b.keys() - a.keys()), "| in both:", len(both), "| different in", {name: sum(a[k][i] != b[k][i] for k in both) for i, name in enumerate(("blocks", "sky", "lamps", "things"))})
