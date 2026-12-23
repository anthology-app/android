package com.vysp3r.anthology.local

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.UUID

/** Disposable synthetic records exercise persistence and transactions without network access. */
class LocalLibraryTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val database = "local-library-test-${UUID.randomUUID()}.sqlite"
    private lateinit var library: LocalLibrary
    @Before fun open() { library = LocalLibrary(context, database) }
    @After fun close() { library.close(); context.deleteDatabase(database) }
    private fun item(id: String = "abcdefghijk") = JSONObject().put("id", id).put("title", "Synthetic song").put("artist", "Fixture creator").put("type", "song")
    private fun command(action: String) = JSONObject().put("action", action)

    @Test fun editsPersistAcrossOpenAndStaySeparateBetweenMusicAndVideo() {
        library.action("music", command("signal").put("kind", "like").put("subjectId", "abcdefghijk").put("item", item()))
        library.close(); library = LocalLibrary(context, database)
        assertEquals(1, library.bootstrap("music").getJSONObject("library").getJSONArray("likes").length())
        assertEquals(0, library.bootstrap("video").getJSONObject("library").getJSONArray("likes").length())
        library.action("music", command("remove-signal").put("kind", "like").put("subjectId", "abcdefghijk").put("item", item()))
        assertEquals(0, library.bootstrap("music").getJSONObject("library").getJSONArray("likes").length())
    }

    @Test fun targetedItemStatusKeepsSurfaceAndCreatorScope() {
        val artist = "UCfixtureArtist"
        library.action("music", command("signal").put("kind", "follow").put("subjectId", artist)
            .put("item", JSONObject().put("id", artist).put("type", "artist")))
        for (id in listOf("abcdefghijk", "lmnopqrstuv")) {
            library.action("music", command("set-like").put("mediaId", id).put("liked", true)
                .put("item", item(id).put("artistId", artist)))
        }
        library.action("music", command("listening").put("mediaId", "abcdefghijk").put("positionSeconds", 24.0))

        val status = library.itemStatus("music", "abcdefghijk", JSONArray().put(artist)).getJSONObject("library")
        assertEquals(1, status.getJSONArray("likes").length())
        assertEquals("abcdefghijk", status.getJSONArray("likes").getJSONObject(0).getString("subjectId"))
        assertEquals(artist, status.getJSONArray("follows").getJSONObject(0).getString("subjectId"))
        assertEquals(24.0, status.getJSONArray("positions").getJSONObject(0).getDouble("positionSeconds"), 0.001)
        assertEquals(0, library.itemStatus("video", "abcdefghijk", JSONArray().put(artist)).getJSONObject("library").length())
        val catalog = library.bootstrap("music").getJSONObject("library").getJSONArray("catalog")
        assertEquals(artist, catalog.getJSONObject(0).getJSONArray("artists").getJSONObject(0).getString("id"))
    }

    @Test fun playlistCreationReceiptSurvivesRestartAndRejectsConflictingReplay() {
        val operation = UUID.randomUUID().toString()
        val request = command("create-playlist").put("name", "Fixture playlist")
        val id = library.action("music", request, operation)!!.getJSONObject("playlist").getString("id")
        library.close(); library = LocalLibrary(context, database)
        assertEquals(id, library.action("music", request, operation)!!.getJSONObject("playlist").getString("id"))
        assertEquals(1, library.bootstrap("music").getJSONObject("library").getJSONArray("playlists").length())
        try { library.action("music", command("create-playlist").put("name", "Conflicting name"), operation); fail("Conflicting replay accepted") }
        catch (_: IllegalArgumentException) { }
        assertNotNull(library.receipt(operation))
    }

    @Test fun playlistReorderIsValidatedAndDeletionCascades() {
        val id = library.action("music", command("create-playlist").put("name", "Fixture"))!!.getJSONObject("playlist").getString("id")
        for (media in listOf("abcdefghijk", "lmnopqrstuv")) library.action("music", command("add-playlist-item").put("playlistId", id).put("item", item(media)))
        try { library.action("music", command("reorder-playlist").put("playlistId", id).put("items", JSONArray().put("abcdefghijk"))); fail("Incomplete reorder accepted") }
        catch (_: IllegalArgumentException) { }
        val entries = library.action("music", command("playlist-items").put("playlistId", id))!!.getJSONArray("items")
        assertEquals("abcdefghijk", entries.getJSONObject(0).getString("id"))
        library.action("music", command("reorder-playlist").put("playlistId", id).put("items", JSONArray().put("lmnopqrstuv").put("abcdefghijk")))
        assertEquals("lmnopqrstuv", library.action("music", command("playlist-items").put("playlistId", id))!!.getJSONArray("items").getJSONObject(0).getString("id"))
        library.action("music", command("delete-playlist").put("playlistId", id))
        assertEquals(0, library.bootstrap("music").getJSONObject("library").getJSONArray("playlists").length())
    }

    @Test fun metadataDropsStreamsCredentialsAndNonPublicArtwork() {
        val raw = item().put("url", "https://example.invalid/private-stream").put("headers", JSONObject().put("Authorization", "synthetic-secret"))
            .put("token", "synthetic-secret").put("artwork", "https://example.invalid/private-image")
        val saved = LocalLibrary.metadata(raw)
        assertFalse(saved.has("url")); assertFalse(saved.has("headers")); assertFalse(saved.has("token")); assertFalse(saved.has("artwork"))
        assertEquals("Synthetic song", saved.getString("title"))
        assertTrue(LocalLibrary.publicArtwork("https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg"))
        assertFalse(LocalLibrary.publicArtwork("https://i.ytimg.com.example.invalid/image"))
        assertFalse(LocalLibrary.publicArtwork("https://credential@i.ytimg.com/image"))
    }

    @Test fun historyIsLocalAndClearPreservesLikedMedia() {
        library.action("music", command("set-like").put("mediaId", "abcdefghijk").put("liked", true).put("item", item()))
        library.action("music", command("listening").put("mediaId", "abcdefghijk").put("positionSeconds", 21.5).put("playedSeconds", 20.0))
        assertEquals(21.5, library.bootstrap("music").getJSONObject("library").getJSONArray("history").getJSONObject(0).getDouble("positionSeconds"), 0.001)
        library.action("music", command("clear-history"))
        assertEquals(0, library.bootstrap("music").getJSONObject("library").getJSONArray("history").length())
        assertTrue(library.action("music", command("like-status").put("mediaId", "abcdefghijk"))!!.getBoolean("liked"))
    }

    @Test fun laterPlaybackCheckpointsRefreshActivityWithoutChangingLibraryMembership() {
        val records = LibraryRecords(library.databaseForTests())
        val artists = JSONArray().put(JSONObject().put("id", "UCfixture-artist").put("name", "Fixture creator"))
        fun checkpoint(sequence: Int, seconds: Int, title: String = "Synthetic song") =
            records.progress("music", command("listening").put("mediaId", "abcdefghijk")
                .put("item", item().put("title", title).put("artists", artists)).put("playId", "fixture-play")
                .put("checkpoint", sequence).put("positionSeconds", seconds))

        assertEquals(LibraryRecords.PlaybackChange.Library, checkpoint(1, 12))
        assertEquals(LibraryRecords.PlaybackChange.Position, checkpoint(2, 27))
        assertEquals(LibraryRecords.PlaybackChange.None, checkpoint(2, 40))

        val activity = library.playbackActivity("music")
        val full = library.bootstrap("music").getJSONObject("library")
        for (collection in listOf("history", "positions")) {
            val rows = activity.getJSONArray(collection)
            assertEquals(full.getJSONArray(collection).toString(), rows.toString())
            assertEquals(27.0, rows.getJSONObject(0).getDouble("positionSeconds"), 0.001)
            assertEquals(1, rows.getJSONObject(0).getInt("plays"))
            assertEquals(0, library.playbackActivity("video").getJSONArray(collection).length())
        }
        assertEquals(LibraryRecords.PlaybackChange.Library, checkpoint(3, 35, "Updated title"))
    }

    @Test fun incompletePlaylistRefreshPreservesLastCompleteMirror() {
        val complete = JSONObject().put("complete", true).put("items", JSONArray().put(item()))
        library.replaceMirror("music", "PL-fixture", complete)
        for (page in listOf(JSONObject().put("complete", false).put("items", JSONArray()),
            JSONObject().put("complete", true).put("snapshotSafe", false).put("items", JSONArray()),
            JSONObject().put("complete", true).put("continuation", "more-public-rows").put("items", JSONArray()))) {
            try { library.replaceMirror("music", "PL-fixture", page); fail("Partial snapshot replaced a complete mirror") }
            catch (_: IllegalArgumentException) { }
        }
        assertEquals("abcdefghijk", library.mirror("music", "PL-fixture")!!.getJSONArray("items").getJSONObject(0).getString("id"))
        library.close(); library = LocalLibrary(context, database)
        assertEquals(1, library.mirror("music", "PL-fixture")!!.getJSONArray("items").length())
    }

    @Test fun independentDatabaseHandlesDoNotLoseConcurrentLibraryEdits() {
        val workers = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val jobs = (0 until 2).map { worker -> workers.submit {
                LocalLibrary(context, database).use { store ->
                    for (index in 0 until 20) {
                        val id = "fixture-$worker-$index"
                        store.action("music", command("signal").put("kind", "like").put("subjectId", id).put("item", item(id)))
                    }
                }
            } }
            jobs.forEach { it.get(30, java.util.concurrent.TimeUnit.SECONDS) }
            assertEquals(40, library.bootstrap("music").getJSONObject("library").getJSONArray("likes").length())
        } finally { workers.shutdownNow() }
    }

    @Test fun sparseRefreshAndProgressPreserveKnownDisplayMetadata() {
        library.remember("music", JSONArray().put(item().put("album", "Fixture album")
            .put("artwork", "https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg").put("durationSeconds", 180)))
        library.remember("music", JSONArray().put(JSONObject().put("id", "abcdefghijk").put("durationSeconds", 0)))
        library.action("music", command("listening").put("mediaId", "abcdefghijk").put("positionSeconds", 10))
        val payload = library.bootstrap("music").getJSONObject("library").getJSONArray("history").getJSONObject(0).getJSONObject("payload")
        assertEquals("Fixture album", payload.getString("album"))
        assertEquals("Synthetic song", payload.getString("title"))
        assertEquals(180.0, payload.getDouble("durationSeconds"), 0.001)
        assertTrue(payload.has("artwork"))
    }
}
