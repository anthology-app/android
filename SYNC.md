# Optional library sync

Anthology works without an account, a desktop computer, or sync. Your local
library and downloads remain available when offline. Sync is off until you enable
it in **Settings → Sync**.

Run Anthology Desktop on the same LAN or VPN and enable its sync host. Choose
**Pair a device** on Desktop, then scan the QR code or paste the pairing text in
Android's Sync settings. Compare the certificate fingerprint shown on
both screens before pairing. Pairing invitations expire after five minutes and
can be used once. Do not share the invitation or its pairing secret.

The desktop app must be running for transfers, including when it is kept in its
system tray. Android initiates every connection. When the host is unavailable,
your edits remain saved locally and transfer after it becomes reachable. Use
**Sync now** to retry immediately. Settings shows the last successful sync,
pending changes, and recovery guidance. During a desktop library transfer, the
progress bar shows updates received out of the current total. Uploads have a
separate progress bar based on how many updates Desktop has acknowledged. Older desktops
show activity and the received count while the total is unavailable. Supported
desktops show when this device last connected and when it confirmed sync completion.
If the pairing or app versions need attention, Android shows how to recover and
waits for that action before trying another automatic transfer.

The pairing QR/text code supplies the desktop's HTTPS address. You can
also enter that address manually for LAN or VPN access. After the desktop's address changes, update
the address of the existing pairing. Anthology still checks the pinned server
certificate. A certificate change requires a new verified pairing; no cleartext
or certificate bypass is offered. Android 17/API 37 and later may ask for local
network permission before pairing or sync. If permission is denied,
you can continue using the local library and allow it later in system settings.

Likes, follows/subscriptions, playlists, saved upstream playlists, and
recommendation feedback are portable. Video and Music stay separate. Duplicate
playlist occurrences keep independent identities. Downloaded files, download
plans and owners, active/saved playback queues, cache contents, filesystem paths,
and hardware/appearance preferences stay on each device.

Browsing results and identities used only by local queues, caches or unshared
activity are excluded from outgoing metadata. A portable library reference or
permitted activity authorizes the metadata it needs. Each transfer session checks
the desktop's current history/progress choices before sending activity or metadata
authorized only by that activity.

**Share history** and **Share playback progress** are separate choices, both off
by default. Enable the corresponding choice on both apps to share it. **Pause
playback history** stops new local plays and playback-position updates while
keeping existing activity. History sync merges play counts and activity from
paired devices. Periodic position reports update the current play. Clearing
history or removing a history
item propagates when history sharing is enabled. Resetting progress, watched
state changes, and progress removal propagate when progress sharing is enabled.
Old offline reports cannot undo a clear or a newer playback session/reset.
Receiving sync data updates library views and never starts, stops, or seeks the
player.

Recent searches and their privacy controls stay on this device and are excluded
from sync and portable backups.

Turning sync off cancels scheduled sync and active transfers. Your
library and saved pairing remain. **Forget pairing** removes the local
credentials without deleting library data. To immediately prevent an offline
phone from reconnecting, revoke it in Desktop's paired-device list. You can pair
again later and merge the existing libraries. Never expose the desktop port with
router forwarding or public hosting; the initial host is for LAN/VPN access.

On first launch with a legacy JSON library, Android upgrades it to the
shared desktop schema in a transaction. Existing data, play counts, queues,
settings, and receipts are preserved; downloads and device/profile ownership
are unchanged. Original tables are retained for recovery; explicit history/progress removals also purge matching retained activity. An older app cannot
open a library upgraded to a newer Android schema (shared schema 9/protocol 1). If migration fails, the original schema and
rows remain intact and opening can be retried after repairing storage/input.

See [development instructions](DEVELOPMENT.md#shared-library-schema-and-sync)
for schema maintenance, protocol fixtures, and test commands.

Synthetic settings previews: [light](docs/screenshots/sync-light.png) and [dark](docs/screenshots/sync-dark.png). Keyboard focus is visible in both.
