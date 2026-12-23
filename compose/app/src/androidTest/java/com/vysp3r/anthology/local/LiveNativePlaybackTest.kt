package com.vysp3r.anthology.local

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.*
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.features.media.*
import com.vysp3r.anthology.ui.AnthologyTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Opt-in end-to-end public playback and a short, complete audio download. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class LiveNativePlaybackTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun directMusicVideoAndCompleteOfflineDownloadNeedNoAccount() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveProvider") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = compose.activity
        awaitPublicProviderNetwork(context)
        val owner = NativeSecurity.ensureLocal(context)
        val profile = owner.getString("profileId")
        val device = "public-probe-" + java.util.UUID.randomUUID()
        NativeSecurity.prefs(context).edit().putString(LegacyMediaKeys.MUSIC_DEVICE_ID, device)
            .putString(LegacyMediaKeys.VIDEOS_DEVICE_ID, device).remove("media-tree").remove("media-external")
            .putBoolean("media-enabled", true).commit()
        instrumentation.uiAutomation.executeShellCommand("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS").close()
        val media = "jNQXAC9IVRw" // A short public recording keeps the full-download probe small.
        val provider = LocalMediaProvider(context)
        val prepared = provider.request("music", JSONObject().put("action", "prepare").put("mediaId", media).put("quality", "low"))
        val item = prepared.getJSONObject("item")
        var downloadKey: String? = null
        fun main(action: () -> Unit) = instrumentation.runOnMainSync(action)
        fun await(label: String, condition: () -> Boolean) {
            val deadline = System.currentTimeMillis() + 30000
            while (System.currentTimeMillis() < deadline) {
                var ready = false
                main { ready = condition() }
                if (ready) return
                Thread.sleep(50)
            }
            fail("Timed out waiting for $label")
        }
        compose.setContent { AnthologyTheme {
            NativeVideoSession.player?.let { VideoSurface(it, Modifier.fillMaxSize()) }
        } }
        try {
            main { context.startService(Intent(context, MusicPlaybackService::class.java)) }
            await("music service") { MusicPlaybackService.instance != null }
            val service = requireNotNull(MusicPlaybackService.instance)
            fun loadMusic(local: Boolean) = main {
                service.load(JSONObject().put("deviceId", device).put("index", 0).put("background", false).put("localOnly", local)
                    .put("items", JSONArray().put(JSONObject(item.toString()).put("kind", "audio"))))
                service.command(JSONObject().put("action", "volume").put("value", 0))
            }
            loadMusic(false)
            await("direct music playback") { service.snapshot().optString("state") == "playing" }
            val videoItem = requireNotNull(MediaDocuments.entry(JSONObject(item.toString()).put("type", "video")))
            val api = NativeApiClient(context)
            var videoFrame = false
            main {
                NativeVideoSession.open(context, profile, videoItem, listOf(videoItem), device, api,
                    MediaDownloads(context, profile, device, "video"))
                NativeVideoSession.player!!.addListener(object : androidx.media3.common.Player.Listener {
                    override fun onRenderedFirstFrame() { videoFrame = true }
                })
            }
            compose.waitForIdle()
            await("direct rendered video playback") { videoFrame && NativeVideoSession.player?.isPlaying == true }
            main { assertFalse("Starting video must pause music", service.snapshot().getBoolean("playWhenReady")); NativeVideoSession.stop() }

            val format = prepared.getJSONObject("selected")
            assertTrue("Probe download exceeds its intended bound", format.getLong("contentLength") <= 4 * 1024 * 1024)
            val key = "${owner.getString("musicOwner")}|$device|$media|${format.getInt("itag")}|${format.getString("contentRevision")}".also { downloadKey = it }
            val args = JSONObject().put("profileId", owner.getString("musicOwner")).put("deviceId", device)
                .put("key", key).put("surface", "music")
            ManagedMediaStore(context).use { store ->
                val manifest = JSONObject().put("mediaId", media).put("formatId", format.getInt("itag").toString())
                    .put("revision", format.getString("contentRevision")).put("kind", "audio").put("mimeType", format.getString("mimeType"))
                    .put("codecs", format.optString("codecs")).put("expectedBytes", format.getLong("contentLength"))
                    .put("chunkSize", 1024 * 1024).put("metadata", LocalLibrary.metadata(item))
                store.operation("begin", JSONObject(args.toString()).put("manifest", manifest))
                NativeMediaDownloader.download(context, store, args, { true })
                assertEquals("complete", (store.operation("get", args) as JSONObject).getString("state"))
            }
            loadMusic(true)
            await("downloaded music playback") { service.snapshot().optString("state") == "playing" && service.snapshot().optBoolean("localOnly") }
            assertFalse(NativeApiClient(context).hasSessionCookie())
        } finally {
            main { NativeVideoSession.stop(); MusicPlaybackService.instance?.stopPlayback() }
            downloadKey?.let { key -> ManagedMediaStore(context).use { store ->
                store.operation("remove", JSONObject().put("profileId", owner.getString("musicOwner")).put("deviceId", device)
                    .put("key", key).put("confirmation", "REMOVE DOWNLOAD"))
            } }
        }
    }
}
