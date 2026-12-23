package com.vysp3r.anthology.features.media

import com.vysp3r.anthology.*
import com.vysp3r.anthology.features.media.VideoPlaylistDownloadsTest.Fixture
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class PlaylistContinuationTest {
    private fun media(index: Int) = index.toString().padStart(11,'0')
    private fun page(count: Int, unavailable: Int = 0): JSONObject {
        val ids = JSONArray((1..count).map(::media))
        return JSONObject().put("eligibleIds",ids).put("memberIds",ids).put("unavailable",unavailable)
            .put("membershipComplete",true).put("snapshotSafe",true).put("pageCursor","fixture:$count:0")
    }
    private fun Fixture.batch(sizes: Map<String,Int>, now: Long = 1000, available: () -> Boolean = { true },
        attempt: (String,Int) -> Unit) = ManagedMediaStore(context).use { store ->
        PlaylistBatch(context,store,available,{ _,body,_ -> page(sizes.getValue(body.getString("id"))) },
            { _,plan,id,_,_ -> attempt(plan.getString("id"),id.toInt()) },{ now }).run()
    }

    @Test fun roundRobinAcrossRestartSkipsReadyAndPausedPlans() {
        for ((a,b,mode) in listOf(Triple(20,1,"video"),Triple(25,25,"video"),Triple(25,25,"music"))) {
            Fixture().use { f ->
                f.op("enable",id="a"); f.op("enable",mode,"b")
                f.op("enable",id="c"); f.op("pause",id="c")
                val calls = mutableListOf<String>()
                val sizes = mapOf("a" to a,"b" to b)
                var more = true
                repeat(3) {
                    if (more) more = f.batch(sizes) { id,n -> calls.add("$id$n") }
                    if (it == 0) {
                        assertEquals(20,calls.size)
                        assertEquals(listOf("a1","b1"),calls.take(2))
                    }
                }
                assertFalse(more)
                assertEquals(a+b,calls.distinct().size)
                assertEquals(a+b,calls.size)
                assertFalse(f.batch(sizes) { _,_ -> fail("Repeated completed pass") })
                assertEquals("paused",f.selected("video","c").second.getString("status"))
                PlaylistDownloads.refresh(f.context,periodic = true)
                assertEquals("queued",f.selected("video","a").second.getString("status"))
                assertEquals("paused",f.selected("video","c").second.getString("status"))
            }
        }
    }

    @Test fun failuresAtPageAndBatchBoundariesSurviveEveryCheckpoint() {
        val failed = setOf(1,20,21,500)
        var item = JSONObject()
        PlaylistPass.reset(item)
        PlaylistPass.snapshot(item,page(501))
        for (i in 1..501) {
            assertEquals(media(i),PlaylistPass.member(item))
            PlaylistPass.record(item,i !in failed,1000)
            item = JSONObject(item.toString())
            assertNotEquals("ready",item.getString("status"))
        }
        val summary = PlaylistPass.counts(item,JSONObject())
        assertEquals(497,summary.getInt("verified"))
        assertEquals(4,summary.getInt("failed"))
        for (now in listOf(31_000L,91_000L)) {
            assertNull(PlaylistPass.next(listOf(item),now-1))
            assertSame(item,PlaylistPass.next(listOf(item),now))
            PlaylistPass.snapshot(item,page(501))
            for (index in failed) {
                assertEquals(media(index),PlaylistPass.member(item))
                PlaylistPass.record(item,false,now)
            }
        }
        assertEquals("partial",item.getString("status"))
        assertNull(PlaylistPass.next(listOf(item),Long.MAX_VALUE))
        PlaylistPass.resume(item,true)
        PlaylistPass.snapshot(item,page(501))
        for (index in failed) {
            assertEquals(media(index),PlaylistPass.member(item))
            PlaylistPass.record(item,true,100_000)
        }
        assertEquals("ready",item.getString("status"))
        assertEquals(501,PlaylistPass.counts(item,JSONObject()).getInt("verified"))
    }

    @Test fun listFailuresAndUnavailableMediaNeverReportReady() {
        val item = JSONObject()
        PlaylistPass.reset(item)
        repeat(3) { PlaylistPass.listFailure(item,IOException(),1000) }
        assertFalse(PlaylistPass.pending(item))
        assertEquals("partial",item.getString("status"))
        PlaylistPass.reset(item)
        PlaylistPass.snapshot(item,page(0,2))
        assertEquals("partial",item.getString("status"))
        assertTrue(playlistProgress(PlaylistPass.counts(item,item)).contains("2 unavailable"))
        PlaylistPass.listFailure(item,PlaylistLimitException(),0)
        assertEquals("limit-reached",item.getString("status"))
    }

    @Test fun disconnectAndConcurrentPauseCannotAdvanceOrReviveStaleWriter() = Fixture().use { f ->
        f.op("enable",id="a")
        var connected = true
        val sizes = mapOf("a" to 2)
        assertTrue(f.batch(sizes,available={connected}) { _,_ -> connected=false; throw IOException() })
        val (state,old) = f.selected("video","a")
        assertEquals("00",old.getString("outcomes"))
        assertFalse(f.batch(sizes) { _,n ->
            assertEquals(1,n)
            val thread = Thread { f.op("pause",id="a") }
            thread.start(); thread.join()
        })
        f.op("resume",id="a")
        assertFalse(PlaylistDownloads.checkpoint(f.context,state,old) { fail("Stale writer") })
        assertTrue(f.batch(sizes) { _,n -> if (n==1) throw SecurityException("Storage revoked") })
        assertEquals("1+",f.selected("video","a").second.getString("outcomes"))
        assertTrue(f.batch(sizes,30_999) { _,_ -> fail("Early retry") })
        assertFalse(f.batch(sizes,31_000) { _,n -> assertEquals(1,n) })
        assertEquals("ready",f.selected("video","a").second.getString("status"))
    }

    // Run twice with the same unique fixture_id in separate instrumentation
    // processes. The default standalone invocation also checks close/reopen.
    @Test fun restartAtTwentyKeepsFailureAndFinishesTail() {
        val options = androidx.test.platform.app.InstrumentationRegistry.getArguments()
        val stage = options.getString("fixture_stage")
        val name = "restart-" + (options.getString("fixture_id") ?: java.util.UUID.randomUUID())
        val sizes = mapOf("a" to 21)
        if (stage != "read") {
            val f = Fixture(name)
            f.op("enable",id="a")
            assertTrue(f.batch(sizes) { _,n -> if (n == 1) throw IOException("Storage full") })
            assertEquals("1"+"+".repeat(19)+"0",f.selected("video","a").second.getString("outcomes"))
            if (stage == "write") return
        }
        Fixture(name).use { f ->
            assertTrue(f.batch(sizes) { _,n -> assertEquals(21,n) })
            assertEquals("retrying",f.selected("video","a").second.getString("status"))
            assertFalse(f.batch(sizes,31_000) { _,n -> assertEquals(1,n) })
            assertEquals("ready",f.selected("video","a").second.getString("status"))
        }
    }

    @Test fun interruptedChunkMoveRetainsReadableSourceAndResumes() = Fixture().use { f ->
        f.op("enable")
        val (state,item) = f.selected("video")
        val prefs = NativeSecurity.prefs(f.context)
        val root = requireNotNull(f.context.getExternalFilesDir(null))
        prefs.edit().putString(LegacyMediaKeys.VIDEOS_DEVICE_ID,f.device).commit()
        val args = ManagedMediaStore(f.context).use { store ->
            val request = PlaylistDownloads.claim(f.context,state,item,JSONObject().put("mediaId",media(1))
                .put("formatId","18").put("revision","fixture").put("kind","video").put("mimeType","video/mp4")
                .put("chunkSize",4).put("expectedBytes",8),store)
            repeat(2) { store.putJobChunk(request,it,byteArrayOf(1,2,3,4)) }
            store.operation("complete",request)
            prefs.edit().putString("media-external",root.absolutePath).commit()
            var checks = 0
            assertEquals("Move cancelled",runCatching {
                store.moveDownloads(f.id,{ ++checks < 5 },"video") {}
            }.exceptionOrNull()?.message)
            request
        }
        ManagedMediaStore(f.context).use { store ->
            assertEquals(true,store.operation("verify",args))
            assertEquals(1,store.moveDownloads(f.id,{ true },"video") {})
            assertEquals(true,store.operation("verify",args))
            prefs.edit().putString("media-external","missing-volume").commit()
            assertTrue(runCatching { store.moveDownloads(f.id,{true},"video") {} }.isFailure)
            assertEquals(true,store.operation("verify",args))
        }
        f.op("remove")
        Unit
    }

    @Test fun deletingACopyInvalidatesOnlyItsOwnersAndRetrySkipsTheOtherSuccess() = Fixture().use { f ->
        f.op("enable",id="a")
        val (state,plan) = f.selected("video","a")
        val request = ManagedMediaStore(f.context).use { store ->
            val args = PlaylistDownloads.claim(f.context,state,plan,JSONObject().put("mediaId",media(1))
                .put("formatId","18").put("revision","fixture").put("kind","video").put("mimeType","video/mp4")
                .put("chunkSize",4).put("expectedBytes",4),store)
            store.putJobChunk(args,0,byteArrayOf(1,2,3,4))
            store.operation("complete",args)
            args
        }
        val sizes = mapOf("a" to 2)
        assertFalse(f.batch(sizes) { _,_ -> })
        val downloads = MediaDownloads(f.context,f.id,f.device,"video")
        kotlinx.coroutines.runBlocking {
            val entry = downloads.list().single()
            assertEquals(request.getString("key"),entry.source.getString("manifestKey"))
            downloads.remove(entry)
        }
        assertEquals("partial",f.selected("video","a").second.getString("status"))
        f.op("retry",id="a")
        assertFalse(f.batch(sizes) { _,n -> assertEquals(1,n) })
        assertEquals("ready",f.selected("video","a").second.getString("status"))
    }

    @Test fun changedMembershipInvalidatesTheGenerationBeforeAnyOldTailIsClaimed() = Fixture().use { f ->
        f.op("enable",id="a")
        assertTrue(f.batch(mapOf("a" to 21)) { _,_ -> })
        val (state,old) = f.selected("video","a")
        assertTrue(f.batch(mapOf("a" to 1)) { _,_ -> fail("Changed snapshot was used without restart") })
        assertFalse(PlaylistDownloads.active(f.context,state,old))
        assertFalse(f.batch(mapOf("a" to 1),31_000) { _,n -> assertEquals(1,n) })
        assertEquals("+",f.selected("video","a").second.getString("outcomes"))
    }

    @Test fun automaticMusicPolicyCountsUnavailableAndCapsOnlyDownloads() = Fixture().use { f ->
        com.vysp3r.anthology.local.LocalLibrary(f.context).use { library ->
            val song = JSONObject().put("type","song").put("id",media(1)).put("title","Synthetic")
            library.action("music",JSONObject().put("action","set-like").put("mediaId",media(1)).put("liked",true).put("item",song))
            val body = JSONObject().put("membersOnly",true).put("action","list").put("kind","liked").put("id","liked")
            fun snapshot() = NativeMusicApi.action(f.context,f.id,body,"playlist-downloads")
            assertEquals(media(1),snapshot().getJSONArray("eligibleIds").getString(0))
            val id = library.action("music",JSONObject().put("action","create-playlist").put("name","Limits"))!!.getJSONObject("playlist").getString("id")
            body.put("kind","local").put("id",id)
            library.databaseForTests().execSQL("""
                WITH RECURSIVE n(i) AS (VALUES(0) UNION ALL SELECT i+1 FROM n WHERE i<5000)
                INSERT INTO playlist_entries(id,playlist_id,media_id,title,unavailable,ordinal,created_at,modified_at)
                SELECT 'row-'||i,?,(SELECT id FROM media LIMIT 1),'Synthetic',i=500,i,1,1 FROM n
            """.trimIndent(),arrayOf<Any?>(id))
            assertEquals(1,snapshot().getInt("unavailable"))
            library.action("music",JSONObject().put("action","add-playlist-item").put("playlistId",id).put("item",song))
            assertTrue(runCatching { snapshot() }.exceptionOrNull() is PlaylistLimitException)
            assertEquals(5002,library.downloadMembers("music","local",id)!!.length())
        }
    }
}
