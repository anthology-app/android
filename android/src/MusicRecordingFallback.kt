package com.vysp3r.anthology

import java.io.IOException
import java.text.Normalizer
import java.util.Locale
import org.json.JSONObject

internal class PublicMusicAgeRestricted : IOException("No matching public recording is available for this age-restricted song.")

/** Alternate recordings are used for playback only. The queue and library keep the requested identity. */
internal object MusicRecordingFallback {
    private val mediaId = Regex("[A-Za-z0-9_-]{11}")
    private val creatorId = Regex("UC[A-Za-z0-9_-]{2,126}")
    private val presentationSuffix = Regex("""\s*[\[(](?:official\s+)?(?:audio|music\s+video|video|lyric\s+video|visuali[sz]er)[\])]\s*$""")
    private val words = Regex("""[\p{L}\p{M}\p{N}_]+""")
    private data class Alternate(val mediaId: String, val expiresAt: Long)
    private val alternates = object : LinkedHashMap<String, Alternate>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Alternate>?) = size > 64
    }

    data class Recording(val id: String, val title: String, val creators: Set<String>, val seconds: Double, val explicit: Boolean?) {
        fun matches(candidate: Recording): Boolean = candidate.id != id &&
            normalizeTitle(candidate.title) == normalizeTitle(title) && candidate.creators == creators &&
            durationMatches(seconds, candidate.seconds) &&
            (explicit == null || candidate.explicit == null || candidate.explicit == explicit)
    }

    fun read(item: JSONObject): Recording? {
        val id = item.optString("id")
        val title = item.optString("title").trim()
        val seconds = item.optDouble("durationSeconds")
        val artists = item.optJSONArray("artists")
        if (!mediaId.matches(id) || title.length !in 1..512 || normalizeTitle(title).isBlank() ||
            !seconds.isFinite() || seconds <= 0 || seconds > 86_400 || item.optBoolean("isLive") ||
            artists == null || artists.length() !in 1..8) return null
        val creators = (0 until artists.length()).map { index -> artists.optJSONObject(index)?.optString("id").orEmpty() }
        if (creators.any { !creatorId.matches(it) }) return null
        return Recording(id, title, creators.toSet(), seconds, item.opt("isExplicit") as? Boolean)
    }

    fun durationMatches(sourceSeconds: Double, candidateSeconds: Double): Boolean =
        sourceSeconds.isFinite() && sourceSeconds > 0 && candidateSeconds.isFinite() && candidateSeconds > 0 &&
            kotlin.math.abs(sourceSeconds - candidateSeconds) <= minOf(3.0, sourceSeconds * .02)

    @Synchronized fun remember(original: String, alternate: String) {
        alternates[original] = Alternate(alternate, System.nanoTime() + 86_400_000_000_000L)
    }

    @Synchronized fun verified(original: String, alternate: String): Boolean =
        alternates[original]?.let { it.mediaId == alternate && it.expiresAt > System.nanoTime() } == true

    private fun normalizeTitle(title: String): String = words.findAll(presentationSuffix.replace(
        Normalizer.normalize(title, Normalizer.Form.NFKC).lowercase(Locale.ROOT), "")).joinToString(" ") { it.value }
}
