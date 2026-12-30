#!/bin/bash
# Throw-away: hand-old/build.sh <version> ...   puts run/hand-old/hand-<version>.jar
cd "$(dirname "$0")" || exit 1
mkdir -p ../run/hand-old
export GRADLE_USER_HOME=${GRADLE_USER_HOME:-$PWD/../run/gradle}
for v in "$@"; do
  nice -n 10 sh ../../../fabric-26.4/gradlew -p . remapJar "-Pmc=$v" --console=plain --max-workers=4 > ../run/hand-old/$v.txt 2>&1 && cp build/libs/hand-$v.jar ../run/hand-old/ && echo "$v built" || { grep -E "error|wrong|ERROR" -A4 ../run/hand-old/$v.txt | head -40; }
done
