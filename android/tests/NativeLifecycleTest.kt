package com.vysp3r.anthology

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class NativeLifecycleTest {
    private val instrumentation get()=InstrumentationRegistry.getInstrumentation()
    private val context get()=instrumentation.targetContext
    @Test fun updateComparisonRejectsEqualAndDowngrade() {
        assertFalse(ReleasePolicy.newer(2000,2000));assertFalse(ReleasePolicy.newer(2000,1000));assertFalse(ReleasePolicy.newer(2000,Long.MAX_VALUE));assertTrue(ReleasePolicy.newer(1000,2000))
    }
    @Test fun safRemovalReinsertionAndWriteFailuresRetainPartialState() {
        val owner="saf-"+java.util.UUID.randomUUID()
        NativeSecurity.saveGrant(context,JSONObject().put("profileId",owner).put("musicOwner",owner).put("videoOwner","other"))
        val uri=android.provider.DocumentsContract.buildTreeDocumentUri("net.glasshaven.tests.documents","root")
        val resolver=context.contentResolver
        fun mode(value:String){resolver.call(android.net.Uri.parse("content://net.glasshaven.tests.documents"),"mode",value,null)}
        mode("ready");NativeSecurity.prefs(context).edit().putString("media-tree",uri.toString()).commit()
        val args=JSONObject().put("profileId",owner).put("deviceId","test-device").put("key","$owner|test-device|ABCDEFGHIJK|140|saf")
            .put("manifest",JSONObject().put("mediaId","ABCDEFGHIJK").put("formatId","140").put("revision","saf").put("kind","audio").put("mimeType","audio/mp4").put("expectedBytes",8).put("chunkSize",4).put("metadata",JSONObject()).put("expectedSha256","").put("chunkHashes",org.json.JSONArray()))
        val store=ManagedMediaStore(context);store.operation("begin",args);store.putJobChunk(args,0,byteArrayOf(1,2,3,4))
        for(failure in listOf("removed","readonly","full","revoked")){
            mode(failure);try{store.putJobChunk(args,1,byteArrayOf(5,6,7,8));fail("$failure accepted write")}catch(_:Exception){}
            assertEquals("partial",(store.operation("get",args) as JSONObject).getString("state"))
        }
        mode("ready");assertEquals("[1]",store.operation("missingChunks",args).toString());store.putJobChunk(args,1,byteArrayOf(5,6,7,8));store.operation("complete",args)
        mode("removed");try{store.operation("verify",args);fail("Removed SD was readable")}catch(_:Exception){}
        mode("ready");assertEquals(true,ManagedMediaStore(context).operation("verify",args));store.operation("remove",args.put("confirmation","REMOVE DOWNLOAD"))
    }
    private fun focus(service:MusicPlaybackService,change:Int) {
        MusicPlaybackService::class.java.getDeclaredMethod("handleAudioFocus",Int::class.javaPrimitiveType).apply{isAccessible=true}.invoke(service,change)
    }
    @Test fun nativeDecoderSurvivesBackgroundAndMediaSessionControls() {
        val owner="play-"+java.util.UUID.randomUUID();val device="instrumentation-device"
        NativeSecurity.saveGrant(context,JSONObject().put("profileId",owner).put("musicOwner",owner).put("videoOwner","other").put("token","A".repeat(43)))
        NativeSecurity.prefs(context).edit().remove("media-tree").commit()
        val samples=8000*30;val data=java.nio.ByteBuffer.allocate(44+samples*2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        data.put("RIFF".toByteArray()).putInt(36+samples*2).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(8000).putInt(16000).putShort(2).putShort(16).put("data".toByteArray()).putInt(samples*2)
        for(i in 0 until samples)data.putShort((Math.sin(i*2*Math.PI*440/8000)*1000).toInt().toShort())
        val bytes=data.array();val key="$owner|$device|ABCDEFGHIJK|140|wave"
        val args=JSONObject().put("profileId",owner).put("deviceId",device).put("key",key).put("background",true)
            .put("manifest",JSONObject().put("mediaId","ABCDEFGHIJK").put("formatId","140").put("revision","wave").put("kind","audio").put("mimeType","audio/wav").put("expectedBytes",bytes.size).put("chunkSize",65536).put("metadata",JSONObject().put("title","Synthetic tone")).put("expectedSha256","").put("chunkHashes",org.json.JSONArray()))
        val store=ManagedMediaStore(context);store.operation("begin",args)
        for(index in 0 until (bytes.size+65535)/65536)store.putJobChunk(args,index,bytes.copyOfRange(index*65536,minOf(bytes.size,(index+1)*65536)))
        store.operation("complete",args)
        context.startActivity(android.content.Intent(context,MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        Thread.sleep(1500)
        instrumentation.runOnMainSync{context.startService(android.content.Intent(context,MusicPlaybackService::class.java))}
        Thread.sleep(500)
        instrumentation.runOnMainSync{MusicPlaybackService.observer=null;MusicPlaybackService.instance!!.loadOffline(args)}
        Thread.sleep(2500)
        var before=0.0;var hiddenUpdates=0
        instrumentation.runOnMainSync{assertEquals("playing",MusicPlaybackService.instance!!.snapshot().getString("state"));before=MusicPlaybackService.instance!!.snapshot().getDouble("position");MusicPlaybackService.instance!!.visibility(false);MusicPlaybackService.observer={hiddenUpdates++}}
        instrumentation.uiAutomation.executeShellCommand("input keyevent 223").close()
        Thread.sleep(2500)
        instrumentation.runOnMainSync{
            val service=MusicPlaybackService.instance!!;assertTrue(service.snapshot().getDouble("position")>before+1)
            assertEquals(0,hiddenUpdates)
            val lock=MusicPlaybackService::class.java.getDeclaredField("preparationLock").apply{isAccessible=true}.get(service) as android.os.PowerManager.WakeLock
            assertFalse(lock.isHeld)
            focus(service,android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
            val field=MusicPlaybackService::class.java.getDeclaredField("session").apply{isAccessible=true}
            assertNotNull((field.get(service) as android.media.session.MediaSession).controller)
        }
        Thread.sleep(500)
        instrumentation.runOnMainSync{
            val service=MusicPlaybackService.instance!!;assertEquals("playing",service.snapshot().getString("state"))
            focus(service,android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        }
        Thread.sleep(300)
        instrumentation.runOnMainSync{
            val service=MusicPlaybackService.instance!!;assertEquals("paused",service.snapshot().getString("state"))
            focus(service,android.media.AudioManager.AUDIOFOCUS_GAIN)
        }
        Thread.sleep(300)
        instrumentation.runOnMainSync{
            val service=MusicPlaybackService.instance!!;assertEquals("playing",service.snapshot().getString("state"))
            focus(service,android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        }
        Thread.sleep(300)
        instrumentation.runOnMainSync{
            val service=MusicPlaybackService.instance!!;assertEquals("paused",service.snapshot().getString("state"));service.pause()
            focus(service,android.media.AudioManager.AUDIOFOCUS_GAIN)
        }
        Thread.sleep(500)
        instrumentation.runOnMainSync{assertEquals("paused",MusicPlaybackService.instance!!.snapshot().getString("state"));MusicPlaybackService.instance!!.command(JSONObject().put("action","background").put("enabled",false));MusicPlaybackService.instance!!.play();assertEquals("paused",MusicPlaybackService.instance!!.snapshot().getString("state"))}
        instrumentation.uiAutomation.executeShellCommand("input keyevent 224").close()
        instrumentation.runOnMainSync { MusicPlaybackService.instance!!.visibility(true);MusicPlaybackService.instance!!.loadOffline(args);MusicPlaybackService.instance!!.pause() }
        Thread.sleep(1500)
        instrumentation.runOnMainSync {
            val service=MusicPlaybackService.instance!!;assertEquals("paused",service.snapshot().getString("state"));service.play();service.seek(5000)
        }
        Thread.sleep(500)
        instrumentation.runOnMainSync {
            val service=MusicPlaybackService.instance!!
            val position=service.snapshot().getDouble("position")
            MusicPlaybackService::class.java.getDeclaredField("offline").apply{isAccessible=true}.setBoolean(service,false)
            val failure=MusicPlaybackService::class.java.getDeclaredMethod("failure",Boolean::class.javaPrimitiveType).apply{isAccessible=true}
            failure.invoke(service,true)
            assertEquals("loading",service.snapshot().getString("state"));assertTrue(service.snapshot().getDouble("position")>=position)
            service.pause()
            assertNull(MusicPlaybackService::class.java.getDeclaredField("recoveryTask").apply{isAccessible=true}.get(service))
            assertEquals("paused",service.snapshot().getString("state"));service.stopPlayback()
        }
        store.operation("remove",args.put("confirmation","REMOVE DOWNLOAD"))
    }
}
