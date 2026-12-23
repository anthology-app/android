package com.vysp3r.anthology.features.media

import com.vysp3r.anthology.DownloadPreferences
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.security.MediaPreferencesMigration
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Synthetic device preferences and encrypted queue metadata, without network requests. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class ParityPreferencesTest {
    @Test fun downloadCapRejectsOversizedUnknownAndLiveFormats() {
        fun format(height: Int) = JSONObject().put("height", height).put("hasVideo", true).put("contentLength", 100)
        assertTrue(DownloadPreferences.eligible(format(720), 720))
        assertFalse(DownloadPreferences.eligible(format(1080), 720))
        assertFalse(DownloadPreferences.eligible(format(0), 720))
        assertFalse(DownloadPreferences.eligible(format(360).put("isLive", true), 720))
        assertFalse(DownloadPreferences.eligible(format(360).put("contentLength", -1), 720))
        assertTrue(DownloadPreferences.eligible(JSONObject().put("hasAudio", true).put("contentLength", 100), 720))
    }
    @Test fun independentDestinationsRetainLegacyFallbackAndDoNotChangeExistingManifests() = OfflineDecoderTest().fixture { context, store, owner, device ->
        val prefs = NativeSecurity.prefs(context)
        prefs.edit().putString("media-tree", "content://legacy/tree/base").commit()
        assertEquals("content://legacy/tree/base", DownloadPreferences.destination(prefs, "music").tree)
        prefs.edit().putBoolean("media-destination-video", true).commit()
        assertEquals("", DownloadPreferences.destination(prefs, "video").tree)
        assertEquals("content://legacy/tree/base", DownloadPreferences.destination(prefs, "music").tree)
        prefs.edit().putBoolean("media-destination-music", true).commit()
        val key = OfflineDecoderTest().seed(store, owner, device, "PREFTEST001", "140", "audio.m4a", "audio")
        prefs.edit().putString("media-tree-music", "content://new/tree/folder").commit()
        val args = JSONObject().put("profileId", owner).put("deviceId", device).put("key", key)
        store.offline(args).second.close()
        assertEquals("content://new/tree/folder", DownloadPreferences.destination(prefs, "music").tree)
        assertEquals("", DownloadPreferences.destination(prefs, "video").tree)
    }
    @Test fun restartMemoryChoicesFilterOnlyPersistentQueue() = OfflineDecoderTest().fixture { context, _, owner, _ ->
        val prefs = NativeSecurity.prefs(context)
        val items = JSONArray().put(JSONObject().put("id", "PREFTEST001").put("title", "First").put("type", "song"))
            .put(JSONObject().put("id", "PREFTEST002").put("title", "Second").put("type", "song"))
        val queue = JSONObject().put("items", items).put("index", 1).put("position", 12)
        prefs.edit().putBoolean("remember-queue-$owner", false).commit()
        MediaPreferencesMigration.saveQueue(context, owner, "music", queue)
        var restored = MediaPreferencesMigration.savedQueue(context, owner, "music")!!
        assertEquals(1, restored.getJSONArray("items").length())
        assertEquals("PREFTEST002", restored.getJSONArray("items").getJSONObject(0).getString("id"))
        assertEquals(12.0, restored.getDouble("position"), 0.0)
        assertEquals(2, queue.getJSONArray("items").length())
        prefs.edit().putBoolean("remember-queue-$owner", true).putBoolean("remember-item-$owner", false).commit()
        MediaPreferencesMigration.saveQueue(context, owner, "music", queue)
        restored = MediaPreferencesMigration.savedQueue(context, owner, "music")!!
        assertEquals(2, restored.getJSONArray("items").length())
        assertEquals(0.0, restored.getDouble("position"), 0.0)
        prefs.edit().putBoolean("remember-queue-$owner", false).commit()
        MediaPreferencesMigration.saveQueue(context, owner, "music", queue)
        assertNull(MediaPreferencesMigration.savedQueue(context, owner, "music"))
        assertFalse(prefs.contains("compose-music-session:$owner"))
    }
}
