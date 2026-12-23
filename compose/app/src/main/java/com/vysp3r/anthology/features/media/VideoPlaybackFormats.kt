package com.vysp3r.anthology.features.media

import android.media.MediaCodecList
import org.json.JSONObject

internal class VideoPlaybackFormats(formats: List<JSONObject>, live: Boolean) {
    val audio = formats.filter {
        it.optBoolean("hasAudio") && !it.optBoolean("hasVideo") && it.optBoolean("dashCapable")
    }.maxByOrNull { it.optLong("bitrate") }

    val videos = formats.filter {
        it.optBoolean("hasVideo") && if (live) it.optBoolean("isLive")
        else !it.optBoolean("isLive") && (it.optBoolean("hasAudio") || it.optBoolean("dashCapable") && audio != null)
    }.sortedWith(compareByDescending<JSONObject> { it.optInt("height") }
        .thenByDescending { it.optBoolean("hasAudio") }
        .thenByDescending { it.optString("codecs").startsWith("avc1") })

    fun select(itag: Int?, preferredHeight: Int, automaticCap: Int): JSONObject? {
        if (itag != null) videos.firstOrNull { it.optInt("itag") == itag }?.let { return it }
        if (preferredHeight > 0) return videos.minByOrNull { kotlin.math.abs(it.optInt("height") - preferredHeight) }
        return videos.firstOrNull { it.optInt("height") <= automaticCap } ?: videos.lastOrNull()
    }

    companion object {
        private val decoders by lazy { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filterNot { it.isEncoder } }
        private val capabilities = java.util.concurrent.ConcurrentHashMap<String, List<android.media.MediaCodecInfo.CodecCapabilities>>()

        fun canDecode(format: JSONObject): Boolean {
            if (format.optBoolean("isLive")) return true
            val video = format.optBoolean("hasVideo")
            val codec = format.optString("codecs").lowercase()
            val mime = when {
                video && ("avc1" in codec || "avc3" in codec) -> "video/avc"
                video && ("vp09" in codec || "vp9" in codec) -> "video/x-vnd.on2.vp9"
                video && "av01" in codec -> "video/av01"
                video && ("hev1" in codec || "hvc1" in codec) -> "video/hevc"
                !video && "mp4a" in codec -> "audio/mp4a-latm"
                !video && "opus" in codec -> "audio/opus"
                else -> return false
            }
            val width = format.optInt("width")
            val height = format.optInt("height")
            return capabilities.getOrPut(mime) {
                decoders.filter { it.supportedTypes.any { type -> type.equals(mime, true) } }
                    .mapNotNull { runCatching { it.getCapabilitiesForType(mime) }.getOrNull() }
            }.any { !video || width <= 0 || height <= 0 || it.videoCapabilities?.isSizeSupported(width, height) == true }
        }

        fun lowerHeight(available: List<JSONObject>, currentHeight: Int): Int? = available
            .firstOrNull { it.optInt("height") in 1 until currentHeight }?.optInt("height")
    }
}
