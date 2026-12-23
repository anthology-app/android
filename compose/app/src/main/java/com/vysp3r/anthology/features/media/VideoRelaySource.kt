package com.vysp3r.anthology.features.media

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.vysp3r.anthology.LocalMediaStreams
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** Reads public provider streams and process-local manifests without account credentials. */
@UnstableApi
class VideoRelaySource(private val authorized: () -> Boolean, private val renew: (Uri) -> Uri? = { null }, private val surface: String = "video",
    private val connectionFactory: (URL) -> HttpsURLConnection = { LocalMediaStreams.connection(it.toString()) },
    private val adaptive: Boolean = false) : DataSource {
    @Volatile private var closed = false
    @Volatile private var connection: HttpsURLConnection? = null
    private var address: Uri? = null
    private var resolvedAddress: Uri? = null
    private var position = 0L
    private var requestedEnd = Long.MAX_VALUE
    private var total = Long.MAX_VALUE
    private var bytes = ByteArray(0)
    private var offset = 0
    private var manifest = false
    private var rangeSize = STARTUP_RANGE_BYTES
    override fun addTransferListener(listener: TransferListener) = Unit
    override fun getUri(): Uri? = if (adaptive) resolvedAddress ?: address else address
    override fun open(dataSpec: DataSpec): Long {
        require(MediaRelayPolicy.allowed(dataSpec.uri.toString(), surface)) { "Unapproved media destination" }
        require(dataSpec.httpMethod == DataSpec.HTTP_METHOD_GET)
        address = dataSpec.uri; resolvedAddress = null; position = dataSpec.position; closed = false
        total = Long.MAX_VALUE; bytes = ByteArray(0); offset = 0
        rangeSize = STARTUP_RANGE_BYTES
        manifest = LocalMediaStreams.generatedManifest(dataSpec.uri.toString()) ||
            dataSpec.uri.path.orEmpty().endsWith(".mpd") || dataSpec.uri.path.orEmpty().contains("/manifest/dash/")
        requestedEnd = if (dataSpec.length == C.LENGTH_UNSET.toLong()) Long.MAX_VALUE else position + dataSpec.length
        require(requestedEnd >= position)
        fetch()
        return minOf(total, requestedEnd) - position
    }
    private fun fetch(uri: Uri = address ?: throw IOException("Media is closed"), renewalAttempts: Int = 0, redirects: Int = 0) {
        if (closed || !authorized()) throw IOException("Playback authorization changed")
        require(MediaRelayPolicy.allowed(uri.toString(), surface))
        if (LocalMediaStreams.generatedManifest(uri.toString())) {
            val content = LocalMediaStreams.manifestBytes(uri.toString())
            total = content.size.toLong()
            require(position in 0..total)
            bytes = content.copyOfRange(position.toInt(), minOf(total, requestedEnd).toInt())
            offset = 0
            return
        }
        val next = connectionFactory(URL(uri.toString()))
        connection = next
        val startedAt = android.os.SystemClock.elapsedRealtime()
        val expiresAt = startedAt + 45_000L
        // A read timeout alone permits an endless slow-drip response. This timer also
        // interrupts blocked TLS/header/body reads; each bounded range has its own budget.
        val timeout = deadlines.schedule({ next.disconnect() }, 45, java.util.concurrent.TimeUnit.SECONDS)
        try {
            next.instanceFollowRedirects = false
            next.connectTimeout = 15_000; next.readTimeout = 20_000; next.useCaches = false
            val end = minOf(position + rangeSize - 1L, requestedEnd - 1, total - 1)
            if (!manifest && !adaptive) next.setRequestProperty("Range", "bytes=$position-$end")
            if (adaptive && (position > 0 || requestedEnd != Long.MAX_VALUE)) next.setRequestProperty("Range", "bytes=$position-${if (requestedEnd == Long.MAX_VALUE) "" else (requestedEnd - 1).toString()}")
            val status = next.responseCode
            if (status in setOf(301, 302, 303, 307, 308)) {
                if (redirects >= 5) throw IOException("Too many media redirects")
                val destination = java.net.URI(uri.toString()).resolve(next.getHeaderField("Location") ?: throw IOException("Media redirect is missing")).toString()
                require(MediaRelayPolicy.allowed(destination, surface)) { "Unapproved media redirect" }
                next.disconnect(); connection = null
                fetch(Uri.parse(destination), renewalAttempts, redirects + 1); return
            }
            if (status in setOf(401, 403, 409, 410, 429, 502, 503, 504) && renewalAttempts < 3) {
                next.disconnect(); connection = null
                // The format session knows the original representation, even when
                // the expired URL was reached through a CDN redirect.
                val replacement = address?.let(renew)
                if (replacement != null && replacement != address && authorized() && !closed) {
                    address = replacement
                    resolvedAddress = null
                    fetch(replacement, renewalAttempts + 1); return
                }
            }
            var adaptiveLength: Long? = null
            if (adaptive) {
                if (status !in setOf(200, 206)) throw VideoHttpFailure(status)
                if (status == 200 && position != 0L) throw IOException("Live resource does not support seeking")
                if (status == 206) {
                    val range = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)").matchEntire(next.getHeaderField("Content-Range").orEmpty())
                        ?: throw IOException("Invalid live byte range")
                    val start = range.groupValues[1].toLong(); val finish = range.groupValues[2].toLong(); val size = range.groupValues[3].toLong()
                    if (start != position || finish < start || finish >= size || finish >= requestedEnd) throw IOException("Unexpected live byte range")
                    adaptiveLength = finish - start + 1
                }
            } else if (manifest) {
                if (status != 200) throw VideoHttpFailure(status)
                if (position != 0L) throw IOException("Manifest rejected")
                if (!next.contentType.orEmpty().substringBefore(';').contains("xml") && !next.contentType.orEmpty().contains("dash")) throw IOException("Invalid manifest type")
            } else {
                if (status != 206) throw VideoHttpFailure(status)
                val (_, size) = MediaRelayPolicy.rangeLength(next.getHeaderField("Content-Range").orEmpty(),
                    position, end, total.takeUnless { it == Long.MAX_VALUE }, rangeSize)
                total = size
            }
            val limit = if (adaptive) minOf(16 * 1024 * 1024L, adaptiveLength ?: (requestedEnd - position)).toInt() else if (manifest) 2_097_152 else (minOf(end, total - 1) - position + 1).toInt()
            val output = java.io.ByteArrayOutputStream()
            next.inputStream.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    if (closed || !authorized()) throw IOException("Playback authorization changed")
                    val remaining = expiresAt - android.os.SystemClock.elapsedRealtime()
                    if (remaining <= 0) throw IOException("Media request deadline exceeded")
                    next.readTimeout = minOf(20_000L, remaining).toInt().coerceAtLeast(1)
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > limit) throw IOException("Media response exceeds range")
                    output.write(buffer, 0, count)
                }
            }
            bytes = output.toByteArray(); offset = 0
            if (adaptiveLength != null && bytes.size.toLong() != adaptiveLength) throw IOException("Truncated live byte range")
            if (!manifest && !adaptive && bytes.size != limit) throw IOException("Truncated video range")
            if (manifest || adaptive) total = position + bytes.size.toLong()
            resolvedAddress = uri
            if (!manifest && !adaptive) {
                val elapsed = android.os.SystemClock.elapsedRealtime() - startedAt
                if (elapsed > 4000) rangeSize = STARTUP_RANGE_BYTES
                else if (bytes.size >= STARTUP_RANGE_BYTES && elapsed <= 2000) rangeSize = STREAM_RANGE_BYTES
            }
        } finally { timeout.cancel(false); next.disconnect(); if (connection === next) connection = null }
    }
    override fun read(buffer: ByteArray, targetOffset: Int, length: Int): Int {
        if (length == 0) return 0
        if (closed || !authorized()) throw IOException("Playback authorization changed")
        if (position >= minOf(total, requestedEnd)) return C.RESULT_END_OF_INPUT
        if (offset == bytes.size) {
            // A destination with an explicit range is scoped to the last request.
            val resolved = resolvedAddress?.takeIf { it.getQueryParameter("range") == null }
            if (resolved == null || resolved == address) fetch()
            else try { fetch(resolved) }
            catch (failure: Exception) {
                // A range-scoped redirect can also encode the range outside its query.
                // Reopen the original URL and check the requested interval again.
                if (failure !is IllegalArgumentException && (failure !is VideoHttpFailure || failure.status != 416)) throw failure
                if (closed || !authorized()) throw failure
                resolvedAddress = null
                fetch()
            }
        }
        val count = minOf(length, bytes.size - offset)
        if (count <= 0) return C.RESULT_END_OF_INPUT
        bytes.copyInto(buffer, targetOffset, offset, offset + count)
        offset += count; position += count
        return count
    }
    override fun close() { closed = true; connection?.disconnect(); connection = null; bytes = ByteArray(0); offset = 0; address = null; resolvedAddress = null }
    companion object {
        private const val STARTUP_RANGE_BYTES = 256 * 1024
        private const val STREAM_RANGE_BYTES = 1024 * 1024
        private val deadlines = java.util.concurrent.ScheduledThreadPoolExecutor(1) { task ->
            Thread(task, "video-relay-deadline").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }
        fun allowed(uri: Uri): Boolean = MediaRelayPolicy.allowed(uri.toString())
    }
}

internal class VideoHttpFailure(val status: Int) : IOException("Video source unavailable ($status)")
