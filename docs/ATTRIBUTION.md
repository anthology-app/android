# Asset attribution

- Anthology uses the [Desktop icon artwork](https://github.com/anthology-app/desktop/blob/main/docs/ATTRIBUTION.md). The [scalable](../public/icon.svg) and [symbolic](../public/icon-symbolic.svg) files supply the Android launcher, themed icon and TV graphics. Run [sync-icons.py](../compose/scripts/sync-icons.py) with librsvg to regenerate the PNGs.
- The [Obtainium badge](../assets/badge_obtainium.png) comes from [Obtainium](https://github.com/ImranR98/Obtainium). The [installation guide](https://github.com/anthology-app/android/wiki/Installation) links to the Android repository.

## Screenshots

The [README](../README.md) shows the Android phone layout at 1080 × 2340. An isolated emulator uses a demo library with staged likes, queues and playback positions. The player previews use no audio.

| Screenshots | Featured media |
| --- | --- |
| [Videos](screenshots/phone-blender-studio.png) and [video playback](screenshots/phone-spring.png) | [Spring](https://www.youtube.com/watch?v=WhWc3b3KhnY) and [Sprite Fright](https://www.youtube.com/watch?v=_cMxraX_5RE) by Blender Studio. The paused video preview uses the Spring thumbnail, credited to Blender Animation Studio under [CC BY 4.0](https://studio.blender.org/projects/spring/pages/about/). |
| [Music library](screenshots/phone-liked-songs.png) and [music player](screenshots/phone-tycho.png) | Tycho’s *A Walk* from [Dive](https://tycho.bandcamp.com/album/dive) and the selections in the [Desktop gallery](https://github.com/anthology-app/desktop#readme). Album artwork and track metadata come from the public Apple Music catalog. |

Other thumbnails and cover art belong to their respective creators. The [test media](../compose/app/src/androidTest/assets/media/README.md) used for decoder tests is separate from this gallery.
