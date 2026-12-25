#!/usr/bin/env bash
# Runs the app's test on the emulator that is on, at the screen size SIZE and the density DENSITY.
set -euo pipefail
touch /tmp/emulator-tests-begun           # from here on a failure is ours, not the emulator's
# A new Android may still be busy with itself, or restart parts of itself, when it is spoken to.
again() { for _ in $(seq 40); do "$@" && return; sleep 3; done; return 1; }
again adb shell wm size "$SIZE"
again adb shell wm density "$DENSITY"
sleep 10
again adb shell settings put system font_scale 1.3
[ "$(adb shell settings get system font_scale | tr -d '\r')" = 1.3 ]
# Android 16 explains the empty space beside an upright app once, over the whole screen. Older ones do not know this word.
adb shell wm set-letterbox-style --isEducationEnabled false || true
./gradlew --no-daemon :app:connectedDebugAndroidTest && exit
echo "What failed:"
find app/build/outputs/androidTest-results -name "*.xml" -exec cat {} + | head -c 20000 || true
adb logcat -d -s AndroidRuntime:E | tail -40
exit 1
