package com.vysp3r.anthology

import android.content.Context

/** Device-local cache budgets; library records and deliberate downloads are separate. */
object MediaCachePreferences {
    private fun key(context: Context, name: String): String = "$name-${NativeSecurity.localOwner(context)?.optString("profileId").orEmpty()}"
    fun artworkLimit(context: Context): Int = NativeSecurity.prefs(context).getInt(key(context, "artwork-count"), 256).coerceIn(0, 10000)
    fun metadataLimit(context: Context): Int = NativeSecurity.prefs(context).getInt(key(context, "metadata-count"), 512).coerceIn(128, 8192)
    fun videoBufferSeconds(context: Context): Int = NativeSecurity.prefs(context).getInt(key(context, "video-buffer-seconds"), 300).takeIf { it in setOf(20, 60, 300) } ?: 300
    fun setArtworkLimit(context: Context, value: Int) { require(value in 0..10000); NativeSecurity.prefs(context).edit().putInt(key(context, "artwork-count"), value).apply() }
    fun setMetadataLimit(context: Context, value: Int) { require(value in 128..8192); NativeSecurity.prefs(context).edit().putInt(key(context, "metadata-count"), value).apply() }
    fun setVideoBufferSeconds(context: Context, value: Int) { require(value in setOf(20, 60, 300)); NativeSecurity.prefs(context).edit().putInt(key(context, "video-buffer-seconds"), value).apply() }
}
