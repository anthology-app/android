package com.vysp3r.anthology

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

/** Audio outputs only: no scanning, device addresses, pairing or Bluetooth permissions. */
class BluetoothMusicResume(context: Context, private val connected: () -> Unit) {
    private val manager=context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val known=BluetoothMusicConnections()
    private val callback=object:AudioDeviceCallback() {
        override fun onAudioDevicesAdded(devices:Array<out AudioDeviceInfo>) {
            if(known.add(devices.filter(::musicOutput).map { it.id })) connected()
        }
        override fun onAudioDevicesRemoved(devices:Array<out AudioDeviceInfo>) { known.remove(devices.map { it.id }) }
    }
    init {
        known.seed(manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter(::musicOutput).map { it.id })
        manager.registerAudioDeviceCallback(callback,Handler(Looper.getMainLooper()))
    }
    fun hasOutput()=manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any(::musicOutput)
    fun close()=manager.unregisterAudioDeviceCallback(callback)
    companion object {
        // BLE speaker/headset values were added at API 31. Numeric values keep API 24 safe.
        private fun musicOutput(device:AudioDeviceInfo)=device.isSink && device.type in listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,26,27)
        fun enabled(context:Context,profile:String)=CarMusicResume.enabled(context,profile)
    }
}

/** Registration's initial device list is a baseline, never a connection event. */
internal class BluetoothMusicConnections {
    private val ids=mutableSetOf<Int>()
    fun seed(values:List<Int>) { ids.addAll(values) }
    fun add(values:List<Int>):Boolean { var changed=false; values.forEach { if(ids.add(it)) changed=true }; return changed }
    fun remove(values:List<Int>) { ids.removeAll(values.toSet()) }
}
