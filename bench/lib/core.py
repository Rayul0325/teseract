"""Uses the Teseract program as anybody can: over its command line."""
from __future__ import annotations

import json
import os
import subprocess
import time
from pathlib import Path


class ToolError(Exception):
    def __init__(self, answer: dict):
        super().__init__(f"{answer.get('error')}: {answer.get('message')}")
        self.code = answer.get("error")


class Core:
    def __init__(self, program: Path, data: Path, name: str = "checker"):
        self.program, self.data, self.name = Path(program).resolve(), Path(data).resolve(), name

    def __call__(self, tool: str, out: Path | None = None, **args):
        command = [str(self.program), tool, "--data", str(self.data), "--as", self.name, "--json"]
        for key, value in args.items():
            # As one word: a value may begin with a minus.
            command.append(f"--{key}={value if isinstance(value, str) else json.dumps(value)}")
        if out:
            command += ["--out", str(out)]
        done = subprocess.run(command, capture_output=True, stdin=subprocess.DEVNULL, env={**os.environ, "TESERACT_DATA": str(self.data)})
        try:
            answer = json.loads(done.stdout.decode("utf-8"))
        except ValueError:
            raise ToolError({"error": "no_answer", "message": (done.stdout + done.stderr).decode("utf-8", "replace")[-500:]}) from None
        if done.returncode:
            raise ToolError(answer)
        return answer

    def pid(self) -> int | None:
        try:
            return json.loads((self.data / "endpoint.json").read_text(encoding="utf-8"))["pid"]
        except (OSError, ValueError):
            return None

    def wait_job(self, job: str, states: tuple[str, ...], seconds: float) -> dict:
        """Waits until a video is in one of these states. Gives it as it is when the time is over."""
        until = time.monotonic() + seconds
        while True:
            now = self("export_status", job_id=job)
            if now["state"] in states or time.monotonic() > until:
                return now
            time.sleep(0.25)
