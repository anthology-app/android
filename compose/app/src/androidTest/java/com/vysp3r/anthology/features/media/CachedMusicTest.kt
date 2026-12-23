package com.vysp3r.anthology.features.media

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.vysp3r.anthology.ui.AppLayout
import com.vysp3r.anthology.ui.AnthologyTheme
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Cache filtering and controls share these exact components with MediaScreen. */
class CachedMusicTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private fun song(id: String = "abcdefghijk", type: String = "song", complete: Boolean = true,
        automatic: Boolean = true, available: Boolean = true) = MediaEntry(id, "Offline song", "Fixture artist", type, available,
        JSONObject().put("automaticCache", automatic).put("complete", complete).put("storedBytes", 1024 * 1024)
            .put("artworkBytes", 1024).put("durationSeconds", 180))

    @Test fun onlyCompleteAutomaticSongsAppearAndDuplicatesAreRemoved() {
        val complete = song()
        val entries = listOf(complete, complete.copy(), song("partial0001", complete = false),
            song("download001", automatic = false), song("unavailable", available = false),
            song("video000001", type = "video"), song("playlist001", type = "playlist"), song("album000001", type = "album"))
        assertEquals(listOf(complete), cachedMusicSongs(entries))
        assertEquals(listOf("Liked", "Playlists", "Albums", "Artists", "Recent", "Downloaded", "Cached"), musicLibraryFilters.map { it.second })
        assertEquals("cached", initialMusicLibraryFilter(true))
        assertEquals("songs", initialMusicLibraryFilter(false))
    }
    private fun controls(layout: AppLayout?, offline: Boolean = false) {
        val plays = mutableListOf<Boolean>()
        var chosen = initialMusicLibraryFilter(offline)
        compose.setContent {
            var selected by remember { mutableStateOf(initialMusicLibraryFilter(offline)) }
            AnthologyTheme(layout = layout ?: com.vysp3r.anthology.ui.currentAppLayout()) { Column {
                MusicChoices(musicLibraryFilters, selected, choiceEnabled = { !offline || it in setOf("cached", "downloaded") }) { selected = it; chosen = it }
                MusicLibraryPlaybackControls(listOf(song()), false, plays::add)
            } }
        }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(musicLibraryFilters.indexOfFirst { it.first == "cached" })
        compose.onNodeWithText("Cached").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals("cached", chosen) }
        compose.onNodeWithText("Songs saved automatically while you listen.").assertDoesNotExist()
        compose.onNodeWithText("Play all").performClick()
        compose.onNodeWithText("Shuffle play").performClick()
        compose.runOnIdle { assertEquals(listOf(false, true), plays) }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(musicLibraryFilters.indexOfFirst { it.first == "songs" })
        if (offline) compose.onNodeWithText("Liked").assertIsNotEnabled()
        else compose.onNodeWithText("Liked").assertIsEnabled().performClick()
    }
    @Test fun resolvedWindowCacheControls() = controls(null)
    @Test fun phoneCacheControls() = controls(AppLayout.Phone)
    @Test fun tabletCacheControls() = controls(AppLayout.Tablet)
    @Test fun compactCacheControls() = controls(AppLayout.Compact)
    @Test fun tvCacheControls() = controls(AppLayout.Tv)
    @Test fun offlineStartsWithCachedAndUnavailableFiltersAreDisabled() = controls(AppLayout.Phone, offline = true)
    @Test fun emptyCacheCannotStartPlayback() {
        compose.setContent { AnthologyTheme(layout = AppLayout.Phone) { MusicLibraryPlaybackControls(emptyList(), false, onPlay = { fail("Empty cache played") }) } }
        compose.onNodeWithText("Play all").assertIsNotEnabled()
        compose.onNodeWithText("Shuffle play").assertIsNotEnabled()
        compose.onNodeWithText("0 songs", substring = true).assertDoesNotExist()
    }
}
