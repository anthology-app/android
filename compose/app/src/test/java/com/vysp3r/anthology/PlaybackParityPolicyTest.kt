package com.vysp3r.anthology

import org.junit.Assert.*
import org.junit.Test

class PlaybackParityPolicyTest {
    @Test fun unicodeCreatorAliasesAreEncodedAndUnsafePathsAreRejected() {
        assertEquals("https://www.youtube.com/@caf%C3%A9", PublicPlaybackPolicy.creatorAddress("@café"))
        assertEquals("https://www.youtube.com/c/PublicName", PublicPlaybackPolicy.creatorAddress("c/PublicName"))
        assertEquals("https://www.youtube.com/channel/UCfixture", PublicPlaybackPolicy.creatorAddress("UCfixture"))
        for (id in listOf("@name?private=1", "@name#fragment", "../name", "user/name/other", "@name%2Fprivate")) {
            try { PublicPlaybackPolicy.creatorAddress(id); fail("Accepted unsafe alias: $id") } catch (_: IllegalArgumentException) { }
        }
    }
    @Test fun completedLiveRecordingsUseTheOrdinaryRecordingPath() {
        assertTrue(PublicPlaybackPolicy.ongoingLive("LIVE_STREAM"))
        assertTrue(PublicPlaybackPolicy.ongoingLive("AUDIO_LIVE_STREAM"))
        for (kind in listOf("POST_LIVE_STREAM", "POST_LIVE_AUDIO_STREAM", "VIDEO_STREAM", "NONE"))
            assertFalse(kind, PublicPlaybackPolicy.ongoingLive(kind))
    }
    @Test fun captionIdentitiesSurviveRefreshOrderAndDistinguishAutomaticTracks() {
        fun key(language: String, automatic: Boolean = false) = PublicPlaybackPolicy.captionIdentity(language, automatic, language, "text/vtt")
        val before = listOf(key("en"), key("de"), key("en", true))
        val refreshed = before.reversed()
        assertEquals(before[0], refreshed.single { it == before[0] })
        assertNotEquals(key("en"), key("en", true))
        assertNotEquals(key("en"), key("de"))
        assertEquals(32, before[0].length)
    }
    @Test fun captionFetchesStayOnThePublicTimedTextEndpoint() {
        assertTrue(PublicPlaybackPolicy.captionAddress("https://www.youtube.com/api/timedtext?v=fixture&lang=en"))
        for (address in listOf("http://youtube.com/api/timedtext", "https://youtube.com.evil.invalid/api/timedtext",
            "https://evil@youtube.com/api/timedtext", "https://youtube.com/api/player", "https://youtube.com:444/api/timedtext",
            "file:///api/timedtext", "https://youtube.com/api/timedtext#fragment")) assertFalse(address, PublicPlaybackPolicy.captionAddress(address))
    }
    @Test fun preloadCountHonorsOffBoundsQueueOrderAndRepeat() {
        assertTrue(PublicPlaybackPolicy.upcomingIndices(0, 8, "off", 0).isEmpty())
        assertEquals(listOf(3, 4, 5, 6, 7), PublicPlaybackPolicy.upcomingIndices(2, 8, "off", 99))
        assertEquals(listOf(1, 2), PublicPlaybackPolicy.upcomingIndices(0, 3, "off", 5))
        assertEquals(listOf(0, 1), PublicPlaybackPolicy.upcomingIndices(2, 3, "all", 5))
        assertTrue(PublicPlaybackPolicy.upcomingIndices(0, 3, "one", 5).isEmpty())
    }
    @Test fun recommendationAutoplayWaitsForExplicitQueueAndDoesNotRetryASeed() {
        fun eligible(enabled: Boolean = true, local: Boolean = false, repeat: String = "off", index: Int = 1,
            count: Int = 2, playing: Boolean = true, attempted: Boolean = false) =
            PublicPlaybackPolicy.autoplayEligible(enabled, local, repeat, index, count, playing, attempted)
        assertTrue(eligible())
        assertFalse(eligible(index = 0))
        assertFalse(eligible(enabled = false))
        assertFalse(eligible(local = true))
        assertFalse(eligible(repeat = "one"))
        assertFalse(eligible(repeat = "all"))
        assertFalse(eligible(playing = false))
        assertFalse(eligible(attempted = true))
        assertFalse(eligible(index = 499, count = 500))
    }
}
