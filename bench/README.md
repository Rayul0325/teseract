# bench

Measurements of size, speed and memory, and the last check of the first release from beginning to end. Python 3.9 or newer without packages, and ffmpeg.
What each number means, and how chance is told from a difference: `docs/verification/weight.md`. What to do by hand:
`docs/verification/first-release.md` and `docs/verification/flashback.md`.

| File | What it does |
|---|---|
| `size.py` | size of the programs and of the mod file |
| `bare/bare.py` | whether the editor opens by its button in a game with nothing but Fabric API beside the mod |
| `idle.py` | memory, processor time and start of a resting core |
| `fps/fps.py` | frames while recording, against a game without the mod. `fps/clock.gradle` builds its clock, a small mod, without a change to the mod's own build |
| `beside_flashback.py` | plays the rounds beside Flashback by itself, through the buttons on the screen (only a Mac with a screen of two pixels to one) |
| `against_flashback.py` | size of a recording and time of a video beside Flashback, only from outside |
| `stage/make_pack.py`, `stage/make_world.py` | a room with colored squares, a clock and a bell at known places; the second one makes a world and checks it in a real server |
| `analysis/check_video.py` | a finished video of the stage against the camera data: place, time, sound |
| `analysis/check_shaders.py` | whether a shader pack is in a video |
| `accept/first_release.py` | the eight steps of the last check. With `--mod` it starts the game itself |
| `accept/game.py` | the finished mod in a game of its own, and a hand for its keys and buttons. Also by hand: `game.py --mod … key:key.keyboard.f6 names window:seen.png` |
| `accept/claude.py` | runs Claude Code with only Teseract's tools; `--ssh` lends it to a computer without a sign-in |
| `film/film.py` | the sample film, made only with Teseract's commands: records what is played, makes the scenes, puts the videos behind each other. `film/places.py` found its place among many seeds, `film/place.py` is what was built there, `film/shots.py` is what is played and how the camera sees it, `film/player.py` is the game that is recorded, `film/look.py` looks around in it |
| `lib/` | shared parts |

Every measuring script prints one line of JSON and one plain line, and ends with 0 (goal reached), 1 (missed) or 3 (not
known: too few rounds, or something was missing).

Tests, about a minute: `python3 -m unittest discover -s bench/tests`

**Making the sample film again**, on a computer with a strong graphics card and 20 GB of free memory. The shader pack and its mods are not in here.

```sh
python bench/film/player.py play --mod <mod .jar> --pack <ComplementaryReimagined .zip> --shader-mods <sodium.jar> <iris.jar> --ffmpeg <ffmpeg> &
python bench/film/film.py record                              # five parts, seven minutes
python bench/film/player.py stop
python bench/film/film.py stills <folder> --ffmpeg <ffmpeg>   # look, change shots.py, look again
python bench/film/film.py film <film.mp4> --ffmpeg <ffmpeg>
```

**Trying the last check without a game**, with the real core and the pretend game of the core's tests. Everything works then
but the pictures, which are only stripes, so step 5 has to say that the video is wrong. Without `--no-claude` it uses Claude Code
three times.

```sh
mkdir -p try/data try/game
printf '[advanced]\nhttp_port = 0\n' > try/data/settings.toml
teseract core --data try/data
teseract-pretend-minecraft play try/data try/game &
python3 bench/accept/first_release.py 1 2-4 5 7 --work try/work --program <teseract> --data try/data --game try/game \
  --no-claude --stand-in --calm 5 --width 640 --long 160
```

No script starts PowerShell: where the virus scanner does not answer, it hangs.
Never run `gradlew --stop` on a shared computer: it ends the builds of everybody there, not only your own.
