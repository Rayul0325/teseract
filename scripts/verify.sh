#!/usr/bin/env bash
# The shared check. Heavy parts run on the test computers, side by side.
#   verify.sh           Rust on windows (RUST_HOST=linux: there instead), mod build and unit tests on mac, and the licences of all parts
#   verify.sh --game    also the game tests on mac, Vulkan then OpenGL
#   verify.sh --rust | --mod   only that half
# Which computers these are: scripts/computers.example.conf. Only the Mac needs to reach the sites that have the game.
set -uo pipefail
cd "$(git -C "$(dirname "$0")" rev-parse --show-toplevel)"
r=scripts/remote.sh; out=$(mktemp -d); rust=1; mod=1; game=0; fail=0
for a in "$@"; do case $a in --game) game=1;; --rust) mod=0;; --mod) rust=0;; *) echo "unknown $a"; exit 2;; esac; done
step() { local n=$1; shift; "$@" >"$out/$n" 2>&1; echo $? >"$out/$n.code"; }
rust_() { $r sync ${RUST_HOST:-windows} && $r run ${RUST_HOST:-windows} "cd core && cargo clippy --workspace --all-targets --locked -- -D warnings && cargo test --workspace --locked"; }
# The mod's tests start the stand-in core, and the game tests the real one, so both are built first.
standin_() { $r sync mac && $r run mac 'cd core && cargo build -p teseract-link --bin teseract-stand-in-core --locked'; }
core_() { $r run mac 'cd core && cargo build -p teseract --release --locked'; }
mod_() { standin_ && $r run mac 'cd mod/fabric-26.4 && ./gradlew build -x runClientGameTest --console=plain'; }
# Compiles nothing, so it runs here. Without it, an old entry shows only when the mod file for people is made.
step notices sh -c 'PATH="$HOME/.cargo/bin:$PATH" python3 scripts/notices.py check' &
if [ $rust = 1 ]; then step fmt sh -c 'cd core && PATH="$HOME/.cargo/bin:$PATH" cargo fmt --check' & step rust rust_ & fi
if [ $mod = 1 ]; then step mod mod_ & fi
wait
if [ $game = 1 ]; then [ $mod = 1 ] || step stand-in standin_; step real-core core_; for g in vulkan opengl; do step "game-$g" $r gui mac "cd mod/fabric-26.4 && ./gradlew --no-daemon runClientGameTest -Pgraphics=$g --console=plain" 5400; grep -qi "Using graphics backend $g" "$out/game-$g" && ! grep -q "NOT CHECKED" "$out/game-$g" || echo 99 >"$out/game-$g.code"; done; fi
for c in "$out"/*.code; do n=$(basename "$c" .code); code=$(cat "$c"); echo "$n: exit $code"; if [ "$code" != 0 ]; then fail=1; tail -n 60 "$out/$n"; fi; done
echo "logs: $out"; exit $fail
