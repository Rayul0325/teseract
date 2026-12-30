"""Memory and processor time of another program, seen from outside, on Mac, Linux and Windows. No PowerShell: it hangs on
two of the test computers."""
from __future__ import annotations

import os
import signal
import subprocess
import sys
import time
from pathlib import Path

WINDOWS = sys.platform == "win32"

if WINDOWS:
    import ctypes
    from ctypes import wintypes as w

    kernel, psapi = ctypes.WinDLL("kernel32", use_last_error=True), ctypes.WinDLL("psapi", use_last_error=True)
    kernel.OpenProcess.restype = w.HANDLE
    kernel.OpenProcess.argtypes = [w.DWORD, w.BOOL, w.DWORD]
    kernel.CloseHandle.argtypes = [w.HANDLE]
    kernel.TerminateProcess.argtypes = [w.HANDLE, w.UINT]
    kernel.GetExitCodeProcess.argtypes = [w.HANDLE, ctypes.POINTER(w.DWORD)]
    kernel.GetProcessTimes.argtypes = [w.HANDLE] + [ctypes.POINTER(w.FILETIME)] * 4
    kernel.CreateToolhelp32Snapshot.restype = w.HANDLE
    kernel.CreateToolhelp32Snapshot.argtypes = [w.DWORD, w.DWORD]

    class Memory(ctypes.Structure):
        _fields_ = [("cb", w.DWORD), ("faults", w.DWORD), ("peak", ctypes.c_size_t), ("now", ctypes.c_size_t)] + [(f"rest{i}", ctypes.c_size_t) for i in range(6)]

    class Entry(ctypes.Structure):
        _fields_ = [("size", w.DWORD), ("usage", w.DWORD), ("pid", w.DWORD), ("heap", ctypes.c_size_t), ("module", w.DWORD), ("threads", w.DWORD), ("parent", w.DWORD), ("priority", w.LONG), ("flags", w.DWORD), ("name", w.WCHAR * 260)]

    psapi.GetProcessMemoryInfo.argtypes = [w.HANDLE, ctypes.POINTER(Memory), w.DWORD]
    kernel.Process32FirstW.argtypes = kernel.Process32NextW.argtypes = [w.HANDLE, ctypes.POINTER(Entry)]

    class _Open:
        def __init__(self, pid: int, access: int):
            self.handle = kernel.OpenProcess(access, False, pid)
            if not self.handle:
                raise ProcessLookupError(pid)

        def __enter__(self):
            return self.handle

        def __exit__(self, *_):
            kernel.CloseHandle(self.handle)

    QUERY, TERMINATE = 0x1000, 0x0001


def weight(pid: int) -> tuple[float, float]:
    """Memory in MB (working set on Windows, resident size elsewhere), and seconds of processor time so far."""
    if WINDOWS:
        with _Open(pid, QUERY) as handle:
            memory, times = Memory(cb=ctypes.sizeof(Memory)), [w.FILETIME() for _ in range(4)]
            if not psapi.GetProcessMemoryInfo(handle, ctypes.byref(memory), memory.cb) or not kernel.GetProcessTimes(handle, *map(ctypes.byref, times)):
                raise ctypes.WinError(ctypes.get_last_error())
            used = sum(one.dwHighDateTime << 32 | one.dwLowDateTime for one in times[2:]) / 1e7
            return memory.now / 1e6, used
    out = subprocess.run(["ps", "-o", "rss=,time=", "-p", str(pid)], capture_output=True, text=True).stdout.split()
    if not out:
        raise ProcessLookupError(pid)
    seconds = 0.0
    for part in out[1].replace("-", ":").split(":"):
        seconds = seconds * 60 + float(part)
    return int(out[0]) * 1024 / 1e6, seconds


def is_alive(pid: int) -> bool:
    if WINDOWS:
        try:
            with _Open(pid, QUERY) as handle:
                code = w.DWORD()
                kernel.GetExitCodeProcess(handle, ctypes.byref(code))
                return code.value == 259
        except ProcessLookupError:
            return False
    try:
        os.kill(pid, 0)
        return True
    except ProcessLookupError:
        return False


def end(pid: int) -> None:
    """Ends exactly this one, at once."""
    if WINDOWS:
        with _Open(pid, TERMINATE) as handle:
            kernel.TerminateProcess(handle, 1)
    else:
        os.kill(pid, signal.SIGKILL)


QUIT = "bench-quit"


def leave(pid: int, folder: Path, alive=None, seconds: float = 60) -> bool:
    """Asks a game with the frame clock in this folder to close, as its player would, and waits for that. A program that is ended by
    force while the graphics card draws for it can take a Windows computer along, so force comes only if it does not listen: False."""
    alive, until = alive or (lambda: is_alive(pid)), time.monotonic() + seconds
    (folder / QUIT).write_text("")
    while alive() and time.monotonic() < until:
        time.sleep(0.2)
    (folder / QUIT).unlink(missing_ok=True)
    if not alive():
        return True
    print(f"the game {pid} does not close when asked, and is ended by force", file=sys.stderr)
    end(pid)
    return False


def end_core(pid: int, seconds: float = 180) -> None:
    """Ends a core. On Windows its hidden games would be ended with it, whatever they draw. They close by themselves when they have had nothing to do for a while."""
    until = time.monotonic() + seconds
    while WINDOWS and is_alive(pid) and time.monotonic() < until:
        games = {one for one, _, name in _everybody() if name.lower().startswith("java")}
        if not games & started_by(pid):
            break
        time.sleep(1)
    else:
        if WINDOWS and is_alive(pid):
            print(f"hidden games of the core {pid} do not close, and are ended with it by force", file=sys.stderr)
    if is_alive(pid):
        end(pid)


def _everybody() -> list[tuple[int, int, str]]:
    """Every program, the one that started it, and on Windows its name."""
    if WINDOWS:
        found, handle, entry = [], kernel.CreateToolhelp32Snapshot(2, 0), Entry(size=ctypes.sizeof(Entry))
        more = kernel.Process32FirstW(handle, ctypes.byref(entry))
        while more:
            found.append((entry.pid, entry.parent, entry.name))
            more = kernel.Process32NextW(handle, ctypes.byref(entry))
        kernel.CloseHandle(handle)
        return found
    rows = subprocess.run(["ps", "-axo", "pid=,ppid="], capture_output=True, text=True).stdout.splitlines()
    return [(int(pid), int(parent), "") for pid, parent in map(str.split, rows)]


def started_by(pid: int) -> set[int]:
    """Programs that this one started, and those that they started, as far as they still run."""
    everybody, found, new = _everybody(), set(), {pid}
    while new:
        found |= new
        new = {one for one, parent, _ in everybody if parent in new} - found
    return found - {pid}
