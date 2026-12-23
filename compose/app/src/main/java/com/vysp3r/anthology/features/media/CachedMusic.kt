package com.vysp3r.anthology.features.media

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import com.vysp3r.anthology.ui.AdaptiveActions

internal val musicLibraryFilters = listOf("songs" to "Liked", "playlists" to "Playlists", "albums" to "Albums",
    "artists" to "Artists", "recent" to "Recent", "downloaded" to "Downloaded", "cached" to "Cached")

internal fun initialMusicLibraryFilter(offline: Boolean) = if (offline) "cached" else "songs"

internal fun cachedMusicSongs(items: Collection<MediaEntry>) = items.filter {
    it.type in setOf("song", "track", "audio") && it.playable && it.available && it.source.optBoolean("automaticCache") && it.source.optBoolean("complete")
}.sortedWith(compareBy<MediaEntry> { it.title.lowercase(java.util.Locale.ROOT) }.thenBy { it.id }
    .thenBy { it.source.optString("manifestKey") }).distinctBy { it.id }

/** JSONObject uses identity equality; unchanged storage reads must retain the UI snapshot. */
internal fun stableLocalMediaItems(previous: List<MediaEntry>?, refreshed: List<MediaEntry>): List<MediaEntry> =
    previous?.takeIf { old ->
        old.size == refreshed.size && old.indices.all { index ->
            val before = old[index]
            val after = refreshed[index]
            before.copy(source = after.source) == after && before.source.toString() == after.source.toString()
        }
    } ?: refreshed

@Composable
internal fun MusicLibraryPlaybackControls(songs: List<MediaEntry>, busy: Boolean, onPlay: (Boolean) -> Unit,
    downloadAction: @Composable () -> Unit = {}) {
    val enabled = !busy && songs.any { it.playable && it.available }
    Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
        com.vysp3r.anthology.ui.AppActionBar(listOf(
            com.vysp3r.anthology.ui.MenuAction("play", "Play all", enabled, tone=com.vysp3r.anthology.ui.ActionTone.Primary) { onPlay(false) },
            com.vysp3r.anthology.ui.MenuAction("shuffle", "Shuffle play", enabled) { onPlay(true) }
        ))
        downloadAction()
    }
}
