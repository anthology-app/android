package com.vysp3r.anthology.local

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/** Synthetic peers use the exact shared SQL and durable Android adapter, without a provider/network. */
class SharedLibrarySyncTest {
    private val context=ApplicationProvider.getApplicationContext<Context>()
    private val names=mutableListOf<String>()
    private val group="0123456789abcdef0123456789abcdef"; private val epoch="abcdef0123456789abcdef0123456789"
    private fun library()=LocalLibrary(context,"sync-fixture-${UUID.randomUUID()}.sqlite".also { names+=it }).apply { syncAttach(group,epoch) }
    @After fun clean() { names.forEach(context::deleteDatabase) }
    private fun command(action:String)=JSONObject().put("action",action)
    private fun item(id:String="abcdefghijk")=JSONObject().put("id",id).put("title","Synthetic item").put("type","video").put("durationSeconds",180)
    private fun like(library:LocalLibrary,id:String)=library.action("video",command("set-like").put("mediaId",id).put("liked",true).put("item",item(id)))
    private fun history(library:LocalLibrary)=library.bootstrap("video").getJSONObject("library").getJSONArray("history")
    private fun deliver(target:LocalLibrary,request:JSONObject,cursor:Long=1) {
        target.syncApply(JSONObject().put("version",1).put("group_id",group).put("epoch",epoch).put("cursor",cursor).put("more",false).put("ack",JSONArray()).put("changes",request.getJSONArray("changes")))
    }
    @Test fun populatedLibrariesMergeAndDuplicateDeliveryDoesNotEchoOrDoubleCount() {
        library().use { a -> library().use { b ->
            like(a,"abcdefghijk"); like(b,"lmnopqrstuv")
            a.action("video",command("playback-progress").put("mediaId","abcdefghijk").put("item",item()).put("playId","play-a").put("positionSeconds",40))
            val outgoing=a.syncRequest(true,true); val peer=b.syncRequest(true,true)
            deliver(b,outgoing); deliver(a,peer); deliver(b,outgoing)
            assertEquals(2,a.bootstrap("video").getJSONObject("library").getJSONArray("likes").length())
            assertEquals(2,b.bootstrap("video").getJSONObject("library").getJSONArray("likes").length())
            assertEquals(1L,history(b).getJSONObject(0).getLong("plays"))
            val localActor=b.syncDeviceId()
            val next=b.syncRequest(true,true).getJSONArray("changes")
            for(i in 0 until next.length()) assertEquals(localActor,next.getJSONObject(i).getString("actor"))
        } }
    }
    @Test fun checkpointsDoNotCountAsPlaysAndBackwardSeeksRewatchesAndResetsStayDistinct() {
        library().use { a ->
            for(position in listOf(70,75,30)) a.action("video",command("playback-progress").put("mediaId","abcdefghijk").put("item",item()).put("playId","first").put("positionSeconds",position))
            assertEquals(1L,history(a).getJSONObject(0).getLong("plays")); assertEquals(30.0,history(a).getJSONObject(0).getDouble("positionSeconds"),0.001)
            a.action("video",command("reset-progress").put("mediaId","abcdefghijk"))
            a.action("video",command("playback-progress").put("mediaId","abcdefghijk").put("playId","first").put("positionSeconds",80))
            assertEquals(0.0,history(a).getJSONObject(0).getDouble("positionSeconds"),0.001)
            a.action("video",command("playback-progress").put("mediaId","abcdefghijk").put("playId","second").put("positionSeconds",5))
            assertEquals(2L,history(a).getJSONObject(0).getLong("plays")); assertEquals(5.0,history(a).getJSONObject(0).getDouble("positionSeconds"),0.001)
            a.action("video",command("playback-progress").put("mediaId","abcdefghijk").put("playId","first").put("positionSeconds",100))
            assertEquals(2L,history(a).getJSONObject(0).getLong("plays")); assertEquals(5.0,history(a).getJSONObject(0).getDouble("positionSeconds"),0.001)
        }
    }
    @Test fun musicClearKeepsVideoAndRespectsBothSharingSwitches() {
        for (plays in listOf(true,false)) for (progress in listOf(true,false)) library().use { local ->
            local.syncRequest(plays,progress)
            for (surface in listOf("music","video")) {
                local.action(surface,command("playback-progress").put("mediaId","abcdefghijk")
                    .put("item",item()).put("playId","fixture-$surface").put("positionSeconds",40))
            }
            local.action("music",command("create-playlist").put("name","history"))
            local.action("music",command("clear-history"))
            val music = local.bootstrap("music").getJSONObject("library")
            assertEquals(0,music.getJSONArray("history").length())
            assertEquals(0,music.getJSONArray("positions").length())
            assertEquals("history",music.getJSONArray("playlists").getJSONObject(0).getString("name"))
            assertEquals(1,history(local).length())
            val sent = local.syncRequest(plays,progress).getJSONArray("changes")
            val entities = (0 until sent.length()).map { sent.getJSONObject(it).getString("entity") }
            assertEquals(plays,"history_clear" in entities)
            assertEquals(progress,"resume_reset" in entities)
        }
    }
    @Test fun clearHistoryPreventsAnOfflinePeerFromRestoringClearedActivity() {
        library().use { a -> library().use { b ->
            a.action("video",command("playback-progress").put("mediaId","abcdefghijk").put("item",item()).put("playId","old").put("positionSeconds",40))
            val stale=a.syncRequest(true,true); b.syncRequest(true,true); deliver(b,stale)
            b.action("video",command("clear-history")); deliver(a,b.syncRequest(true,true)); deliver(b,stale)
            assertEquals(0,history(a).length()); assertEquals(0,history(b).length())
            a.action("video",command("playback-progress").put("mediaId","abcdefghijk").put("playId","old").put("positionSeconds",50))
            assertEquals(0,history(a).length())
        } }
    }
    @Test fun playlistsKeepDuplicateOccurrencesAndDeletedEntriesDoNotResurrect() {
        library().use { a -> library().use { b ->
            val id=a.action("video",command("create-playlist").put("name","Fixture"))!!.getJSONObject("playlist").getString("id")
            repeat(2) { a.action("video",command("add-playlist-item").put("playlistId",id).put("item",item())) }
            val stale=a.syncRequest(true,true); b.syncRequest(true,true); deliver(b,stale)
            val entries=b.action("video",command("playlist-items").put("playlistId",id))!!.getJSONArray("items"); assertEquals(2,entries.length())
            val entry=entries.getJSONObject(0).getString("entryId")
            b.action("video",command("remove-playlist-item").put("playlistId",id).put("subjectId",entry)); deliver(a,b.syncRequest(true,true)); deliver(b,stale)
            assertEquals(1,b.action("video",command("playlist-items").put("playlistId",id))!!.getJSONArray("items").length())
        } }
    }
    @Test fun invalidIncomingBatchIsAtomicAndPortableQueueExcludesLocalSettings() {
        library().use { a -> library().use { b ->
            like(a,"abcdefghijk"); val request=a.syncRequest(true,true)
            val changes=request.getJSONArray("changes"); changes.put(JSONObject(changes.getJSONObject(0).toString()).put("id","invalid"))
            try { deliver(b,request); fail("Invalid operation accepted") } catch(_:IllegalArgumentException) { }
            assertEquals(0,b.bootstrap("video").getJSONObject("library").getJSONArray("likes").length())
            a.action("video",command("save-queue").put("queue",JSONObject().put("items",JSONArray().put(item())).put("position",5)))
            val safe=a.syncRequest(false,false).getJSONArray("changes")
            for(i in 0 until safe.length()) assertFalse(safe.getJSONObject(i).getString("entity") in setOf("settings","queue_entries","queue_state","plays","positions","sessions"))
        } }
    }
    @Test fun boundedBatchesDrainAWholePopulatedLibraryAndRestorationReplaysRetainedOrigins() {
        library().use { a -> library().use { b ->
            repeat(70) { like(a,"fixture-$it") }
            b.syncRequest(true,true)
            var cursor=0L; var exchanges=0
            val seen=mutableSetOf<String>()
            while(a.syncPending()>0) {
                val request=a.syncRequest(true,true); val changes=request.getJSONArray("changes")
                assertTrue(changes.length() in 1..128); exchanges++; cursor++
                val ack=JSONArray()
                for(i in 0 until changes.length()) { val op=changes.getJSONObject(i); assertTrue(seen.add(op.getString("id"))); ack.put(op.getString("id")) }
                deliver(b,request,cursor)
                a.syncApply(JSONObject().put("version",1).put("group_id",group).put("epoch",epoch).put("cursor",cursor).put("ack",ack).put("changes",JSONArray()))
            }
            assertTrue(exchanges>=2); assertEquals(70,b.bootstrap("video").getJSONObject("library").getJSONArray("likes").length())
            assertEquals(0,b.syncPending())
            val restoredEpoch="11111111111111111111111111111111"
            b.syncApply(JSONObject().put("version",1).put("group_id",group).put("epoch",restoredEpoch).put("reset",true).put("cursor",0).put("ack",JSONArray()).put("changes",JSONArray()))
            assertTrue(b.syncPending()>0)
            val replay=b.syncRequest(true,true).getJSONArray("changes")
            for(i in 0 until replay.length()) assertEquals(a.syncDeviceId(),replay.getJSONObject(i).getString("actor"))
        } }
    }
    @Test fun conflictingReplayRejectsTheEntireBatch() {
        library().use { a -> library().use { b ->
            like(a,"abcdefghijk"); val request=a.syncRequest(true,true); b.syncRequest(true,true); deliver(b,request)
            val duplicate=JSONObject(request.toString()); duplicate.getJSONArray("changes").getJSONObject(0).getJSONObject("data").put("title","Altered payload")
            try { deliver(b,duplicate); fail("Conflicting replay accepted") } catch(_:IllegalArgumentException) { }
            assertEquals("Synthetic item",b.bootstrap("video").getJSONObject("library").getJSONArray("likes").getJSONObject(0).getJSONObject("payload").getString("title"))
        } }
    }

    @Test fun catchupDoesNotExposeOldHistoryBeforeALaterClearAndSurvivesRestart() {
        library().use { source ->
            source.action("video",command("playback-progress").put("mediaId","abcdefghijk").put("item",item()).put("playId","before-clear").put("positionSeconds",90))
            repeat(70) { like(source,"fixture-$it") }
            source.action("video",command("clear-history"))
            val outgoing=source.syncRequest(true,true).getJSONArray("changes")
            assertTrue(outgoing.getJSONObject(0).getString("entity") in setOf("history_clear","resume_reset"))
            val ops=JSONArray()
            source.databaseForTests().rawQuery("SELECT id,actor,counter,clock,entity,record_key,deleted,data,context FROM sync_ops ORDER BY seq",emptyArray()).use { c -> while(c.moveToNext()) {
                ops.put(JSONObject().put("id",c.getString(0)).put("actor",c.getString(1)).put("counter",c.getLong(2)).put("clock",c.getLong(3)).put("entity",c.getString(4)).put("key",c.getString(5)).put("deleted",c.getInt(6)!=0).put("data",JSONObject(c.getString(7))).put("context",JSONObject(c.getString(8))))
            } }
            assertTrue(ops.length()>128)
            val name="catchup-fixture-${UUID.randomUUID()}.sqlite".also { names+=it }
            var target=LocalLibrary(context,name)
            try {
                target.syncAttach(group,epoch); like(target,"own-local-item"); target.syncRequest(true,true)
                val first=JSONArray(); for(i in 0 until 128) first.put(ops.getJSONObject(i))
                target.syncApply(JSONObject().put("version",1).put("group_id",group).put("epoch",epoch).put("cursor",128).put("more",true).put("ack",JSONArray()).put("changes",first))
                assertEquals(0,history(target).length()); assertEquals(1,target.bootstrap("video").getJSONObject("library").getJSONArray("likes").length())
                target.close(); target=LocalLibrary(context,name)
                assertEquals(128L,target.syncRequest(true,true).getLong("cursor")); assertEquals(0,history(target).length())
                val rest=JSONArray(); for(i in 128 until ops.length()) rest.put(ops.getJSONObject(i))
                target.syncApply(JSONObject().put("version",1).put("group_id",group).put("epoch",epoch).put("cursor",ops.length()).put("more",false).put("ack",JSONArray()).put("changes",rest))
                assertEquals(0,history(target).length()); assertEquals(71,target.bootstrap("video").getJSONObject("library").getJSONArray("likes").length())
            } finally { target.close() }
        }
    }

    @Test fun mismatchedMediaKeyCannotMoveExistingLikesOrHistoryToAnotherMedia() {
        library().use { target ->
            like(target,"abcdefghijk")
            target.action("video",command("playback-progress").put("mediaId","abcdefghijk").put("item",item()).put("playId","original").put("positionSeconds",25))
            val seed=target.syncRequest(true,true).getJSONArray("changes")
            val media=(0 until seed.length()).map { seed.getJSONObject(it) }.first { it.getString("entity")=="media" }
            fun attempt(change: JSONObject) {
                try { deliver(target,JSONObject().put("changes",JSONArray().put(change))); fail("Identity reassignment accepted") } catch(_:IllegalArgumentException) { }
                val value=target.bootstrap("video").getJSONObject("library")
                assertEquals("abcdefghijk",value.getJSONArray("likes").getJSONObject(0).getString("subjectId"))
                assertEquals("abcdefghijk",value.getJSONArray("history").getJSONObject(0).getString("mediaId"))
                assertEquals(1L,value.getJSONArray("history").getJSONObject(0).getLong("plays"))
                assertEquals(25.0,value.getJSONArray("history").getJSONObject(0).getDouble("positionSeconds"),0.001)
            }
            val mismatched=JSONObject(media.toString()).put("id","aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa").put("actor","ffffffffffffffffffffffffffffffff").put("counter",1).put("clock",1000)
            mismatched.getJSONObject("data").put("service_id","lmnopqrstuv")
            attempt(mismatched)
            val collision=JSONObject(mismatched.toString()).put("id","bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb").put("key","youtube:lmnopqrstuv")
            attempt(collision)
        }
    }
    @Test fun sameBatchRowIdCollisionIsRejectedBeforeProjectionButNaturalKeyAliasesMerge() {
        library().use { source -> library().use { target ->
            like(source,"abcdefghijk"); val initial=source.syncRequest(true,true)
            val media=(0 until initial.getJSONArray("changes").length()).map { initial.getJSONArray("changes").getJSONObject(it) }.first { it.getString("entity")=="media" }
            val collision=JSONObject(media.toString()).put("id","cccccccccccccccccccccccccccccccc").put("actor","eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee").put("counter",1).put("clock",1000).put("key","youtube:lmnopqrstuv")
            collision.getJSONObject("data").put("service_id","lmnopqrstuv")
            val batch=JSONObject(initial.toString()); batch.getJSONArray("changes").put(collision)
            try { deliver(target,batch); fail("Same-batch row collision accepted") } catch(_:IllegalArgumentException) { }
            assertEquals(0,target.bootstrap("video").getJSONObject("library").getJSONArray("likes").length())
            deliver(target,initial)
            val alias=JSONObject(media.toString()).put("id","dddddddddddddddddddddddddddddddd").put("actor","eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee").put("counter",2).put("clock",2000)
            alias.getJSONObject("data").put("id",UUID.randomUUID().toString()).put("title","Updated through natural-key alias")
            deliver(target,JSONObject().put("changes",JSONArray().put(alias)))
            val likes=target.bootstrap("video").getJSONObject("library").getJSONArray("likes")
            assertEquals(1,likes.length()); assertEquals("abcdefghijk",likes.getJSONObject(0).getString("subjectId"))
            assertEquals("Updated through natural-key alias",likes.getJSONObject(0).getJSONObject("payload").getString("title"))
        } }
    }
    @Test fun aPlaylistOccurrenceCannotBeReparentedWithAReusedRecordId() {
        library().use { source -> library().use { target ->
            val first=source.action("video",command("create-playlist").put("name","First"))!!.getJSONObject("playlist").getString("id")
            val second=source.action("video",command("create-playlist").put("name","Second"))!!.getJSONObject("playlist").getString("id")
            source.action("video",command("add-playlist-item").put("playlistId",first).put("item",item()))
            val request=source.syncRequest(true,true); deliver(target,request)
            val changes=request.getJSONArray("changes"); val entry=(0 until changes.length()).map { changes.getJSONObject(it) }.first { it.getString("entity")=="playlist_entries" }
            val moved=JSONObject(entry.toString()).put("id","ffffffffffffffffffffffffffffffff").put("actor","eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee").put("counter",1).put("clock",1000)
            moved.getJSONObject("data").put("playlist_id",second)
            try { deliver(target,JSONObject().put("changes",JSONArray().put(moved))); fail("Occurrence was reassigned to another parent") } catch(_:IllegalArgumentException) { }
            assertEquals(1,target.action("video",command("playlist-items").put("playlistId",first))!!.getJSONArray("items").length())
            assertEquals(0,target.action("video",command("playlist-items").put("playlistId",second))!!.getJSONArray("items").length())
        } }
    }

    @Test fun identicalMirrorRetryStillSucceedsAfterLaterProjectionChangesOccurrenceRanks() {
        library().use { source -> library().use { target ->
            source.replaceMirror("video","PL-fixture",JSONObject().put("complete",true).put("items",JSONArray().put(item()).put(item())))
            val initial=source.syncRequest(true,true); target.syncRequest(true,true); deliver(target,initial)
            val entries=target.mirror("video","PL-fixture")!!.getJSONArray("items")
            assertEquals(2,entries.length())
            // Model a later committed projection in which the earlier duplicate is gone.
            // Original immutable operations remain eligible for identical retry/relay.
            val db=target.databaseForTests()
            db.execSQL("UPDATE sync_meta SET importing=1 WHERE singleton=1")
            db.execSQL("DELETE FROM playlist_entries WHERE id=?",arrayOf(entries.getJSONObject(0).getString("entryId")))
            db.execSQL("UPDATE playlist_entries SET ordinal=0 WHERE id=?",arrayOf(entries.getJSONObject(1).getString("entryId")))
            db.execSQL("UPDATE sync_meta SET importing=0 WHERE singleton=1")
            deliver(target,initial)
            assertEquals(1,target.mirror("video","PL-fixture")!!.getJSONArray("items").length())
        } }
    }

    @Test fun anIncomingMusicAlbumUsesPortableMpreIdentityWithoutAndroidPresentationMetadata() {
        library().use { source -> library().use { target ->
            for((id,type) in listOf("MPRE-fixture" to "album","OLAK5uy_fixture" to "playlist")) source.action("music",command("signal").put("kind","like").put("subjectId",id)
                .put("item",JSONObject().put("id",id).put("type",type).put("title","Synthetic $type")))
            source.replaceMirror("music","MPRE-fixture",JSONObject().put("complete",true).put("items",JSONArray().put(item())))
            target.syncRequest(false,false); deliver(target,source.syncRequest(false,false))
            val cached=target.mirror("music","MPRE-fixture")!!
            assertTrue(cached.getBoolean("cached")); assertEquals("abcdefghijk",cached.getJSONArray("items").getJSONObject(0).getString("id"))
            val bootstrap=target.bootstrap("music"); val value=bootstrap.getJSONObject("library")
            assertEquals(1,value.getJSONArray("albums").length()); assertEquals(1,value.getJSONArray("savedPlaylists").length())
            val album=com.vysp3r.anthology.features.media.MediaDocuments.library(bootstrap,"albums").single()
            assertEquals("MPRE-fixture",album.id); assertEquals("album",album.type)
            assertEquals("OLAK5uy_fixture",value.getJSONArray("savedPlaylists").getJSONObject(0).getString("subjectId"))
        } }
    }


    @Test fun stagedDuplicateRemovalReconcilesPeerReorderAndRejectsDeletedParent() {
        library().use { a -> library().use { b ->
            val id = a.action("video",command("create-playlist").put("name","Undo"))!!.getJSONObject("playlist").getString("id")
            fun request(action: String) = command(action).put("playlistId",id)
            for (media in listOf("abcdefghijk","lmnopqrstuv","abcdefghijk","zzzzzzzzzzz"))
                a.action("video",request("add-playlist-item").put("item",item(media)))
            fun order(doc: JSONObject): List<String> {
                val rows = doc.getJSONArray("items")
                return (0 until rows.length()).map { rows.getJSONObject(it).getString("entryId") }
            }
            val before = order(a.action("video",request("playlist-items"))!!)
            fun staged(action: String) = request(action).put("entryId",before[2]).put("subjectId","abcdefghijk")
                .put("previous",before[1]).put("next",before[3])
            assertEquals(before,order(a.action("video",staged("undo-playlist-item"))!!))
            deliver(b,a.syncRequest(true,true))
            val moved = listOf(before[0],before[3],before[2],before[1])
            b.action("video",request("reorder-playlist").put("items",JSONArray(moved)))
            deliver(a,b.syncRequest(true,true))
            for (action in listOf("undo-playlist-item","remove-playlist-item")) {
                val response = a.action("video",staged(action))!!
                assertTrue(response.getBoolean("changed"))
                assertEquals(moved,order(response))
            }
            b.action("video",request("delete-playlist"))
            deliver(a,b.syncRequest(true,true),2)
            assertTrue(a.action("video",staged("undo-playlist-item"))!!.getBoolean("missing"))
            assertEquals(0,a.bootstrap("video").getJSONObject("library").getJSONArray("playlists").length())
        } }
    }
}
