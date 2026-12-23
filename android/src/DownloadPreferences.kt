package com.vysp3r.anthology

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

/** Device destinations are never portable library or sync state. Existing manifests keep their paths. */
object DownloadPreferences {
    val resolutions = listOf(144, 240, 360, 480, 720, 1080, 1440, 2160)
    fun maxVideoHeight(context: Context): Int = NativeSecurity.prefs(context).getInt("download-video-height", 1080)
        .takeIf { it in resolutions } ?: 1080
    fun setMaxVideoHeight(context: Context, height: Int) {
        require(height in resolutions)
        NativeSecurity.prefs(context).edit().putInt("download-video-height", height).apply()
    }
    fun eligible(format: JSONObject, height: Int): Boolean = !format.optBoolean("isLive") &&
        format.optLong("contentLength") > 0 && (!format.optBoolean("hasVideo") || format.optInt("height", Int.MAX_VALUE) in 1..height)
    data class Destination(val tree: String, val external: String)
    fun destination(prefs: SharedPreferences, route: String): Destination {
        require(route in setOf("music", "video"))
        val suffix = if (prefs.getBoolean("media-destination-$route", false)) "-$route" else ""
        return Destination(prefs.getString("media-tree$suffix", "").orEmpty(), prefs.getString("media-external$suffix", "").orEmpty())
    }
    fun route(context: Context, owner: String, kind: String): String {
        val grant = NativeSecurity.localOwner(context)
        return if (grant?.optString("musicOwner") == owner && grant.optString("videoOwner") == owner) if (kind == "video") "video" else "music"
            else if (grant?.optString("musicOwner") == owner) "music"
            else if (grant?.optString("videoOwner") == owner) "video" else if (kind == "video") "video" else "music"
    }
}
