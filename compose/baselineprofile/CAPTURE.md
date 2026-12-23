# Startup profile capture

## Account-free library capture

Captured on December 5, 2026 with AndroidX Benchmark 1.5.0 on a disposable
Android API 37 x86_64 emulator in airplane mode. The capture used the local
non-minified release APK and `StartupProfile.localLibraryStartup`. It waits
for the Liked library to finish loading, opens Videos and returns to Music.

The capture supplies both the baseline compilation rules and the startup
layout rules. It covers a fresh local library with no saved media.

On the same emulator, `StartupMeasurement.coldStartup` recorded a median
time to initial display of 473.9 ms across five iterations (444.0–721.6 ms)
with `CompilationMode.None`. This is a reference run for the current build.
