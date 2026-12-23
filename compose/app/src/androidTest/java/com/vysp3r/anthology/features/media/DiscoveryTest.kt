package com.vysp3r.anthology.features.media

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.vysp3r.anthology.RecommendationFeedback
import com.vysp3r.anthology.api.NativeApiClient
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DiscoveryTest {
    private fun item(id: String, creator: String = "UCcreator") = JSONObject().put("id", id).put("title", id)
        .put("type", "video").put("channelId", creator).put("artistId", creator).put("durationSeconds", 200)
    private fun record(item: JSONObject, completed: Boolean, seconds: Double) = JSONObject().put("subjectId", item.getString("id"))
        .put("mediaId", item.getString("id")).put("payload", JSONObject(item.toString()).put("completed", completed).put("positionSeconds", seconds))
        .put("completed", completed).put("positionSeconds", seconds).put("plays", 2).put("updatedAt", System.currentTimeMillis())
    private fun document(): JSONObject {
        val partial = item("abcdefghijk"); val finished = item("bcdefghijkl"); val unplayed = item("cdefghijklm")
        return JSONObject().put("library", JSONObject().put("catalog", JSONArray()).put("recommendationCandidates", JSONArray().put(partial).put(finished).put(unplayed))
            .put("positions", JSONArray().put(record(partial, false, 60.0)).put(record(finished, true, 200.0)))
            .put("history", JSONArray().put(record(partial, false, 60.0)).put(record(finished, true, 200.0)))
            .put("likes", JSONArray()).put("follows", JSONArray()).put("dislikes", JSONArray()).put("hiddenCreators", JSONArray()))
    }
    @Test fun separatesContinueWatchingAndWatchAgainAndRespectsReset() {
        val document = document(); val service = DiscoveryService(NativeApiClient(), "video")
        val shelves = service.local(document).associateBy { it.id }
        assertEquals(listOf("abcdefghijk"), shelves.getValue("continue").items.map { it.id })
        assertEquals(listOf("bcdefghijkl"), shelves.getValue("again").items.map { it.id })
        assertFalse(shelves.getValue("recommendations").items.any { it.id == "bcdefghijkl" })
        document.getJSONObject("library").put("positions", JSONArray())
        assertTrue(service.local(document).none { it.id in setOf("continue", "again") })
    }
    @Test fun dismissalsAndHiddenCreatorsApplyAcrossAllDiscoveryShelves() {
        val document = document(); val library = document.getJSONObject("library")
        library.put("dislikes", JSONArray().put(JSONObject().put("subjectId", "abcdefghijk")))
        assertFalse(RecommendationFeedback.allowed(item("abcdefghijk"), document, "video"))
        assertTrue(DiscoveryService(NativeApiClient(), "video").local(document).flatMap { it.items }.none { it.id == "abcdefghijk" })
        library.put("hiddenCreators", JSONArray().put(JSONObject().put("subjectId", "UCcreator")))
        assertEquals(0, RecommendationFeedback.filter(library.getJSONArray("recommendationCandidates"), document, "video").length())
        assertFalse(RecommendationFeedback.allowed(JSONObject().put("id", "UCcreator").put("type", "channel"), document, "video"))
        assertFalse(RecommendationFeedback.allowed(JSONObject().put("id", "UCcreator").put("type", "artist"), document, "music"))
        assertTrue(DiscoveryService(NativeApiClient(), "video").local(document).isEmpty())
        library.put("dislikes", JSONArray()).put("hiddenCreators", JSONArray())
        assertFalse(DiscoveryService(NativeApiClient(), "video").local(document).isEmpty())
    }
    @Test fun refreshFailureRetainsLocalContentAndOfflineNeverNeedsAConnection() = runBlocking {
        val document = document(); val service = DiscoveryService(NativeApiClient(), "video")
        val before = service.local(document).map { it.id to it.items.map { item -> item.id } }
        // No Context or fixture transport: requests fail locally without opening a connection.
        val after = service.feed(document, refresh = true).map { it.id to it.items.map { item -> item.id } }
        assertEquals(before, after)
        assertTrue(service.offline)
        assertEquals(before, service.feed(document, offline = true).map { it.id to it.items.map { item -> item.id } })
    }
    @Test fun ordinarySearchCatalogDoesNotBecomeRecommendationHistory() {
        val document = document(); val library = document.getJSONObject("library")
        library.put("history", JSONArray()).put("positions", JSONArray()).put("recommendationCandidates", JSONArray())
        library.put("catalog", JSONArray().put(item("efghijklmno")))
        val service = DiscoveryService(NativeApiClient(), "video")
        assertTrue(service.local(document).isEmpty())
        library.getJSONArray("catalog").getJSONObject(0).put("savedInPlaylist", true)
        assertEquals(listOf("efghijklmno"), service.local(document).first { it.id == "recommendations" }.items.map { it.id })
    }
    @Test fun musicMixesApplyFeedbackWithoutMutatingFavorites() {
        val document = document(); val library = document.getJSONObject("library")
        val favorite = item("defghijklmn").put("type", "song")
        library.put("likes", JSONArray().put(JSONObject().put("subjectId", favorite.getString("id")).put("payload", favorite)))
        val service = DiscoveryService(NativeApiClient(), "music")
        assertEquals(listOf("defghijklmn"), service.local(document).first { it.id == "favorites" }.items.map { it.id })
        library.put("dislikes", JSONArray().put(JSONObject().put("subjectId", "defghijklmn")))
        assertTrue(service.local(document).none { it.id == "favorites" })
        assertEquals(1, library.getJSONArray("likes").length())
    }
}
