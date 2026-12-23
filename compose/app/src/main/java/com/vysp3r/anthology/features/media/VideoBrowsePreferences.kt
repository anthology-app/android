package com.vysp3r.anthology.features.media

import android.content.Context

internal val videoBrowseFilters = listOf("discovery" to "Discover", "liked" to "Liked", "playlists" to "Playlists", "channels" to "Channels",
    "subscriptions" to "Subscriptions", "recent" to "Recent", "downloaded" to "Downloaded")

internal fun videoFilterHeading(filter: String): String = when (filter) {
    "discovery" -> "Discover"
    "liked" -> "Liked videos"
    "downloaded" -> "Downloaded"
    "recent" -> "Recently watched"
    "channels" -> "Channels"
    "playlists" -> "Playlists"
    else -> "Subscriptions"
}

/** Only a view preference; offline fallback never replaces the preferred online filter. */
internal class VideoBrowsePreferences(context: Context, profile: String) {
    private val prefs = context.applicationContext.getSharedPreferences("video-browse-view", Context.MODE_PRIVATE)
    private val key = java.security.MessageDigest.getInstance("SHA-256").digest(profile.toByteArray()).joinToString("") { "%02x".format(it) }
    fun filter(offline: Boolean): String = if (offline) "downloaded" else
        prefs.getString(key, "subscriptions")?.let { if (it == "library") "channels" else it }
            ?.takeIf { value -> videoBrowseFilters.any { it.first == value } } ?: "subscriptions"
    fun sort(): String = prefs.getString("$key:sort", "library")?.takeIf { it in setOf("library", "title", "creator", "duration", "newest", "oldest") } ?: "library"
    fun saveSort(value: String) { require(value in setOf("library", "title", "creator", "duration", "newest", "oldest")); prefs.edit().putString("$key:sort", value).apply() }
    fun saveFilter(value: String) {
        require(videoBrowseFilters.any { it.first == value })
        prefs.edit().putString(key, value).apply()
    }
}
