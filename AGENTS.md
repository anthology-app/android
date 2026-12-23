# Anthology Android contributor guide

This is the account-free, Music/Videos-only Android client. Keep separate tabs,
shared downloads/settings, and music playback across browsing; starting video
pauses music. Library data stays on-device, including edits while offline; public
media access goes directly to the upstream providers. Preserve Desktop's shared
icon artwork. The legacy online media/login APIs are retired. Do not restore
retired server services or introduce sign-in, cookies or telemetry. Optional
LAN/VPN sync connects to a verified Anthology Desktop host, stays disabled by
default, and leaves ordinary use account-free. Preserve its explicit pairing,
certificate checks, and separate history/progress sharing controls.
Distinguish offline fixture checks from verified live-provider access.

Open `compose/` in Android Studio. Keep the sibling `android/` platform sources.
See `DEVELOPMENT.md` for CachyOS/Linux setup. The supported native build host is
x86_64 Linux with JDK 27, SDK 37.2, Build-Tools 37.0.0 and NDK 30.0.16248370.
Use the Gradle wrapper and pinned dependencies; avoid unrelated upgrades.

The release identity is `com.vysp3r.anthology`; preserve its pinned certificate
and increasing versionName/versionCode. Debug builds use
`com.vysp3r.anthology.debug` and the label Anthology Dev. Never add release keys,
publishing tokens, real user data, local.properties or generated APKs to Git.
Keep signing material and R8 mappings private.

Run `:app:assembleDebug :app:testDebugUnitTest :app:lintDebug` for ordinary code
changes. Use the focused media instrumentation suite in `DEVELOPMENT.md` for
playback, navigation, storage or identity changes, with synthetic profiles in a
disposable emulator. The historical full-app suites are not current acceptance.

The Android repository is https://github.com/anthology-app/android. Review
changes through pull requests. Keep user instructions in the separate GitHub
Wiki and developer references in docs/. Follow docs/releasing.md. Only matching
version tags prepare release drafts. Leave publication to the maintainer.
Never move a published tag, replace published files or modify the sibling Desktop checkout.
