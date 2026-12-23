package com.vysp3r.anthology.features.media

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.media3.common.Player
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.ManagedMediaStore
import com.vysp3r.anthology.MusicPlaybackService
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.ui.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** Actual shell/watch/mini transitions with synthetic encrypted local video; no provider access. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class FloatingVideoPlayerTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private fun await(message: String, predicate: () -> Boolean) {
        val end = android.os.SystemClock.elapsedRealtime() + 15000
        while (android.os.SystemClock.elapsedRealtime() < end) {
            var done = false
            compose.runOnIdle { done = predicate() }
            if (done) return
            Thread.sleep(40)
        }
        val state = compose.runOnIdle {
            val engine = NativeVideoSession.player
            "error=${NativeVideoSession.error}, staged=${NativeVideoSession.waitingForMusicHandoff}, " +
                "state=${engine?.playbackState}, intent=${engine?.playWhenReady}, playing=${engine?.isPlaying}, " +
                "suppression=${engine?.playbackSuppressionReason}, mini=${NativeVideoSession.miniVisible}, " +
                "music=${MusicPlaybackService.instance?.snapshot()?.optString("state")}"
        }
        fail("$message; $state")
    }
    @Test fun backTabsExpandAndCloseShareOneRealVideoEngineAndQueue() = retainedPlayer(false)
    @Test fun flipDockRetainsVideoWhileSwitchingTabs() = retainedPlayer(true)
    private fun retainedPlayer(flip: Boolean) = OfflineDecoderTest().fixture(compose.activity) { context, store, owner, device ->
        store.use {
            NativeSecurity.prefs(context).edit().putString("youtube-device-id", device).putString("youtube-music-device-id", device).commit()
            val id = "MINIFIX0001"
            val key = OfflineDecoderTest().seed(store, owner, device, id, "18", "muxed.mp4", "video")
            val entry = MediaDocuments.entry(JSONObject().put("id", id).put("type", "video").put("title", "Synthetic retained mini player")
                .put("manifestKey", key).put("durationSeconds", 4))!!
            val api = NativeApiClient(connectionFactory = { error("Mini-player fixture must never request a provider") })
            var page by mutableStateOf("video")
            var expand by mutableStateOf(true)
            val memories = mutableMapOf<String, ScreenMemory>()
            val frames = AtomicInteger()
            val openedAt = android.os.SystemClock.elapsedRealtime()
            instrumentation.runOnMainSync {
                NativeVideoSession.open(context, owner, entry, listOf(entry), device, api, MediaDownloads(context, owner, device, "video"), paused = true, position = 1200)
                NativeVideoSession.player!!.volume = 0f
                NativeVideoSession.player!!.addListener(object : Player.Listener {
                    override fun onRenderedFirstFrame() {
                        if (frames.incrementAndGet() == 1)
                            android.util.Log.i("ScaleProbe", "firstVideoFrameMs=" + (android.os.SystemClock.elapsedRealtime() - openedAt))
                    }
                })
            }
            val retained = requireNotNull(NativeVideoSession.player)
            compose.setContent {
                CompositionLocalProvider(LocalContext provides context) {
                    AnthologyTheme(layout = if (flip) AppLayout.Compact else AppLayout.Phone) {
                        CompositionLocalProvider(com.vysp3r.anthology.ui.LocalFlip provides flip) {
                        MediaNavigationScaffold(page, page, { page = it }, owner, api, onOpenMusic = { page = "music" },
                            onOpenVideo = { expand = true; page = "video" }, offline = true) {
                            CompositionLocalProvider(LocalScreenMemory provides memories.getOrPut(page) { ScreenMemory() }) {
                                MediaScreen(page, owner, api, {}, offlineReadOnly = true, rootTab = true,
                                    initialWatchExpanded = expand, onWatchExpandedConsumed = { expand = false }, onStorage = {}, onSettings = {})
                            }
                        }
                    }
                }
            }
            }
            await("Expanded watch did not mount a real decoded frame") { NativeVideoSession.watchVisible && retained.playbackState == Player.STATE_READY && frames.get() > 0 }
            android.util.Log.i("ScaleProbe", "videoReadyPssKiB=" + android.os.Debug.getPss())
            compose.onNodeWithText("Now watching").assertIsDisplayed()
            compose.onNodeWithTag("floating-video-player").assertDoesNotExist()
            compose.onAllNodesWithContentDescription("Back").onLast().performClick()
            await("Back did not reveal the floating player") { !NativeVideoSession.watchVisible && NativeVideoSession.miniVisible }
            compose.onNodeWithTag("floating-video-player").assertIsDisplayed()
            if (flip) {
                compose.onNodeWithContentDescription("Next video").assertDoesNotExist()
                compose.onNodeWithContentDescription("More").assertIsDisplayed()
            } else compose.onNodeWithContentDescription("Next video").assertIsNotEnabled()
            compose.runOnIdle {
                assertSame(retained, NativeVideoSession.player)
                assertEquals(listOf(id), NativeVideoSession.queueFor(owner).map { it.id })
                assertFalse(retained.playWhenReady)
                assertTrue(retained.currentPosition >= 1100)
            }
            capture(if (flip) "video-docked" else "video-floating-mini")
            compose.onNodeWithText("Music").performClick()
            compose.onNodeWithTag("floating-video-player").assertIsDisplayed()
            compose.runOnIdle { assertSame(retained, NativeVideoSession.player); assertEquals("music", page) }
            compose.onNodeWithContentDescription("Expand video").performClick()
            await("Expand did not restore the same watch session") { page == "video" && NativeVideoSession.watchVisible && !NativeVideoSession.miniVisible }
            compose.onNodeWithText("Now watching").assertIsDisplayed()
            compose.runOnIdle {
                assertSame(retained, NativeVideoSession.player)
                assertEquals(listOf(id), NativeVideoSession.queueFor(owner).map { it.id })
                assertTrue(retained.currentPosition >= 1100)
                assertFalse(retained.playWhenReady)
            }
            if (flip) {
                compose.onNodeWithContentDescription("Playback settings").assertIsDisplayed()
                compose.onNodeWithContentDescription("Video actions").assertIsDisplayed()
            }
            capture(if (flip) "video-watch" else "video-expanded-from-mini")
            compose.onAllNodesWithContentDescription("Back").onLast().performClick()
            await("Second collapse did not restore the mini player") { NativeVideoSession.miniVisible && !NativeVideoSession.watchVisible }
            compose.onNodeWithContentDescription("Close video").performClick()
            await("Close did not release the retained video session") { NativeVideoSession.player == null && NativeVideoSession.itemFor(owner) == null && !NativeVideoSession.miniVisible }
            compose.onNodeWithTag("floating-video-player").assertDoesNotExist()
            compose.runOnIdle { assertTrue(NativeVideoSession.queueFor(owner).isEmpty()) }
        }
    }
    @Test fun naturallyEndedVideoDismissesMiniAndExplicitSelectionRestartsTheSameEngine() = OfflineDecoderTest().fixture(compose.activity) { context, store, owner, device ->
        store.use {
            NativeSecurity.prefs(context).edit().putBoolean("compose-video-autoplay-$owner", false).commit()
            val id = "MINIEND0001"
            val key = OfflineDecoderTest().seed(store, owner, device, id, "18", "muxed.mp4", "video")
            val entry = MediaDocuments.entry(JSONObject().put("id", id).put("type", "video").put("title", "Synthetic mini-player replay")
                .put("manifestKey", key).put("durationSeconds", 4))!!
            val api = NativeApiClient(connectionFactory = { error("Mini-player replay must never request a provider") })
            val frames = AtomicInteger()
            instrumentation.runOnMainSync {
                NativeVideoSession.watchVisible = false
                NativeVideoSession.open(context, owner, entry, listOf(entry), device, api, MediaDownloads(context, owner, device, "video"), paused = true, position = 3300)
                NativeVideoSession.player!!.volume = 0f
                NativeVideoSession.player!!.addListener(object : Player.Listener {
                    override fun onRenderedFirstFrame() { frames.incrementAndGet() }
                })
            }
            val retained = requireNotNull(NativeVideoSession.player)
            compose.setContent {
                CompositionLocalProvider(LocalContext provides context) {
                    AnthologyTheme(layout = AppLayout.Phone) {
                        MediaNavigationScaffold("video", "video", {}, owner, api, onOpenMusic = {}, offline = true) {
                            androidx.compose.material3.Text("Synthetic browsing while video is collapsed")
                        }
                    }
                }
            }
            await("Collapsed local recording did not prepare a real video frame") { NativeVideoSession.miniVisible && retained.playbackState == Player.STATE_READY && frames.get() > 0 }
            compose.onNodeWithContentDescription("Next video").assertIsNotEnabled()
            compose.onNodeWithContentDescription("Play video").performClick()
            await("The recording did not end naturally through mini-player playback") { retained.playbackState == Player.STATE_ENDED }
            compose.runOnIdle {
                assertSame(retained, NativeVideoSession.player)
                assertEquals(id, NativeVideoSession.itemFor(owner)?.id)
                assertEquals(listOf(id), NativeVideoSession.queueFor(owner).map { it.id })
                assertNull(NativeVideoSession.suggestion)
            }
            await("Completed recording still has a mini-player") { !NativeVideoSession.miniVisible }
            compose.onNodeWithTag("floating-video-player").assertDoesNotExist()
            compose.runOnIdle {
                NativeVideoSession.openSingle(context, owner, entry, device, api, MediaDownloads(context, owner, device, "video"))
            }
            await("Selecting the recording again did not restart from the beginning") { retained.isPlaying && retained.currentPosition in 100L..1999L }
            compose.runOnIdle {
                retained.pause()
                assertSame(retained, NativeVideoSession.player)
                assertEquals(listOf(id), NativeVideoSession.queueFor(owner).map { it.id })
                assertEquals(0, NativeVideoSession.queueIndexFor(owner))
                assertTrue(retained.currentPosition < 2000)
            }
            compose.onNodeWithContentDescription("Next video").assertIsNotEnabled()
        }
    }
    @Test fun newestPlaybackOwnsTheMiniPlayerAndFinishedMusicDoesNotRevealPausedVideo() {
        val context = compose.activity
        val owner = "mini-player-${UUID.randomUUID()}"
        val device = "mini-player-fixture-device"
        val prefs = NativeSecurity.prefs(context)
        val original = prefs.all.toMap()
        val audioId = "MINIAUD0001"
        val videoId = "MINIVID0001"
        val title = "Mini-player music fixture"
        val pending = java.util.concurrent.CountDownLatch(1)
        val resume = java.util.concurrent.CountDownLatch(1)
        val api = NativeApiClient(connectionFactory = {
            pending.countDown()
            resume.await(3, java.util.concurrent.TimeUnit.SECONDS)
            throw java.io.IOException("Synthetic failed video")
        })
        val keys = mutableListOf<String>()
        NativeSecurity.saveGrant(context, JSONObject().put("profileId", owner).put("musicOwner", owner).put("videoOwner", owner))
        prefs.edit().putFloat("music-speed-$owner", .5f).commit()
        ManagedMediaStore(context).use { store ->
            try {
                keys += OfflineDecoderTest().seed(store, owner, device, audioId, "140", "audio.m4a", "audio")
                keys += OfflineDecoderTest().seed(store, owner, device, videoId, "18", "muxed.mp4", "video")
                val video = requireNotNull(MediaDocuments.entry(JSONObject().put("id", videoId)
                    .put("type", "video").put("title", "Mini-player video fixture").put("manifestKey", keys.last())))
                val downloads = MediaDownloads(context, owner, device, "video")
                compose.setContent { AnthologyTheme(layout = AppLayout.Phone) {
                    MediaNavigationScaffold("video", "video", {}, owner, api, onOpenMusic = {}, offline = true) {
                        androidx.compose.material3.Text("Synthetic browsing with two retained players")
                    }
                } }
                compose.runOnIdle { context.startService(Intent(context, MusicPlaybackService::class.java)) }
                await("Music service did not start") { MusicPlaybackService.instance != null }
                val music = requireNotNull(MusicPlaybackService.instance)
                compose.runOnIdle {
                    val song = JSONObject().put("id", audioId).put("title", title).put("type", "song")
                    music.load(JSONObject().put("deviceId", device).put("index", 0).put("background", true)
                        .put("localOnly", true).put("items", JSONArray().put(song)))
                    music.command(JSONObject().put("action", "volume").put("value", 0.0))
                }
                await("Music did not play") { music.snapshot().optString("state") == "playing" }
                compose.onNodeWithText(title).assertIsDisplayed()
                compose.onNodeWithTag("floating-video-player").assertDoesNotExist()

                val missing = requireNotNull(MediaDocuments.entry(JSONObject().put("id", "MINIMISS001")
                    .put("type", "video").put("title", "Unavailable video")))
                compose.runOnIdle { NativeVideoSession.openSingle(context, owner, missing, device, api, downloads) }
                assertTrue(pending.await(3, java.util.concurrent.TimeUnit.SECONDS))
                compose.runOnIdle {
                    assertEquals("playing", music.snapshot().getString("state"))
                    assertTrue(NativeVideoSession.waitingForMusicHandoff)
                    NativeVideoSession.cancelPending()
                    assertFalse(NativeVideoSession.waitingForMusicHandoff)
                    NativeVideoSession.openSingle(context, owner, missing, device, api, downloads)
                }
                resume.countDown()
                await("Missing target did not fail") { NativeVideoSession.error != null }
                compose.runOnIdle {
                    assertEquals("playing", music.snapshot().getString("state"))
                    NativeVideoSession.openSingle(context, owner, video, device, api, downloads)
                    music.handleAudioFocus(android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
                    assertFalse(NativeVideoSession.waitingForMusicHandoff)
                    music.pause()
                    music.handleAudioFocus(android.media.AudioManager.AUDIOFOCUS_GAIN)
                    assertFalse(music.snapshot().getBoolean("playWhenReady"))
                    music.play()
                    NativeVideoSession.openSingle(context, owner, video, device, api, downloads)
                    music.pause()
                    assertFalse(NativeVideoSession.waitingForMusicHandoff)
                    assertFalse(NativeVideoSession.player!!.playWhenReady)
                    music.play()
                    NativeVideoSession.openSingle(context, owner, missing, device, api, downloads)
                }
                compose.runOnIdle {
                    NativeVideoSession.open(context, owner, video, listOf(video), device, api, downloads)
                    NativeVideoSession.player!!.volume = 0f
                }
                await("Video did not take ownership while pausing music") {
                    NativeVideoSession.miniVisible && NativeVideoSession.player?.isPlaying == true &&
                        !music.snapshot().optBoolean("playWhenReady")
                }
                compose.onNodeWithTag("floating-video-player").assertIsDisplayed()
                compose.onNodeWithText(title).assertDoesNotExist()

                compose.runOnIdle {
                    val badSong = JSONObject().put("id", "MINIMISS002").put("title", "Missing song").put("type", "song")
                    music.load(JSONObject().put("deviceId", device).put("index", 0).put("background", true)
                        .put("localOnly", true).put("items", JSONArray().put(badSong)))
                }
                await("Missing song did not fail") { music.snapshot().optString("state") == "error" }
                compose.runOnIdle {
                    assertTrue(NativeVideoSession.player!!.isPlaying)
                    val song = JSONObject().put("id", audioId).put("title", title).put("type", "song")
                    music.load(JSONObject().put("deviceId", device).put("index", 0).put("background", true)
                        .put("localOnly", true).put("items", JSONArray().put(song)))
                    assertTrue(NativeVideoSession.player!!.isPlaying)
                }
                await("Resuming music did not hide the retained video") {
                    !NativeVideoSession.miniVisible && NativeVideoSession.player?.isPlaying == false &&
                        music.snapshot().optString("state") == "playing"
                }
                compose.onNodeWithText(title).assertIsDisplayed()
                compose.onNodeWithTag("floating-video-player").assertDoesNotExist()

                compose.runOnIdle { music.seek(3500) }
                await("The final song did not finish") { music.snapshot().optString("state") == "ended" }
                compose.runOnIdle { music.pause() }
                compose.onNodeWithText(title).assertDoesNotExist()
                compose.onNodeWithTag("floating-video-player").assertDoesNotExist()
            } finally {
                compose.runOnIdle {
                    MusicPlaybackService.instance?.stopPlayback()
                    NativeVideoSession.stop()
                    NativeMusicCoordinator.detach()
                }
                keys.forEach { key -> store.operation("remove", JSONObject().put("profileId", owner)
                    .put("deviceId", device).put("key", key).put("confirmation", "REMOVE DOWNLOAD")) }
                prefs.edit().clear().apply {
                    original.forEach { (key, value) -> when (value) {
                        is String -> putString(key, value)
                        is Boolean -> putBoolean(key, value)
                        is Int -> putInt(key, value)
                        is Long -> putLong(key, value)
                        is Float -> putFloat(key, value)
                        is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
                    } }
                }.commit()
            }
        }
    }
    private fun capture(name: String) {
        compose.waitForIdle()
        val output = File(instrumentation.targetContext.cacheDir, "media-captures").apply { mkdirs() }
        val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try { File(output, "$name.png").outputStream().use { screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }
        finally { screenshot.recycle() }
    }
}
