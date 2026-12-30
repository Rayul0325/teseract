#!/bin/bash
# Throw-away, on the test Mac's desktop: records as an ordinary user. session.sh <version> flashback|replaymod single|server
cd "$(dirname "$0")" || exit 1
v=$1 who=$2 where=$3; n=$v-$who-$where
case $v-$who in
  26.4.1-flashback) m=flashback=x7BfcoDE;; 26.3-flashback) m=flashback=U1mfuj15;; 1.21.1-flashback) m=flashback=nPzvTtsX;;
  26.3-replaymod) m=replaymod=7c5mnPyr;; 1.21.1-replaymod) m=replaymod=DKvQ3lQq;; 1.20.1-replaymod) m=replaymod=ReB0T2tK;; *) m=$who;;
esac
[ -d "run/servers/$v-stage/world" ] || python3 lab.py world "$v" stage --build build.txt | tail -1
if [ "$where" = server ]; then
  python3 lab.py serve "$v" stage --port 25590 & s=$!
  for i in $(seq 120); do (exec 3<>/dev/tcp/127.0.0.1/25590) 2>/dev/null && break; sleep 1; done; sleep 2
  at=(--join 25590)
else at=(--world stage); fi
if [ "$who" = flashback ]; then
  orders=(until:world key:key.keyboard.escape "click:Start Recording" wait:2 names picture:$n-start.png walk:12 wait:3 picture:$n-play.png key:key.keyboard.escape "click:Finish Recording" wait:2 names picture:$n-save.png "click:Save Replay" wait:8 names)
else
  orders=(until:world wait:2 names walk:12 wait:3 picture:$n-play.png key:key.keyboard.escape wait:1 names picture:$n-pause.png)
  # By the menu: whoever joins right at the start is asked by Replay Mod about its own running recording.
  [ "$where" = server ] && at=() && orders=("until:Multiplayer" wait:3 "click:Multiplayer" wait:2 names "click:Direct Connection" wait:1 "type:127.0.0.1:25590" wait:1 "click:Join Server" "${orders[@]}")
  # 1.16.5 cannot be told to open a world: its list, the first one.
  [ "$v-$where" = 1.16.5-single ] && orders=("until:Singleplayer" wait:3 "click:Singleplayer" wait:3 "at:1280,140" wait:1 names picture:$n-list.png "click:Play Selected World" "${orders[@]}")
  [ "$where" = server ] && orders+=("click:Disconnect") || orders+=("click:Save and Quit to Title")
  orders+=(wait:8 names picture:$n-after.png)
fi
python3 lab.py play "$v" "$n" ${at[@]+"${at[@]}"} --mods fabric-api $m -- "${orders[@]}"
[ -n "$s" ] && kill $s && wait $s
find "run/games/$n" \( -name "*.zip" -o -name "*.mcpr" \) -not -path "*/mods/*" -exec ls -la {} \;
