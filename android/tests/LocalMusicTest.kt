package com.vysp3r.anthology

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class LocalMusicTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val device="local-music-device"
    private val media="ABCDEFGHIJK"
    private fun setup():String {
        val owner="local-${java.util.UUID.randomUUID()}"
        NativeSecurity.saveGrant(context,JSONObject().put("profileId",owner).put("musicOwner",owner).put("videoOwner","video-$owner").put("token","A".repeat(43)))
        NativeSecurity.prefs(context).edit().remove("media-tree").remove("media-external").commit()
        return owner
    }
    private fun manifest(revision:String,format:String="140")=JSONObject().put("mediaId",media).put("formatId",format).put("revision",revision)
        .put("kind","audio").put("mimeType","audio/mp4").put("expectedBytes",4).put("chunkSize",4).put("metadata",JSONObject().put("title","Local song"))
    private fun add(store:ManagedMediaStore,owner:String,revision:String,complete:Boolean=true):JSONObject {
        val args=JSONObject().put("profileId",owner).put("deviceId",device).put("key","$owner|$device|$media|140|$revision").put("manifest",manifest(revision))
        store.operation("begin",args)
        if(complete) { store.putJobChunk(args,0,byteArrayOf(1,2,3,4));store.operation("complete",args) }
        return args
    }
    @Test fun exactOwnerDeviceAndMediaAreRequiredAndPartialsCannotWin() {
        val owner=setup();val store=ManagedMediaStore(context);val partial=add(store,owner,"partial",false);val complete=add(store,owner,"saved")
        try {
            val local=store.completedMusic(owner,device,media)!!
            assertEquals("saved",local.first.getString("revision"))
            val bytes=ByteArray(4);assertEquals(4,local.second.readAt(0,bytes,0,4));assertArrayEquals(byteArrayOf(1,2,3,4),bytes);local.second.close()
            assertNull(store.completedMusic(owner,"another-device-id",media))
            assertNull(store.completedMusic(owner,device,"ZYXWVUTSRQP"))
            assertNull(store.completedMusic(owner,device,media,setOf(complete.getString("key"))))
            val other=setup()
            try { store.completedMusic(owner,device,media);fail("Cross-profile local read accepted") } catch(_:IllegalArgumentException) {}
        } finally {
            // Restore the fixture owner for scoped cleanup only.
            NativeSecurity.saveGrant(context,JSONObject().put("profileId",owner).put("musicOwner",owner).put("videoOwner","video-$owner").put("token","A".repeat(43)))
            for(args in listOf(partial,complete)) store.operation("remove",args.put("confirmation","REMOVE DOWNLOAD"))
            NativeSecurity.clear(context)
        }
    }
    @Test fun completedAutomaticCacheIsPlayableAndManualDownloadTakesPriority() {
        val owner=setup();val store=ManagedMediaStore(context);val args=JSONObject().put("profileId",owner).put("deviceId",device)
        val manual=add(store,owner,"manual")
        store.operation("musicCache",JSONObject(args.toString()).put("limitMB",10))
        val cache=store.musicCache(owner,device,media,JSONObject().put("itag",141).put("contentRevision","automatic").put("contentLength",4).put("mimeType","audio/mp4"),JSONObject().put("title","Cached song"))!!
        try {
            cache.write(0,byteArrayOf(5,6,7,8))
            val first=store.completedMusic(owner,device,media)!!;assertEquals("manual",first.first.getString("revision"));first.second.close()
            val automatic=store.completedMusic(owner,device,media,setOf(manual.getString("key")))!!
            assertTrue(automatic.first.getBoolean("automaticCache"));val bytes=ByteArray(4);assertEquals(4,automatic.second.readAt(0,bytes,0,4));assertArrayEquals(byteArrayOf(5,6,7,8),bytes);automatic.second.close()
            store.operation("remove",JSONObject(args.toString()).put("key","$owner|$device|$media|141|automatic").put("confirmation","REMOVE DOWNLOAD"))
        } finally { cache.close();store.operation("remove",manual.put("confirmation","REMOVE DOWNLOAD"));NativeSecurity.clear(context) }
    }
    @Test fun corruptCompletedCopyIsRejectedBeforeAnotherValidCopy() {
        val owner=setup();val store=ManagedMediaStore(context)
        val valid=add(store,owner,"valid")
        val directory=java.io.File(context.filesDir,"managed-chunks")
        val before=directory.listFiles()?.map { it.name }?.toSet() ?: emptySet()
        Thread.sleep(2)
        val broken=add(store,owner,"broken")
        try {
            val file=directory.listFiles()!!.single { it.name !in before && it.name.endsWith(".ghm") };file.writeBytes(byteArrayOf(0,1,2))
            val rejected=mutableSetOf<String>()
            val local=store.completedMusic(owner,device,media,emptySet()) { rejected.add(it) }!!
            assertEquals("valid",local.first.getString("revision"));local.second.close()
            assertTrue(broken.getString("key") in rejected)
            assertNull(store.completedMusic(owner,device,media,setOf(valid.getString("key"))))
        } finally { for(args in listOf(valid,broken)) store.operation("remove",args.put("confirmation","REMOVE DOWNLOAD"));NativeSecurity.clear(context) }
    }
}
