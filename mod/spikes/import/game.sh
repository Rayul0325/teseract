#!/bin/bash
# Throw-away: ImportTest in a hidden game on the Windows test computer, one game at a time for everybody. game.sh <seconds to wait for the turn at most>
cd "$(dirname "$0")" || exit 1
lock=$HOME/teseract-agent/tmp/game.lock
end=$(($(date +%s) + ${1:-60}))
until mkdir "$lock" 2>/dev/null; do [ "$(date +%s)" -lt "$end" ] || { echo "it is the turn of: $(cat "$lock/who")"; exit 75; }; sleep 5; done
trap 'rm -rf "$lock"' EXIT
echo "import-trial $(date)" > "$lock/who"
bash windows.sh runClientGameTest -Pwindowless -Pgraphics=vulkan -Ponly=ImportTest
