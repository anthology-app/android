package com.vysp3r.anthology

import java.net.URI

/** Pure provider policy shared by extraction, playback and fixture checks. */
object PublicPlaybackPolicy {
    fun ongoingLive(type: String) = type in setOf("LIVE_STREAM", "AUDIO_LIVE_STREAM")
    fun creatorAddress(id: String): String {
        val alias = id.matches(Regex("(?:@[\\p{L}\\p{N}\\p{M}._-]{1,100}|(?:c|user)/[A-Za-z0-9._-]{1,100})"))
        require(alias || id.matches(Regex("[A-Za-z0-9_.-]{1,256}"))) { "Invalid public creator identity" }
        return URI("https", "www.youtube.com", if (alias) "/$id" else "/channel/$id", null).toASCIIString()
    }
    fun captionIdentity(language: String, automatic: Boolean, label: String, mime: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(
            "$language\u0000$automatic\u0000$label\u0000$mime".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(32)
    fun captionAddress(address: String): Boolean = try {
        val uri = URI(address)
        address.length <= 32768 && uri.scheme == "https" && uri.host in setOf("www.youtube.com", "youtube.com") &&
            uri.port in setOf(-1, 443) && uri.rawUserInfo == null && uri.rawFragment == null && uri.path == "/api/timedtext"
    } catch (_: Exception) { false }
    fun upcomingIndices(index: Int, count: Int, repeat: String, preload: Int): List<Int> {
        if (index !in 0 until count || repeat == "one") return emptyList()
        val result = mutableListOf<Int>(); var position = index
        kotlin.repeat(preload.coerceIn(0, 5)) {
            position = when { position + 1 < count -> position + 1; repeat == "all" -> 0; else -> return result }
            if (position == index) return result
            result += position
        }
        return result
    }
    fun autoplayEligible(enabled: Boolean, local: Boolean, repeat: String, index: Int, count: Int,
        playWhenReady: Boolean, attempted: Boolean) = enabled && !local && repeat == "off" &&
        playWhenReady && !attempted && index >= 0 && index == count - 1 && count < 500
}
