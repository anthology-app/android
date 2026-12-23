package com.vysp3r.anthology.sync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal data class SyncCredential(val address: String, val fingerprint: String, val token: String,
    val device: String, val group: String, val epoch: String, val owner: String) {
    override fun toString() = "SyncCredential(redacted)"
    fun json() = JSONObject().put("address", address).put("fingerprint", fingerprint).put("token", token)
        .put("device", device).put("group", group).put("epoch", epoch).put("owner", owner)
}

/** Credentials are encrypted with a non-exportable Android Keystore AES-GCM key.
 * The application disables backup; neither the credential nor its key is exported. */
internal object SyncSecrets {
    private const val ALIAS = "anthology-sync-v1"
    fun preferences(context: Context) = context.getSharedPreferences("anthology-sync-v1", Context.MODE_PRIVATE)

    @Synchronized private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build())
        }.generateKey()
    }

    fun read(context: Context): SyncCredential? {
        val encoded = preferences(context).getString("credential", null) ?: return null
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        require(bytes.size in 29..16384)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        val value = JSONObject(String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8))
        return SyncCredential(value.getString("address"), value.getString("fingerprint"), value.getString("token"),
            value.getString("device"), value.getString("group"), value.getString("epoch"), value.getString("owner"))
    }

    fun write(context: Context, value: SyncCredential) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val bytes = cipher.iv + cipher.doFinal(value.json().toString().toByteArray(Charsets.UTF_8))
        check(preferences(context).edit().putString("credential", Base64.encodeToString(bytes, Base64.NO_WRAP))
            .putBoolean("paired", true).putString("address", value.address).putString("fingerprint", value.fingerprint)
            .putString("owner", value.owner).commit()) { "The pairing could not be saved. Check device storage." }
    }

    fun forget(context: Context) {
        check(preferences(context).edit().remove("credential").remove("address").remove("fingerprint").remove("owner")
            .putBoolean("paired", false).putBoolean("enabled", false).putBoolean("incoming_more", false).remove("last_success").remove("error").remove("sharing_notice").remove("recovery")
            .remove("pending").remove("transfer_batches").remove("transfer_received").remove("last_activity")
            .remove("receive_remaining").remove("transfer_active").remove("transfer_sent").remove("send_remaining").commit())
        KeyStore.getInstance("AndroidKeyStore").apply { load(null); if (containsAlias(ALIAS)) deleteEntry(ALIAS) }
    }
}
