#!/usr/bin/env python3
"""The licences of everything of others that is inside the mod file.

  notices.py write              makes THIRD-PARTY-LICENSES.txt and the tables in THIRD-PARTY-NOTICES.md
  notices.py check [--jar F]    fails if they are out of date, or if something is shipped without an entry or under
                                a licence that is not on the list below. With --jar it opens the finished mod file.
  notices.py fetch              gets the texts that notices/parts.json names into notices/texts, from where it says

The crates come from cargo, for each of the four systems. Everything else is in notices/parts.json: what it is, which exact
files it covers, and where its texts are from. No text is written by hand except the notes. Needs cargo, which may
download the locked crates, and compiles nothing. scripts/package-mod.sh runs the check.
"""
import base64
import fnmatch
import hashlib
import io
import json
import re
import subprocess
import sys
import tarfile
import urllib.request
import zipfile
from pathlib import Path

TOP = Path(__file__).resolve().parent.parent
LICENSES, NOTICES = TOP / "THIRD-PARTY-LICENSES.txt", TOP / "THIRD-PARTY-NOTICES.md"
PARTS, TEXTS = TOP / "notices/parts.json", TOP / "notices/texts"

# What we may ship. In this order one is chosen if a part leaves the choice. No GPL, LGPL, AGPL or MPL.
ALLOWED = ["MIT", "BSD-2-Clause", "BSD-3-Clause", "Zlib", "ISC", "0BSD", "Apache-2.0", "Apache-2.0 WITH LLVM-exception", "Unlicense",
           "Unicode-3.0", "OFL-1.1", "FTL", "CC-BY-4.0"]
# Allowed for one part only, because somebody looked at that part.
ONLY_FOR = {
    "LicenseRef-Microsoft-Distributable-Code": "Microsoft C runtime",
}
# A few words that have to be in the text of a licence, so that no wrong file is taken.
WORDS = {"MIT": "Permission is hereby granted, free of charge", "Apache-2.0": "Apache License", "BSD-2-Clause": "Redistributions in binary form",
         "BSD-3-Clause": "Redistributions in binary form", "Zlib": "This software is provided 'as-is'", "Unlicense": "public domain",
         "Unicode-3.0": "UNICODE LICENSE V3", "OFL-1.1": "SIL OPEN FONT LICENSE", "FTL": "The FreeType Project LICENSE",
         "CC-BY-4.0": "Attribution 4.0 International",
         "Apache-2.0 WITH LLVM-exception": "LLVM Exceptions"}
SYSTEMS = {"aarch64-apple-darwin": "macos-arm64", "x86_64-apple-darwin": "macos-x86_64",
           "x86_64-pc-windows-msvc": "windows-x86_64", "x86_64-unknown-linux-musl": "linux-x86_64"}
BEGIN, END = "<!-- scripts/notices.py writes from here -->", "<!-- to here -->"

problems = []


def choose(expression, part):
    """The licences of an SPDX expression that we use, or None. `OR` leaves a choice and binds less than `AND`."""
    words = re.findall(r"[()]|[^\s()]+", expression.replace("/", " OR "))

    def either():
        found = [every()]
        while words and words[0] == "OR":
            words.pop(0)
            found.append(every())
        found = [one for one in found if one]
        order = ALLOWED + list(ONLY_FOR)
        return min(found, key=lambda one: (len(one), max(order.index(name) for name in one)), default=None)

    def every():
        found = one()
        while words and words[0] == "AND":
            words.pop(0)
            other = one()
            found = found + [name for name in other if name not in found] if found and other else None
        return found

    def one():
        if not words:
            return None
        name = words.pop(0)
        if name == "(":
            found = either()
            if words:
                words.pop(0)
            return found
        if words and words[0] == "WITH":
            words.pop(0)
            name += " WITH " + (words.pop(0) if words else "")
        return [name] if name in ALLOWED or ONLY_FOR.get(name) == part else None

    found = either()
    return None if words else found


def clean(text):
    lines = text.replace("\r\n", "\n").replace("\t", "    ").split("\n")
    return "\n".join(line.rstrip() for line in lines).strip("\n")


def crates():
    """The crates that are compiled into the program `teseract`, with the systems for which they are."""
    def cargo(*words):
        done = subprocess.run(["cargo", *words, "--locked", "--manifest-path", str(TOP / "core/Cargo.toml")], stdout=subprocess.PIPE, check=True)
        return done.stdout.decode("utf-8")

    packages = {(package["name"], package["version"]): package for package in json.loads(cargo("metadata", "--format-version", "1"))["packages"]}
    found = {}
    for triple, system in SYSTEMS.items():
        # Not what only tests or build scripts use, and no macros: they run in the compiler. The metadata alone would not do:
        # it also has what only the tests switch on.
        tree = cargo("tree", "-p", "teseract", "-e", "normal,no-proc-macro", "--target", triple, "--prefix", "none", "-f", "{p}")
        for name, version in sorted({tuple(line.split()[:2]) for line in tree.splitlines() if line.strip()}):
            one = name, version[1:]
            if packages[one]["source"] is not None:
                found.setdefault(one, {"package": packages[one], "systems": []})["systems"].append(system)
    if not found:
        sys.exit("cargo names no crates")
    return found


def crate_entry(name, version, package, systems):
    folder = Path(package["manifest_path"]).parent
    expression = package["license"] or "unknown"
    chosen = choose(expression, name)
    entry = {"name": name, "version": version, "license": expression, "chosen": chosen, "systems": systems, "crate": True,
             "url": f"https://crates.io/crates/{name}/{version.replace('+', '%2B')}", "authors": package["authors"], "texts": []}
    if not chosen:
        problems.append(f"{name} {version}: the licence '{expression}' is not on the list")
        return entry
    papers = {path.name: path for path in sorted(folder.iterdir()) if path.is_file() and re.match(r"(?i)(licen[cs]e|copying|copyright|notice|unlicense)", path.name)}
    texts = {file: clean(path.read_text("utf-8")) for file, path in papers.items()}
    for want in chosen:
        fits = [file for file, text in texts.items() if WORDS.get(want, "\0") in text]
        # The file with the whole name of the licence, or with the first word of it, or else the general one.
        names = [re.escape(want), re.escape(want.split("-")[0]) + r"(\.(txt|md))?$"]
        best = [file for name_ in names for file in fits if re.search(rf"(?i)[-_.]{name_}", file)]
        best += [file for file in fits if re.fullmatch(r"(?i)(licen[cs]e|copying)(\.(txt|md))?", file)]
        if not best:
            problems.append(f"{name} {version}: its package has no text of {want}")
            continue
        entry["texts"].append(texts[best[0]])
    entry["texts"] += [text for file, text in texts.items() if re.match(r"(?i)(notice|copyright)", file)]
    return entry


def part_entry(part, found):
    entry = dict(part, crate=False, texts=[])
    entry["chosen"] = choose(part["license"], part["name"])
    if not entry["chosen"]:
        problems.append(f"{part['name']}: the licence '{part['license']}' is not on the list")
        return entry
    for text in part["texts"]:
        if "crate" in text:
            of = [one["package"] for (name, _), one in found.items() if name == text["crate"]]
            if not of:
                problems.append(f"{part['name']}: there is no crate {text['crate']} any more")
                continue
            file = Path(of[0]["manifest_path"]).parent / text["file"]
        else:
            file = TEXTS / text["file"]
        if not file.is_file():
            problems.append(f"{part['name']}: {text['file']} is missing; notices.py fetch gets it")
            continue
        entry["texts"].append(clean(file.read_text("utf-8")))
    for name in entry["chosen"]:
        if name in WORDS and not any(WORDS[name] in text for text in entry["texts"]):
            problems.append(f"{part['name']}: none of its texts is {name}")
    return entry


def tied(data, found):
    """Versions that others decide. If one changes, somebody has to look at that part again."""
    now = {"rust": re.search(r"(?m)^rust=(\S+)", (TOP / "scripts/build-core.sh").read_text("utf-8"))[1]}
    now["zstd"] = next((version.split("+zstd.")[1] for (name, version) in found if name == "zstd-sys"), "none")
    imgui = re.search(r"(?m)^imgui_version=(\S+)", (TOP / "mod/fabric-26.4/gradle.properties").read_text("utf-8"))
    if imgui:
        now["imgui"] = imgui[1]
    built = json.loads((TOP / "mod/fabric-26.4/imgui/manifest.json").read_text("utf-8"))["imgui_java"]
    if built != data["made_for"]["imgui"]:
        problems.append(f"the native files in mod/fabric-26.4/imgui are for imgui-java {built}, not {data['made_for']['imgui']}")
    for what, version in now.items():
        if data["made_for"].get(what) != version:
            problems.append(f"notices/parts.json was made for {what} {data['made_for'].get(what)}, but {version} is shipped: look at those parts again")


def where(entry):
    if not entry["crate"]:
        return entry["where"]
    return "the core" if len(entry["systems"]) == len(SYSTEMS) else "the core for " + ", ".join(entry["systems"])


def make():
    data = json.loads(PARTS.read_text("utf-8"))
    found = crates()
    tied(data, found)
    entries = [crate_entry(name, version, one["package"], one["systems"]) for (name, version), one in sorted(found.items())]
    parts = [part_entry(part, found) for part in data["parts"]]
    numbers, users = {}, {}
    for entry in entries + parts:
        for text in dict.fromkeys(entry["texts"]):
            number = numbers.setdefault(text, len(numbers) + 1)
            users.setdefault(number, []).append(f"{entry['name']} {entry['version']}".strip())
    rule = "=" * 100
    out = ["Software, fonts and data of others in Teseract", "", "Made by scripts/notices.py. Do not change it by hand.", "",
           "Teseract itself is under the Apache License 2.0, see LICENSE. The parts below are inside its mod file, most of them in the",
           "core programs in teseract-core/. Each names the texts, further down, that belong to it. Where a part leaves the choice",
           "between licences, the one behind \"used under\" is ours.", ""]
    for credit in data["credits"]:
        out += [credit, ""]
    for title, some in (("In the core and the mod", parts), ("Rust crates in the core", entries)):
        out += [rule, title, rule, ""]
        for entry in some:
            chosen = " AND ".join(entry["chosen"] or ["?"])
            out.append(f"{entry['name']} {entry['version']}".strip())
            out.append(f"    in: {where(entry)}")
            out.append(f"    licence: {entry['license']}" + ("" if chosen == entry["license"] else f"; used under {chosen}"))
            if entry.get("authors"):
                out.append("    authors: " + ", ".join(re.sub(r"\s*<[^>]*>", "", name) for name in entry["authors"]))
            out.append(f"    from: {entry['url']}")
            out += [f"    {line}" for line in entry.get("note", [])]
            if entry["texts"]:
                out.append("    texts: " + ", ".join(str(numbers[text]) for text in dict.fromkeys(entry["texts"])))
            out.append("")
    for text, number in numbers.items():
        out += [rule, f"Text {number}, for: " + ", ".join(users[number]), rule, "", text, ""]
    return data, entries, parts, "\n".join(out)


def table(data, entries, parts):
    """The part of THIRD-PARTY-NOTICES.md that follows from the lists."""
    systems = {"macos-arm64": "맥", "macos-x86_64": "맥", "windows-x86_64": "윈도우", "linux-x86_64": "리눅스"}
    words = {"AND": "그리고", "OR": "또는"}
    korean = lambda text: re.sub(r"\b(AND|OR)\b", lambda word: words[word[0]], text)
    said = lambda text: data["ko"].get(text, korean(text))
    out = [BEGIN, "", "### 편집기와 코어에 든 것", "", "| 부품 | 쓰는 곳 | 이용 조건 | 우리가 고른 것 |", "|---|---|---|---|"]
    out += [f"| {part['name']} {part['version']}".rstrip() + f" | {part['ko']} | {said(part['license'])} | {said(' AND '.join(part['chosen'] or ['?']))} |" for part in parts]
    out += ["", "### 코어에 든 Rust 크레이트", "", "| 크레이트 | 어느 코어에 | 이용 조건 | 우리가 고른 것 |", "|---|---|---|---|"]
    for one in entries:
        place = "모두" if len(one["systems"]) == len(SYSTEMS) else ", ".join(dict.fromkeys(systems[system] for system in one["systems"]))
        out.append(f"| {one['name']} {one['version']} | {place} | {korean(one['license'])} | {korean(' AND '.join(one['chosen'] or ['?']))} |")
    return "\n".join(out + ["", END])


def with_table(old, new):
    if old.count(BEGIN) != 1 or old.count(END) != 1:
        sys.exit(f"{NOTICES.name} has lost the lines that say where the tables are")
    return old[:old.index(BEGIN)] + new + old[old.index(END) + len(END):]


def check_tree(data):
    """The same for the files of others that lie here, so that nobody learns of it only when the mod file is made."""
    for part in data["parts"]:
        for name, sha in part.get("files", {}).items():
            file = TOP / "mod/fabric-26.4/src/main/resources" / name
            if file.is_file() and hashlib.sha256(file.read_bytes()).hexdigest() != sha:
                problems.append(f"{file.relative_to(TOP)} is not the file for which the entry of {part['name']} was made: is everything new in it covered by the same licence? Then its checksum belongs into notices/parts.json")


def check_jar(file, data):
    """Everything in the finished file that is not a class or a text of ours needs an entry with exactly this content."""
    known = {}
    for part in data["parts"]:
        files = dict(part.get("files", {}))
        if "manifest" in part:
            for one in json.loads((TOP / part["manifest"]).read_text("utf-8"))["files"]:
                files[one["file"].split("/", 1)[1]] = one["sha256"]
        for name, sha in files.items():
            known[name] = (part["name"], sha)

    def look(jar, inside):
        for name in jar.namelist():
            if name.endswith("/") or (not inside and name.startswith("teseract-core/")):
                continue
            content, full = jar.read(name), f"{inside}{name}"
            if name.lower().endswith((".jar", ".zip")):
                if not any(fnmatch.fnmatchcase(name, wanted) for part in data["parts"] for wanted in part.get("jars", [])):
                    problems.append(f"{full} is shipped, but notices/parts.json has no entry for it")
                look(zipfile.ZipFile(io.BytesIO(content)), full + "!")
            elif name.endswith(".class"):
                if not inside and not name.startswith("teseract/"):
                    problems.append(f"{full} is not a class of ours, and has no entry")
            elif b"\0" in content or full in known:
                part, sha = known.get(full, (None, None))
                if part is None:
                    if not any(fnmatch.fnmatchcase(full, own) for own in data["our_own_files"]):
                        problems.append(f"{full} has no entry in notices/parts.json; if we made it ourselves, it belongs to our_own_files there")
                elif hashlib.sha256(content).hexdigest() != sha:
                    problems.append(f"{full} is not the file for which the entry of {part} was made")

    with zipfile.ZipFile(file) as jar:
        for paper in (LICENSES, NOTICES):
            if paper.name not in jar.namelist() or jar.read(paper.name) != paper.read_bytes():
                problems.append(f"{paper.name} in the mod file is missing or old")
        look(jar, "")
        for part in data["parts"]:
            if "manifest" in part and any(name in part["jars"] for name in jar.namelist()):
                problems.extend(f"{name} is missing in the mod file" for name, (owner, _) in known.items() if owner == part["name"] and name not in jar.namelist())


def fetch():
    """Gets the texts anew. Git shows whether one has changed."""
    downloads = {}
    for part in json.loads(PARTS.read_text("utf-8"))["parts"]:
        for text in part["texts"]:
            if "from" not in text:
                continue
            address, _, path = text["from"].partition("!")
            if address not in downloads:
                request = urllib.request.Request(address, headers={"User-Agent": "notices.py"})
                with urllib.request.urlopen(request, timeout=120) as answer:
                    downloads[address] = answer.read()
                if address.endswith("?format=TEXT"):  # what android.googlesource.com calls text
                    downloads[address] = base64.b64decode(downloads[address])
            content = downloads[address]
            if path:
                with tarfile.open(fileobj=io.BytesIO(content)) as archive:
                    content = archive.extractfile(path).read()
            content = clean(content.decode("utf-8"))
            if "between" in text:
                first, last = text["between"]
                start = content.index(first)
                content = content[start:content.index(last, start) + len(last)]
                content = clean(re.sub(r"(?m)^ ?(\*/?|//) ?", "", content))
            file = TEXTS / text["file"]
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_text(content + "\n", "utf-8")
            print(file.relative_to(TOP))


def main():
    arguments = sys.argv[1:]
    if arguments == ["fetch"]:
        return fetch()
    if arguments != ["write"] and (arguments[:1] != ["check"] or arguments[1:2] not in ([], ["--jar"]) or len(arguments) not in (1, 3)):
        sys.exit(__doc__)
    data, entries, parts, text = make()
    notices = NOTICES.read_text("utf-8")
    fresh = with_table(notices, table(data, entries, parts))
    if arguments == ["write"]:
        if not problems:
            LICENSES.write_text(text, "utf-8")
            NOTICES.write_text(fresh, "utf-8")
    else:
        check_tree(data)
        if not LICENSES.is_file() or LICENSES.read_text("utf-8") != text:
            problems.append(f"{LICENSES.name} is out of date: scripts/notices.py write")
        if notices != fresh:
            problems.append(f"{NOTICES.name} is out of date: scripts/notices.py write")
        if len(arguments) == 3:
            check_jar(arguments[2], data)
    if problems:
        sys.exit("notices: " + "\nnotices: ".join(problems))
    print(f"notices: {len(entries)} crates and {len(parts)} other parts, all with their licences")


main()
