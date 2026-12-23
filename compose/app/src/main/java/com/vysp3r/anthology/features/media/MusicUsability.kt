package com.vysp3r.anthology.features.media

import android.content.Context
import java.util.Locale

internal val musicSortChoices = listOf("library" to "Library order", "title" to "Title A–Z", "artist" to "Artist A–Z")
internal fun sortedMusicLibrary(items: List<MediaEntry>, sort: String): List<MediaEntry> = when(sort) {
    "title" -> items.sortedWith(compareBy<MediaEntry> { it.title.lowercase(Locale.ROOT) }.thenBy { it.id })
    "artist" -> items.sortedWith(compareBy<MediaEntry> { it.artist.lowercase(Locale.ROOT) }.thenBy { it.title.lowercase(Locale.ROOT) }.thenBy { it.id })
    else -> items
}
internal class MusicLibraryPreferences(context: Context, profile: String) {
    private val prefs = context.applicationContext.getSharedPreferences("music-library-view", Context.MODE_PRIVATE)
    private val key = java.security.MessageDigest.getInstance("SHA-256").digest(profile.toByteArray()).joinToString("") { "%02x".format(it) }
    fun filter(offline: Boolean): String {
        val stored = prefs.getString("$key.filter", null)
        val selected = if (stored == "all") "songs".also { prefs.edit().putString("$key.filter", it).apply() } else stored
        return selected?.takeIf { value -> musicLibraryFilters.any { it.first == value } && (!offline || value in setOf("cached", "downloaded")) }
            ?: initialMusicLibraryFilter(offline)
    }
    fun actionsHintDismissed(): Boolean = prefs.getBoolean("$key.actions-hint-dismissed", false)
    fun dismissActionsHint() { prefs.edit().putBoolean("$key.actions-hint-dismissed", true).apply() }
    fun sort(): String = prefs.getString("$key.sort", "library")?.takeIf { value -> musicSortChoices.any { it.first == value } } ?: "library"
    fun saveFilter(value: String) { require(musicLibraryFilters.any { it.first == value }); prefs.edit().putString("$key.filter", value).apply() }
    fun saveSort(value: String) { require(musicSortChoices.any { it.first == value }); prefs.edit().putString("$key.sort", value).apply() }
}

/** Explicit Undo only, for thirty seconds and only while the queue/index still match. */
internal data class MusicQueueUndo(val before: List<String>, val after: List<String>, val index: Int, val expiresAt: Long) {
    fun restore(current: List<String>, active: Int, now: Long): List<String>? =
        before.takeIf { now < expiresAt && active == index && current == after && before.isNotEmpty() }
}

internal fun musicRemoteSeek(position: Double, duration: Double, direction: Int): Double {
    val end = duration.takeIf { it.isFinite() && it > 0 } ?: 0.0
    val start = position.takeIf { it.isFinite() } ?: 0.0
    return (start + direction.coerceIn(-1, 1) * 10.0).coerceIn(0.0, end)
}
