#!/usr/bin/env bash
# Builds the native files of imgui-java 1.92.7.1 (Dear ImGui for the editor) from its own source and without changes for Java.
# The files on Maven will not do: the one for Windows has the libraries of GCC inside, which are under the GPL with an exception,
# and the one for Linux wants glibc 2.38, which many systems do not have yet.
#   build-imgui.sh           builds all into mod/fabric-26.4/imgui and writes the manifest
#   build-imgui.sh --check   only says whether the files there are those of the manifest
# The computer mac makes the C++ sources and builds for the Mac, windows for Windows (Microsoft's compiler, C runtime inside),
# linux for Linux (Zig, for glibc 2.17); see computers.example.conf. The same sources and tools give the same bytes. What is downloaded is pinned in remote/build-imgui.sh.
#
# The files are in the repository, 8 MB when packed: they change only with a new version of imgui-java, and so everybody
# who builds or tests the mod has exactly those that people get, without three other computers.
set -euo pipefail
cd "$(git -C "$(dirname "$0")" rev-parse --show-toplevel)"
to=mod/fabric-26.4/imgui; files=$to/files/io/imgui/java/native-bin; r=scripts/remote.sh
sha() { shasum -a 256 "$1" | cut -d' ' -f1; }
note() { sed -n "s/^$2=//p" "$1"; }
if [ "${1:-}" = --check ]; then
  count=0
  while read -r file sum; do
    [ "$(sha "$to/$file")" = "$sum" ] || { echo "build-imgui: $file is not the one in the manifest" >&2; exit 1; }
    count=$((count + 1))
  done < <(sed -n 's/.*"file": "\([^"]*\)".*"sha256": "\([^"]*\)".*/\1 \2/p' $to/manifest.json)
  [ $count = 3 ] && [ "$(find $to/files -type f | wc -l | tr -d ' ')" = 3 ] || { echo "build-imgui: there should be three files" >&2; exit 1; }
  echo "the three files are those of the manifest"; exit 0
fi
[ $# = 0 ] || { echo "unknown option $1" >&2; exit 2; }
work=$(mktemp -d); trap 'rm -rf "$work"' EXIT
mkdir -p "$work/sources" "$work/macos" "$work/windows" "$work/linux"
echo "making the sources on mac"
$r sync mac imgui
$r run mac imgui 'sh scripts/remote/build-imgui.sh sources && tar czf out/sources.tgz -C out src src.sha256 sources.txt' > "$work/log" 2>&1 || { tail -n 30 "$work/log"; exit 1; }
$r get mac imgui out/sources.tgz "$work/"
tar xzf "$work/sources.tgz" -C "$work/sources"
build() { # <host> <system>
  if [ "$1" != mac ]; then $r sync "$1" imgui; $r put "$1" imgui "$work/sources" out; fi
  $r run "$1" imgui "export CARGO_BUILD_JOBS=${3:-6}; sh scripts/remote/build-imgui.sh $2"
  $r get "$1" imgui "out/$2" "$work/"
}
echo "building on mac, windows and linux"
pids=(); systems=(macos windows linux)
(set -e; rmdir "$work/macos"; build mac macos 4) > "$work/macos.log" 2>&1 & pids+=($!)
(set -e; build windows windows 6) > "$work/windows.log" 2>&1 & pids+=($!)
(set -e; build linux linux 8) > "$work/linux.log" 2>&1 & pids+=($!)
failed=0
for i in 0 1 2; do wait "${pids[$i]}" || { echo "${systems[$i]} FAILED"; tail -n 30 "$work/${systems[$i]}.log"; failed=1; }; done
[ $failed = 0 ] || exit 1
sources=$(note "$work/sources/sources.txt" sources)
for system in "${systems[@]}"; do
  b=$work/$system/build.txt
  [ "$(note "$b" sources)" = "$sources" ] && [ "$(sha "$work/$system/$(note "$b" file)")" = "$(note "$b" sha256)" ] || { echo "build-imgui: the file for $system is not made from these sources, or arrived damaged" >&2; exit 1; }
done
rm -rf $to; mkdir -p $files
{
  printf '{\n  "imgui_java": "1.92.7.1",\n  "commits": {\n'
  grep -v '^sources=' "$work/sources/sources.txt" | sed 's/^\([^=]*\)=\(.*\)$/    "\1": "\2",/' | sed '$ s/,$//'
  printf '  },\n  "freetype": "2.13.3",\n  "sources_sha256": "%s",\n  "files": [\n' "$sources"
  for system in "${systems[@]}"; do
    b=$work/$system/build.txt; f=$(note "$b" file); install -m 644 "$work/$system/$f" "$files/$f"
    printf '    { "file": "%s", "size": %s, "sha256": "%s", "functions": %s, "needs": "%s", "made_with": "%s" }%s\n' "${files#"$to"/}/$f" "$(note "$b" size)" "$(note "$b" sha256)" "$(note "$b" functions)" "$(note "$b" needs)" "$(note "$b" tool)" "$([ $system = linux ] || echo ,)"
  done
  printf '  ]\n}\n'
} > $to/manifest.json
python3 -m json.tool $to/manifest.json > /dev/null
cat $to/manifest.json
