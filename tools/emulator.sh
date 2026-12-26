#!/usr/bin/env bash
# Runs the app's test on the emulator that is on, at the screen size SIZE and the density DENSITY.
set -euo pipefail
# A new Android may still be busy with itself, or restart parts of itself, when it is spoken to.
again() { for _ in $(seq 40); do "$@" && return; sleep 3; done; return 1; }
# Android 17's display service stops on the emulator when the system looks at the colours behind the
# gesture bar or the lock screen's clock, and takes the whole system down with it. So there is neither.
adb shell cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.threebutton || true
adb shell locksettings set-disabled true || true
again adb shell wm size "$SIZE"
again adb shell wm density "$DENSITY"
sleep 10
again adb shell settings put system font_scale 1.3
large() { [ "$(adb shell settings get system font_scale | tr -d '\r')" = 1.3 ] || { adb shell settings put system font_scale 1.3; return 1; }; }
again large
# Android 16 explains the empty space beside an upright app once, over the whole screen. Older ones do not know this word.
adb shell wm set-letterbox-style --isEducationEnabled false || true
# The test needs a Wi-Fi to lose. A device that has had to start its system again may have forgotten it.
online() { adb shell ip -4 addr show wlan0 | grep -q "inet "; }
online || { adb shell svc wifi enable; adb shell cmd wifi connect-network AndroidWifi open; } || true
again online || adb shell cmd wifi status || true
rm -rf app/build/outputs/androidTest-results
touch /tmp/emulator-tests-begun           # from here on a failure is ours, not the emulator's
if ./gradlew --no-daemon :app:connectedDebugAndroidTest; then
  # Gradle also calls it a success when the app could not be installed and nothing ran.
  ran=$(find app/build/outputs/androidTest-results -name "*.xml" -exec cat {} + | grep -c "<testcase" || true)
  echo "Tests that ran: $ran"
  echo "Times the emulator's system stopped: $(adb logcat -b crash -d | grep -c hasReadColorBufferDma || true)"
  [ "$ran" -ge 1 ] && exit 0
  echo "No test ran, so this is no success."
fi
echo "What failed:"
find app/build/outputs/androidTest-results -name "*.xml" -exec cat {} + | head -c 20000 || true
echo "What crashed:"
adb logcat -b crash -d | tail -120 || true
adb logcat -d | grep -E "Watchdog|FATAL EXCEPTION IN SYSTEM|system_server.*(died|crash)|lowmemorykiller|Fatal signal" | tail -40 || true
adb shell df -h /data || true
exit 1
