package com.vysp3r.anthology
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
@RunWith(AndroidJUnit4::class)
class PlaylistDownloadsTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val device="playlist-test-device"
    private fun setup():String {
        val profile="playlist-${java.util.UUID.randomUUID()}"
        NativeSecurity.saveGrant(context,JSONObject().put("profileId",profile).put("musicOwner",profile).put("videoOwner","v-$profile").put("token","A".repeat(43)))
        NativeSecurity.prefs(context).edit().putBoolean("media-enabled",true).remove("media-tree").remove("media-external").commit()
        return profile
    }
    private fun op(action:String,id:String="a")=PlaylistDownloads.operation(context,JSONObject().put("action",action).put("deviceId",device).put("descriptor",JSONObject().put("kind","local").put("id",id).put("title",id)))
    private fun selection(id:String):Pair<JSONObject,JSONObject> {
        val state=PlaylistDownloads.states(context).single()
        val list=state.getJSONArray("selections")
        return state to (0 until list.length()).map { list.getJSONObject(it) }.first { it.getString("id")==id }
    }
    private fun manifest()=JSONObject().put("mediaId","ABCDEFGHIJK").put("formatId","140").put("revision","test-revision")
        .put("kind","audio").put("mimeType","audio/mp4").put("expectedBytes",4).put("chunkSize",4)
    @Test fun persistedSharedClaimsAndManualPromotionProtectMedia() {
        setup();val store=ManagedMediaStore(context)
        try {
            op("enable","a");op("enable","b");PlaylistDownloads.cancel(context)
            val a=selection("a");val args=PlaylistDownloads.claim(context,a.first,a.second,manifest(),store)
            val b=selection("b");PlaylistDownloads.claim(context,b.first,b.second,manifest(),store)
            assertTrue((store.operation("get",args) as JSONObject).getBoolean("playlistSyncOwned"))
            op("remove","a");assertTrue(store.operation("get",args) is JSONObject)
            store.operation("begin",JSONObject(args.toString()).put("manifest",manifest()))
            op("remove","b");assertTrue(store.operation("get",args) is JSONObject)
            assertFalse((store.operation("get",args) as JSONObject).optBoolean("playlistSyncOwned"))
            store.operation("remove",args.put("confirmation","REMOVE DOWNLOAD"))
        } finally { PlaylistDownloads.cancel(context);NativeSecurity.clear(context) }
    }
    @Test fun removedGenerationCannotClaimAndProfilesCannotSeeOtherSelections() {
        setup();val store=ManagedMediaStore(context)
        try {
            op("enable");PlaylistDownloads.cancel(context);val a=selection("a")
            op("remove");op("enable");PlaylistDownloads.cancel(context)
            assertFalse(PlaylistDownloads.active(context,a.first,a.second))
            try { PlaylistDownloads.claim(context,a.first,a.second,manifest(),store);fail("Removed generation claimed a file") } catch(_:java.io.InterruptedIOException) {}
            setup();assertEquals(0,op("list").getJSONArray("selections").length())
        } finally { PlaylistDownloads.cancel(context);NativeSecurity.clear(context) }
    }
}
