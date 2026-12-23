package com.vysp3r.anthology.local

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/** Disposable fixture-only portable archive, occurrence, privacy and feedback checks. */
class LibraryParityTest {
    private val context=ApplicationProvider.getApplicationContext<Context>()
    private val names=mutableListOf<String>()
    private fun library()=LocalLibrary(context,"parity-${UUID.randomUUID()}.sqlite".also { names+=it })
    private fun command(action:String)=JSONObject().put("action",action)
    private fun item(id:String="abcdefghijk")=JSONObject().put("id",id).put("type","video").put("title","Straße synthetic video").put("channelId","UCfixture").put("channel","Fixture creator").put("durationSeconds",120)
    @After fun cleanup() { names.forEach(context::deleteDatabase) }
    @Test fun portableRoundTripPreservesDuplicateOccurrencesAndDeviceOwnershipStaysOut() {
        library().use { source -> library().use { target ->
            val id=source.action("video",command("create-playlist").put("name","Synthetic playlist"))!!.getJSONObject("playlist").getString("id")
            repeat(2) { source.action("video",command("add-playlist-item").put("playlistId",id).put("item",item().put("url","https://example.invalid/signed?token=synthetic"))) }
            source.action("video",command("set-like").put("mediaId","abcdefghijk").put("liked",true).put("item",item()))
            val archive=source.exportBackup(false)
            assertFalse(archive.contains("example.invalid")); assertFalse(archive.contains("download_owners")); assertFalse(archive.contains("sync_meta")); assertFalse(archive.contains("pairing"))
            assertEquals("anthology-library",JSONObject(archive).getString("format"))
            assertTrue(target.importBackup(archive)>0); assertEquals(0,target.importBackup(archive))
            val restored=target.action("video",command("playlist-items").put("playlistId",id))!!.getJSONArray("items")
            assertEquals(2,restored.length()); assertNotEquals(restored.getJSONObject(0).getString("entryId"),restored.getJSONObject(1).getString("entryId"))
            assertEquals(1,target.bootstrap("video").getJSONObject("library").getJSONArray("likes").length())
            assertTrue(target.syncPending()>0)
        } }
    }
    @Test fun invalidArchiveCannotPartiallyImportMediaLikesOrPreferences() {
        library().use { source -> library().use { target ->
            source.action("video",command("set-like").put("mediaId","abcdefghijk").put("liked",true).put("item",item()))
            val archive=JSONObject(source.exportBackup(false))
            archive.getJSONArray("likes").put(JSONObject().put("media","unknown0000").put("mode","video"))
            try { target.importBackup(archive.toString()); fail("Unknown reference accepted") } catch(_:IllegalArgumentException) { }
            assertEquals(0,target.bootstrap("video").getJSONObject("library").getJSONArray("likes").length())
            assertEquals(0,target.bootstrap("video").getJSONObject("library").getJSONArray("catalog").length())
            assertEquals(0,target.syncPending())
        } }
    }
    @Test fun duplicateReorderingUsesOccurrencesAndMirrorsRejectEdits() {
        library().use { store ->
            val id=store.action("video",command("create-playlist").put("name","Fixture"))!!.getJSONObject("playlist").getString("id")
            repeat(2) { store.action("video",command("add-playlist-item").put("playlistId",id).put("item",item())) }
            val before=store.action("video",command("playlist-items").put("playlistId",id))!!.getJSONArray("items")
            val first=before.getJSONObject(0).getString("entryId"); val second=before.getJSONObject(1).getString("entryId")
            store.action("video",command("reorder-playlist").put("playlistId",id).put("items",JSONArray().put(second).put(first)))
            assertEquals(second,store.action("video",command("playlist-items").put("playlistId",id))!!.getJSONArray("items").getJSONObject(0).getString("entryId"))
            store.action("video",command("remove-playlist-item").put("playlistId",id).put("entryId",first))
            assertEquals(second,store.action("video",command("playlist-items").put("playlistId",id))!!.getJSONArray("items").getJSONObject(0).getString("entryId"))
            store.replaceMirror("video","PLfixture",JSONObject().put("complete",true).put("items",JSONArray().put(item())))
            val mirrorId=store.databaseForTests().rawQuery("SELECT id FROM playlists WHERE service_id='PLfixture'",emptyArray()).use { it.moveToFirst(); it.getString(0) }
            for(action in listOf("add-playlist-item","remove-playlist-item","reorder-playlist","rename-playlist","delete-playlist")) {
                try { store.action("video",command(action).put("playlistId",mirrorId).put("name","Changed").put("item",item()).put("items",JSONArray()).put("subjectId","abcdefghijk")); fail("Mirror accepted $action") } catch(_:IllegalArgumentException) { }
            }
            val saved=store.action("video",command("mirror-items").put("browseId","PLfixture"))!!
            assertTrue(saved.getBoolean("readOnly")); assertEquals(1,saved.getJSONArray("items").length())
        }
    }
    @Test fun collectionHistoryHonorsPauseAndClearsWithSharedHistory() {
        library().use { store ->
            fun touch(id:String) { store.action("music",command("touch-collection").put("item",JSONObject().put("id",id).put("title",id).put("type","album"))) }
            store.action("music",command("pause-history").put("paused",true)); touch("MPREpaused")
            assertEquals(0,store.bootstrap("music").getJSONObject("library").getJSONArray("recentCollections").length())
            store.action("music",command("pause-history").put("paused",false)); repeat(28) { touch("MPREfixture$it") }
            assertEquals(24,store.bootstrap("music").getJSONObject("library").getJSONArray("recentCollections").length())
            store.action("music",command("clear-history"))
            assertEquals(0,store.bootstrap("music").getJSONObject("library").getJSONArray("recentCollections").length())
        }
    }
    @Test fun historyPausePreservesPlaysPositionsAndQueueCheckpoints() {
        library().use { store ->
            fun checkpoint(seconds: Double, id: String = "abcdefghijk", play: String = "fixture-session", count: Int = 1) {
                store.action("video", command("playback-progress").put("mediaId", id).put("item", item(id))
                    .put("playId", play).put("checkpoint", count).put("positionSeconds", seconds))
            }
            fun queue(seconds: Double, id: String = "abcdefghijk") = store.action("video", command("save-queue")
                .put("queue", JSONObject().put("items", JSONArray().put(item(id))).put("index", 0).put("position", seconds)))
            checkpoint(30.0)
            queue(30.0)
            store.action("music", command("pause-history").put("paused", true))
            checkpoint(65.0, count = 2)
            checkpoint(15.0, "lmnopqrstuv", "paused-play")
            val library = store.bootstrap("video").getJSONObject("library")
            assertEquals(1L, library.getJSONArray("history").getJSONObject(0).getLong("plays"))
            assertEquals(1, library.getJSONArray("positions").length())
            assertEquals(30.0, library.getJSONArray("positions").getJSONObject(0).getDouble("positionSeconds"), 0.0)
            queue(65.0)
            assertEquals(30.0, store.action("video", command("queue"))!!.getDouble("position"), 0.0)
            queue(15.0, "lmnopqrstuv")
            assertEquals(0.0, store.action("video", command("queue"))!!.getDouble("position"), 0.0)
            store.action("video", command("set-watched").put("mediaId", "abcdefghijk").put("watched", true))
            assertTrue(store.bootstrap("video").getJSONObject("library").getJSONArray("positions").getJSONObject(0).getBoolean("completed"))
            store.action("music", command("pause-history").put("paused", false))
            checkpoint(80.0, "lmnopqrstuv", "paused-play", 2)
            assertEquals(2, store.bootstrap("video").getJSONObject("library").getJSONArray("history").length())
        }
    }

    @Test fun searchHistoryIsBoundedIndependentAndExcludedFromSyncAndBackup() {
        library().use { store ->
            fun suggestions(mode: String, query: String) = store.action(mode, command("suggestions").put("query", query))!!
                .getJSONArray("suggestions").let { values -> (0 until values.length()).map(values::getJSONObject) }
            store.rememberSearch("music", "Straße synthetic search")
            store.rememberSearch("music", "STRASSE synthetic search")
            store.rememberSearch("video", "Video fixture search")
            store.rememberSearch("music", "https://youtu.be/abcdefghijk")
            store.rememberSearch("music", "control\ncharacters")
            assertEquals("STRASSE synthetic search", suggestions("music", "").single().getString("text"))
            assertEquals("Video fixture search", suggestions("video", "").single().getString("text"))
            store.action("music", command("create-playlist").put("name", "Strasse playlist"))
            store.action("music", command("set-like").put("mediaId", "abcdefghijk").put("liked", true).put("item", item()))
            assertEquals(listOf("history", "library", "library"), suggestions("music", "Straße").map { it.getString("source") })
            assertEquals(false to false, store.searchPreferences())
            store.configureSearch(paused = true, live = true)
            store.rememberSearch("music", "Query withheld by search pause")
            assertEquals(1, suggestions("music", "").size)
            assertEquals(true to true, store.searchPreferences())
            assertFalse(store.historyPaused())
            store.action("music", command("pause-history").put("paused", true))
            store.configureSearch(paused = false)
            val pending = store.syncPending()
            repeat(60) { store.rememberSearch("music", "Synthetic private query $it") }
            assertEquals(pending, store.syncPending())
            assertEquals(50, store.databaseForTests().rawQuery("SELECT COUNT(*) FROM android_search_queries WHERE mode='music'", emptyArray())
                .use { it.moveToFirst(); it.getInt(0) })
            assertFalse(store.exportBackup(true).contains("Synthetic private query"))
            assertFalse(store.exportBackup(true).contains("live_search_suggestions"))
            val query = suggestions("music", "").first().getString("text")
            store.action("music", command("remove-search-query").put("query", query))
            assertFalse(suggestions("music", "").any { it.getString("text") == query })
            store.clearSearchHistory()
            assertTrue(suggestions("video", "").isEmpty())
            assertTrue(suggestions("music", "").isEmpty())
        }
    }

    @Test fun upgradeFromSchemaTenPreservesLibraryAndCreatesSearchHistory() {
        val name = "parity-schema-${UUID.randomUUID()}.sqlite".also { names += it }
        LocalLibrary(context, name).use { store ->
            store.action("video", command("set-like").put("mediaId", "abcdefghijk").put("liked", true).put("item", item()))
            store.databaseForTests().apply {
                execSQL("DROP TABLE android_search_queries")
                execSQL("DROP TABLE android_library_pins")
                version = 10
            }
        }
        LocalLibrary(context, name).use { store ->
            assertEquals(12, store.databaseForTests().version)
            assertEquals(1, store.bootstrap("video").getJSONObject("library").getJSONArray("likes").length())
            store.rememberSearch("video", "Schema migration fixture")
            assertEquals("Schema migration fixture", store.action("video", command("suggestions"))!!
                .getJSONArray("suggestions").getJSONObject(0).getString("text"))
        }
    }
    @Test fun feedbackUsesSharedRowsAndResetPreservesLikes() {
        library().use { store ->
            store.action("video",command("set-like").put("mediaId","abcdefghijk").put("liked",true).put("item",item()))
            store.action("video",command("hide-creator").put("creatorId","UCfixture").put("item",JSONObject().put("id","UCfixture").put("type","channel").put("title","Fixture")))
            store.action("video",command("signal").put("kind","dislike").put("subjectId","abcdefghijk").put("item",item()))
            val library=store.bootstrap("video").getJSONObject("library")
            assertEquals(1,library.getJSONArray("hiddenCreators").length()); assertEquals(1,library.getJSONArray("dislikes").length())
            store.action("video",command("reset-recommendations"))
            val reset=store.bootstrap("video").getJSONObject("library")
            assertEquals(0,reset.getJSONArray("hiddenCreators").length()); assertEquals(0,reset.getJSONArray("dislikes").length()); assertEquals(1,reset.getJSONArray("likes").length())
        }
    }
    @Test fun recommendationResetClearsBothCachesAndRejectsLateFetchWithoutDeletingLibrary() {
        library().use { store ->
            store.action("video",command("set-like").put("mediaId","abcdefghijk").put("liked",true).put("item",item()))
            store.action("video",command("playback-progress").put("mediaId","abcdefghijk").put("item",item()).put("playId","synthetic-play").put("positionSeconds",20))
            val unrelated=item("lmnopqrstuv").put("url","https://example.invalid/private?token=synthetic")
            for(route in listOf("music","video")) {
                val generation=store.bootstrap(route).getJSONObject("library").getLong("recommendationGeneration")
                assertTrue(store.action(route,command("cache-recommendations").put("expectedGeneration",generation).put("items",JSONArray().put(unrelated)))!!.getBoolean("ok"))
                val cache=store.bootstrap(route).getJSONObject("library").getJSONArray("recommendationCandidates")
                assertEquals(1,cache.length()); assertFalse(cache.getJSONObject(0).has("url"))
            }
            val before=store.bootstrap("video").getJSONObject("library").getLong("recommendationGeneration")
            val pending=store.syncPending()
            store.action("video",command("cache-recommendations").put("expectedGeneration",before).put("items",JSONArray().put(unrelated)))
            assertEquals(pending,store.syncPending())
            store.action("music",command("reset-recommendations"))
            for(route in listOf("music","video")) {
                val library=store.bootstrap(route).getJSONObject("library")
                assertEquals(0,library.getJSONArray("recommendationCandidates").length()); assertEquals(before+1,library.getLong("recommendationGeneration"))
            }
            val stale=store.action("video",command("cache-recommendations").put("expectedGeneration",before).put("items",JSONArray().put(unrelated)))!!
            assertFalse(stale.getBoolean("ok")); assertTrue(stale.getBoolean("stale"))
            val kept=store.bootstrap("video").getJSONObject("library")
            assertEquals(0,kept.getJSONArray("recommendationCandidates").length()); assertEquals(1,kept.getJSONArray("likes").length()); assertEquals(1,kept.getJSONArray("history").length())
            val backup=store.exportBackup(true)
            assertFalse(backup.contains("lmnopqrstuv")); assertFalse(backup.contains("recommendationGeneration"))
        }
    }
    @Test fun portablePreferencesUseEffectiveDeviceKeysAndNeverEnableCommunity() {
        val prefs=context.getSharedPreferences("backup-fixture-${UUID.randomUUID()}",Context.MODE_PRIVATE)
        val adapter=LibraryBackupPreferences(prefs,"synthetic")
        try {
            prefs.edit().putBoolean("remember-item-synthetic",false).putInt("music-preload-synthetic",3).apply()
            val output=JSONObject().put("remember_playback","true").put("sponsorblock","true"); adapter.exportInto(output)
            assertEquals("false",output.getString("remember_playback")); assertEquals("3",output.getString("music_preload")); assertFalse(output.has("sponsorblock"))
            adapter.restore(JSONObject().put("remember_playback","true").put("remember_queue","false").put("autoplay_video","true").put("theater_mode","true").put("download_height","720").put("sponsorblock","true").put("return_youtube_dislike","true"))
            assertFalse(prefs.getBoolean("remember-item-synthetic",true)); assertFalse(prefs.getBoolean("remember-queue-synthetic",true)); assertTrue(prefs.getBoolean("compose-video-autoplay-synthetic",false)); assertTrue(prefs.getBoolean("video-theater-synthetic",false)); assertEquals(720,prefs.getInt("download-video-height",0)); assertFalse(prefs.contains("sponsorblock-synthetic")); assertFalse(prefs.contains("return-dislike-synthetic"))
        } finally { prefs.edit().clear().commit() }
    }
    @Test fun localSearchCasefoldsAndRetainsMatchingDuplicateOccurrences() {
        val a=item().put("entryId","first"); val b=item().put("entryId","second")
        assertEquals(2,LocalLibrarySearch.filter(listOf(a,b),"STRASSE fixture").size)
        assertEquals("second",LocalLibrarySearch.filter(listOf(a,b),"synthetic")[1].getString("entryId"))
    }
}
