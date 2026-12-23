#!/bin/sh
set -eu
# Every file/state below belongs to a fresh isolated emulator. No uninstall or clear.
mkdir -p "$ANDROID_AVD_HOME" /output
sha256sum /input/*.apk > /output/input-checksums.txt
printf 'no\n' | avdmanager create avd --force --name glasshaven-upgrade \
  --package "system-images;android-${ANDROID_API:-30};google_apis;x86_64" --device pixel_2 >/dev/null
# Generate the disposable host ADB key before the guest imports authorized keys.
adb start-server
emulator -avd glasshaven-upgrade -no-window -no-audio -no-boot-anim -no-snapshot \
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
adb shell getprop ro.product.cpu.abilist > /output/emulator-abis.txt
adb install -r /input/old.apk > /output/old-install.txt
# Explicit retirement gate, only when the input release still implements Web.
if [ "${EXPECT_BROWSER_RETIREMENT:-0}" = 1 ]; then
 adb shell cmd role add-role-holder --user 0 android.app.role.BROWSER com.vysp3r.anthology > /output/old-browser-role-set.txt
 adb shell dumpsys role > /output/old-browser-role.txt
fi
adb install -r -t /input/tests.apk > /output/tests-install.txt
legacy_map=$(cat /input/old-map.txt)
adb shell am instrument -w -e class com.vysp3r.anthology.upgrade.UpgradeContinuityTest#seedLegacyState \
  -e upgrade_fixture seed -e browser_retirement "${EXPECT_BROWSER_RETIREMENT:-0}" -e upgrade_map "$legacy_map" \
  com.vysp3r.anthology.test/androidx.test.runner.AndroidJUnitRunner > /output/legacy-seed.txt
cat /output/legacy-seed.txt
grep -q 'OK (1 test)' /output/legacy-seed.txt
# Bounded, synthetic idle snapshots. /proc access may be denied by the guest;
# preserve that limitation instead of substituting a battery or CPU estimate.
idle_probe() {
  label=$1
  sleep 15
  for stage in foreground-start foreground-end background-start background-end; do
    case "$stage" in
      foreground-end|background-end) sleep 10 ;;
      background-start) adb shell input keyevent KEYCODE_HOME ;;
    esac
    adb shell cat /proc/uptime > "/output/$label-$stage-uptime.txt"
    probe_pid=$(adb shell pidof com.vysp3r.anthology | tr -d '\r' || true)
    if [ -n "$probe_pid" ]; then
      adb shell cat "/proc/$probe_pid/stat" > "/output/$label-$stage-process.txt" 2>&1 || true
    else
      printf '%s\n' 'Process absent' > "/output/$label-$stage-process.txt"
    fi
    adb shell dumpsys cpuinfo > "/output/$label-$stage-cpuinfo.txt"
  done
  adb shell am start -W -n com.vysp3r.anthology/.MainActivity > "/output/$label-idle-return.txt"
}
# Same compilation protocol on both releases. Cold means process stopped, data retained.
adb shell cmd package compile -m speed -f com.vysp3r.anthology > /output/old-compile.txt
for iteration in 1 2 3 4 5; do
  adb shell am force-stop com.vysp3r.anthology
  adb shell am start -W -n com.vysp3r.anthology/.MainActivity > "/output/old-startup-$iteration.txt"
  sleep 3
done
adb shell dumpsys meminfo com.vysp3r.anthology > /output/old-memory.txt
idle_probe old
adb shell am force-stop com.vysp3r.anthology
adb install -r /input/app.apk > /output/replacement-install.txt
if [ "${EXPECT_BROWSER_RETIREMENT:-0}" = 1 ]; then
 adb shell dumpsys role > /output/replacement-browser-role.txt
fi
current_map=$(cat /input/new-map.txt)
adb shell am instrument -w -e class com.vysp3r.anthology.upgrade.UpgradeContinuityTest#verifyRetainedState \
  -e upgrade_fixture verify -e browser_retirement "${EXPECT_BROWSER_RETIREMENT:-0}" -e upgrade_map "$current_map" \
  com.vysp3r.anthology.test/androidx.test.runner.AndroidJUnitRunner > /output/replacement-verify.txt
cat /output/replacement-verify.txt
grep -q 'OK (1 test)' /output/replacement-verify.txt
adb shell cmd package compile -m speed -f com.vysp3r.anthology > /output/replacement-compile.txt
for iteration in 1 2 3 4 5; do
  adb shell am force-stop com.vysp3r.anthology
  adb shell am start -W -n com.vysp3r.anthology/.MainActivity > "/output/replacement-startup-$iteration.txt"
  sleep 3
done
adb shell dumpsys meminfo com.vysp3r.anthology > /output/replacement-memory.txt
idle_probe replacement
adb shell uiautomator dump /sdcard/upgrade.xml >/dev/null
adb pull /sdcard/upgrade.xml /output/replacement-ui.xml >/dev/null
adb exec-out screencap -p > /output/replacement.png
printf '%s\n' 'Real signed APK replacement retained synthetic platform cookies, Keystore, preferences, offline seal, media chunks/manifests and paused download state.'
