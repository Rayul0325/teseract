#!/usr/bin/env python3
"""Row 2 and 3 of spec 18: how large the programs and the mod file are.

  size.py <mod .jar>                 the finished mod file with its four programs
  size.py <program> [<program> ...]  programs that are not in a jar yet

A size does not vary by chance, so one look is enough. MB is 1,000,000 bytes. Takes a second, on any computer.
"""
from __future__ import annotations

import sys
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from lib import measure

SYSTEMS = ("macos-arm64", "macos-x86_64", "windows-x86_64", "linux-x86_64")
PROGRAM_LIMIT, MOD_LIMIT = 10.0, 40.0
# What the first bytes of a program look like: Windows, Linux, Mac (one processor, and several).
PROGRAMS = (b"MZ", b"\x7fELF", b"\xcf\xfa\xed\xfe", b"\xca\xfe\xba\xbe")


def of_mod(jar: Path) -> dict:
    programs, strangers = {}, []
    with zipfile.ZipFile(jar) as file:
        for entry in file.infolist():
            system = entry.filename.split("/")[1] if entry.filename.startswith("teseract-core/") and entry.filename.count("/") == 2 else None
            with file.open(entry) as content:
                begins = content.read(4)
            if begins.startswith(PROGRAMS) and not entry.filename.endswith(".class"):
                if system in SYSTEMS and Path(entry.filename).stem == "teseract":
                    programs[system] = round(entry.file_size / 1e6, 3)
                else:
                    strangers.append(entry.filename)
    size = round(jar.stat().st_size / 1e6, 3)
    missing = [one for one in SYSTEMS if one not in programs]
    whole = measure.NOT_MEASURED if missing else measure.PASS if size <= MOD_LIMIT else measure.FAIL
    each = measure.PASS if programs and max(programs.values()) <= PROGRAM_LIMIT else measure.FAIL if programs else measure.NOT_MEASURED
    return {"mod_mb": size, "mod_limit_mb": MOD_LIMIT, "mod_verdict": whole, "programs_mb": programs, "program_limit_mb": PROGRAM_LIMIT, "programs_verdict": measure.worst([each] + [measure.NOT_MEASURED] * bool(missing)), "missing": missing, "other_programs_inside": strangers}


def main() -> int:
    files = [Path(one) for one in sys.argv[1:]]
    if not files or any(not one.is_file() for one in files):
        raise SystemExit(__doc__)
    if files[0].suffix == ".jar":
        result = of_mod(files[0])
        result["verdict"] = measure.worst([result["mod_verdict"], result["programs_verdict"]])
        plain = f"모드 파일 {result['mod_mb']}MB (목표 40MB 이하): {measure.PLAIN_WORD[result['mod_verdict']]}. 코어 {result['programs_mb']} (목표 10MB 이하): {measure.PLAIN_WORD[result['programs_verdict']]}"
    else:
        sizes = {str(one): round(one.stat().st_size / 1e6, 3) for one in files}
        result = {"programs_mb": sizes, "program_limit_mb": PROGRAM_LIMIT, "verdict": measure.PASS if max(sizes.values()) <= PROGRAM_LIMIT else measure.FAIL}
        plain = f"코어 {', '.join(f'{one}MB' for one in sizes.values())} (목표 10MB 이하): {measure.PLAIN_WORD[result['verdict']]}"
    return measure.emit({"what": "size", **result, "conditions": measure.conditions()}, plain)


if __name__ == "__main__":
    raise SystemExit(main())
