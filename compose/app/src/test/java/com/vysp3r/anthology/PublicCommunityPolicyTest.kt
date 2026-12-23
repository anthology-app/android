package com.vysp3r.anthology

import org.junit.Assert.*
import org.junit.Test

class PublicCommunityPolicyTest {
    @Test fun highlightsNeverAutoSkipAndOverlapsResolveInOneSeek() {
        val segments = listOf(SponsorSegment(2000, 5000), SponsorSegment(1000, 3000),
            SponsorSegment(8000, 8000, category = "poi_highlight", highlight = true))
        assertEquals(5000L, PublicCommunityPolicy.skipTarget(segments, 1500, 10000))
        assertEquals(8000L, PublicCommunityPolicy.skipTarget(segments, 8000, 10000))
        assertEquals(8000L, PublicCommunityPolicy.highlightTarget(segments, 5000, 10000))
        assertNull(PublicCommunityPolicy.highlightTarget(segments, 7500, 10000))
    }
    @Test fun segmentsForDifferentRecordingsOrBeyondTheEndDoNotSeek() {
        assertEquals(1500L, PublicCommunityPolicy.skipTarget(listOf(SponsorSegment(1000, 5000, 120000)), 1500, 10000))
        assertEquals(1500L, PublicCommunityPolicy.skipTarget(listOf(SponsorSegment(1000, 11000)), 1500, 10000))
        assertEquals(5000L, PublicCommunityPolicy.skipTarget(listOf(SponsorSegment(1000, 5000, 11000)), 1500, 10000))
    }
    @Test fun generatedThumbnailUrlsHaveAnExactSeparateAllowlist() {
        val address = VideoBranding(timestampSeconds = 12.5).thumbnailUrl("COMMTEST001")!!
        assertEquals("https://dearrow-thumb.ajay.app/api/v1/getThumbnail?videoID=COMMTEST001&time=12.5", address)
        assertTrue(PublicCommunityPolicy.validThumbnailUrl(address))
        assertTrue(PublicCommunityPolicy.validThumbnailUrl(VideoBranding(timestampSeconds = 0.0).thumbnailUrl("COMMTEST001")!!))
        for (invalid in listOf(address.replace("https:", "http:"), address + "&private=secret", address + "#fragment",
            address.replace("dearrow-thumb.ajay.app", "evil@dearrow-thumb.ajay.app"), address.replace("12.5", "86400"),
            address.replace("12.5", "NaN"), address.replace("12.5", "1e3"), address.replace("12.5", "-1")))
            assertFalse(invalid, PublicCommunityPolicy.validThumbnailUrl(invalid))
        assertNull(VideoBranding(timestampSeconds = Double.NaN).thumbnailUrl("COMMTEST001"))
        assertNull(VideoBranding(timestampSeconds = 86400.0).thumbnailUrl("COMMTEST001"))
        assertNull(VideoBranding(timestampSeconds = 1.0).thumbnailUrl("invalid"))
    }
}
