#!/bin/sh
# Builds the core program for Linux on a Mac, for when no Linux computer answers. scripts/build-core.sh calls it.
#   build-core-linux-on-mac.sh <tree>      <tree> as in build-core.sh beside this
# The same Rust, crates and options as there. In place of GCC, Zig compiles the C code of zstd (against its own headers of musl)
# and links. The C library in the program is the one that Rust brings for musl, as there. Nothing starts the program here.
# It is a file of its own, so that the other three programs do not have to be built again for it.
set -eu
tree=${1:?tree}
version=${TESERACT_RUST_VERSION:?TESERACT_RUST_VERSION is not set}
target=linux-x86_64 triple=x86_64-unknown-linux-musl
agent=$HOME/teseract-agent; tools=$agent/tools; here=$PWD
fail() { echo "build-core: $target on a Mac: $*" >&2; exit 1; }
sha() { shasum -a 256 "$1" | cut -d' ' -f1; }
[ "$(uname -sm)" = "Darwin arm64" ] || fail "this is for a Mac with a chip of Apple"
[ -d core ] || fail "run this in the folder that has core/"
have=$(find core -type f -not -path '*/target/*' | LC_ALL=C sort | while IFS= read -r file; do
  printf '%s  %s\n' "$(sha "$file")" "$file"
done | shasum -a 256 | cut -d' ' -f1)
[ "$have" = "$tree" ] || fail "these sources are not the ones that were asked for (wanted $tree, have $have)"

export RUSTUP_HOME="$tools/rustup" CARGO_HOME="$tools/cargo" RUSTUP_TOOLCHAIN="$version"
PATH=$tools/cargo/bin:$PATH:$HOME/.cargo/bin; export PATH
command -v rustup >/dev/null 2>&1 || fail "there is no rustup"
if ! rustup target list --installed 2>/dev/null | grep -qx "$triple"; then
  rustup toolchain install "$version" --profile minimal --no-self-update --target "$triple" || fail "cannot install Rust $version for $triple"
fi
rustc=$(rustc --version)
case $rustc in "rustc $version "*) ;; *) fail "wanted Rust $version, found $rustc";; esac

# The same version of Zig as in build-imgui.sh.
zig=$tools/zig-0.16.0; pack=$agent/tmp/zig-mac.tar.xz
if [ ! -x "$zig/zig" ]; then
  mkdir -p "$agent/tmp" "$zig"
  curl -fsSL --retry 5 -o "$pack" https://ziglang.org/download/0.16.0/zig-aarch64-macos-0.16.0.tar.xz || fail "cannot download Zig"
  [ "$(sha "$pack")" = b23d70deaa879b5c2d486ed3316f7eaa53e84acf6fc9cc747de152450d401489 ] || fail "Zig is not the file that was pinned"
  tar xJf "$pack" -C "$zig" --strip-components=1; rm "$pack"
fi
export ZIG_GLOBAL_CACHE_DIR="$agent/tmp/zig-cache" ZIG_LOCAL_CACHE_DIR="$agent/tmp/zig-cache"

dest=core/target/dist/$target
if [ -f "$dest/build.txt" ] && [ -f "$dest/teseract" ] && grep -qx "tree=$tree" "$dest/build.txt" && grep -qx "rustc=$rustc" "$dest/build.txt" \
  && grep -qx "script=$(sha "$0")" "$dest/build.txt" && grep -qx "sha256=$(sha "$dest/teseract")" "$dest/build.txt"; then
  echo "$target: already built from these sources"; exit 0
fi

# What Cargo calls. Zig names its targets in another way than Rust, which passes the name along.
bin=$here/core/target/zig; mkdir -p "$bin"
cat > "$bin/cc" <<END
#!/bin/bash
words=(); for word in "\$@"; do case \$word in --target=*) ;; *) words+=("\$word");; esac; done
exec "$zig/zig" cc -target x86_64-linux-musl -fno-sanitize=undefined "\${words[@]}"
END
printf '#!/bin/sh\nexec "%s" ar "$@"\n' "$zig/zig" > "$bin/ar"
# Rust calls it like the general front of LLD, which is told first to be the GNU one. Zig's already is.
printf '#!/bin/sh\n[ "$1" != -flavor ] || shift 2\nexec "%s" ld.lld "$@"\n' "$zig/zig" > "$bin/ld.lld"
chmod +x "$bin/cc" "$bin/ar" "$bin/ld.lld"
export CC_x86_64_unknown_linux_musl="$bin/cc" AR_x86_64_unknown_linux_musl="$bin/ar" CARGO_TARGET_X86_64_UNKNOWN_LINUX_MUSL_LINKER="$bin/ld.lld"
# The folders of this computer do not belong in the program.
export RUSTFLAGS="-C linker-flavor=ld.lld --remap-path-prefix=$here=/teseract --remap-path-prefix=$CARGO_HOME=/cargo --remap-path-prefix=$RUSTUP_HOME=/rustup"
export CARGO_TARGET_DIR="$here/core/target/dist-build" CARGO_TERM_COLOR=never
(cd core && cargo build --release --locked -p teseract --bin teseract --target "$triple") || fail "cargo failed"

rm -rf "$dest"; mkdir -p "$dest"
program=$dest/teseract
cp "core/target/dist-build/$triple/release/teseract" "$program"
chmod 755 "$program"
if LC_ALL=C grep -qaiF "$HOME" "$program"; then fail "the program contains $HOME"; fi
{
  echo "target=$target"
  echo "rust_target=$triple"
  echo "tree=$tree"
  echo "script=$(sha "$0")"
  echo "rustc=$rustc"
  echo "size=$(wc -c < "$program" | tr -d ' ')"
  echo "sha256=$(sha "$program")"
  echo "needs=any Linux, no libraries"
  echo "built_on=a Mac, with Zig $("$zig/zig" version)"
  echo "starts=not tried, built on a Mac"
} > "$dest/build.txt"
cat "$dest/build.txt"
