package com.vysp3r.anthology.features.media

import android.net.Uri
import kotlinx.coroutines.runBlocking
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.api.NativeApiPolicy
import org.json.JSONObject

/** Exact representation renewal only; no bytes from a changed upstream revision are appended. */
class VideoFormatSession(private val api: NativeApiClient, private val mediaId: String, private val deviceId: String) {
    private val formats = mutableMapOf<String, JSONObject>()
    private var video: JSONObject? = null
    private var audio: JSONObject? = null
    private var manifestPath = ""
    var live = false
        private set
    private val epoch = api.generation
    private val latest = mutableMapOf<Int, JSONObject>()
    @Synchronized fun remember(format: JSONObject) {
        live = live || format.optBoolean("isLive")
        val path = format.optString("relay")
        if (path.isNotBlank()) {
            val copy = JSONObject(format.toString())
            // Keep the original MPD URLs as aliases, plus only the latest capability.
            if (formats.values.none { it.optInt("itag") == copy.optInt("itag") }) formats[absolute(path)] = copy
            latest[copy.getInt("itag")] = copy
        }
    }
    @Synchronized fun rememberDash(result: JSONObject) {
        video = result.getJSONObject("selected"); audio = result.getJSONObject("audio")
        remember(video!!); remember(audio!!)
        manifestPath = absolute(result.getString("manifestUrl"))
    }
    /** Only fixed, identified representations can use the temporary disk buffer.
     * Manifests/captions/live resources contain capabilities and stay in memory.
     */
    @Synchronized fun cacheKey(uri: Uri): String? {
        if (live || uri.toString() == manifestPath || com.vysp3r.anthology.LocalMediaStreams.generatedManifest(uri.toString())) return null
        val format = latest.values.firstOrNull { absolute(it.optString("relay")) == uri.toString() } ?: formats[uri.toString()] ?: return null
        if (format.optLong("contentLength", -1) <= 0 || format.optString("contentRevision").isBlank()) return null
        val identity = "$mediaId:${format.optInt("itag")}:${format.optString("contentRevision")}:${format.optLong("contentLength")}"
        return java.security.MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString("") { "%02x".format(it) }
    }
    @Synchronized fun renew(uri: Uri): Uri? {
        if (api.generation != epoch) return null
        val previous = formats[uri.toString()] ?: latest.values.firstOrNull { absolute(it.optString("relay")) == uri.toString() }
        val isManifest = uri.toString() == manifestPath
        if (previous == null && !isManifest) return null
        // DASH reopens the original URL for each segment. Reuse its already renewed
        // exact representation instead of spending a new extraction on each segment.
        previous?.let { old -> latest[old.getInt("itag")]?.let { current ->
            val path = absolute(current.getString("relay"))
            if (path != uri.toString() && sameRepresentation(old, current))
                return Uri.parse(path).takeIf { MediaRelayPolicy.allowed(path) }
        } }
        val response = runBlocking {
            if (isManifest) api.post("video", JSONObject().put("action", "dash").put("mediaId", mediaId).put("deviceId", deviceId)
                .put("videoItag", video!!.getInt("itag")).put("audioItag", audio!!.getInt("itag")).put("refresh", true))
            else api.post("video", JSONObject().put("action", "formats").put("mediaId", mediaId).put("deviceId", deviceId)
                .put("purpose", "playback").put("refresh", true))
        }
        if (api.generation != epoch) return null
        val path = if (isManifest) {
            require(sameRepresentation(video!!, response.getJSONObject("selected")) && sameRepresentation(audio!!, response.getJSONObject("audio")))
            rememberDash(response); manifestPath
        } else {
            val replacement = MediaDocuments.objects(response.optJSONArray("formats")).firstOrNull { if (live) it.optBoolean("isLive") && it.optString("protocol") == previous!!.optString("protocol") else sameRepresentation(previous!!, it) } ?: return null
            remember(replacement); absolute(replacement.getString("relay"))
        }
        return Uri.parse(path).takeIf { MediaRelayPolicy.allowed(it.toString()) }
    }
    companion object {
        fun sameRepresentation(previous: JSONObject, replacement: JSONObject): Boolean =
            previous.optInt("itag", -1) >= 0 && previous.optInt("itag") == replacement.optInt("itag", -2) &&
                previous.optString("contentRevision").isNotEmpty() && previous.optString("contentRevision") == replacement.optString("contentRevision") &&
                previous.optLong("contentLength", -1) > 0 && previous.optLong("contentLength") == replacement.optLong("contentLength", -2)
        fun absolute(path: String): String = if (path.startsWith("/")) NativeApiPolicy.ORIGIN + path else path
    }
}
