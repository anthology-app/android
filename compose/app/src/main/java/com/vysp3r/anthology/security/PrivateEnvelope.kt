package com.vysp3r.anthology.security

import java.nio.CharBuffer
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Byte-compatible with dashboard WebCrypto; unrelated to the KDBX KDF. */
object PrivateEnvelope {
    const val ITERATIONS = 210_000
    const val MAX_PLAINTEXT = 16 * 1024 * 1024
    data class Sealed(val version: Int, val iv: ByteArray, val ciphertext: ByteArray)

    /** The caller owns and clears the passphrase. No String copy or persistence. */
    fun derive(passphrase: CharArray, salt: ByteArray): ByteArray {
        require(salt.size == 16)
        require(passphrase.size in 1..1024)
        val encoded = StandardCharsets.UTF_8.encode(CharBuffer.wrap(passphrase))
        val password = ByteArray(encoded.remaining()).also { encoded.get(it) }
        if (encoded.hasArray()) encoded.array().fill(0)
        var current = ByteArray(0)
        try {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(password, "HmacSHA256"))
            current = mac.doFinal(salt + byteArrayOf(0, 0, 0, 1))
            val result = current.copyOf()
            repeat(ITERATIONS - 1) {
                val next = mac.doFinal(current)
                current.fill(0)
                current = next
                for (index in result.indices) result[index] = (result[index].toInt() xor next[index].toInt()).toByte()
            }
            return result
        } finally {
            password.fill(0)
            current.fill(0)
        }
    }

    fun open(envelope: Sealed, key: ByteArray): ByteArray {
        require(envelope.version == 1 && envelope.iv.size == 12)
        require(envelope.ciphertext.size in 16..(MAX_PLAINTEXT + 16) && key.size == 32)
        return Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, envelope.iv))
            doFinal(envelope.ciphertext)
        }
    }

    fun seal(plaintext: ByteArray, key: ByteArray): Sealed {
        require(plaintext.size <= MAX_PLAINTEXT && key.size == 32)
        val iv = ByteArray(12).also(SecureRandom()::nextBytes)
        val ciphertext = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            doFinal(plaintext)
        }
        return Sealed(1, iv, ciphertext)
    }

    /** Preserve the entire private document, including additive fields. */
    fun rekey(envelope: Sealed, previous: ByteArray, replacement: ByteArray): Sealed {
        val plaintext = open(envelope, previous)
        return try { seal(plaintext, replacement) } finally { plaintext.fill(0) }
    }
}
