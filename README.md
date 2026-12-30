# Teseract

**A Minecraft mod that records your play, lets you direct a camera through it afterwards, and exports a video.** Recording, camera and export all happen inside the game.

![A recording is opened, two keyframes are set, the camera move is played, and the video is exported](docs/images/first-video.webp)

*About 35 seconds. Waiting times are cut out, and some steps are sped up.*

[Install](#install-in-three-steps) · [First video](#your-first-video-in-five-steps) · [What does not work](#what-does-not-work) · [한국어](README.ko.md)

> **NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT.**

**Contact:** questions and faults go into the [issues on GitHub](https://github.com/Rayul0325/teseract/issues). Tell us about a security hole in a [private report](https://github.com/Rayul0325/teseract/security/advisories/new), never in an issue. There is no mail address and no chat.

**The code and its tests were written by an AI** (Claude). A person decided what to build and chose between the ways to do it. Most of the checking was done by AI too.

## This is a beta

It is the first version for others, and there are things left to mend. If a scene matters to you, export it as a video as well.

**What works**

- Recording in your own worlds and on servers
- Moving the camera with keyframes, slow motion, following a creature or a player, changing the sky and the weather
- Exporting an MP4 with the sounds of the game, and with shaders if you have Sodium and Iris
- Bringing in 26.4 recordings of the mod Flashback
- Asking an AI such as Claude Code to do it for you

**What does not work yet**

- Anything but Minecraft **26.4** with **Fabric**. No other versions, no Forge, no NeoForge.
- Your own music, several scenes in one video, text on the picture
- Recording voice chat

**Where it was tried**

- **Made and tried on Macs with Apple chips.** The whole set of automatic tests passed there with Vulkan, on a visible screen. With OpenGL, this version passed the tests of the editor and a few others.
- **On Windows (64-bit Intel or AMD) nobody has started this version yet.** Earlier versions passed automatic tests there, without a window.
- Nobody has played with it on Linux or on a Mac with an Intel chip.

There is more under [What does not work](#what-does-not-work) and [What was never tried](#what-was-never-tried).

## Install in three steps

1. Install [Fabric](https://fabricmc.net/use/) for Minecraft 26.4.
2. Put two files into the folder `mods` of your game: `teseract-fabric-26.4-0.1.0.jar` from the [releases](https://github.com/Rayul0325/teseract/releases), and [Fabric API](https://modrinth.com/mod/fabric-api).
3. Start the game.

## Your first video in five steps

1. Enter a world and press **F7**. Play for a while and press **F7** again. The recording is saved.
2. Press **F6**, pick the recording and press **Edit**. You are asked before the game leaves your world.
3. Hold the mouse on the picture, fly with the mouse and the movement keys, and press **C**. You need not let go. That place of the camera at that moment is now a *keyframe*.
4. Click a later moment in the timeline below, fly somewhere else, and press **C** again. Press **Space**, and the camera moves from one place to the other.
5. Press **Export** at the top right, then **Start export**. When it is done, **Open folder** shows you the video.

The first time, a small card in the game tells you what comes next, too.

## What you need

- Minecraft: Java Edition 26.4 (tried with 26.4.1)
- [Fabric Loader](https://fabricmc.net/use/) 0.20.1 or newer, and Fabric API (tried with 0.170.1)
- A Mac, or Windows or Linux on a 64-bit Intel or AMD processor (x86-64). Windows and Linux on ARM will not do. What was really tried on which computer is [further down](#what-was-never-tried).
- About 4 GB of free memory for previews and videos that you or an AI ask for from outside the game. A second, hidden game draws them.

Sodium 0.9.4, Iris 1.12.5 and Mod Menu 22.0.0-rc.3 work together with it. You do not need them.

## Once it is installed

The mod file holds a second program, the *core*, for each system. It reads and writes your recordings and calculates the camera. The mod takes it out by itself, starts it beside the game, and it ends two minutes after nobody needs it any more. It listens only to programs on the same computer.

**Updating:** replace the mod file and start the game. If something is still going on in the old core, such as a video, or a scene that somebody is editing, the new one takes over when that is done. A scene that an AI or a command has left lying is free again after ten minutes.

Your things are in one folder, whatever launcher you use:

| System | Folder |
|---|---|
| Mac | `~/Library/Application Support/Teseract` |
| Windows | `%APPDATA%\Teseract` |
| Linux | `~/.local/share/teseract` |

**Your system may warn you.** The programs in the mod file are not signed by a company that Apple or Microsoft knows.
- *Mac:* the core that the mod takes out starts without a question. If you got the program by itself from the internet, macOS may refuse to open it.
- *Windows:* SmartScreen or a virus scanner may ask about `teseract.exe`, or hold it back. It is in the folder above, in `bin`.

## Recording

1. Enter a world or a server and press **F7**. The corner of the screen shows that it is recording.
2. Play.
3. Press **F7** again. The recording is saved.

| Key | |
|---|---|
| F6 | Open the editor |
| F7 | Start and finish recording |
| F8 | Pause and go on |
| F9 | Add a marker at this moment |
| F10 | Cancel the recording |

The pause menu has **Start Recording** too, right below its own buttons. While you record, it shows **Finish Recording** with the time, and below it pause and marker. You can change the keys in Minecraft's own list of keys, or in the editor under **Menu > Keys**. If the game goes down while it records, what was saved up to then is still there.

The first time, a line in the corner says which key comes next, and in the editor a small card leads you to your first video in four steps: move the camera, add a camera keyframe, make it move, export the video. It goes on by itself as you do them, and nothing waits for it. **Skip the guide** ends it for good. To see it again: **Menu > Settings > First guide**.

## The editor

Press **F6**, or **Recordings** on the title screen, and open a recording. To watch one, the game leaves your world or server first, and asks before it does.

A recording is what happened. A *scene* is one way to show it. You can make as many scenes from one recording as you like.

1. Hold the mouse on the picture and fly with the mouse and the movement keys. The wheel sets the speed.
2. Press **Add Keyframe from View** (C). A keyframe says: at this moment, the camera is here.
3. Go to another moment in the timeline, fly somewhere else, and press it again. The camera now moves from one place to the other.
4. Press **Space** to watch.

**Add track** gives you more: FOV, Roll, Speed (slow motion and standstill), Time of Day, Timelapse, Follow (a creature or a player), Orbit (around something), and Camera Shake. Everything is saved as you go, and **Undo** takes back one step after another.

Click a keyframe, and its values are on the right. The picture follows while you pull a slider. Type into the number beside it for a value that the slider does not have.

With nothing picked, **Visuals** at the top right changes the color of the sky, the fog and the weather, and lights up dark places. **Green background** paints the sky in the green for cutting out. A shader pack that paints the sky by itself may hide the colors, the fog and falling snow, and with shaders on it says so there. For the green background, turn shaders off with such a pack: with the one we tried (Complementary Reimagined), clouds and haze stayed over the green.

**Hide** in the same place takes players, creatures, blocks, particles and name tags off the picture. Find them by name, or press **Pick in the picture** and click them. Sounds stay, and so does the shade of a hidden block. **HUD** shows the chat, the boss bar and other parts of the screen.

The keys for playing and moving around are those of Premiere Pro.

| Key | |
|---|---|
| L, K, J | Play forward, stop, play backward. Press L or J again for 2, 4 and 8 times the speed |
| Shift+L, Shift+J | Slowly forward and backward. Hold K and press L or J for one frame, or keep both down to play slowly |
| Left, Right, with Shift | One frame, five frames |
| Up, Down | Keyframe before, next keyframe |
| I, O | In Point and Out Point, where the video begins and ends. With Shift you go there, and Ctrl+Shift+X clears both |
| M, Shift+M | Add a marker, go to the next one |
| =, -, \ | Zoom the timeline in and out, or see all of it |
| Ctrl+M | Export |

Backward, the world follows only from time to time, and the picture stands still for a moment then. With the editor hidden only the camera goes back. When you stop, you see exactly that moment.

**Menu > Keys** shows all keys. Click one and press another to change it. The other windows are in the same menu: videos, camera data, trash and settings.

**F1** hides the whole editor, and you fly around in the recording: the mouse looks without a button, the movement keys fly, the wheel sets the speed, L plays, K stops, and C adds a keyframe from the view. Pictures that you take with **F2** have nothing of the editor on them. **F1** or Esc brings the editor back, with the camera where you flew.

**Menu > Minecraft settings** opens the game's own settings: field of view, distance, graphics, keys, resource packs and shader packs. Close them and you are back where you were. The game's field of view is for flying without the editor; that of the video is set by the scene's track.

### Bringing in recordings of Flashback

If you have recordings of the mod Flashback, press **Bring in** in the list of recordings and choose a file, or drop the file there. They are `.zip` files in `flashback/replays` in the Minecraft folder. Afterwards it is a recording like any other. The file itself is only read and stays as it is. For now this works with recordings from Minecraft 26.4 and 26.4.1. If something could not come along, it says so beside the recording.

## Making a video

Press **Export** in the editor, choose, and press **Start export**. It begins at the first keyframe and ends at the last one, unless you set an In Point and an Out Point (I and O). A scene without keyframes has no length yet: press **Use the whole recording** in the same window, and all of it becomes the video, seen through the eyes of whoever recorded it.

| | As it comes | You can choose |
|---|---|---|
| Size | 1920×1080 | 2560×1440, 4K, upright for Shorts, 1280×720, or your own |
| Frame rate | 60 | 24, 30, or your own |
| Kind of file | MP4 (H.264) | MP4 (H.265), or PNG pictures with the sound in a WAV file |
| Quality | automatic | your own number |
| On the picture | nothing extra | hearts and hotbar, hand, names above players |
| Sound | game sounds | background music as well, or none |

The game then draws the video picture by picture and shows how far it is. Until it is done you cannot edit in this game; afterwards you are back where you were. You can pause it and go on later. If a video has waited and its turn comes while you are editing, you are asked first and can say **Later**. Every picture is drawn for its exact moment, so a slow computer takes longer but the video never stutters.

The same window lists the videos you have made, with **Open folder**. They are in the folder `exports`, unless you choose another one. Nothing is ever overwritten.

**ffmpeg.** Videos are written by a separate free program, [ffmpeg](https://ffmpeg.org). If your computer has a suitable one, Teseract uses it. If not, it downloads version 9.1 once, with the first video, and checks that the file is the right one: 119 MB on Windows (from the builds of gyan.dev on GitHub), 29 MB on a Mac with an Apple chip and 34 MB on one with Intel (martin-riedl.de), 65 MB on Linux (from FFmpeg-Builds on GitHub). ffmpeg is under the GPL and is not part of Teseract.

## Letting an AI do it

Start Minecraft once with the mod first, so that the program is in its place. Then tell [Claude Code](https://claude.com/claude-code) about it.

Mac:

```sh
claude mcp add --scope user teseract -- "$HOME/Library/Application Support/Teseract/bin/teseract" mcp
```

Windows, in the Command Prompt (`cmd`):

```bat
claude mcp add --scope user teseract -- "%APPDATA%\Teseract\bin\teseract.exe" mcp
```

Now ask for something, for example: *"Look at my last Teseract recording. Make a scene that follows the horse, slow it down when it jumps, look at some previews, and make a video."*

- The AI never takes over your screen. It draws in a hidden game of its own, without a window and without sound. The only things it can do in your game are the recording keys, and then you see who did it.
- **Turns.** One at a time edits a scene. An AI may take a scene without asking, and the editor then says in large letters that it is at work. **Take back**, or just changing something, makes it yours again at once, and no AI can take it until you let go: with **Hand over to AI**, by going to another scene, or after ten minutes without a change. What the AI did stays, and **Undo everything the AI did** takes away all of its last turn.
- Several AIs can work at the same time, each in a scene of its own.

### Other programs, over HTTP

`teseract mcp`, as above, is the better way: it tells two windows of the same AI program apart by itself, and gives a scene back when the window closes. If your program speaks only HTTP, use `http://127.0.0.1:47825/mcp`. The present address is in the file `endpoint.json` in the Teseract folder. Every request needs two headers: `X-Teseract-Key` with what is in the file `key`, and `X-Teseract-As` with a name of its own for each window, or two of them count as one and get in each other's way. Over HTTP nothing starts the core, so it answers only while Minecraft with Teseract, or something else that uses the core, is running.

```sh
claude mcp add --transport http teseract-http http://127.0.0.1:47825/mcp --header "X-Teseract-Key: $(cat "$HOME/Library/Application Support/Teseract/key")" --header "X-Teseract-As: second-window"
```

**If other people have accounts on your computer, do not use HTTP.** The command above writes the key into the settings of your AI program, which sends it to port 47825 whether Teseract is there or not. While the core is not running, a program of another user can sit on that port and get the key, and with the key it can do everything the AI can. `teseract mcp` first makes sure that it is talking to your own core. If you think somebody has the key, close Minecraft and the AI program, wait until the core has ended (two minutes), and delete the file `key`: a new one is made, and the old one is worth nothing.

## Commands

Everything the AI can do, you can do in a terminal. First give the program a short name.

Mac:

```sh
alias teseract="'$HOME/Library/Application Support/Teseract/bin/teseract'"
teseract status
teseract --help
```

Windows (`cmd`):

```bat
set PATH=%APPDATA%\Teseract\bin;%PATH%
teseract status
teseract --help
```

`teseract --help` lists all tools, and `teseract export_start --help` explains one. From a recording to a video, the same on every system:

```sh
teseract recordings_list
teseract scene_create --recording_id RECORDING --name "First try"
teseract turn_take --scene_id SCENE
teseract summary_at --recording_id RECORDING --tick 20
teseract track_add --scene_id SCENE --kind camera
teseract keyframe_set --scene_id SCENE --track_id TRACK --t 0 --value "{\"pos\": [0, 90, 0], \"yaw\": 0, \"pitch\": 30}"
teseract keyframe_set --scene_id SCENE --track_id TRACK --t 2 --value "{\"pos\": [10, 90, 0], \"yaw\": 20, \"pitch\": 30}"
teseract preview_frames --scene_id SCENE --t 0,1,2 --out pictures
teseract export_start --scene_ids SCENE
teseract export_status
teseract exports_list
teseract turn_release --scene_id SCENE
```

Put the ids from the answers in place of `RECORDING`, `SCENE` and `TRACK`, and places near the `eye_pos` that `summary_at` tells in place of the ones here, or the camera looks at nothing. `export_status` shows the videos that are not finished yet, `exports_list` all of them and where their files are. A game has 20 ticks a second.

Always end with `turn_release`. A scene that you leave without it stays yours for ten minutes. Previews and videos work without a game running, if you have started the game with Teseract at least once.

A few settings:

```sh
teseract settings_get
teseract settings_set --key language --value en
teseract settings_set --key auto_record --value true
```

With `auto_record`, it starts recording by itself whenever you enter a world or a server.

The same settings are in the editor under **Menu > Settings**: recording by itself, a marker when you go to the Nether or the End, the folders for recordings and videos, your own ffmpeg, how many hidden games may run at once and how much memory each gets, and the language of messages.

## After Effects, Blender, Premiere

This is for people who already work with these programs. Teseract makes the video without them.

Teseract can write the movement of the camera into files, so that things you add in another program stay in their place in the picture. It takes the same part of the scene as the video. In the editor: **Menu > Camera data > Save the camera data**. As a command:

```sh
teseract camera_export --scene_id SCENE --formats json,ae_jsx,blender_glb
```

- **After Effects:** *File > Scripts > Run Script File*, and choose the `.jsx` file. It makes a composition of the right size with a 3D camera. One block is 100 pixels.
- **Blender:** first set the frame rate and the size of the picture to those of your video, **before** you open the file. A `.glb` file cannot tell Blender either of them. Set the start frame to 0 as well, because the first frame of the video is 0. Then *File > Import > glTF 2.0*. For a rate like 29.97, set 30 first and the right one afterwards. If the field of view changes, you need Blender 4.2 or newer. One block is one metre.
- **Premiere Pro** cannot read cameras. Go through After Effects.
- The `.json` file has the plain numbers, for programs of your own.

## Deleting, and getting it back

What you delete in the editor goes to Teseract's own trash without a question, and **Bring back** appears at once. Later you find it under **Menu > Trash**: recordings with their scenes, scenes, and videos. It stays there until you press **Empty the trash**, which asks once and then deletes for good.

As commands:

```sh
teseract recording_delete --recording_id RECORDING
teseract trash_list
teseract trash_restore --item_id ITEM
```

`teseract trash_empty` deletes for good. It works only in a terminal: it shows how many recordings are in the trash and how large they are, and asks first. An AI that is connected as above does not have that command.

## Before you give a recording to somebody

A recording holds what your game received, and that is more than you see in the video:

- the **chat**, also of others
- the **names and account ids** of the players
- the **address of the server** or the name of the world
- the **coordinates** of everything, so also where your base is
- your **mods that add things** such as blocks, creatures or items: their id, name and version, and the names of what they add. These are the mods in your game, not those of the server

Your login is not in it, nor the keys that sign chat messages, nor the packets of voice chat mods that we know of. A finished video holds only its pictures and sounds. The files with camera data hold coordinates and the names of markers.

## What does not work

- **Mac with OpenGL, Sodium and Iris together:** the game crashes in Apple's graphics driver when you change worlds, also when you only enter the Nether. It does the same without Teseract. With Vulkan, which Minecraft 26.4 uses unless you change it, all of them work together.
- **Windows, and Minecraft closes by itself while it starts:** this can be a fault of some Java builds with Vulkan (JDK-8394484), which happens without any mod too. Use the Java that the official launcher brings, or Microsoft's build of Java 25.0.5.1 or newer.
- A recording can only be watched with the Minecraft version it was made with (26.4 now).
- It does not record voice chat, and you cannot add music of your own.
- Mods that were not there while recording, and servers with mods of their own, can look different when you watch.
- Only programs on the same computer can connect.

## What was never tried

We say it rather than guess:

- Macs with Intel chips. The core is made for them, but it never ran on one.
- Minecraft with this mod on Linux. An earlier core passed its tests there, and the library of the editor drew in a test, but nobody has played with it.
- Video with the encoders of AMD and Intel graphics. It should use them, or else the processor.
- Playing on Windows with OpenGL. There earlier versions were only tried with Vulkan, which Minecraft 26.4 uses unless you change it, and nobody saw a window with OpenGL.
- After Effects itself, and so the way into Premiere. The script was only tested without the program.
- A launcher like the official one with a real login, for the hidden game.
- Flashback recordings made with 26.4 itself, by other people, or an hour long. We tried seven of our own from 26.4.1.
- Public servers, and games with many other mods. We tried one server of our own, and of other mods only Sodium, Iris, Mod Menu and Flashback, not all at once.

## Taking part

[CONTRIBUTING.md](CONTRIBUTING.md) says how to build it on your own computer and where what is written. [SECURITY.md](SECURITY.md) says what to be careful with and how to report a hole, and [CHANGELOG.md](CHANGELOG.md) what changed.

**Please do not open recordings from people you do not know.** A file that somebody spoiled on purpose can make the game hang.

## Licence

Teseract is under the [Apache License 2.0](LICENSE). What it contains of others, and under which terms, is in [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md) and [THIRD-PARTY-LICENSES.txt](THIRD-PARTY-LICENSES.txt), also inside the mod file.

NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT.
