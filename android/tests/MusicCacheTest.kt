package com.vysp3r.anthology

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import org.json.JSONArray

@RunWith(AndroidJUnit4::class)
class MusicCacheTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private fun owner():JSONObject {
        val profile="cache-test-${java.util.UUID.randomUUID()}"
        NativeSecurity.saveGrant(context,JSONObject().put("profileId",profile).put("musicOwner",profile).put("videoOwner","video-$profile").put("token","A".repeat(43)))
        NativeSecurity.prefs(context).edit().remove("media-tree").remove("media-external").commit()
        return JSONObject().put("profileId",profile).put("deviceId","cache-test-device")
    }
    private fun selected(bytes:Long=8)=JSONObject().put("itag",140).put("contentRevision","revision").put("contentLength",bytes).put("mimeType","audio/mp4")
    private fun open(store:ManagedMediaStore,args:JSONObject,media:String="ABCDEFGHIJK",bytes:Long=8)=store.musicCache(args.getString("profileId"),args.getString("deviceId"),media,selected(bytes),JSONObject().put("title","Synthetic song"))
    private fun records(store:ManagedMediaStore,args:JSONObject)=store.operation("list",args) as JSONArray
    @Test fun artworkSurvivesReopenCountsAgainstBudgetAndCannotResurrectRemovedSongs() {
        val args=owner(); val profile=args.getString("profileId"); val device=args.getString("deviceId")
        val store=ManagedMediaStore(context)
        store.operation("musicCache",JSONObject(args.toString()).put("limitMB",10))
        val cache=open(store,args)!!
        cache.write(0,byteArrayOf(1,2,3,4,5,6,7,8));cache.close()
        val targets=store.musicArtworkTargets(profile,device,"ABCDEFGHIJK")
        val bitmap=android.graphics.Bitmap.createBitmap(1024,512,android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.RED)
        try {
            assertTrue(store.saveMusicArtwork(profile,device,targets,bitmap))
            val reopened=ManagedMediaStore(context)
            val bytes=reopened.musicArtwork(profile,device,"ABCDEFGHIJK")!!
            val image=MusicArtwork.decode(bytes)!!
            assertEquals(192,image.width);assertEquals(96,image.height);image.recycle()
            val manifest=records(reopened,args).getJSONObject(0)
            assertFalse("List projections must not carry embedded images",manifest.has("artworkData"))
            assertEquals(8L+manifest.getLong("artworkBytes"),(reopened.operation("musicCache",args) as JSONObject).getLong("storedBytes"))
            assertFalse(reopened.saveMusicArtwork(profile,device,targets,bitmap) { false })
            reopened.operation("musicCache",JSONObject(args.toString()).put("clear",true).put("confirmation","CLEAR SONG CACHE"))
            assertFalse(reopened.saveMusicArtwork(profile,device,targets,bitmap))
            assertNull(reopened.musicArtwork(profile,device,"ABCDEFGHIJK"))
            assertEquals(0,records(reopened,args).length())
            owner()
            try { reopened.musicArtwork(profile,device,"ABCDEFGHIJK");fail("Another profile read artwork") } catch(_:IllegalStateException) { }
        } finally { bitmap.recycle() }
    }
    @Test fun largerLimitsPersistWithoutOverflowAndRejectAboveMaximum() {
        val args=owner();val store=ManagedMediaStore(context)
        for(limit in listOf(2048L,5120L,10240L)) {
            store.operation("musicCache",JSONObject(args.toString()).put("limitMB",limit))
            val saved=ManagedMediaStore(context).operation("musicCache",args) as JSONObject
            assertEquals(limit,saved.getLong("limitMB"))
        }
        try {
            store.operation("musicCache",JSONObject(args.toString()).put("limitMB",20480L))
            fail("Limits above 10 GB must be rejected")
        } catch(_:IllegalArgumentException) { }
        assertEquals(10240L,(store.operation("musicCache",args) as JSONObject).getLong("limitMB"))
        val cache=open(store,args)!!
        cache.write(0,byteArrayOf(1,2,3,4,5,6,7,8)); cache.close()
        store.operation("musicCache",JSONObject(args.toString()).put("limitMB",10))
        assertEquals(8L,(store.operation("musicCache",args) as JSONObject).getLong("storedBytes"))
        store.operation("musicCache",JSONObject(args.toString()).put("limitMB",0))
    }
    @Test fun optInCompleteOfflineAndKeepSurviveTurningCacheOff() {
        val args=owner();val store=ManagedMediaStore(context)
        assertNull(open(store,args))
        store.operation("musicCache",JSONObject(args.toString()).put("limitMB",10))
        val cache=open(store,args)!!; val bytes=byteArrayOf(1,2,3,4,5,6,7,8)
        assertEquals("partial",records(store,args).getJSONObject(0).getString("state"))
        cache.write(0,bytes)
        assertArrayEquals(bytes,cache.read(0))
        val manifest=records(store,args).getJSONObject(0)
        assertEquals("complete",manifest.getString("state"))
        val keyArgs=JSONObject(args.toString()).put("key",manifest.getString("key"))
        val offline=store.offline(keyArgs).second
        val out=ByteArray(8);assertEquals(8,offline.readAt(0,out,0,8));assertArrayEquals(bytes,out);offline.close()
        store.operation("keepCached",keyArgs);cache.close()
        val explicit=JSONObject(keyArgs.toString()).put("manifest",JSONObject().put("mediaId","ABCDEFGHIJK").put("formatId","140").put("revision","revision")
            .put("kind","audio").put("mimeType","audio/mp4").put("expectedBytes",8).put("chunkSize",1048576))
        assertEquals(262144L,(store.operation("begin",explicit) as JSONObject).getLong("chunkSize"))
        assertEquals(262144L,(store.operation("begin",explicit) as JSONObject).getLong("chunkSize"))
        store.operation("musicCache",JSONObject(args.toString()).put("limitMB",0))
        assertEquals(1,records(store,args).length());assertFalse(records(store,args).getJSONObject(0).optBoolean("automaticCache"))
        store.operation("cleanup",JSONObject(args.toString()).put("confirmation","REMOVE ALL DEVICE MEDIA"))
    }
    @Test fun quotaReservesPartialSongsAndNeverEvictsActiveOrManualMedia() {
        val args=owner();val store=ManagedMediaStore(context)
        store.operation("musicCache",JSONObject(args.toString()).put("limitMB",10))
        val first=open(store,args,bytes=6*1024*1024)!!
        assertNull(open(store,args,"LMNOPQRSTUV",6*1024*1024))
        assertEquals(1,records(store,args).length())
        first.close()
        val second=open(store,args,"LMNOPQRSTUV",6*1024*1024)!!
        assertEquals("LMNOPQRSTUV",records(store,args).getJSONObject(0).getString("mediaId"))
        store.operation("musicCache",JSONObject(args.toString()).put("limitMB",0))
        assertEquals(1,records(store,args).length())
        second.close();assertEquals(0,records(store,args).length())
    }
    @Test fun cacheCannotCrossProfilesOrPublishShortChunks() {
        val args=owner();val store=ManagedMediaStore(context)
        store.operation("musicCache",JSONObject(args.toString()).put("limitMB",10))
        val cache=open(store,args)!!
        try { cache.write(0,byteArrayOf(1));fail("Short chunk accepted") } catch(_:IllegalArgumentException){}
        assertEquals(0L,records(store,args).getJSONObject(0).getLong("storedBytes"))
        val grant=NativeSecurity.grant(context)!!
        owner()
        try { cache.read(0);fail("Cross-profile read") } catch(_:Exception){}
        try { cache.write(0,ByteArray(8));fail("Cross-profile write") } catch(_:Exception){}
        NativeSecurity.saveGrant(context,grant);cache.close()
        store.operation("cleanup",JSONObject(args.toString()).put("confirmation","REMOVE ALL DEVICE MEDIA"))
    }
    @Test fun selectiveClearPreservesActiveSongsDownloadsLimitAndOtherOwners() {
        val args=owner(); val store=ManagedMediaStore(context)
        store.operation("musicCache",JSONObject(args.toString()).put("limitMB",10))
        val active=open(store,args)!!; active.write(0,ByteArray(8))
        val unused=open(store,args,"LMNOPQRSTUV")!!; unused.write(0,ByteArray(8)); unused.close()
        val kept=open(store,args,"WXYZabcdefg")!!; kept.write(0,ByteArray(8)); kept.close()
        val keptManifest=(0 until records(store,args).length()).map { records(store,args).getJSONObject(it) }.first { it.getString("mediaId")=="WXYZabcdefg" }
        store.operation("keepCached",JSONObject(args.toString()).put("key",keptManifest.getString("key")))
        assertEquals(8L,(store.operation("musicCache",args) as JSONObject).getLong("clearableBytes"))
        try { store.operation("musicCache",JSONObject(args.toString()).put("clear",true)); fail("Missing confirmation accepted") } catch(_:Exception) {}
        val cleared=store.operation("musicCache",JSONObject(args.toString()).put("clear",true).put("confirmation","CLEAR SONG CACHE")) as JSONObject
        assertEquals(10L,cleared.getLong("limitMB")); assertEquals(8L,cleared.getLong("storedBytes"))
        assertEquals(2,records(store,args).length())
        val grant=NativeSecurity.grant(context)!!
        owner()
        try { store.operation("musicCache",JSONObject(args.toString()).put("clear",true).put("confirmation","CLEAR SONG CACHE")); fail("Cross-profile cleanup") } catch(_:IllegalArgumentException) {}
        NativeSecurity.saveGrant(context,grant)
        active.close()
        store.operation("musicCache",JSONObject(args.toString()).put("clear",true).put("confirmation","CLEAR SONG CACHE"))
        assertEquals(1,records(store,args).length())
        assertFalse(records(store,args).getJSONObject(0).optBoolean("automaticCache"))
        store.operation("cleanup",JSONObject(args.toString()).put("confirmation","REMOVE ALL DEVICE MEDIA"))
    }

}
