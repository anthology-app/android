package com.vysp3r.anthology

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import android.content.Intent
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import org.json.JSONArray

@RunWith(AndroidJUnit4::class)
class NativeConnectionRecoveryTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private fun set(service:MusicPlaybackService,name:String,value:Any) {
        MusicPlaybackService::class.java.getDeclaredField(name).apply{isAccessible=true}.set(service,value)
    }
    private fun get(service:MusicPlaybackService,name:String)=MusicPlaybackService::class.java.getDeclaredField(name).apply{isAccessible=true}.get(service)
    private fun connection(service:MusicPlaybackService,ready:Boolean) {
        MusicPlaybackService::class.java.getDeclaredMethod("handleConnectionChange",Boolean::class.javaPrimitiveType).apply{isAccessible=true}.invoke(service,ready)
    }
    private fun fail(service:MusicPlaybackService,retryable:Boolean=true) {
        MusicPlaybackService::class.java.getDeclaredMethod("failure",Boolean::class.javaPrimitiveType,String::class.java)
            .apply{isAccessible=true}.invoke(service,retryable,null)
    }
    @Test fun connectionReturnResumesOnlyInterruptedPlaybackAndCoalescesCallbacks() {
        val context=compose.activity
        val owner="connection-test-${java.util.UUID.randomUUID()}"
        val previous = NativeSecurity.localOwner(context)
        NativeSecurity.saveGrant(context,JSONObject().put("profileId",owner).put("musicOwner",owner))
        compose.runOnIdle { context.startService(Intent(context, MusicPlaybackService::class.java)) }
        compose.waitUntil(10_000) { MusicPlaybackService.instance != null }
        compose.runOnIdle {
            val service=MusicPlaybackService.instance!!
            try {
                set(service,"profile",owner);set(service,"device","connection-test-device")
                set(service,"queue",JSONArray().put(JSONObject().put("id","ABCDEFGHIJK")))
                set(service,"resumePosition",47000L);set(service,"playWhenReady",true)
                connection(service,false);fail(service)
                assertEquals("waiting",service.snapshot().getString("state"))
                assertEquals(47.0,service.snapshot().getDouble("position"),0.0)
                assertNull(get(service,"recoveryTask"))
                assertFalse((get(service,"preparationLock") as? android.os.PowerManager.WakeLock)?.isHeld==true)
                connection(service,true)
                val task=get(service,"recoveryTask");assertNotNull(task)
                assertEquals("loading",service.snapshot().getString("state"))
                connection(service,true);assertSame(task,get(service,"recoveryTask"))
                service.pause();connection(service,true)
                assertNull(get(service,"recoveryTask"));assertEquals("paused",service.snapshot().getString("state"))

                // An available route with no playable stream exposes an immediate retry.
                set(service,"playWhenReady",true);set(service,"recoveryAttempts",3);fail(service)
                assertEquals("error",service.snapshot().getString("state"))
                assertTrue(service.snapshot().getBoolean("canRetry"))
                assertEquals(47.0,service.snapshot().getDouble("position"),0.0)
                assertNull(get(service,"recoveryTask"))
                assertFalse((get(service,"preparationLock") as? android.os.PowerManager.WakeLock)?.isHeld==true)
                connection(service,true)
                assertNull(get(service,"recoveryTask"));assertFalse(service.snapshot().getBoolean("playWhenReady"))

                // Opted-in screen-off playback can reconnect, without a second queue.
                set(service,"requestedBackground",true);service.visibility(false);set(service,"playWhenReady",true)
                connection(service,false);fail(service);connection(service,true)
                assertNotNull(get(service,"recoveryTask"));service.pause()
                set(service,"playWhenReady",true);fail(service,false);connection(service,true)
                assertEquals("error",service.snapshot().getString("state"));assertNull(get(service,"recoveryTask"))
            } finally {
                service.stopPlayback()
                if(previous != null) NativeSecurity.saveGrant(context, previous) else NativeSecurity.clear(context)
            }
        }
    }
}
