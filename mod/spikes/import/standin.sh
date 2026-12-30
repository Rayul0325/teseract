#!/bin/bash
# Throw-away: what a server of this version tells a client for so many seconds, and the same as a list for 26.4.1. standin.sh <version> <seconds> [name]
cd "$(dirname "$0")" || exit 1
v=$1 name=${3:-$1}
[ -d run/servers/$v-stage/world ] || python3 lab.py world $v stage --build build.txt | cut -c1-160 | sort | uniq -c
python3 lab.py serve $v stage --port 25590 & s=$!
for i in $(seq 120); do (exec 3<>/dev/tcp/127.0.0.1/25590) 2>/dev/null && break; sleep 1; done; sleep 3
python3 capture.py $v 25590 $2 run/standin-$name.mcpr | cut -c1-300
kill $s; wait
python3 look.py run/standin-$name.mcpr | grep -E "in full|last" | head -40
python3 translate.py run/standin-$name.mcpr run/t-$name.bin --fill
