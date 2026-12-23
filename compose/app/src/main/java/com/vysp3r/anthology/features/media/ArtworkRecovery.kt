package com.vysp3r.anthology.features.media

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import com.vysp3r.anthology.api.NativeApiException

internal suspend fun loadArtworkWithRecovery(initial: String, fresh: suspend () -> String,
    load: suspend (String) -> ByteArray, wait: suspend () -> Unit = { delay(600) }): ByteArray? {
    var url = initial
    repeat(2) { attempt ->
        try {
            if (url.isBlank()) url = fresh()
            if (url.isBlank()) return null
            return load(url)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            val retryable = when (error) {
                is NativeApiException -> error.status in setOf(404, 408, 410, 425, 429) || error.status in 500..599
                is IOException -> true
                else -> false
            }
            if (attempt == 1 || !retryable) throw error
            wait()
            url = "" // Never retry an expired capability; mint a new session-bound link.
        }
    }
    return null
}

/** Stored likes/history may retain video/audio/track types; Music resolves their song cover. */
internal fun musicArtworkType(type: String, playable: Boolean): String? = when {
    type in setOf("artist", "album", "playlist") -> type
    type == "music-video" -> "music-video"
    playable -> "song"
    else -> null
}
