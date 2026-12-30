#!/usr/bin/env bash
# Copies the game parts that the test Mac already downloaded to the Windows test computer, for a network that does not let through the
# sites that have them. The Windows computer never contacts those sites. The parts that are there go first, so nobody may be building
# there, and no Gradle daemon of ours may still be running: it holds the old list of parts.
set -euo pipefail
r="$(dirname "$0")/remote.sh"
$r sync windows main
# A Mac's cache lacks what only Windows needs. Without that no game starts there.
$r sync mac main
$r run mac main 'cd mod/fabric-26.4 && ./gradlew -I ../../scripts/windows-natives.gradle fetchWindowsNatives --console=plain -q'
$r run windows main 'cd mod/fabric-26.4 && rm -rf $HOME/teseract-agent/tools/gradle/caches/modules-2'
$r run mac main 'cd $HOME/teseract-agent/tools/gradle && COPYFILE_DISABLE=1 tar --no-xattrs --exclude "*.lock" --exclude "*natives-macos*" -cf - caches/modules-2 caches/fabric-loom' \
  | $r run windows main 'cd $HOME/teseract-agent/tools/gradle && tar -xf -'
