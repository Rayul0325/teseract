#!/usr/bin/env bash
# Makes the mod file that people get: builds the four core programs (build-core.sh), packs them into the mod on the Mac, checks
# the finished file and the licences of what is in it, and starts the core that is in it there. Nothing is published.
#   package-mod.sh     the result is build/teseract-fabric-26.4-<version>.jar, and shipped-jar.txt says what is in it
#   package-mod.sh --only-mac   with the cores for the Mac alone, as …-only-mac.jar: for trying, never to be given out
set -euo pipefail
cd "$(git -C "$(dirname "$0")" rev-parse --show-toplevel)"
only=; dist=core-dist; extra=; to=build
case ${1:-} in "") ;; --only-mac) only=-only-mac; dist=core-dist-mac; extra=-PonlyMac; to=build/only-mac; mkdir -p $to;; *) echo "unknown option $1" >&2; exit 2;; esac
scripts/build-core.sh ${only:+--only-mac}
r=scripts/remote.sh
$r sync mac package
$r put mac package build/$dist build/$dist
# Only from a clean start is it sure that the file has nothing old in it.
$r run mac package "cd mod/fabric-26.4 && ./gradlew clean jar checkShippedJar runShippedCore -PcoreDist=../../build/$dist $extra --console=plain"
version=$(sed -n 's/^version=//p' mod/fabric-26.4/gradle.properties)
name=$(sed -n "s/^rootProject.name = '\(.*\)'/\1/p" mod/fabric-26.4/settings.gradle)
$r get mac package "mod/fabric-26.4/build/libs/$name-$version.jar" $to/
$r get mac package mod/fabric-26.4/build/shipped-jar.txt $to/
want=$(sed -n 's/^.*\.jar: .*SHA-256 \([0-9a-f]*\).*/\1/p' $to/shipped-jar.txt)
[ "$(shasum -a 256 "$to/$name-$version.jar" | cut -d' ' -f1)" = "$want" ] || { echo "package-mod: the file arrived damaged" >&2; exit 1; }
cat $to/shipped-jar.txt
sed -n 's/.*"target": "\([^"]*\)".*"built_on": "\([^"]*\)", "starts": "\(not tried[^"]*\)".*/Never started: \1 (built on \2; \3)/p' build/$dist/manifest.json
if grep -q "with changes$" $to/shipped-jar.txt; then echo "Only for trying: core/ has changes that are in no commit."; fi
[ -z "$only" ] || { mv "$to/$name-$version.jar" "$to/$name-$version$only.jar"; echo "Only for trying on a Mac: there is no core for Windows or Linux in it."; }
echo "$to/$name-$version$only.jar"
