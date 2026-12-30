#!/usr/bin/env bash
# Builds the core program for the four systems, each on a fitting computer, side by side, and collects them.
#   build-core.sh             into build/core-dist, if what is there does not fit the sources of core/ any more
#   build-core.sh --check     only say whether it fits
#   build-core.sh --force     collect again even if it fits
#   build-core.sh --tree      only print the hash of the sources, which remote/build-core.sh wants to be told
#   build-core.sh --only-mac  the two for the Mac, into build/core-dist-mac: to try something there while the others are away
#     macos-arm64, macos-x86_64   on mac
#     windows-x86_64              on windows
#     linux-x86_64                on linux, with musl, so that it runs on every distribution. If that computer does not answer:
#                                 on mac, with Zig. Then nobody has started it, and manifest.json says so
# Which computers these are: scripts/computers.example.conf.
# build/core-dist gets <target>/teseract[.exe], <target>/build.txt, and manifest.json with the version, the commit, and the
# size, SHA-256 and place of building of each program. scripts/package-mod.sh puts them into the mod file.
# It fails, and leaves the old folder alone, if one program is missing or was made from other sources than those here.
# Fast if nothing changed: every computer keeps what it built. Only the build computers get anything.
set -uo pipefail
here=$(cd "$(dirname "$0")" && pwd)
top=$(git -C "$here" rev-parse --show-toplevel)
cd "$top" || exit 2
out=$top/build/core-dist
rust=1.100.1
biggest=10000000   # the goal: at most 10 MB for each program
targets=(macos-arm64 macos-x86_64 windows-x86_64 linux-x86_64)
force=0; check=0; ask=0; places=(mac windows linux)
for a in "$@"; do case $a in --force) force=1;; --check) check=1;; --tree) ask=1;; --only-mac) targets=(macos-arm64 macos-x86_64); places=(mac); out=$top/build/core-dist-mac;; *) echo "unknown option $a" >&2; exit 2;; esac; done
say() { echo "[$(date +%H:%M:%S)] $*"; }
die() { echo "build-core: $*" >&2; exit 1; }
sha() { shasum -a 256 "$1" | cut -d' ' -f1; }
size() { wc -c < "$1" | tr -d ' '; }
program() { case $2 in windows-*) echo "$1/$2/teseract.exe";; *) echo "$1/$2/teseract";; esac; }
note() { sed -n "s/^$2=//p" "$1" 2>/dev/null | head -1; }   # a value from a build.txt

version=$(sed -n 's/^version = "\(.*\)"/\1/p' core/Cargo.toml | head -1)
[ -n "$version" ] || die "core/Cargo.toml names no version"
commit=$(git rev-parse HEAD)
[ -z "$(git status --porcelain -- core)" ] || commit="$commit with changes"

# What the sources are: the hash of the lines "hash  path" of all files of core/, in byte order. Every build computer makes
# the same text from its own copy and refuses to build if it differs. The commit alone would not notice a stale copy.
tree=$(git -c core.quotePath=false ls-files -co --exclude-standard core | LC_ALL=C sort | while IFS= read -r file; do
  if [ -f "$file" ]; then printf '%s  %s\n' "$(sha "$file")" "$file"; fi
done | shasum -a 256 | cut -d' ' -f1)

[ $ask = 0 ] || { echo "$tree"; exit 0; }

# Prints what is wrong with the programs in a folder, nothing if all is well.
problems() {
  local t f b kind want compilers=
  for t in "${targets[@]}"; do
    f=$(program "$1" "$t"); b=$1/$t/build.txt
    if [ ! -f "$f" ] || [ ! -f "$b" ]; then echo "$t: the program is missing"; continue; fi
    [ "$(note "$b" target)" = "$t" ] || echo "$t: this is the program for $(note "$b" target)"
    [ "$(note "$b" tree)" = "$tree" ] || echo "$t: made from other sources than those of core/ here"
    [ "$(note "$b" sha256)" = "$(sha "$f")" ] || echo "$t: the file is not the one that was built"
    [ "$(size "$f")" -le $biggest ] || echo "$t: $(size "$f") bytes are more than 10 MB"
    case $(note "$b" starts) in "teseract $version"*) ;; "not tried"*) case $t-$(note "$b" built_on) in macos-x86_64-* | linux-x86_64-"a Mac"*) ;; *) echo "$t: was never started";; esac;; *) echo "$t: says it is '$(note "$b" starts)', not $version";; esac
    kind=$(file -b "$f")
    case $t in
      macos-arm64) want='Mach-O*arm64*';; macos-x86_64) want='Mach-O*x86_64*';;
      windows-x86_64) want='PE32+*x86-64*';; linux-x86_64) want='ELF 64-bit*x86-64*';;
    esac
    [ "$t" != linux-x86_64 ] || python3 "$here/elf.py" "$f" | sed "s/^/$t: /"
    # shellcheck disable=SC2053
    [[ $kind == $want ]] || echo "$t: not a program for this system: $kind"
    compilers+="$(note "$b" rustc)"$'\n'
  done
  [ "$(printf '%s' "$compilers" | sort -u | grep -c .)" -le 1 ] || echo "made with different compilers: $(printf '%s' "$compilers" | sort -u | tr '\n' ';')"
}
write_manifest() {
  local t f on i=0
  {
    printf '{\n  "version": "%s",\n  "commit": "%s",\n  "tree": "%s",\n  "rustc": "%s",\n  "programs": [\n' "$version" "$commit" "$tree" "$(note "$1/macos-arm64/build.txt" rustc)"
    for t in "${targets[@]}"; do
      f=$(program "$1" "$t"); i=$((i + 1))
      on=$(note "$1/$t/build.txt" built_on); case $t in macos-*) : "${on:=mac}";; windows-*) : "${on:=windows}";; linux-*) : "${on:=linux}";; esac
      printf '    { "target": "%s", "file": "%s", "size": %s, "sha256": "%s", "built_on": "%s", "starts": "%s" }%s\n' "$t" "${f#"$1"/}" "$(size "$f")" "$(sha "$f")" "$on" "$(note "$1/$t/build.txt" starts)" "$([ $i = ${#targets[@]} ] || echo ,)"
    done
    printf '  ]\n}\n'
  } > "$1/manifest.json"
}

wrong=$(problems "$out")
if [ $check = 1 ]; then
  [ -z "$wrong" ] || { echo "$wrong" >&2; die "$out does not fit the sources"; }
  say "$out fits the sources of core/"; exit 0
fi
if [ $force = 0 ] && [ -z "$wrong" ]; then
  # The same sources may meanwhile be in another commit.
  write_manifest "$out"
  say "nothing to do: $out fits the sources of core/"; exit 0
fi

mkdir -p "$top/build"
work=$(mktemp -d "$top/build/core-dist.XXXXXX"); stage=$work/stage; logs=$work/logs
mkdir "$stage" "$logs"
trap 'rm -rf "$work"' EXIT
r=$here/remote.sh
on_mac() {
  $r sync mac core-dist || return 1
  # Four jobs: others work on this computer, too.
  $r run mac core-dist "export TESERACT_RUST_VERSION=$rust CARGO_BUILD_JOBS=4; sh scripts/remote/build-core.sh macos-arm64 $tree && sh scripts/remote/build-core.sh macos-x86_64 $tree" || return 1
  $r get mac core-dist core/target/dist/macos-arm64 "$stage/" && $r get mac core-dist core/target/dist/macos-x86_64 "$stage/"
}
on() { # <host> <target>
  $r sync "$1" core-dist && $r run "$1" core-dist "export TESERACT_RUST_VERSION=$rust; sh scripts/remote/build-core.sh $2 $tree" || return 1
  $r get "$1" core-dist "core/target/dist/$2" "$stage/"
}
on_windows() { on windows windows-x86_64; }
on_linux() {
  # 255 is ssh itself: the computer does not answer. Everything else is a failure like any other.
  $r run linux '' true; [ $? != 255 ] || { touch "$work/no-linux"; return 1; }
  on linux linux-x86_64
}
on_mac_for_linux() { # In a folder of its own
  $r sync mac core-dist-linux \
    && $r run mac core-dist-linux "export TESERACT_RUST_VERSION=$rust CARGO_BUILD_JOBS=4; sh scripts/remote/build-core-linux-on-mac.sh $tree" \
    && $r get mac core-dist-linux core/target/dist/linux-x86_64 "$stage/"
}
say "building core $version from ${commit:0:12} on ${places[*]}"
pids=()
for p in "${places[@]}"; do ( "on_$p" >"$logs/$p" 2>&1 ) & pids+=($!); done
failed=
for i in "${!places[@]}"; do
  if wait "${pids[$i]}"; then say "${places[$i]}: done"; elif [ "${places[$i]}" = linux ] && [ -f "$work/no-linux" ]; then say "linux: does not answer, so the Mac builds for it afterwards"; else say "${places[$i]}: FAILED"; failed+=" ${places[$i]}"; tail -n 30 "$logs/${places[$i]}"; fi
done
[ -z "$failed" ] || die "it failed on$failed. $out is as it was"
if [ -f "$work/no-linux" ]; then
  if on_mac_for_linux >"$logs/mac-for-linux" 2>&1; then say "mac, for linux: done. NOBODY HAS STARTED THIS PROGRAM. Once the computer is back: build-core.sh --force"
  else tail -n 30 "$logs/mac-for-linux"; die "the Mac could not build for Linux either. $out is as it was"; fi
fi
wrong=$(problems "$stage")
[ -z "$wrong" ] || { echo "$wrong" >&2; die "what arrived is not good. $out is as it was"; }
write_manifest "$stage"
rm -rf "$out"; mv "$stage" "$out"
say "done: $out"
for t in "${targets[@]}"; do printf '  %-15s %8s bytes  %s\n' "$t" "$(size "$(program "$out" "$t")")" "$(sha "$(program "$out" "$t")")"; done
