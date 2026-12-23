package com.vysp3r.anthology

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.SystemClock
import org.json.JSONObject
import java.io.File

class ListeningOutbox(private val context:Context, private val send:(String,JSONObject)->Unit={owner,record->NativeMusicApi.action(context,owner,record);Unit}) : java.io.Closeable {
    private val db=SQLiteDatabase.openOrCreateDatabase(File(context.filesDir,"listening-outbox.sqlite"),null).apply { execSQL("CREATE TABLE IF NOT EXISTS reports(id TEXT PRIMARY KEY, value BLOB NOT NULL)") }
    @Synchronized fun save(profile:String,record:JSONObject) {
        val id=record.getString("playId")
        require(id.length in 1..128 && record.toString().length<=16384)
        db.rawQuery("SELECT COUNT(*) FROM reports",null).use { it.moveToFirst(); require(it.getInt(0)<1000 || db.rawQuery("SELECT 1 FROM reports WHERE id=?",arrayOf(id)).use { old->old.moveToFirst() }) }
        val value=JSONObject().put("profile",profile).put("record",record)
        db.execSQL("INSERT OR REPLACE INTO reports VALUES (?,?)",arrayOf(id,NativeSecurity.encrypt(value.toString().toByteArray(),"report:$id")))
    }
    fun flush() {
        val profile=NativeSecurity.grant(context)?.optString("profileId") ?: return
        val values=mutableListOf<Pair<String,ByteArray>>()
        // Scan the bounded retained queue, then select this owner. Applying LIMIT25
        // before decrypting ownership can permanently starve every later profile.
        synchronized(this){db.rawQuery("SELECT id,value FROM reports WHERE length(value)<=65536 ORDER BY rowid LIMIT 1000",null).use { c->while(c.moveToNext())values.add(Pair(c.getString(0),c.getBlob(1))) }}
        val deadline=SystemClock.elapsedRealtime()+45000
        var sent=0
        for((id,bytes) in values){
            if(sent>=25 || SystemClock.elapsedRealtime()>=deadline || NativeSecurity.grant(context)?.optString("profileId")!=profile)return
            val value=try {
                val plain=NativeSecurity.decrypt(bytes,"report:$id")
                try {JSONObject(String(plain))} finally {plain.fill(0)}
            } catch(_:Exception){continue} // Retain unreadable records; never delete another owner's history.
            if(value.optString("profile")!=profile)continue
            val record=value.optJSONObject("record") ?: continue
            try { send(profile,record) }
            catch(error:NativeHttpException){ if(error.status !in listOf(410,422)) return }
            catch(_:Exception){return}
            sent++
            synchronized(this){db.execSQL("DELETE FROM reports WHERE id=? AND value=?",arrayOf(id,bytes))}
        }
    }
    @Synchronized override fun close(){db.close()}
}
