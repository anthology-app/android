package com.vysp3r.anthology

import android.content.Context
import android.util.Base64
import org.json.JSONObject

object NativeSecurity {
    const val ORIGIN = "https://home.vysp3r.com"
    private data class VerifiedOwner(val preferences: android.content.SharedPreferences, val envelope: String, val profile: String)
    @Volatile private var verifiedOwner: VerifiedOwner? = null
    private fun key(): javax.crypto.SecretKey {
        val store = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val alias = "glasshaven-native-v1"
        (store.getKey(alias, null) as? javax.crypto.SecretKey)?.let { return it }
        val generator = javax.crypto.KeyGenerator.getInstance("AES", "AndroidKeyStore")
        generator.init(android.security.keystore.KeyGenParameterSpec.Builder(alias,
            android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes("GCM").setEncryptionPaddings("NoPadding").build())
        return generator.generateKey()
    }
    @Synchronized fun encrypt(bytes: ByteArray, purpose: String): ByteArray {
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(purpose.toByteArray())
        return cipher.iv + cipher.doFinal(bytes)
    }
    @Synchronized fun decrypt(bytes: ByteArray, purpose: String): ByteArray {
        require(bytes.size >= 28)
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE, key(), javax.crypto.spec.GCMParameterSpec(128, bytes.copyOfRange(0,12)))
        cipher.updateAAD(purpose.toByteArray())
        return cipher.doFinal(bytes.copyOfRange(12,bytes.size))
    }
    fun prefs(context: Context) = context.getSharedPreferences("glasshaven-native", Context.MODE_PRIVATE)
    @Synchronized fun saveGrant(context: Context, value: JSONObject) {
        val previous = localOwner(context)
        if(previous != null && previous.optString("profileId") != value.optString("profileId")) {
            OfflineUnlock.clear(context)
            prefs(context).edit().remove("notification-seen").commit()
        }
        val local = JSONObject()
        for(field in listOf("profileId","musicOwner","videoOwner","offlineToken")) if(value.has(field)) local.put(field,value.get(field))
        // An online renewal keeps the existing revocation token.
        if(!local.has("offlineToken") && previous!=null && previous.optString("profileId")==value.optString("profileId") && previous.has("offlineToken")) local.put("offlineToken",previous.getString("offlineToken"))
        prefs(context).edit().remove("local-revoked").putString("local-owner",Base64.encodeToString(encrypt(local.toString().toByteArray(),"local-owner"),Base64.NO_WRAP)).commit()
        prefs(context).edit().putString("grant", Base64.encodeToString(encrypt(value.toString().toByteArray(), "grant"), Base64.NO_WRAP)).commit()
        OfflineUnlock.renewed(context, value)
    }
    private fun storedGrant(context: Context): JSONObject? = try {
        prefs(context).getString("grant",null)?.let { JSONObject(String(decrypt(Base64.decode(it,Base64.NO_WRAP),"grant"))) }
    } catch(_:Exception) { null }
    /** Compatibility name for platform consumers; local installations never expire. */
    fun grant(context: Context): JSONObject? = if (prefs(context).getBoolean("local-client-v1", false)) localOwner(context)
        else storedGrant(context)?.takeIf { !it.has("expiresAt") || it.optLong("expiresAt") > System.currentTimeMillis() }

    /** Preserve legacy download ownership and keys before enabling account-free operation. */
    @Synchronized fun ensureLocal(context: Context): JSONObject {
        val preferences = prefs(context)
        val previous = localOwner(context) ?: storedGrant(context)
        check(previous != null || (!preferences.contains("local-owner") && !preferences.contains("grant"))) {
            "Existing device storage could not be opened. Its original data has been retained."
        }
        val profile = previous?.optString("profileId")?.takeIf { it.isNotBlank() }
            ?: "local-" + java.util.UUID.randomUUID().toString()
        val owner = JSONObject().put("profileId", profile)
            .put("musicOwner", previous?.optString("musicOwner")?.takeIf { it.isNotBlank() } ?: "$profile-music")
            .put("videoOwner", previous?.optString("videoOwner")?.takeIf { it.isNotBlank() } ?: "$profile-video")
        check(preferences.edit().putString("local-owner", Base64.encodeToString(
            encrypt(owner.toString().toByteArray(Charsets.UTF_8), "local-owner"), Base64.NO_WRAP))
            .putBoolean("local-client-v1", true).remove("local-revoked").commit())
        OfflineUnlock.ensureLocal(context, profile)
        // Server tokens no longer authorize anything. Remove them only after local keys are safe.
        check(preferences.edit().remove("grant").commit())
        return owner
    }
    @Synchronized fun localOwner(context: Context): JSONObject? = try {
        prefs(context).getString("local-owner",null)?.let { JSONObject(String(decrypt(Base64.decode(it,Base64.NO_WRAP),"local-owner"))) }
            ?: storedGrant(context)?.let { value ->
                // Upgrade an existing still-valid installation without changing
                // its server expiry. A subsequent bind supplies the check token.
                val local=JSONObject()
                for(field in listOf("profileId","musicOwner","videoOwner")) if(value.has(field)) local.put(field,value.get(field))
                prefs(context).edit().putString("local-owner",Base64.encodeToString(encrypt(local.toString().toByteArray(),"local-owner"),Base64.NO_WRAP)).commit()
                local
            }
    } catch(_:Exception) { null }
    /** Hot playback/artwork checks still see every owner change without reopening Keystore per read. */
    fun isLocalOwner(context: Context, profile: String): Boolean {
        if (profile.isBlank()) return false
        val preferences = prefs(context)
        val envelope = preferences.getString("local-owner", null)
        verifiedOwner?.let { known ->
            if (known.preferences === preferences && known.envelope == envelope) return known.profile == profile
        }
        return synchronized(this) {
            val current = preferences.getString("local-owner", null)
            val known = verifiedOwner
            if (known != null && known.preferences === preferences && known.envelope == current) {
                return@synchronized known.profile == profile
            }
            val actual = localOwner(context)?.optString("profileId")?.takeIf { it.isNotBlank() }
            // Legacy owner migration creates the encrypted value during localOwner().
            val verified = preferences.getString("local-owner", null)
            if (actual != null && verified != null && (current == null || current == verified)) {
                verifiedOwner = VerifiedOwner(preferences, verified, actual)
                actual == profile
            } else false
        }
    }
    fun checkLocal(context: Context): JSONObject? = localOwner(context)
    /** Compatibility for old worker error handlers; remote errors cannot revoke local data. */
    internal fun checkRejectedGrant(context: Context, rejectedToken: String,
        check: (String, String) -> JSONObject = { token, operation -> request(token, operation) }) {
        // Device ownership is independent of provider authentication and connectivity.
    }
    @Synchronized fun clear(context: Context) {
        verifiedOwner = null
        PlaylistDownloads.cancel(context)
        OfflineUnlock.clear(context)
        CarMusicResume.clearQueue(context)
        prefs(context).edit().remove("grant").remove("local-owner").remove("local-client-v1").remove("local-revoked").remove("notification-enabled").remove("notification-seen").commit()
        (context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as android.app.job.JobScheduler).apply { cancel(7311); cancel(7313) }
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager).apply { cancel(7311); cancel(7313) }
    }
    fun request(token: String, operation: String, method: String = "GET"): JSONObject {
        throw UnsupportedOperationException("Server registration has been retired; Anthology uses a local library.")
    }
}
