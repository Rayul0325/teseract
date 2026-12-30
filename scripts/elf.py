#!/usr/bin/env python3
"""Whether the core program for Linux needs nothing of the system it runs on. Prints what is wrong; prints nothing and ends with 0
if all is well. Only reads the file, so it works on every computer.

  elf.py <program>            the checks
  elf.py --tell <program>     also says what it is
"""
import re
import struct
import sys


def look(data):
    if data[:4] != b"\x7fELF" or data[4] != 2 or data[5] != 1:
        return ["not a program for 64-bit Linux"], []
    wrong, facts = [], []
    kind, machine = struct.unpack_from("<HH", data, 16)
    entry, headers = struct.unpack_from("<QQ", data, 24)
    size, count = struct.unpack_from("<HH", data, 54)
    if machine != 62:
        wrong.append(f"for another processor ({machine})")
    if kind not in (2, 3):
        wrong.append(f"not a program (type {kind})")
    parts = [struct.unpack_from("<IIQQQQQQ", data, headers + i * size) for i in range(count)]

    def place(address):
        for part in parts:
            if part[0] == 1 and part[3] <= address < part[3] + part[5]:
                return part[2] + address - part[3]
        raise ValueError(hex(address))

    if any(part[0] == 3 for part in parts):
        wrong.append("asks for a loader of the system (PT_INTERP)")
    if any(part[0] == 1 and part[1] & 3 == 3 for part in parts):
        wrong.append("has memory that can be written and run")
    stack = [part for part in parts if part[0] == 0x6474E551]
    if not stack or stack[0][1] & 1:
        wrong.append("its stack can be run")
    if not any(part[0] == 0x6474E552 for part in parts):
        wrong.append("nothing is protected from writing after the start (RELRO)")
    if not any(part[0] == 1 and part[1] & 1 and part[3] <= entry < part[3] + part[5] for part in parts):
        wrong.append("begins where there is no code")
    dynamic = {}
    for part in parts:
        if part[0] == 2:
            for at in range(part[2], part[2] + part[5], 16):
                tag, value = struct.unpack_from("<qQ", data, at)
                if tag == 0:
                    break
                dynamic.setdefault(tag, []).append(value)
    if 1 in dynamic:
        text = place(dynamic[5][0])
        wrong.append("needs " + ", ".join(data[text + one : data.index(b"\0", text + one)].decode() for one in dynamic[1]))
    if 0x6FFFFFFE in dynamic:
        wrong.append("wants versions of a library (glibc does that)")
    if 7 in dynamic:
        start, length = place(dynamic[7][0]), dynamic[8][0]
        kinds = {struct.unpack_from("<QQ", data, at)[1] for at in range(start, start + length, 24)}
        # 8: moves an address of its own. Everything else waits for something from outside.
        if kinds - {8}:
            wrong.append(f"has places that somebody else must fill in: {sorted(kinds)[:5]}")
    for name in (rb"GLIBC_[0-9.]+", rb"GNU C Library", rb"ld-linux[a-z0-9.-]*"):
        found = re.search(name, data)
        if found:
            wrong.append(f"has the words of glibc in it: {found[0].decode()}")
    facts.append("position independent" if kind == 3 else "at a fixed place")
    facts.append("static" if 1 not in dynamic else "not static")
    facts.append("musl" if b"musl" in data else "no word of musl")
    return wrong, facts


if __name__ == "__main__":
    with open(sys.argv[-1], "rb") as file:
        problems, known = look(file.read())
    if "--tell" in sys.argv:
        print(", ".join(known), file=sys.stderr)
    print("\n".join(problems), end="\n" if problems else "")
    sys.exit(1 if problems else 0)
