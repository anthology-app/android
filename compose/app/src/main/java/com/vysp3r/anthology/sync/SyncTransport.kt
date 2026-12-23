package com.vysp3r.anthology.sync

import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.URL
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class SyncHttpFailure(val status: Int, val code: String, val response: JSONObject? = null) : IOException("Sync request rejected") {
    val recovery: SyncRecovery? get() = when {
        code == "group_mismatch" || status in setOf(401, 403) -> SyncRecovery.PAIR_AGAIN
        status == 426 || code in setOf("version_mismatch", "protocol_mismatch") -> SyncRecovery.UPDATE_APPS
        else -> null
    }
}

/** No redirects, proxy credentials, cookies, cleartext fallback, or unbounded network reads. */
internal object SyncTransport {
    const val MAX_PAYLOAD = 1024 * 1024
    private val active = ConcurrentHashMap.newKeySet<HttpsURLConnection>()
    private val executor = ThreadPoolExecutor(0, 2, 30L, TimeUnit.SECONDS, ArrayBlockingQueue(4),
        { job -> Thread(job, "anthology-sync-network").apply { isDaemon = true } })
    fun cancelAll() { active.forEach { it.disconnect() } }

    suspend fun post(address: String, fingerprint: String, path: String, body: JSONObject, token: String? = null): JSONObject =
        suspendCancellableCoroutine { continuation ->
            val connection = AtomicReference<HttpsURLConnection?>()
            val future = try { executor.submit {
                try {
                    val bytes = body.toString().toByteArray(Charsets.UTF_8)
                    require(bytes.size <= MAX_PAYLOAD) { "A sync batch is too large." }
                    val url = URL(SyncPairing.address(address) + path)
                    val addresses = InetAddress.getAllByName(url.host)
                    require(addresses.isNotEmpty() && addresses.all(::localAddress)) { "Use a desktop address on your LAN or VPN." }
                    val trust = PinnedSyncTrust(fingerprint)
                    val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }
                    val http = (url.openConnection(java.net.Proxy.NO_PROXY) as HttpsURLConnection).apply {
                        sslSocketFactory = SyncTlsSockets(tls.socketFactory)
                        // The exact paired certificate authenticates the host, including on a new IP.
                        hostnameVerifier = javax.net.ssl.HostnameVerifier { _, session ->
                            runCatching {
                                val certificate = session.peerCertificates.single() as X509Certificate
                                trust.checkServerTrusted(arrayOf(certificate), certificate.publicKey.algorithm)
                                true
                            }.getOrDefault(false)
                        }
                        instanceFollowRedirects = false
                        connectTimeout = 8000; readTimeout = 12000
                        requestMethod = "POST"; doOutput = true; useCaches = false
                        setRequestProperty("Content-Type", "application/json")
                        setRequestProperty("Accept", "application/json")
                        setRequestProperty("Accept-Encoding", "identity")
                        setRequestProperty("Connection", "close")
                        if (token != null) { require(token.matches(Regex("[A-Za-z0-9_-]{32,256}"))); setRequestProperty("Authorization", "Bearer $token") }
                        setFixedLengthStreamingMode(bytes.size)
                    }
                    connection.set(http); active.add(http)
                    try {
                        if (!continuation.isActive) return@submit
                        http.outputStream.use { it.write(bytes) }
                        val status = http.responseCode
                        require(http.contentLengthLong <= MAX_PAYLOAD) { "The desktop response is too large." }
                        val stream = if (status in 200..299) http.inputStream else http.errorStream
                        val response = stream?.use { input ->
                            val output = ByteArrayOutputStream(); val buffer = ByteArray(8192)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                if (output.size() + count > MAX_PAYLOAD) throw IOException("Desktop response exceeds the sync limit")
                                output.write(buffer, 0, count)
                                if (!continuation.isActive) return@submit
                            }
                            output.toString("UTF-8")
                        }.orEmpty()
                        validateDepth(response)
                        val value = if (response.isBlank()) JSONObject() else JSONObject(response)
                        if (status !in 200..299) {
                            val code = if (value.has("version") && value.optInt("version") != 1) "version_mismatch" else value.optString("code", "request_failed")
                            throw SyncHttpFailure(status, code, value)
                        }
                        if (value.optInt("version") != 1) throw SyncHttpFailure(426, "version_mismatch")
                        if (continuation.isActive) continuation.resume(value)
                    } finally { active.remove(http); http.disconnect() }
                } catch (failure: Exception) { if (continuation.isActive) continuation.resumeWithException(failure) }
            } } catch (failure: Exception) { continuation.resumeWithException(failure); null }
            continuation.invokeOnCancellation { connection.get()?.disconnect(); future?.cancel(true) }
        }

    internal fun localAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isMulticastAddress) return false
        if (address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress) return true
        val bytes = address.address
        return if (bytes.size == 16) (bytes[0].toInt() and 0xfe) == 0xfc
        else bytes.size == 4 && (bytes[0].toInt() and 0xff) == 100 && (bytes[1].toInt() and 0xc0) == 64
    }

    private fun validateDepth(value: String) {
        var depth = 0; var quoted = false; var escaped = false
        value.forEach { char ->
            if (quoted) {
                if (escaped) escaped = false else if (char == '\\') escaped = true else if (char == '"') quoted = false
            } else when (char) {
                '"' -> quoted = true
                '{', '[' -> { depth++; require(depth <= 48) { "The desktop response is too complex." } }
                '}', ']' -> { depth--; require(depth >= 0) }
            }
        }
        require(!quoted && depth == 0) { "The desktop sent an incomplete response." }
    }
}
