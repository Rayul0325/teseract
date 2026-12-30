#!/usr/bin/env python3
"""Throw-away: games of any version for the import trial (docs/spikes/import.md). Everything is downloaded into run/ beside this file,
from Mojang, Fabric and Modrinth, and never committed.

  lab.py world  <version> <name> [--build <file with server commands>]     a world made by that version's server
  lab.py serve  <version> <world> [--port 25590]                            the same world as a server on this computer only
  lab.py play   <version> <instance> [--world <name> | --join <port>] [--mods <slug>=<version id> ...] [--jars <file> ...] -- <orders>
Orders: look:<x>,<y>,<z>,<yaw>,<pitch>  wait:<s>  names  key:<name>  click:<widget>  at:<x>,<y>  type:<text>  picture:<file>  shown:<file>  run:<command>  walk:<s>  until:<widget>
"""
from __future__ import annotations

import argparse
import concurrent.futures
import hashlib
import json
import os
import platform
import shutil
import signal
import subprocess
import sys
import tarfile
import time
import urllib.parse
import urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
RUN = HERE / "run"
MAC = platform.system() == "Darwin"
AGENT = {"User-Agent": "generic-minecraft-test-client/1.0"}
LOADER = "0.20.1"
PLAYER = ("Tester", "00000000-0000-4000-8000-000000000001")


def fetch(url: str, to: Path, sha1: str | None = None, sha512: str | None = None, sha256: str | None = None) -> Path:
    if to.exists():
        return to
    to.parent.mkdir(parents=True, exist_ok=True)
    for turn in range(6):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers=AGENT), timeout=60) as answer:
                data = answer.read()
            for kind, wanted in (("sha1", sha1), ("sha512", sha512), ("sha256", sha256)):
                if wanted and hashlib.new(kind, data).hexdigest() != wanted:
                    raise OSError(f"{url}: wrong {kind}")
            part = to.with_name(to.name + ".part")
            part.write_bytes(data)
            part.replace(to)
            return to
        except OSError:
            if turn == 5:
                raise
            time.sleep(2 + turn * 3)
    raise AssertionError


def ask(url: str):
    with urllib.request.urlopen(urllib.request.Request(url, headers=AGENT), timeout=60) as answer:
        return json.load(answer)


def about(version: str) -> dict:
    file = RUN / "versions" / f"{version}.json"
    if not file.exists():
        every = ask("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json")["versions"]
        fetch(next(one["url"] for one in every if one["id"] == version), file)
    return json.loads(file.read_text())


def java(major: int) -> Path:
    if MAC and major == 8:
        major = 17  # There is no 8 for Apple's processors.
    if major >= 25 or not MAC and major >= 21:
        return Path(os.environ["JAVA_HOME"]) / "bin/java"
    home = RUN / f"jdk{major}"
    if not home.exists():
        system = "mac/aarch64" if MAC else "linux/x64"
        tgz = fetch(f"https://api.adoptium.net/v3/binary/latest/{major}/ga/{system}/jdk/hotspot/normal/eclipse", RUN / f"jdk{major}.tgz")
        with tarfile.open(tgz) as file:
            file.extractall(RUN / f"jdk{major}.new")
        next((RUN / f"jdk{major}.new").iterdir()).rename(home)
        tgz.unlink()
    return home / ("Contents/Home/bin/java" if MAC else "bin/java")


def fits(rules: list[dict] | None) -> bool:
    if not rules:
        return True
    allowed = False
    for rule in rules:
        if "features" in rule:
            return False
        system = rule.get("os", {})
        if system.get("name", "osx") == "osx" and system.get("arch", "arm64") == "arm64":
            allowed = rule["action"] == "allow"
    return allowed


def libraries(version: str) -> list[Path]:
    paths: dict[str, Path] = {}
    every = about(version)["libraries"]
    if MAC and about(version)["javaVersion"]["majorVersion"] == 8:
        # Its LWJGL knows no Apple processor; that of 1.21.1 has the same methods.
        lwjgl = [one for one in about("1.21.1")["libraries"] if one["name"].startswith("org.lwjgl")]
        every = [one for one in every if not one["name"].startswith("org.lwjgl")] + [one for one in lwjgl if "natives" not in one["name"] or one["name"].endswith("macos-arm64")]
    for one in every:
        file = one["downloads"].get("artifact")
        if not file or not fits(one.get("rules")) or "natives-macos" in one["name"] and not one["name"].endswith("arm64") and any(other["name"] == one["name"] + "-arm64" for other in about(version)["libraries"]):
            continue
        paths[one["name"]] = fetch(file["url"], RUN / "libraries" / file["path"], file["sha1"])
    return list(paths.values())


def client(version: str) -> Path:
    file = about(version)["downloads"]["client"]
    return fetch(file["url"], RUN / "versions" / f"{version}.jar", file["sha1"])


def assets(version: str) -> str:
    index = about(version)["assetIndex"]
    every = json.loads(fetch(index["url"], RUN / f"assets/indexes/{index['id']}.json", index["sha1"]).read_text())["objects"]
    hashes = {one["hash"] for one in every.values()}
    with concurrent.futures.ThreadPoolExecutor(16) as pool:
        list(pool.map(lambda h: fetch(f"https://resources.download.minecraft.net/{h[:2]}/{h}", RUN / f"assets/objects/{h[:2]}/{h}", h), hashes))
    return index["id"]


def fabric(version: str) -> tuple[str, list[Path]]:
    about_ = ask(f"https://meta.fabricmc.net/v2/versions/loader/{version}/{LOADER}/profile/json")
    files = []
    for one in about_["libraries"]:
        group, name, number = one["name"].split(":")
        path = f"{group.replace('.', '/')}/{name}/{number}/{name}-{number}.jar"
        files.append(fetch(one["url"].rstrip("/") + "/" + path, RUN / "libraries" / path))
    return about_["mainClass"], files


def mod(slug: str, version: str, id_: str | None = None) -> Path:
    if id_:
        one = ask(f"https://api.modrinth.com/v2/version/{id_}")
    else:
        query = urllib.parse.urlencode({"loaders": '["fabric"]', "game_versions": json.dumps([version])})
        one = ask(f"https://api.modrinth.com/v2/project/{slug}/version?{query}")[0]
    file = next((f for f in one["files"] if f["primary"]), one["files"][0])
    return fetch(file["url"], RUN / "mods" / slug / file["filename"], sha512=file["hashes"]["sha512"])


def classpath(version: str) -> tuple[str, list[Path]]:
    main, ours = fabric(version)
    # Fabric brings its own ASM; two of them do not start.
    names = {one.parent.parent.as_posix() for one in ours}
    return main, [*ours, *(one for one in libraries(version) if one.parent.parent.as_posix() not in names), client(version)]


def hand(version: str) -> Path:
    if not version.startswith("26"):
        return HERE / f"run/hand-old/hand-{version}.jar"  # hand-old/build.sh
    out = RUN / f"hand/{version}"
    jar, source = out / "hand.jar", HERE / "hand"
    files = sorted(source.rglob("*.java"))
    new = [one for one in files if ("Shown" not in one.name or version.startswith("26.4"))]
    if jar.exists() and all(one.stat().st_mtime < jar.stat().st_mtime for one in source.rglob("*") if one.is_file()):
        return jar
    shutil.rmtree(out, ignore_errors=True)
    (out / "classes").mkdir(parents=True)
    _, path = classpath(version)
    changed = []
    for one in new:
        text = one.read_text()
        if not version.startswith("26.4"):
            # The small differences between the versions.
            text = text.replace("key.getValue(), 0, 0, false)", "key.getValue(), 0, 0)").replace("Shown.ask(then);", "throw new IOException(\"only in 26.4\");")
        to = out / "source" / one.relative_to(source)
        to.parent.mkdir(parents=True, exist_ok=True)
        to.write_text(text)
        changed.append(to)
    new = changed
    subprocess.run([str(java(25).with_name("javac")), "-nowarn", "-proc:none", "-d", str(out / "classes"), "-cp", os.pathsep.join(map(str, path)), *map(str, new)], check=True)
    mixins = ["TickMixin", "CameraMixin"] + (["ShownMixin"] if version.startswith("26.4") else [])
    (out / "classes/hand.mixins.json").write_text(json.dumps({"required": True, "package": "teseract.hand.mixin", "compatibilityLevel": "JAVA_21", "client": mixins}))
    (out / "classes/fabric.mod.json").write_text(json.dumps({"schemaVersion": 1, "id": "import-trial-hand", "version": "1", "environment": "client", "mixins": ["hand.mixins.json"]}))
    subprocess.run([str(java(25).with_name("jar")), "cf", str(jar), "-C", str(out / "classes"), "."], check=True)
    return jar


# ---- servers

MORE = ""  # Lines for server.properties, without blanks in them.

def server(version: str, folder: Path, port: int) -> subprocess.Popen:
    file = about(version)["downloads"]["server"]
    jar = fetch(file["url"], RUN / "versions" / f"{version}-server.jar", file["sha1"])
    folder.mkdir(parents=True, exist_ok=True)
    # The owner has agreed to the EULA for servers inside the test computers.
    (folder / "eula.txt").write_text("eula=true\n")
    (folder / "server.properties").write_text("\n".join(["online-mode=false", "server-ip=127.0.0.1", f"server-port={port}", "level-seed=20261224", "gamemode=creative", "force-gamemode=true", "spawn-monsters=false",
        "difficulty=normal", "view-distance=8", "simulation-distance=6", "spawn-protection=0", "enable-command-block=false", "enforce-secure-profile=false", "white-list=false", "enforce-whitelist=false", "sync-chunk-writes=false", "max-tick-time=-1", *MORE.split()]) + "\n")
    major = about(version)["javaVersion"]["majorVersion"]
    return subprocess.Popen(["nice", "-n", "10", str(java(major)), "-Xmx2G", "-jar", str(jar), "nogui"], cwd=folder, stdin=subprocess.PIPE, stdout=(folder / "said.txt").open("wb"), stderr=subprocess.STDOUT)


def until_ready(one: subprocess.Popen, folder: Path, seconds: float = 300) -> None:
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        if one.poll() is not None:
            break
        if "For help, type" in (folder / "said.txt").read_text(errors="replace"):
            return
        time.sleep(0.5)
    one.kill()
    raise SystemExit("the server does not start:\n" + (folder / "said.txt").read_text(errors="replace")[-2000:])


def tell(one: subprocess.Popen, text: str) -> None:
    one.stdin.write((text + "\n").encode())
    one.stdin.flush()


def make_world(version: str, name: str, build: Path | None) -> None:
    folder = RUN / f"servers/{version}-{name}"
    shutil.rmtree(folder, ignore_errors=True)
    one = server(version, folder, 25599)
    until_ready(one, folder)
    for line in build.read_text().splitlines() if build else []:
        if line.startswith("wait "):
            time.sleep(float(line[5:]))
        elif line and not line.startswith("#"):
            tell(one, line)
    time.sleep(3)
    tell(one, "save-all flush")
    time.sleep(3)
    tell(one, "stop")
    one.wait(120)
    print("\n".join(line for line in (folder / "said.txt").read_text(errors="replace").splitlines() if "rror" in line or "ncorrect" in line or "nknown" in line)[:3000])
    print("world:", folder / "world")


def serve(version: str, name: str, port: int, script: str = "acts.txt", more: str = "", witness: bool = False) -> int:
    folder = RUN / f"servers/{version}-{name}"
    global MORE
    MORE = more
    if witness:
        import witness as writer
        writer.pack(fetch(about(version)["downloads"]["server"]["url"], RUN / "versions" / f"{version}-server.jar", about(version)["downloads"]["server"]["sha1"]), folder, PLAYER[0])
    one = server(version, folder, port)
    until_ready(one, folder)
    print("ready", flush=True)
    signal.signal(signal.SIGTERM, lambda *_: tell(one, "stop"))
    # Things happen as soon as somebody is there, so that many kinds of packets are on the way.
    acts, at = [line for line in (HERE / script).read_text().splitlines() if line and not line.startswith("#")], 0
    while one.poll() is None:
        if at < len(acts) and "joined the game" in (folder / "said.txt").read_text(errors="replace"):
            if acts[at].startswith("wait "):
                time.sleep(float(acts[at][5:]))
            else:
                tell(one, acts[at])
            at += 1
        elif at >= len(acts) and script == "acts.txt":
            # Then a journey over new land, 8 blocks a second.
            tell(one, f"tp @a {(at - len(acts)) * 2} 120 {(at - len(acts)) // 3} -90 20")
            at += 1
        time.sleep(0.25)
    return one.returncode


# ---- games

OPTIONS = "soundCategory_master:0.0\noverrideWidth:1280\noverrideHeight:720\npauseOnLostFocus:false\nonboardAccessibility:false\nmaxFps:60\ninactivityFpsLimit:\"minimized\"\nenableVsync:false\nrenderDistance:8\nsimulationDistance:6\ntutorialStep:none\nskipMultiplayerWarning:true\njoinedFirstServer:true\nguiScale:2\nnarrator:0\n"


def ours(data: Path, tool: str, args: dict | None = None):
    """The core with its data there answers over HTTP."""
    for _ in range(120):
        if (data / "endpoint.json").exists():
            break
        time.sleep(0.5)
    where = json.loads((data / "endpoint.json").read_text())
    url = f"http://127.0.0.1:{where['port']}/v1/tools/{tool}"
    request = urllib.request.Request(url, json.dumps(args or {}).encode(), {"X-Teseract-Key": (data / "key").read_text().strip(), "Content-Type": "application/json"})
    try:
        return json.load(urllib.request.urlopen(request, timeout=60))
    except urllib.error.HTTPError as error:
        return json.loads(error.read())


class Game:
    def __init__(self, version: str, instance: str, world: str | None, join: int | None, jars: list[Path], more: list[str] = ()):
        self.folder = RUN / f"games/{instance}"
        self.folder.mkdir(parents=True, exist_ok=True)
        shutil.rmtree(self.folder / "mods", ignore_errors=True)
        (self.folder / "mods").mkdir()
        for jar in jars:
            shutil.copy(jar, self.folder / "mods")
        if not (self.folder / "options.txt").exists():
            (self.folder / "options.txt").write_text(OPTIONS)
        for old in ("hand.jsonl", "hand-said.jsonl"):
            (self.folder / old).unlink(missing_ok=True)
        if world:
            shutil.rmtree(self.folder / "saves" / world, ignore_errors=True)
            shutil.copytree(RUN / f"servers/{version}-{world}/world", self.folder / "saves" / world, ignore=shutil.ignore_patterns("session.lock"))
        main, path = classpath(version)
        natives = self.folder / "natives"
        for one in ("java", "jna", "lwjgl", "netty"):
            (natives / one).mkdir(parents=True, exist_ok=True)
        values = {"natives_directory": str(natives), "launcher_name": "trial", "launcher_version": "1", "classpath": os.pathsep.join(map(str, path)), "auth_player_name": PLAYER[0], "version_name": version,
            "game_directory": str(self.folder), "assets_root": str(RUN / "assets"), "assets_index_name": assets(version), "auth_uuid": PLAYER[1], "auth_access_token": "0", "clientid": "0", "auth_xuid": "0", "user_type": "legacy", "version_type": "release"}

        def words(every: list) -> list[str]:
            out = []
            for one in every:
                if isinstance(one, str):
                    out.append(one)
                elif fits(one.get("rules")):
                    out += one["value"] if isinstance(one["value"], list) else [one["value"]]
            for key, value in values.items():
                out = [word.replace("${" + key + "}", value) for word in out]
            return out

        arguments = about(version)["arguments"]
        where = ["--quickPlaySingleplayer", world] if world else ["--quickPlayMultiplayer", f"127.0.0.1:{join}"] if join else []
        major = about(version)["javaVersion"]["majorVersion"]
        command = [str(java(major)), "-Xmx3G", *more, *words(arguments["jvm"]), main, *words(arguments["game"]), *where]
        self.output = self.folder / "said.txt"
        self.process = subprocess.Popen(command, cwd=self.folder, stdin=subprocess.DEVNULL, stdout=self.output.open("wb"), stderr=subprocess.STDOUT)
        self.number = 0

    def do(self, what: str, patience: float = 30, **more) -> dict:
        self.number += 1
        with (self.folder / "hand.jsonl").open("a") as file:
            file.write(json.dumps({"id": self.number, "do": what, **more}) + "\n")
        said, end = self.folder / "hand-said.jsonl", time.monotonic() + patience
        while time.monotonic() < end:
            for line in said.read_text().split("\n")[:-1] if said.exists() else []:
                answer = json.loads(line)
                if answer["id"] == self.number:
                    return answer
            if self.process.poll() is not None:
                raise SystemExit(f"the game is gone ({self.process.returncode}):\n" + self.output.read_text(errors="replace")[-3000:])
            time.sleep(0.05)
        return {"result": "no answer"}

    def until(self, name: str, seconds: float = 120) -> dict:
        end, seen = time.monotonic() + seconds, {}
        while time.monotonic() < end:
            seen = self.do("names")
            if name == "world" and seen.get("in_world") and not seen.get("screen") or name in seen.get("names", []):
                return seen
            time.sleep(0.5)
        return {"result": f"{name} does not come", "seen": seen}

    def obey(self, order: str) -> None:
        what, _, value = order.partition(":")
        if what == "wait":
            time.sleep(float(value))
            said = ""
        elif what == "until":
            said = self.until(value)
        elif what == "ours":
            # A tool of the core of Teseract, when its mod is in the game too: ours:recording_start
            said = ours(self.folder / "teseract", value)
        elif what == "click":
            said = self.until(value, 30)
            if "names" in said:
                said = self.do("click", spot=value)
        elif what in ("at", "right"):
            said = self.do("click", at=[float(one) for one in value.split(",")], button=3 if what == "right" else 1)
        elif what in ("picture", "shown"):
            file = (RUN / "pictures" / value).resolve()
            file.parent.mkdir(parents=True, exist_ok=True)
            said = self.do(what, file=str(file))
        elif what in ("walk", "wander"):
            said = self.do(what, float(value) + 30, seconds=float(value))
        elif what == "key":
            name, _, mods = value.partition("+")
            said = self.do("key", name=name, system=int(mods or 0)) if mods else self.do("key", name=name)
        else:
            said = self.do(what, text=value)
        print(order, json.dumps(said, ensure_ascii=False)[:1500], flush=True)

    def close(self) -> None:
        if self.process.poll() is None:
            self.do("quit", 5)
            try:
                self.process.wait(60)
            except subprocess.TimeoutExpired:
                self.process.kill()


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("what", choices=("world", "serve", "play", "fetch"))
    parser.add_argument("version")
    parser.add_argument("name")
    parser.add_argument("--build", type=Path)
    parser.add_argument("--port", type=int, default=25590)
    parser.add_argument("--world")
    parser.add_argument("--acts", default="acts.txt")
    parser.add_argument("--properties", default="")
    parser.add_argument("--join", type=int)
    parser.add_argument("--witness", action="store_true", help="serve: write down where everybody is in every tick (witness.py)")
    parser.add_argument("--mods", nargs="*", default=[])
    parser.add_argument("--jars", nargs="*", type=Path, default=[])
    parser.add_argument("--hand", type=Path)
    parser.add_argument("--java", nargs="*", default=[])
    words = sys.argv[1:]
    cut = words.index("--") if "--" in words else len(words)
    args, orders = parser.parse_args(words[:cut]), words[cut + 1:]
    if args.what == "world":
        make_world(args.version, args.name, args.build)
        return 0
    if args.what == "serve":
        return serve(args.version, args.name, args.port, args.acts, args.properties, args.witness)
    jars = [mod(*(lambda s, i: (s, args.version, i or None))(*one.partition("=")[::2])) for one in args.mods] + args.jars
    jars.append(args.hand or hand(args.version))
    assets(args.version)
    if args.what == "fetch":
        print("fetched", [one.name for one in jars])
        return 0
    game = Game(args.version, args.name, args.world, args.join, jars, ["-" + one for one in args.java])
    try:
        for order in orders:
            game.obey(order)
    finally:
        game.close()
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except subprocess.CalledProcessError as error:
        raise SystemExit(f"{Path(error.cmd[0]).name} failed")
