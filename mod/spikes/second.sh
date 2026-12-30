#!/bin/bash
# Question 4: starts another game from the launch text a running game wrote (launch.txt), with its own folder and memory limit.
#   second.sh <launch.txt> <run name> <heap> <vulkan|opengl> [-Dspike.x=y ...]
# The launch text has no login arguments; the game insists on --accessToken, so a made-up word is given.
set -eu
here=$(cd "$(dirname "$0")" && pwd); text=$1; name=$2; heap=$3; gfx=$4; shift 4
out=$here/build/out/$name; dir=$here/build/run/$name; mkdir -p "$out" "$dir/config"
[ -e "$dir/options.txt" ] || printf 'soundCategory_master:0.0\npauseOnLostFocus:false\nonboardAccessibility:false\nenableVsync:false\nmaxFps:260\nrenderDistance:8\n' > "$dir/options.txt"
args=(); skip=0
while IFS= read -r a; do
	if [ $skip = 1 ]; then skip=0; continue; fi
	case $a in
		-Xmx*|-Dspike.*) ;;
		--gameDir|--graphicsBackend) skip=1 ;;
		net.fabricmc.loader.impl.launch.knot.KnotClient) args+=("-Xmx$heap" "-Dspike.out=$out" "$@" "$a") ;;
		*) args+=("$a") ;;
	esac
done < "$text"
exec "${args[@]}" --gameDir "$dir" --graphicsBackend "$(echo "$gfx" | tr a-z A-Z)" --accessToken none
