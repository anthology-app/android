# Third-party dependencies

The [app build](../compose/app/build.gradle.kts) pins Android libraries. The [project build](../compose/build.gradle.kts) pins the Android and Kotlin plugins. Keep changes to these versions separate from routine feature work.

| Component | Role |
| --- | --- |
| Kotlin, AndroidX and Jetpack Compose | UI, lifecycle, background work and instrumentation |
| AndroidX Media3 | Audio and video playback |
| [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor/tree/v0.27.1) | Public media search and extraction on the device |
| [Requery SQLite](https://github.com/requery/sqlite-android) | SQLite features needed by the shared library on older Android versions |
| [ZXing](https://github.com/zxing/zxing) | QR pairing with Desktop |
| [Argon2 reference implementation](../android/argon2/README.md) | Native compatibility code built for each supported ABI |

Review [bundled notices and license texts](../compose/app/src/main/assets/licenses/) and the [vendored Argon2 license](../android/argon2/vendor/LICENSE) when updating dependencies. See [asset attribution](ATTRIBUTION.md) for artwork and test media.
