# Android playback, library and memory notes

These observations come from offline tests with synthetic profiles. They describe emulator behavior and do not establish physical device or live provider performance.

## Implementation

- Short non-TV portrait windows up to 400 × 540 dp use a separate Flip presentation. Settings can extend this to taller portrait phones below 600 dp. The two top tabs and More share a 48 dp row. More opens search, local search, filters, downloads, settings, playlist and bulk tools. The list remembers focus by section and occurrence. Right, held Select and visible action buttons open item actions. Music and video use reserved playback space, including across tabs. Up next keeps its list separate from Queue tools. The shared Compact player, watch page and vertically scrollable settings and download flows remain in use.
- The v1 reader validates the Desktop setting allowlist, independent history switches, normalization, per-mode kinds, feedback and optional recent collections. Export follows references and limits activity to history-enabled backups. Merge retains local settings and excludes community-service consent. Existing transactional write and post-commit preference boundaries remain. Settings distinguishes unsupported settings.
- SQL metadata and playlist reads page in groups of 128 under the library transaction. Order ties use stable identities. Music sections index the complete snapshot and resolve pages on demand. The presentation cache holds three pages of 64 rows. Explicit queues and restart filtering no longer take a 500-row prefix. The collection reader follows continuations to exhaustion and rejects repeated cursors and explicitly incomplete terminal pages. Generated autoplay and automatic downloads retain their separate policies.
- Recent uses destination, section and collection state. Settings offers separate Music and Video clear actions. Confirmation covers plays and positions. Shared history and progress filters remain independent.
- Restore maps the saved ordinal through availability filtering, retains occurrence keys and binds explicit copies to their manifest. Category changes and retry use the committed request. Back restores its category, query, collection filter and list. Followed artists and channels match folded local queries without linked recordings.

## Playlist downloads

A generation now journals the ordered distinct eligible media IDs, outcome per ID, snapshot fingerprint, unavailable count, round, offset, retry time and last turn in the existing encrypted device preferences. Duplicate occurrences share a representation within the same plan. Music, video, video audio-only, quality policy, device and independent ownership remain separate. The automatic limit is still 5,000 eligible entries before deduplication. It does not restrict playback. The worker asks for membership and availability without rebuilding the full Music library. Incomplete upstream refreshes leave the existing mirror and claims intact.

The worker persists the next scheduling decision before transfer by advancing the chosen plan's turn. It rotates after each member. A job has budgets of 20 preparation attempts, 20 reused Music verifications and 20 membership reads. Video resolves its selected formats before reuse. Both adaptive components must complete and the pair must exist. List failures and unresolved members get at most three attempts per pass, with 30 and 60 second minimum retry delays. JobScheduler, battery and unmetered network constraints can delay those retries. Stopping a job or losing the route leaves the interrupted member pending. Pause, replacement, removal and explicit refresh fence stale writers. A six-hour refresh can revisit terminal plans. A continuation skips them. A changed snapshot starts a new generation. A previous worker's Ready flag without an outcome journal requires a new check.

Playlist actions show verified, failed and unavailable counts. Retry after exhausted transfers keeps verified members. A plan with unavailable entries remains partial. Removing a claimed copy from Downloads invalidates that verification. A Ready state records the last successful verification of a snapshot. It cannot guarantee continuous access to removable storage or detect external file damage between checks.

## Playlist Undo

The shared sync SQL treats a deleted occurrence ID as permanently retired. The UI therefore stages the exact occurrence and adjacent IDs, hides it, and focuses Undo on directional layouts. **Undo** or Back reloads the current order without writing a deletion. **Done** commits the delete only if the playlist, occurrence, media and both neighbors still match in one transaction. There is no timeout. Closing the process before Done leaves the original intact. A concurrent change keeps the new order, and a missing playlist stays deleted. The action never edits the active queue or removes a file. Back from Rename also clears its target before Create can open.

## Cross-mode playback

- The controller validates the request and uses a cancellable selection while serializing the queue and waiting for service startup. Music keeps Video playing through local lookup, preparation and the initial seek. After audio focus is granted, it pauses the retained video before starting playback. Failed selection keeps the previous video and offers Retry. The service's sequence guard still rejects stale decoder callbacks.
- Video cancels a pending Music request. While Music owns playback, Video prepares paused to avoid taking focus during extraction or buffering. At STATE_READY the service yields its focus request, Media3 focus management is enabled and the player starts. Playback transfers mini-player ownership. Abandoned Music focus callbacks are ignored. Back or Cancel during a staged start cancels it. Once started, Back still docks the same engine. An explicit music pause or focus interruption also disarms a pending video. A later explicit pause clears transient resume intent.
- These are cross-mode transitions. A second selection in the same engine can still interrupt that engine. No second Music player or second retained video pipeline was introduced. Media3 readiness and MediaPlayer preparation do not guarantee a zero-millisecond audio transition.

## Late video failure

Ordinary playback excludes the manifest key of a saved video that fails in Media3. It tries another readable copy, then checks connectivity before requesting formats. A metered fallback asks before streaming. The failed keys survive Retry within this selection. A new selection can try a repaired file again. The fallback reuses position and playback session identity. A paused failure waits for Retry. Explicit saved selections stay bound to their manifest, including after failure. Saved-item artwork can use local covers and cached public artwork. The session does not request watch details or community overrides for explicit copies.

## Discover and disconnected use

- Music cards, their Play now actions, Play and Shuffle take the visible shelf order directly. Video shelf buttons create explicit queues. A single video card retains the ordinary single-item watch behavior. Radio starts with the chosen seed and filters repeats, hidden creators, dislikes and unavailable or live candidates. It can retain a playing seed and its prefix. Disconnected radio uses local shelf candidates with device copies. Cached metadata by itself does not make a song playable offline.
- Discover draws persisted and local candidates first. A disconnected visit skips provider refresh, and reconnect can bypass an earlier cooldown. Artwork, community presentation, duration probes, previews, online actions and subscription refresh respect disconnection. Production provider requests check the active route as well. Connectivity stays separate from local write access, sync settings and history controls.
- Empty disconnected sections offer playlist creation, downloads and the existing additive backup import. Offline use does not force a new preferred filter. The ordinary read-only mode still has its separate restrictions.

## Playback and queues

- Music and video Play next create a manual insertion for a previously played occurrence. Its playback key is new. The playlist entry and selected download stay attached. Moving an upcoming entry carries its existing playback key. Neither operation changes the active index. A promoted Music recommendation loses its autoplay classification. Video restoration preserves the playback key even when resolving a local manifest.
- Watch recommendations have item actions, and opening them cancels a pending countdown. Playback settings and the compact queue disclosure use a separate, lazy Up next page. Compact controls remain below the Media3 surface. The settings menu offers ten-second seeking for seekable recordings.
- Playback diagnostics show source and playback state on the device. Music reports recovery reasons and retry count. Video includes resolution when known, buffered seconds and a manual picture and sound reload. Display text comes from local labels. The app does not log or share a new playback report.
- Media3 can report playing while a recording's position has stopped. Two consecutive ten-second stationary samples permit one reload per selection. Paused, buffering, live and pending Music handoff states do not trigger this check. A picture freeze while audio and the clock advance requires manual reload. Music retains its existing preparation and progress timeouts. A reload is subject to the same explicit-copy and metered fallback checks.

## Optional services

SponsorBlock still defaults to off. On an existing opted-in device, the former sponsor default and any additional enabled categories initially map to Auto. Each category now supports Off, Prompt or Auto. Highlights are independent. Segment checks run separately from progress reporting. Matching markers join chapter ticks. Undo is available for 12 seconds while the same source remains loaded and suppresses another skip through that interval. If a skip ends the video, a queue advance closes that window. Live and downloaded pipelines skip segment lookup.

Show original and Use DeArrow apply to the selected video ID in the current presentation. Leaving the screen or changing DeArrow preferences clears that temporary choice. The library, queue, backups, sharing switches and service consent are unchanged.

## Memory and large libraries

- `LibraryRecords` resolves the set of relevant service IDs once per transaction. A cursor supplies the IDs and batches of 128 fetch their metadata. Signal rows share read-only payloads inside the snapshot. The catalog copies the top level before adding playlist membership. Presentation rows copy fields without a JSON text round trip. The full membership, activity and explicit order still grow with library size.
- `MediaScreen` retains the section index across position-only updates when its source array is unchanged. Incoming sync refreshes replace the cached document. Music skips the video watch index. Video avoids cloning rows it will immediately replace. The Music controller handles a row selection and its queue together on the worker dispatcher, inside the pending handoff. The service validates IDs, preserves insertion keys and copies the order on preparation only when dropping stale suggestions. Autoplay checks for an explicit successor before allocating a list. Queue normalization reuses its validators.
- `PlaylistDownloads` compresses documents of at least 8 KiB when smaller, inside the same authenticated encrypted preference. Both legacy plain JSON after decryption and compressed data are readable. The original 2 MiB limit applies before compression and while expanding. No member checkpoint is skipped. A previous Android build would not read a compressed plan. Portable archives are independent. Plan checkpoints still rewrite the aggregate document.
- `MediaMemoryBudget` treats Android low-RAM devices, memory classes up to 128 MiB and physical memory up to 2 GiB as constrained. Each cover or community cache has a 2 MiB budget and the Media3 sample target is 8 MiB. Other devices keep 8 MiB per cache and a 32 MiB sample target. Visible artwork, surfaces, decoder allocations, track preloads and disk caches are separate. No change to image resolution, quality selection, explicit copies or the number of music preloads.

## Scale measurements

Both constrained guests reported 2,012,048 KiB. The fixture uses 5,000 distinct rows each in media, likes, history and positions. All four scale cases passed. Measurements are elapsed milliseconds from one debug instrumentation process per build. The first column pair is the initial pass after seeding the database, followed by three more passes. These are local operation timings. The launcher is measured separately.

| Operation | First before / final | Repeat median before / final | Repeat maximum before / final |
| --- | --- | --- | --- |
| Library read | 3507.7 / 1594.1 | 645.2 / 336.3 | 693.9 / 765.2 |
| Section index and first row | 235.5 / 102.4 | 13.4 / 33.9 | 14.3 / 71.5 |
| Activity read | 1604.1 / 814.8 | 341.7 / 180.5 | 384.3 / 303.2 |
| Explicit queue | 474.9 / 340.9 | 240.6 / 151.0 | 310.9 / 213.9 |
| Raw queue JSON encoding | 52.7 / 382.4 | 29.9 / 67.7 | 48.4 / 158.2 |

Warm indexing and JSON encoding were slower, and the slowest repeat library read was also higher. Garbage collection, CPU scheduling and emulator startup load vary. The samples cannot establish a cause for these differences. The highest Java heap reading at the common measurement points was 171.6 MiB before and 63.1 MiB after. The corresponding highest sampled process PSS was 271.0 and 112.7 MiB. These include instrumentation and do not measure a continuous peak or retained live objects.

The queue encoded to 1,153,894 bytes in both runs. The additional final encrypted save submission took 309.3 ms and readback took 80.4 ms, preserving index 4999 and its key. Asynchronous preference submission does not measure the disk flush. Across 20 encrypted plan commits the median moved from 51.5 to 42.3 ms, maximum from 169.0 to 102.3 ms. The 60,276-byte plan with synthetic sequential IDs produced a 15,100-byte Base64 preference including the envelope. Real random IDs and large claim sets can differ substantially. Retained cache allocation for 48 synthetic 256 px square ARGB bitmaps was 8 MiB before and 2 MiB after. The constrained video target was selected. No sustained stream filled the target.

## Launch, input and playback observations

At 480 × 640 px, 320 dpi and normal text, the real offline launcher in the fresh synthetic guest displayed and focused Song 5000 after 1,943 ms in instrumentation. Activity recreation took 513 ms to the same assertion. This includes test synchronization. The separate activity manager starts measured 651, 507 and 506 ms cold and 29, 34 and 32 ms hot. The synthetic database supplies metadata. No 5,000-item download or playback was attempted. Database, preferences and cache directories occupied 20,664, 32 and 256 KiB in that launcher profile.

After 30 Down keys the selected row was Song 4970. The 62 frames had a 16 ms median and p95, 30 ms p99 and 29 reported deadline misses. Subtracting FrameDeadline from FrameCompleted gives 28 positive differences below 0.1 ms and one at 15.43 ms. The debug emulator does not certify scroll smoothness. Process PSS was 166.3 MiB before and 168.6 MiB after a synthetic RUNNING_CRITICAL trim request and another Down input. The same PID remained active. No immediate reduction was observed. This does not prove callback delivery, simulate a low-memory kill or establish sustained memory behavior.

The component screenshots at 204, 240, 320 and 320 dpi with 1.3× text show 8, 6, 4 and 3 complete songs with playback visible. The synthetic retained video took 697, 659, 614 and 793 ms respectively from opening through the first rendered frame, including mounting the watch surface. Video-ready process PSS was 154.3–173.1 MiB including the test harness. The focused local audio case logged 413 ms to source readiness, 709 ms to decoder readiness and 825 ms to first progress. Host audio was disabled.
