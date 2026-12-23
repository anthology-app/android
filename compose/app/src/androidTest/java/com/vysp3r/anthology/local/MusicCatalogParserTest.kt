package com.vysp3r.anthology.local

import com.vysp3r.anthology.MusicCatalogParser
import com.vysp3r.anthology.MusicRecordingFallback
import com.vysp3r.anthology.NativeMusicApi
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MusicCatalogParserTest {
    private fun text(value: String) = JSONObject().put("runs", JSONArray().put(JSONObject().put("text", value)))
    private fun catalog(items: JSONArray): JSONObject {
        val shelf = JSONObject().put("musicShelfRenderer", JSONObject().put("title", text("Songs")).put("contents", items))
        val section = JSONObject().put("sectionListRenderer", JSONObject().put("contents", JSONArray().put(shelf)))
        val tab = JSONObject().put("tabRenderer", JSONObject().put("content", section))
        return JSONObject().put("contents", JSONObject().put("singleColumnBrowseResultsRenderer", JSONObject().put("tabs", JSONArray().put(tab))))
    }

    @Test fun artistShelvesKeepDetachedMetadataAndCannotReplaceCompleteMirrorSnapshots() {
        val columns = JSONArray().put(JSONObject().put("musicResponsiveListItemFlexColumnRenderer", JSONObject().put("text", text("Synthetic song"))))
        val song = JSONObject().put("musicResponsiveListItemRenderer", JSONObject().put("flexColumns", columns)
            .put("playlistItemData", JSONObject().put("videoId", "synthetic01"))
            .put("navigationEndpoint", JSONObject().put("watchEndpoint", JSONObject().put("videoId", "synthetic01")))
            .put("menu", JSONObject().put("privateFixture", "must not be retained")))
        val endpoint = JSONObject().put("browseEndpoint", JSONObject().put("browseId", "MPREsyntheticAlbum")
            .put("browseEndpointContextSupportedConfigs", JSONObject().put("browseEndpointContextMusicConfig", JSONObject().put("pageType", "MUSIC_PAGE_TYPE_ALBUM"))))
        val album = JSONObject().put("musicTwoRowItemRenderer", JSONObject().put("title", text("Synthetic album")).put("navigationEndpoint", endpoint))
        val result = MusicCatalogParser.parse("UCsyntheticArtist", catalog(JSONArray().put(song).put(album)))
        val rows = result.getJSONArray("items")
        assertEquals(2, rows.length())
        assertEquals("song", rows.getJSONObject(0).getString("type"))
        assertEquals("album", rows.getJSONObject(1).getString("type"))
        assertEquals("MPREsyntheticAlbum", rows.getJSONObject(1).getString("id"))
        assertFalse(result.getBoolean("complete")); assertFalse(result.getBoolean("snapshotSafe"))
        assertTrue(result.getBoolean("summary"))
        assertFalse(result.toString().contains("privateFixture"))
        assertFalse(result.toString().contains("navigationEndpoint"))
    }

    @Test fun onlyMatchingOfficialRecordingsCanReplaceRestrictedPlaybackBytes() {
        fun recording(id: String, title: String, type: String, artist: String = "UCtestArtist", duration: String = "3:00",
            explicit: Boolean = true): JSONObject {
            val watch = JSONObject().put("videoId", id).put("watchEndpointMusicSupportedConfigs",
                JSONObject().put("watchEndpointMusicConfig", JSONObject().put("musicVideoType", type)))
            val credit = JSONObject().put("text", "Artist").put("navigationEndpoint",
                JSONObject().put("browseEndpoint", JSONObject().put("browseId", artist)))
            val row = JSONObject().put("title", text(title)).put("navigationEndpoint", JSONObject().put("watchEndpoint", watch))
                .put("subtitle", JSONObject().put("runs", JSONArray().put(credit).put(JSONObject().put("text", duration))))
            if (explicit) row.put("badges", JSONArray().put(JSONObject().put("musicInlineBadgeRenderer",
                JSONObject().put("icon", JSONObject().put("iconType", "MUSIC_EXPLICIT_BADGE")))))
            return JSONObject().put("musicResponsiveListItemRenderer", row)
        }
        val rows = JSONArray()
            .put(recording("official001", "À Track (Official Audio)", "MUSIC_VIDEO_TYPE_ATV"))
            .put(recording("unofficial1", "À Track", "MUSIC_VIDEO_TYPE_UGC"))
            .put(recording("otherartist", "À Track", "MUSIC_VIDEO_TYPE_OMV", artist = "UCotherArtist"))
            .put(recording("longversion", "À Track", "MUSIC_VIDEO_TYPE_OMV", duration = "3:12"))
            .put(recording("liveversion", "À Track (Live)", "MUSIC_VIDEO_TYPE_OMV"))
            .put(recording("cleanversio", "À Track", "MUSIC_VIDEO_TYPE_OMV", explicit = false))
        val section = JSONObject().put("sectionListRenderer", JSONObject().put("contents", JSONArray()
            .put(JSONObject().put("musicShelfRenderer", JSONObject().put("contents", rows)))))
        val candidates = MusicCatalogParser.officialRecordings(JSONObject().put("contents", section))
        val original = MusicRecordingFallback.Recording("original001", "À TRACK", setOf("UCtestArtist"), 180.0, true)
        assertEquals(5, candidates.size)
        assertEquals(listOf("official001"), candidates.filter(original::matches).map { it.id })
    }

    @Test fun playbackCanUseOpusWhenTheProviderHasNoAacStream() {
        fun audio(itag: Int, mime: String, codec: String, bitrate: Int) = JSONObject().put("itag", itag)
            .put("mimeType", mime).put("codecs", codec).put("bitrate", bitrate).put("contentLength", 8)
            .put("hasAudio", true).put("hasVideo", false)
        val aac = audio(140, "audio/mp4", "mp4a.40.2", 128_000)
        val opus = audio(251, "audio/webm", "opus", 160_000)
        val other = audio(100, "audio/webm", "unsupported", 250_000)
        assertEquals(140, NativeMusicApi.playbackAudioFormat(JSONObject().put("formats", JSONArray().put(opus).put(aac)), "normal").getInt("itag"))
        assertEquals(251, NativeMusicApi.playbackAudioFormat(JSONObject().put("formats", JSONArray().put(other).put(opus)), "normal").getInt("itag"))
    }
}
