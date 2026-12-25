#!/usr/bin/env bash
# Runs the app's test on the emulator that is on, at the screen size SIZE and the density DENSITY.
set -euo pipefail
adb shell wm size "$SIZE"
adb shell wm density "$DENSITY"
sleep 5
adb shell settings put system font_scale 1.3
./gradlew --no-daemon :app:connectedDebugAndroidTest && exit
echo "What failed:"
find app/build/outputs/androidTest-results -name "*.xml" -exec cat {} + | head -c 20000 || true
adb logcat -d -s AndroidRuntime:E ActivityManager:W | tail -40
exit 1
