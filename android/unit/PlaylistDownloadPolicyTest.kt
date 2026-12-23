package com.vysp3r.anthology
import org.junit.Assert.*
import org.junit.Test
class PlaylistDownloadPolicyTest {
    @Test fun uncertainAndMeteredRoutesNeverAllowAutomaticDownloads() {
        for(connected in listOf(false,true)) for(capability in listOf(false,true)) for(metered in listOf(false,true)) {
            val allowed=PlaylistDownloadPolicy.unmetered(connected,capability,metered)
            assertEquals(connected && capability && !metered,allowed)
        }
    }
    @Test fun removingOneCollectionRetainsSharedSongsAndManualDownloads() {
        val first=setOf("shared","first-only","manually-kept")
        val second=setOf("shared","second-only")
        val playlistOwned=setOf("shared","first-only","second-only")
        val removed=first.filter { PlaylistDownloadPolicy.removable(it,it in playlistOwned,second) }.toSet()
        assertEquals(setOf("first-only"),removed)
        val last=second.filter { PlaylistDownloadPolicy.removable(it,it in playlistOwned,emptySet()) }.toSet()
        assertEquals(setOf("shared","second-only"),last)
        assertFalse(PlaylistDownloadPolicy.removable("manually-kept",false,emptySet()))
    }
    @Test fun sectionAndCollectionKindArePartOfPlanIdentity() {
        val identities = listOf(
            PlaylistDownloadPolicy.selectionIdentity("music", "local", "same-playlist"),
            PlaylistDownloadPolicy.selectionIdentity("video", "local", "same-playlist"),
            PlaylistDownloadPolicy.selectionIdentity("video", "upstream", "same-playlist"))
        assertEquals(3, identities.toSet().size)
        assertTrue(runCatching { PlaylistDownloadPolicy.selectionIdentity("video", "liked", "liked") }.isFailure)
        assertTrue(runCatching { PlaylistDownloadPolicy.selectionIdentity("files", "local", "a") }.isFailure)
        assertTrue(runCatching { PlaylistDownloadPolicy.selectionIdentity("video", "local", "../a") }.isFailure)
    }
}
