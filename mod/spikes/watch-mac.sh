#!/bin/bash
# Watches the Mac desktop while a hidden game runs: which program is in front, and whether any Java program has a window.
#   watch-mac.sh <seconds>
cat > "${TMPDIR:-/tmp}/spike-watch.js" <<'J'
ObjC.import('CoreGraphics'); ObjC.import('AppKit');
function run(argv) {
  const out = {}, end = Date.now() + 1000 * Number(argv[0]);
  while (Date.now() < end) {
    const front = ObjC.unwrap($.NSWorkspace.sharedWorkspace.frontmostApplication.localizedName);
    const count = o => ObjC.deepUnwrap(ObjC.castRefToObject($.CGWindowListCopyWindowInfo(o, 0))).filter(w => /java|minecraft/i.test(w.kCGWindowOwnerName || '')).length;
    const key = `front=${front} javaWindowsOnScreen=${count(1)} javaWindowsAtAll=${count(0)}`;
    out[key] = (out[key] || 0) + 1;
    $.NSRunLoop.currentRunLoop.runUntilDate($.NSDate.dateWithTimeIntervalSinceNow(0.25));
  }
  return Object.entries(out).map(([k, n]) => `WATCH ${k} : ${n} samples`).join('\n');
}
J
/usr/bin/osascript -l JavaScript "${TMPDIR:-/tmp}/spike-watch.js" "$1"
rm -f "${TMPDIR:-/tmp}/spike-watch.js"
