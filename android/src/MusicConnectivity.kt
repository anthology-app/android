package com.vysp3r.anthology

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper

/** Observe the app's default route (including VPN), without polling or requesting a network. */
class MusicConnectivity(context:Context, private val changed:(Boolean)->Unit) {
    private val manager=context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val main=Handler(Looper.getMainLooper())
    private var closed=false
    private var current:Network?=null
    private var validated=false
    private val callback=object:ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network:Network) { main.post {
            if(!closed) { current=network; validated=false; changed(true) }
        } }
        override fun onLost(network:Network) { main.post {
            if(!closed && current==network) { current=null; validated=false; changed(false) }
        } }
        override fun onCapabilitiesChanged(network:Network, capabilities:NetworkCapabilities) {
            val ready=capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            main.post {
                if(!closed && current==network) {
                    if(ready && !validated) changed(true)
                    validated=ready
                }
            }
        }
    }
    init { manager.registerDefaultNetworkCallback(callback) }
    fun close(){ closed=true; manager.unregisterNetworkCallback(callback); main.removeCallbacksAndMessages(null) }
}
