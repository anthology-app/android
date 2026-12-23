package com.vysp3r.anthology

import android.app.*
import android.bluetooth.*
import android.content.*
import android.content.pm.PackageManager
import android.os.Build
import android.util.Base64
import com.vysp3r.anthology.local.LocalLibrary
import org.json.JSONObject

/** Idle work is a system Bluetooth broadcast, not a resident service or scan. */
object CarMusicResume {
    private const val SNAPSHOT="music-car-queue"
    fun enabled(context:Context,profile:String)=profile.isNotEmpty() && NativeSecurity.prefs(context).let {
        it.getBoolean("music-auto-resume-$profile",
            it.getBoolean("music-bluetooth-$profile",false) ||
                it.getBoolean("music-background-resume-$profile", it.contains("music-car-$profile")))
    }
    fun setEnabled(context:Context,profile:String,enabled:Boolean) {
        val edit=NativeSecurity.prefs(context).edit()
            .putBoolean("music-auto-resume-$profile",enabled)
            .putBoolean("music-bluetooth-$profile",enabled)
            .putBoolean("music-background-resume-$profile",enabled)
        if(!enabled) edit.remove(SNAPSHOT).remove("music-car-event")
        edit.commit()
    }
    // Legacy encrypted selection is retained for rollback; current resume never reads it.
    fun address(context:Context,profile:String):String? = try {
        NativeSecurity.prefs(context).getString("music-car-$profile",null)?.let { String(NativeSecurity.decrypt(Base64.decode(it,Base64.NO_WRAP),"car-$profile")) }
    } catch(_:Exception){null}
    fun configure(context:Context,profile:String,address:String?) {
        val prefs=NativeSecurity.prefs(context).edit().remove("music-auto-resume-$profile").remove("music-background-resume-$profile").remove("music-bluetooth-$profile")
        if(address==null) prefs.remove("music-car-$profile").remove(SNAPSHOT)
        else prefs.putString("music-car-$profile",Base64.encodeToString(NativeSecurity.encrypt(address.toByteArray(),"car-$profile"),Base64.NO_WRAP))
        prefs.commit()
    }
    fun save(context:Context,args:JSONObject) {
        val profile=args.optString("profileId")
        if(!enabled(context,profile) || NativeSecurity.localOwner(context)?.optString("profileId")!=profile) return
        if (LocalLibrary.playbackHistoryPaused(context, profile)) {
            LocalLibrary.retainQueuePosition(args.getJSONObject("args"), restore(context)?.optJSONObject("args"))
        }
        val bytes=args.toString().toByteArray(); if(bytes.size>262144) return
        NativeSecurity.prefs(context).edit().putString(SNAPSHOT,Base64.encodeToString(NativeSecurity.encrypt(bytes,SNAPSHOT),Base64.NO_WRAP)).apply()
    }
    fun clearQueue(context:Context){ NativeSecurity.prefs(context).edit().remove(SNAPSHOT).apply() }
    fun restore(context:Context):JSONObject? = try {
        val profile=NativeSecurity.localOwner(context)?.optString("profileId") ?: ""
        if(!enabled(context,profile)) null else NativeSecurity.prefs(context).getString(SNAPSHOT,null)?.let {
            JSONObject(String(NativeSecurity.decrypt(Base64.decode(it,Base64.NO_WRAP),SNAPSHOT))).takeIf { value -> value.optString("profileId")==profile }
        }
    } catch(_:Exception){null}
    fun permitted(context:Context)=Build.VERSION.SDK_INT<31 || context.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT)==PackageManager.PERMISSION_GRANTED
}

class CarMusicReceiver:BroadcastReceiver() {
    override fun onReceive(context:Context,intent:Intent) {
        val audioEvent=intent.action==BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED ||
            (Build.VERSION.SDK_INT>=31 && intent.action==BluetoothLeAudio.ACTION_LE_AUDIO_CONNECTION_STATE_CHANGED)
        if(!audioEvent || !CarMusicResume.permitted(context)) return
        val profile=NativeSecurity.localOwner(context)?.optString("profileId") ?: return
        if(!CarMusicResume.enabled(context,profile)) return
        val state=intent.getIntExtra(BluetoothProfile.EXTRA_STATE,-1)
        if(state==BluetoothProfile.STATE_DISCONNECTED) {
            // Stop pending preparation only when no Bluetooth audio output remains.
            MusicPlaybackService.instance?.bluetoothDisconnected()
            NativeSecurity.prefs(context).edit().remove("music-car-event").apply()
        } else if(state==BluetoothProfile.STATE_CONNECTED && CarMusicResume.restore(context)!=null) {
            val prefs=NativeSecurity.prefs(context); val now=System.currentTimeMillis()
            if(now-prefs.getLong("music-car-event",0) in 0..10000) return
            prefs.edit().putLong("music-car-event",now).apply()
            val service=Intent(context,MusicPlaybackService::class.java).setAction("car-resume")
            try { if(Build.VERSION.SDK_INT>=26) context.startForegroundService(service) else context.startService(service) }
            catch(_:RuntimeException) { /* Android may restrict background starts; never retry in a loop. */ }
        }
    }
}

/** Enabling background restoration asks only for the required Android permission. */
class CarResumeSetup(private val activity:Activity) {
    private var pending:((JSONObject?,String?)->Unit)?=null
    private var owner=""
    fun show(done:(JSONObject?,String?)->Unit) {
        if(pending!=null){done(null,"Permission request is already open.");return}
        owner=NativeSecurity.localOwner(activity)?.optString("profileId") ?: run {done(null,"Open your local library to enable auto-resume.");return}
        pending=done
        if(!CarMusicResume.permitted(activity)) {
            activity.requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_CONNECT),7315)
        } else finish(true)
    }
    fun permissionResult(request:Int) {
        if(request==7315) finish(CarMusicResume.permitted(activity))
    }
    private fun finish(enable:Boolean) {
        val reply=pending ?: return;pending=null
        if(NativeSecurity.localOwner(activity)?.optString("profileId")!=owner){reply(null,"Profile changed. Enable auto-resume again.");return}
        if(enable) {CarMusicResume.setEnabled(activity,owner,true);MusicPlaybackService.instance?.saveCarQueue()}
        reply(JSONObject().put("enabled",CarMusicResume.enabled(activity,owner)),
            if(enable) null else "Allow Nearby devices in Android app permissions to resume when the app is closed.")
    }
    fun close(){pending=null}
}
