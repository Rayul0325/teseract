#!/bin/bash
# Runs a script in the signed-in desktop session of the Mac. One at a time.
#   gui-mac.sh <script> <work folder> <seconds>
A=$HOME/teseract-agent; script=$1; dir=$2; limit=$3; id=$(uuidgen | cut -c1-8); L=teseract-agent.$id; b=$A/tmp/gui-$id
# Whoever came first goes first. A ticket of somebody who is gone does not count.
q=$A/tmp/gui.queue; mkdir -p "$q"; ticket=$q/$(date +%s)-$$; : > "$ticket"; trap 'rm -f "$ticket"' EXIT
isNext() {
  local one
  for one in "$q"/*; do
    [ -e "$one" ] || continue
    if kill -0 "${one##*-}" 2>/dev/null; then [ "$one" = "$ticket" ]; return; fi
    rm -f "$one"
  done
}
until isNext && mkdir "$A/tmp/gui.lock" 2>/dev/null; do
  p=$(cat "$A/tmp/gui.lock/pid" 2>/dev/null); if [ -n "$p" ] && ! kill -0 "$p" 2>/dev/null; then rm -rf "$A/tmp/gui.lock"; continue; fi; sleep 3
done
echo $$ > "$A/tmp/gui.lock/pid"
rm -f "$ticket"
trap 'launchctl bootout gui/$(id -u)/$L 2>/dev/null; rm -rf "$A/tmp/gui.lock" "$b.plist" "$b.sh" "$b.exit"' EXIT
{ echo '#!/bin/bash'; echo "A=$A; export JAVA_HOME=\$A/tools/jdk25/Contents/Home GRADLE_USER_HOME=\$A/tools/gradle PATH=\$A/tools/jdk25/Contents/Home/bin:\$PATH"; echo "cd '$dir'"; echo "bash '$script' > '$b.log' 2>&1"; echo "echo \$? > '$b.exit'"; } > "$b.sh"
cat > "$b.plist" <<P
<?xml version="1.0" encoding="UTF-8"?><!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict><key>Label</key><string>$L</string><key>ProgramArguments</key><array><string>/bin/bash</string><string>$b.sh</string></array><key>RunAtLoad</key><true/><key>ProcessType</key><string>Interactive</string></dict></plist>
P
launchctl bootstrap "gui/$(id -u)" "$b.plist" || { echo "gui: no signed-in desktop"; exit 126; }
for ((i=0; i<limit*2; i++)); do [ -f "$b.exit" ] && break; sleep 0.5; done
cat "$b.log"
if [ -f "$b.exit" ]; then exit "$(cat "$b.exit")"; else echo "gui: stopped after $limit s"; exit 124; fi
