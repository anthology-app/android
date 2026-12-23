package com.vysp3r.anthology.features.media

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.vysp3r.anthology.ManagedMediaStore
import com.vysp3r.anthology.MusicArtwork
import com.vysp3r.anthology.NativeMediaPairCompletion
import com.vysp3r.anthology.NativeSecurity
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class PairCompletionTest {
    @Test fun selectedVideoAndAudioOnlyCopiesReadTheirOwnBytes() = runBlocking {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val profile = "offline-copy-${UUID.randomUUID()}"
        val directory = File(base.cacheDir, profile).apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = directory
            override fun getSharedPreferences(name: String, mode: Int) = base.getSharedPreferences(profile, mode)
        }
        val device = "offline-fixture-0001"
        val media = "ABCDEFGHIJK"
        val uri = Uri.parse("glasshaven-local://video/$media")
        try {
            NativeSecurity.saveGrant(context, JSONObject().put("profileId", profile)
                .put("musicOwner", "music-$profile").put("videoOwner", "video-$profile"))
            val scheduled = mutableListOf<JSONObject>()
            val downloads = MediaDownloads(context, profile, device, "video", enqueueJob = { scheduled.add(it) })
            val item = MediaEntry(media, "Saved recording", "Fixture channel", "video", true, JSONObject())
            fun format(id: Int, video: Boolean) = JSONObject().put("itag", id).put("hasAudio", true)
                .put("hasVideo", video).put("height", if (video) 360 else 0)
                .put("mimeType", if (video) "video/mp4" else "audio/mp4").put("codecs", if (video) "avc1" else "mp4a")
                .put("contentLength", 4).put("bitrate", 1000).put("contentRevision", "revision")
            val formats = JSONObject().put("formats", JSONArray().put(format(18, true)).put(format(140, false)))
            downloads.enqueue(item, formats)
            downloads.enqueue(item, formats, audioOnly = true)
            assertEquals(2, scheduled.size)
            val videoBytes = byteArrayOf(1, 2, 3, 4)
            val audioBytes = byteArrayOf(5, 6, 7, 8)
            ManagedMediaStore(context).use { store ->
                for ((args, bytes) in scheduled.zip(listOf(videoBytes, audioBytes))) {
                    store.putJobChunk(args, 0, bytes)
                    store.operation("complete", args)
                }
            }

            val copies = downloads.list()
            assertEquals(2, copies.size)
            assertEquals(2, copies.map { it.occurrenceIdentity }.toSet().size)
            val (audio, video) = copies.partition { it.source.optBoolean("audioOnly") }
            val audioOnly = audio.single()
            val fullVideo = video.single()
            assertTrue(audioOnly.source.getString("manifestKey").endsWith("|audio"))
            assertEquals(fullVideo.occurrenceIdentity, downloads.readableVideo(media)?.occurrenceIdentity)
            for ((copy, expected) in listOf(fullVideo to videoBytes, audioOnly to audioBytes)) {
                downloads.openVideo(copy, uri).use { source ->
                    val result = ByteArray(4)
                    assertEquals(result.size, source.readAt(0, result, 0, result.size))
                    assertArrayEquals(expected, result)
                }
            }
            downloads.remove(fullVideo)
            assertNull(downloads.readableVideo(media))
            assertEquals(audioOnly.occurrenceIdentity, downloads.list().single().occurrenceIdentity)
        } finally {
            NativeSecurity.prefs(context).edit().clear().commit()
            directory.deleteRecursively()
        }
    }

    @Test fun workerPairCompletionWaitsForBothVerifiedStreamsAndRejectsForeignOwner() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val fixture = "pair-${UUID.randomUUID()}"
        val directory = File(base.cacheDir, fixture).apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getFilesDir() = directory
            override fun getSharedPreferences(name: String, mode: Int) = base.getSharedPreferences(fixture, mode)
        }
        val owner = "video-$fixture"
        val device = "fixture-device-0001"
        val media = "ABCDEFGHIJK"
        val videoKey = "$owner|$device|$media|137|revision"
        val audioKey = "$owner|$device|$media|140|revision"
        val pairKey = "$owner|$device|pair|$media|137:140|revision"
        fun args(key: String) = JSONObject().put("profileId", owner).put("deviceId", device).put("key", key).put("surface", "video")
        val pair = JSONObject().put("key", pairKey).put("mediaId", media).put("videoKey", videoKey).put("audioKey", audioKey)
            .put("videoFormatId", "137").put("audioFormatId", "140").put("revision", "revision").put("metadata", JSONObject().put("title", "Fixture"))
        try {
            NativeSecurity.saveGrant(context, JSONObject().put("profileId", fixture).put("musicOwner", "music-$fixture").put("videoOwner", owner))
            val store = ManagedMediaStore(context)
            fun begin(key: String, format: String, kind: String) {
                store.operation("begin", args(key).put("manifest", JSONObject().put("mediaId", media).put("formatId", format)
                    .put("revision", "revision").put("kind", kind).put("mimeType", "$kind/mp4").put("expectedBytes", 4).put("chunkSize", 4)))
            }
            begin(videoKey, "137", "video"); begin(audioKey, "140", "audio")
            store.putJobChunk(args(videoKey), 0, byteArrayOf(1, 2, 3, 4))
            store.operation("complete", args(videoKey))
            NativeMediaPairCompletion.complete(store, args(videoKey).put("pair", pair))
            assertEquals(JSONObject.NULL, store.operation("getPair", args(pairKey)))
            store.putJobChunk(args(audioKey), 0, byteArrayOf(5, 6, 7, 8))
            store.operation("complete", args(audioKey))
            NativeMediaPairCompletion.complete(store, args(audioKey).put("pair", pair))
            val complete = store.operation("getPair", args(pairKey)) as JSONObject
            assertEquals("complete", complete.getString("state")); assertEquals(8, complete.getInt("expectedBytes"))
            val artworkTarget = requireNotNull(store.videoArtworkTarget(fixture, device, videoKey, media))
            val bitmap = Bitmap.createBitmap(48, 27, Bitmap.Config.ARGB_8888)
            try {
                assertFalse(store.saveVideoArtwork(fixture, device, videoKey, media, artworkTarget, bitmap) { false })
                assertTrue(store.saveVideoArtwork(fixture, device, videoKey, media, artworkTarget, bitmap) { true })
            } finally { bitmap.recycle() }
            NativeMediaPairCompletion.complete(store, args(audioKey).put("pair", pair))
            assertEquals(8, (store.operation("getPair", args(pairKey)) as JSONObject).getInt("expectedBytes"))
            ManagedMediaStore(context).use { reopened ->
                val recovered = requireNotNull(reopened.videoArtwork(fixture, device, pairKey, media))
                try {
                    val decoded = requireNotNull(MusicArtwork.decode(recovered))
                    try { assertEquals(48, decoded.width); assertEquals(27, decoded.height) }
                    finally { decoded.recycle() }
                } finally { recovered.fill(0) }
                assertNull(reopened.videoArtwork(fixture, device, pairKey, "ZZZZZZZZZZZ"))
                assertNull(reopened.videoArtworkTarget(fixture, device, pairKey, media))
                assertFalse((reopened.operation("get", args(videoKey)) as JSONObject).has("artworkData"))
            }
            val foreign = JSONObject(pair.toString()).put("audioKey", "another-owner|$device|$media|140|revision")
            assertTrue(runCatching { NativeMediaPairCompletion.descriptor(args(videoKey).put("pair", foreign)) }.isFailure)
        } finally {
            NativeSecurity.prefs(context).edit().clear().commit()
            directory.deleteRecursively()
        }
    }
}
