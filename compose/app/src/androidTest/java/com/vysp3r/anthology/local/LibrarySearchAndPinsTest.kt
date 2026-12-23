package com.vysp3r.anthology.local

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class LibrarySearchAndPinsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val database = "library-search-pins-${UUID.randomUUID()}.sqlite"

    @After fun clean() { context.deleteDatabase(database) }

    @Test fun searchFindsPortableLibraryRecordsInItsSectionAndIgnoresBrowseCache() {
        LocalLibrary(context, database).use { library ->
            val local = library.createPlaylist("music", "Fixture Straße collection")
            val liked = media("LIKEFIXT001", "Straße liked song", "song").put("artist", "Fixture")
            val history = media("HISTFIXT001", "Fixture Straße recently played", "song")
            val entry = media("LISTFIXT001", "Fixture Straße playlist song", "song")
            val mirrored = media("MIRRFIXT001", "Fixture Straße mirrored song", "song")
            val video = media("VIDEOFIX001", "Fixture Straße video", "video")
            val cached = media("BROWFIXT001", "Fixture Straße browse cache", "song")
            library.action("music", command("set-like").put("mediaId", liked.getString("id")).put("liked", true).put("item", liked))
            library.action("music", command("playback-progress").put("mediaId", history.getString("id"))
                .put("item", history).put("playId", "library-search-play").put("positionSeconds", 25))
            repeat(2) {
                library.action("music", command("add-playlist-item").put("playlistId", local).put("item", entry))
            }
            library.replaceMirror("music", "PL-library-search-fixture", JSONObject().put("complete", true)
                .put("playlist", JSONObject().put("title", "Fixture Straße saved playlist"))
                .put("items", JSONArray().put(mirrored)))
            library.action("video", command("set-like").put("mediaId", video.getString("id")).put("liked", true).put("item", video))
            library.remember("music", JSONArray().put(cached))

            fun search(section: String) = library.items(section, command("library-search").put("query", "STRASSE fixture"))
            val musicResults = search("music")
            assertEquals(listOf(local, "PL-library-search-fixture", "MIRRFIXT001", "LISTFIXT001", "HISTFIXT001", "LIKEFIXT001"),
                musicResults.map { it.getString("id") })
            assertEquals(listOf("VIDEOFIX001"), search("video").map { it.getString("id") })
            assertEquals(0, library.action("music", command("suggestions").put("query", ""))
                ?.getJSONArray("suggestions")?.length())
        }
    }

    @Test fun pinsSurviveReopenStayDeviceLocalAndFollowTargetDeletion() {
        val artist = media("UCfixture-artist", "Followed artist", "artist")
        val channel = media("UCfixture-channel", "Subscribed channel", "channel")
        val mirrorId = "PL-pinned-fixture"
        val musicPlaylist = LocalLibrary(context, database).use { library ->
            val playlist = library.createPlaylist("music", "Before rename")
            library.replaceMirror("video", mirrorId, JSONObject().put("complete", true)
                .put("playlist", JSONObject().put("title", "Pinned mirror"))
                .put("items", JSONArray().put(media("MIRRVID0001", "Mirrored video", "video"))))
            library.follow("music", artist)
            library.follow("video", channel)
            library.pin("music", "playlist", playlist)
            library.pin("music", "playlist", playlist)
            library.pin("music", "artist", artist.getString("id"))
            library.pin("video", "playlist", mirrorId)
            library.pin("video", "channel", channel.getString("id"))
            playlist
        }
        LocalLibrary(context, database).use { library ->
            assertEquals(listOf(musicPlaylist, artist.getString("id")), library.pinIds("music"))
            assertEquals(listOf(mirrorId, channel.getString("id")), library.pinIds("video"))
            assertTrue(library.items("video", command("library-pins")).first().getBoolean("readOnly"))
            assertFalse(library.exportBackup().contains("android_library_pins"))
            val copyName = "library-pins-copy-${UUID.randomUUID()}.sqlite"
            try {
                LocalLibrary(context, copyName).use { copy ->
                    copy.importBackup(library.exportBackup())
                    assertEquals(emptyList<String>(), copy.pinIds("music"))
                    assertEquals(emptyList<String>(), copy.pinIds("video"))
                }
            } finally { context.deleteDatabase(copyName) }

            library.action("music", command("rename-playlist").put("playlistId", musicPlaylist).put("name", "After rename"))
            assertEquals("After rename", library.items("music", command("library-pins")).first().getString("title"))
            library.action("music", command("delete-playlist").put("playlistId", musicPlaylist))
            library.follow("music", artist, enabled = false)
            library.pin("video", "channel", channel.getString("id"), pinned = false)
            assertEquals(emptyList<String>(), library.pinIds("music"))
            assertEquals(listOf(mirrorId), library.pinIds("video"))
        }
    }

    private fun media(id: String, title: String, type: String) =
        JSONObject().put("id", id).put("title", title).put("type", type)

    private fun command(action: String) = JSONObject().put("action", action)

    private fun LocalLibrary.items(section: String, command: JSONObject): List<JSONObject> {
        val values = requireNotNull(action(section, command)).getJSONArray("items")
        return (0 until values.length()).map(values::getJSONObject)
    }

    private fun LocalLibrary.createPlaylist(section: String, title: String): String =
        requireNotNull(action(section, command("create-playlist").put("name", title)))
            .getJSONObject("playlist").getString("id")

    private fun LocalLibrary.pinIds(section: String) = items(section, command("library-pins")).map { it.getString("id") }

    private fun LocalLibrary.pin(section: String, kind: String, id: String, pinned: Boolean = true) {
        action(section, command("set-library-pin").put("kind", kind).put("id", id).put("pinned", pinned))
    }

    private fun LocalLibrary.follow(section: String, creator: JSONObject, enabled: Boolean = true) {
        action(section, command(if (enabled) "signal" else "remove-signal").put("kind", "follow")
            .put("subjectId", creator.getString("id")).put("item", creator))
    }
}
