package com.vysp3r.anthology.features.settings

import androidx.activity.ComponentActivity
import androidx.compose.material3.Surface
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import com.vysp3r.anthology.*
import com.vysp3r.anthology.security.LegacyStorageMigration
import com.vysp3r.anthology.ui.AnthologyTheme
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*

class OfflineStorageTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val profile = "storage-${java.util.UUID.randomUUID()}"
    private val device = "storage-fixture-device"
    private fun grant(id: String = profile) = NativeSecurity.saveGrant(context, JSONObject().put("profileId", id).put("musicOwner", id).put("videoOwner", "video-$id"))
    @Before fun seed() {
        grant()
        NativeSecurity.prefs(context).edit().putString("youtube-music-device-id", device).putString("youtube-device-id", device).remove("media-tree").remove("media-external").commit()
        LegacyStorageMigration(context).use { cache ->
            for (path in listOf("/api/dashboard-profile-mail", "/api/dashboard-contacts", "/api/dashboard-rss")) {
                val key = if (path.endsWith("mail")) "native:music-artwork:fixture" else "api:$path"
                cache.writeCacheRecord(JSONObject().put("id", "$profile\u0000$key").put("profileId", profile).put("key", key)
                    .put("envelope", JSONObject().put("version", 1).put("iv", "0".repeat(16)).put("ciphertext", "synthetic")))
            }
        }
        ManagedMediaStore(context).use { store ->
        val args = JSONObject().put("profileId", profile).put("deviceId", device).put("key", "$profile|$device|ABCDEFGHIJK|140|revision")
        store.operation("begin", JSONObject(args.toString()).put("manifest", JSONObject().put("mediaId", "ABCDEFGHIJK").put("formatId", "140").put("revision", "revision")
            .put("kind", "audio").put("mimeType", "audio/mp4").put("expectedBytes", 8).put("chunkSize", 8).put("metadata", JSONObject().put("title", "Saved test song"))))
        store.putJobChunk(args, 0, ByteArray(8)); store.operation("complete", args)
        }
    }
    @After fun cleanup() {
        grant()
        context.cacheDir.resolve("public-artwork/settings-test").delete()
        LegacyStorageMigration(context).use { it.clearCache(profile) }
        ManagedMediaStore(context).use { it.operation("cleanup", JSONObject().put("profileId", profile).put("deviceId", device).put("confirmation", "REMOVE ALL DEVICE MEDIA")) }
    }
    @Test fun selectiveAppClearAndMissingStorageRemainProfileBound() = runBlocking {
        val storage = OfflineStorage(context, profile)
        val browsingThumbnail = context.cacheDir.resolve("public-artwork/settings-test")
        browsingThumbnail.parentFile!!.mkdirs()
        browsingThumbnail.writeBytes(ByteArray(13))
        val before = storage.load()
        assertEquals(8L, before.downloads.getValue("music")!!.bytes)
        assertEquals(1, before.downloads.getValue("music")!!.complete)
        assertEquals("Ready offline", storage.list("music").single().source.getString("downloadState"))
        assertTrue(before.browsingArtworkBytes!! >= 13)
        storage.clearBrowsingArtwork()
        assertFalse(browsingThumbnail.exists())
        assertEquals(before.offlineArtworkBytes, storage.load().offlineArtworkBytes)
        browsingThumbnail.writeBytes(ByteArray(13))
        storage.clearApp("music-artwork")
        val after = storage.load()
        assertTrue(browsingThumbnail.exists())
        assertTrue(after.browsingArtworkBytes!! >= 13)
        assertFalse(after.apps!!.getJSONObject("usage").has("music-artwork"))
        assertTrue(after.apps.getJSONObject("usage").has("contacts"))
        assertEquals(before.downloads, after.downloads)
        assertTrue(after.appBytes!! < before.appBytes!!)
        grant("other-$profile")
        try { storage.clearApp("music-artwork"); fail("Wrong owner accepted") } catch (_: IllegalArgumentException) {}
        assertNull(storage.load().totalBytes)
        grant()
        NativeSecurity.prefs(context).edit().remove("youtube-device-id").commit()
        assertNull(storage.load().downloads["video"])
        assertNull(storage.load().totalBytes)
    }
    @Test fun storageNavigationCleanupAndDownloadManagement() {
        compose.setContent { AnthologyTheme { Surface { OfflineSettingsScreen(profile, {}) } } }
        ready()
        compose.onNodeWithText("File downloads").assertDoesNotExist()
        compose.onNodeWithText("Offline readiness").assertDoesNotExist()
        compose.onNodeWithText("Prepare now").assertDoesNotExist()
        capture("overview")
        compose.onNodeWithText("Maximum video download resolution").performScrollTo().assertExists()
        compose.onNodeWithText("Video download destination").performScrollTo().assertExists()
        compose.onNodeWithText("Music download destination").performScrollTo().performClick()
        compose.onNodeWithText("Choose folder…").assertExists()
        capture("destination")
        compose.onNodeWithText("Cancel").performScrollTo().performClick()
        for (label in listOf("Mail", "RSS", "Contacts", "Calendar")) compose.onNodeWithText(label).assertDoesNotExist()
        compose.onNodeWithText("Offline Music artwork").performScrollTo().performClick()
        ready()
        compose.onNodeWithText("Clear offline Music artwork").performScrollTo().performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Music downloads").performScrollTo().performClick()
        // Routine refresh is intentionally silent; wait for loaded content, not a retired status label.
        compose.waitUntil(8000) { compose.onAllNodesWithText("Saved test song").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Saved test song").performScrollTo().performClick()
        compose.onNodeWithText("Remove download").performScrollTo().performClick()
        compose.onNodeWithText("Remove").performClick()
        compose.waitUntil(8000) { compose.onAllNodesWithText("Download removed.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("No music downloads saved.").assertExists()
        capture("downloads-empty")
    }
    @Test fun downloadsShortcutOpensTheSharedListAndKeepsStorageReachable() {
        var openedStorage = false
        compose.setContent {
            AnthologyTheme { Surface {
                OfflineSettingsScreen(profile, {}, openStorageFromDownloads = { openedStorage = true })
            } }
        }
        compose.waitUntil(8000) { compose.onAllNodesWithText("Saved test song").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Downloads").assertExists()
        compose.onNodeWithText("Storage").performClick()
        compose.runOnIdle { assertTrue(openedStorage) }
    }

    @Test fun combinedDownloadsShowsWhichLibraryCouldNotBeRead() {
        NativeSecurity.prefs(context).edit().remove("youtube-device-id").commit()
        compose.setContent {
            AnthologyTheme { Surface {
                OfflineSettingsScreen(profile, {}, openStorageFromDownloads = {})
            } }
        }
        ready()
        compose.onNodeWithText("Video downloads could not be read. Reconnect its storage and refresh.").assertExists()
        compose.onNodeWithText("Saved test song").assertExists()
        compose.onNodeWithText("No downloads saved.").assertDoesNotExist()
    }

    @Test fun downloadListUpdatesWhenBytesAreSavedAndDownloadCompletes() {
        compose.setContent { AnthologyTheme { Surface {
            OfflineSettingsScreen(profile, {}, openStorageFromDownloads = {})
        } } }
        compose.waitUntil(8000) { compose.onAllNodesWithText("Saved test song").fetchSemanticsNodes().isNotEmpty() }
        val args = JSONObject().put("profileId", profile).put("deviceId", device)
            .put("key", "$profile|$device|NEWDLOAD001|140|revision")
        ManagedMediaStore(context).use { store ->
            store.operation("begin", JSONObject(args.toString()).put("manifest", JSONObject().put("mediaId", "NEWDLOAD001")
                .put("formatId", "140").put("revision", "revision").put("kind", "audio").put("mimeType", "audio/mp4")
                .put("expectedBytes", 8).put("chunkSize", 4).put("metadata", JSONObject().put("title", "Live download fixture"))))
            store.putJobChunk(args, 0, ByteArray(4))
            compose.waitUntil(8000) {
                compose.onAllNodesWithText("4 B / 8 B · Incomplete", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Retry").assertExists()
            store.putJobChunk(args, 1, ByteArray(4))
            store.operation("complete", args)
        }
        compose.waitUntil(8000) {
            compose.onAllNodesWithText("Ready offline", substring = true).fetchSemanticsNodes().size == 2
        }
        compose.onNodeWithText("Retry").assertDoesNotExist()
    }

    private fun ready() {
        // Quiet refresh has no loading label; its real action gate becomes enabled only after load().
        compose.waitUntil(8000) {
            compose.onAllNodesWithContentDescription("Refresh storage").fetchSemanticsNodes().any {
                !it.config.contains(androidx.compose.ui.semantics.SemanticsProperties.Disabled)
            }
        }
    }
    private fun capture(name: String) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return
        val directory = java.io.File(context.cacheDir, "storage-captures").apply { mkdirs() }
        java.io.File(directory, "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}
