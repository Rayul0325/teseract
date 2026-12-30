"""The work behind public-copy.sh. Read that first."""
import argparse
import getpass
import io
import os
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import tomllib
import zipfile
from pathlib import Path

TOP = Path(__file__).resolve().parent.parent
# The only folder that this script ever empties.
OUT = TOP / "build/public/Teseract"
RULES = tomllib.loads((TOP / "scripts/public-copy.toml").read_text(encoding="utf-8"))
LARGE = 5 << 20
# Our own place on GitHub, which has the name of the owner in it. Nothing longer that only begins like it.
# In the squeezed pixels of a picture of some MB, any three letters come up by chance. Of five that happens once in ten thousand pictures.
LONG_ENOUGH = 5
OURS = re.compile(re.escape(RULES["repository"]) + r"(?![\w-]|\.\w)", re.IGNORECASE)
# Names of computers that say nothing about anybody.
PLAIN = {"mac", "windows", "linux", "wsl", "sh", "*"}
LICENCE_TEXTS = ("THIRD-PARTY-LICENSES.txt", "notices/", "mod/fabric-26.4/src/main/resources/assets/teseract-editor/licenses/")

SECRETS = {
    "a private key": r"-----BEGIN [A-Z ]*PRIVATE KEY",
    "a key of AWS": r"\b(?:AKIA|ASIA)[0-9A-Z]{16}\b",
    "a token of GitHub": r"\b(?:gh[pousr]_[A-Za-z0-9]{30,}|github_pat_[A-Za-z0-9_]{30,})",
    "a token of GitLab": r"\bglpat-[A-Za-z0-9_-]{18,}",
    "a key of an AI service": r"\bsk-(?:ant-|proj-)?[A-Za-z0-9_-]{24,}",
    "a key of Google": r"\bAIza[0-9A-Za-z_-]{35}\b",
    "a token of Slack": r"\bxox[abeoprs]-[A-Za-z0-9-]{10,}",
    "a token of npm or PyPI": r"\b(?:npm_[A-Za-z0-9]{36}|pypi-[A-Za-z0-9_-]{40,})",
    "a web hook": r"https://(?:hooks\.slack\.com/services|(?:\w+\.)?discord(?:app)?\.com/api/webhooks)/\S{10,}",
    "a signed token": r"\beyJ[A-Za-z0-9_-]{15,}\.eyJ[A-Za-z0-9_-]{15,}\.[A-Za-z0-9_-]{10,}",
    "something called a secret": r"(?i)\b(?:api[_-]?key|secret|token|passw(?:or)?d)\b[\"']?\s*[:=]\s*[\"'][A-Za-z0-9/+_=-]{24,}[\"']",
}
HOMES = re.compile(r"(?:/Users/|/home/|[A-Za-z]:(?:\\\\|\\|/)Users(?:\\\\|\\|/))([^/\\\"'`<>:|,;)]+)")
MAIL = re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,}")
ADDRESS = re.compile(r"(?<![\w.])(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(?![\w.])")
# What a picture may consist of. Anything else can tell a program, a time or a place.
CHUNKS = {b"IHDR", b"PLTE", b"IDAT", b"IEND", b"tRNS", b"gAMA", b"sRGB", b"pHYs", b"cHRM", b"sBIT", b"bKGD"}
WEBP_CHUNKS = {b"VP8 ", b"VP8L", b"VP8X", b"ANIM", b"ANMF", b"ALPH"}


def git(*args: str, at: Path = TOP, **more) -> str:
    return subprocess.run(["git", "-C", str(at), *args], check=True, capture_output=True, text=True, **more).stdout


def private_names() -> dict[str, str]:
    """What must not go out, and where it is written. The values are never printed."""
    local = Path(git("rev-parse", "--path-format=absolute", "--git-common-dir").strip()).parent / "docs/local"
    names: dict[str, str] = {}
    listed = local / "private-names.txt"
    if not listed.is_file() or not (local / "computers.conf").is_file():
        raise SystemExit("docs/local/private-names.txt (one name in a line) or docs/local/computers.conf is missing, so nobody can say what is private")
    for number, line in enumerate(listed.read_text(encoding="utf-8").splitlines(), 1):
        if line.strip() and not line.startswith("#"):
            names[line.strip()] = f"line {number} of private-names.txt"
    for line in (local / "computers.conf").read_text(encoding="utf-8").splitlines():
        if not line.lstrip().startswith("#"):
            found = re.findall(r"\bfar=(\S+?);?(?:\s|$)", line)
            if label := re.match(r"\s*([\w* |.-]+)\)", line):
                found += re.split(r"[\s|]+", label[1])
            names |= {one.strip(";'\""): "a computer of computers.conf" for one in found}
    for line in set(git("log", "--all", "--format=%an%n%ae%n%cn%n%ce").splitlines()):
        names |= {line: "somebody in our history", line.replace(" ", ""): "somebody in our history"}
        if "@" in line:
            names[line.split("@")[0]] = "a mail address in our history"
    names[RULES["repository"].split("/")[-2]] = "the account of the owner"
    names |= {getpass.getuser(): "the user of this computer", socket.gethostname().split(".")[0]: "the name of this computer"}
    # GitHub's own name in merge commits, and the AI that the README names.
    return {name: where for name, where in names.items() if len(name) > 2 and name.lower() not in PLAIN | {"github", "noreply", "claude"}}


def finder(name: str) -> re.Pattern:
    if name.isascii():
        return re.compile(rf"(?<![0-9a-z]){re.escape(name.lower())}(?![0-9a-z])")
    return re.compile(re.escape(name.lower()))


class Gate:
    def __init__(self, folder: Path, names: dict[str, str]):
        self.folder, self.names, self.problems = folder, [(finder(name), where, len(name.encode()) >= LONG_ENOUGH) for name, where in names.items()], []

    def bad(self, kind: str, where: str) -> None:
        self.problems.append((kind, where))

    def files(self) -> list[tuple[str, Path]]:
        every = ((path.relative_to(self.folder), path) for path in self.folder.rglob("*"))
        return sorted((name.as_posix(), path) for name, path in every if name.parts[0] != ".git" and (path.is_symlink() or not path.is_dir()))

    def text(self, name: str, text: str, where: str, by_chance: bool = False) -> None:
        """One line, or a readable part of a file that is no text."""
        for harmless in RULES["made_up"]:
            text = text.replace(harmless, " ")
        text_without_us = OURS.sub(" ", text)
        for kind, shape in SECRETS.items():
            if re.search(shape, text):
                self.bad(f"looks like {kind}", where)
        low = text_without_us.lower()
        if not any(name == one["file"] and text.strip() == one["line"] for one in RULES["allow"]):
            for shape, told, is_long in self.names:
                if (is_long or not by_chance) and shape.search(low):
                    self.bad(f"private name ({told})", where)
        if any(home.strip() not in RULES["made_up_users"] for home in HOMES.findall(text)):
            self.bad("the home folder of somebody", where)
        if not name.startswith(LICENCE_TEXTS) and any(not re.search(r"@(?:[\w-]+\.)*example\.(?:com|org|net)$", mail) for mail in MAIL.findall(text)):
            self.bad("a mail address", where)
        for parts in ADDRESS.findall(text):
            a, b, c, _ = map(int, parts)
            if max(map(int, parts)) < 256 and a not in (0, 127, 255) and (a, b, c) not in ((192, 0, 2), (198, 51, 100), (203, 0, 113)):
                self.bad("the address of a computer", where)

    def content(self, name: str, data: bytes, where: str) -> None:
        is_picture = data[:8] == b"\x89PNG\r\n\x1a\n" or data[:4] == b"RIFF" and data[8:12] == b"WEBP"
        if data[:8] == b"\x89PNG\r\n\x1a\n":
            at = 8
            while at + 8 <= len(data):
                if data[at + 4:at + 8] not in CHUNKS:
                    self.bad("a picture that says more than its pixels", f"{where} ({data[at + 4:at + 8].decode('latin-1')})")
                at += 12 + int.from_bytes(data[at:at + 4], "big")
        elif data[:4] == b"RIFF" and data[8:12] == b"WEBP":
            at = 12
            while at + 8 <= len(data):
                if data[at:at + 4] not in WEBP_CHUNKS:
                    self.bad("a picture that says more than its pixels", f"{where} ({data[at:at + 4].decode('latin-1')})")
                size = int.from_bytes(data[at + 4:at + 8], "little")
                # A frame of a moving picture has parts of its own behind 16 bytes about its place and time.
                at += 24 if data[at:at + 4] == b"ANMF" else 8 + size + size % 2
        elif data[:3] == b"\xff\xd8\xff" or data[4:8] == b"ftyp":
            self.bad("a photo or film, whose hidden data nobody reads here", where)
        if data[:4] == b"PK\x03\x04":
            with zipfile.ZipFile(io.BytesIO(data)) as inside:
                for one in inside.namelist():
                    self.text(name, one, f"{where}!{one}")
                    self.content(name, inside.read(one), f"{where}!{one}")
        try:
            lines = None if b"\0" in data else data.decode("utf-8").splitlines()
        except UnicodeDecodeError:
            lines = None
        if lines is not None:
            for number, line in enumerate(lines, 1):
                self.text(name, line, f"{where}:{number}")
            return
        found = {one.decode("utf-8", "replace") for one in re.findall(rb"[\x20-\x7e\x80-\xff]{6,}", data)}
        found |= {one.decode("utf-16-le", "replace") for one in re.findall(rb"(?:[\x20-\x7e]\0){6,}", data)}
        for one in found:
            # Between other bytes, short words and numbers with points come up by chance.
            if len(one) > 20 or any(mark in one for mark in "/\\@ -="):
                self.text(name, ADDRESS.sub("", one), f"{where} (inside)", by_chance=is_picture)

    def run(self) -> list[tuple[str, str]]:
        for name, path in self.files():
            self.text(name, name, f"the name {name}")
            if path.is_symlink():
                self.bad("a link instead of a file", name)
                continue
            size = path.stat().st_size
            if size > LARGE and name not in RULES["large"]:
                self.bad(f"larger than {LARGE >> 20} MB", f"{name} ({size / (1 << 20):.1f} MB)")
            self.content(name, path.read_bytes(), name)
        for name, links in RULES["links"].items():
            path = self.folder / name
            text = path.read_text(encoding="utf-8") if path.is_file() else ""
            for link in links:
                if not re.search(re.escape(RULES["repository"] + link) + r"(?![\w/-])", text):
                    self.bad("a way to reach us is missing", f"{name} needs {RULES['repository']}{link}")
        return sorted(set(self.problems))

    def commit(self, raw: str) -> list[tuple[str, str]]:
        """A commit as Git keeps it: who wrote it, who put it in, and every line of its message, so also `Co-Authored-By:`."""
        head, _, message = raw.partition("\n\n")
        lines = head.splitlines()
        us = f"{RULES['name']} <{RULES['mail']}>"
        for part in ("author", "committer"):
            said = [line for line in lines if line.startswith(part + " ")]
            if len(said) != 1 or not re.fullmatch(rf"{part} {re.escape(us)} \d+ \+0000", said[0]):
                self.bad(f"the {part} of the commit is not {us}, or the time zone is told", "the first commit")
        if odd := {line.split(" ")[0] for line in lines} - {"tree", "author", "committer"}:
            self.bad("the commit says more than it should", f"the first commit ({', '.join(sorted(odd))})")
        for number, line in enumerate(message.splitlines(), 1):
            self.text("", line, f"the message of the first commit, line {number}")
            if re.match(r"[\w-]+-by:", line, re.IGNORECASE):
                self.bad("the message names somebody", f"the message of the first commit, line {number}")
        return sorted(set(self.problems))


def planted(names: dict[str, str]) -> None:
    """Proves that the gate sees what it should: one fake of every kind, put together here so that this file has none."""
    long = "A1b2C3d4E5f6G7h8I9j0" * 3
    fakes = {
        "a private key": "-----BEGIN " + "RSA PRIVATE KEY-----",
        "a key of AWS": "AKIA" + "Z7" * 8,
        "a token of GitHub": "ghp" + "_" + long[:36],
        "a token of GitLab": "glpat" + "-" + long[:20],
        "a key of an AI service": "sk" + "-ant-" + long[:40],
        "a key of Google": "AIza" + long[:35],
        "a token of Slack": "xoxb" + "-1234567890-abc",
        "a token of npm or PyPI": "npm" + "_" + long[:36],
        "a web hook": "https://hooks.slack.com" + "/services/" + long[:20],
        "a signed token": ".".join(["ey" + "J" + long[:20], "ey" + "J" + long[:20], long[:20]]),
        "something called a secret": 'api_key = "' + long[:30] + '"',
    }
    if set(fakes) != set(SECRETS):
        raise SystemExit("every shape of a secret needs its fake")
    expected = {f"looks like {kind}" for kind in fakes}
    with tempfile.TemporaryDirectory() as made:
        folder = Path(made)
        for number, text in enumerate(fakes.values()):
            (folder / f"{number}.txt").write_text(f"one\nx {text} y\n", encoding="utf-8")
        every = list(names)
        for number, name in enumerate(every):
            (folder / f"name-{number}.md").write_text(f"one\n그것은 {name.upper()}, 이다\n", encoding="utf-8")
        with zipfile.ZipFile(folder / "in.jar", "w") as jar:
            jar.writestr("deep.txt", f"by {every[0]} there")
        (folder / "tool.bin").write_bytes(b"\0\1\2built in /Users/" + b"somebody/work\0\3")
        (folder / "home.txt").write_text("C:\\Users\\" + "somebody\\x", encoding="utf-8")
        (folder / "mail.txt").write_text("someone" + "@" + "somewhere.kr", encoding="utf-8")
        (folder / "address.txt").write_text("10.20" + ".30.40", encoding="utf-8")
        (folder / "a.png").write_bytes(b"\x89PNG\r\n\x1a\n" + (4).to_bytes(4, "big") + b"tEXt" + b"a\0bc" + bytes(4))
        inner = b"XMP " + (4).to_bytes(4, "little") + b"<x/>"
        frame = b"ANMF" + (16 + len(inner)).to_bytes(4, "little") + bytes(16) + inner
        (folder / "a.webp").write_bytes(b"RIFF" + (4 + len(frame)).to_bytes(4, "little") + b"WEBP" + frame)
        # Names among the pixels: the long ones are seen there, too.
        for number, name in enumerate(every):
            pixels = b"\0\1/ " + name.encode() + b" /\0\1"
            (folder / f"pixels-{number}.webp").write_bytes(b"RIFF" + (12 + len(pixels)).to_bytes(4, "little") + b"WEBPVP8 " + len(pixels).to_bytes(4, "little") + pixels)
        (folder / "big").write_bytes(b"\0" * (LARGE + 1))
        (folder / "link").symlink_to("big")
        found = Gate(folder, names).run()
    kinds, places = {kind for kind, _ in found}, {where for _, where in found}
    expected |= {"the home folder of somebody", "a mail address", "the address of a computer", "a picture that says more than its pixels", f"larger than {LARGE >> 20} MB", "a link instead of a file", "a way to reach us is missing"}
    missed = [kind for kind in expected if kind not in kinds]
    missed += [names[name] for number, name in enumerate(every) if not any(kind == f"private name ({names[name]})" and where == f"name-{number}.md:2" for kind, where in found)]
    missed += [f"{names[name]}, among pixels" for number, name in enumerate(every) if len(name.encode()) >= LONG_ENOUGH and not any(kind == f"private name ({names[name]})" and where == f"pixels-{number}.webp (inside)" for kind, where in found)]
    missed += [place for place in ("a.png (tEXt)", "a.webp (XMP )", "in.jar!deep.txt:1", "tool.bin (inside)", "home.txt:1") if place not in places]
    # The same for the commit.
    us, when = f"{RULES['name']} <{RULES['mail']}>", "1798400000 +0000"
    other = f"{RULES['name']} <" + "someone" + "@" + "somewhere.kr>"
    good = f"tree {'0' * 40}\nauthor {us} {when}\ncommitter {us} {when}\n\n{RULES['message']}\n"
    spoiled = {
        "another author": good.replace(f"author {us}", f"author {other}"),
        "another committer": good.replace(f"committer {us}", f"committer {other}"),
        "a time zone": good.replace("+0000", "+0900", 1),
        "a trailer": good + f"\nCo-Authored-By: {other}\n",
        "a trailer by us": good + f"\nSigned-off-by: {us}\n",
        "a name in the message": good + f"\nfor {every[0]}\n",
        "a commit before it": good.replace("author", f"parent {'0' * 40}\nauthor", 1),
    }
    missed += [what for what, raw in spoiled.items() if not Gate(TOP, names).commit(raw)]
    if false := Gate(TOP, names).commit(good):
        raise SystemExit(f"the gate would refuse the right commit: {false}")
    # Our own place is allowed, and nothing that only looks like it.
    place = RULES["repository"]
    for text, fine in {f"see {place}/issues.": True, f"{place}.": True, f"{place}-other": False, place.rsplit("/", 1)[0] + "/other": False}.items():
        look = Gate(TOP, names)
        look.text("", text, "")
        if fine == bool(look.problems):
            missed.append(f"the address {text}")
    if missed:
        raise SystemExit(f"the gate is blind for {missed}")
    print(f"the gate sees all {len(expected)} kinds of planted fakes, {len(spoiled)} spoiled commits, and each of the {len(every)} private names")


def mend(folder: Path) -> None:
    for one in RULES["leave_out"]:
        path = folder / one
        if not path.exists():
            raise SystemExit(f"public-copy.toml leaves out {one}, which is not there")
        shutil.rmtree(path) if path.is_dir() else path.unlink()
    for one in RULES["section"]:
        path = folder / one["file"]
        parts = re.split(r"(?m)^(?=## )", path.read_text(encoding="utf-8"))
        keep = [part for part in parts if part.split("\n", 1)[0] != f"## {one['heading']}"]
        if len(keep) != len(parts) - 1:
            raise SystemExit(f"{one['file']} has no section \"{one['heading']}\", or more than one")
        path.write_text("".join(keep), encoding="utf-8")
    for one in RULES["mend"]:
        for name in one["files"]:
            path = folder / name
            text = path.read_text(encoding="utf-8")
            if text.count(one["from"]) != 1:
                raise SystemExit(f"{name}: \"{one['from'][:70]}\" is there {text.count(one['from'])} times instead of once")
            path.write_text(text.replace(one["from"], one["to"]), encoding="utf-8")


def loose_ends(folder: Path) -> list[tuple[str, str]]:
    """Links that lead nowhere, words about what stayed out, and commits that only our history has."""
    found = []
    commits: dict[str, bool] = {}
    for path in sorted(folder.rglob("*")):
        name = path.relative_to(folder).as_posix()
        if not path.is_file() or name.startswith(LICENCE_TEXTS):
            continue
        try:
            lines = path.read_text(encoding="utf-8").splitlines()
        except UnicodeDecodeError:
            continue
        for number, line in enumerate(lines, 1):
            where = f"{name}:{number}"
            if name.endswith(".md"):
                for target in re.findall(r"\]\(<?([^)\s>]+)>?(?:\s+\"[^\"]*\")?\)", line):
                    to = target.split("#")[0]
                    if to and not re.match(r"[a-z]+:", to) and not (path.parent / to).exists():
                        found.append(("a link that leads nowhere", f"{where} -> {to}"))
            for word in RULES["gone"]:
                if re.search(word, line):
                    found.append(("a word about something that stayed out", f"{where} ({word})"))
            if name.endswith((".md", ".rs", ".java", ".py", ".sh", ".gradle", ".toml")):
                for one in re.findall(r"(?<![\w#.-])[0-9a-f]{7,40}(?![\w.-])", line):
                    if one not in commits:
                        commits[one] = subprocess.run(["git", "-C", str(TOP), "cat-file", "-e", one + "^{commit}"], capture_output=True).returncode == 0
                    if commits[one]:
                        found.append(("a commit that only our history has", where))
    return found


def commit(folder: Path, names: dict[str, str]) -> list[tuple[str, str]]:
    """One commit that knows nothing of this computer: no settings, no hooks, no time zone."""
    name, mail = RULES["name"], RULES["mail"]
    clean = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
    clean |= {"GIT_CONFIG_GLOBAL": os.devnull, "GIT_CONFIG_NOSYSTEM": "1", "TZ": "UTC", "GIT_AUTHOR_NAME": name, "GIT_AUTHOR_EMAIL": mail, "GIT_COMMITTER_NAME": name, "GIT_COMMITTER_EMAIL": mail}
    # Git tidies up in the background after a commit, and whoever replaces the copy then would stumble over it.
    clean |= {"GIT_CONFIG_COUNT": "2", "GIT_CONFIG_KEY_0": "maintenance.auto", "GIT_CONFIG_VALUE_0": "false", "GIT_CONFIG_KEY_1": "gc.auto", "GIT_CONFIG_VALUE_1": "0"}
    git("init", "-q", "-b", "main", "--template=", at=folder, env=clean)
    git("add", "-A", at=folder, env=clean)
    if "!!" in (ignored := git("status", "--short", "--ignored", at=folder, env=clean)):
        raise SystemExit(f"files that .gitignore keeps out of the new repository:\n{ignored}")
    git("commit", "-q", "-m", RULES["message"], at=folder, env=clean)
    if git("for-each-ref", "--format=%(refname)", at=folder, env=clean).split() != ["refs/heads/main"] or git("remote", at=folder, env=clean):
        raise SystemExit("there is more than the branch main, or a remote")
    return Gate(folder, names).commit(git("cat-file", "commit", "HEAD", at=folder, env=clean))


def begin() -> None:
    """Only a copy that this script made may be replaced, never one that somebody has gone on with."""
    if OUT.exists():
        if (OUT / ".git").exists() and (git("remote", at=OUT) or len(git("rev-list", "--all", at=OUT).split()) > 1 or git("status", "--short", at=OUT)):
            raise SystemExit(f"somebody has worked in {OUT}. Move it away first.")
        # First out of the way in one step, so that no half of an old copy can become part of a new one.
        old = Path(tempfile.mkdtemp(prefix="old-", dir=OUT.parent))
        OUT.rename(old / "copy")
        shutil.rmtree(old)
    OUT.mkdir(parents=True)


def main() -> int:
    parser = argparse.ArgumentParser(prog="public-copy.sh", description="see the head of public-copy.sh")
    parser.add_argument("commit")
    parser.add_argument("--commit", dest="first", action="store_true")
    args = parser.parse_args()
    at = git("rev-parse", "--verify", args.commit + "^{commit}").strip()
    names = private_names()
    planted(names)
    begin()
    archive = subprocess.run(["git", "-C", str(TOP), "archive", at], check=True, capture_output=True).stdout
    subprocess.run(["tar", "-x", "-C", str(OUT)], input=archive, check=True)
    before = sum(1 for one in OUT.rglob("*") if one.is_file())
    mend(OUT)
    problems = Gate(OUT, names).run() + loose_ends(OUT)
    after = [one for one in OUT.rglob("*") if one.is_file()]
    print(f"{at[:12]}: {len(after)} of {before} files, {sum(one.stat().st_size for one in after) / (1 << 20):.1f} MB, in {OUT}")
    if args.first and not problems:
        problems = commit(OUT, names)
    if problems:
        for kind, where in problems:
            print(f"  STOP  {kind}: {where}")
        print(f"{len(problems)} problems. This must not become public.")
        return 1
    if args.first:
        print(f"one commit on main by {RULES['name']} <{RULES['mail']}>, no remote")
    print("nothing found. Whoever makes it public looks at it once more.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
