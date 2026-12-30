"""Opens camera files in Blender without a window and compares its picture with that of the game.

blender --background --factory-startup --python-exit-code 1 --python blender.py -- <folder> ...
Each folder has camera.glb and expected.json. "--still" before the folders: this Blender does not know a
moving field of view, so only the first frame has to fit when the field of view moves.
"""

import json
import math
import os
import sys

import bpy
from bpy_extras.object_utils import world_to_camera_view
from mathutils import Vector

folders = sys.argv[sys.argv.index("--") + 1:]
still = "--still" in folders
folders = [folder for folder in folders if folder != "--still"]
largest = 0.0

for folder in folders:
    with open(os.path.join(folder, "expected.json"), encoding="utf-8") as file:
        expected = json.load(file)
    fps, count = expected["fps"], expected["frame_count"]
    bpy.ops.wm.read_factory_settings(use_empty=True)
    scene = bpy.context.scene
    # What the user has to set by hand, before opening the file.
    scene.render.fps = max(round(fps), 1)
    scene.render.resolution_x, scene.render.resolution_y = expected["width"], expected["height"]
    bpy.ops.import_scene.gltf(filepath=os.path.join(folder, "camera.glb"))
    scene.render.fps_base = scene.render.fps / fps

    cameras = [thing for thing in bpy.data.objects if thing.type == "CAMERA"]
    assert len(cameras) == 1, cameras
    camera = cameras[0]
    scene.camera = camera
    assert camera["frame_count"] == count and abs(camera["fps"] - fps) < 1e-9
    assert camera["open_at_fps"] == scene.render.fps
    assert (camera["width"], camera["height"]) == (expected["width"], expected["height"])
    markers = [dict(marker) for marker in camera["markers"]]
    assert all(set(marker) == {"time", "label"} for marker in markers), markers
    origin = list(camera["origin"])

    first, last = camera.animation_data.action.frame_range
    assert abs(first) < 1e-6, first
    length_error = last - (count - 1)

    with open(os.path.join(folder, "camera.glb"), "rb") as file:
        moving = b"KHR_animation_pointer" in file.read()
    error, looked = 0.0, 0
    for shown in expected["frames"]:
        if still and moving and shown["frame"] > 0:
            break
        looked += 1
        scene.frame_set(shown["frame"])
        for point, pixel in zip(shown["points"], shown["pixels"]):
            x, y, z = (point[i] - origin[i] for i in range(3))
            seen = world_to_camera_view(scene, camera, Vector((x, -z, y)))
            off = math.hypot(seen.x * expected["width"] - pixel[0], (1.0 - seen.y) * expected["height"] - pixel[1])
            error = max(error, off)
    print(f"{os.path.basename(folder)}: {error:.6f} pixels, {looked} frames looked at, "
          f"last keyframe {last:.4f} of {count - 1}, {len(markers)} markers")
    assert abs(length_error) < 0.01, length_error
    assert error < 1.0, error
    largest = max(largest, error)

print(f"Blender {bpy.app.version_string}: largest error {largest:.6f} pixels, everything is right")
