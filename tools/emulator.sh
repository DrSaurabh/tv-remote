#!/usr/bin/env bash
# Runs the app's test on the emulator that is on, at the screen size SIZE and the density DENSITY.
set -euo pipefail
adb shell wm size "$SIZE"
adb shell wm density "$DENSITY"
# A new Android restarts parts of itself after this. Wait until it answers again.
sleep 10
for _ in $(seq 60); do adb shell settings put system font_scale 1.3 && break; sleep 3; done
[ "$(adb shell settings get system font_scale | tr -d '\r')" = 1.3 ]
# Android 16 explains the empty space beside an upright app once, over the whole screen. Older ones do not know this word.
adb shell wm set-letterbox-style --isEducationEnabled false || true
./gradlew --no-daemon :app:connectedDebugAndroidTest && exit
echo "What failed:"
find app/build/outputs/androidTest-results -name "*.xml" -exec cat {} + | head -c 20000 || true
adb logcat -d -s AndroidRuntime:E | tail -40
exit 1
