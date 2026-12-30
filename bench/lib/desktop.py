"""Looks at the desktop from outside, several times a second: which program is in front, whose windows can be seen, where
the mouse is, when somebody last used mouse or keyboard, and which programs make sound. It only looks. Titles of windows
are not kept, because they are the user's own business.

  python3 desktop.py          one look, to see whether it works here
"""
from __future__ import annotations

import json
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from typing import Iterator

MAC = """
ObjC.import('CoreGraphics'); ObjC.import('AppKit');
ObjC.bindFunction('CGEventSourceSecondsSinceLastEventType', ['double', ['int', 'unsigned int']]);
function run(argv) {
  const out = $.NSFileHandle.fileHandleWithStandardOutput;
  while (true) {
    const seen = {};
    for (const one of ObjC.deepUnwrap(ObjC.castRefToObject($.CGWindowListCopyWindowInfo(1, 0)))) seen[one.kCGWindowOwnerPID] = (seen[one.kCGWindowOwnerPID] || 0) + 1;
    const mouse = $.NSEvent.mouseLocation;
    const look = {at: Date.now() / 1000, front: Number($.NSWorkspace.sharedWorkspace.frontmostApplication.processIdentifier), windows: seen, mouse: [Math.round(mouse.x), Math.round(mouse.y)],
      input_ago: Math.min(...[1, 2, 3, 4, 5, 6, 10, 22, 25].map(kind => $.CGEventSourceSecondsSinceLastEventType(0, kind))), click_ago: $.CGEventSourceSecondsSinceLastEventType(0, 2)};
    out.writeData($(JSON.stringify(look) + '\\n').dataUsingEncoding(4));
    $.NSRunLoop.currentRunLoop.runUntilDate($.NSDate.dateWithTimeIntervalSinceNow(Number(argv[0])));
  }
}
"""


def _mac(every: float) -> Iterator[dict]:
    with tempfile.NamedTemporaryFile("w", suffix=".js") as script:
        script.write(MAC)
        script.flush()
        with subprocess.Popen(["/usr/bin/osascript", "-l", "JavaScript", script.name, str(every)], stdout=subprocess.PIPE, text=True) as process:
            try:
                for line in process.stdout:
                    yield json.loads(line)
            finally:
                process.kill()


def _windows(every: float) -> Iterator[dict]:
    import ctypes
    from ctypes import wintypes as w

    user, kernel = ctypes.WinDLL("user32"), ctypes.WinDLL("kernel32")
    each = ctypes.WINFUNCTYPE(w.BOOL, w.HWND, w.LPARAM)
    user.EnumWindows.argtypes = [each, w.LPARAM]
    user.GetForegroundWindow.restype = w.HWND
    user.GetWindowThreadProcessId.argtypes = [w.HWND, ctypes.POINTER(w.DWORD)]
    user.IsWindowVisible.argtypes = [w.HWND]
    kernel.GetTickCount.restype = w.DWORD

    class LastInput(ctypes.Structure):
        _fields_ = [("size", w.UINT), ("time", w.DWORD)]

    def owner(window) -> int:
        pid = w.DWORD()
        user.GetWindowThreadProcessId(window, ctypes.byref(pid))
        return pid.value

    clicked = -1e9
    while True:
        until, seen = time.time() + every, {}

        @each
        def look(window, _):
            if user.IsWindowVisible(window):
                pid = str(owner(window))
                seen[pid] = seen.get(pid, 0) + 1
            return True

        user.EnumWindows(look, 0)
        point, last = w.POINT(), LastInput(size=ctypes.sizeof(LastInput))
        user.GetCursorPos(ctypes.byref(point))
        user.GetLastInputInfo(ctypes.byref(last))
        now = time.time()
        yield {"at": now, "front": owner(user.GetForegroundWindow()), "windows": seen, "mouse": [point.x, point.y], "input_ago": ((kernel.GetTickCount() - last.time) & 0xFFFFFFFF) / 1000, "click_ago": now - clicked}
        while time.time() < until:
            # A click is shorter than the pause between two looks. The lowest bit says "since the last question".
            if user.GetAsyncKeyState(1) & 0x8001:
                clicked = time.time()
            time.sleep(0.01)


def looks(every: float = 0.25) -> Iterator[dict]:
    return _windows(every) if sys.platform == "win32" else _mac(every)


def _mac_sound() -> set[int]:
    """Programs that keep the speakers open."""
    text = subprocess.run(["/usr/bin/pmset", "-g", "assertions"], capture_output=True, text=True).stdout
    return {int(line.split("Created for PID:")[1].strip(" .\n").split()[0].strip(".")) for line in text.splitlines() if "Created for PID:" in line}


def _windows_sound() -> set[int]:
    """Programs whose sound runs on the usual speakers now, asked of the mixer of Windows (WASAPI)."""
    import ctypes
    import uuid
    from ctypes import wintypes as w

    ole = ctypes.OleDLL("ole32")
    ole.CoInitializeEx(None, 0) if not getattr(_windows_sound, "ready", False) else None
    _windows_sound.ready = True

    def name(text: str):
        return (ctypes.c_byte * 16).from_buffer_copy(uuid.UUID(text).bytes_le)

    def call(thing, place: int, kinds: list, *args) -> None:
        """The method at this place in the table of a COM object."""
        table = ctypes.cast(thing, ctypes.POINTER(ctypes.POINTER(ctypes.c_void_p))).contents
        ctypes.WINFUNCTYPE(ctypes.HRESULT, ctypes.c_void_p, *kinds)(table[place])(thing, *args)

    def get(thing, place: int, kinds: list, *args) -> ctypes.c_void_p:
        found = ctypes.c_void_p()
        call(thing, place, [*kinds, ctypes.c_void_p], *args, ctypes.byref(found))
        return found

    things, using = [], set()
    try:
        devices = ctypes.c_void_p()
        ole.CoCreateInstance(name("bcde0395-e52f-467c-8e3d-c4579291692e"), None, 23, name("a95664d2-9614-4f35-a746-de8db63617e6"), ctypes.byref(devices))
        things.append(devices)
        things.append(speakers := get(devices, 4, [w.INT, w.INT], 0, 1))
        things.append(manager := get(speakers, 3, [ctypes.c_void_p, w.DWORD, ctypes.c_void_p], name("77aa99a0-1bd6-484f-8bc7-2c654c9a9b6f"), 23, None))
        things.append(sessions := get(manager, 5, []))
        count = w.INT()
        call(sessions, 3, [ctypes.c_void_p], ctypes.byref(count))
        for at in range(count.value):
            things.append(session := get(sessions, 4, [w.INT], at))
            state, pid = w.INT(), w.DWORD()
            call(session, 3, [ctypes.c_void_p], ctypes.byref(state))
            things.append(more := get(session, 0, [ctypes.c_void_p], name("bfb7ff88-7239-4fc9-8fa2-07c950be9c6d")))
            call(more, 14, [ctypes.c_void_p], ctypes.byref(pid))
            if state.value == 1:
                using.add(pid.value)
    finally:
        for thing in reversed(things):
            ctypes.WINFUNCTYPE(ctypes.c_ulong, ctypes.c_void_p)(ctypes.cast(thing, ctypes.POINTER(ctypes.POINTER(ctypes.c_void_p))).contents[2])(thing)
    return using


def with_sound() -> set[int] | None:
    """None if this computer cannot say, for example without any speakers."""
    try:
        return _windows_sound() if sys.platform == "win32" else _mac_sound()
    except OSError:
        return None


if __name__ == "__main__":
    print(json.dumps(next(looks(0.05))), "sound:", with_sound())
