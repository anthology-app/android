package com.vysp3r.anthology

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Complete finite representations only. The worker owns persistence and transfer cancellation. */
internal object PlaylistDownloadFormats {
    fun prepare(document: JSONObject, surface: String, media: String, height: Int, audioOnly: Boolean = false): JSONObject {
        require(surface in setOf("music", "video") && media.matches(Regex("[A-Za-z0-9_-]{11}")))
        require(!audioOnly || surface == "video")
        val item = document.optJSONObject("item") ?: JSONObject().put("id", media)
        if (item.optBoolean("isLive") || document.optBoolean("isLive")) throw IOException("Ongoing live media cannot be downloaded")
        val raw = document.optJSONArray("formats") ?: JSONArray()
        val formats = (0 until raw.length()).mapNotNull(raw::optJSONObject).filter {
            DownloadPreferences.eligible(it, height) && it.optString("mimeType").contains("mp4")
        }
        val metadata = com.vysp3r.anthology.local.LocalLibrary.metadata(item)
            .put("channel", item.optString("artist", item.optString("channel"))).put("listeningEligible", surface == "music")
        fun manifest(format: JSONObject): JSONObject = JSONObject().put("destinationRoute", surface)
            .put("mediaId", media).put("formatId", format.getInt("itag").toString())
            .put("revision", format.getString("contentRevision")).put("kind", if (format.optBoolean("hasVideo")) "video" else "audio")
            .put("mimeType", format.getString("mimeType")).put("codecs", format.optString("codecs"))
            .put("expectedBytes", format.getLong("contentLength")).put("chunkSize", 1024 * 1024).put("metadata", metadata)
            .apply {
                if (audioOnly) {
                    put("audioOnly", true)
                    put("dashCapable", false)
                } else if (format.optBoolean("dashCapable")) {
                    put("dashCapable", true)
                    put("initRange", format.getJSONObject("initRange"))
                    put("indexRange", format.getJSONObject("indexRange"))
                }
            }
        val audio = formats.filter { it.optBoolean("hasAudio") && !it.optBoolean("hasVideo") }
            .maxByOrNull { it.optLong("bitrate") }
        if (surface == "music" || audioOnly) return manifest(audio ?: throw IOException("No complete supported audio representation is available"))
        val muxed = formats.filter { it.optBoolean("hasVideo") && it.optBoolean("hasAudio") }
            .maxWithOrNull(compareBy<JSONObject> { it.optInt("height") }.thenBy { it.optLong("bitrate") })
        val video = formats.filter { it.optBoolean("hasVideo") && !it.optBoolean("hasAudio") && it.optBoolean("dashCapable") }
            .maxWithOrNull(compareBy<JSONObject> { it.optInt("height") }.thenBy { it.optLong("bitrate") })
        if (muxed != null && (video == null || muxed.optInt("height") >= video.optInt("height") || audio?.optBoolean("dashCapable") != true))
            return manifest(muxed)
        if (video == null || audio?.optBoolean("dashCapable") != true) throw IOException("No complete supported video and audio representations are available")
        val revision = java.security.MessageDigest.getInstance("SHA-256")
            .digest("${video.getString("contentRevision")}:${audio.getString("contentRevision")}".toByteArray())
            .joinToString("") { "%02x".format(it) }
        return JSONObject().put("manifests", JSONArray().put(manifest(video)).put(manifest(audio)))
            .put("pair", JSONObject().put("mediaId", media).put("videoFormatId", video.getInt("itag").toString())
                .put("audioFormatId", audio.getInt("itag").toString()).put("revision", revision).put("metadata", metadata))
    }
}
