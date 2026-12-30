#!/bin/bash
# Throw-away: runs something on the test Mac only while nobody counts there and the load is below 32. mac.sh gui|run <minutes to wait> '<command>'
cd "$(dirname "$0")/../../.." || exit 1
how=$1 end=$(($(date +%s) + $2 * 60))
until ./scripts/remote.sh run mac import-trial '[ ! -e $HOME/teseract-agent/tmp/COUNTING ] && [ $(sysctl -n vm.loadavg | cut -d" " -f2 | cut -d. -f1) -lt 32 ]' 2>/dev/null; do
  [ "$(date +%s)" -lt "$end" ] || { echo "mac is not free: $(./scripts/remote.sh run mac import-trial 'uptime; ls $HOME/teseract-agent/tmp/COUNTING' 2>&1)"; exit 75; }
  sleep 15
done
if [ "$how" = gui ]; then ./scripts/remote.sh gui mac import-trial "nice -n 10 bash -c '$3'" 420; else ./scripts/remote.sh run mac import-trial "$3"; fi
