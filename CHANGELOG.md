# Changes

## 0.1.0-beta

The first public version, for Minecraft 26.4 and 26.4.1 with Fabric.

**What it does**
- Records what your game sees, also through changes of dimension and pauses, and keeps what was recorded if the game goes down.
- Plays a recording in the game, with jumps to any moment.
- An editor in the game: camera, field of view, roll, speed, time of day, timelapse, following, circling and shaking, with curves and graphs. The path of the camera can be picked up and bent in the picture itself.
- Keyframes while you fly: C puts one down, and you need not let go of the picture. F1 hides the editor. The keys for playing are those of Premiere Pro, also backward.
- Changes the look of a scene: sky, fog, weather, light, a green background, and hiding players, creatures, blocks, particles and names.
- Makes videos with sound and shaders: MP4 or single pictures, up to 4K and upright too.
- Lets an AI or a script do the same over MCP, HTTP and a command, in a hidden game of its own.
- Brings in recordings of Flashback that were made with Minecraft 26.4.1. Those from 26.4 are taken too, but we have never had one to try.
- Writes the movement of the camera for After Effects and Blender.

**What to know**
- It is a beta. Recordings that you make now are meant to open in later versions, but keep a copy of what matters to you.
- It was tested as a whole on a Mac with an Apple chip, with Vulkan. With OpenGL the editor and some other parts were tested. On Windows and Linux nobody has started this version yet; earlier ones passed tests on Windows.
- If you have mods that add blocks, creatures or items, a recording keeps their names and numbers, but playing it does not use them yet. With other mods, or on a server with other numbers, such things can look different.
- Please do not open recordings from people you do not know. Numbers and texts that we found to freeze the game are cut, but there are more ways than we have looked at. [SECURITY.md](SECURITY.md) says more.
- What does not work and what nobody has tried is in the guide: [What does not work](README.md#what-does-not-work), [What was never tried](README.md#what-was-never-tried).
