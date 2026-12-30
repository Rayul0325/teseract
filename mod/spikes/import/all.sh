#!/bin/bash
# Throw-away: standin.sh for several versions. all.sh <seconds> <version> ...
cd "$(dirname "$0")" || exit 1
s=$1; shift
for v in "$@"; do
  echo "=== $v"
  bash alone.sh bash standin.sh "$v" "$s" 2>&1 | grep -v "in full" | tail -16 | cut -c1-600
  grep -i "incorrect\|unknown\|error" "run/servers/$v-stage/said.txt" | cut -c12-160 | sort | uniq -c | sort -rn | head -6
done
