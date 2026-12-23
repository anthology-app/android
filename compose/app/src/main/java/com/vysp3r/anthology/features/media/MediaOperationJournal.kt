package com.vysp3r.anthology.features.media

import android.content.Context
import android.util.Base64
import com.vysp3r.anthology.NativeSecurity
import org.json.JSONObject

/** Persist the receipt identifier before dispatch; process death never grants permission to repeat a create. */
class MediaOperationJournal(context: Context, profileId: String, route: String) {
    private val preferences = NativeSecurity.prefs(context)
    private val key = "compose-media-operation-$profileId-$route"
    fun pending(): String? {
        val encoded = preferences.getString(key, null) ?: return null
        return try {
            JSONObject(String(NativeSecurity.decrypt(Base64.decode(encoded, Base64.NO_WRAP), key), Charsets.UTF_8)).getString("id")
        } catch (_: Exception) { "unreadable" }
    }
    fun begin(id: String) {
        check(pending() == null) { "Reconcile the previous playlist creation first." }
        val bytes = JSONObject().put("id", id).toString().toByteArray(Charsets.UTF_8)
        val encoded = Base64.encodeToString(NativeSecurity.encrypt(bytes, key), Base64.NO_WRAP)
        check(preferences.edit().putString(key, encoded).commit()) { "Could not record the operation safely." }
    }
    fun completed(id: String) {
        check(pending() == id)
        check(preferences.edit().remove(key).commit())
    }
}
