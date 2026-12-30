#!/bin/bash
# Throw-away: Gradle for the trial on the Windows test computer. windows.sh <arguments of Gradle>
cd "$(dirname "$0")/../../fabric-26.4" || exit 1
export TRIAL_MAVEN=$(cygpath -m "$PWD/../spikes/import/run/maven")
cmd /c gradlew.bat --offline -I ../spikes/import/nearby.gradle --console=plain "$@" > g.txt 2>&1 < /dev/null; c=$?
grep -E "RESULT|error:|warning:|BUILD|went wrong|not resolve|FAILED|No cached" g.txt | cut -c1-600 | head -${LINES_MOST:-60}
exit $c
