package com.vysp3r.anthology

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/** A public identity only. Raw links, tracking parameters and tokens never enter the library. */
data class PublicLinkTarget(val mode: String, val kind: String, val id: String,
    val startSeconds: Long? = null, val needsResolution: Boolean = false)

object PublicLinks {
    private val hosts = setOf("youtube.com", "www.youtube.com", "music.youtube.com", "m.youtube.com", "youtu.be", "www.youtu.be")
    private fun token(value: String, minimum: Int = 1, maximum: Int = 256) = value.length in minimum..maximum && value.matches(Regex("[A-Za-z0-9_-]+"))
    fun looksLikeLink(input: String): Boolean {
        val value = input.trim().lowercase(Locale.ROOT)
        return Regex("^[a-z][a-z0-9+.-]*:").containsMatchIn(value) || hosts.any { value == it || value.startsWith("$it/") }
    }
    fun parse(input: String): PublicLinkTarget {
        var value = input.trim()
        require(value.isNotEmpty() && value.length <= 4096 && value.none { it == '\r' || it == '\n' || it == '\u0000' }) { "Enter a public YouTube or YouTube Music link." }
        if (!value.contains("://") && hosts.any { value.startsWith("$it/", ignoreCase = true) }) value = "https://$value"
        val uri = try { URI(value) } catch (_: Exception) { throw IllegalArgumentException("Enter a valid public YouTube link.") }
        val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
        require(uri.scheme?.lowercase(Locale.ROOT) in setOf("http", "https") && uri.rawUserInfo == null && uri.port in setOf(-1, 80, 443) && host in hosts) {
            "Only public YouTube and YouTube Music links are supported."
        }
        val path = uri.path.orEmpty()
        require(path != "/shorts" && !path.startsWith("/shorts/")) { "Shorts are not supported in Anthology." }
        val parameters = linkedMapOf<String, String>()
        try { uri.rawQuery?.split('&')?.forEach { pair ->
            val parts = pair.split('=', limit = 2)
            parameters[URLDecoder.decode(parts[0], "UTF-8")] = URLDecoder.decode(parts.getOrElse(1) { "" }, "UTF-8")
        } } catch (_: Exception) { throw IllegalArgumentException("The link has invalid parameters.") }
        val mode = if (host == "music.youtube.com") "music" else "video"
        var alias = false
        val identity: String
        val kind: String
        fun channelSuffix(parts: List<String>, index: Int) {
            if (parts.size <= index) return
            require(parts[index] != "shorts") { "Shorts are not supported in Anthology." }
            require(parts.size <= index + 1 && parts[index] in setOf("", "videos", "streams", "playlists", "featured", "releases", "about")) { "This YouTube channel page is not supported." }
        }
        when {
            host in setOf("youtu.be", "www.youtu.be") -> { identity = path.removePrefix("/"); kind = if (mode == "music") "song" else "video"; require(token(identity, 11, 11)) { "The link has an invalid video ID." } }
            path in setOf("/watch", "/watch/") -> { identity = parameters["v"].orEmpty(); kind = if (mode == "music") "song" else "video"; require(token(identity, 11, 11)) { "The link has an invalid video ID." } }
            path in setOf("/playlist", "/playlist/") -> { identity = parameters["list"].orEmpty().removePrefix("VL"); kind = "playlist"; require(token(identity, 2)) { "The link has an invalid playlist ID." } }
            path.startsWith("/channel/") -> {
                val parts = path.removePrefix("/channel/").split('/'); identity = parts[0]; kind = if (mode == "music") "artist" else "channel"
                require(identity.startsWith("UC") && token(identity, 3)) { "The link has an invalid channel ID." }; channelSuffix(parts, 1)
            }
            mode == "music" && path.startsWith("/browse/") -> {
                identity = path.removePrefix("/browse/"); kind = when { identity.startsWith("MPRE") -> "album"; identity.startsWith("UC") -> "artist"; else -> "" }
                require(kind.isNotEmpty() && token(identity, 3)) { "This YouTube Music page is not supported." }
            }
            path.startsWith("/@") || path.startsWith("/c/") || path.startsWith("/user/") -> {
                val parts = path.removePrefix("/").split('/'); val handle = parts[0].startsWith('@')
                identity = if (handle) parts[0] else parts.take(2).joinToString("/")
                require(identity.matches(Regex("(?:@[\\p{L}\\p{N}\\p{M}._-]{1,100}|(?:c|user)/[A-Za-z0-9._-]{1,100})"))) { "The link has an invalid channel name." }
                channelSuffix(parts, if (handle) 1 else 2); kind = if (mode == "music") "artist" else "channel"; alias = true
            }
            else -> throw IllegalArgumentException("This YouTube page is not supported.")
        }
        val time = if (kind in setOf("song", "video")) parameters["t"] ?: parameters["start"] ?: uri.fragment?.takeIf { it.startsWith("t=") }?.substring(2) else null
        return PublicLinkTarget(mode, kind, identity, time?.let(::timestamp), alias)
    }
    private fun timestamp(value: String): Long {
        require(value.length in 1..24) { "The link has an invalid playback timestamp." }
        if (value.all { it in '0'..'9' }) return requireNotNull(value.toLongOrNull()?.takeIf { it <= 604800 }) { "The link has an invalid playback timestamp." }
        val match = Regex("(?:(\\d+)h)?(?:(\\d+)m)?(?:(\\d+)s)?").matchEntire(value)
        require(match != null && match.groupValues.drop(1).any { it.isNotEmpty() }) { "The link has an invalid playback timestamp." }
        var total = 0L
        match.groupValues.drop(1).forEachIndexed { index, part ->
            if (part.isNotEmpty()) { val number = part.toLongOrNull(); require(number != null && number <= 604800) { "The link has an invalid playback timestamp." }; total += number * listOf(3600L, 60L, 1L)[index] }
        }
        require(total <= 604800) { "The link has an invalid playback timestamp." }; return total
    }
    fun publicUrl(id: String, kind: String, mode: String = "video", seconds: Double? = null): String {
        require(mode in setOf("music", "video")) { "Invalid media context." }
        val host = if (mode == "music") "https://music.youtube.com" else "https://www.youtube.com"
        return when {
            kind in setOf("video", "song", "live", "music-video", "audio", "track") -> {
                require(token(id, 11, 11)) { "This item has no public share link." }
                "$host/watch?v=$id" + if (seconds == null) "" else { require(seconds.isFinite()) { "Invalid playback timestamp." }; "&t=${seconds.coerceIn(0.0, 604800.0).toLong()}s" }
            }
            kind in setOf("channel", "artist") && id.startsWith("UC") && token(id, 3) -> "$host/channel/$id"
            kind == "album" && id.startsWith("MPRE") && token(id, 5) -> "https://music.youtube.com/browse/$id"
            kind == "playlist" && token(id.removePrefix("VL"), 2) -> "$host/playlist?list=${id.removePrefix("VL")}"
            else -> throw IllegalArgumentException("This item has no public share link.")
        }
    }
    /** Reconstruct normalized public input, including aliases awaiting canonical provider resolution. */
    fun canonicalInput(target: PublicLinkTarget): String {
        require(target.mode in setOf("music", "video")) { "Invalid media context." }
        val value = if (target.needsResolution) {
            require(target.kind in setOf("artist", "channel") && target.id.matches(Regex("(?:@[\\p{L}\\p{N}\\p{M}._-]{1,100}|(?:c|user)/[A-Za-z0-9._-]{1,100})"))) { "Invalid channel alias." }
            (if (target.mode == "music") "https://music.youtube.com/" else "https://www.youtube.com/") + target.id
        } else publicUrl(target.id, target.kind, target.mode, target.startSeconds?.toDouble())
        parse(value)
        return value
    }
    fun share(context: Context, url: String, title: String) {
        // Reparse even internally supplied values so callers cannot share a stream handle.
        parse(url)
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, url).putExtra(Intent.EXTRA_TITLE, title), "Share link").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    fun copy(context: Context, url: String) {
        parse(url)
        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Public media link", url))
    }
}
