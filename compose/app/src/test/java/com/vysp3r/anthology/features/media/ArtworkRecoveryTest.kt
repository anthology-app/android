package com.vysp3r.anthology.features.media

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CancellationException
import com.vysp3r.anthology.api.NativeApiException
import org.junit.Assert.*
import org.junit.Test

class ArtworkRecoveryTest {
    @Test fun librarySongsRecoverArtworkRegardlessOfLegacyType() {
        for (type in listOf("song", "video", "audio", "track")) assertEquals("song", musicArtworkType(type, true))
        assertEquals("music-video", musicArtworkType("music-video", true))
        assertEquals("artist", musicArtworkType("artist", false))
        assertEquals("album", musicArtworkType("album", false))
        assertEquals("playlist", musicArtworkType("playlist", false))
    }

    @Test fun expiredLinkGetsOneFreshCapability() = runBlocking {
        val requests = mutableListOf<String>()
        var refreshes = 0
        val bytes = loadArtworkWithRecovery("old", fresh = { refreshes++; "new" }, load = {
            requests.add(it)
            if (it == "old") throw NativeApiException(410, "expired", false)
            byteArrayOf(1)
        }, wait = {})
        assertEquals(listOf("old", "new"), requests)
        assertEquals(1, refreshes)
        assertArrayEquals(byteArrayOf(1), bytes)
    }
    @Test fun cancellationAndRevocationNeverRetry() = runBlocking {
        for (error in listOf(CancellationException(), NativeApiException(401, "expired", false), NativeApiException(403, "denied", false))) {
            var refreshes = 0
            try {
                loadArtworkWithRecovery("old", fresh = { refreshes++; "new" }, load = { throw error }, wait = {})
                fail("Expected failure")
            } catch (caught: Exception) { assertSame(error, caught) }
            assertEquals(0, refreshes)
        }
    }
    @Test fun temporaryFailuresHaveABoundedRetry() = runBlocking {
        var requests = 0
        try {
            loadArtworkWithRecovery("old", fresh = { "new" }, load = { requests++; throw NativeApiException(503, "busy", true) }, wait = {})
            fail("Expected failure")
        } catch (_: NativeApiException) { assertEquals(2, requests) }
    }
}
