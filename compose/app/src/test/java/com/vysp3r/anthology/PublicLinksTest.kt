package com.vysp3r.anthology

import org.junit.Assert.*
import org.junit.Test

class PublicLinksTest {
    @Test fun normalizesPublicIdentitiesAndDiscardsTracking() {
        val target = PublicLinks.parse(" https://youtu.be/abcdefghijk?si=tracking&t=1h2m3s ")
        assertEquals(PublicLinkTarget("video", "video", "abcdefghijk", 3723), target)
        assertEquals("https://www.youtube.com/watch?v=abcdefghijk&t=3723s", PublicLinks.publicUrl(target.id, target.kind, target.mode, target.startSeconds!!.toDouble()))
        assertEquals("playlist", PublicLinks.parse("youtube.com/playlist?list=VLPL1234&si=secret").kind)
        assertEquals("PL1234", PublicLinks.parse("youtube.com/playlist?list=VLPL1234").id)
        assertEquals("album", PublicLinks.parse("https://music.youtube.com/browse/MPRE1234").kind)
    }
    @Test fun acceptsAliasesAndOnlySupportedChannelTabs() {
        assertTrue(PublicLinks.parse("https://www.youtube.com/@musician/videos").needsResolution)
        assertEquals("c/Musician", PublicLinks.parse("https://www.youtube.com/c/Musician/playlists").id)
        assertEquals("artist", PublicLinks.parse("https://music.youtube.com/channel/UC123456/releases").kind)
        val alias = PublicLinks.parse("https://music.youtube.com/@musician?si=tracking")
        assertEquals("https://music.youtube.com/@musician", PublicLinks.canonicalInput(alias))
        reject("https://www.youtube.com/@creator/shorts")
        reject("https://www.youtube.com/@creator/private")
    }
    @Test fun respectsMusicContextAndTimestampAliases() {
        assertEquals("song", PublicLinks.parse("https://music.youtube.com/watch?v=abcdefghijk&start=42").kind)
        assertEquals(42L, PublicLinks.parse("https://www.youtube.com/watch?v=abcdefghijk#t=42s").startSeconds)
        assertEquals("https://music.youtube.com/watch?v=abcdefghijk&t=0s", PublicLinks.publicUrl("abcdefghijk", "song", "music", -1.0))
        assertEquals("https://www.youtube.com/watch?v=abcdefghijk&t=604800s", PublicLinks.publicUrl("abcdefghijk", "video", seconds = 900000.0))
    }
    @Test fun rejectsPrivateUnsupportedAndMalformedLinksBeforeSearch() {
        listOf("file:///private/test", "javascript:alert(1)", "data:text/plain,private", "https://youtube.com.evil/watch?v=abcdefghijk",
            "https://private@youtube.com/watch?v=abcdefghijk", "https://youtube.com:8443/watch?v=abcdefghijk", "https://www.youtube.com/shorts/abcdefghijk",
            "https://youtube.com/watch?v=abcdefghijk&t=1m2h", "https://youtube.com/watch?v=abcdefghijk&t=604801", "https://youtube.com/watch?v=abcdefghijk&t=1m2",
            "https://youtube.com/watch?v=abcdefghijk&t=999999999999999999999999", "https://youtu.be/abcdefghijk/extra").forEach { reject(it) }
        assertTrue(PublicLinks.looksLikeLink("file:///private/test"))
        assertTrue(PublicLinks.looksLikeLink("mailto:private@example.com"))
        assertTrue(PublicLinks.looksLikeLink("youtube.com/watch?v=abcdefghijk"))
        assertFalse(PublicLinks.looksLikeLink("a song about rain"))
    }
    private fun reject(value: String) { assertThrows(IllegalArgumentException::class.java) { PublicLinks.parse(value) } }
}
