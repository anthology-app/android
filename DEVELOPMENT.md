# Develop Anthology on CachyOS / x86_64 Linux

The repository is https://github.com/anthology-app/android.git.
The repository contains the Android project and its platform sources. Android Studio opens
the **`compose/`** directory, which contains `settings.gradle.kts` and `gradlew`.
Keep the sibling `android/` directory: the Gradle build imports its Kotlin,
resources, tests and pinned Argon2 C implementation.

## Install the tools

Install Git and the current OpenJDK through CachyOS's package manager:

```sh
sudo pacman -Syu --needed git jdk-openjdk
```

As of 2026-11-01, [the OpenJDK package](https://archlinux.org/packages/extra/x86_64/jdk-openjdk/)
provides Java 27. The project uses JDK 27 and Gradle 9.9.3.
Gradle supports running on Java 27 starting with
9.8; see its [compatibility table](https://docs.gradle.org/current/userguide/compatibility.html).

1. Download the stable [Android Studio Linux archive](https://developer.android.com/studio).
2. Extract it into `~/Applications/` so that `~/Applications/android-studio/` exists.
3. Launch `~/Applications/android-studio/bin/studio` from a terminal.
4. Complete the setup wizard and accept the SDK packages it recommends.
5. Select **Tools → Create Desktop Entry** to add Studio to the application launcher.

Use **Help → Check for Updates** for Studio updates. These are the steps from
[Google's Linux installation guide](https://developer.android.com/studio/install#linux).

Let Android Studio use its bundled runtime to launch the IDE. For the
project's **Gradle JDK**, select `/usr/lib/jvm/java-27-openjdk` under **Settings →
Build, Execution, Deployment → Build Tools → Gradle**. Confirm the installed path
with `archlinux-java status`; you do not need to change the system-wide Java
default. No system Gradle or Kotlin installation is needed: use the project wrapper.
See [Studio's Java configuration guide](https://developer.android.com/build/jdks).

In **Tools → SDK Manager**, install:

| Component | Required version |
| --- | --- |
| Android SDK Platform | Android 17 / API 37.2 (`platforms;android-37.2`) |
| Android SDK Build-Tools | 37.0.0 |
| NDK (Side by side) | 30.0.16248370 |
| Android SDK Platform-Tools | Current version |
| Android SDK Command-line Tools | Current version |
| Android Emulator + x86_64 system image | API 37 for development; the existing regression baseline used API 36 |

These versions match the build configuration. Its Gradle wrapper is
9.9.3, Android Gradle Plugin is 9.5.3, and Compose compiler plugin is 2.5.0.
Java/Kotlin bytecode remains targeted at Java 17 for Android compatibility;
that does not require running the build with JDK 17.

Enable **Show Package Details** to select the exact Build-Tools and NDK versions.
Accept the SDK licenses when prompted. Android Studio records your SDK location
in the ignored `compose/local.properties` file; the native build reads `sdk.dir`
there. Terminal builds can alternatively use `ANDROID_HOME` or `ANDROID_SDK_ROOT`.
The Argon2 build invokes NDK clang directly; CMake is not required. Its current
compiler path supports x86_64 Linux, including CachyOS.

## Clone, open and run

Use a recent Git version with SHA-256 repository support.

```sh
git clone https://github.com/anthology-app/android.git
cd android
```

In Android Studio choose **Open**, select `android/compose`, and let
Gradle sync. Keep the pinned Gradle/plugin versions; no upgrade is necessary for
the first build. Select the shared **Anthology Dev** run configuration and the
**debug** build variant for `app` in **Build → Select Build Variant**. The run
configuration is stored in `compose/.run/Anthology Dev.run.xml`; it builds and
installs the app, then launches its default activity on your selected device.

If the run selector is empty:

1. Pull the latest source with `git pull --ff-only` from your clone.
2. Use **File → Open** to open the **`compose/`** directory that contains
   `settings.gradle.kts`, `gradlew` and `app/`. Opening only the repository's
   parent directory does not import this nested Gradle project.
3. Choose **File → Sync Project with Gradle Files** and wait for a successful
   sync. Select **Anthology Dev** in the run selector and a device beside it.
4. If needed, use **Run → Edit Configurations → + → Android App**, name it
   **Anthology Dev**, select the **app** module (`AnthologyAndroid.app`), and set
   **Launch → Default Activity**. Keep **Gradle-aware Make** before launch.

An empty **Module** list means the Android app has not been imported successfully;
check the Gradle sync error in the Build window first. Confirm the Gradle JDK and
SDK packages listed above. A shared run configuration cannot fix a failed sync.

Create a phone in **Tools → Device Manager**, choose an API37 x86_64 image, and
click **Run**. Alternatively enable USB debugging on your Android phone, connect
it, accept the debugging prompt on the phone, and select it in Android Studio.
For an emulator, hardware virtualization must be enabled and your user must have
access to `/dev/kvm`; see [Android's Linux acceleration instructions](https://developer.android.com/studio/run/emulator-acceleration#vm-linux).

The launcher calls the debug app **Anthology Dev**, package
`com.vysp3r.anthology.debug`. It uses a local debug certificate and separate app
data, so it can coexist with the release installed through Obtainium. Release
builds retain `com.vysp3r.anthology` and the pinned release certificate.

**Local application model:** a fresh launch creates a device-owned library and
opens Music/Videos directly. No account credentials, Anthology server, LAN or VPN
are required to use the application. Public browsing and streaming contact the
media providers directly; downloaded media and library edits work offline.
Repository access and release installation remain separate from media access.

Existing local owner identifiers, saved-data keys and media are retained during
migration. Migration reads old origin storage through a bundled, network-disabled
document; it does not restore the retired login or media services. Test migration
only with synthetic profiles in a disposable emulator.

## Build and test in a terminal

From the clone root, after the SDK is configured:

```sh
cd compose
env JAVA_HOME=/usr/lib/jvm/java-27-openjdk ./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

This syntax also works in CachyOS's Fish shell. The APK is at
`compose/app/build/outputs/apk/debug/app-debug.apk`, relative to the clone root.
Reports are under `compose/app/build/reports/`.

With a disposable emulator running, execute the focused media suite:

```sh
env JAVA_HOME=/usr/lib/jvm/java-27-openjdk ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.vysp3r.anthology.features.media.MediaTabPlaybackTest,com.vysp3r.anthology.features.media.MediaNavigationTest,com.vysp3r.anthology.ui.NavigationUsabilityTest,com.vysp3r.anthology.features.settings.OfflineStorageTest,com.vysp3r.anthology.features.settings.PlaybackSettingsTest,com.vysp3r.anthology.features.sharing.TvShareDestinationTest,com.vysp3r.anthology.state.SessionRevocationTest,com.vysp3r.anthology.features.media.CachedMusicTest,com.vysp3r.anthology.features.media.MusicPlayerOpenTest,com.vysp3r.anthology.features.media.VideoScreenAwakeTest,com.vysp3r.anthology.features.media.ListeningOutboxTest,com.vysp3r.anthology.features.media.DownloadResumeTest,com.vysp3r.anthology.features.media.PublicVideoSourceTest,com.vysp3r.anthology.MusicArtworkTest,com.vysp3r.anthology.MusicRangeSourceTest,com.vysp3r.anthology.local.LocalLibraryTest,com.vysp3r.anthology.local.LocalApiIntegrationTest,com.vysp3r.anthology.local.LocalIdentityMigrationTest,com.vysp3r.anthology.local.LocalClientStartupTest,com.vysp3r.anthology.local.MusicCatalogParserTest
```

Run `com.vysp3r.anthology.local.LocalClientStartupTest` alongside this suite for
the actual account-free launcher, Settings and offline playlist persistence
smoke check. It temporarily enables airplane mode and restores the previous
setting, so use a disposable emulator.

These tests create disposable test profiles. Prefer an emulator for test suites;
use the **Run** button for ordinary testing on your phone. Older tests describe
historical features and are not the current acceptance suite.

An optional Docker build is available from the clone root:

```sh
docker build -t glasshaven/compose-android-build:2026-11-jdk27 -f compose/Dockerfile .
sh compose/scripts/build.sh
```

The existing image name is retained for tooling compatibility. Docker is not
needed when building directly with Android Studio and the local SDK.

## Work on the code

| Location | Purpose |
| --- | --- |
| `compose/app/src/main/java/com/vysp3r/anthology/` | Compose UI, navigation, local library API and state |
| `compose/app/src/main/java/com/vysp3r/anthology/features/media/` | Music and video screens/players |
| `android/src/` | Public provider extraction, playback service, managed media storage, downloads and platform helpers |
| `android/argon2/` | Pinned native Argon2 implementation and JNI bridge |
| `compose/app/src/test/` and `android/unit/` | JVM tests |
| `compose/app/src/androidTest/` | Emulator/device tests |

Create a branch, edit, build/test, then commit and push normally:

```sh
git switch -c my-change
git add <files-you-changed>
git commit -m "Describe the change"
git push -u origin my-change
```

Open a pull request on [GitHub](https://github.com/anthology-app/android/pulls).
GitHub Actions runs the release policy tests and builds the app without release
credentials on pull requests and main. See [release maintenance](docs/releasing.md)
for the separate tag and signing workflow.

The signing key, publishing token, local SDK paths, caches and generated APKs
are excluded from Git. Do not create another release signing identity.

The release validator checks each native library's ELF class and machine against
its APK ABI, then enforces 16 KiB LOAD alignment for ARM64/x86_64 and 4 KiB for
ARMv7, including offset/address congruence. Android's [16 KiB compatibility
requirements](https://developer.android.com/guide/practices/page-sizes) apply to
64-bit devices; the [NDK build-system guidance](https://android.googlesource.com/platform/ndk/+/master/docs/BuildSystemMaintainers.md)
retains 4 KiB pages for 32-bit ABIs. The APK still passes `zipalign -c -P 16`.
A 32-bit ELF placed in an ARM64 or x86_64 directory is rejected, rather than
bypassing the 64-bit alignment check.

## Validating the local client

Run the debug build, JVM tests and lint command above, followed by the focused
media instrumentation suite on a disposable emulator. `SessionRevocationTest`
now covers account-free startup, preservation of existing local keys/preferences,
and invalidation after an explicit local storage reset. It does not test server
sessions. Verify that a fresh install opens both tabs without credentials and
that library changes survive a restart and remain available in airplane mode.
Verify music continues while browsing Videos and pauses when a video starts.

Provider checks are separate from offline regression acceptance. Successful
fixture tests do not establish that current public YouTube content can be
extracted. Record any live search/playback/download validation and its limitations
separately. Provider errors must leave the local library and existing downloads
intact.

The Android public-provider layer pins NewPipe Extractor `v0.27.1`. It runs in
the app process and supplies anonymous YouTube/YouTube Music search, public
channel/playlist browsing, stream resolution and player deciphering. Android
does not run Desktop's Python/Deno helper processes. The extractor repository
is restricted to its dependency groups in Gradle; NIO desugaring supports the
existing minimum Android version. Third-party notices and the GPLv3 license
text are bundled under `app/src/main/assets/licenses/`.

Run the optional live provider smoke check explicitly on a disposable emulator:

```sh
cd compose
env JAVA_HOME=/usr/lib/jvm/java-27-openjdk ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.vysp3r.anthology.local.LivePublicProviderTest,com.vysp3r.anthology.local.LiveNativePlaybackTest -Pandroid.testInstrumentationRunnerArguments.liveProvider=true
```

These checks contact public YouTube endpoints for Video/Music searches and
artist/album/playlist browsing. They resolve public recordings, verify media
bytes, decode music and video through the native players, download one short
audio file completely and play that download with local-only playback enabled.
It requires internet and fails if extraction or media access is unavailable.
It never loads a Google account, browser cookies, or Anthology credentials.
Resolved media URLs, headers and generated DASH manifests stay in bounded
process memory. Download revisions use media identity, representation, byte
length and upstream modification time, allowing signed URLs to expire without
mistaking a different representation for resumable bytes.

`public/icon.svg` is copied unchanged from Anthology Desktop's scalable icon.
Android launcher densities, adaptive foreground and TV banner use that artwork;
the themed launcher uses Desktop's symbolic variant. Keep the original visual
identity when regenerating Android assets. After installing librsvg, run
`python3 compose/scripts/sync-icons.py` from the repository root to render the
checked-in SVG sources; regular Android builds use the tracked PNGs.

Use `-feature -HardwareDecoder` with the headless SwiftShader emulator to avoid
the API 37 goldfish hardware H.264 decoder failure observed during validation.
The media-suite emulator script includes this setting. See the
[account-free startup profile capture](compose/baselineprofile/CAPTURE.md)
for the current profile and its coverage.

## Shared library schema and sync

The sibling Desktop repository owns the versioned schema and semantic sync SQL.
Android consumes the checked-in files in
`compose/app/src/main/assets/shared/`; it does not define a second portable
schema. `manifest.json` hashes the SQL, per-statement JSON assets, model allowlist,
and protocol fixtures. Android-only `android_*` tables hold presentation metadata,
operation receipts, migration aliases, and local playback report deduplication.
No portable preferences have been approved; all settings remain device-local.

After changing Desktop's schema/generator, update the Android vendor copy and
verify both repositories together:

```sh
python3 compose/scripts/sync-shared-schema.py --desktop ../Anthology
python3 compose/scripts/sync-shared-schema.py --check --desktop ../Anthology
```

Ordinary Android builds run `verifySharedSchema` before `preBuild` and need only
Python 3 with SQLite JSON support, not the sibling checkout. The check rejects
modified assets, unsupported versions, invalid SQL/relationships, and overlap
between portable/device-specific table allowlists. Protocol and conflict rules
are documented in Desktop's shared protocol documentation and tested using the
same generated SQL on both platforms.

`LibraryDatabase` bundles Requery's SQLite 3.50.4 build on every supported
Android version. Android 11's system SQLite lacks Desktop's required RETURNING
support. The bundled version supports SQLite JSON, window functions, partial
indexes, foreign keys, UPSERT, and RETURNING on API 30 and newer. The packaged arm64/x86_64 native libraries
have verified 16 KiB ELF load-segment alignment; this is not a physical 16 KiB
device test. `anthology_fold` uses Android ICU Unicode
casefolding, including multi-character folds such as `Straße` → `strasse`;
synchronization SQL itself does not require this search helper. Installation
checks JSON/custom-function support before migration.

The v1→9 migration is enclosed in SQLiteOpenHelper's transaction. It renames the
original JSON tables to `android_legacy_*`, creates the actual Desktop schema,
imports media/creator natural identities, mode-specific relationships, playlists
and their occurrence IDs, history counts, and positions, copies settings/queues
and receipts, and checks foreign keys before committing. It never opens another
profile's library or edits download files/keys. The database filename remains
derived from the existing local profile identity. Canonical playlist UUIDs use
local aliases for old download-plan/receipt references. Failed migrations roll
back the renames and import together. Retained source tables are a recovery artifact and are excluded from sync.
Explicit history clears/removals and progress resets also purge matching legacy
activity so recovery data cannot retain activity the user deliberately removed. Schema 9 requires the current app; downgrade
opening is rejected instead of wiping data.

`LibrarySyncStore` wraps the shared SQL in the same local mutation transaction.
Local operations receive actor/counter identities, causal contexts and Lamport
versions. Outbound operations, incoming changes, acknowledgements and cursors are
durable. Incoming batches validate completely and commit atomically; reused
operation IDs/counters with different contents fail. Repeated identical delivery
has no additional effect. Host restoration resets the pull cursor and acknowledgements and replays every
retained origin, retaining operation identities for an idempotent merge. Paired
replicas are trusted to edit the shared library and relay retained operations;
actor IDs describe provenance, while device bearer credentials authenticate
connections. Normal incoming operations are acknowledged locally and do not echo.
During multi-batch catch-up, operations, winners, deletion barriers, and the pull
cursor are committed durably after every response; physical library views are
projected only when the host tail is complete. A crash resumes at the committed
cursor without exposing stale activity before a later clear. Outbound clear/reset
and playlist deletion barriers drain before older ordinary edits.

Android uses WorkManager with connected-network constraints, bounded batches,
backoff, a periodic 15-minute opportunity, and immediate coalesced scheduling on
app open/relevant edits. Manual Sync now uses the same bounded client. Local
network permission is requested only from enabled sync flows. QR/text pairing
supplies the desktop address; the phone does not scan for nearby desktops. The phone
never runs a server or a sync foreground service. Credentials are stored through
Android Keystore-backed encryption and certificate pinning persists across
address changes. Logs exclude tokens, pairing secrets, payloads and history.

To run the new fixtures in a disposable emulator in addition to the required
build/test/lint commands:

```sh
cd compose
env JAVA_HOME=/usr/lib/jvm/java-27-openjdk ./gradlew :app:assembleDebugAndroidTest
env JAVA_HOME=/usr/lib/jvm/java-27-openjdk ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.vysp3r.anthology.local.SharedLibraryMigrationTest,com.vysp3r.anthology.local.SharedLibrarySyncTest
```

The migration tests build real v1 databases and prove rollback/retry, record and
count preservation, duplicate occurrences, local queue/settings/receipt retention,
and stable ownership/download data. Shared-engine fixtures cover populated merge,
retry deduplication, independent local changes, atomic invalid batches, stale
history clears, backward seeking, rewatches, resets, duplicate playlist entries,
and excluding device-specific state. Existing LocalLibrary/media tests remain
part of acceptance. Use synthetic hosts/libraries; live-provider checks remain
optional. Pairing/revocation/certificate and Settings UI tests run in their own
sync instrumentation classes. Physical camera, screen-reader, TV remote, VPN,
battery-policy and real multi-device network checks still require hands-on use.


The 2026-11-05 sync implementation was checked with the required debug build,
JVM tests and lint, plus the 71-test focused media suite on a wiped disposable
API 37 emulator. The new migration/shared-sync suite passed 20 tests, including
multi-batch catch-up interrupted by a restart. Separate five-test security/UI
checks covered Keystore credentials, disabled scheduling/discovery, light/dark
Settings and keyboard/manual pairing in the TV layout. A synthetic local HTTPS
host test exercised the compiled Desktop host and Android client together,
including initial merge, a lost response, duplicate retry, history/playback
progress, duplicate entries, and device revocation. These are offline/local
fixture results, not live-provider or physical-device certification.


## Discovery, portable backups and playback parity

Discover stays inside each media tab. Recommendations use local likes, listening,
follows and saved collections. Public requests carry public seed identities;
recommendation feedback remains local/shared-library data. Bounded candidate
metadata survives provider failures and app restarts. Reset recommendations clears
both modes' feedback and candidate caches, with generations rejecting stale writes.
History pause and explicit history/progress removal still apply to recent shelves.

Local library and playlist search runs on-device, separately from provider search.
Playlist rename and Move earlier/later actions retain occurrence IDs, including
duplicates. Saved upstream mirrors are read-only. Refresh replaces a mirror only
after a complete safe snapshot; removing a mirror retains downloaded media.
Channel tabs come from the extractor. The pinned extractor exposes its default
Newest order; it does not expose Popular or Oldest sort filters.

Settings includes document-picker export/import of Desktop's `anthology-library`
v1 JSON. Imports validate the whole document before an additive transaction.
Existing data/preferences win. Credentials, pairing, stream URLs, device download
ownership, destinations, media files and recommendation caches are excluded.
History/positions are optional on export. Supported preferences map to device-local
settings, never preference sync. Desktop-only settings and 4320p download limits
validate but do not apply on Android. Import never grants community-service consent.

Music speed and upcoming preloading (0–5 songs) are device preferences. Separate
remember-item and remember-queue switches filter encrypted restart state without
editing the active queue. Video autoplay is off by default and starts only after
explicit queue/repeat handling. SponsorBlock and public dislike estimates are also
off by default; their settings explain the external requests. Storyboard previews
are optional and activate after pointer hover or directional focus. Wide watch
layouts offer remembered theater mode; phones retain their single-column layout.

Ongoing live playback uses public adaptive HLS/DASH, without fixed-length/static
DASH assumptions. Seeking depends on the live window, quality uses adaptive track
limits, and bounded reconnection re-resolves expired sources. Ongoing fragments
cannot be downloaded as recordings; completed recordings use the ordinary path.
Caption track identities survive metadata refresh and support manual/automatic
language labels, captions off, and normal/fullscreen session ownership.

Additional synthetic acceptance classes (run with the same Gradle wrapper and
disposable emulator described above):

```sh
./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.vysp3r.anthology.local.LibraryParityTest,com.vysp3r.anthology.features.media.DiscoveryTest,com.vysp3r.anthology.features.media.ParityNavigationTest,com.vysp3r.anthology.features.media.MediaScreenParityRegressionTest,com.vysp3r.anthology.features.media.ParityLibraryUiTest,com.vysp3r.anthology.features.media.ParityPreferencesTest,com.vysp3r.anthology.features.media.PlaybackParityTest,com.vysp3r.anthology.features.media.WideWatchLayoutTest,com.vysp3r.anthology.features.media.VideoAutoplayParityTest
```

Ongoing live verification is separate from fixtures and recorded-media checks:

```sh
./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.vysp3r.anthology.local.LiveStreamPlaybackTest -Pandroid.testInstrumentationRunnerArguments.liveProvider=true -Pandroid.testInstrumentationRunnerArguments.liveMediaId=PUBLIC_11_CHARACTER_ID
```

Choose a currently public ongoing stream. An ended/unavailable sample is a failed
live check, not evidence about the adaptive playback path. A successful check must
extract an ongoing source and render a native frame, then exercise live quality,
live-edge and source renewal. Physical TV remotes, screen readers and real-device
battery/network behavior still need hands-on checks.


Parity validation on 2026-11-05 passed the required debug build, all 84 JVM tests
and lint (0 errors, 158 warnings). A combined 120-test disposable API 37 emulator
run passed the current focused media suite plus new library/discovery/links/player
fixtures and migration/shared-sync/security checks. An additional wide-watch test
passed tablet and TV theater transitions with real local media. Phone/tablet/TV
checks use Compose layout overrides and injected directional keys on a phone
system image; they are not physical Android TV or screen-reader certification.

Separate opt-in provider checks passed anonymous searches, artist/album/playlist
browsing, native recorded video with a rendered frame, music playback, a complete
short audio download and offline replay. Manual and automatic captions both
resolved through refreshed public metadata. The ongoing NASA sample
`M3HKLzjvKPc` passed actual frame rendering, dynamic live detection, adaptive quality,
live-edge seeking and source renewal. The earlier `jfKfPfyJRdk` sample was
unavailable. The first NASA render check exposed a test-clock/surface mounting
issue; the corrected probe mounts the surface and retains the frame assertion.
These checks verify the sampled public content, not every upstream video or
community-service availability. Community parsers/failure isolation have fixture
coverage; physical storage-picker grants, removable media, real-device battery
policies, screen readers and multi-device LAN/VPN behavior still need hands-on use.

Four additional natural-completion autoplay fixtures passed: explicit queue order,
repeat/disabled/local-only gates, unique feedback-filtered additions, a bounded
empty lookup and rejection of stale responses after an explicit selection. The
final required build, 84 JVM tests and lint passed again after these checks.


## Large-history sync continuation

Successful bounded sessions now queue an immediate durable successor when more
work remains, including when the session time budget ends after committed pages.
Only zero-progress network failures use bounded exponential retry. Manual Sync
now replaces a pending backoff and requests a transfer without the automatic
battery/storage/validated-internet constraints, supporting LAN/VPN-only access.
Automatic transfers retain those constraints. Explicit disabling, certificate
verification and history/progress consent are unchanged.

Settings shows received batch counts and scheduling/error state. Its desktop-tail
message represents incoming pages, separately from outgoing operations and final
acknowledgements. Physical library views still wait for the host tail so a late
history clear cannot expose older history during catch-up.

Run `com.vysp3r.anthology.sync.SyncSchedulingTest` and
`com.vysp3r.anthology.local.SyncCatchupTest` with the instrumentation command above.
The scale fixture creates 5,000 real plays across 2,500 media records: 17,502
operations over 137 pages, exceeding the earlier 72-page retry window. It restarts
after each 12-page boundary, keeps local edits, applies a late history clear and
settles the final acknowledgement. Its initial measured emulator run passed in
9.288 seconds; that fixture timing is not a claim about real LAN transfer speed.

## Desktop parity and regression tests

Android 0.5.0 used device database version 10 with shared schema 9 and sync
protocol 1. Its transactional local upgrade added per-section media types and
subscription cache/checkpoint tables. Older Android versions cannot open the
upgraded database; export a portable backup before testing a downgrade.

Subscriptions have a durable bounded archive, provider continuation checkpoints,
15-minute refresh pacing and bounded retries. Browsing retains up to 2,000 loaded
rows separately from cache eviction. Popular and Oldest channel sorts are offered
only when the public provider supplies the matching chips. Known restricted
browse results are filtered; unavailable playlist occurrences retain their identities.

Video playlists can be kept downloaded on Wi-Fi, paused, resumed and refreshed.
Plans and destinations stay on this device, and independent/shared downloads
survive plan removal. Video recommendations stay outside the explicit queue;
autoplay has a five-second cancellable countdown and Video offers Play next.
A floating in-app player retains the same video session during browsing and
expands back into the watch view. System PiP remains a separate presentation.

DeArrow titles/thumbnails and additional SponsorBlock categories/highlight jumps
are optional and off by default. They never overwrite canonical library metadata
or import external-service consent from a backup. Music is not rebranded.

Settings exposes image/metadata cache counts and clearing. Recorded video can
buffer up to five minutes subject to a 32 MiB sample target and a 256 MiB
temporary disk cache; high-bitrate streams reach byte limits earlier. Live sources,
captions and manifests bypass disk caching. Cache keys omit stream URLs, and
interrupted-process cache directories are reclaimed. Saved downloads are separate.

Sync uses QR/text/manual-address pairing and no longer scans for nearby desktops.
Outgoing catalog metadata is restricted to portable references or consented
activity, with fresh host-consent negotiation at each session start.

Additional synthetic regression suites:

```sh
./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.vysp3r.anthology.local.LibraryProviderParityTest,com.vysp3r.anthology.local.SyncMetadataPrivacyTest,com.vysp3r.anthology.features.media.CommunityParityTest,com.vysp3r.anthology.local.CommunityBackupTest,com.vysp3r.anthology.features.media.VideoPlaylistDownloadsTest,com.vysp3r.anthology.features.media.VideoAutoplayParityTest,com.vysp3r.anthology.features.media.FloatingVideoPlayerTest,com.vysp3r.anthology.features.media.VideoPlaybackBufferTest,com.vysp3r.anthology.sync.SyncSchedulingTest
```

These are offline/synthetic fixtures, not verification of current public-provider
availability or physical TV, screen-reader, removable-storage, or LAN/VPN behavior.

The final supported-toolchain build used JDK 27 with SDK 37.2, Build-Tools
37.0.0 and the pinned NDK. Debug assembly, instrumentation packaging, all 89 JVM
tests and lint passed (0 errors, 164 warnings). A disposable API 37 emulator
passed 178 synthetic checks: 176 combined media, library, parity, migration,
privacy, PiP/layout and large-sync fixtures, plus two real local HTTPS
Desktop-fixture interoperability checks. The fixture host used temporary
libraries, identities and credentials, with history enabled and disabled in
separate runs. These counts do not include live-provider checks.

The local Gradle daemon criteria file selected JDK 25. It and the existing
Gradle-property edits were preserved; the JDK 27 checks used an isolated source
copy without that device-local criteria file.

Opt-in channel sorting and subscription continuation verification:

```sh
./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.vysp3r.anthology.local.LiveChannelProviderTest -Pandroid.testInstrumentationRunnerArguments.liveProvider=true
```

Separate opt-in live-provider verification passed four checks: public Video/Music
searches and artist/album/playlist browsing; actual native recorded-video frame
rendering and music playback; a complete short audio download with offline replay;
and Newest/Popular/Oldest channel ordering, each supplied continuation, and older
subscription-upload paging. A public CDN redirect was handled through the
application's allowlisted range/redirect source, retaining exact byte-range
validation. These checks cover sampled public content, not universal provider or
community-service availability. Community parsing, consent and presentation have
synthetic coverage; physical TV remotes, screen readers, removable storage and
real-device battery/network behavior remain hands-on checks.


## Watch, search and playback updates

Device database version 11 added a local search history table. Version 12 adds
a local library pins table. Shared schema 9 and sync protocol 1 are unchanged.

Music and Videos keep separate recent searches. Suggestions match recent
queries, liked items and playlist titles and entries. **Settings → Search**
lets you pause or clear search history. The optional live suggestion setting
sends partial terms to YouTube while editing the search field. Search activity
and its settings stay outside sync and portable backups.

The watch page can browse public top comments and display available caption tracks.
**Pause playback history** in Settings freezes new local play and position
recording. Existing activity stays in the library, and history and progress
sharing remain separate choices.

Library search runs on the device and includes liked media, playback history,
saved playlists and their entries, and downloads for the current tab. It does
not add terms to public search history. Pin saved playlists, followed artists,
and subscribed channels from their actions. Pins open from the tab header and
are device-local.

**Offline** can play the selected saved copy and filter downloads by job state.
Video downloads and Video playlist plans can store audio only. Download covers
are saved with managed media, and ordinary video playback can skip an unreadable
download. Music autoplay retains its starting track, recycles eligible songs
when it runs out of suggestions, and trims played suggestions as the queue grows.
The mini-player follows the last medium played and disappears when that medium
finishes with no successor.
