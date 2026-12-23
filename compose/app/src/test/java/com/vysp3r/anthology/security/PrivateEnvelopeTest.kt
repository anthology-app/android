package com.vysp3r.anthology.security

import org.junit.Assert.*
import org.junit.Test
import java.util.Base64
import javax.crypto.AEADBadTagException

class PrivateEnvelopeTest {
    private val expectedKey = "ede8653e04cb5d29fdc0f09ddf4d53fa0d043544f2022564fb6d5e105f8855c5"
        .chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private val document = "{\"picture\":\"\",\"future\":{\"preserve\":true}}".toByteArray()
    private fun fixture() = PrivateEnvelope.Sealed(1, ByteArray(12) { it.toByte() },
        Base64.getDecoder().decode("t2CrNurClN1V2oj3WqfgWRpHD++Xf8bYszqCbmE4UKqHB91R0Z6Nt8niOfHLZUVQhqFfgPWid8+W"))

    @Test fun unicodePassphraseMatchesWebCryptoBytes() {
        assertArrayEquals(expectedKey, PrivateEnvelope.derive("Café 🔒 passphrase".toCharArray(), ByteArray(16) { it.toByte() }))
    }
    @Test fun opensIndependentNodeAesGcmFixture() {
        assertArrayEquals(document, PrivateEnvelope.open(fixture(), expectedKey))
    }
    @Test fun rekeyPreservesUnknownDocumentFields() {
        val next = ByteArray(32) { (it + 12).toByte() }
        val sealed = PrivateEnvelope.rekey(fixture(), expectedKey, next)
        assertArrayEquals(document, PrivateEnvelope.open(sealed, next))
        try { PrivateEnvelope.open(sealed, expectedKey); fail("Old key must fail") }
        catch (_: AEADBadTagException) { }
    }
    @Test fun rejectsTamperingAndUnsupportedEnvelope() {
        val bad = fixture().also { it.ciphertext[0] = (it.ciphertext[0].toInt() xor 1).toByte() }
        try { PrivateEnvelope.open(bad, expectedKey); fail("Tampering must fail") }
        catch (_: AEADBadTagException) { }
        try { PrivateEnvelope.open(fixture().copy(version = 2), expectedKey); fail("Unknown version") }
        catch (_: IllegalArgumentException) { }
    }
}
