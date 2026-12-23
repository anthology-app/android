package com.vysp3r.anthology.features.media

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.LocalMediaStreams
import com.vysp3r.anthology.api.NativeApiClient
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.util.UUID

/** Cache/index privacy and byte reuse against memory-only synthetic sources; no provider requests. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class VideoPlaybackBufferTest {
    private val first = "https://rr1.googlevideo.com/videoplayback?sig=synthetic_secret_a&expire=1"
    private val renewed = "https://rr1.googlevideo.com/videoplayback?sig=synthetic_secret_b&expire=2"
    private val replaced = "https://rr1.googlevideo.com/videoplayback?sig=synthetic_secret_c&expire=3"
    private val redirected = "https://rr2.googlevideo.com/videoplayback?sig=synthetic_redirect_secret"
    private val bytes = ByteArray(48 * 1024) { (it % 251).toByte() }
    private fun format(address: String, revision: String = "synthetic-revision-a", length: Int = bytes.size, live: Boolean = false) = JSONObject()
        .put("itag", 18).put("relay", address).put("contentLength", length).put("contentRevision", revision).put("isLive", live)
    private fun session() = VideoFormatSession(NativeApiClient(connectionFactory = { error("Buffer fixture must not request a provider") }), "BUFFTEST001", "fixture-device-0001")
    private fun fixture(action: (Context, File) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(base.cacheDir, "buffer-fixture-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getCacheDir() = directory
        }
        try { action(context, directory) } finally { directory.deleteRecursively() }
    }
    private fun factory(requests: MutableList<Uri>, content: ByteArray = bytes): DataSource.Factory = DataSource.Factory {
        object : DataSource {
            private var offset = 0
            private var remaining = 0
            private var current: Uri? = null
            override fun addTransferListener(listener: TransferListener) = Unit
            override fun getUri() = current
            override fun open(spec: DataSpec): Long {
                requests += spec.uri
                require(spec.position <= content.size)
                offset = spec.position.toInt()
                remaining = if (spec.length == C.LENGTH_UNSET.toLong()) content.size - offset else minOf(content.size - offset, spec.length.toInt())
                current = Uri.parse(redirected)
                return remaining.toLong()
            }
            override fun read(target: ByteArray, destinationOffset: Int, length: Int): Int {
                if (length == 0) return 0
                if (remaining == 0) return C.RESULT_END_OF_INPUT
                val count = minOf(remaining, length)
                content.copyInto(target, destinationOffset, offset, offset + count)
                offset += count; remaining -= count
                return count
            }
            override fun close() { current = null }
        }
    }
    private fun read(source: DataSource, address: String): ByteArray {
        try {
            source.open(DataSpec.Builder().setUri(address).setLength(bytes.size.toLong()).build())
            val output = ByteArrayOutputStream(); val chunk = ByteArray(4096)
            while (true) { val count = source.read(chunk, 0, chunk.size); if (count == C.RESULT_END_OF_INPUT) break; check(count > 0); output.write(chunk, 0, count) }
            return output.toByteArray()
        } finally { source.close() }
    }
    @Test fun renewedCapabilitiesReuseOpaqueRepresentationKeysWithoutPersistingAnySignedUrl() = fixture { context, directory ->
        val requests = mutableListOf<Uri>()
        val session = session(); session.remember(format(first))
        val firstKey = session.cacheKey(Uri.parse(first))!!
        assertTrue(firstKey.matches(Regex("[a-f0-9]{64}")))
        VideoPlaybackBuffer(context).use { buffer ->
            assertArrayEquals(bytes, read(buffer.source(factory(requests), session::cacheKey) { true }, first))
            session.remember(format(renewed))
            assertEquals(firstKey, session.cacheKey(Uri.parse(renewed)))
            assertArrayEquals(bytes, read(buffer.source(factory(requests), session::cacheKey) { true }, renewed))
            assertEquals("Renewing an exact representation should reuse the cached bytes", listOf(Uri.parse(first)), requests)
            session.remember(format(replaced, revision = "synthetic-revision-b"))
            assertNotEquals(firstKey, session.cacheKey(Uri.parse(replaced)))
            assertArrayEquals(bytes, read(buffer.source(factory(requests), session::cacheKey) { true }, replaced))
            assertEquals(listOf(Uri.parse(first), Uri.parse(replaced)), requests)
        }
        assertTrue("Normal release must remove the session cache", directory.resolve("video-playback").listFiles().orEmpty().isEmpty())
        // Inspect committed cache/index files separately before normal release removes the directory.
        val buffer = VideoPlaybackBuffer(context)
        try {
            read(buffer.source(factory(requests), session::cacheKey) { true }, replaced)
            for (file in directory.walkTopDown().filter { it.isFile }) {
                val data = file.readBytes().toString(Charsets.ISO_8859_1)
                for (capability in listOf("googlevideo.com", "synthetic_secret", "synthetic_redirect_secret"))
                    assertFalse("A signed/redirected capability entered ${file.name}", file.name.contains(capability) || data.contains(capability))
            }
        } finally { buffer.close() }
    }
    @Test fun manifestsCaptionsLiveStreamsAndUnidentifiedRepresentationsCannotEnterTheDiskCache() {
        val session = session()
        session.remember(format(first, length = -1))
        assertNull(session.cacheKey(Uri.parse(first)))
        session.remember(format(renewed).put("contentRevision", ""))
        assertNull(session.cacheKey(Uri.parse(renewed)))
        assertNull(session.cacheKey(Uri.parse("https://www.youtube.com/api/timedtext?v=fixture")))
        val manifest = LocalMediaStreams.manifest("<MPD/>".toByteArray())
        session.rememberDash(JSONObject().put("selected", format(first)).put("audio", format(renewed).put("itag", 140)).put("manifestUrl", manifest))
        assertNull(session.cacheKey(Uri.parse(manifest)))
        assertNotNull(session.cacheKey(Uri.parse(first)))
        session.remember(format(replaced, live = true))
        assertNull(session.cacheKey(Uri.parse(first)))
        assertNull(session.cacheKey(Uri.parse(replaced)))
    }
    @Test fun releasedClosedRevokedAndInterruptedConsumersCannotReadEvenAlreadyCachedBytes() = fixture { context, _ ->
        val requests = mutableListOf<Uri>()
        val session = session(); session.remember(format(first))
        val buffer = VideoPlaybackBuffer(context)
        var authorized = true
        val source = buffer.source(factory(requests), session::cacheKey) { authorized }
        try {
            read(source, first)
            source.open(DataSpec.Builder().setUri(first).setLength(bytes.size.toLong()).build())
            authorized = false
            try { source.read(ByteArray(8), 0, 8); fail("Read after owner revocation") } catch (_: IOException) { }
            source.close()
            try { source.open(DataSpec(Uri.parse(first))); fail("Opened after owner revocation") } catch (_: IOException) { }
            authorized = true
            source.open(DataSpec.Builder().setUri(first).setLength(bytes.size.toLong()).build())
            Thread.currentThread().interrupt()
            try { source.read(ByteArray(8), 0, 8); fail("Cancelled consumer read cached bytes") } catch (_: InterruptedIOException) { }
            finally { Thread.interrupted() }
            source.close()
            try { source.read(ByteArray(8), 0, 8); fail("Read after source close") } catch (_: IOException) { }
            buffer.close()
            try { source.open(DataSpec(Uri.parse(first))); fail("Opened released buffer") } catch (_: IOException) { }
        } finally { Thread.interrupted(); source.close(); buffer.close() }
    }
    @Test fun boundedCacheEvictsOldRepresentationsAndReclaimsOrphansWithoutDeletingAnotherLiveInstance() = fixture { context, directory ->
        val stale = directory.resolve("video-playback/${UUID.randomUUID()}").apply { mkdirs() }.resolve("orphan").apply { writeText("synthetic orphan bytes") }
        val requests = mutableListOf<Uri>()
        val session = session(); session.remember(format(first)); session.remember(format(replaced, revision = "synthetic-revision-b"))
        VideoPlaybackBuffer(context, maxBytes = 65536).use { firstBuffer ->
            assertFalse("A crashed session's temporary cache was retained", stale.exists())
            read(firstBuffer.source(factory(requests), session::cacheKey) { true }, first)
            read(firstBuffer.source(factory(requests), session::cacheKey) { true }, replaced)
            read(firstBuffer.source(factory(requests), session::cacheKey) { true }, first)
            assertEquals("The 64KiB fixture budget must evict an older 48KiB representation", 3, requests.size)
            VideoPlaybackBuffer(context, maxBytes = 65536).use {
                val before = requests.size
                read(firstBuffer.source(factory(requests), session::cacheKey) { true }, first)
                assertEquals("Creating another cache deleted a live instance", before, requests.size)
            }
        }
        assertTrue(directory.resolve("video-playback").listFiles().orEmpty().isEmpty())
    }
}
