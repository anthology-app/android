package com.vysp3r.anthology

import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.URL
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

/** Cookie-free, bounded transport for NewPipe's public provider requests. */
internal class PublicProviderDownloader : Downloader() {
    override fun execute(request: Request): Response {
        var address = request.url()
        val requestScope = scope.get()
        val deadline = minOf(requestScope?.deadline ?: Long.MAX_VALUE, System.nanoTime() + 45_000_000_000L)
        fun remaining(): Int {
            if (Thread.currentThread().isInterrupted || requestScope?.active?.invoke() == false)
                throw java.io.InterruptedIOException("Public provider request cancelled")
            val millis = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (millis <= 0) throw IOException("Public provider request timed out")
            return millis.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }
        repeat(6) {
            remaining()
            require(allowed(address)) { "Unsupported public provider address" }
            val connection = URL(address).openConnection() as HttpsURLConnection
            try {
                requestScope?.connection?.invoke(connection)
                connection.instanceFollowRedirects = false
                connection.connectTimeout = minOf(15_000, remaining())
                connection.readTimeout = minOf(20_000, remaining())
                connection.useCaches = false
                connection.requestMethod = request.httpMethod()
                connection.setRequestProperty("User-Agent", "Mozilla/5.0")
                request.headers().forEach { (name, values) ->
                    if (name.lowercase(java.util.Locale.ROOT) !in setOf("cookie", "authorization", "proxy-authorization", "host")) {
                        require(values.all { value -> value.length <= 8192 && '\r' !in value && '\n' !in value })
                        connection.setRequestProperty(name, values.joinToString(", "))
                    }
                }
                request.dataToSend()?.let { bytes ->
                    require(bytes.size <= 1024 * 1024)
                    connection.doOutput = true; connection.outputStream.use { it.write(bytes) }
                }
                val code = connection.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    address = URI(address).resolve(connection.getHeaderField("Location") ?: throw IOException("Public provider redirect failed")).toString()
                } else {
                    val bytes = ByteArrayOutputStream()
                    val input = if (code >= 400) connection.errorStream else connection.inputStream
                    input?.use { source ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            connection.readTimeout = minOf(20_000, remaining())
                            val count = source.read(buffer); if (count < 0) break
                            if (bytes.size() + count > 8 * 1024 * 1024) throw IOException("Public provider response is too large")
                            bytes.write(buffer, 0, count)
                        }
                    }
                    val headers = connection.headerFields.filterKeys { it != null }
                    return Response(code, connection.responseMessage.orEmpty(), headers, bytes.toString("UTF-8"), address)
                }
            } finally { connection.disconnect(); requestScope?.connection?.invoke(null) }
        }
        throw IOException("Too many public provider redirects")
    }
    companion object {
        private data class RequestScope(val active: () -> Boolean, val connection: (HttpsURLConnection?) -> Unit, val deadline: Long)
        private val scope = ThreadLocal<RequestScope?>()

        internal fun <T> withRequest(active: () -> Boolean, connection: (HttpsURLConnection?) -> Unit, operation: () -> T): T =
            within(RequestScope(active, connection, Long.MAX_VALUE), operation)

        internal fun <T> withDeadline(timeoutMillis: Long, operation: () -> T): T {
            val current = scope.get()
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
            return within(RequestScope(current?.active ?: { true }, current?.connection ?: {},
                minOf(current?.deadline ?: Long.MAX_VALUE, deadline)), operation)
        }

        private fun <T> within(request: RequestScope, operation: () -> T): T {
            val previous = scope.get()
            scope.set(request)
            try { return operation() } finally { if (previous == null) scope.remove() else scope.set(previous) }
        }

        internal fun allowed(address: String): Boolean = try {
            val uri = URI(address); val host = uri.host?.lowercase(java.util.Locale.ROOT).orEmpty()
            uri.scheme == "https" && uri.port in setOf(-1, 443) && uri.rawUserInfo == null && uri.rawFragment == null &&
                listOf("youtube.com", "youtube-nocookie.com", "youtu.be", "googlevideo.com", "ytimg.com", "ggpht.com", "googleapis.com", "google.com").any { host == it || host.endsWith(".$it") }
        } catch (_: Exception) { false }
    }
}
