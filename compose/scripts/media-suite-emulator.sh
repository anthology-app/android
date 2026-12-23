#!/bin/sh
set -eu
# Isolated media-only regression suite. No host service or private state is mounted.
mkdir -p "$ANDROID_AVD_HOME" /output
sha256sum /input/*.apk > /output/input-checksums.txt
# Reject mismatched disposable debug identities before spending time booting.
signer="$ANDROID_HOME/build-tools/36.0.0/apksigner"
aapt="$ANDROID_HOME/build-tools/36.0.0/aapt"
app_package=$("$aapt" dump badging /input/app.apk | sed -n "s/^package: name='\([^']*\)'.*/\1/p")
test_package=$("$aapt" dump badging /input/tests.apk | sed -n "s/^package: name='\([^']*\)'.*/\1/p")
if [ "$app_package" != com.vysp3r.anthology.debug ] || [ "$test_package" != com.vysp3r.anthology.debug.test ]; then
 echo 'Expected the isolated Anthology Dev app and instrumentation packages.' >&2
 exit 1
fi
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
emulator -avd glasshaven-device -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader -feature -HardwareDecoder -memory 2048 -cores 2 -accel on -no-metrics >/tmp/emulator.log 2>&1 &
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
adb shell wm size 393x800
adb shell wm density 160
classes=${TEST_CLASS:-com.vysp3r.anthology.features.media.MediaTabPlaybackTest,com.vysp3r.anthology.features.media.MediaNavigationTest,com.vysp3r.anthology.ui.NavigationUsabilityTest,com.vysp3r.anthology.features.settings.OfflineStorageTest,com.vysp3r.anthology.features.settings.PlaybackSettingsTest,com.vysp3r.anthology.features.sharing.TvShareDestinationTest,com.vysp3r.anthology.state.SessionRevocationTest,com.vysp3r.anthology.features.media.CachedMusicTest,com.vysp3r.anthology.features.media.MusicPlayerOpenTest,com.vysp3r.anthology.features.media.VideoScreenAwakeTest,com.vysp3r.anthology.features.media.ListeningOutboxTest,com.vysp3r.anthology.features.media.DownloadResumeTest,com.vysp3r.anthology.features.media.PublicVideoSourceTest,com.vysp3r.anthology.MusicArtworkTest,com.vysp3r.anthology.MusicRangeSourceTest,com.vysp3r.anthology.local.LocalLibraryTest,com.vysp3r.anthology.local.LocalApiIntegrationTest,com.vysp3r.anthology.local.LocalIdentityMigrationTest,com.vysp3r.anthology.local.LocalClientStartupTest,com.vysp3r.anthology.local.MusicCatalogParserTest}
timeout 1200 adb shell am instrument -w -r -e class "$classes" "$test_package/androidx.test.runner.AndroidJUnitRunner" > /output/instrumentation.txt
cat /output/instrumentation.txt
grep -q 'OK (' /output/instrumentation.txt
if grep -q 'FAILURES!!!' /output/instrumentation.txt; then exit 1; fi
adb exec-out run-as "$app_package" sh -c 'cd cache && tar cf - media-captures storage-captures playback-captures' > /output/captures.tar 2>/dev/null || true
