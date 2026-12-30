#!/bin/bash
# Throw-away: the packet numbers of a version, out of the report that Mojang's own server file writes. ids.sh <version> ...
cd "$(dirname "$0")" || exit 1
for v in "$@"; do
  [ -f run/ids/$v.json ] && continue
  python3 -c "import lab; f=lab.about('$v')['downloads']['server']; lab.fetch(f['url'], lab.RUN/'versions/$v-server.jar', f['sha1'])" || exit 1
  mkdir -p run/ids/$v
  (cd run/ids/$v && nice "$JAVA_HOME/bin/java" -DbundlerMainClass=net.minecraft.data.Main -jar ../../versions/$v-server.jar --reports > said.txt 2>&1)
  cp run/ids/$v/generated/reports/packets.json run/ids/$v.json && rm -rf run/ids/$v && echo "$v done"
done
