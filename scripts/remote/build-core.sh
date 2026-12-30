#!/bin/sh
# Builds the program that is shipped inside the mod for one target, on a Mac, in WSL or in the shell of Git for Windows.
# scripts/build-core.sh calls it on the build computers; nobody needs to run it by hand.
#   build-core.sh <target> <tree>
# <target>  macos-arm64 | macos-x86_64 | windows-x86_64 | linux-x86_64
# <tree>    what the sources of core/ must hash to (see below). If this computer has other sources, nothing is built.
# The result is core/target/dist/<target>/teseract[.exe] and a build.txt beside it. Rust and what else is missing is fetched
# into ~/teseract-agent/tools and nowhere else.
set -eu

target=${1:?target}; tree=${2:?tree}
version=${TESERACT_RUST_VERSION:?TESERACT_RUST_VERSION is not set}
agent=$HOME/teseract-agent
tools=$agent/tools
name=teseract
here=$PWD
home=$HOME

case $target in
  macos-arm64) triple=aarch64-apple-darwin;;
  macos-x86_64) triple=x86_64-apple-darwin;;
  linux-x86_64) triple=x86_64-unknown-linux-musl;;
  windows-x86_64)
    triple=x86_64-pc-windows-msvc; name=teseract.exe
    # Rust there wants paths of Windows, and gets them as they are.
    export MSYS2_ARG_CONV_EXCL="*" MSYS2_ENV_CONV_EXCL="*"
    here=$(cygpath -m "$here"); home=$(cygpath -m "$home");;
  *) echo "unknown target $target" >&2; exit 2;;
esac

fail() { echo "build-core: $target: $*" >&2; exit 1; }
sums() { if command -v sha256sum >/dev/null 2>&1; then sha256sum "$@"; else shasum -a 256 "$@"; fi; }
sha() { sums "$1" | cut -d' ' -f1; }
[ -d core ] || fail "run this in the folder that has core/"

# One short text for the whole source of core/: the hash of the lines "hash  path" of all files, in byte order.
have=$(find core -type f -not -path '*/target/*' | LC_ALL=C sort | while IFS= read -r file; do
  printf '%s  %s\n' "$(sha "$file")" "$file"
done | sums | cut -d' ' -f1)
[ "$have" = "$tree" ] || fail "these sources are not the ones that were asked for (wanted $tree, have $have)"

export RUSTUP_HOME="$home/teseract-agent/tools/rustup" CARGO_HOME="$home/teseract-agent/tools/cargo" RUSTUP_TOOLCHAIN="$version"
# On the Mac the user's rustup is there, but only its programs are used. What it downloads goes into RUSTUP_HOME.
PATH=$tools/cargo/bin:$PATH:$HOME/.cargo/bin; export PATH
if ! command -v rustup >/dev/null 2>&1; then
  [ "$(uname -s)" = Linux ] || fail "there is no rustup"
  from=https://static.rust-lang.org/rustup/dist/x86_64-unknown-linux-gnu/rustup-init
  mkdir -p "$agent/tmp/rustup"
  curl -fsSL -o "$agent/tmp/rustup/rustup-init" "$from" || fail "cannot download $from"
  [ "$(sha "$agent/tmp/rustup/rustup-init")" = "$(curl -fsSL "$from.sha256" | cut -d' ' -f1)" ] || fail "rustup-init arrived damaged"
  chmod +x "$agent/tmp/rustup/rustup-init"
  "$agent/tmp/rustup/rustup-init" -y --no-modify-path --profile minimal --default-toolchain "$version" || fail "cannot install Rust"
  rm -r "$agent/tmp/rustup"
fi
if ! rustup target list --installed 2>/dev/null | grep -qx "$triple"; then
  rustup toolchain install "$version" --profile minimal --no-self-update --target "$triple" || fail "cannot install Rust $version for $triple"
fi
rustc=$(rustc --version)
case $rustc in "rustc $version "*) ;; *) fail "wanted Rust $version, found $rustc";; esac

dest=core/target/dist/$target
if [ -f "$dest/build.txt" ] && [ -f "$dest/$name" ] && grep -qx "tree=$tree" "$dest/build.txt" \
  && grep -qx "rustc=$rustc" "$dest/build.txt" && grep -qx "script=$(sha "$0")" "$dest/build.txt" \
  && grep -qx "sha256=$(sha "$dest/$name")" "$dest/build.txt"; then
  echo "$target: already built from these sources"; exit 0
fi

case $target in
  linux-*)
    # musl puts the C library into the program, so it asks nothing of the distribution. Rust brings the library itself but
    # not its headers, which the C code of zstd needs: those of glibc would promise things that musl does not have.
    musl=$tools/musl/usr/include/x86_64-linux-musl
    if [ ! -f "$musl/stdio.h" ]; then
      rm -rf "$agent/tmp/musl" "$tools/musl"; mkdir -p "$agent/tmp/musl"
      # Only unpacked, not installed. apt checks the signature.
      (cd "$agent/tmp/musl" && apt-get download musl-dev && dpkg-deb -x musl-dev_*.deb "$tools/musl") || fail "cannot get the headers of musl"
      rm -r "$agent/tmp/musl"
    fi
    export CC_x86_64_unknown_linux_musl=gcc
    export CFLAGS_x86_64_unknown_linux_musl="-nostdinc -isystem $musl -isystem $(gcc -print-file-name=include)";;
  macos-*) export MACOSX_DEPLOYMENT_TARGET=11.0;;
esac
if [ -r /proc/meminfo ]; then
  # 6 GB stay free for others, and the last step of the build takes some. Git's shell does not know MemAvailable.
  waited=0
  while [ "$(awk '/^MemFree/ { free = $2 } /^MemAvailable/ { free = $2; exit } END { print int(free / 1048576) }' /proc/meminfo)" -lt 8 ]; do
    [ $waited -lt 1200 ] || fail "for 20 minutes less than 8 GB of memory were free"
    sleep 10; waited=$((waited + 10))
  done
fi

# The folders of this computer do not belong in the program. Without this they show up in messages about panics.
export RUSTFLAGS="--remap-path-prefix=$here=/teseract --remap-path-prefix=$CARGO_HOME=/cargo --remap-path-prefix=$RUSTUP_HOME=/rustup"
# Not every Windows has the C runtime, so it goes into the program.
[ "$target" != windows-x86_64 ] || RUSTFLAGS="$RUSTFLAGS -C target-feature=+crt-static"
export CARGO_TARGET_DIR="$here/core/target/dist-build" CARGO_TERM_COLOR=never
(cd core && cargo build --release --locked -p teseract --bin teseract --target "$triple") || fail "cargo failed"

rm -rf "$dest"; mkdir -p "$dest"
program=$dest/$name
cp "core/target/dist-build/$triple/release/$name" "$program"
chmod 755 "$program"
# With / or \ between the folders.
if LC_ALL=C tr '\\' / < "$program" | LC_ALL=C grep -qaiF "$home"; then fail "the program contains $home"; fi

case $target in
  macos-*)
    # Chips of Apple refuse a program without a signature. This one names nobody ("ad hoc").
    codesign --force --sign - --identifier teseract "$program"
    codesign --verify --strict "$program" || fail "the signature does not hold"
    needs="macOS $(otool -l "$program" | awk '/LC_BUILD_VERSION/ { f = 1 } f && /minos/ { print $2; exit }')"
    # Nothing but what every Mac has.
    if otool -L "$program" | tail -n +2 | grep -vE '^[[:space:]]+(/usr/lib/|/System/Library/)'; then fail "it needs a library that Macs do not have"; fi;;
  linux-*)
    if readelf -d "$program" | grep -q NEEDED || readelf -l "$program" | grep -q INTERP; then fail "it is not static"; fi
    needs="any Linux, no libraries";;
  windows-*)
    dlls=$(LC_ALL=C grep -aoiE '[a-z0-9_-]+\.dll' "$program" | LC_ALL=C tr 'A-Z' 'a-z' | sort -u | tr '\n' ' ')
    case $dlls in *vcruntime* | *msvcp* | *ucrtbase* | *api-ms-win-crt*) fail "it still needs the C runtime: $dlls";; esac
    needs="only Windows itself: $dlls";;
esac

# Does it start here? A Mac with a chip of Apple starts the one for Intel only if Rosetta is there.
if [ "$target" = macos-x86_64 ] && ! arch -x86_64 /usr/bin/true 2>/dev/null; then starts="not tried, no Rosetta"
else starts=$("$program" --version) || fail "it does not start"; fi

{
  echo "target=$target"
  echo "rust_target=$triple"
  echo "tree=$tree"
  echo "script=$(sha "$0")"
  echo "rustc=$rustc"
  echo "size=$(wc -c < "$program" | tr -d ' ')"
  echo "sha256=$(sha "$program")"
  echo "needs=$needs"
  echo "starts=$starts"
} > "$dest/build.txt"
cat "$dest/build.txt"
