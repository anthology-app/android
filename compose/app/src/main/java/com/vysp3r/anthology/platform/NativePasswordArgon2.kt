package com.vysp3r.anthology

import androidx.annotation.Keep

/** Existing pinned JNI identity retained for in-place upgrade; no WebView authorization wrapper. */
@Keep
object PasswordArgon2Engine {
    private val loaded by lazy { try { System.loadLibrary("glasshaven_argon2"); true } catch (_: LinkageError) { false } }
    fun available() = loaded
    @Keep external fun deriveNative(key: ByteArray, salt: ByteArray, memory: Int, iterations: Int, lanes: Int, type: Int): ByteArray?
}
