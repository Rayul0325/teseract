"""Stands in for the person at the editor, to try step 7 without a game: takes a scene back and lets go of it over the
link that the mod uses (docs/protocol.md). Only on Mac and Linux. The real step needs a real person or a real click."""
from __future__ import annotations

import json
import socket
import struct
import uuid
from pathlib import Path


class Person:
    def __init__(self, data: Path):
        self.link = socket.socket(socket.AF_UNIX)
        self.link.settimeout(20)
        self.link.connect((Path(data) / "link/address").read_text(encoding="utf-8").strip())
        self.link.sendall(b"TESERACT")
        self.number = 0
        self.say({"type": "hello", "role": "main", "client_id": str(uuid.uuid4()), "mc_version": "26.4.1", "adapter": "fabric-26.4", "adapter_version": "0.1.0", "core_version": "0.1.0", "protocol_min": 1, "protocol_max": 1})
        if (answer := self.hear())["type"] != "welcome":
            raise ConnectionError(answer)

    def say(self, head: dict) -> None:
        text = json.dumps(head).encode()
        self.link.sendall(struct.pack("<II", len(text), 0) + text)

    def _read(self, size: int) -> bytes:
        got = b""
        while len(got) < size:
            if not (more := self.link.recv(size - len(got))):
                raise ConnectionError("the core closed the link")
            got += more
        return got

    def hear(self) -> dict:
        head, body = struct.unpack("<II", self._read(8))
        message = json.loads(self._read(head))
        self._read(body)
        return message

    def tool(self, tool: str, **args) -> dict:
        self.number += 1
        self.say({"type": "tool_call", "id": self.number, "tool": tool, "args": args})
        while (message := self.hear())["type"] != "reply" or message["id"] != self.number:
            pass
        if "error" in message:
            raise RuntimeError(message["error"])
        return message["result"]

    def opens(self, recording: str, scene: str) -> None:
        self.say({"type": "game_state", "place": "replay", "open_recording": recording, "open_scene": scene, "used_ms_ago": 0})
