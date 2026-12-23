package com.vysp3r.anthology.features.media

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vysp3r.anthology.MusicPlaybackService

/** Main-thread arbitration spans queue serialization, service startup and decoder preparation.
 * A new intent invalidates older work even if its service has not started yet. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal object PlaybackHandoff {
    private var pendingMusic by mutableStateOf<Any?>(null)
    val musicPending get() = pendingMusic != null

    fun beginMusic(): Any {
        NativeVideoSession.cancelPending()
        return Any().also { pendingMusic = it }
    }

    fun current(ticket: Any) = pendingMusic === ticket
    fun finishMusic() { pendingMusic = null }

    fun cancelMusic() {
        if (!musicPending) return
        finishMusic()
        MusicPlaybackService.instance?.cancelPreparation()
    }

    fun pause() {
        finishMusic()
        NativeVideoSession.cancelPending()
    }
}
