package com.vysp3r.anthology.security

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

object OfflineContent {
    fun connected(context: Context, wifiOnly: Boolean = false): Boolean {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            (!wifiOnly || caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
    }
}
