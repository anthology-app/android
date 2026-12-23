package com.vysp3r.anthology.features.media

import org.junit.Assert.*
import org.junit.Test

class DownloadCountCacheTest {
    @Test fun storageWritesAndLikedMembershipInvalidateCount() {
        val cache = DownloadCountCache()
        val ids = setOf("one", "two")
        assertNull(cache.get(4, ids))
        cache.put(4, ids, 1)
        assertEquals(1, cache.get(4, setOf("two", "one")))
        assertNull(cache.get(5, ids))
        assertNull(cache.get(4, setOf("one")))
        assertNull(cache.get(4, setOf("one", "three")))
        cache.put(5, emptySet(), 0)
        assertEquals(0, cache.get(5, emptySet()))
        assertNull(cache.get(4, ids))
    }

    @Test fun cachedMembershipDoesNotAliasMutableCallerSet() {
        val cache = DownloadCountCache()
        val ids = mutableSetOf("one")
        cache.put(1, ids, 1)
        ids.add("two")
        assertNull(cache.get(1, ids))
        assertEquals(1, cache.get(1, setOf("one")))
    }

    @Test fun fastPollingRequiresActiveWorkAndSuccessfulStatus() {
        for (status in listOf("queued", "syncing", "removing")) {
            assertEquals(5_000L, likedDownloadPollMillis(status, failed = false))
            assertEquals(30_000L, likedDownloadPollMillis(status, failed = true))
        }
        for (status in listOf(null, "", "complete", "paused", "cancelled", "unavailable", "unexpected")) {
            assertEquals(30_000L, likedDownloadPollMillis(status, failed = false))
            assertEquals(30_000L, likedDownloadPollMillis(status, failed = true))
        }
    }
}
