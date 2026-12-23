package com.vysp3r.anthology.features.media

import org.junit.Assert.*
import org.junit.Test

class MediaRelayPolicyTest {
    @Test fun acceptsPublicProviderMediaAndRejectsRetiredServerAndLookalikeHosts() {
        val path = "/videoplayback?expire=123&public=fixture"
        assertTrue(MediaRelayPolicy.allowed("https://rr1.googlevideo.com$path"))
        assertTrue(MediaRelayPolicy.allowed("https://rr1.googlevideo.com:443$path", "music-visual"))
        listOf("http://rr1.googlevideo.com$path", "https://googlevideo.com.evil.test$path",
            "https://evil.test@rr1.googlevideo.com$path", "https://rr1.googlevideo.com:444$path",
            "https://rr1.googlevideo.com$path#fragment", "https://home.vysp3r.com/api/dashboard-videos/media/legacy",
            "file:///tmp/media.mp4", "https://evil.test$path").forEach {
                assertFalse(it, MediaRelayPolicy.allowed(it))
            }
    }
    @Test fun acceptsOnlyWellFormedProcessLocalManifests() {
        val address = "anthology-dash://" + "a".repeat(32) + "/manifest.mpd"
        assertTrue(MediaRelayPolicy.allowed(address))
        assertTrue(MediaRelayPolicy.allowed(address, "music-visual"))
        for (invalid in listOf(address + "?redirect=x", address + "#fragment", address.replace("manifest.mpd", "elsewhere"),
            address.replace("a".repeat(32), "invalid"))) assertFalse(MediaRelayPolicy.allowed(invalid))
        assertFalse(MediaRelayPolicy.allowed(address, "mail"))
    }
    @Test fun boundedRangesAndShortFinalChunk() {
        assertEquals(Pair(262144, 300000L), MediaRelayPolicy.rangeLength("bytes 0-262143/300000", 0, 262143, null))
        assertEquals(Pair(37856, 300000L), MediaRelayPolicy.rangeLength("bytes 262144-299999/300000", 262144, 524287, 300000))
    }
    @Test fun rejectsChangedRepresentationShiftedAndOversizeRanges() {
        val invalid = listOf(
            { MediaRelayPolicy.rangeLength("bytes 0-262143/300001", 0, 262143, 300000) },
            { MediaRelayPolicy.rangeLength("bytes 1-262143/300000", 0, 262143, null) },
            { MediaRelayPolicy.rangeLength("bytes 0-999999/1000000", 0, 999999, null) },
            { MediaRelayPolicy.rangeLength("bytes */300000", 0, 262143, null) }
        )
        invalid.forEach { operation -> try { operation(); fail("Accepted invalid range") } catch (_: IllegalArgumentException) { } }
    }
}
