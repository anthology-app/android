package com.vysp3r.anthology.features.media

import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.PlaybackPreferences
import com.vysp3r.anthology.PublicCommunity
import com.vysp3r.anthology.PublicCommunityPolicy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Public-service parsers and defaults use synthetic data only; these tests make no live requests. */
class CommunityParityTest {
    private val id = "COMMTEST001"
    private fun segment(category: String, start: Any, end: Any, action: String = "skip") = JSONObject()
        .put("category", category).put("actionType", action).put("segment", JSONArray().put(start).put(end))
    @Test fun categorySelectionAndHighlightsAreIndependentOfSkipRanges() {
        val rows = JSONArray().put(segment("sponsor", 1, 3)).put(segment("intro", 3, 8))
            .put(segment("filler", 8, 10)).put(segment("poi_highlight", 12, 12, "poi"))
            .put(segment("sponsor", "15", "18")).put(segment("sponsor", 100, 90))
        val response = JSONArray().put(JSONObject().put("videoID", id).put("segments", rows))
        val chosen = PublicCommunity.parseSponsors(response, id, setOf("sponsor", "intro"), true)
        assertEquals(listOf("sponsor", "intro", "poi_highlight"), chosen.map { it.category })
        assertEquals(8000L, PublicCommunity.skipTarget(chosen, 1500, 30000))
        assertEquals(12000L, PublicCommunity.highlightTarget(chosen, 8000, 30000))
        assertEquals(listOf(1000L to 3000L), PublicCommunity.parseSegments(response, id))
        assertTrue(PublicCommunity.parseSponsors(response, "OTHERTEST01", PublicCommunityPolicy.categories, true).isEmpty())
    }
    private fun branding(title: JSONObject, thumbnail: JSONObject = JSONObject()) = JSONObject().put(id, JSONObject()
        .put("videoDuration", 100).put("titles", JSONArray().put(title)).put("thumbnails", JSONArray().put(thumbnail)))
    @Test fun deArrowHonorsIdentityRankTrustAndOriginalFlags() {
        val title = JSONObject().put("title", "  A better\nvideo title >  ").put("votes", 0).put("original", false)
        val thumbnail = JSONObject().put("timestamp", 12.5).put("locked", true).put("original", false)
        var parsed = PublicCommunity.parseBranding(branding(title, thumbnail), id)
        assertEquals("A better video title", parsed.title); assertEquals(12.5, parsed.timestampSeconds!!, 0.0)
        assertNull(PublicCommunity.parseBranding(branding(title, thumbnail), "OTHERTEST01").title)
        title.put("original", true)
        parsed = PublicCommunity.parseBranding(branding(title, thumbnail), id)
        assertNull(parsed.title); assertNotNull(parsed.timestampSeconds)
        title.put("original", false).put("votes", -1)
        assertNull(PublicCommunity.parseBranding(branding(title), id).title)
        title.put("locked", true)
        assertNotNull(PublicCommunity.parseBranding(branding(title), id).title)
        thumbnail.put("timestamp", 100)
        assertNull(PublicCommunity.parseBranding(branding(title, thumbnail), id).timestampSeconds)
        title.put("title", "bad\u0000title")
        assertNull(PublicCommunity.parseBranding(branding(title), id).title)
    }
    @Test fun newExternalServicesAndExtraSegmentsAreOffByDefault() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val owner = "synthetic-unconfigured-community-owner"
        assertFalse(PlaybackPreferences.dearrowTitles(context, owner))
        assertFalse(PlaybackPreferences.dearrowThumbnails(context, owner))
        assertFalse(PlaybackPreferences.sponsorHighlights(context, owner))
        assertEquals(setOf("sponsor"), PlaybackPreferences.sponsorCategories(context, owner))
    }
}
