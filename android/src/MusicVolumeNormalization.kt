package com.vysp3r.anthology

import android.media.audiofx.AudioEffect
import android.media.audiofx.DynamicsProcessing
import android.os.Build
import androidx.annotation.RequiresApi

/** Balance perceived loudness with the device's session-local compressor and limiter. */
internal object MusicVolumeNormalization {
    val supported get() = Build.VERSION.SDK_INT >= 28

    fun attach(audioSession: Int): AudioEffect? =
        if (Build.VERSION.SDK_INT >= 28 && audioSession > 0) attachDynamicsProcessing(audioSession) else null

    @RequiresApi(28)
    private fun attachDynamicsProcessing(audioSession: Int): AudioEffect? {
        var effect: DynamicsProcessing? = null
        return try {
            val config = DynamicsProcessing.Config.Builder(DynamicsProcessing.VARIANT_FAVOR_TIME_RESOLUTION,
                2, false, 0, true, 1, false, 0, true)
                .setLimiterAllChannelsTo(DynamicsProcessing.Limiter(true, true, 0, 1f, 100f, 10f, -1.5f, 0f))
                .build()
            effect = DynamicsProcessing(0, audioSession, config)
            effect.setMbcBandAllChannelsTo(0, DynamicsProcessing.MbcBand(true, 20_000f, 30f, 400f, 3f,
                -20f, 6f, -70f, 1f, 0f, 5f))
            check(effect.setEnabled(true) == AudioEffect.SUCCESS)
            effect
        } catch (_: RuntimeException) {
            effect?.release()
            null
        }
    }
}
