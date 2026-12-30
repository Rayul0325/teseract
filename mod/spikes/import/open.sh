#!/bin/bash
# Throw-away: opens .bin files in the hidden game on the Windows computer and brings back what it saw. open.sh <folder for the results> <file.bin>...
cd "$(dirname "$0")/../../.." || exit 1
out=$1; shift
d=$(mktemp -d); cp "$@" "$d"; ./scripts/remote.sh sync windows import-trial
./scripts/remote.sh put windows import-trial "$d" mod/fabric-26.4/build/run/import
./scripts/remote.sh run windows import-trial 'bash mod/spikes/import/game.sh 500 | grep -E "RESULT|FAILED|BUILD|wrong|turn of" | grep -v "blocks, light" | cut -c1-600; grep -A3 "error:" mod/fabric-26.4/g.txt | cut -c1-220 | head -20; grep -A12 "bin: FAILED" mod/fabric-26.4/g.txt | cut -c1-220; grep "Left out" mod/fabric-26.4/g.txt | cut -c1-250 | head; true'
for f in "$@"; do ./scripts/remote.sh get windows import-trial "mod/fabric-26.4/build/run/import/$(basename "$f" .bin)" "$out"; done
rm -r "$d"
