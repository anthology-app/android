package com.vysp3r.anthology

import android.content.Context
import android.net.ConnectivityManager
import android.os.PowerManager

/** Read system constraints only at preparation; never poll or replace live ranges. */
object NativeMusicQuality {
    fun choose(requested:String,metered:Boolean,dataSaver:Boolean,batterySaver:Boolean,recovering:Boolean):String =
        if(requested!="auto") requested else if(metered || dataSaver || batterySaver || recovering) "low" else "normal"

    fun resolve(context:Context,requested:String,recovering:Boolean):String {
        if(requested!="auto") return requested
        val network=context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val power=context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return choose(requested,network.isActiveNetworkMetered,
            network.restrictBackgroundStatus==ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED,
            power.isPowerSaveMode,recovering)
    }
}
