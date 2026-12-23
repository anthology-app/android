package com.vysp3r.anthology.local

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/** Real adapter/SQLite checks; no upstream requests or real library are used. */
class SyncMetadataPrivacyTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val names = mutableListOf<String>()
    private val group = "0123456789abcdef0123456789abcdef"
    private val epoch = "abcdef0123456789abcdef0123456789"
    private fun library() = LocalLibrary(context, "metadata-privacy-${UUID.randomUUID()}.sqlite".also(names::add))
        .apply { syncAttach(group, epoch) }
    private fun item(id: String) = JSONObject().put("id", id).put("type", "video").put("title", "Synthetic $id")
        .put("channelId", "UCsyntheticprivacy").put("channel", "Synthetic creator")
    private fun entities(request: JSONObject) = (0 until request.getJSONArray("changes").length())
        .map { request.getJSONArray("changes").getJSONObject(it) }
    private fun ack(library: LocalLibrary, request: JSONObject) {
        library.syncApply(JSONObject().put("version", 1).put("group_id", group).put("epoch", epoch).put("cursor", 0)
            .put("changes", JSONArray()).put("ack", JSONArray(entities(request).map { it.getString("id") })))
    }
    @After fun clean() { names.forEach(context::deleteDatabase) }

    @Test fun browsingAndSavedQueueDoNotShareCatalogOrKeepSyncPending() = library().use { library ->
        library.remember("video", JSONArray().put(item("abcdefghijk")))
        library.action("video", JSONObject().put("action", "save-queue")
            .put("queue", JSONObject().put("items", JSONArray().put(item("abcdefghijk")))))
        assertTrue(entities(library.syncRequest(false, false)).isEmpty())
        assertEquals(0, library.syncPending())
    }

    @Test fun activityOnlyMetadataFollowsIndependentHistoryAndProgressConsent() = library().use { library ->
        library.action("video", JSONObject().put("action", "playback-progress").put("mediaId", "abcdefghijk")
            .put("item", item("abcdefghijk")).put("playId", "synthetic-play").put("positionSeconds", 20))
        assertTrue(entities(library.syncRequest(false, false)).isEmpty())
        val history = entities(library.syncRequest(true, false)).map { it.getString("entity") }.toSet()
        assertTrue(history.containsAll(setOf("media", "creators", "media_creators", "plays")))
        assertFalse(history.any { it in setOf("sessions", "positions") })
        val progress = entities(library.syncRequest(false, true)).map { it.getString("entity") }.toSet()
        assertTrue(progress.containsAll(setOf("media", "creators", "media_creators", "sessions", "positions")))
        assertFalse(progress.contains("plays"))
    }

    @Test fun aLaterLikePublishesPreviouslyPrivateMetadataAndCreditsWithoutAnotherBrowse() = library().use { library ->
        library.remember("video", JSONArray().put(item("abcdefghijk")).put(item("lmnopqrstuv")))
        assertTrue(entities(library.syncRequest(false, false)).isEmpty())
        library.action("video", JSONObject().put("action", "set-like").put("mediaId", "abcdefghijk")
            .put("liked", true).put("item", item("abcdefghijk")))
        val request = library.syncRequest(false, false)
        val outgoing = entities(request)
        assertTrue(outgoing.any { it.getString("entity") == "likes" })
        assertEquals(setOf("youtube:abcdefghijk"), outgoing.filter { it.getString("entity") == "media" }.map { it.getString("key") }.toSet())
        assertTrue(outgoing.any { it.getString("entity") == "media_creators" })
        ack(library, request)
        assertEquals(0, library.syncPending())
        assertTrue(entities(library.syncRequest(false, false)).isEmpty())
    }
}
