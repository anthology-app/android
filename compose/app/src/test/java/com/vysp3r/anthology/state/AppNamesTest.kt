package com.vysp3r.anthology.state

import org.junit.Assert.assertEquals
import org.junit.Test

class AppNamesTest {
    @Test fun oldDiscoveryAndSavedPinsResolveToCanonicalApps() {
        assertEquals("videos", canonicalAppId("youtube"))
        assertEquals("music", canonicalAppId("youtube-music"))
        for (id in listOf("videos", "music", "mail", "my-youtube-bookmark")) {
            assertEquals(id, canonicalAppId(id))
        }
    }
}
