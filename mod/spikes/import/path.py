#!/usr/bin/env python3
"""Throw-away: the way of the recorded player in a Replay Mod file up to 1.21.1 against that in our recording of it. path.py <file.mcpr> <crowd.txt>"""
import hashlib, json, re, struct, sys, zipfile
import feed
from wire import unsmall
# spawn, move, move and turn, teleport
NUMBERS = {754: (4, 0x27, 0x28, 0x56), 763: (3, 0x2B, 0x2C, 0x68), 767: (1, 0x2E, 0x2F, 0x70)}
file = zipfile.ZipFile(sys.argv[1])
spawn, move, both, jump = NUMBERS[json.loads(file.read("metaData.json"))["protocol"]]
offline = bytearray(hashlib.md5(b"OfflinePlayer:Tester").digest()); offline[6] = offline[6] & 15 | 48; offline[8] = offline[8] & 63 | 128
players = {"00000000000040008000000000000001", offline.hex()}
ours = {}
for line in open(sys.argv[2]):
    ours[int(line.split()[0])] = [float(re.search(rf"\b{k}=([-\d.E]+)", line[line.index("Self["):])[1]) for k in "xyz"]
tick, at, me, far, jumps = 0, None, None, {}, 0
for kind, what, data in feed.steps(file):
    if kind == "tick":
        # The tick that ends here is `what`.
        if at and what in ours: far[what] = max(abs(a - b) for a, b in zip(at, ours[what]))
        continue
    if what != "play": continue
    number, a = unsmall(data)
    if number == spawn:
        e, a = unsmall(data, a)
        if data[a:a + 16].hex() not in players: continue
        a += 16
        if spawn == 1: _, a = unsmall(data, a)
        me, at = e, list(struct.unpack_from(">ddd", data, a))
    elif me is not None and number in (move, both, jump):
        e, a = unsmall(data, a)
        if e != me: continue
        if number == jump: at = list(struct.unpack_from(">ddd", data, a)); jumps += 1
        else: at = [p + q / 4096 for p, q in zip(at, struct.unpack_from(">hhh", data, a))]
worst = max(far, key=far.get)
print(sys.argv[1].split("/")[-1], "ticks compared", len(far), "teleports", jumps, "within 0.001:", sum(v < 0.001 for v in far.values()), "worst %.3f at tick %d" % (far[worst], worst), "last %.4f" % far[max(far)])
