#!/bin/sh
set -eu
# Battery lifecycle and media controls on disposable Android emulators.
# All accounts, credentials and file contents are synthetic.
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
# Retain failures and all captures; synthetic timings are not battery measurements.
failed=0
run_tests() {
 name=$1; classes=$2
 mkdir -p "/output/$name"
 timeout 900 adb shell am instrument -w -r -e class "$classes" com.vysp3r.anthology.test/androidx.test.runner.AndroidJUnitRunner > "/output/$name/instrumentation.txt"
 cat "/output/$name/instrumentation.txt"
 if ! grep -q 'OK (' "/output/$name/instrumentation.txt" || grep -q 'FAILURES!!!' "/output/$name/instrumentation.txt"; then failed=1; fi
}
run_layout() {
 name=$1; width=$2; height=$3
 adb shell wm size "${width}x${height}"
 adb shell wm density 160
 sleep 2
 run_tests "$name" com.vysp3r.anthology.features.media.MusicPlayerOpenTest#resolvedWindowPlayerOpensFromFloatingBar,com.vysp3r.anthology.features.media.VideoScreenAwakeTest
 adb exec-out run-as com.vysp3r.anthology tar cf - -C cache media-captures > "/output/$name/captures.tar"
}
adb shell getprop ro.product.cpu.abilist > /output/abis.txt
if [ "$kind" = android-tv ]; then
 grep -Eq 'television|mCurUiMode=0x[124]4|mCurUiMode=0x4' /output/configuration.txt /output/uimode.txt
 run_layout tv 1920 1080
 adb shell settings put system font_scale 1.3
 run_layout tv-large-text 1920 1080
 run_tests tv-directional com.vysp3r.anthology.features.media.MusicPlayerOpenTest#tvPlayerOpensFromFloatingBar
else
 run_layout phone 393 800
 run_layout landscape 800 393
 run_layout compact 240 320
 run_layout compact-short 240 264
 run_layout compact-wide 320 480
 run_layout tablet 800 1100
 run_layout tablet-landscape 1100 800
 adb shell wm size 393x800
 run_tests regressions com.vysp3r.anthology.features.media.OfflineDecoderTest,com.vysp3r.anthology.features.settings.AutomaticOfflineCacheTest,com.vysp3r.anthology.features.settings.OfflineStorageTest,com.vysp3r.anthology.features.media.MusicPlayerOpenTest,com.vysp3r.anthology.ServiceViewerTest
 if [ "${ANDROID_API:-30}" -ge 36 ]; then
  run_tests web-media com.vysp3r.anthology.ServiceViewerTest
 fi
fi
adb shell dumpsys gfxinfo com.vysp3r.anthology framestats > /output/frames.txt
adb shell dumpsys meminfo com.vysp3r.anthology > /output/memory.txt
exit "$failed"
