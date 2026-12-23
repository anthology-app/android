#!/bin/sh
set -eu
# Reproducible SDK/JDK/NDK toolchain, sharing only the existing ignored build caches.
project=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
native_root=$(CDPATH= cd -- "$project/.." && pwd)
if [ "$#" -eq 0 ]; then
  set -- :app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest :app:lintDebug
fi
mkdir -p "$native_root/.build-cache/java/.android" "$native_root/.build-cache/gradle"
exec docker run --rm --user "$(id -u):$(id -g)" \
  -e HOME=/work/native-client/.build-cache/java -e ANDROID_USER_HOME=/work/native-client/.build-cache/java/.android \
  -e GRADLE_USER_HOME=/work/native-client/.build-cache/gradle \
  -e JAVA_TOOL_OPTIONS=-Duser.home=/work/native-client/.build-cache/java \
  -v "$native_root:/work/native-client" -w /work/native-client/compose \
  glasshaven/compose-android-build:2026-11-jdk27 ./gradlew --no-daemon -Pandroid.baselineProfile.automaticGenerationDuringBuild=false "$@"
