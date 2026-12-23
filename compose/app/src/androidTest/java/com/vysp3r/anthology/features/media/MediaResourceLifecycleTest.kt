package com.vysp3r.anthology.features.media

import android.content.Context
import android.content.ContextWrapper
import android.media.MediaDataSource
import android.system.Os
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import com.vysp3r.anthology.ManagedMediaStore
import com.vysp3r.anthology.MediaDownloadJobs
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.features.settings.OfflineStorage
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class MediaResourceLifecycleTest {
    private val profile = "resource-${UUID.randomUUID()}"
    private val musicOwner = "music-$profile"
    private val videoOwner = "video-$profile"
    private val device = "resource-fixture-device"
    private lateinit var directory: File
    private lateinit var context: Context

    @Before fun setup() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        directory = File(base.cacheDir, profile).apply { mkdirs() }
        context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = directory
            override fun getSharedPreferences(name: String, mode: Int) = base.getSharedPreferences(profile, mode)
        }
        grant()
        NativeSecurity.prefs(context).edit().putString("youtube-music-device-id", device).putString("youtube-device-id", device).commit()
    }
    private fun grant(id: String = profile) = NativeSecurity.saveGrant(context, JSONObject().put("profileId", id)
        .put("musicOwner", if (id == profile) musicOwner else "music-$id").put("videoOwner", if (id == profile) videoOwner else "video-$id"))
    @After fun cleanup() { NativeSecurity.prefs(context).edit().clear().commit(); directory.deleteRecursively() }
    private fun args(owner: String = videoOwner) = JSONObject().put("profileId", owner).put("deviceId", device)
        .put("key", "$owner|$device|ABCDEFGHIJK|140|revision")
    private fun seed(owner: String = videoOwner): JSONObject {
        val value = args(owner)
        ManagedMediaStore(context).use { store ->
            store.operation("begin", JSONObject(value.toString()).put("manifest", JSONObject().put("mediaId", "ABCDEFGHIJK").put("formatId", "140").put("revision", "revision")
                .put("kind", if (owner == videoOwner) "video" else "audio").put("mimeType", if (owner == videoOwner) "video/mp4" else "audio/mp4")
                .put("expectedBytes", 8).put("chunkSize", 4)))
            store.putJobChunk(value, 0, byteArrayOf(1, 2, 3, 4)); store.putJobChunk(value, 1, byteArrayOf(5, 6, 7, 8))
            store.operation("complete", value)
        }
        return value
    }
    private fun descriptors() = File("/proc/self/fd").listFiles().orEmpty().count { file ->
        try { Os.readlink(file.path).startsWith(directory.path + "/") } catch (_: Exception) { false }
    }
    private fun closed(store: ManagedMediaStore) {
        assertTrue("Store remained usable after its owner closed", runCatching { store.operation("list", args()) }.isFailure)
    }

    @Test fun repeatedDownloadAndStorageReadsCloseTheirDatabasesIncludingFailures() = runBlocking {
        seed()
        val downloads = MediaDownloads(context, profile, device, "video")
        val storage = OfflineStorage(context, profile)
        val item = downloads.list().single()
        downloads.isDownloading(item); storage.load()
        val baseline = descriptors()
        repeat(12) {
            assertEquals(1, downloads.list().size)
            assertFalse(downloads.isDownloading(item))
            assertEquals(1, storage.load().downloads.getValue("video")!!.complete)
        }
        assertEquals("Repeated reads leaked database descriptors", baseline, descriptors())
        grant("other-$profile")
        repeat(4) { assertTrue(runCatching { downloads.list() }.isFailure); storage.load() }
        assertEquals("Rejected reads leaked database descriptors", baseline, descriptors())
        grant()
        val jobs = MediaDownloadJobs(context)
        jobs.close()
        assertTrue(runCatching { jobs.status(item.source.getString("manifestKey")) }.isFailure)
    }

    @Test fun playbackOwnsItsStoreUntilIdempotentCloseAndReleasesOnCloseFailure() {
        for (failClose in listOf(false, true)) {
            lateinit var captured: ManagedMediaStore
            var closes = 0
            val source = ManagedMediaStore.ownedSource(context) { store ->
                captured = store
                object : MediaDataSource() {
                    override fun getSize() = 1L
                    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                        store.operation("list", args()); buffer[offset] = 7; return 1
                    }
                    override fun close() { closes++; if (failClose) throw IOException("fixture close failure") }
                }
            }
            val bytes = ByteArray(1)
            assertEquals(1, source.readAt(0, bytes, 0, 1)); assertEquals(7, bytes[0].toInt())
            assertEquals(failClose, runCatching { source.close() }.isFailure)
            source.close(); assertEquals(1, closes); closed(captured)
            assertTrue(runCatching { source.readAt(0, bytes, 0, 1) }.isFailure)
        }
    }

    @Test fun failingPlaybackOpenClosesStoreBeforePropagatingError() {
        lateinit var captured: ManagedMediaStore
        val failure = runCatching { ManagedMediaStore.ownedSource(context) { captured = it; throw IOException("fixture open failure") } }.exceptionOrNull()
        assertEquals("fixture open failure", failure?.message)
        closed(captured)
    }

    @Test fun distinctVideoOwnerCanReadButProfileSwitchRevokesCachedAndNewChunks() {
        val value = seed()
        ManagedMediaStore.ownedSource(context) { it.offline(value).second }.use { source ->
            val bytes = ByteArray(4)
            assertEquals(4, source.readAt(0, bytes, 0, 4)); assertArrayEquals(byteArrayOf(1, 2, 3, 4), bytes)
            grant("other-$profile")
            assertTrue("Cached chunk bypassed owner authorization", runCatching { source.readAt(0, bytes, 0, 4) }.isFailure)
            assertTrue("New chunk bypassed owner authorization", runCatching { source.readAt(4, bytes, 0, 4) }.isFailure)
            grant()
            assertEquals(4, source.readAt(4, bytes, 0, 4)); assertArrayEquals(byteArrayOf(5, 6, 7, 8), bytes)
        }
    }

    @Test fun storageRevisionChangesOnCompletionAndRemovalButNotListReads() {
        val initial = ManagedMediaStore.revision()
        val value = seed()
        val completed = ManagedMediaStore.revision()
        assertTrue(completed > initial)
        ManagedMediaStore(context).use { store ->
            store.operation("list", args()); store.operation("get", value)
            assertEquals(completed, ManagedMediaStore.revision())
            store.operation("remove", JSONObject(value.toString()).put("confirmation", "REMOVE DOWNLOAD"))
        }
        assertTrue(ManagedMediaStore.revision() > completed)
    }
}
