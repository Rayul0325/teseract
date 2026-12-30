#!/bin/bash
# Starts the experiment game directly with Java. Run on a Mac from the repository folder, after: ../fabric-26.4/gradlew -p mod/spikes/game writeLaunch
#   run.sh <run name> <vulkan|opengl> <heap, e.g. 2G> [shader] [-Dspike.x=y ...]
# Results go to mod/spikes/build/out/<run name>. The game folder is separate for each run name.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
name=$1; gfx=$2; heap=$3; shift 3
mods=(); if [ "${1:-}" = shader ] || [ "${1:-}" = shadermods ]; then kind=$1; shift; mods=("-Dfabric.addMods=$(cat "$here/game/build/launch/shadermods")"); else kind=; fi
out=$here/build/out/$name; dir=$here/build/run/$name
mkdir -p "$out" "$dir/config" "$dir/shaderpacks"
# Speakers stay silent in every run. No accounts: the token is a made-up word.
printf 'soundCategory_master:0.0\npauseOnLostFocus:false\nonboardAccessibility:false\nenableVsync:false\nmaxFps:260\nrenderDistance:8\nsimulationDistance:6\nskipMultiplayerWarning:true\n' > "$dir/options.txt"
if [ "$kind" = shader ]; then
	cp "$here"/build/packs/*.zip "$dir/shaderpacks/"
	printf 'enableShaders=true\nshaderPack=%s\n' "$(basename "$here"/build/packs/*.zip)" > "$dir/config/iris.properties"
else printf 'enableShaders=false\n' > "$dir/config/iris.properties"; fi
index=$(ls "$GRADLE_USER_HOME/caches/fabric-loom/assets/indexes" | sed 's/.json$//' | grep '^26.4.1' | head -1)
first=(); [ "$(uname)" = Darwin ] && first=(-XstartOnFirstThread)
exec "$JAVA_HOME/bin/java" "${first[@]}" "-Xmx$heap" -Dfabric.development=true -Dfabric.defaultModDistributionNamespace=official -Dlog4j2.formatMsgNoLookups=true \
	--enable-native-access=ALL-UNNAMED ${mods[@]+"${mods[@]}"} "-Dspike.out=$out" "$@" -cp "$(cat "$here/game/build/launch/classpath")" \
	net.fabricmc.loader.impl.launch.knot.KnotClient --gameDir "$dir" --assetsDir "$GRADLE_USER_HOME/caches/fabric-loom/assets" --assetIndex "$index" \
	--version 26.4.1 --accessToken none --username SpikeTest --offlineDeveloperMode --graphicsBackend "$(echo "$gfx" | tr a-z A-Z)"
