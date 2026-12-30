#!/usr/bin/env python3
"""The editor, opened by its button, in a game with nothing but Fabric API beside the mod (gradlew runInstalled -Pbare).

  bare.py <finished mod file> <folder for the log and the pictures> [<more for Gradle>...]     from mod/fabric-26.4, after a run with -Pfresh

No mod helps: once the game runs, `Agent` goes into it from outside, as a debugger would, and `Press` moves the mouse of the
game. The game has a real window. On a Windows computer that nobody is signed in to, it opens on the desktop of the service
that started this, which nobody sees. JAVA_HOME names a JDK 25.
"""
import os
import re
import subprocess
import sys
import time
from pathlib import Path

here, java = Path(__file__).resolve().parent, Path(os.environ["JAVA_HOME"]) / "bin"
mod, out = Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve()
out.mkdir(parents=True, exist_ok=True)
log = out / "bare.log"
environment = {k: v for k, v in os.environ.items() if k != "SDL_VIDEO_DRIVER"}
gradle = ["cmd", "/c", "gradlew.bat"] if os.name == "nt" else ["./gradlew"]
# A Gradle of its own: one from another sign-in would open the window over there.
run = subprocess.Popen(gradle + ["--no-daemon", *sys.argv[3:], "runInstalled", f"-PmodFile={mod}", "-Pbare", "--console=plain"], env=environment, stdin=subprocess.DEVNULL, stdout=log.open("wb"), stderr=subprocess.STDOUT)


def text():
    return log.read_bytes().decode("utf-8", "replace")


def until(what, seconds):
    end = time.time() + seconds
    while time.time() < end and run.poll() is None:
        found = what()
        if found:
            return found
        time.sleep(0.5)
    sys.exit("waited in vain:\n" + text()[-3000:])


def game():
    """The game that was started here: by the folder of its data on its command line."""
    listed = subprocess.run([java / "jps", "-lv"], stdout=subprocess.PIPE).stdout.decode("utf-8", "replace")
    mine = [line for line in listed.splitlines() if "KnotClient" in line and re.search(re.escape(Path.cwd().parent.parent.name) + r"[\\/]mod[\\/]", line) and "teseract.test" not in line]
    return mine[0].split()[0] if mine else None


number = until(game, 240)
try:
    until(lambda: "Sound engine started" in text(), 120)
    # Where the classes of the game and of Teseract are, as javac needs them.
    loom = Path(os.environ["GRADLE_USER_HOME"]) / "caches"
    path = [mod, next(loom.glob("fabric-loom/26.4.1/minecraft-merged.jar")), *loom.glob("modules-2/files-2.1/net.fabricmc/fabric-loader/*/*/fabric-loader-*[0-9].jar"), *loom.glob("modules-2/files-2.1/com.mojang/*/*/*/*[0-9].jar"), *loom.glob("modules-2/files-2.1/org.jspecify/*/*/*/*[0-9].jar"), *loom.glob("modules-2/files-2.1/io.github.spair/*/*/*/*.jar")]
    for name, more in (("Agent", ["--add-modules", "jdk.attach"]), ("Press", ["-cp", os.pathsep.join(map(str, path))])):
        subprocess.run([java / "javac", *more, "-d", out / name, here / f"{name}.java"], check=True)
        (out / "manifest.txt").write_text("Agent-Class: Agent\n")
        subprocess.run([java / "jar", "--create", "--file", out / f"{name}.jar", *(["--manifest", out / "manifest.txt"] if name == "Agent" else []), "-C", out / name, "."], check=True)
    subprocess.run([java / "java", "--add-modules", "jdk.attach", "-cp", out / "Agent.jar", "Agent", number, out / "Agent.jar", out / "Press.jar", out], check=True)
    until(lambda: re.search(r"PRESS (done|failed)", text()), 200)
finally:
    print("\n".join(line for line in text().splitlines() if "PRESS" in line or "graphics backend" in line or "Connected to the core" in line or "video driver" in line))
    if os.name == "nt":
        # Without /f its window is asked to close, as with a click on the cross. By force only if that does nothing: a game that is
        # ended while the graphics card draws for it can take the computer along.
        subprocess.run(["taskkill", "/pid", number], stdout=subprocess.DEVNULL)
        try:
            run.wait(60)
        except subprocess.TimeoutExpired:
            print("the game does not close when asked, and is ended by force")
            subprocess.run(["taskkill", "/f", "/pid", number], stdout=subprocess.DEVNULL)
    else:
        os.kill(int(number), 15)
    run.wait(60)
sys.exit(0 if "PRESS done" in text() else 1)
