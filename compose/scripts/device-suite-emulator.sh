#!/bin/sh
set -eu
# Fresh API36 phone or actual Android TV system. All state is synthetic.
mkdir -p "$ANDROID_AVD_HOME" /output
sha256sum /input/*.apk > /output/input-checksums.txt
# Reject mismatched disposable debug identities before spending time booting.
signer="$ANDROID_HOME/build-tools/36.0.0/apksigner"
app_signer=$("$signer" verify --print-certs /input/app.apk | sed -n 's/^Signer #1 certificate SHA-256 digest: //p')
test_signer=$("$signer" verify --print-certs /input/tests.apk | sed -n 's/^Signer #1 certificate SHA-256 digest: //p')
if [ -z "$app_signer" ] || [ "$app_signer" != "$test_signer" ]; then
 echo 'App and instrumentation APKs must have the same verified signing identity.' >&2
 exit 1
fi
kind=${ANDROID_SYSTEM_IMAGE:-google_apis}
device=pixel_2
if [ "$kind" = android-tv ]; then device=tv_1080p; fi
printf 'no\n' | avdmanager create avd --force --name glasshaven-device --package "system-images;android-${ANDROID_API:-36};$kind;x86_64" --device "$device" >/dev/null
# Generate the disposable host ADB key before the guest imports authorized keys.
adb start-server
emulator -avd glasshaven-device -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader -memory 2048 -cores 2 -accel on -no-metrics >/tmp/emulator.log 2>&1 &
emulator_pid=$!
trap 'adb logcat -d -s AndroidRuntime:E > /output/runtime.txt 2>/dev/null || true; cp /tmp/emulator.log /output/emulator.log; kill "$emulator_pid" 2>/dev/null || true' EXIT INT TERM
timeout 90 adb wait-for-device
attempt=0
until [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; do attempt=$((attempt+1)); test "$attempt" -lt 120; sleep 2; done
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb shell settings put system screen_off_timeout 2147483647
adb shell svc power stayon true
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
adb shell dumpsys uimode > /output/uimode.txt
adb shell am get-config > /output/configuration.txt
adb shell dumpsys webviewupdate > /output/webview.txt
adb install -r /input/app.apk >/output/install.txt
adb install -r /input/tests.apk >/output/test-install.txt
capture() {
 adb shell uiautomator dump /sdcard/device.xml >/dev/null
 adb pull /sdcard/device.xml "/output/$1.xml" >/dev/null
 adb exec-out screencap -p > "/output/$1.png"
}
if [ "$kind" = android-tv ]; then
 grep -Eq 'television|mCurUiMode=0x[124]4|mCurUiMode=0x4' /output/configuration.txt /output/uimode.txt
 adb shell am start -W -n com.vysp3r.anthology/.MainActivity >/output/startup.txt
 sleep 5
 capture tv-initial
 attempts=0
 while grep -q "Preparing sign-in" /output/tv-initial.xml; do
  attempts=$((attempts+1)); test "$attempts" -lt 20
  sleep 3; capture tv-initial
 done
 adb shell input keyevent KEYCODE_DPAD_DOWN
 adb shell input keyevent KEYCODE_DPAD_DOWN
 capture tv-directional
else
 adb shell wm size 393x800
 adb shell wm density 160
 for mode in no yes; do
  adb shell cmd uimode night "$mode"
  adb shell am force-stop com.vysp3r.anthology
  adb shell am start -W -n com.vysp3r.anthology/.MainActivity > "/output/startup-$mode.txt"
  sleep 4
  capture "dynamic-$mode"
 done
 adb shell wm size 800x1100
 adb shell am force-stop com.vysp3r.anthology
 adb shell am start -W -n com.vysp3r.anthology/.MainActivity >/output/tablet-startup.txt
 sleep 4
 capture tablet
 adb shell wm size 393x800
fi
if [ -n "${TEST_CLASS:-}" ]; then
 timeout 1200 adb shell am instrument -w -r -e class "$TEST_CLASS" com.vysp3r.anthology.test/androidx.test.runner.AndroidJUnitRunner >/output/instrumentation.txt
else
 timeout 1200 adb shell am instrument -w -r com.vysp3r.anthology.test/androidx.test.runner.AndroidJUnitRunner >/output/instrumentation.txt
fi
cat /output/instrumentation.txt
grep -q 'OK (' /output/instrumentation.txt
