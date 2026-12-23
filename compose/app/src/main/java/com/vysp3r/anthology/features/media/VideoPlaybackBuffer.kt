package com.vysp3r.anthology.features.media

import android.content.Context
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.util.UUID

/** A bounded temporary video-byte cache. Keys contain no provider URLs or credentials.
 * Creation/release run on IO; samples retained by ExoPlayer have a separate RAM cap.
 */
@UnstableApi
internal class VideoPlaybackBuffer(context: Context, maxBytes: Long = 256L * 1024 * 1024) : AutoCloseable {
    private val directory = File(context.cacheDir, "video-playback/${UUID.randomUUID()}")
    @Volatile private var released = false
    init {
        require(maxBytes in 65536..256L * 1024 * 1024)
        // An interrupted process cannot run close(). Reclaim its temporary
        // directories before opening a new cache, retaining any live instance.
        synchronized(active) {
            directory.parentFile?.listFiles().orEmpty().filter { it.name.matches(Regex("[0-9a-f-]{36}")) &&
                it.absolutePath !in active && it.canonicalFile.parentFile == directory.parentFile?.canonicalFile }
                .forEach { it.deleteRecursively() }
            active.add(directory.absolutePath)
        }
    }
    @Suppress("DEPRECATION")
    private val cache = try { SimpleCache(directory, LeastRecentlyUsedCacheEvictor(maxBytes)) }
        catch (failure: Exception) { synchronized(active) { active.remove(directory.absolutePath) }; directory.deleteRecursively(); throw failure }
    fun source(upstream: DataSource.Factory, identity: (Uri) -> String?, authorized: () -> Boolean): DataSource = object : DataSource {
        private var current: DataSource? = null
        @Volatile private var closed = true
        private val listeners = mutableListOf<TransferListener>()
        override fun addTransferListener(listener: TransferListener) { listeners += listener; current?.addTransferListener(listener) }
        override fun getUri(): Uri? = current?.uri
        override fun getResponseHeaders(): Map<String, List<String>> = current?.responseHeaders.orEmpty()
        override fun open(dataSpec: DataSpec): Long {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            if (released || !authorized()) throw IOException("Playback authorization changed")
            require(dataSpec.httpMethod == DataSpec.HTTP_METHOD_GET)
            closed = false
            val key = identity(dataSpec.uri)
            // CacheDataSource persists redirected URIs in its content index. The
            // relay renews exact representations itself; keep those capabilities
            // in memory and report the original URI back to the cache adapter.
            val cacheUpstream = DataSource.Factory {
                val delegate = upstream.createDataSource()
                object : DataSource by delegate {
                    private var requested: Uri? = null
                    override fun open(spec: DataSpec): Long { requested = spec.uri; return delegate.open(spec) }
                    override fun getUri(): Uri? = requested
                }
            }
            val source = if (key == null) upstream.createDataSource() else CacheDataSource.Factory()
                .setCache(cache).setUpstreamDataSourceFactory(cacheUpstream).setCacheKeyFactory { key }
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR).createDataSource()
            current = source; listeners.forEach(source::addTransferListener)
            return source.open(dataSpec)
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            if (closed || released || !authorized()) throw IOException("Playback authorization changed")
            return (current ?: throw IOException("Video buffer is closed")).read(buffer, offset, length)
        }
        override fun close() { closed = true; try { current?.close() } finally { current = null } }
    }
    @Synchronized override fun close() {
        if (released) return
        released = true
        try { cache.release() } finally {
            synchronized(active) { directory.deleteRecursively(); active.remove(directory.absolutePath) }
        }
    }
    companion object { private val active = mutableSetOf<String>() }
}
