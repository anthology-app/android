package com.vysp3r.anthology.local

import com.vysp3r.anthology.LocalMediaProvider
import com.vysp3r.anthology.PublicProviderDownloader
import org.junit.Assert.*
import org.junit.Test

class PublicProviderPolicyTest {
    @Test fun onlyPublicProviderHostsUseTheExtractorTransport() {
        assertTrue(PublicProviderDownloader.allowed("https://www.youtube.com/youtubei/v1/player"))
        assertTrue(PublicProviderDownloader.allowed("https://music.youtube.com/youtubei/v1/search"))
        assertTrue(PublicProviderDownloader.allowed("https://rr1---sn.example.googlevideo.com/videoplayback?expire=1"))
        assertFalse(PublicProviderDownloader.allowed("https://home.vysp3r.com/api/dashboard-music"))
        assertFalse(PublicProviderDownloader.allowed("https://youtube.com.evil.invalid/player"))
        assertFalse(PublicProviderDownloader.allowed("https://youtube.com@evil.invalid/player"))
        assertFalse(PublicProviderDownloader.allowed("http://youtube.com/player"))
        assertFalse(PublicProviderDownloader.allowed("https://youtube.com:444/player"))
    }

    @Test fun contentRevisionTracksRepresentationRatherThanExpiringStreamAddress() {
        val original = LocalMediaProvider.revision("syntheticID1", 140, 1234, 900)
        assertEquals(original, LocalMediaProvider.revision("syntheticID1", 140, 1234, 900))
        assertNotEquals(original, LocalMediaProvider.revision("syntheticID1", 140, 1235, 900))
        assertNotEquals(original, LocalMediaProvider.revision("syntheticID1", 141, 1234, 900))
        assertNotEquals(original, LocalMediaProvider.revision("syntheticID1", 140, 1234, 901))
        assertEquals(64, original.length)
    }
}
