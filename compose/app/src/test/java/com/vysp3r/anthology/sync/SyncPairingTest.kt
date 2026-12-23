package com.vysp3r.anthology.sync

import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.URLEncoder
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

class SyncPairingTest {
    private val pin = "1".repeat(64)
    private val secret = "2".repeat(64)
    private fun code(address: String = "https://192.168.1.5:8743") =
        "anthology-sync://pair?address=${URLEncoder.encode(address, "UTF-8")}&fingerprint=$pin&secret=$secret"

    @Test fun pairingCarriesExplicitIdentityAndSecret() {
        val value = SyncPairing.parse(code())
        assertEquals("https://192.168.1.5:8743", value.address)
        assertEquals(pin, value.fingerprint)
        assertEquals(secret, value.secret)
        assertEquals("https://[fd00::1]:8743", SyncPairing.parse(code("https://[fd00::1]:8743")).address)
    }

    @Test fun rejectsAmbiguousOrInsecurePairing() {
        listOf(code("http://192.168.1.5:8743"), code("https://user:password@192.168.1.5:8743"),
            code("https://192.168.1.5:8743/sync"), code("https://192.168.1.5:8743?secret=other"),
            code() + "&secret=$secret", code().replace(pin, "invalid"), code().replace("anthology-sync://pair", "https://pair"),
            code() + "#fragment").forEach { invalid ->
            assertThrows(IllegalArgumentException::class.java) { SyncPairing.parse(invalid) }
        }
    }

    @Test fun addressChangesRetainCertificateIdentity() {
        val first = SyncPairing.parse(code())
        assertEquals("https://100.75.1.2:8743", SyncPairing.address("https://100.75.1.2:8743/"))
        assertEquals(pin, first.fingerprint)
        assertThrows(IllegalArgumentException::class.java) { SyncPairing.address("https://host.invalid:0") }
    }

    @Test fun acceptsLanAndVpnButRejectsPublicAndMulticastDestinations() {
        listOf("192.168.1.2", "10.2.3.4", "172.16.1.2", "100.64.0.1", "fd12::1", "127.0.0.1").forEach {
            assertTrue(it, SyncTransport.localAddress(InetAddress.getByName(it)))
        }
        listOf("8.8.8.8", "1.1.1.1", "224.0.0.1", "0.0.0.0", "2001:4860:4860::8888").forEach {
            assertFalse(it, SyncTransport.localAddress(InetAddress.getByName(it)))
        }
    }

    private fun certificate(): X509Certificate = javaClass.getResourceAsStream("/sync-server.crt")!!.use {
        CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate
    }
    @Test fun pinnedCertificateIsRequiredBeforeAnyPayload() {
        val certificate = certificate()
        PinnedSyncTrust(SyncPairing.fingerprint(certificate)).checkServerTrusted(arrayOf(certificate), "RSA")
        assertThrows(CertificateException::class.java) { PinnedSyncTrust(pin).checkServerTrusted(arrayOf(certificate), "RSA") }
        assertThrows(CertificateException::class.java) { PinnedSyncTrust(pin).checkServerTrusted(emptyArray(), "RSA") }
        assertThrows(CertificateException::class.java) { PinnedSyncTrust(pin).checkClientTrusted(arrayOf(certificate), "RSA") }
    }
}
