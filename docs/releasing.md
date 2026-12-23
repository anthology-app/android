# Release maintenance

Android versions come from [app/build.gradle.kts](../compose/app/build.gradle.kts). [Android CI](../.github/workflows/android.yml) checks pull requests, main, manual runs and version tags. A matching tag on a commit from main also requests approval to prepare a signed draft. Publication stays manual.

## Prepare and validate

1. Review user-visible changes. Update the [Wiki](https://github.com/anthology-app/android/wiki/Home), README and relevant developer guides.
2. Increase both `versionName` and `versionCode` beyond every distributed build. The initial version floor is 0.7.2 / 9. Keep `com.vysp3r.anthology` and the [pinned signing certificate](../compose/release-signing.sha256).
3. Run the [build and focused emulator checks](../DEVELOPMENT.md) with synthetic data. Report live provider tests separately. Test a clean install. When a previous GitHub release exists, also test an in-place upgrade from its APK and verify the library, playlists, downloaded files, settings and pairing survive.
4. Merge the reviewed pull request. Wait for [CI on main](https://github.com/anthology-app/android/actions/workflows/android.yml) to pass. Confirm the exact commit before tagging.

## Signing environment

Keep the `android-release` GitHub environment restricted to version tags with a required reviewer. Store the following secrets only in that environment on GitHub.

| Secret | Purpose |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | Base64 encoding of the existing PKCS#12 keystore with alias `anthology` |
| `ANDROID_KEYSTORE_PASSWORD` | Password for that existing keystore |
| `MAPPING_PASSPHRASE` | Independent high-entropy passphrase for encrypting the R8 mapping |

Preserve the original key and recovery material privately. Never generate a replacement for an upgrade, commit credentials, or place signing inputs in a build artifact. Pull requests, branch builds and manual runs have no signing step. Review the tag, workflow and signing code before approving the environment.

## Create a draft

From the verified main commit, substitute the new numeric version.

```sh
git tag -a vVERSION -m "Release Anthology VERSION"
git push origin vVERSION
```

The draft job verifies the tag and version, builds the minified APK, checks signing, native ABI alignment and the matching R8 map, then prepares a draft with generated notes. It verifies downloaded attachments against the signed files. A retry checks existing draft files, skips identical bytes and fails on mismatches or published releases.

Download the encrypted mapping from the Actions run before it expires. Decrypt it privately with GnuPG and archive it under the version and APK SHA-256. Keep the mapping out of public release assets.

## Review and publish

1. Open [GitHub Releases](https://github.com/anthology-app/android/releases) and review the draft. Check its tag and the universal APK, `.apk.sha256` and `.apk.json` files. Download all three to a clean directory. Run `sha256sum -c anthology-VERSION-android.apk.sha256` there. From the repository, run `python3 compose/scripts/release.py verify --apk /path/to/anthology-VERSION-android.apk` with ANDROID_HOME set. After the first GitHub release, append `--previous /path/to/previous.apk` using the preceding GitHub APK.
2. Replace generated notes with user-facing changes using [the template](../compose/releases/TEMPLATE.md). Include the [installation guide](https://github.com/anthology-app/android/wiki/Installation) in the release notes. Use the tag history for the first release and a comparison between GitHub tags afterward. Keep test logs in Actions.
3. After review, publish manually and confirm the stable release is marked Latest. Test the Obtainium entry. GitHub locks release assets on publication. Fix issues with a newer version and leave published tags and files in place.
