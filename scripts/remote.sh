#!/usr/bin/env bash
# Runs builds and game tests on the test computers. Everything stays in their teseract-agent folder.
#   remote.sh setup <host>                        gets Java (only a Mac)
#   remote.sh sync  <host> [name]                 copy this working tree to work/<name>
#   remote.sh run   <host> [name] '<command>'     run in work/<name> (no screen)
#   remote.sh gui   <host> [name] '<command>' [seconds]   run on the signed-in desktop (only a Mac)
#   remote.sh get   <host> [name] <path> <local>  copy a result back (not from a Mac: into the folder <local>)
#   remote.sh put   <host> [name] <local> <path>  copy a folder into work/<name>, in place of the one there
# hosts: mac, windows, linux, and what else docs/local/computers.conf names (see computers.example.conf). Commands are those of sh,
# without single quotes; Gradle on Windows is cmd /c gradlew.bat. name defaults to the branch name.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
top=$(git -C "$here" rev-parse --show-toplevel)
branch=$(git -C "$top" rev-parse --abbrev-ref HEAD | tr '/ ' '--')
cmd=${1:?command}; host=${2:?host}; shift 2
. "$here/computers.sh"
file=$(find_computers "$top") || exit 2
kind='' far='' shell='' jobs=6 threads=6 before='' closed=''
. "$file"
computer "$host" || { echo "unknown host $host: $file does not name it" >&2; exit 2; }
[ -z "$closed" ] || { echo "$closed" >&2; exit 2; }
case $kind in
  mac) env_='A=$HOME/teseract-agent; export JAVA_HOME=$A/tools/jdk25/Contents/Home CARGO_HOME=$A/tools/cargo GRADLE_USER_HOME=$A/tools/gradle; export PATH=$JAVA_HOME/bin:$PATH;';;
  linux)
    # Rust is only inside teseract-agent, and so is everything it downloads.
    env_="export A=\$HOME/teseract-agent; export RUSTUP_HOME=\$A/tools/rustup CARGO_HOME=\$A/tools/cargo RUST_TEST_THREADS=$threads; export PATH=\$CARGO_HOME/bin:\$PATH;"
    [ -n "$shell" ] || shell=sh;;
  windows)
    # Git's shell rewrites whatever looks like a path when it starts a program of Windows. Everything here is right already.
    env_="export A=\$HOME/teseract-agent; W=\$(cygpath -m \$A); export MSYS2_ARG_CONV_EXCL=\"*\" MSYS2_ENV_CONV_EXCL=\"*\"; export RUSTUP_HOME=\$W/tools/rustup CARGO_HOME=\$W/tools/cargo TEMP=\$W/tmp TMP=\$W/tmp RUST_TEST_THREADS=$threads; export JAVA_HOME=\$W/tools/jdk25 GRADLE_USER_HOME=\$W/tools/gradle GRADLE_OPTS=\"-Dorg.gradle.workers.max=$jobs -Dorg.gradle.priority=low\"; export PATH=\$A/tools/cargo/bin:\$PATH;"
    [ -n "$shell" ] || shell='"C:\Program Files\Git\bin\bash.exe"';;
  *) echo "$file: $host has no kind that is known here: $kind" >&2; exit 2;;
esac
env_="$before $env_"
far_() { ssh -o ConnectTimeout=10 -o BatchMode=yes -o ServerAliveInterval=30 "$far" "$@"; }
if [ "$kind" = mac ]; then
  ssh_() { far_ "$1"; }
else
  # Windows and wsl.exe each read the command line their own way, so it carries only letters. Standard input goes through.
  ssh_() {
    local b64; b64=$(printf '%s' "$1" | base64 | tr -d '\n')
    far_ "$shell -c \"t=\$(mktemp) && echo $b64 | base64 -d > \$t && sh \$t; c=\$?; rm -f \$t; exit \$c\""
  }
fi
case $kind-$cmd in mac-*) ;; *-setup | *-gui) echo "not supported on $host: $cmd" >&2; exit 2;; esac
pack() { (cd "$top" && git ls-files -co --exclude-standard -z | while IFS= read -r -d '' f; do [ -f "$f" ] && printf '%s\0' "$f"; done | COPYFILE_DISABLE=1 tar --no-xattrs --null -T - -czf "$1"); }
name() { if [ $# -gt "$need" ]; then echo "$1"; else echo "$branch"; fi; }
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
case $cmd in
  setup) ssh_ 'set -e; A=$HOME/teseract-agent; mkdir -p $A/tools $A/work $A/tmp; if [ ! -d $A/tools/jdk25 ]; then curl -fsSL -o $A/tmp/jdk.tgz https://api.adoptium.net/v3/binary/latest/25/ga/mac/aarch64/jdk/hotspot/normal/eclipse; mkdir $A/tmp/jdk; tar xzf $A/tmp/jdk.tgz -C $A/tmp/jdk; mv $A/tmp/jdk/* $A/tools/jdk25; rm -rf $A/tmp/jdk*; fi; $A/tools/jdk25/Contents/Home/bin/java --version';;
  sync) need=0; n=$(name "$@"); pack "$tmp/s.tgz"; ssh_ "d=\$HOME/teseract-agent/work/$n; mkdir -p \$d; cd \$d; find . -type f -not -path '*/target/*' -not -path '*/build/*' -not -path '*/.gradle/*' -not -path '*/run/*' -delete; tar xzf -" < "$tmp/s.tgz";;
  run) need=1; n=$(name "$@"); [ $# -gt 1 ] && shift; ssh_ "$env_ export CARGO_BUILD_JOBS=$jobs; cd \$HOME/teseract-agent/work/$n && nice -n 10 sh -c '$1'";;
  gui)
    if [ $# -eq 1 ] || { [ $# -eq 2 ] && [[ "$2" =~ ^[0-9]+$ ]]; }; then n=$branch; else n=$1; shift; fi
    f="guicmd-$$-$RANDOM.sh"; printf '%s\n' "$1" > "$tmp/$f"; cp "$here/remote/gui-mac.sh" "$tmp/gui-$f"; scp -q "$tmp/$f" "$tmp/gui-$f" "$far:teseract-agent/tmp/"
    ssh_ "bash \$HOME/teseract-agent/tmp/gui-$f \$HOME/teseract-agent/tmp/$f \$HOME/teseract-agent/work/$n ${2:-900}; c=\$?; rm -f \$HOME/teseract-agent/tmp/$f \$HOME/teseract-agent/tmp/gui-$f; exit \$c";;
  get) need=2; n=$(name "$@"); [ $# -gt 2 ] && shift
    if [ "$kind" != mac ]; then ssh_ "cd \$HOME/teseract-agent/work/$n && tar cf - -C \$(dirname $1) \$(basename $1)" | tar xf - -C "$2"
    else scp -q -r "$far:teseract-agent/work/$n/$1" "$2"; fi;;
  put) need=2; n=$(name "$@"); [ $# -gt 2 ] && shift
    COPYFILE_DISABLE=1 tar --no-xattrs -czf "$tmp/p.tgz" -C "$1" .
    ssh_ "d=\$HOME/teseract-agent/work/$n/$2; rm -rf \$d && mkdir -p \$d && tar xzf - -C \$d" < "$tmp/p.tgz";;
  *) echo "unknown command $cmd" >&2; exit 2;;
esac
