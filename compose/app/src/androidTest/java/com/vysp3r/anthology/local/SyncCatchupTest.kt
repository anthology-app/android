package com.vysp3r.anthology.local

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/** Synthetic journal pages only: no paired host, production profile, network or Desktop writes. */
class SyncCatchupTest {
    private val context=ApplicationProvider.getApplicationContext<Context>()
    private val names=mutableListOf<String>()
    private val group="0123456789abcdef0123456789abcdef"
    private val epoch="abcdef0123456789abcdef0123456789"
    private fun name()="catchup-${UUID.randomUUID()}.sqlite".also { names+=it }
    private fun command(action:String)=JSONObject().put("action",action)
    private fun item(id:String)=JSONObject().put("id",id).put("type","video").put("title","Synthetic catch-up item $id").put("durationSeconds",180)
    private fun response(cursor:Long,more:Boolean,changes:JSONArray=JSONArray(),ack:JSONArray=JSONArray())=JSONObject()
        .put("version",1).put("group_id",group).put("epoch",epoch).put("cursor",cursor).put("more",more).put("changes",changes).put("ack",ack)
    private fun records(store:LocalLibrary,key:String)=store.bootstrap("video").getJSONObject("library").getJSONArray(key)
    @After fun cleanup() { names.forEach(context::deleteDatabase) }

    @Test fun catchupBeyondTwelvePagesResumesDurablyAndOnlyProjectsAfterLateClear() {
        LocalLibrary(context,name()).use { source ->
            source.action("video",command("playback-progress").put("mediaId","abcdefghijk").put("item",item("abcdefghijk")).put("playId","old-play").put("positionSeconds",70))
            // Create >12 full host pages in one fixture transaction, using real journal triggers.
            val db=source.databaseForTests()
            db.beginTransaction()
            try {
                val records=LibraryRecords(db)
                repeat(840) { index -> val id=index.toString().padStart(11,'0'); records.setSignal("video","likes",id,item(id),true) }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
            source.action("video",command("clear-history"))
            val journal=mutableListOf<Pair<Long,JSONObject>>()
            db.rawQuery("SELECT seq,id,actor,counter,clock,entity,record_key,deleted,data,context FROM sync_ops ORDER BY seq",emptyArray()).use { c ->
                while(c.moveToNext()) journal += c.getLong(0) to JSONObject().put("id",c.getString(1)).put("actor",c.getString(2))
                    .put("counter",c.getLong(3)).put("clock",c.getLong(4)).put("entity",c.getString(5)).put("key",c.getString(6))
                    .put("deleted",c.getInt(7)!=0).put("data",JSONObject(c.getString(8))).put("context",JSONObject(c.getString(9)))
            }
            val pages=journal.chunked(128)
            assertTrue(pages.size>12)
            val targetName=name()
            var target=LocalLibrary(context,targetName)
            try {
                target.syncAttach(group,epoch)
                target.action("video",command("set-like").put("mediaId","zzzzzzzzzzz").put("liked",true).put("item",item("zzzzzzzzzzz")))
                val outbound=target.syncRequest(true,true).getJSONArray("changes")
                val accepted=JSONArray((0 until outbound.length()).map { outbound.getJSONObject(it).getString("id") })
                pages.forEachIndexed { index,page ->
                    val more=index<pages.lastIndex
                    target.syncRequest(true,true)
                    val incoming=JSONArray(page.map { it.second })
                    target.syncApply(response(page.last().first,more,incoming,if(index==0) accepted else JSONArray()))
                    assertEquals(page.last().first,target.syncRequest(true,true).getLong("cursor"))
                    assertEquals(page.last().first,target.syncRequest(true,true).getLong("ack"))
                    assertEquals(0,records(target,"history").length())
                    if(more) assertEquals(1,records(target,"likes").length())
                    if(index==11) {
                        target.close(); target=LocalLibrary(context,targetName)
                        assertEquals(page.last().first,target.syncRequest(true,true).getLong("cursor"))
                        assertEquals(1,records(target,"likes").length())
                    }
                }
                assertEquals(841,records(target,"likes").length())
                assertEquals(0,target.syncPending())
                val finalCursor=journal.last().first
                // The final no-change exchange acknowledges the host tail without a new cursor.
                target.syncApply(response(finalCursor,false))
                assertEquals(finalCursor,target.syncRequest(true,true).getLong("ack"))
                assertEquals(841,records(target,"likes").length()); assertEquals(0,records(target,"history").length())
                assertEquals(0,target.syncRequest(true,true).getJSONArray("changes").length())
            } finally { target.close() }
        }
    }

    @Test fun hugeHistoryBeyondOriginalRetryWindowSurvivesRepeatedSessionRestartsAndLateClear() {
        val started=android.os.SystemClock.elapsedRealtime()
        LocalLibrary(context,name()).use { source ->
            val db=source.databaseForTests()
            fun count(database:io.requery.android.database.sqlite.SQLiteDatabase,sql:String)=database.rawQuery(sql,emptyArray()).use { it.moveToFirst(); it.getLong(0) }
            db.beginTransaction()
            try {
                val library=LibraryRecords(db)
                repeat(2500) { index ->
                    val id=index.toString().padStart(11,'0')
                    repeat(2) { occurrence -> library.progress("video",JSONObject().put("mediaId",id).put("item",item(id))
                        .put("playId","scale-$index-$occurrence").put("positionSeconds",30+occurrence)) }
                }
                assertEquals(2500L,count(db,"SELECT COUNT(*) FROM history"))
                assertEquals(5000L,count(db,"SELECT SUM(plays) FROM history"))
                library.clearHistory("video")
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
            val operationCount=count(db,"SELECT COUNT(*) FROM sync_ops")
            val head=count(db,"SELECT MAX(seq) FROM sync_ops")
            assertEquals(17502L,operationCount)
            val expectedPages=((operationCount+127)/128).toInt()
            assertEquals(137,expectedPages)
            assertTrue(operationCount>72*128)
            val targetName=name()
            var target=LocalLibrary(context,targetName)
            var cursor=0L
            var pages=0
            try {
                target.syncAttach(group,epoch)
                target.action("video",command("set-like").put("mediaId","zzzzzzzzzzz").put("liked",true).put("item",item("zzzzzzzzzzz")))
                val local=target.syncRequest(true,true).getJSONArray("changes")
                val accepted=JSONArray((0 until local.length()).map { local.getJSONObject(it).getString("id") })
                // Load only one protocol-sized page, keeping this test's memory bounded too.
                while(cursor<head) {
                    val incoming=JSONArray()
                    db.rawQuery("SELECT seq,id,actor,counter,clock,entity,record_key,deleted,data,context FROM sync_ops WHERE seq>? ORDER BY seq LIMIT 128",arrayOf(cursor.toString())).use { c ->
                        while(c.moveToNext()) {
                            cursor=c.getLong(0)
                            incoming.put(JSONObject().put("id",c.getString(1)).put("actor",c.getString(2)).put("counter",c.getLong(3)).put("clock",c.getLong(4))
                                .put("entity",c.getString(5)).put("key",c.getString(6)).put("deleted",c.getInt(7)!=0).put("data",JSONObject(c.getString(8))).put("context",JSONObject(c.getString(9))))
                        }
                    }
                    assertTrue(incoming.length()>0)
                    target.syncRequest(true,true)
                    target.syncApply(response(cursor,cursor<head,incoming,if(pages==0) accepted else JSONArray()))
                    pages++
                    if(pages%12==0 && cursor<head) {
                        assertEquals(0L,count(target.databaseForTests(),"SELECT COUNT(*) FROM history"))
                        assertEquals(0L,count(target.databaseForTests(),"SELECT COUNT(*) FROM positions"))
                        assertEquals(1L,count(target.databaseForTests(),"SELECT COUNT(*) FROM likes"))
                        target.close(); target=LocalLibrary(context,targetName)
                        assertEquals(cursor,target.syncRequest(true,true).getLong("cursor"))
                        assertEquals(cursor,target.syncRequest(true,true).getLong("ack"))
                    }
                }
                assertEquals(expectedPages,pages)
                assertEquals(0L,count(target.databaseForTests(),"SELECT COUNT(*) FROM history"))
                assertEquals(0L,count(target.databaseForTests(),"SELECT COUNT(*) FROM positions"))
                assertEquals(2501L,count(target.databaseForTests(),"SELECT COUNT(*) FROM media"))
                assertEquals(1L,count(target.databaseForTests(),"SELECT COUNT(*) FROM likes"))
                assertEquals(0,target.syncPending())
                target.syncApply(response(head,false))
                assertEquals(head,target.syncRequest(true,true).getLong("ack"))
                assertEquals(0L,count(target.databaseForTests(),"SELECT COUNT(*) FROM history"))
                assertEquals(0,target.syncRequest(true,true).getJSONArray("changes").length())
                android.util.Log.i("SyncCatchupFixture","5000 plays; $operationCount operations; $pages pages; duration_ms=${android.os.SystemClock.elapsedRealtime()-started}")
            } finally { target.close() }
        }
    }

    @Test fun privacyFilteredEmptyPagesAdvanceCursorAndFinalEmptyTailProjectsDurableIncoming() {
        LocalLibrary(context,name()).use { source ->
            source.action("video",command("set-like").put("mediaId","abcdefghijk").put("liked",true).put("item",item("abcdefghijk")))
            val ops=source.syncRequest(false,false).getJSONArray("changes")
            val targetName=name()
            var target=LocalLibrary(context,targetName)
            try {
                target.syncAttach(group,epoch); target.syncRequest(false,false)
                target.syncApply(response(128,true,ops))
                assertEquals(0,records(target,"likes").length())
                // Desktop consumes omitted history rows in its cursor even when output is empty.
                for(page in 2..14) {
                    target.syncApply(response(page*128L,true))
                    assertEquals(page*128L,target.syncRequest(false,false).getLong("cursor"))
                }
                target.close(); target=LocalLibrary(context,targetName)
                assertEquals(1792L,target.syncRequest(false,false).getLong("ack"))
                target.syncApply(response(1792,false))
                assertEquals(1,records(target,"likes").length())
                assertEquals(0,records(target,"history").length())
                assertEquals(0,target.syncPending())
            } finally { target.close() }
        }
    }
}
