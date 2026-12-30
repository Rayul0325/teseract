# Security

Teseract is a beta. Only the newest version gets fixes.

## Please do not open recordings from people you do not know

This goes for recordings of Teseract and for Flashback files that you bring in. A recording is played back by the game itself, and a file that somebody spoiled on purpose can still make the game very slow, or hang until you close it. Numbers and texts that we found to do that are cut, and a line in the corner tells you so, but there are more ways than we have looked at. We have closed the ways we know for a recording to reach further than that: it cannot connect you to a server or choose where something is written, and all that is fetched because of it are the skins of players, from Minecraft's own servers. But nobody outside this project has tried to break it yet.

## Before you give a recording away

A recording holds the chat, the names and account ids of the players, the address of the server or the name of the world, and all coordinates. [The guide](README.md#before-you-give-a-recording-to-somebody) says more.

## What you should know

- **Whoever may use the tools may start programs.** An AI or a script that is connected can set the path of ffmpeg, and Teseract then starts that file. Connect only what you would let run on your computer anyway.
- **On a computer that several people use, connect programs with `teseract mcp` or the `teseract` command, not over HTTP.** While Teseract is not running, another user of the same computer could listen in its place and receive the key.
- Teseract listens only on your own computer (127.0.0.1), and web pages are refused.
- Other programs that run under your own user can read your recordings and the key. Teseract cannot prevent that.
- Only a person empties the trash: in the editor, or with a command that asks in a terminal. The key alone is not enough for it. But a program that may run commands as you, such as an AI with a shell, can answer that question in your place.
- The programs in the mod file are not signed by a company that Apple or Microsoft knows. Take the file only from [the releases of this repository](https://github.com/Rayul0325/teseract/releases).

How all of this is built is in [docs/security.md](docs/security.md) (Korean).

## Telling us about a hole

Please do not open an issue for it, because everybody can read those. Send [a private report](https://github.com/Rayul0325/teseract/security/advisories/new) instead: the button **Report a vulnerability** in the **Security** tab of this repository leads there too. Only we can read it, and you need an account at GitHub. Say which version you have, what happens, and how to make it happen again. Do not send a recording that shows other people. This is a small project, so an answer can take a few days.

Questions and other faults belong in [the issues](https://github.com/Rayul0325/teseract/issues). There is no mail address and no chat.
