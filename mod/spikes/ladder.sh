#!/bin/bash
# Question 4: how little memory the second game can live with. Plays the recording and exports frames at each limit.
here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd); O=$here/build/out; text=$O/first/launch.txt
one() { # name heap gfx mods... 
	n=$1; h=$2; g=$3; shift 3; mkdir -p "$O/$n"; cp "$O/rec-vulkan/recording.bin" "$O/$n/"
	/usr/bin/time -l perl -e 'alarm 70; exec @ARGV' "$here/second.sh" "$text" "$n" "$h" "$g" -Dspike.mode=export -Dspike.width=1920 -Dspike.height=1080 -Dspike.loopback=true -Xlog:gc:file="$O/$n/gc.log" "$@" > "$O/$n/log.txt" 2>&1
	c=$?; echo "LADDER $n heap=$h $g exit=$c $(grep -o 'SPIKE export.*fps' "$O/$n/log.txt") rss=$(awk '/maximum resident/{print int($1/1048576)}' "$O/$n/log.txt")MB peak=$(awk '/peak memory/{print int($1/1048576)}' "$O/$n/log.txt")MB heapAfterGC=$(grep -oE '\->[0-9]+M' "$O/$n/gc.log" | tr -dc '0-9\n' | sort -n | tail -1)M gcs=$(grep -c Pause "$O/$n/gc.log") $(grep -oE 'OutOfMemory[A-Za-z]*' "$O/$n/log.txt" | head -1)"
}
"$@"
