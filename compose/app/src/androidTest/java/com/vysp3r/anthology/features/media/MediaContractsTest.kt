package com.vysp3r.anthology.features.media

import com.vysp3r.anthology.security.MediaPreferencesMigration
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MediaContractsTest {
    @Test fun importedQueueDropsCapabilitiesAndRestoresPaused() {
        val entry = JSONObject().put("id", "ABCDEFGHIJK").put("title", "Song").put("type", "song")
            .put("artist", "Artist").put("durationSeconds", 80).put("relay", "https://secret.invalid/media")
            .put("handle", "private-handle").put("eligible", true).put("password", "never-copy")
        val queue = JSONObject().put("index", 0).put("position", 999).put("items", JSONArray().put(entry))
        val restored = requireNotNull(MediaPreferencesMigration.normalizeQueue(queue, true))
        assertTrue(restored.getBoolean("paused"))
        assertEquals(80.0, restored.getDouble("position"), 0.0)
        val saved = restored.getJSONArray("items").getJSONObject(0)
        for (key in listOf("relay", "handle", "eligible", "password")) assertFalse(saved.has(key))
    }
    @Test fun removingInvalidCurrentItemDoesNotSelectAnotherSong() {
        val invalid = JSONObject().put("id", "invalid").put("title", "Bad").put("type", "song")
        val valid = JSONObject().put("id", "ABCDEFGHIJK").put("title", "Good").put("type", "song")
        val queue = JSONObject().put("index", 0).put("items", JSONArray().put(invalid).put(valid))
        assertNull(MediaPreferencesMigration.normalizeQueue(queue, true))
        queue.put("index", 1)
        val restored = requireNotNull(MediaPreferencesMigration.normalizeQueue(queue, true))
        assertEquals(0, restored.getInt("index"))
        assertEquals("ABCDEFGHIJK", restored.getJSONArray("items").getJSONObject(0).getString("id"))
    }
    @Test fun exactRenewalRejectsChangedRevisionLengthOrFormat() {
        val expected = JSONObject().put("itag", 140).put("contentLength", 1234).put("contentRevision", "revision-a")
        assertTrue(VideoFormatSession.sameRepresentation(expected, JSONObject(expected.toString())))
        for ((field, value) in listOf("itag" to 141, "contentLength" to 1235, "contentRevision" to "revision-b"))
            assertFalse(VideoFormatSession.sameRepresentation(expected, JSONObject(expected.toString()).put(field, value)))
    }
    @Test fun normalizedBrowseDoesNotTraverseRawProviderTrees() {
        val song = JSONObject().put("id", "ABCDEFGHIJK").put("title", "Song").put("type", "song")
        val page = JSONObject().put("items", JSONArray().put(song)).put("raw", JSONObject().put("items", JSONArray().put(JSONObject(song.toString()).put("id", "ZYXWVUTSRQP"))))
            .put("shelves", JSONArray().put(JSONObject().put("items", JSONArray().put(song))))
        assertEquals(listOf("ABCDEFGHIJK"), MediaDocuments.page(page).map { it.id })
    }
    @Test fun pairedManifestEscapesMetadataAndRefusesOutOfBoundsIndex() {
        fun component(kind: String) = JSONObject().put("mimeType", "$kind/mp4").put("formatId", if (kind == "video") "137" else "140")
            .put("codecs", if (kind == "video") "avc1.640028" else "mp4a.40.2").put("expectedBytes", 1000)
            .put("initRange", JSONObject().put("start", 0).put("end", 99)).put("indexRange", JSONObject().put("start", 100).put("end", 199))
        val pair = JSONObject().put("mediaId", "ABCDEFGHIJK").put("video", component("video")).put("audio", component("audio"))
            .put("metadata", JSONObject().put("durationSeconds", 60))
        val xml = String(OfflineVideoManifest.bytes(pair))
        assertTrue(xml.contains("glasshaven-local://video/ABCDEFGHIJK/audio"))
        assertFalse(xml.contains("https://"))
        pair.getJSONObject("audio").getJSONObject("indexRange").put("end", 1000)
        try { OfflineVideoManifest.bytes(pair); fail("Invalid range accepted") } catch (_: IllegalArgumentException) { }
    }
    @Test fun watchHistoryPreservesServerProgressAndOnlyResumesIncompleteVideos() {
        val record = JSONObject().put("subjectId", "ABCDEFGHIJK").put("positionSeconds", 32).put("durationSeconds", 120)
            .put("payload", JSONObject().put("title", "Fixture").put("type", "video"))
        val value = JSONObject().put("library", JSONObject().put("history", JSONArray().put(record)))
        val item = MediaDocuments.library(value, "history").single()
        assertTrue(item.source.getBoolean("watched"))
        assertEquals(32L, MediaDocuments.resumeSeconds(item))
        assertEquals(0L, MediaDocuments.resumeSeconds(item.copy(source = JSONObject(item.source.toString()).put("positionSeconds", 115))))
        assertEquals(0L, MediaDocuments.resumeSeconds(item.copy(source = JSONObject(item.source.toString()).put("positionSeconds", 4))))
        assertEquals(0L, MediaDocuments.resumeSeconds(item.copy(source = JSONObject(item.source.toString()).put("positionSeconds", -5))))
    }

}
