#!/usr/bin/env bash
# Makes a mod file that works on this computer, with nothing but this computer: to use it yourself, or to try what you changed.
#   build-here.sh      the result is build/here/teseract-fabric-26.4-<version>-only-<system>.jar
# It holds the core for this system alone, so on another system it has no core to start. The file for everybody is made by
# package-mod.sh, on several computers. Needs Rust, a C compiler, Java 25 and Python 3 (as python3); see CONTRIBUTING.md.
# On Windows, run it in the shell of Git for Windows. No git repository is needed, and nothing is sent anywhere.
set -euo pipefail
top=$(cd "$(dirname "$0")/.." && pwd)
die() { echo "build-here: $*" >&2; exit 1; }
sha() { if command -v sha256sum >/dev/null 2>&1; then sha256sum "$1"; else shasum -a 256 "$1"; fi | cut -d' ' -f1; }

name=teseract
case $(uname -s)-$(uname -m) in
  Darwin-arm64) system=macos-arm64;;
  Darwin-x86_64) system=macos-x86_64;;
  Linux-x86_64) system=linux-x86_64;;
  MINGW*-x86_64 | MSYS*-x86_64) system=windows-x86_64; name=teseract.exe; top=$(cygpath -m "$top");;
  *) die "there is no core for $(uname -s) on $(uname -m)";;
esac
PATH=$PATH:$HOME/.cargo/bin
command -v cargo >/dev/null || die "cargo is not there. Install Rust: https://rustup.rs"
command -v python3 >/dev/null || die "python3 is not there. It checks that the licences of all parts are in the file"

echo "build-here: the core for $system"
(cd "$top/core" && cargo build --release --locked -p teseract)
built=${CARGO_TARGET_DIR:-$top/core/target}/release/$name
version=$(sed -n 's/^version = "\(.*\)"/\1/p' "$top/core/Cargo.toml" | head -1)
says=$("$built" --version) || die "the core does not start"
case $says in "teseract $version"*) ;; *) die "the core says it is $says, not $version";; esac
commit=$(git -C "$top" rev-parse HEAD 2>/dev/null || echo "sources without git")
[ -z "$(git -C "$top" status --porcelain -- core 2>/dev/null)" ] || commit="$commit with changes"

cores=$top/build/here/cores
rm -rf "$cores"; mkdir -p "$cores/$system"; cp "$built" "$cores/$system/$name"
printf '{ "version": "%s", "commit": "%s", "programs": [ { "target": "%s", "file": "%s", "size": %s, "sha256": "%s", "built_on": "this computer", "starts": "%s" } ] }\n' \
  "$version" "$commit" "$system" "$system/$name" "$(wc -c < "$built" | tr -d ' ')" "$(sha "$built")" "$says" > "$cores/manifest.json"

echo "build-here: the mod file, and what is really in it"
(cd "$top/mod/fabric-26.4" && ./gradlew jar checkShippedJar runShippedCore "-PcoreDist=$cores" "-PonlyCore=$system" --console=plain)
mod=$(sed -n "s/^rootProject.name = '\(.*\)'/\1/p" "$top/mod/fabric-26.4/settings.gradle")-$(sed -n 's/^version=//p' "$top/mod/fabric-26.4/gradle.properties" | tr -d '\r')
cp "$top/mod/fabric-26.4/build/libs/$mod.jar" "$top/build/here/$mod-only-$system.jar"
echo "build-here: done. Put this file and Fabric API into the folder mods of your game:"
echo "$top/build/here/$mod-only-$system.jar"
