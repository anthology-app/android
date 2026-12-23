package com.vysp3r.anthology

import android.app.NotificationManager
import android.app.job.JobScheduler
import android.content.Context
import android.content.pm.ShortcutManager

internal object RetiredFeatures {
    fun disable(context: Context) {
        (context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler).apply {
            cancel(7311) // Retired server notifications.
        }
        val notifications = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notifications.cancel(7311)
        notifications.cancel(7316)
        notifications.activeNotifications.filter { it.tag?.startsWith("glasshaven:") == true }.forEach { notifications.cancel(it.tag, it.id) }
        NativeSecurity.prefs(context).edit().remove("notification-enabled").apply()
        if (android.os.Build.VERSION.SDK_INT >= 25) {
            val shortcuts = context.getSystemService(ShortcutManager::class.java)
            shortcuts.disableShortcuts(listOf("new-task", "passwords", "notifications"), "This feature has been removed")
            shortcuts.removeDynamicShortcuts(listOf("new-task", "passwords", "notifications"))
        }
    }
}
