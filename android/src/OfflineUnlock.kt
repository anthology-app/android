package com.vysp3r.anthology

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Sealed profile keys remain device-only; previous keys survive interrupted cache re-encryption. */
object OfflineUnlock {
    private const val NAME = "offline-unlock"
    private const val HISTORY = "offline-unlock-history"
    private const val MAX_PREVIOUS_KEYS = 32
    private const val ESCROW = "offline-unlock-escrow:"
    private const val MAX_ESCROW_BYTES = 16 * 1024

    /** New libraries use a random device key; upgrades retain their original saved keys. */
    fun ensureLocal(context: Context, profileId: String) = synchronized(NativeSecurity) {
        check(NativeSecurity.localOwner(context)?.optString("profileId") == profileId)
        val existing = read(context, NAME)
        if (existing != null) {
            check(existing.getString("profileId") == profileId) { "Saved library ownership conflicts; original keys were retained." }
            require(Base64.decode(existing.getString("key"), Base64.NO_WRAP).size == 32)
            return@synchronized
        }
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        try {
            val value = JSONObject().put("profileId", profileId).put("localAccess", true)
                .put("key", Base64.encodeToString(key, Base64.NO_WRAP))
                .put("pinSalt", Base64.encodeToString(salt, Base64.NO_WRAP))
            check(NativeSecurity.prefs(context).edit().putString(NAME, seal(value, NAME)).commit())
        } finally { key.fill(0); salt.fill(0) }
    }
    private fun escrowName(profile: String, encoded: String): String {
        val key = Base64.decode(encoded, Base64.NO_WRAP)
        return try { ESCROW + profile + ":" + MessageDigest.getInstance("SHA-256").digest(key).joinToString("") { "%02x".format(it) } }
        finally { key.fill(0) }
    }
    private fun escrowCipher(profile: String, encoded: String, mode: Int, iv: ByteArray): Cipher {
        val key = Base64.decode(encoded, Base64.NO_WRAP)
        try {
            require(key.size == 32 && iv.size == 12)
            return Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
                updateAAD((ESCROW + profile).toByteArray(Charsets.UTF_8))
            }
        } finally { key.fill(0) }
    }
    private fun escrowKeys(context: Context, profile: String, encoded: String): List<JSONObject> {
        val stored = NativeSecurity.prefs(context).getString(escrowName(profile, encoded), null) ?: return emptyList()
        require(stored.length <= MAX_ESCROW_BYTES)
        val value = JSONObject(stored)
        require(value.getInt("version") == 1)
        val iv = Base64.decode(value.getString("iv"), Base64.NO_WRAP)
        val cipher = Base64.decode(value.getString("ciphertext"), Base64.NO_WRAP)
        require(cipher.size in 16..MAX_ESCROW_BYTES)
        val bytes = escrowCipher(profile, encoded, Cipher.DECRYPT_MODE, iv).doFinal(cipher)
        try {
            val plain = JSONObject(String(bytes, Charsets.UTF_8))
            require(plain.getString("profileId") == profile && plain.getInt("version") == 1)
            return validateKeys(plain.getJSONArray("keys"))
        } finally { bytes.fill(0) }
    }
    private fun sealedEscrow(profile: String, encoded: String, keys: List<JSONObject>): String {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val bytes = JSONObject().put("version", 1).put("profileId", profile).put("keys", JSONArray(keys)).toString().toByteArray(Charsets.UTF_8)
        try {
            require(bytes.size <= MAX_ESCROW_BYTES / 2)
            val cipher = escrowCipher(profile, encoded, Cipher.ENCRYPT_MODE, iv).doFinal(bytes)
            return JSONObject().put("version", 1).put("iv", Base64.encodeToString(iv, Base64.NO_WRAP))
                .put("ciphertext", Base64.encodeToString(cipher, Base64.NO_WRAP)).toString()
        } finally { bytes.fill(0) }
    }
    private fun validateKeys(keys: JSONArray): List<JSONObject> {
        require(keys.length() <= MAX_PREVIOUS_KEYS)
        return (0 until keys.length()).map { index -> keys.getJSONObject(index).also {
            require(it.getString("key").length == 44 && Base64.decode(it.getString("key"), Base64.NO_WRAP).size == 32)
            require(it.getString("pinSalt").length <= 64 && Base64.decode(it.getString("pinSalt"), Base64.NO_WRAP).size == 16)
        } }
    }
    /** Ciphertext can survive logout; opening it requires fresh passphrase-derived key material. */
    fun escrowBeforeLogout(context: Context) = synchronized(NativeSecurity) {
        val current = restore(context) ?: run {
            check(!NativeSecurity.prefs(context).contains(HISTORY)) { "Saved recovery key is unavailable" }
            return@synchronized
        }
        val profile = current.getString("profileId")
        val keys = history(context, profile)
        if (keys.isNotEmpty()) {
            val name = escrowName(profile, current.getString("key"))
            val prefs = NativeSecurity.prefs(context)
            require(prefs.contains(name) || prefs.all.keys.count { it.startsWith(ESCROW + profile + ":") } < MAX_PREVIOUS_KEYS)
            check(prefs.edit().putString(name, sealedEscrow(profile, current.getString("key"), keys)).commit())
        }
    }
    /** Owner transitions never depend on cache readability; do not revoke a newer binding. */
    fun releaseOwner(context: Context, profileId: String, expectedBinding: String?): Boolean = synchronized(NativeSecurity) {
        check(NativeSecurity.localOwner(context)?.optString("profileId") == profileId &&
            NativeSecurity.prefs(context).getString("grant", null) == expectedBinding) { "Platform owner changed" }
        var preserved = true
        try { escrowBeforeLogout(context) } catch (_: Exception) { preserved = false }
        finally { NativeSecurity.clear(context) }
        preserved
    }
    fun remember(context: Context, args: JSONObject) = synchronized(NativeSecurity) {
        val grant = NativeSecurity.grant(context) ?: throw SecurityException()
        val profile = grant.getString("profileId")
        require(profile == args.getString("profileId"))
        val encoded = args.getString("key")
        require(encoded.length == 44 && Base64.decode(encoded, Base64.NO_WRAP).size == 32)
        val salt = args.getString("pinSalt")
        require(salt.length <= 64 && Base64.decode(salt, Base64.NO_WRAP).size == 16)
        val previous = read(context, NAME)?.also { require(it.getString("profileId") == profile) }
        val oldKeys = (history(context, profile) + escrowKeys(context, profile, encoded) +
            (previous?.takeIf { it.getString("key") != encoded }?.let { escrowKeys(context, profile, it.getString("key")) } ?: emptyList()))
            .distinctBy { it.getString("key") }.toMutableList()
        require(oldKeys.size <= MAX_PREVIOUS_KEYS)
        if (previous != null && previous.getString("key") != encoded && oldKeys.none { it.getString("key") == previous.getString("key") }) {
            check(oldKeys.size < MAX_PREVIOUS_KEYS) { "Saved key migration must complete before remembering another key. Existing keys were retained." }
            oldKeys.add(JSONObject().put("key", previous.getString("key")).put("pinSalt", previous.getString("pinSalt")))
        }
        val value = JSONObject().put("profileId", profile).put("key", encoded).put("pinSalt", salt).put("localAccess", true)
        val history = JSONObject().put("version", 1).put("profileId", profile).put("keys", JSONArray(oldKeys.filter { it.getString("key") != encoded }))
        // Both sides of the transition commit together; a crash retains keys for every migrated/unmigrated row.
        val prefs = NativeSecurity.prefs(context)
        val name = escrowName(profile, encoded)
        val retained = oldKeys.filter { it.getString("key") != encoded }
        val edit = prefs.edit().putString(NAME, seal(value, NAME)).putString(HISTORY, seal(history, HISTORY))
        if (retained.isNotEmpty()) {
            require(prefs.contains(name) || prefs.all.keys.count { it.startsWith(ESCROW + profile + ":") } < MAX_PREVIOUS_KEYS)
            edit.putString(name, sealedEscrow(profile, encoded, retained))
        }
        // Current factor, previous-factor history and recovery ciphertext are one atomic preferences transaction.
        check(edit.commit())
    }
    private fun seal(value: JSONObject, purpose: String): String {
        val bytes = value.toString().toByteArray(Charsets.UTF_8)
        return try { Base64.encodeToString(NativeSecurity.encrypt(bytes, purpose), Base64.NO_WRAP) } finally { bytes.fill(0) }
    }
    private fun read(context: Context, purpose: String): JSONObject? = NativeSecurity.prefs(context).getString(purpose, null)?.let {
        require(it.length <= MAX_ESCROW_BYTES * 2)
        val bytes = NativeSecurity.decrypt(Base64.decode(it, Base64.NO_WRAP), purpose)
        try { JSONObject(String(bytes, Charsets.UTF_8)) } finally { bytes.fill(0) }
    }
    private fun save(context: Context, value: JSONObject) {
        check(NativeSecurity.prefs(context).edit().putString(NAME, seal(value, NAME)).commit())
    }
    fun restore(context: Context): JSONObject? = synchronized(NativeSecurity) {
        try {
            val grant = NativeSecurity.localOwner(context)
            read(context, NAME)?.takeIf { grant != null && it.getString("profileId") == grant.getString("profileId") }
                ?.apply { remove("expiresAt"); put("localAccess", true) }
        } catch (_: Exception) { null }
    }
    /** Native migration only. No bridge operation exports this list. Revoked/different owners receive no keys. */
    fun history(context: Context, profileId: String): List<JSONObject> = synchronized(NativeSecurity) {
        if (NativeSecurity.localOwner(context)?.optString("profileId") != profileId) return@synchronized emptyList()
        val stored = read(context, HISTORY) ?: return@synchronized emptyList()
        require(stored.getInt("version") == 1 && stored.getString("profileId") == profileId)
        validateKeys(stored.getJSONArray("keys"))
    }
    /** Only after a complete verified native cache rekey; otherwise retain every old key. */
    fun completeRekey(context: Context, profileId: String, currentKey: String) = synchronized(NativeSecurity) {
        val current = restore(context) ?: throw SecurityException("Local access unavailable")
        require(current.getString("profileId") == profileId && current.getString("key") == currentKey)
        check(NativeSecurity.prefs(context).edit().remove(HISTORY).remove(escrowName(profileId, currentKey)).commit())
    }
    // Called only after server-verified bind or foreground session renewal.
    fun renewed(context: Context, grant: JSONObject) = synchronized(NativeSecurity) {
        val value = restore(context) ?: return@synchronized
        if (value.getString("profileId") != grant.getString("profileId")) return@synchronized
        value.put("localAccess", true)
        save(context, value)
    }
    fun clear(context: Context) = synchronized(NativeSecurity) {
        check(NativeSecurity.prefs(context).edit().remove(NAME).remove(HISTORY).commit())
    }
}
