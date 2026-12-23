package com.vysp3r.anthology

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PublicArtworkTest {
    @Test fun acceptsPublicThumbnailHosts() {
        assertTrue(PublicArtwork.allowed("https://i.ytimg.com/vi/ABCDEFGHIJK/hqdefault.jpg"))
        assertTrue(PublicArtwork.allowed("https://yt3.ggpht.com/public-cover=s240"))
        assertTrue(PublicArtwork.allowed("https://lh3.googleusercontent.com/public-cover"))
    }

    @Test fun rejectsCredentialsRedirectTargetsAndLookalikeHosts() {
        for (address in listOf("http://i.ytimg.com/a", "https://ytimg.com.attacker.test/a",
            "https://attacker.test/ytimg.com", "https://user@i.ytimg.com/a", "https://i.ytimg.com:8443/a",
            "https://i.ytimg.com/a#fragment", "https://home.vysp3r.com/api/artwork/a", "file:///tmp/art.jpg")) {
            assertFalse(address, PublicArtwork.allowed(address))
        }
    }
}
