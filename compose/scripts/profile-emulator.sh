#!/bin/sh
set -eu
# Isolated profile producer: mount nonMinifiedRelease app and profile test APKs.
mkdir -p "$ANDROID_AVD_HOME" /output
sha256sum /input/*.apk > /output/input-checksums.txt
printf 'no\n' | avdmanager create avd --force --name glasshaven-profile \
  --package "system-images;android-${ANDROID_API:-36};google_apis;x86_64" --device pixel_2 >/dev/null
# Generate the disposable host ADB key before the guest imports authorized keys.
adb start-server
emulator -avd glasshaven-profile -no-window -no-audio -no-boot-anim -no-snapshot \
  -gpu swiftshader -memory 2048 -cores 2 -accel on -no-metrics >/tmp/emulator.log 2>&1 &
emulator_pid=$!
trap 'adb logcat -d -s AndroidRuntime:E > /output/runtime.txt 2>/dev/null || true; cp /tmp/emulator.log /output/emulator.log; kill "$emulator_pid" 2>/dev/null || true' EXIT INT TERM
timeout 90 adb wait-for-device
attempt=0
until [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; do
  attempt=$((attempt+1)); test "$attempt" -lt 120; sleep 2
done
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
adb install -r /input/app.apk >/output/app-install.txt
adb install -r -t /input/profile.apk >/output/profile-install.txt
adb shell mkdir -p /sdcard/Download/glasshaven-profiles
adb shell mkdir -p /sdcard/Android/media/com.vysp3r.anthology.benchmark
adb shell chmod 777 /sdcard/Android/media/com.vysp3r.anthology.benchmark
adb shell am instrument -w -e class com.vysp3r.anthology.benchmark.StartupProfile \
  -e additionalTestOutputDir /sdcard/Download/glasshaven-profiles \
  com.vysp3r.anthology.benchmark/androidx.test.runner.AndroidJUnitRunner > /output/profile.txt
cat /output/profile.txt
grep -q 'OK (' /output/profile.txt
adb pull /sdcard/Download/glasshaven-profiles /output/profiles
