#!/bin/bash
# Throw-away: a file -> feed.py -> ViaProxy -> listen.py.  through.sh <file> <version of the file> <version of the client> [more for feed.py]
cd "$(dirname "$0")" || exit 1
file=$1 from=$2 to=$3; shift 3
python3 feed.py "$file" 25600 --moves run/moves.jsonl "$@" > run/feed.txt 2>&1 & feed=$!
(cd run/viaproxy && exec "$JAVA_HOME/bin/java" -Xmx1G -Djava.awt.headless=true -jar v.jar cli --bind-address 127.0.0.1:25601 --backend-address 127.0.0.1:25600 --backend-version "$from" --auth-method NONE --log-ips false --chat-signing false > ../viaproxy.txt 2>&1) & via=$!
until ss -ltn | grep -q :25601; do sleep 0.3; kill -0 $via || break; done
ss -tnlp | grep "pid=$via" ; ss -tnp | grep "pid=$via"
timeout 80 python3 listen.py "$to" 25601 | cut -c1-1500
echo "-- feed"; tail -5 run/feed.txt
grep "VmHWM" /proc/$via/status
echo "-- sockets of the translator to other computers:"; ss -tnp | grep "pid=$via" | grep -v "127.0.0.1"
kill $via $feed 2>/dev/null; wait 2>/dev/null
echo "-- translator"; grep -av "INFO" run/viaproxy.txt | cut -c1-300 | sort | uniq -c | sort -rn | head -20; tail -3 run/viaproxy.txt | cut -c1-300
