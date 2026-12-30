# Taking part

Reports of faults, questions and ideas are welcome in [the issues](https://github.com/Rayul0325/teseract/issues), in English or Korean. A security hole goes [the private way](SECURITY.md#telling-us-about-a-hole). For a larger change, please open an issue first, so that nobody works for nothing.

## Building it on one computer

You need:

| | |
|---|---|
| Rust | 1.90 or newer (tried with 1.100.1) |
| A C compiler | the Xcode command line tools, MSVC, or gcc |
| Java | 25 (JDK) |
| Python | 3.9 or newer, as `python3`. No packages |

**A mod file that you can put into your game:**

```sh
scripts/build-here.sh
```

It says at the end where the file is. It works only on the kind of system it was made on. On Windows, run it in the shell of Git for Windows. The first time, Gradle downloads Minecraft and the libraries.

With the tests below, all of this takes about 5 GB of disk. On a Mac with an Apple chip it took 8 minutes from an empty folder, 2 and a half of them for the mod file. Nobody has built this version from an empty folder on Windows, Linux or a Mac with an Intel chip yet. If you do, tell us how it went.

**The tests that need no game:**

```sh
cd core
cargo fmt --check
cargo clippy --workspace --all-targets --locked -- -D warnings
cargo test --workspace --locked
cargo build -p teseract-link --bin teseract-stand-in-core --locked
cd ../mod/fabric-26.4
./gradlew build -x runClientGameTest
```

`cargo test` says that 26 tests are ignored. That is on purpose: they need ffmpeg, a graphics card, the internet, a small disk or recordings that are not in the repository, they take long, they only measure something, or another test starts them. Each says why.

**The tests in a real game** (they open a window and make no sound): `./gradlew runClientGameTest -Pgraphics=vulkan`, and the same with `opengl`. They need `cargo build -p teseract --release --locked` first.

`verify.sh`, `build-core.sh`, `package-mod.sh` and `remote.sh` spread the work over several computers. You do not need them.

## Rules that are not up for discussion

- **Nothing of others without the right to it.** No code, assets or texts of Flashback or Replay Mod, not even looked at. No GPL, LGPL, AGPL or MPL code. No files of Minecraft, Sodium, Iris or shader packs.
- **A person can always take a scene back.** No locks and no approvals in the way.
- **Nothing is deleted for good** except when a person empties the trash.
- **What an AI asks for never disturbs the person's game.** It may only start and stop recording there.
- Every change works with Vulkan and with OpenGL, and every text exists in Korean and English.
- No recordings, logs or pictures with names, chat or places of real people.

What you contribute comes under the same licence as the rest, [Apache 2.0](LICENSE).

## Where things are written

Most documents for developers are in Korean. The one about the messages between core and game is in English, and so are the comments in the code. Ask in an issue if you need something from one of them.

| Document | What is in it |
|---|---|
| [AGENTS.md](AGENTS.md) (the same as CLAUDE.md) | the map of the repository, and what to read before which work |
| [docs/architecture.md](docs/architecture.md) | the parts, and the way of a request through them |
| [docs/standards.md](docs/standards.md) | all rules, and what to check before a merge |
| [docs/engineering-notes.md](docs/engineering-notes.md) | what we stumbled over: what you see, why, and the answer |
| [docs/business-rules.md](docs/business-rules.md) | how recordings, scenes, turns, videos and deleting have to behave |
| [docs/operations.md](docs/operations.md) | building, testing, packing, settings |
| [docs/contracts.md](docs/contracts.md) | the promises of the tools, HTTP, MCP and the command |
| [docs/protocol.md](docs/protocol.md) | the messages between core and game (English) |
| [docs/file-format.md](docs/file-format.md) | the files of the Teseract folder and of a recording |
| [docs/camera-math.md](docs/camera-math.md) | the formulas for camera and time, with worked examples |
| [docs/security.md](docs/security.md) | who may do what, the key, and private things in recordings |
| [docs/ux/for-the-editor.md](docs/ux/for-the-editor.md) | how the editor is built, and how to add a window |
| [docs/ux/camera-moves.md](docs/ux/camera-moves.md) | how real cameras move, with sources |
| [docs/tracking/status.md](docs/tracking/status.md) | what works, what was tried, what is left |
| [docs/tracking/findings.md](docs/tracking/findings.md) | known problems that are not solved |
| [docs/tracking/decisions](docs/tracking/decisions/index.md) | what was decided, why, and what was rejected |
| [docs/verification](docs/verification/first-release.md) | how speed, weight and the way from start to end are checked |
