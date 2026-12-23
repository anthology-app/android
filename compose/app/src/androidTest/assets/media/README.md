# Synthetic decoder fixtures

These four-second tones and solid-color frames contain no downloaded or personal
media. Android instrumentation decodes them from the real encrypted chunk store.
They are test APK assets only, never production assets. Encoder version is in
`encoder.txt`. Generated in an ephemeral standalone build container with Debian
`ffmpeg` 5.1.9-0+deb12u1 installed; ffmpeg is not an Android/runtime dependency.

```
ffmpeg -f lavfi -i sine=frequency=440:sample_rate=44100 -t 4 -c:a aac -b:a 32k audio.m4a
ffmpeg -f lavfi -i color=c=blue:s=160x90:r=10 -f lavfi -i sine=frequency=660:sample_rate=44100 -t 4 -c:v libx264 -pix_fmt yuv420p -preset ultrafast -c:a aac -b:a 32k -movflags +faststart muxed.mp4
ffmpeg -f lavfi -i color=c=green:s=160x90:r=10 -t 4 -an -c:v libx264 -pix_fmt yuv420p -preset ultrafast -movflags +dash+global_sidx video-dash.mp4
ffmpeg -f lavfi -i sine=frequency=880:sample_rate=44100 -t 4 -vn -c:a aac -b:a 32k -movflags +dash+global_sidx audio-dash.mp4
```

`ranges.json` records inclusive MP4 top-level `sidx` bounds. Initialization runs
from byte zero through the byte before `sidx`. Recompute these after regeneration:
read each unsigned big-endian 32-bit box size followed by its four-byte type,
advance by size, and locate `sidx`. Current video: initialization 0–775, index
776–827; audio: initialization 0–732, index 733–784. Files are not fake headers:
they contain AAC access units and H264 frames, with real fragmented MP4 indexes.

Passing these tests establishes emulator decoder behavior only. It does not prove
physical audio output, Android TV hardware codecs, background survival, Music
service queue handoff, or production relay behavior. Those require separate tests.

## Music startup comparison

`startup-aac.m4a` and `startup-opus.webm` are 120-second stereo tones. They are
instrumentation-only assets generated with the toolchain recorded in
`startup-encoder.txt`:

```sh
ffmpeg -f lavfi -i sine=frequency=440:sample_rate=48000 -t 120 -ac 2 -c:a aac -b:a 128k -movflags +faststart startup-aac.m4a
ffmpeg -f lavfi -i sine=frequency=660:sample_rate=48000 -t 120 -ac 2 -c:a libopus -b:a 96k startup-opus.webm
```

`MusicDecoderBenchmarkTest` compares platform MediaPlayer with the existing
pinned Media3 1.4.1 dependency, using the same exact-range source. Media3 uses
15/30-second min/max buffers, 500 ms startup and 1 second rebuffer thresholds.
Cold/prepared transport is 256 KiB/s plus 40 ms/request; the server-cache *model*
is 2 MiB/s plus 20 ms/request. Device-cache playback uses the actual managed store, which writes new media
and manifests as plaintext (encoding 0) and validates their size/digest. Legacy
encrypted entries remain readable, but are not created by this benchmark. Prepared means a 512 KiB opening was fetched before the timer.
Twenty repetitions rotate mode/player order; the first repetition also verifies
60-second seeks. Timings run from source opening to advancing player position,
exclude extraction/identity/network setup, and do not measure physical audio.
This does not benchmark live server-cache hits or production YouTube latency.
Set instrumentation `benchmarkRepeats` to 1–20 for an exploratory shorter run;
published median/p95 comparisons require all 20 samples per cell.
