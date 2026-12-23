package com.vysp3r.anthology.features.media

import android.content.Context
import android.content.ContextWrapper
import android.media.MediaPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.ManagedMediaStore
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.api.NativeApiClient
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Real AAC/H264 decoding from authenticated encrypted chunks; no network or personal media. */
@UnstableApi
class OfflineDecoderTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)
    private fun await(message: String, predicate: () -> Boolean) {
        val deadline = android.os.SystemClock.elapsedRealtime() + 15000
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            var ready = false
            main { ready = predicate() }
            if (ready) return
            Thread.sleep(50)
        }
        fail(message)
    }
    internal fun fixture(base: Context = instrumentation.targetContext, test: (Context, ManagedMediaStore, String, String) -> Unit) {
        val profile = "decoder-${UUID.randomUUID()}"
        val directory = File(base.cacheDir, profile).apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = directory
            override fun getSharedPreferences(name: String, mode: Int) = base.getSharedPreferences(profile, mode)
        }
        try {
            NativeSecurity.saveGrant(context, JSONObject().put("profileId", profile).put("musicOwner", profile).put("videoOwner", profile))
            test(context, ManagedMediaStore(context), profile, "fixture-device-0001")
        } finally {
            main { NativeVideoSession.stop() }
            NativeSecurity.prefs(context).edit().clear().commit()
            directory.deleteRecursively()
        }
    }
    internal fun seed(store: ManagedMediaStore, profile: String, device: String, id: String, format: String,
        asset: String, kind: String, dash: Boolean = false): String {
        val bytes = instrumentation.context.assets.open("media/$asset").use { it.readBytes() }
        val key = "$profile|$device|$id|$format|fixture-v1"
        val args = JSONObject().put("profileId", profile).put("deviceId", device).put("key", key)
        val manifest = JSONObject().put("mediaId", id).put("formatId", format).put("revision", "fixture-v1")
            .put("kind", kind).put("mimeType", "$kind/mp4").put("expectedBytes", bytes.size).put("chunkSize", 4096)
            .put("metadata", JSONObject().put("title", "Synthetic decoder fixture").put("durationSeconds", 4))
        if (dash) {
            val ranges = JSONObject(instrumentation.context.assets.open("media/ranges.json").bufferedReader().use { it.readText() }).getJSONObject(asset)
            manifest.put("initRange", ranges.getJSONObject("initRange")).put("indexRange", ranges.getJSONObject("indexRange"))
                .put("dashCapable", true).put("codecs", if (kind == "audio") "mp4a.40.2" else "avc1.42C00A")
        }
        store.operation("begin", JSONObject(args.toString()).put("manifest", manifest))
        bytes.asList().chunked(4096).forEachIndexed { index, chunk -> store.putJobChunk(args, index, chunk.toByteArray()) }
        store.operation("complete", args)
        return key
    }
    @Test fun realAacDecoderPlaysAndSeeksEncryptedOfflineSource() = fixture { _, store, profile, device ->
        val key = seed(store, profile, device, "AACFIXTURE1", "140", "audio.m4a", "audio")
        val source = store.offline(JSONObject().put("profileId", profile).put("deviceId", device).put("key", key)).second
        val prepared = CountDownLatch(1)
        var player: MediaPlayer? = null
        try {
            main {
                player = MediaPlayer().apply {
                    setVolume(0f, 0f)
                    setDataSource(source)
                    setOnPreparedListener { prepared.countDown() }
                    prepareAsync()
                }
            }
            assertTrue("AAC decoder did not prepare", prepared.await(15, TimeUnit.SECONDS))
            main { assertTrue(player!!.duration >= 3900); player!!.start() }
            await("AAC position did not advance") { player!!.currentPosition >= 300 }
            main { player!!.pause(); player!!.seekTo(2000) }
            await("AAC seek did not complete") { player!!.currentPosition >= 1900 }
        } finally { main { player?.release() }; source.close() }
    }
    @Test fun existingMusicServiceDecodesLocalQueueAndKeepsPlayingWhenPresentationHides() {
        val base = instrumentation.targetContext
        if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.executeShellCommand("pm grant ${base.packageName} android.permission.POST_NOTIFICATIONS").use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
        val profile = "service-${UUID.randomUUID()}"
        val device = "fixture-device-0001"
        val prefs = NativeSecurity.prefs(base)
        val original = prefs.all.toMap()
        val keys = mutableListOf<String>()
        val store = ManagedMediaStore(base)
        androidx.test.core.app.ActivityScenario.launch(com.vysp3r.anthology.MainActivity::class.java).use { activity ->
            try {
                instrumentation.waitForIdleSync()
                NativeSecurity.saveGrant(base, JSONObject().put("profileId", profile).put("musicOwner", profile).put("videoOwner", profile))
                val ids = listOf("AUDQUEUE001", "AUDQUEUE002")
                ids.forEach { keys.add(seed(store, profile, device, it, "140", "audio.m4a", "audio")) }
                activity.onActivity { it.startService(android.content.Intent(it, com.vysp3r.anthology.MusicPlaybackService::class.java)) }
                await("Music service did not start") { com.vysp3r.anthology.MusicPlaybackService.instance != null }
                main {
                    val service = requireNotNull(com.vysp3r.anthology.MusicPlaybackService.instance)
                    service.load(JSONObject().put("deviceId", device).put("index", 0).put("background", true).put("localOnly", true)
                        .put("items", org.json.JSONArray(ids.map { JSONObject().put("id", it).put("title", "Synthetic queue").put("kind", "audio") })))
                    service.command(JSONObject().put("action", "volume").put("value", 0))
                }
                await("Existing Music service did not decode local AAC") {
                    val state = com.vysp3r.anthology.MusicPlaybackService.instance?.snapshot()
                    state?.optString("state") == "playing" && state.optDouble("position") > .2
                }
                main { com.vysp3r.anthology.MusicPlaybackService.instance!!.visibility(false) }
                await("Hidden Music service did not naturally advance its existing queue") {
                    val state = com.vysp3r.anthology.MusicPlaybackService.instance?.snapshot()
                    state?.optInt("index") == 1 && state.optString("state") == "playing"
                }
                main {
                    val service = com.vysp3r.anthology.MusicPlaybackService.instance!!
                    service.command(JSONObject().put("action", "pause"))
                    assertEquals("paused", service.snapshot().getString("state"))
                    service.visibility(true)
                    assertEquals("paused", service.snapshot().getString("state"))
                }
                val service = com.vysp3r.anthology.MusicPlaybackService.instance!!
                fun field(name: String, value: Any?) { service.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(service, value) }
                val publications = java.util.concurrent.atomic.AtomicInteger()
                val previousObserver = com.vysp3r.anthology.MusicPlaybackService.nativeObserver
                main { com.vysp3r.anthology.MusicPlaybackService.nativeObserver = { publications.incrementAndGet() } }
                try {
                    Thread.sleep(5500)
                    assertEquals("Paused playback must not emit periodic progress", 0, publications.get())
                    main { service.seek(500) }
                    await("Paused seek must publish its completed position") { publications.get() >= 2 && service.snapshot().optDouble("position") >= .4 }
                    publications.set(0)
                    Thread.sleep(5500)
                    assertEquals("A paused seek must not restart idle polling", 0, publications.get())
                    main { service.play() }
                    await("Resume must restart progress sampling") { publications.get() > 1 && service.snapshot().optString("state") == "playing" }
                    main { service.pause() }
                } finally { main { com.vysp3r.anthology.MusicPlaybackService.nativeObserver = previousObserver } }
                for (liked in listOf(false, true)) {
                    main {
                        val currentId = service.snapshot().getJSONObject("item").getString("id")
                        field("localOnly", false); field("networkAvailable", true)
                        field("likeKey", "$profile:$currentId"); field("likeRefreshAt", Long.MAX_VALUE)
                        field("liked", liked); field("likeBusy", false); field("likeAction", "music-like:fixture-$liked")
                        service.javaClass.getDeclaredMethod("publish", Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(service, true)
                    }
                    // notify() is asynchronous; wait for the OS to replace the old notification.
                    await("Android did not post the current heart state") {
                        val notification = (base.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager).activeNotifications.firstOrNull { it.id == 7312 }?.notification
                        notification?.actions?.size == 4 && notification.actions[3].title.toString() == if (liked) "Remove from Liked songs" else "Like song"
                    }
                    main {
                        val notification = (base.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager).activeNotifications.single { it.id == 7312 }.notification
                        @Suppress("DEPRECATION") val token = notification.extras.getParcelable<android.media.session.MediaSession.Token>(android.app.Notification.EXTRA_MEDIA_SESSION)!!
                        val controls = android.media.session.MediaController(base, token).playbackState!!.customActions
                        assertEquals(1, controls.size)
                        assertEquals("music-like:fixture-$liked", controls.single().action)
                        assertEquals(if (liked) com.vysp3r.anthology.R.drawable.ic_music_heart else com.vysp3r.anthology.R.drawable.ic_music_heart_outline, controls.single().icon)
                        service.onStartCommand(android.content.Intent(base, com.vysp3r.anthology.MusicPlaybackService::class.java).setAction("music-like:stale"), 0, 1)
                        assertEquals(liked, service.javaClass.getDeclaredField("liked").apply { isAccessible = true }.get(service))
                    }
                }
                main {
                    field("localOnly", true)
                    service.stopPlayback()
                    assertEquals("stopped", service.snapshot().getString("state"))
                }
            } finally {
                main { com.vysp3r.anthology.MusicPlaybackService.instance?.stopPlayback() }
                keys.forEach { key -> runCatching { store.operation("remove", JSONObject().put("profileId", profile).put("deviceId", device).put("key", key).put("confirmation", "REMOVE DOWNLOAD")) } }
                // Restore every pre-test preference byte/value, including offline unlock material.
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

    @Test fun muxedAndPairedDashDecodeThroughRetainedVideoQueueAndTeardown() = fixture { context, store, profile, device ->
        val muxedId = "MUXFIXTURE1"; val pairId = "DASHFIXTURE"
        val muxed = seed(store, profile, device, muxedId, "18", "muxed.mp4", "video")
        val video = seed(store, profile, device, pairId, "137", "video-dash.mp4", "video", true)
        val audio = seed(store, profile, device, pairId, "140", "audio-dash.mp4", "audio", true)
        val pairKey = "$profile|$device|pair|$pairId|137:140|fixture-v1"
        store.operation("completePair", JSONObject().put("profileId", profile).put("deviceId", device).put("key", pairKey)
            .put("pair", JSONObject().put("mediaId", pairId).put("videoKey", video).put("audioKey", audio)
                .put("videoFormatId", "137").put("audioFormatId", "140").put("revision", "fixture-v1")
                .put("metadata", JSONObject().put("durationSeconds", 4))))
        fun entry(id: String, key: String, paired: Boolean) = requireNotNull(MediaDocuments.entry(JSONObject()
            .put("id", id).put("type", "video").put("title", "Decoder fixture").put("manifestKey", key).put("paired", paired)))
        val items = listOf(entry(muxedId, muxed, false), entry(pairId, pairKey, true))
        var transport: NativeApiClient? = null
        main {
            transport = NativeApiClient(connectionFactory = { throw AssertionError("Offline playback must never open a network connection") })
            NativeVideoSession.open(context, profile, items[0], items, device, transport!!, MediaDownloads(context, profile, device, "video"))
            NativeVideoSession.player!!.volume = 0f
        }
        await("Muxed fixture did not decode") { NativeVideoSession.player?.playbackState == Player.STATE_READY && NativeVideoSession.player!!.currentPosition >= 250 }
        var retained: Player? = null
        main {
            retained = NativeVideoSession.player
            // Presentation may disappear/reappear: opening the same item must retain the engine and position.
            NativeVideoSession.open(context, profile, items[0], items, device, transport!!, MediaDownloads(context, profile, device, "video"))
            assertSame(retained, NativeVideoSession.player)
            NativeVideoSession.next()
        }
        await("Paired DASH fixture did not decode") { NativeVideoSession.itemFor(profile)?.id == pairId && NativeVideoSession.player?.playbackState == Player.STATE_READY && NativeVideoSession.player!!.currentPosition >= 250 }
        main { assertSame(retained, NativeVideoSession.player); NativeVideoSession.player!!.seekTo(2000) }
        await("Paired DASH seek did not complete") { NativeVideoSession.player!!.currentPosition >= 1900 }
        main {
            transport!!.invalidateSession()
            NativeVideoSession.stop()
            assertNull(NativeVideoSession.player)
            assertNull(NativeVideoSession.itemFor(profile))
            assertTrue(NativeVideoSession.queueFor(profile).isEmpty())
        }
    }
}
