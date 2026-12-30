#!/bin/bash
# Throw-away, on the test Mac's desktop: where does a game hang that never answers? hang.sh <version> <mods...>
cd "$(dirname "$0")" || exit 1
v=$1; shift
python3 lab.py play "$v" "$v-hang" --mods "$@" -- wait:25 names & p=$!
sleep 22
j=$(pgrep -f "$v-hang" | while read -r one; do ps -o comm= -p "$one" | grep -q java && echo "$one"; done | tail -1)
"run/jdk17/Contents/Home/bin/jstack" "$j" > "run/$v-hang.txt" 2>&1
kill "$j"; kill $p 2>/dev/null
grep -A25 '"main"\|"Render thread"' "run/$v-hang.txt" | cut -c1-160 | head -60
