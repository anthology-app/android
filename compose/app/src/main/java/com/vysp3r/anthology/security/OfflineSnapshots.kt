package com.vysp3r.anthology.security

import android.content.Context
import android.util.Base64
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.OfflineUnlock
import org.json.JSONObject

/** Read-only fallback is authorized by the independent local owner, never API cookies. */
class OfflineSnapshots(private val context: Context) : java.io.Closeable {
    private val storage = LegacyStorageMigration(context)
    override fun close() { storage.close() }
    private fun key(profileId: String): ByteArray? {
        val owner = NativeSecurity.localOwner(context) ?: return null
        if (owner.optString("profileId") != profileId) return null
        val unlocked = OfflineUnlock.restore(context) ?: return null
        if (unlocked.optString("profileId") != profileId) return null
        return Base64.decode(unlocked.getString("key"), Base64.DEFAULT).takeIf { it.size == 32 }
    }
    fun recent(profileId: String, route: String): List<JSONObject> {
        val prefix = cacheKey(route)
        return storage.recentCacheKeys(profileId, route).filter { it == prefix || it.startsWith("$prefix?") }
            .mapNotNull { read(profileId, it, includeSavedAt = true) }
    }
    fun read(profileId: String, cacheKey: String, includeSavedAt: Boolean = false, touch: Boolean = true): JSONObject? {
        val currentKey = key(profileId) ?: return null
        val previous = OfflineUnlock.history(context, profileId).map { Base64.decode(it.getString("key"), Base64.DEFAULT) }
        try {
            val record = storage.read("entries", "$profileId\u0000$cacheKey") ?: return null
            require(record.getString("profileId") == profileId && record.getString("key") == cacheKey)
            val encoded = record.getJSONObject("envelope")
            val envelope = PrivateEnvelope.Sealed(encoded.getInt("version"), Base64.decode(encoded.getString("iv"), Base64.DEFAULT),
                Base64.decode(encoded.getString("ciphertext"), Base64.DEFAULT))
            for (candidate in listOf(currentKey) + previous) {
                val plain = try { PrivateEnvelope.open(envelope, candidate) }
                    catch (_: javax.crypto.AEADBadTagException) { continue }
                try {
                    val result = JSONObject(String(plain, Charsets.UTF_8))
                    check(NativeSecurity.localOwner(context)?.optString("profileId") == profileId) { "Local access revoked" }
                    if (touch) storage.touchCache(profileId, "$profileId\u0000$cacheKey")
                    if (includeSavedAt) result.put("_nativeSavedAt", record.optLong("updatedAt", 0))
                    return result
                } finally { plain.fill(0) }
            }
            error("The saved data key is unavailable")
        } finally { currentKey.fill(0); previous.forEach { it.fill(0) } }
    }
    /** Run after remember(), on online restore, and before intentional sign-out releases keys. */
    fun rekeyProfile(profileId: String) {
        val unlocked = OfflineUnlock.restore(context) ?: return
        require(unlocked.getString("profileId") == profileId)
        val previous = OfflineUnlock.history(context, profileId)
        if (previous.isEmpty()) return
        val encoded = unlocked.getString("key")
        val currentKey = Base64.decode(encoded, Base64.NO_WRAP)
        val previousKeys = previous.map { Base64.decode(it.getString("key"), Base64.NO_WRAP) }
        fun authorized() = NativeSecurity.localOwner(context)?.optString("profileId") == profileId &&
            OfflineUnlock.restore(context)?.optString("key") == encoded
        try {
            storage.rekeyProfile(profileId, currentKey, previousKeys, ::authorized)
            synchronized(NativeSecurity) {
                check(authorized()) { "Local access changed" }
                OfflineUnlock.completeRekey(context, profileId, encoded)
            }
        } finally { currentKey.fill(0); previousKeys.forEach { it.fill(0) } }
    }
    fun write(profileId: String, cacheKey: String, payload: JSONObject, fillOnly: Boolean = false) {
        require(NativeSecurity.grant(context)?.optString("profileId") == profileId)
        val key = key(profileId) ?: run {
            if (fillOnly) throw SecurityException("Local access unavailable")
            return
        }
        val plain = payload.toString().toByteArray(Charsets.UTF_8)
        try {
            val envelope = PrivateEnvelope.seal(plain, key)
            val now = System.currentTimeMillis()
            synchronized(NativeSecurity) {
                require(NativeSecurity.grant(context)?.optString("profileId") == profileId)
                val latest = key(profileId) ?: throw SecurityException("Local access changed")
                try { require(latest.contentEquals(key)) { "Local key changed" } } finally { latest.fill(0) }
                storage.writeCacheRecord(JSONObject().put("id", "$profileId\u0000$cacheKey").put("profileId", profileId)
                    .put("key", cacheKey).put("updatedAt", now).put("lastAccessed", now).put("size", envelope.ciphertext.size)
                    .put("envelope", JSONObject().put("version", 1).put("iv", Base64.encodeToString(envelope.iv, Base64.NO_WRAP))
                        .put("ciphertext", Base64.encodeToString(envelope.ciphertext, Base64.NO_WRAP))), fillOnly)
            }
        } finally { key.fill(0); plain.fill(0) }
    }
    companion object {
        fun cacheKey(route: String): String = when (route) {
            "contacts" -> "api:/api/dashboard-contacts"
            "calendar" -> "api:/api/dashboard-profile-calendar"
            "rss" -> "api:/api/dashboard-rss"
            "mail" -> "api:/api/dashboard-profile-mail"
            "bootstrap" -> "api:/api/dashboard-profiles/bootstrap"
            "home" -> "native:v1/home"
            "profile" -> "profile"
            "weather" -> "api:/api/dashboard-weather"
            "notifications" -> "api:/api/dashboard-notifications"
            "notification-history" -> "api:/api/dashboard-notification-history"
            "bookmarks" -> "api:/api/dashboard-profiles/bookmarks"
            else -> throw IllegalArgumentException("Not an offline application snapshot")
        }
    }
}
