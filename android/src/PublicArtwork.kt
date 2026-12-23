package com.vysp3r.anthology

import java.net.URI
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** Public provider artwork is fetched without application or account credentials. */
object PublicArtwork {
    internal fun videoThumbnail(mediaId: String): String? =
        mediaId.takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) }?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" }

    fun allowed(address: String): Boolean = try {
        val uri = URI(address)
        val host = uri.host?.lowercase(java.util.Locale.ROOT).orEmpty()
        address.length <= 4096 && uri.scheme == "https" && uri.port in setOf(-1, 443) &&
            uri.rawUserInfo == null && uri.rawFragment == null &&
            listOf("ytimg.com", "ggpht.com", "googleusercontent.com").any { host == it || host.endsWith(".$it") }
    } catch (_: Exception) { false }

    fun connection(address: String): HttpsURLConnection {
        require(allowed(address)) { "Unsupported artwork address" }
        return (URL(address).openConnection() as HttpsURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 8000
            readTimeout = 8000
            useCaches = false
        }
    }

    fun bytes(address: String, limit: Int = 1024 * 1024, active: () -> Boolean = { true },
        onConnection: (HttpsURLConnection?) -> Unit = {}): ByteArray {
        if (!active()) throw java.io.InterruptedIOException()
        val connection = connection(address)
        try {
            onConnection(connection)
            if (!active()) throw java.io.InterruptedIOException()
            if (connection.responseCode != 200) throw java.io.IOException("Artwork is unavailable")
            require(connection.contentType?.substringBefore(';')?.trim() in setOf("image/jpeg", "image/png", "image/webp"))
            require(connection.contentLengthLong <= limit)
            val output = java.io.ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    if (Thread.currentThread().isInterrupted || !active()) throw java.io.InterruptedIOException()
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(output.size() + count <= limit) { "Artwork exceeds its size limit" }
                    output.write(buffer, 0, count)
                }
            }
            return output.toByteArray()
        } finally {
            connection.disconnect()
            onConnection(null)
        }
    }
}
