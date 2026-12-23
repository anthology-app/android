package com.vysp3r.anthology

import android.app.Activity
import android.content.Intent
import java.lang.ref.WeakReference

/** Reuse live destinations without singleTask's destructive stack clearing. */
internal object AppTaskNavigation {
    private val live = mutableMapOf<Class<*>, WeakReference<Activity>>()

    // External browser links, shares and launcher shortcuts may omit REORDER_TO_FRONT.
    // Redirect their temporary instance before initializing UI or profile state.
    fun redirectOrRegister(activity: Activity): Boolean {
        val existing = live[activity.javaClass]?.get()
        if (existing != null && existing !== activity && !existing.isFinishing && !existing.isDestroyed) {
            val incoming = Intent(activity.intent).setClass(activity, activity.javaClass)
            incoming.flags = (incoming.flags and (Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT or
                Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP).inv()) or
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP
            existing.startActivity(incoming)
            activity.finish()
            return true
        }
        live[activity.javaClass] = WeakReference(activity)
        return false
    }
}
