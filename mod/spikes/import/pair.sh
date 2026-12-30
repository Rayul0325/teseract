#!/bin/bash
# Throw-away, on the test Mac's desktop: Flashback 26.4.1 and Teseract record the same minute on a server that listens only here. pair.sh nether|pause|pack|long|armour <teseract.jar>
cd "$(dirname "$0")" || exit 1
what=$1 jar=$2 n=26.4.1-pair-$1 more=() web=
[ -d run/servers/26.4.1-stage/world ] || python3 lab.py world 26.4.1 stage --build build.txt | tail -1
if [ "$what" = pack ]; then
  mkdir -p run/pack && python3 make_pack.py run/pack/p.zip
  (cd run/pack && exec python3 -m http.server 25591 --bind 127.0.0.1) > /dev/null 2>&1 & web=$!
  more=(--properties "resource-pack=http://127.0.0.1:25591/p.zip resource-pack-sha1=$(shasum run/pack/p.zip | cut -d" " -f1) require-resource-pack=true")
fi
python3 lab.py serve 26.4.1 stage --port 25590 --acts "acts-$what.txt" ${more[@]+"${more[@]}"} & s=$!
trap 'kill $s $web 2>/dev/null; wait $s 2>/dev/null' EXIT
for i in $(seq 120); do (exec 3<>/dev/tcp/127.0.0.1/25590) 2>/dev/null && break; sleep 1; done; sleep 2
menu=key:key.keyboard.escape
orders=()
[ "$what" = pack ] && orders+=(until:Proceed wait:4 names picture:$n-ask.png "click:Proceed" wait:2 names picture:$n-asked.png)
orders+=(until:world wait:3 ours:recording_start $menu wait:1 names "click:Start Recording" wait:1 names picture:$n-start.png)
case $what in
  nether) orders+=(wait:12 picture:$n-1.png wait:4 picture:$n-nether.png wait:5 picture:$n-back.png wait:6 picture:$n-2.png);;
  pause) orders+=(wait:9 picture:$n-1.png $menu wait:1 names picture:$n-menu.png "click:Pause Recording" wait:1 names wait:8 picture:$n-paused.png $menu wait:1 names picture:$n-menu2.png "click:Unpause Recording" wait:1 names wait:10 picture:$n-2.png);;
  armour) orders+=(wait:24 picture:$n-1.png $menu wait:1 "click:Pause Recording" wait:18 $menu wait:1 "click:Unpause Recording" wait:10 picture:$n-2.png);;
  long) orders+=(wait:345 picture:$n-1.png);;
  pack) orders+=(wait:10 picture:$n-1.png);;
esac
orders+=($menu wait:1 names "click:Finish Recording" wait:2 names picture:$n-save.png "click:Save Replay" wait:8 ours:recording_stop names)
python3 lab.py play 26.4.1 "$n" --join 25590 --mods fabric-api flashback=x7BfcoDE --jars "$jar" --java "Dteseract.data=$PWD/run/games/$n/teseract" -- "${orders[@]}"
find "run/games/$n/flashback" "run/games/$n/teseract/recordings" -name "*.zip" -o -name "*.tsr" | xargs ls -la
