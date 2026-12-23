package com.vysp3r.anthology

import java.math.BigDecimal

/** Community values are presentation/session data. They never replace canonical library metadata. */
enum class SponsorMode { Off, Prompt, Auto }

data class SponsorSegment(val startMs: Long, val endMs: Long, val videoDurationMs: Long = 0,
    val category: String = "sponsor", val highlight: Boolean = false)

data class VideoBranding(val title: String? = null, val timestampSeconds: Double? = null) {
    fun thumbnailUrl(id: String): String? {
        val seconds = timestampSeconds ?: return null
        if (!id.matches(Regex("[A-Za-z0-9_-]{11}")) || !seconds.isFinite() || seconds < 0 || seconds >= 86400) return null
        return "https://dearrow-thumb.ajay.app/api/v1/getThumbnail?videoID=$id&time=${BigDecimal.valueOf(seconds).stripTrailingZeros().toPlainString()}"
    }
}

/** Pure policy used by the player and fixture checks, including overlapping skips and point highlights. */
object PublicCommunityPolicy {
    val extraCategories = linkedMapOf("selfpromo" to "Self-promotion", "interaction" to "Subscribe and like reminders",
        "intro" to "Intros", "outro" to "Outros", "preview" to "Previews and recaps", "hook" to "Hooks and teasers",
        "filler" to "Filler and tangents", "music_offtopic" to "Non-music sections in music videos")
    val categories: Set<String> = setOf("sponsor") + extraCategories.keys

    fun matchesDuration(segment: SponsorSegment, durationMs: Long) = durationMs <= 0 ||
        (segment.endMs <= durationMs && (segment.videoDurationMs <= 0 || kotlin.math.abs(segment.videoDurationMs - durationMs) <= 2000))

    fun skipTarget(segments: List<SponsorSegment>, positionMs: Long, durationMs: Long): Long {
        var target = positionMs
        repeat(segments.size.coerceAtMost(200)) {
            val previous = target
            for (segment in segments) if (!segment.highlight && segment.endMs > segment.startMs &&
                matchesDuration(segment, durationMs) && target in segment.startMs until segment.endMs) target = segment.endMs
            if (target == previous) return target
        }
        return target
    }

    fun highlightTarget(segments: List<SponsorSegment>, positionMs: Long, durationMs: Long): Long? = segments.asSequence()
        .filter { it.highlight && it.startMs >= 0 && it.startMs > positionMs + 1000 && matchesDuration(it, durationMs) }
        .map { it.startMs }.minOrNull()

    fun validThumbnailUrl(address: String): Boolean = address.length <= 4096 && Regex(
        "https://dearrow-thumb\\.ajay\\.app/api/v1/getThumbnail\\?videoID=[A-Za-z0-9_-]{11}&time=[0-9]+(?:\\.[0-9]+)?"
    ).matches(address) && address.substringAfterLast("time=").toDoubleOrNull()?.let { it.isFinite() && it in 0.0..<86400.0 } == true
}
