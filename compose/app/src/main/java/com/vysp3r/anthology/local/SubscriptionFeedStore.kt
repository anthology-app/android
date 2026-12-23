package com.vysp3r.anthology.local

import io.requery.android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Bounded, device-local channel archive. A new follow never inherits an old cursor. */
internal class SubscriptionFeedStore(private val db: SQLiteDatabase, private val limit: Int = 512) {
    data class Channel(val id: String, val service: String, val name: String, val follow: String, val cursor: String?, val pages: Int)
    data class Checkpoint(val cursor: String?, val pages: Int, val exhausted: Boolean)

    fun reconcile() {
        db.execSQL("DELETE FROM android_subscription_channels WHERE NOT EXISTS(SELECT 1 FROM follows f JOIN creators c ON c.id=f.creator_id WHERE c.kind='channel' AND c.id=android_subscription_channels.creator_id AND (f.id||':'||f.created_at)=android_subscription_channels.source_follow)")
        db.execSQL("DELETE FROM android_subscription_items WHERE creator_id NOT IN (SELECT creator_id FROM android_subscription_channels)")
        db.execSQL("INSERT OR IGNORE INTO android_subscription_channels(creator_id,follow_id,source_follow) SELECT c.id,lower(hex(randomblob(16))),f.id||':'||f.created_at FROM creators c JOIN follows f ON f.creator_id=c.id WHERE c.kind='channel'")
    }

    fun next(now: Long, older: Boolean, excluded: Set<String> = emptySet(), checkpoints: Map<String,Checkpoint> = emptyMap()): Channel? {
        data class Candidate(val channel: Channel, val unchecked: Boolean, val checked: Long)
        val states = mutableListOf<Candidate>()
        db.rawQuery("SELECT c.id,c.service_id,c.name,s.follow_id,s.cursor,s.pages,s.checked_at,s.exhausted FROM android_subscription_channels s JOIN creators c ON c.id=s.creator_id WHERE s.next_attempt<=?",arrayOf(now.toString())).use { c ->
            while (c.moveToNext()) {
                val loaded=if(older) checkpoints[c.getString(0)+":"+c.getString(3)] else null
                val pages=loaded?.pages ?: c.getInt(5)
                val checked=c.getLong(6)
                val exhausted=loaded?.exhausted ?: (c.getInt(7)!=0)
                val eligible=if(older) loaded?.let { !it.exhausted && it.pages<100 } ?: (checked==0L || (!exhausted && pages<100))
                    else checked==0L || checked<=now-REFRESH_MS
                val item=Channel(c.getString(0),c.getString(1),c.getString(2),c.getString(3),loaded?.cursor ?: if(c.isNull(4)) null else c.getString(4),pages)
                if(eligible && item.id !in excluded) states+=Candidate(item,checked==0L && loaded==null,checked)
            }
        }
        return states.sortedWith(compareByDescending<Candidate> { it.unchecked }.thenBy { it.channel.pages }.thenBy { it.checked }.thenBy { it.channel.id })
            .firstOrNull()?.channel?.let { if(!older) it.copy(cursor=null,pages=0) else it }
    }

    fun save(channel: Channel, page: JSONObject, now: Long): Boolean {
        // A follow may have been removed or re-created while extraction was running.
        if (!current(channel)) return false
        val rows = page.getJSONArray("items"); require(rows.length()<=500)
        val records = LibraryRecords(db)
        for (index in 0 until rows.length()) {
            val raw = rows.getJSONObject(index)
            if (!raw.optBoolean("available",true)) continue
            val media = records.remember("video", raw)
            val published = records.metadata("video",raw.getString("id"))?.optLong("publishedAt")?.coerceAtLeast(0) ?: 0
            db.execSQL("INSERT INTO android_subscription_items(creator_id,media_id,published_at,seen_at) VALUES(?,?,?,?) ON CONFLICT(creator_id,media_id) DO UPDATE SET published_at=CASE WHEN excluded.published_at>0 THEN excluded.published_at ELSE android_subscription_items.published_at END", arrayOf<Any?>(channel.id,media,published,now))
        }
        val cursor = page.optString("providerCursor").takeIf { it.isNotBlank() && it!="null" }
        require(cursor==null || cursor.length<=16384)
        if(page.optBoolean("snapshotSafe",true))
            db.execSQL("UPDATE android_subscription_channels SET cursor=?,exhausted=?,checked_at=?,next_attempt=0,failures=0,pages=? WHERE creator_id=? AND follow_id=?",arrayOf<Any?>(cursor,if(cursor==null)1 else 0,now,channel.pages+1,channel.id,channel.follow))
        else failure(channel,now)
        val retained="SELECT rowid FROM android_subscription_items ORDER BY published_at DESC,seen_at DESC,media_id LIMIT ${limit.coerceIn(128,8192)}"
        // A durable checkpoint is valid only while every earlier archived page
        // survives. The active visit carries its own cursor and loaded rows.
        db.execSQL("UPDATE android_subscription_channels SET cursor=NULL,exhausted=0,pages=0 WHERE creator_id IN (SELECT creator_id FROM android_subscription_items WHERE rowid NOT IN ($retained))")
        db.execSQL("DELETE FROM android_subscription_items WHERE rowid NOT IN ($retained)")
        return true
    }

    fun failure(channel: Channel, now: Long) {
        if (!current(channel)) return
        db.execSQL("UPDATE android_subscription_channels SET next_attempt=?+MIN(1800000,30000*(1 << MIN(failures,6))),failures=MIN(failures+1,7),cursor=CASE WHEN ? IS NULL THEN cursor ELSE NULL END,pages=CASE WHEN ? IS NULL THEN pages ELSE 0 END,exhausted=0 WHERE creator_id=? AND follow_id=?",arrayOf<Any?>(now,channel.cursor,channel.cursor,channel.id,channel.follow))
    }

    private fun current(channel: Channel) = db.rawQuery("SELECT 1 FROM follows f JOIN android_subscription_channels s ON s.creator_id=f.creator_id WHERE s.creator_id=? AND s.follow_id=? AND (f.id||':'||f.created_at)=s.source_follow",arrayOf(channel.id,channel.follow)).use { it.moveToFirst() }

    fun memberships(): Set<String> = db.rawQuery("SELECT s.creator_id||':'||s.follow_id FROM android_subscription_channels s JOIN follows f ON f.creator_id=s.creator_id WHERE (f.id||':'||f.created_at)=s.source_follow",emptyArray()).use { c -> buildSet { while(c.moveToNext()) add(c.getString(0)) } }

    fun sessionRows(channel: Channel, rows: JSONArray): JSONArray {
        val result=JSONArray()
        if(!current(channel)) return result
        val records=LibraryRecords(db)
        for(index in 0 until rows.length()) {
            val row=rows.getJSONObject(index)
            if(row.optBoolean("available",true)) records.metadata("video",row.getString("id"))?.let {
                result.put(it.put("subscriptionSources",JSONArray().put(channel.id+":"+channel.follow)))
            }
        }
        return result
    }

    fun response(partial: Boolean = false, checkpoints: Map<String,Checkpoint> = emptyMap()): JSONObject {
        val rows = JSONArray()
        db.rawQuery("SELECT m.service_id,MAX(s.published_at),MAX(s.seen_at),json_group_array(s.creator_id||':'||channels.follow_id) FROM android_subscription_items s JOIN media m ON m.id=s.media_id JOIN follows f ON f.creator_id=s.creator_id JOIN android_subscription_channels channels ON channels.creator_id=s.creator_id GROUP BY m.id ORDER BY MAX(s.published_at) DESC,MAX(s.seen_at) DESC,m.id LIMIT ${limit.coerceIn(128,8192)}",emptyArray()).use { c ->
            val records=LibraryRecords(db)
            while(c.moveToNext()) records.metadata("video",c.getString(0))?.let { rows.put(it.put("publishedAt",c.getLong(1)).put("subscriptionSources",JSONArray(c.getString(3)))) }
        }
        val hasMore = db.rawQuery("SELECT creator_id,follow_id,checked_at,exhausted,pages FROM android_subscription_channels",emptyArray()).use { c ->
            var more=false
            while(c.moveToNext()) {
                val loaded=checkpoints[c.getString(0)+":"+c.getString(1)]
                if(loaded?.let { !it.exhausted && it.pages<100 } ?: (c.getLong(2)==0L || c.getInt(3)==0 && c.getInt(4)<100)) more=true
            }
            more
        }
        val initialPending = db.rawQuery("SELECT 1 FROM android_subscription_channels WHERE checked_at=0 AND failures=0 LIMIT 1",emptyArray()).use { it.moveToFirst() }
        return JSONObject().put("items",rows).put("cached",true).put("partial",partial).put("complete",!hasMore)
            .put("continuation",if(hasMore) "local-subscriptions:${UUID.randomUUID()}" else JSONObject.NULL)
            .put("continuationPurpose","subscriptions").put("subscriptionRefreshPending",initialPending)
    }

    companion object { const val REFRESH_MS=15*60*1000L }
}
