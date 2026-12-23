package com.vysp3r.anthology.sync

import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import javax.net.ssl.X509TrustManager

/** Trust comes exclusively from the pairing code shown on the desktop. */
data class SyncPairing(val address: String, val fingerprint: String, val secret: String) {
    override fun toString() = "SyncPairing(redacted)"
    companion object {
        fun parse(value: String): SyncPairing {
            require(value.length in 1..4096) { "Copy the complete pairing code from desktop Sync settings." }
            val uri = URI(value.trim())
            require(uri.scheme == "anthology-sync" && uri.host == "pair" && uri.rawFragment == null && uri.rawUserInfo == null) {
                "This is not an Anthology pairing code."
            }
            val parts = linkedMapOf<String, String>()
            uri.rawQuery.orEmpty().split('&').forEach {
                val pair = it.split('=', limit = 2)
                require(pair.size == 2 && !parts.containsKey(pair[0])) { "The pairing code is malformed." }
                parts[pair[0]] = URLDecoder.decode(pair[1], "UTF-8")
            }
            require(parts.keys == setOf("address", "fingerprint", "secret")) { "The pairing code uses an unsupported version." }
            val fingerprint = parts.getValue("fingerprint").lowercase()
            val secret = parts.getValue("secret")
            require(fingerprint.matches(Regex("[0-9a-f]{64}")) && secret.matches(Regex("[0-9a-fA-F]{64}"))) {
                "The pairing code is incomplete. Create a new code on desktop."
            }
            return SyncPairing(address(parts.getValue("address")), fingerprint, secret)
        }

        fun address(value: String): String {
            require(value.length in 1..2048) { "Enter the desktop HTTPS address." }
            val uri = URI(value.trim())
            require(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.rawUserInfo == null &&
                uri.rawQuery == null && uri.rawFragment == null && uri.path.orEmpty() in setOf("", "/") &&
                (uri.port == -1 || uri.port in 1..65535)) { "Use an HTTPS host address, for example https://192.168.1.10:8743." }
            return uri.toASCIIString().trimEnd('/')
        }

        fun fingerprint(certificate: X509Certificate): String =
            MessageDigest.getInstance("SHA-256").digest(certificate.encoded).joinToString("") { "%02x".format(it) }
    }
}

/** Exact certificate authentication supports private certificates and changing LAN/VPN addresses.
 * This manager never accepts an unpinned certificate or delegates to a permissive validator. */
class PinnedSyncTrust(private val fingerprint: String) : X509TrustManager {
    init { require(fingerprint.matches(Regex("[0-9a-f]{64}"))) }
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) =
        throw CertificateException("Client certificates are not supported")
    override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) {
        val certificate = chain?.singleOrNull() ?: throw CertificateException("Expected the paired desktop certificate")
        val actual = SyncPairing.fingerprint(certificate)
        if (!MessageDigest.isEqual(actual.toByteArray(Charsets.US_ASCII), fingerprint.toByteArray(Charsets.US_ASCII)))
            throw CertificateException("The desktop certificate does not match this pairing")
        certificate.checkValidity()
        certificate.verify(certificate.publicKey)
        when (val key = certificate.publicKey) {
            is RSAPublicKey -> if (key.modulus.bitLength() < 2048) throw CertificateException("The desktop key is too weak")
            is ECPublicKey -> if (key.params.curve.field.fieldSize < 256) throw CertificateException("The desktop key is too weak")
            else -> throw CertificateException("Unsupported desktop key")
        }
        val signature = certificate.sigAlgName.uppercase()
        if ("MD5" in signature || "SHA1" in signature) throw CertificateException("The desktop signature is too weak")
    }
}
