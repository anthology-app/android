#!/bin/sh
set -eu
# Runs inside the isolated emulator image. Inputs are public APKs and optional tests.
mkdir -p "$ANDROID_AVD_HOME" /output
sha256sum /input/*.apk > /output/input-checksums.txt
printf 'no\n' | avdmanager create avd --force --name glasshaven-compose \
  --package "system-images;android-${ANDROID_API:-30};google_apis;x86_64" --device pixel_2 >/dev/null
# Generate the disposable host ADB key before the guest imports authorized keys.
adb start-server
emulator -avd glasshaven-compose -no-window -no-audio -no-boot-anim -no-snapshot \
  -gpu swiftshader -memory 2048 -cores 2 -accel on -no-metrics >/tmp/emulator.log 2>&1 &
emulator_pid=$!
trap 'adb logcat -d -s AndroidRuntime:E > /output/final-runtime.txt 2>/dev/null || true; cp /tmp/emulator.log /output/emulator.log; kill "$emulator_pid" 2>/dev/null || true' EXIT INT TERM
timeout 90 adb wait-for-device
attempt=0
until [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; do
  attempt=$((attempt + 1)); test "$attempt" -lt 120; sleep 2
done
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb shell settings put system screen_off_timeout 2147483647
adb shell svc power stayon true
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
adb shell getprop ro.build.version.sdk > /output/android-api.txt
adb shell getprop ro.product.cpu.abilist > /output/android-abis.txt
adb shell dumpsys uimode > /output/ui-mode.txt
adb shell am get-config > /output/device-configuration.txt
printf '%s\n' 'Viewport sizes on a phone-system emulator; 1920x1080 is a wide-layout simulation, not an Android TV system image or physical remote pass.' > /output/evidence-scope.txt
capture() {
  adb shell uiautomator dump /sdcard/compose.xml >/dev/null
  adb pull /sdcard/compose.xml "/output/$1.xml" >/dev/null
  adb exec-out screencap -p > "/output/$1.png"
}
adb shell dumpsys webviewupdate > /output/webview-version.txt
if [ -f /input/old.apk ]; then
  adb install -r /input/old.apk > /output/old-install.txt
  adb shell am start -W -n com.vysp3r.anthology/.MainActivity > /output/old-startup.txt
  sleep 4
  adb shell am force-stop com.vysp3r.anthology
  # Disposable test data only; verifies same-signer sandbox continuity, not real vault migration.
  adb shell run-as com.vysp3r.anthology sh -c '"mkdir -p files; echo compose-upgrade-sentinel > files/compose-upgrade-sentinel"'
fi
adb install -r /input/app.apk > /output/new-install.txt
if [ -f /input/old.apk ]; then
  adb shell run-as com.vysp3r.anthology cat files/compose-upgrade-sentinel > /output/upgrade-sentinel.txt
  grep -q '^compose-upgrade-sentinel' /output/upgrade-sentinel.txt
fi
for size in 393x800 240x264 240x320 800x1100 1920x1080; do
  adb shell am force-stop com.vysp3r.anthology
  # Clear a previous phone probe IME before changing to a compact viewport.
  adb shell input keyevent KEYCODE_BACK
  adb shell wm size "$size"
  adb shell wm density 160
  adb logcat -c
  adb shell am start -W -n com.vysp3r.anthology/.MainActivity > "/output/startup-$size.txt"
  settle=0
  while :; do
    sleep 3
    adb shell uiautomator dump /sdcard/compose.xml >/dev/null
    adb shell cat /sdcard/compose.xml > /tmp/compose-ui.xml
    if ! grep -q 'Connecting to Glasshaven' /tmp/compose-ui.xml; then break; fi
    settle=$((settle+1)); test "$settle" -lt 20
  done
  adb shell uiautomator dump /sdcard/compose.xml >/dev/null
  adb pull /sdcard/compose.xml "/output/ui-$size.xml" >/dev/null
  adb exec-out screencap -p > "/output/screen-$size.png"
  if grep -q 'android.webkit.WebView' "/output/ui-$size.xml"; then echo 'Unexpected dashboard WebView'; exit 1; fi
  grep -q 'package="com.vysp3r.anthology"' "/output/ui-$size.xml"
  adb shell am get-config > "/output/configuration-$size.txt"
  case "$size" in
    240x264|240x320)
      grep -q 'text="Username"' "/output/ui-$size.xml"
      adb shell dumpsys input_method > "/output/initial-ime-$size.txt"
      if grep -q 'mInputShown=true' "/output/initial-ime-$size.txt"; then
        echo 'Compact startup unexpectedly opened or retained the software keyboard'; exit 1
      fi
      ;;
  esac
  case "$size" in
    393x800)
      # Tap the actual native form bounds, then inspect keyboard/insets and rotation.
      python3 - "/output/ui-$size.xml" <<'PYTHON'
import pathlib, re, subprocess, sys, xml.etree.ElementTree as ET
raw = pathlib.Path(sys.argv[1]).read_bytes()
if len(raw) > 2 * 1024 * 1024:
    raise RuntimeError("Native hierarchy exceeds fixture limit")
root = ET.fromstring(raw)
field = next((node for node in root.iter("node") if node.get("class") == "android.widget.EditText" and node.get("enabled") == "true"), None)
if field is None:
    raise RuntimeError("Native username input was not visible")
bounds = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", field.get("bounds", ""))
if bounds is None:
    raise RuntimeError("Missing native form bounds")
x1, y1, x2, y2 = map(int, bounds.groups())
subprocess.run(["adb", "shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2)], check=True, timeout=15)
PYTHON
      adb shell input text compose-smoke-user
      sleep 2
      capture keyboard-phone
      adb shell dumpsys input_method > /output/keyboard-input-method.txt
      adb shell settings put system accelerometer_rotation 0
      adb shell settings put system user_rotation 1
      # A rotation transaction can temporarily yield a blank surface. Require the
      # native form again before collecting visual evidence (phone stays portrait).
      rotation_attempt=0
      while :; do
        sleep 2
        adb shell uiautomator dump /sdcard/rotation.xml >/dev/null
        if adb shell cat /sdcard/rotation.xml | grep -q 'class="android.widget.EditText"'; then break; fi
        rotation_attempt=$((rotation_attempt+1)); test "$rotation_attempt" -lt 15
      done
      capture keyboard-phone-rotated
      adb shell am get-config > /output/keyboard-phone-rotated-configuration.txt
      adb shell input keyevent KEYCODE_BACK
      adb shell settings put system user_rotation 0
      sleep 2
      # Background kill preserves app data; sign-in secrets must remain cleared.
      adb shell input keyevent KEYCODE_HOME
      adb shell am kill com.vysp3r.anthology
      adb shell am start -W -n com.vysp3r.anthology/.MainActivity > /output/process-restart.txt
      sleep 3
      capture process-restored-phone
      ;;
    240x264|240x320)
      # No touch or swipes in these viewport probes. Assert focus using XML evidence.
      adb shell input keyevent KEYCODE_DPAD_DOWN
      capture "dpad-down-$size"
      adb shell input keyevent KEYCODE_DPAD_UP
      capture "dpad-return-$size"
      ;;
    800x1100)
      adb shell settings put system accelerometer_rotation 0
      adb shell settings put system user_rotation 1
      sleep 4
      capture tablet-landscape
      grep -q 'class="android.widget.EditText"' /output/tablet-landscape.xml
      adb shell am get-config > /output/tablet-landscape-configuration.txt
      adb shell settings put system user_rotation 0
      sleep 4
      capture tablet-portrait-restored
      grep -q 'class="android.widget.EditText"' /output/tablet-portrait-restored.xml
      ;;
    *)
      adb shell input keyevent KEYCODE_DPAD_DOWN
      adb shell input keyevent KEYCODE_DPAD_UP
      capture "directional-$size"
      ;;
  esac
  adb shell dumpsys gfxinfo com.vysp3r.anthology framestats > "/output/frames-$size.txt"
  adb shell dumpsys meminfo com.vysp3r.anthology > "/output/memory-$size.txt"
  adb logcat -d -s AndroidRuntime:E > "/output/runtime-$size.txt"
  if grep -q 'FATAL EXCEPTION' "/output/runtime-$size.txt"; then cat "/output/runtime-$size.txt"; exit 1; fi
done
if [ -f /input/tests.apk ]; then
  adb shell wm size 393x800
  adb shell wm density 160
  adb install -r /input/tests.apk >/output/test-install.txt
  adb shell am instrument -w -r com.vysp3r.anthology.test/androidx.test.runner.AndroidJUnitRunner > /output/instrumentation.txt
  cat /output/instrumentation.txt
  grep -q 'OK (' /output/instrumentation.txt
fi
printf '%s\n' 'Compose startup, keyboard/rotation, directional viewport and isolated-upgrade probes completed. Instrumentation covers held Select and menu Back/focus restoration; no online or physical-device parity asserted.'
