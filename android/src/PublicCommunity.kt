package com.vysp3r.anthology

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Semaphore
import java.util.concurrent.locks.ReentrantLock
import javax.net.ssl.HttpsURLConnection

/** Opt-in, read-only community requests. No account, persistent cache or public feedback submission. */
object PublicCommunity {
    private fun identity(id: String) = require(id.matches(Regex("[A-Za-z0-9_-]{11}")))
    private fun hash(id: String) = MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString("") { "%02x".format(it) }.take(4)
    private data class CachedBranding(val value: VideoBranding, val checkedAt: Long)
    private val brandingCache = LinkedHashMap<String, CachedBranding>(128, .75f, true)
    private var brandingGeneration = 0L
    private val brandingLanes = Array(16) { ReentrantLock() }
    private val requests = Semaphore(2, true)

    fun sponsorSegments(id: String): List<Pair<Long, Long>> = mergeSkips(sponsors(id))

    fun sponsors(id: String, categories: Set<String> = setOf("sponsor"), highlights: Boolean = false): List<SponsorSegment> {
        identity(id)
        if (categories.isEmpty() && !highlights) return emptyList()
        require(categories.all { it in PublicCommunityPolicy.categories })
        val query = buildList {
            categories.sorted().forEach { add("category=$it") }
            if (categories.isNotEmpty()) add("actionType=skip")
            if (highlights) add("category=poi_highlight&actionType=poi")
        }.joinToString("&")
        return parseSponsors(JSONArray(get("https://sponsor.ajay.app/api/skipSegments/${hash(id)}?$query")), id, categories, highlights)
    }
    fun dislikes(id: String): Long {
        identity(id)
        return parseDislikes(JSONObject(get("https://returnyoutubedislikeapi.com/votes?videoId=$id")), id)
    }
    internal fun parseSegments(root: JSONArray, id: String): List<Pair<Long, Long>> = mergeSkips(parseSponsors(root, id))
    private fun mergeSkips(segments: List<SponsorSegment>): List<Pair<Long, Long>> = segments.filterNot { it.highlight }
        .map { it.startMs to it.endMs }.sortedBy { it.first }.fold(mutableListOf()) { result, segment ->
            if (result.isNotEmpty() && segment.first <= result.last().second) result[result.lastIndex] = result.last().first to maxOf(result.last().second, segment.second)
            else result += segment
            result
        }
    private fun number(value: Any?): Double? = (value as? Number)?.toDouble()?.takeIf { it.isFinite() }
    internal fun parseSponsors(root: JSONArray, id: String, categories: Set<String> = setOf("sponsor"), highlights: Boolean = false): List<SponsorSegment> {
        val segments = mutableListOf<SponsorSegment>()
        for (i in 0 until minOf(root.length(), 1000)) {
            val video = root.optJSONObject(i) ?: continue
            if (video.optString("videoID") != id) continue
            val rows = video.optJSONArray("segments") ?: continue
            for (j in 0 until minOf(rows.length(), 200)) {
                val row = rows.optJSONObject(j) ?: continue
                if (segments.size >= 200) break
                val category = row.optString("category"); val action = row.optString("actionType")
                val highlight = highlights && category == "poi_highlight" && action == "poi"
                if (!highlight && (category !in categories || category !in PublicCommunityPolicy.categories || action != "skip")) continue
                val range = row.optJSONArray("segment") ?: continue
                val start = number(range.opt(0)) ?: continue; val end = number(range.opt(1)) ?: continue
                val duration = number(row.opt("videoDuration"))?.takeIf { it > 0 && it <= 86400 } ?: 0.0
                if (range.length() == 2 && start >= 0 && end <= 86400 && (if (highlight) end == start else end > start))
                    segments += SponsorSegment((start * 1000).toLong(), (end * 1000).toLong(), (duration * 1000).toLong(), category, highlight)
            }
        }
        return segments.sortedBy { it.startMs }
    }
    fun skipTarget(segments: List<SponsorSegment>, positionMs: Long, durationMs: Long) = PublicCommunityPolicy.skipTarget(segments, positionMs, durationMs)
    fun highlightTarget(segments: List<SponsorSegment>, positionMs: Long, durationMs: Long) = PublicCommunityPolicy.highlightTarget(segments, positionMs, durationMs)

    fun cachedBranding(id: String): VideoBranding? = synchronized(brandingCache) {
        brandingCache[id]?.takeIf { System.nanoTime() - it.checkedAt in 0 until 300_000_000_000L }?.value
    }
    fun clearBranding() = synchronized(brandingCache) { brandingGeneration++; brandingCache.clear() }
    fun branding(id: String): VideoBranding {
        identity(id)
        val lane = brandingLanes[(id.hashCode() and Int.MAX_VALUE) % brandingLanes.size]
        lane.lockInterruptibly()
        try {
            cachedBranding(id)?.let { return it }
            val generation = synchronized(brandingCache) { brandingGeneration }
            val result = try { parseBranding(JSONObject(get("https://sponsor.ajay.app/api/branding/${hash(id)}", "{}")), id) }
                catch (interrupted: java.io.InterruptedIOException) { throw interrupted }
                catch (interrupted: InterruptedException) { throw interrupted }
                catch (_: Exception) { VideoBranding() }
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
            synchronized(brandingCache) {
                if (generation == brandingGeneration) {
                    if (brandingCache.size >= 128) brandingCache.remove(brandingCache.keys.first())
                    brandingCache[id] = CachedBranding(result, System.nanoTime())
                }
            }
            return result
        } finally { lane.unlock() }
    }
    internal fun parseBranding(root: JSONObject, id: String): VideoBranding {
        val video = root.optJSONObject(id) ?: return VideoBranding()
        fun ranked(key: String): JSONObject? = video.optJSONArray(key)?.optJSONObject(0)?.takeIf { row ->
            row.opt("original") is Boolean && !row.getBoolean("original") &&
                (row.opt("locked") == true || number(row.opt("votes"))?.let { it >= 0 } == true)
        }
        val title = ranked("titles")?.opt("title")?.let { it as? String }?.takeIf { it.length <= 4096 }
            ?.replace(">", "")?.replace(Regex("[\\r\\n\\t]+"), " ")?.trim()
            ?.takeIf { it.isNotEmpty() && it.none { char -> char.code < 32 || char.code in 127..159 } }
        val duration = number(video.opt("videoDuration")) ?: 0.0
        val timestamp = number(ranked("thumbnails")?.opt("timestamp"))?.takeIf { it >= 0 && it < 86400 && (duration <= 0 || it < duration) }
        return VideoBranding(title, timestamp)
    }
    fun thumbnailBytes(address: String): ByteArray {
        require(PublicCommunityPolicy.validThumbnailUrl(address)) { "Unsupported community thumbnail address" }
        return download(address, image = true)
    }
    internal fun parseDislikes(root: JSONObject, id: String): Long {
        require(root.optString("id") == id)
        val value = root.opt("dislikes")
        require(value is Int || value is Long)
        return (value as Number).toLong().also { require(it >= 0) }
    }
    private fun get(address: String, missing: String = "[]") = download(address, missing = missing).toString(Charsets.UTF_8)
    private fun download(address: String, missing: String = "[]", image: Boolean = false): ByteArray {
        requests.acquire()
        try { return fetch(address, missing, image) } finally { requests.release() }
    }
    private fun fetch(address: String, missing: String, image: Boolean): ByteArray {
        val connection = URL(address).openConnection() as HttpsURLConnection
        val deadline = System.nanoTime() + 15_000_000_000L
        try {
            connection.instanceFollowRedirects = false; connection.useCaches = false
            connection.connectTimeout = 8000; connection.readTimeout = 8000
            connection.setRequestProperty("Accept", if (image) "image/jpeg,image/png,image/webp" else "application/json")
            connection.setRequestProperty("User-Agent", "Anthology")
            if (connection.responseCode == 404 && !image) return missing.toByteArray(Charsets.UTF_8)
            if (connection.responseCode != 200) throw IOException("Community service unavailable")
            val limit = if (image) 2 * 1024 * 1024 else 1024 * 1024
            if (image) require(connection.contentType?.substringBefore(';')?.trim() in setOf("image/jpeg", "image/png", "image/webp"))
            require(connection.contentLengthLong <= limit)
            return connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream(); val buffer = ByteArray(8192)
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                    val remaining = (deadline - System.nanoTime()) / 1_000_000
                    if (remaining <= 0) throw IOException("Community service timed out")
                    connection.readTimeout = minOf(remaining, 8000).toInt().coerceAtLeast(1)
                    val count = input.read(buffer); if (count < 0) break
                    if (output.size() + count > limit) throw IOException("Community response is too large")
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
        } finally { connection.disconnect() }
    }
}
