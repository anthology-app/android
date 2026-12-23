package com.vysp3r.anthology.features.media

import org.junit.Assert.*
import org.junit.Test

class ArtworkMemoryCacheTest {
    @Test fun byteBudgetEvictsLeastRecentlyUsedAndReplacementAccountsOnce() {
        val cache = ArtworkMemoryCache<String>(8, 64)
        cache.put("a", "a", 4); cache.put("b", "b", 4)
        assertEquals("a", cache.get("a"))
        cache.put("c", "c", 4)
        assertNull(cache.get("b")); assertEquals("a", cache.get("a"))
        cache.put("a", "small", 1); cache.put("d", "d", 3)
        assertEquals("small", cache.get("a")); assertEquals("c", cache.get("c")); assertEquals("d", cache.get("d"))
    }
    @Test fun entriesOversizeAndClearRemainBounded() {
        val cache = ArtworkMemoryCache<String>(100, 2)
        cache.put("a", "a", 1); cache.put("b", "b", 1); cache.put("c", "c", 1)
        assertNull(cache.get("a"))
        cache.put("c", "too big", 101); assertNull(cache.get("c"))
        assertEquals("b", cache.get("b"))
        cache.clear(); assertNull(cache.get("b"))
        cache.put("d", "d", 100); assertEquals("d", cache.get("d"))
    }
}
