#!/bin/bash
# Throw-away, on the test Mac's desktop: Flashback of an older version records two dimensions, armour, a pause that ends 500 blocks away, and a server pack, on a server that listens only here and
# writes down where everybody is. old.sh <version>. One turn takes about five minutes; what has to be fetched and built comes before with old.sh <version> ready, which needs no screen.
cd "$(dirname "$0")" || exit 1
v=$1 n=$1-old
case $v in 26.3) m=flashback=U1mfuj15;; 1.21.1) m=flashback=nPzvTtsX;; *) m=flashback;; esac
if [ "$2" = ready ]; then
  case $v in 26*) ;; *) [ -e "run/hand-old/hand-$v.jar" ] || bash hand-old/build.sh "$v" || exit 1; ls "run/hand-old/hand-$v.jar" || exit 1;; esac
  [ -d "run/servers/$v-stage/world" ] || python3 lab.py world "$v" stage --build build.txt | tail -1
  python3 lab.py play "$v" "$n" --mods fabric-api $m -- wait:0 2>&1 | tail -3
  exit
fi
mkdir -p run/pack && python3 make_pack.py run/pack/p.zip
(cd run/pack && exec python3 -m http.server 25591 --bind 127.0.0.1) > /dev/null 2>&1 & web=$!
python3 lab.py serve "$v" stage --port 25590 --witness --acts acts-armour.txt --properties "resource-pack=http://127.0.0.1:25591/p.zip resource-pack-sha1=$(shasum run/pack/p.zip | cut -d" " -f1) require-resource-pack=true" & s=$!
trap 'kill $s $web 2>/dev/null; wait $s 2>/dev/null' EXIT
for i in $(seq 120); do (exec 3<>/dev/tcp/127.0.0.1/25590) 2>/dev/null && break; sleep 1; done; sleep 2
menu=key:key.keyboard.escape
python3 lab.py play "$v" "$n" --join 25590 --mods fabric-api $m -- until:Proceed wait:4 names "picture:$n-ask.png" click:Proceed until:world wait:3 $menu wait:1 names "click:Start Recording" wait:1 names \
  wait:10 "picture:$n-1.png" wait:7 "picture:$n-nether.png" wait:7 "picture:$n-2.png" $menu wait:1 names "click:Pause Recording" wait:18 $menu wait:1 names "click:Unpause Recording" wait:10 "picture:$n-3.png" \
  $menu wait:1 names "click:Finish Recording" wait:2 names "picture:$n-save.png" "click:Save Replay" wait:8 names
# Only a server that has ended has written everything.
kill $s; wait $s; grep -i "witness\|trial\|fail\|couldn.t\|unknown" "run/servers/$v-stage/said.txt" | cut -c1-200 | head
f=$(find "run/games/$n/flashback" -name "*.zip" -print0 | xargs -0 ls -t | head -1); ls -la "$f"
python3 witness.py beside "$f" "run/servers/$v-stage"
