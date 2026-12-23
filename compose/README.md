# Anthology for Android

Open this directory in Android Studio. Keep the sibling [platform sources](../android/README.md) in place. Follow [Development](../DEVELOPMENT.md) for JDK, SDK and NDK versions, Gradle tasks and emulator setup.

| Path | Purpose |
| --- | --- |
| [app/src/main](app/src/main) | App entry point, Compose screens, library, optional sync and resources |
| [app/src/test](app/src/test) | JVM unit tests |
| [app/src/androidTest](app/src/androidTest) | Instrumentation and offline media fixtures |
| [baselineprofile](baselineprofile) | Startup profile generation and measurements |
| [scripts](scripts) | Build, validation, shared assets and release tools |

The release ID is `com.vysp3r.anthology`. Debug installs separately as **Anthology Dev**. Keep signing material out of developer checkouts. See [release maintenance](../docs/releasing.md) and the [Android user guide](https://github.com/anthology-app/android/wiki/Home).
