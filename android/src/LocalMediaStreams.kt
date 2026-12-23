package com.vysp3r.anthology

import java.net.URI
import java.net.URL
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

/** Expiring provider URLs and generated manifests live only in bounded process memory. */
object LocalMediaStreams {
    private data class Stream(val address: String, val headers: Map<String, String>)
    private val streams = object : LinkedHashMap<String, Stream>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Stream>?) = size > 512
    }
    private val manifests = object : LinkedHashMap<String, ByteArray>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?) = size > 32
    }

    fun allowed(address: String): Boolean = try {
        val uri = URI(address)
        val host = uri.host?.lowercase(java.util.Locale.ROOT).orEmpty()
        address.length <= 32768 && uri.scheme == "https" && uri.port in setOf(-1, 443) &&
            uri.rawUserInfo == null && uri.rawFragment == null &&
            (host == "googlevideo.com" || host.endsWith(".googlevideo.com"))
    } catch (_: Exception) { false }

    fun generatedManifest(address: String): Boolean = try {
        val uri = URI(address)
        uri.scheme == "anthology-dash" && uri.host?.matches(Regex("[a-f0-9]{32}")) == true &&
            uri.rawPath == "/manifest.mpd" && uri.rawQuery == null && uri.rawFragment == null && uri.rawUserInfo == null && uri.port == -1
    } catch (_: Exception) { false }

    @Synchronized fun register(address: String, headers: Map<String, String> = emptyMap()): String {
        require(allowed(address)) { "Unsupported media address" }
        val permitted = setOf("user-agent", "accept", "accept-language", "origin", "referer")
        require(headers.all { (name, value) -> name.lowercase(java.util.Locale.ROOT) in permitted &&
            name.none { it == '\r' || it == '\n' } && value.length <= 4096 && value.none { it == '\r' || it == '\n' } })
        streams.entries.firstOrNull { it.value.address == address && it.value.headers == headers }?.let { return it.key }
        return UUID.randomUUID().toString().replace("-", "").also { streams[it] = Stream(address, headers.toMap()) }
    }

    @Synchronized fun address(handle: String): String = streams[handle]?.address
        ?: throw java.io.IOException("Media address expired. Resolve the item again.")

    fun connection(value: String): HttpsURLConnection {
        val stream = synchronized(this) {
            streams[value] ?: streams.values.firstOrNull { it.address == value }
                ?: if (allowed(value)) Stream(value, emptyMap()) else throw java.io.IOException("Media address expired")
        }
        require(allowed(stream.address))
        return (URL(stream.address).openConnection() as HttpsURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 15000; readTimeout = 20000; useCaches = false
            setRequestProperty("User-Agent", "Mozilla/5.0")
            stream.headers.forEach { (name, content) -> setRequestProperty(name, content) }
        }
    }

    fun redirect(connection: HttpsURLConnection): String {
        val location = connection.getHeaderField("Location") ?: throw java.io.IOException("Media redirect is missing")
        val target = URI(connection.url.toString()).resolve(location).toString()
        check(allowed(target)) { "Unapproved media redirect" }
        return target
    }

    @Synchronized fun manifest(bytes: ByteArray): String {
        require(bytes.size in 1..2_097_152)
        val address = "anthology-dash://" + UUID.randomUUID().toString().replace("-", "") + "/manifest.mpd"
        manifests[address] = bytes.copyOf()
        return address
    }

    @Synchronized fun manifestBytes(address: String): ByteArray = manifests[address]?.copyOf()
        ?: throw java.io.IOException("Playback manifest expired. Resolve the item again.")
}
