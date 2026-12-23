# Android platform sources

The [Compose application](../compose/README.md) consumes this directory directly. Keep both directories together when building.

- [src](src) implements provider access, music playback, download scheduling, storage and platform integration.
- [res](res) supplies Android resources, including the shared launcher artwork.
- [argon2](argon2/README.md) contains the JNI bridge and pinned native library.
- [unit](unit) and [tests](tests) supply JVM and selected instrumentation tests. The [Gradle module](../compose/app/build.gradle.kts) selects the platform fixtures.

Edit the tracked sources. Gradle regenerates the staged copies on build. Some compatibility filenames retain earlier names to preserve installed data and native loading. See [Development](../DEVELOPMENT.md) for the current test selection.
