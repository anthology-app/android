package com.vysp3r.anthology.features.media

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.delay
import com.vysp3r.anthology.MusicPlaybackService
import com.vysp3r.anthology.NativeSecurity
import org.json.JSONArray
import org.json.JSONObject

/** UI projections use the existing service queue; this class never decodes or keeps a second queue. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MusicServiceController(private val context: Context, private val profileId: String) {
    private fun owner() {
        check(NativeSecurity.localOwner(context)?.optString("profileId") == profileId) { "Reopen your local library to start playback." }
    }
    fun snapshot(): JSONObject? = MusicPlaybackService.instance?.snapshot()?.takeIf { it.optString("profileId") == profileId }
    suspend fun play(items: List<MediaEntry>, index: Int, deviceId: String, paused: Boolean = false, position: Double = 0.0, localOnly: Boolean = false) {
        require(index in items.indices)
        start(deviceId, paused, position, localOnly) { MusicAutoplay.playbackQueue(items) to index }
    }

    // Resolve the clicked occurrence while writing the queue. Keep the pending
    // handoff cancellable through filtering, even when rows span many pages.
    internal suspend fun playVisible(rows: List<MediaEntry>, selected: MediaEntry, deviceId: String, localOnly: Boolean) {
        start(deviceId, false, MediaDocuments.resumeSeconds(selected).toDouble(), localOnly) {
            var index = -1
            val key = selected.occurrenceIdentity
            val playable = rows.asSequence().filter { it.playable }.onEachIndexed { i, row ->
                if (index < 0 && row.occurrenceIdentity == key) index = i
            }
            val queue = MusicAutoplay.playbackQueue(playable.asIterable())
            if (index < 0) MusicAutoplay.playbackQueue(listOf(selected)) to 0 else queue to index
        }
    }

    private suspend fun start(deviceId: String, paused: Boolean, position: Double, localOnly: Boolean,
        build: () -> Pair<JSONArray, Int>) {
        val requestedAt=android.os.SystemClock.elapsedRealtime()
        owner()
        require(deviceId.matches(Regex("[A-Za-z0-9_.:-]{16,128}"))) { "Existing media identity must be migrated before playback." }
        val ticket = if (paused) null else {
            PlaybackHandoff.cancelMusic()
            PlaybackHandoff.beginMusic()
        }
        try {
            val (array, index) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { build() }
            owner()
            if (ticket != null && !PlaybackHandoff.current(ticket)) return
            if (MusicPlaybackService.instance == null) {
                context.startService(Intent(context, MusicPlaybackService::class.java))
                repeat(20) { if (MusicPlaybackService.instance == null) delay(50) }
            }
            owner()
            if (ticket != null && !PlaybackHandoff.current(ticket)) return
            val service = MusicPlaybackService.instance ?: error("Music service did not start.")
            // A slow restore must not replace a user selection made during startup.
            if (paused && (PlaybackHandoff.musicPending || service.snapshot().optBoolean("playWhenReady"))) return
            service.load(JSONObject().put("items", array).put("index", index).put("deviceId", deviceId)
                .put("background", true).put("quality", "auto").put("paused", paused).put("position", position.coerceAtLeast(0.0)).put("localOnly", localOnly),requestedAt=requestedAt)
            service.command(JSONObject().put("action", "volume").put("value", 1.0))
        } catch (failure: Throwable) {
            if (ticket != null && PlaybackHandoff.current(ticket)) PlaybackHandoff.finishMusic()
            throw failure
        }
    }
    fun command(action: String, fields: JSONObject = JSONObject()) {
        owner()
        if (action == "pause" || action == "stop") PlaybackHandoff.pause()
        val service = MusicPlaybackService.instance ?: return
        check(service.snapshot().optString("profileId") == profileId)
        service.command(fields.put("action", action))
    }
    fun visible(value: Boolean) { if (snapshot() != null) MusicPlaybackService.instance?.visibility(value) }
}
