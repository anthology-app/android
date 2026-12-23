package com.vysp3r.anthology

import org.junit.Assert.*
import org.junit.Test

class LocalMediaStreamsTest {
    @Test fun generatedManifestBytesAreDetachedAndCannotAccessOtherResources() {
        val original = "<MPD/>".toByteArray()
        val address = LocalMediaStreams.manifest(original)
        original[0] = 0
        assertArrayEquals("<MPD/>".toByteArray(), LocalMediaStreams.manifestBytes(address))
        val copy = LocalMediaStreams.manifestBytes(address)
        copy[0] = 0
        assertArrayEquals("<MPD/>".toByteArray(), LocalMediaStreams.manifestBytes(address))
        assertTrue(LocalMediaStreams.generatedManifest(address))
    }

    @Test fun streamHandlesAreEphemeralAndNeverAcceptAccountHeaders() {
        val address = "https://rr1.googlevideo.com/videoplayback?fixture=true"
        val handle = LocalMediaStreams.register(address, mapOf("User-Agent" to "Synthetic fixture"))
        assertTrue(handle.matches(Regex("[a-f0-9]{32}")))
        assertEquals(address, LocalMediaStreams.address(handle))
        for (headers in listOf(mapOf("Cookie" to "private"), mapOf("Authorization" to "private"), mapOf("User-Agent" to "a\r\nb"))) {
            try { LocalMediaStreams.register(address, headers); fail("Account or malformed headers accepted") }
            catch (_: IllegalArgumentException) { }
        }
    }
}
