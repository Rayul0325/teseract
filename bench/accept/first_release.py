#!/usr/bin/env python3
"""The last check of the first release (spec 19). What each step means, and what needs eyes or hands, is in
docs/verification/first-release.md.

  first_release.py <steps> --work <folder> --mod <mod .jar> --world <stage> [--pack … --shader-mods …] [--windowless]
  first_release.py <steps> --work <folder> --program <teseract> --data <Teseract folder> --game <game folder> --claude <claude>

Steps, in this order. Every one writes its result and its evidence into <work>, so they can be run one at a time.
  1          records the stage for 40 seconds in the user's game, which has to be open in the world
  2-4        steps 2, 3, 4 and 6: Claude Code makes a scene and looks at it, then two videos are drawn; before and
             meanwhile the user's game is watched. Nobody may touch the computer for about ten minutes.
  5          compares the finished videos with the camera data, and draws two more without the shader pack
  7          needs a hand in the editor, and says when. --stand-in presses by itself, to try this without a game.
  8          two Claude Codes change two scenes at the same time
  launcher   with a game from the real launcher: does a hidden game start and draw? Needs the owner's sign-in.
  table      the results as a table for the document

With --mod it starts the game itself (bench/accept/game.py), and in step 7 the hand of the bench mod presses the real buttons of
the editor. Then --program, --data and --game are not needed, and it also works without a screen (--windowless).
The round trip on the Mac is `1 2-4 5` with --no-claude there.
"""
from __future__ import annotations

import argparse
import json
import os
import re
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from accept import claude, game, undisturbed
from analysis import check_shaders, check_video
from lib import camera, measure, process
from lib.core import Core, ToolError

NAME = "완성 확인"
RECORD_SECONDS = 40
# The button that agrees to leave the world for a recording: `teseract.replay.leave.yes` in the languages of the mod.
LEAVE = ("Leave and watch", "나가고 보기")
ONE_SCENE = """Teseract로 녹화한 "{name}"로 짧은 영상 한 편의 카메라를 짜 줘.

1. 먼저 장면 요약을 읽어서 누가 언제 어디로 움직이는지 알아봐.
2. 새 장면 "동물을 따라가기"를 만들고, 많이 움직이는 동물 하나를 골라 track_entity 트랙으로 0초부터 12초까지 따라가. 동물이 화면에 잘 보이게 거리를 잡아.
3. speed 트랙으로 중간에 느려졌다가 다시 원래 속도로 돌아오게 해.
4. 영상으로 뽑을 구간을 0초부터 12초까지로 정해.
5. 미리보기 그림을 세 장 이상 받아서 보고, 가장 아쉬운 점 하나를 골라 카메라를 한 번 고쳐. 고친 뒤 그 자리의 미리보기를 다시 받아서 봐.
6. 끝나면 차례를 놓아. 영상은 뽑지 마.

마지막 줄에는 SCENE 뒤에 장면 아이디만 써."""
SAME_TIME = """Teseract 장면 {scene}만 고쳐 줘. 다른 장면은 건드리지 마.

fov 트랙을 새로 더하고 0, 1, 2, 3, 4, 5, 6, 7초에 키프레임을 하나씩, 한 번에 하나만 넣어. 값은 {first}부터 시작해서 1씩 커져. 그다음 트랙의 이름을 "{name}"로 바꿔. 다 되면 차례를 놓아."""


class Run:
    def __init__(self, args):
        self.args, self.work = args, args.work.resolve()
        self.hand: game.Hand | None = None
        self.work.mkdir(parents=True, exist_ok=True)
        self.core = Core(args.program, args.data)
        self.file = self.work / "results.json"
        self.known: dict = json.loads(self.file.read_text(encoding="utf-8")) if self.file.exists() else {}

    def keep(self, step: str, verdict: str, plain: str, **evidence) -> None:
        """A step that is done again takes the place of the old result, and says how often it was tried."""
        tries = self.known.get("results", {}).get(step, {}).get("tries", 0) + 1
        result = {"verdict": verdict, "plain": plain, "tries": tries, "at": time.strftime("%Y-%m-%d %H:%M"), **evidence}
        self.known.setdefault("results", {})[step] = result
        self.save()
        measure.emit({"step": step, **result}, f"{step}단계: {measure.PLAIN_WORD[verdict] if verdict != measure.PASS else '됨'}. {plain}")

    def save(self, **more) -> None:
        self.known.update(more)
        self.file.write_text(json.dumps(self.known, ensure_ascii=False, indent=1), encoding="utf-8")

    def need(self, name: str):
        if name not in self.known:
            raise SystemExit(f"{name} is not known yet. Do the earlier steps first, with the same --work.")
        return self.known[name]

    def folder(self, name: str) -> Path:
        """A new folder for this try."""
        return next(path for i in range(1, 1000) if not (path := self.work / f"{name}-{i}").exists())

    # ---- step 1

    def record(self) -> None:
        core = self.core
        games = [one for one in core("status")["games"] if one["role"] == "main"]
        if len(games) != 1 or games[0]["place"] not in ("world", "server"):
            raise SystemExit(f"exactly one game of the user has to be in its world: {games}")
        # A name of its own, so that Claude Code does not have to guess between two tries.
        name = f"{NAME} {time.strftime('%H시 %M분 %S초')}"
        recording = core("recording_start", name=name)["recording_id"]
        time.sleep(RECORD_SECONDS / 2)
        core("marker_add", label="가운데")
        time.sleep(RECORD_SECONDS / 2)
        core("recording_stop")
        info = core("recording_info", recording_id=recording)
        last = info["duration_ticks"] - 1
        mobs = [one for one in core("summary_entities_in_range", recording_id=recording, from_tick=0, to_tick=last)["items"] if one["kind"] == "mob"]
        ways = {}
        for one in mobs:
            points = [point["pos"] for point in core("summary_entity_path", recording_id=recording, uuid=one["uuid"], from_tick=0, to_tick=last, step=10)["points"]]
            ways[one["name"] or one["type"]] = round(sum(((a[0] - b[0]) ** 2 + (a[2] - b[2]) ** 2) ** 0.5 for a, b in zip(points, points[1:])), 1)
        self.save(recording=recording, name=name, ticks=info["duration_ticks"])
        fine = info["state"] == "finished" and info["world_kind"] == "singleplayer" and len(info["markers"]) == 1 and max(ways.values(), default=0) >= 3
        # A game that cannot keep up makes fewer ticks. Fewer than nine tenths would not be real time any more.
        fine = fine and info["duration_ticks"] >= RECORD_SECONDS * 20 * 0.9
        self.keep("1", measure.PASS if fine else measure.FAIL, f"{info['duration_ticks']}틱을 녹화했고 움직인 생물은 {sum(1 for way in ways.values() if way >= 3)}마리", recording=info, blocks_walked=ways, minecraft=games[0]["mc_version"])

    # ---- steps 2, 3, 4 and 6

    def scene_of_the_check(self) -> str:
        """A turn through the stage that shows its squares and the clock, for step 5. Slows down in the middle."""
        core = self.core
        scene = core("scene_create", recording_id=self.need("recording"), name="재는 장면")["id"]
        core("turn_take", scene_id=scene)

        def track(kind: str, points: list, way: str = "smooth") -> None:
            made = core("track_add", scene_id=scene, kind=kind)["track_id"]
            core("keyframes_set_bulk", scene_id=scene, keyframes=[{"track_id": made, "t": t, "value": value, "interpolation": way} for t, value in points])

        def spot(x, y, z, yaw, pitch) -> dict:
            return {"pos": [x, y, z], "yaw": yaw, "pitch": pitch}

        track("camera", [(0, spot(-9, 103, -12, -20, -3)), (3, spot(-3, 106, -9, 12, 2)), (6, spot(5, 104, -12, 14, -5)), (9, spot(9, 107, -8, 32, 0)), (12, spot(2, 102.5, -13, -8, -8))])
        track("fov", [(0, 75), (6, 68), (12, 80)])
        track("roll", [(0, 0), (4, 7), (8, -7), (12, 0)])
        track("speed", [(0, 1), (4, 1), (5, 0.5), (7, 0.5), (8, 1)], "linear")
        core("scene_set_range", scene_id=scene, in_point=0, out_point=12)
        core("turn_release", scene_id=scene)
        return scene

    def export(self, scene: str, seconds: float = 1800) -> dict:
        """Asked for on the command line, so a hidden game draws."""
        return self.core.wait_job(self.order(scene), ("done", "failed", "cancelled", "paused"), seconds)

    def order(self, scene: str) -> str:
        """A video with the settings of spec 19: 1920x1080, 60 frames a second, with sound. They go into the scene, because
        the camera data takes the size and the frames from there."""
        core, settings = self.core, {"width": self.args.width, "height": self.args.width * 9 // 16, "fps": 60, "format": "mp4_h264", "audio": True}
        now = core("scene_get", scene_id=scene)["export_settings"]
        if any(now[name] != value for name, value in settings.items()):
            core("turn_take", scene_id=scene)
            core("scene_set_export_settings", scene_id=scene, settings=settings)
            core("turn_release", scene_id=scene)
        answer = core("export_start", scene_ids=[scene])["items"][0]
        if "error" in answer:
            raise ToolError(answer["error"])
        return answer["job_id"]

    def direct(self) -> str | None:
        """Steps 2 and 3. Gives the scene that Claude Code made."""
        core, work = self.core, self.folder("claude")
        before, settings = {one["id"] for one in core("scenes_list", recording_id=self.need("recording"))["items"]}, claude.owners_settings()
        process = claude.start(self.args.claude, ONE_SCENE.format(name=self.need("name")), work, core.program, core.data, model=self.args.model)
        try:
            process.wait(self.args.minutes * 60)
        finally:
            process.kill()
        story = claude.read(work)
        made = [one["id"] for one in core("scenes_list", recording_id=self.need("recording"))["items"] if one["id"] not in before and one["created_by"].startswith("ai:claude-code")]
        about = {"model": story.model, "turns": story.result.get("num_turns"), "seconds": round((story.result.get("duration_ms") or 0) / 1000), "only_teseract_tools": story.only_teseract, "owners_settings_unchanged": claude.owners_settings() == settings and getattr(process, "left_settings_alone", True), "folder": str(work)}
        if not story.finished or len(made) != 1 or not story.only_teseract or not about["owners_settings_unchanged"]:
            for step in ("2", "3"):
                self.keep(step, measure.FAIL, f"클로드 코드가 끝까지 하지 못함({story.result.get('subtype') or '답 없음'}, 장면 {len(made)}개)", **about, said=story.result.get("result"))
            return made[0] if made else None
        scene = core("scene_get", scene_id=made[0])
        mobs = {one["uuid"] for one in core("summary_entities_in_range", recording_id=self.need("recording"), from_tick=0, to_tick=self.need("ticks") - 1)["items"] if one["kind"] == "mob"}
        follows = [one for one in scene["tracks"] if one["kind"] == "track_entity" and one["enabled"] and len(one["keyframes"]) >= 2 and one["settings"]["target_uuid"] in mobs]
        speeds = [{key["value"] for key in one["keyframes"]} for one in scene["tracks"] if one["kind"] == "speed" and one["enabled"]]
        read_first = min(story.did("summary_at", "summary_entity_path", "summary_entities_in_range"), default=10**6) < min(story.did("track_add"), default=-1)
        fine = bool(follows) and any(len(values) >= 2 for values in speeds) and read_first and all(step["by"].startswith("ai:claude-code") for step in scene["history"])
        self.keep("2", measure.PASS if fine else measure.FAIL, f"요약을 먼저 읽음: {'네' if read_first else '아니요'}, 트랙: {', '.join(one['kind'] for one in scene['tracks'])}", **about, scene=made[0], tracks=[{"kind": one["kind"], "keyframes": len(one["keyframes"])} for one in scene["tracks"]])
        looks = [i for i in story.did("preview_frames") if story.calls[i].pictures]
        fixes = story.did("keyframe_set", "keyframes_set_bulk", "keyframe_remove", "track_update", "track_add", "track_remove", "undo")
        fixed = [i for i in fixes if looks and looks[0] < i]
        again = [i for i in looks if fixed and i > fixed[0]]
        self.keep("3", measure.PASS if fixed and again and sum(story.calls[i].pictures for i in looks) >= 3 else measure.FAIL, f"그림 {sum(story.calls[i].pictures for i in looks)}장을 보고, 처음 본 뒤 {len(fixed)}번 고치고, {len(again)}번 다시 봄", said=story.result.get("result"), folder=str(work))
        return made[0]

    def shader_pack(self) -> str | None:
        """The pack that is switched on in the user's game."""
        file = self.args.game / "config/iris.properties"
        lines = dict(line.split("=", 1) for line in file.read_text(encoding="utf-8").splitlines() if "=" in line and not line.startswith("#")) if file.exists() else {}
        return lines.get("shaderPack") if lines.get("enableShaders", "true") == "true" and lines.get("shaderPack") else None

    def quiet(self) -> None:
        game, core = self.args.game, self.core
        clock = game / "bench-clock.jsonl"
        watch = undisturbed.Watch(core.pid)
        first = undisturbed.files(game)
        watch.start()
        begun = time.time()
        print(f"지금부터 {self.args.calm}초 동안 아무 일도 하지 않고 게임을 지켜봅니다. 컴퓨터를 건드리지 마세요.", flush=True)
        time.sleep(self.args.calm)
        middle, second = time.time(), undisturbed.files(game)
        jobs = {}
        try:
            scene = None if self.args.no_claude else self.direct()
            for name, one in (("claude", scene), ("check", self.scene_of_the_check())):
                if one:
                    jobs[name] = self.export(one)
                    jobs[name]["camera"] = core("camera_export", scene_id=one, formats=["json"])["files"][0]["path"]
        finally:
            ended = time.time()
            watch.stop()
        third = undisturbed.files(game)
        (self.work / "watch.jsonl").write_text("\n".join(map(json.dumps, watch.looks)), encoding="utf-8")
        self.save(jobs=jobs, scenes={name: job["scene_id"] for name, job in jobs.items()})
        pack, done = self.shader_pack(), [job for job in jobs.values() if job["state"] == "done" and job["drawn_by"] == "worker"]
        verdict = measure.FAIL if len(done) != len(jobs) else measure.PASS if pack else measure.NOT_MEASURED
        self.keep("4", verdict, f"영상 {len(done)}/{len(jobs)}개, {self.args.width}x{self.args.width * 9 // 16} 60fps, 셰이더 팩: {pack or '꺼져 있음'}", jobs={name: {key: job[key] for key in ("state", "frames_done", "frames_total", "output_paths", "error")} for name, job in jobs.items()})
        calm, busy = ([look for look in watch.looks if a <= look["at"] < b] for a, b in ((begun, middle), (middle, ended)))
        lines = [undisturbed.clock_lines(clock, *span) if clock.exists() else [] for span in ((begun, middle), (middle, ended))]
        opened = max((game / "saves").glob("*/session.lock"), key=lambda one: one.stat().st_mtime, default=None)
        result = undisturbed.judge(calm, busy, watch.hidden, watch.loud, *lines, undisturbed.changes(first, second), undisturbed.changes(second, third), opened.parent.name if opened else "")
        words = {"input": "입력", "window": "창", "focus": "초점", "speakers": "소리", "game_itself": "게임 안", "frames": "FPS", "files": "파일"}
        self.keep("6", result["verdict"], ", ".join(f"{words[name]} {'그대로' if part['verdict'] == measure.PASS else '달라짐' if part['verdict'] == measure.FAIL else '모름'}" for name, part in result.items() if name in words), **{"parts": result}, calm_s=round(middle - begun), busy_s=round(ended - middle))

    # ---- step 5

    def compare(self) -> None:
        jobs, seen = self.need("jobs"), {}
        for name, job in jobs.items():
            if job["state"] == "done":
                seen[name] = check_video.check(Path(job["output_paths"][0]), camera.read(job["camera"]), True, 2.0)
        if "check" not in seen:
            self.keep("5", measure.NOT_MEASURED, "잴 영상이 없음")
            return
        shaders = self.compare_shaders(Path(jobs["check"]["output_paths"][0])) if self.shader_pack() else {"verdict": measure.NOT_MEASURED, "why": "no shader pack is on"}
        if again := shaders.pop("without", None):
            # The same scene once more, drawn by itself: are its ticks the same ones?
            seen["check"] = check_video.beside_another(seen["check"], check_video.check(Path(again), camera.read(jobs["check"]["camera"]), False, 2.0))
        verdicts = [seen["check"]["verdict"]]
        # The camera of Claude Code goes where it likes, so the squares may be out of the picture. Only a clear mistake counts.
        if "claude" in seen:
            verdicts.append(measure.FAIL if measure.FAIL in [part["verdict"] for part in seen["claude"].values() if isinstance(part, dict)] else measure.PASS)
        self.keep("5", measure.worst([*verdicts, shaders["verdict"]]), check_video.plain(seen["check"]) + f", 셰이더 {'있음' if shaders['verdict'] == measure.PASS else '확인 못 함' if shaders['verdict'] == measure.NOT_MEASURED else '없음'}", videos=seen, shaders=shaders)

    def compare_shaders(self, with_: Path) -> dict:
        """Switches the pack off in the user's game folder, draws the same scene twice, and switches it on again."""
        file = self.args.game / "config/iris.properties"
        text = file.read_text(encoding="utf-8")
        try:
            file.write_text(re.sub(r"(?m)^enableShaders=.*$", "enableShaders=false", text) if "enableShaders=" in text else text + "\nenableShaders=false\n", encoding="utf-8")
            # A hidden game that runs keeps the pack. It closes by itself when it has nothing to do.
            until = time.monotonic() + 420
            while self.core("status")["background_games"]["games"]:
                if time.monotonic() > until:
                    return {"verdict": measure.NOT_MEASURED, "why": "the hidden game does not close"}
                time.sleep(2)
            jobs = [self.export(self.need("scenes")["check"]) for _ in range(2)]
        finally:
            file.write_text(text, encoding="utf-8")
        if any(job["state"] != "done" for job in jobs):
            return {"verdict": measure.NOT_MEASURED, "why": f"without the pack: {[job['error'] for job in jobs]}"}
        without = [Path(job["output_paths"][0]) for job in jobs]
        return {**check_shaders.check(with_, *without), "without": str(without[0])}

    # ---- step 7

    def take_back(self) -> None:
        core, stand_in = self.core, None
        scene = core("scene_copy", scene_id=self.need("scenes")["check"], name="되찾을 장면")["id"]
        core("turn_take", scene_id=scene)
        # Long enough for a hand. After the end of the recording the world stands still, but the frames go on.
        core("scene_set_range", scene_id=scene, in_point=0, out_point=self.args.long)
        if self.args.stand_in:
            from accept.person import Person

            stand_in = Person(core.data)
            stand_in.opens(self.need("recording"), scene)
        elif self.hand:
            self.open_in_editor(scene)
        else:
            input('편집기에서 장면 "되찾을 장면"을 열고 구경만 하세요. 열었으면 여기서 Enter를 누르세요: ')
        job = self.order(scene)
        # Only who has the turn can lose it. An AI that works on the scene while its video is drawn is what this is about.
        core("turn_take", scene_id=scene)
        started = core.wait_job(job, ("running", "failed", "done"), 600)
        until = time.monotonic() + 120
        while started["state"] == "running" and started["frames_done"] < 30 and time.monotonic() < until:
            time.sleep(0.1)
            started = core("export_status", job_id=job)
        if stand_in:
            stand_in.tool("scene_rename", scene_id=scene, name="사람이 되찾음")
        elif self.hand:
            self.hand.do("picture", file=str(self.work / "take-back-1.png"))
            self.hand.click("turn")
        else:
            print('이제 "되찾기"를 누르세요.', flush=True)
        paused = core.wait_job(job, ("paused", "failed", "done"), 600)
        if paused["state"] == "done":
            self.keep("7", measure.UNDECIDED, "되찾기 전에 영상이 끝남. --long을 늘려 다시 하기", job=paused)
            return
        turn, refused = core("turn_status", scene_id=scene), {}
        for tool, args in (("turn_take", {"scene_id": scene}), ("export_resume", {"job_id": job})):
            try:
                core(tool, **args)
                refused[tool] = "allowed"
            except ToolError as error:
                refused[tool] = error.code
        time.sleep(5)
        stands = core("export_status", job_id=job)
        if stand_in:
            stand_in.tool("turn_release", scene_id=scene)
        elif self.hand:
            self.hand.do("picture", file=str(self.work / "take-back-2.png"))
            self.hand.click("turn")
        else:
            print('이제 "AI에게 넘기기"를 누르세요.', flush=True)
        until = time.monotonic() + 600
        while (now := core("export_status", job_id=job))["state"] == "paused" and time.monotonic() < until:
            time.sleep(0.25)
        done = core.wait_job(job, ("done", "failed", "cancelled"), 1800)
        checks = {
            "paused because it was taken back": paused["state"] == "paused" and paused["pause_reason"] == "taken_over" and paused["frames_done"] < paused["frames_total"],
            "the turn is the person's": turn["holder"] == "human" and turn["taken_back"],
            "an AI cannot take it or go on": set(refused.values()) == {"taken_over"},
            "nothing was drawn meanwhile": stands["state"] == "paused" and stands["frames_done"] == paused["frames_done"],
            "it went on after letting go": now["state"] != "paused" and done["state"] == "done" and done["frames_done"] == done["frames_total"],
        }
        video = check_video.check(Path(done["output_paths"][0]), camera.read(core("camera_export", scene_id=scene, formats=["json"])["files"][0]["path"]), False, 2.0) if done["state"] == "done" else {"verdict": measure.FAIL}
        video = check_video.beside_another(video, self.known.get("results", {}).get("5", {}).get("videos", {}).get("check", {}))
        # The seam: every frame is there and shows its moment. That needs the stage in the picture.
        fine = measure.PASS if all(checks.values()) else measure.FAIL
        self.keep("7", measure.worst([fine, video["verdict"]]), f"{paused['frames_done']}/{paused['frames_total']}장에서 멈췄고, 놓은 뒤 {done['frames_done']}장으로 {'끝남' if done['state'] == 'done' else done['state']}", by="stand-in" if stand_in else "the hand of the bench mod" if self.hand else "a person", checks=checks, video=video)

    def open_in_editor(self, scene: str) -> None:
        """As a person does it: the key, the recording, the scene, and yes, leave the world for it."""
        self.hand.do("key", name="key.keyboard.f6")
        self.hand.click(self.need("recording"))
        self.hand.click(scene)
        until = time.monotonic() + 120
        while "turn" not in (names := self.hand.names()) and time.monotonic() < until:
            if agree := [f"button {one}" for one in LEAVE if f"button {one}" in names]:
                self.hand.do("picture", file=str(self.work / "leave-the-world.png"))
                self.hand.click(agree[0])
            time.sleep(1)
        self.hand.do("picture", file=str(self.work / "editor.png"))
        # Longer than the loop above. It says what is there instead, if this fails.
        self.hand.wait_for("turn", 5)

    # ---- step 8

    def together(self) -> None:
        core, recording = self.core, self.need("recording")
        firsts, scenes, runs = (40, 90), [], []
        settings = claude.owners_settings()
        for number in (1, 2):
            scenes.append(core("scene_create", recording_id=recording, name=f"함께 {number}")["id"])
        for number, (scene, first) in enumerate(zip(scenes, firsts), 1):
            work = self.folder(f"together-{number}")
            runs.append((work, claude.start(self.args.claude, SAME_TIME.format(scene=scene, first=first, name=f"시야 {number}"), work, core.program, core.data, model=self.args.model)))
        try:
            until = time.monotonic() + self.args.minutes * 60
            for _, process in runs:
                process.wait(max(1, until - time.monotonic()))
        finally:
            for _, process in runs:
                process.kill()
        stories, states = [claude.read(work) for work, _ in runs], [core("scene_get", scene_id=scene) for scene in scenes]
        names = [{step["by"] for step in state["history"]} for state in states]
        spans = [(state["history"][0]["at"], state["history"][-1]["at"]) if state["history"] else ("", "") for state in states]
        values = [[key["value"] for track in state["tracks"] if track["kind"] == "fov" for key in track["keyframes"]] for state in states]
        titles = [[track["name"] for track in state["tracks"]] for state in states]
        checks = {
            "both finished": all(story.finished and story.only_teseract for story in stories),
            "each scene was changed by one, and not the same one": all(len(one) == 1 for one in names) and names[0] != names[1] and all(name.startswith("ai:claude-code") for one in names for name in one),
            "at the same time": bool(states[0]["history"] and states[1]["history"]) and spans[0][0] < spans[1][1] and spans[1][0] < spans[0][1],
            "each has its own values and nothing else": values == [[first + i for i in range(8)] for first in firsts] and titles == [["시야 1"], ["시야 2"]],
            "the turns are free again": all(state["turn"]["holder"] == "none" for state in states),
            "the owner's settings are the same": claude.owners_settings() == settings and all(getattr(process, "left_settings_alone", True) for _, process in runs),
        }
        self.keep("8", measure.PASS if all(checks.values()) else measure.FAIL, f"{' / '.join(', '.join(sorted(one)) for one in names)}가 같은 때에 장면 하나씩 고침", checks=checks, values=values, spans=spans, folders=[str(work) for work, _ in runs])

    # ---- the rest

    def launcher(self) -> None:
        """Whether the hidden game starts from what a game of the real launcher said about itself."""
        core = self.core
        scene = core("scene_create", recording_id=self.need("recording"), name="런처 확인")["id"]
        out = self.folder("launcher")
        try:
            pictures = core("preview_frames", out=out, scene_id=scene, t=[0, 5])["items"]
            fine, why = len(pictures) == 2 and all(Path(one["path"]).stat().st_size > 1000 for one in pictures), ""
        except ToolError as error:
            fine, why = False, str(error)
        self.keep("launcher", measure.PASS if fine else measure.FAIL, f"뒤쪽 게임이 그림 두 장을 그림: {out}" if fine else why, by="the owner has to say that this game came from the real launcher")

    def table(self) -> None:
        print("| 단계 | 결과 | 증거 | 때 | 몇 번째 |\n|---|---|---|---|---|")
        for step, one in sorted(self.known.get("results", {}).items()):
            word = {"pass": "됨", "fail": "안 됨", "undecided": "판정 못 함", "not_measured": "못 확인"}[one["verdict"]]
            print(f"| {step} | {word} | {one['plain'].replace('|', '/')} | {one['at']} | {one['tries']} |")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    steps = {"1": Run.record, "2-4": Run.quiet, "5": Run.compare, "7": Run.take_back, "8": Run.together, "launcher": Run.launcher, "table": Run.table}
    parser.add_argument("steps", nargs="+", choices=steps)
    parser.add_argument("--work", type=Path, required=True)
    for name in ("--program", "--data", "--game"):
        parser.add_argument(name, type=Path)
    game.options(parser, required=False)
    parser.add_argument("--claude", default="claude", help="the program, or `elsewhere`: see bench/accept/claude.py")
    parser.add_argument("--model", default="opus")
    parser.add_argument("--minutes", type=float, default=15, help="how long one Claude Code may take")
    parser.add_argument("--no-claude", action="store_true")
    parser.add_argument("--calm", type=int, default=60, help="seconds of watching before the work")
    parser.add_argument("--width", type=int, default=1920)
    parser.add_argument("--long", type=int, default=60, help="seconds of the video in step 7")
    parser.add_argument("--stand-in", action="store_true")
    args = parser.parse_args()
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    if args.mod:
        args.game, args.data = game.FOLDER, game.DATA
        args.program = args.data / "bin" / ("teseract.exe" if process.WINDOWS else "teseract")
        with game.of(args) as started:
            return work(args, steps, started.hand)
    if not (args.program and args.data and args.game):
        parser.error("either --mod, or --program, --data and --game")
    return work(args, steps, None)


def work(args, steps: dict, hand) -> int:
    if own := args.ffmpeg or next(iter(sorted((args.data / "bin").glob("ffmpeg-*"))), None):
        # The one that Teseract got for itself will do.
        os.environ.setdefault("TESERACT_BENCH_FFMPEG", str(own.resolve()))
    run = Run(args)
    run.hand = hand
    for step in args.steps:
        steps[step](run)
    return 0 if all(one["verdict"] == measure.PASS for one in run.known.get("results", {}).values()) else 1


if __name__ == "__main__":
    raise SystemExit(main())
