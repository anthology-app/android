package com.vysp3r.anthology.api

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import com.vysp3r.anthology.NativeSecurity
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

data class PendingNativeOperation(val id: String, val route: String, val action: String,
    val createdAt: Long, val status: String)

/** Durable requestless metadata. Bodies, mail text, contacts and credentials are never retained. */
class NativeOperationJournal(context: Context) : java.io.Closeable {
    private val file = File(context.filesDir, "native-operations.sqlite")
    private val database = SQLiteDatabase.openOrCreateDatabase(file, null).apply {
        enableWriteAheadLogging()
        execSQL("PRAGMA synchronous=FULL")
        execSQL("CREATE TABLE IF NOT EXISTS operations(profile TEXT NOT NULL,id TEXT NOT NULL,value TEXT NOT NULL,PRIMARY KEY(profile,id))")
    }
    // Recover on the first IO operation, not in the Activity/ViewModel constructor.
    private fun ensureRecovered() = synchronized(initialized) {
        if (!initialized.contains(file.absolutePath)) { recoverInterrupted(); initialized.add(file.absolutePath) }
    }
    private fun purpose(profile: String, id: String) = "native-operation:$profile:$id"
    private fun decode(profile: String, id: String, value: String): JSONObject {
        val bytes = NativeSecurity.decrypt(Base64.decode(value, Base64.NO_WRAP), purpose(profile, id))
        return try { JSONObject(String(bytes, Charsets.UTF_8)) } finally { bytes.fill(0) }
    }
    private fun save(profile: String, id: String, value: JSONObject) {
        val bytes = value.toString().toByteArray(Charsets.UTF_8)
        try {
            val encoded = Base64.encodeToString(NativeSecurity.encrypt(bytes, purpose(profile, id)), Base64.NO_WRAP)
            database.execSQL("INSERT OR REPLACE INTO operations(profile,id,value) VALUES(?,?,?)", arrayOf(profile, id, encoded))
        } finally { bytes.fill(0) }
    }
    private fun read(profile: String, id: String): JSONObject? =
        database.rawQuery("SELECT value FROM operations WHERE profile=? AND id=?", arrayOf(profile, id)).use {
            if (it.moveToFirst()) decode(profile, id, it.getString(0)) else null
        }
    @Synchronized fun begin(profile: String, id: String, route: String, action: String, request: ByteArray) {
        ensureRecovered()
        require(profile.matches(Regex("[A-Za-z0-9_-]{1,64}")) && NativeApiPolicy.validOperationId(id))
        require(NativeApiPolicy.requiresOperationId(route, action))
        val digest = MessageDigest.getInstance("SHA-256").apply { update(route.toByteArray(Charsets.UTF_8)); update(0.toByte()); update(request) }
            .digest().joinToString("") { "%02x".format(it) }
        database.beginTransaction()
        try {
            read(profile, id)?.let {
                require(it.getString("fingerprint") == digest) { "Operation identifier belongs to another request" }
                throw NativeWriteUncertainException(id, IllegalStateException("This operation was already submitted. Inspect its receipt before another action."))
            }
            val profileCount = database.rawQuery("SELECT COUNT(*) FROM operations WHERE profile=?", arrayOf(profile)).use { it.moveToFirst(); it.getLong(0) }
            val totalCount = database.rawQuery("SELECT COUNT(*) FROM operations", emptyArray()).use { it.moveToFirst(); it.getLong(0) }
            check(profileCount < 1000 && totalCount < 20000) { "Operation receipt capacity reached. Contact the operator; do not delete records or retry automatically." }
            save(profile, id, JSONObject().put("id", id).put("route", route).put("action", action)
                .put("fingerprint", digest).put("createdAt", System.currentTimeMillis()).put("status", "pending"))
            database.setTransactionSuccessful()
        } finally { database.endTransaction() }
    }
    @Synchronized fun finish(profile: String, id: String, complete: Boolean) {
        val entry = read(profile, id) ?: return
        // A failed later receipt lookup must not erase known completion.
        if (entry.optString("status") != "complete" || complete) {
            entry.put("status", if (complete) "complete" else "uncertain")
            save(profile, id, entry)
        }
    }
    @Synchronized fun pending(profile: String): List<PendingNativeOperation> {
        ensureRecovered()
        return database.rawQuery("SELECT id,value FROM operations WHERE profile=?", arrayOf(profile)).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0); val value = decode(profile, id, cursor.getString(1))
                    if (value.getString("status") !in setOf("complete", "reconciled")) add(PendingNativeOperation(id, value.getString("route"),
                        value.getString("action"), value.getLong("createdAt"), value.getString("status")))
                }
            }.sortedByDescending { it.createdAt }
        }
    }
    @Synchronized fun acknowledgeReconciliation(profile: String, id: String) {
        val entry = read(profile, id) ?: throw IllegalArgumentException("Unknown local operation")
        if (entry.optString("status") != "complete") save(profile, id, entry.put("status", "reconciled"))
    }
    @Synchronized internal fun recoverInterrupted() {
        val pending = database.rawQuery("SELECT profile,id,value FROM operations", emptyArray()).use { cursor ->
            buildList { while (cursor.moveToNext()) {
                val profile = cursor.getString(0); val id = cursor.getString(1)
                val value = decode(profile, id, cursor.getString(2))
                if (value.optString("status") == "pending") add(Triple(profile, id, value))
            } }
        }
        pending.forEach { (profile, id, value) -> save(profile, id, value.put("status", "uncertain")) }
    }
    override fun close() { database.close() }
    companion object { private val initialized = ConcurrentHashMap.newKeySet<String>() }
}
