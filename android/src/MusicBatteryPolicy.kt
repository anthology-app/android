package com.vysp3r.anthology

/** No progress timer is needed for a stable paused player. Playback still samples at <=2s. */
object MusicBatteryPolicy {
    fun tickMillis(visible: Boolean, playWhenReady: Boolean, loading: Boolean, waiting: Boolean): Long? =
        when {
            waiting -> null // Connectivity callbacks and bounded recovery own reconnection.
            !playWhenReady && !loading -> null
            visible -> 1000L
            else -> 2000L
        }
    fun saveQueue(changed: Boolean, positionChanged: Boolean, playing: Boolean, elapsed: Long): Boolean =
        changed || positionChanged && (!playing || elapsed >= 30_000)
}
