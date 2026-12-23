package com.vysp3r.anthology.features.media

import android.app.Notification
import android.content.Intent
import android.media.session.MediaSession
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.MainActivity
import com.vysp3r.anthology.MusicPlaybackService
import org.junit.Assert.*
import org.junit.Test

class MusicNotificationEntryTest {
    @Test fun notificationAndSystemMediaReturnToExistingMusicTaskWithoutRestartingPlayback() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
            lateinit var original: MainActivity
            scenario.onActivity { original = it; it.startService(Intent(it, MusicPlaybackService::class.java)) }
            val deadline = android.os.SystemClock.elapsedRealtime() + 10_000
            var serviceReady = false
            while (!serviceReady && android.os.SystemClock.elapsedRealtime() < deadline) {
                instrumentation.runOnMainSync { serviceReady = MusicPlaybackService.instance != null }
                if (!serviceReady) Thread.sleep(25)
            }
            assertTrue("Playback service should finish starting", serviceReady)
            lateinit var service: MusicPlaybackService
            lateinit var notification: Notification
            lateinit var mediaSession: MediaSession
            instrumentation.runOnMainSync {
                service = requireNotNull(MusicPlaybackService.instance)
                notification = MusicPlaybackService::class.java.getDeclaredMethod("notification")
                    .apply { isAccessible = true }.invoke(service) as Notification
                mediaSession = MusicPlaybackService::class.java.getDeclaredField("session")
                    .apply { isAccessible = true }.get(service) as MediaSession
            }
            val launch = requireNotNull(notification.contentIntent)
            assertTrue(launch.isActivity)
            assertEquals(launch, mediaSession.controller.sessionActivity)
            // A notification tap is sent by System UI, which may launch from the background.
            instrumentation.uiAutomation.adoptShellPermissionIdentity("android.permission.START_ACTIVITIES_FROM_BACKGROUND")
            try {
                for (entry in listOf(launch, requireNotNull(mediaSession.controller.sessionActivity))) {
                    scenario.onActivity { activity ->
                        MainActivity::class.java.getDeclaredMethod("setPendingShortcut", String::class.java)
                            .apply { isAccessible = true }.invoke(activity, null)
                    }
                    scenario.moveToState(Lifecycle.State.CREATED)
                    val options = android.app.ActivityOptions.makeBasic().apply {
                        if (android.os.Build.VERSION.SDK_INT >= 34)
                            setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                    }
                    entry.send(context, 0, null, null, null, null, options.toBundle())
                    val deliveredBy = android.os.SystemClock.elapsedRealtime() + 10_000
                    var delivered = false
                    while (!delivered && android.os.SystemClock.elapsedRealtime() < deliveredBy) {
                        instrumentation.runOnMainSync {
                            delivered = MainActivity::class.java.getDeclaredMethod("getPendingShortcut")
                                .apply { isAccessible = true }.invoke(original) == "music"
                        }
                        if (!delivered) Thread.sleep(25)
                    }
                    assertTrue("The media entry must deliver the Music destination", delivered)
                    scenario.onActivity { resumed ->
                        assertSame("Media taps must reuse the existing activity", original, resumed)
                        // Signed-out fixture: destination waits for authorization instead of bypassing it.
                        val destination = MainActivity::class.java.getDeclaredMethod("getPendingShortcut")
                            .apply { isAccessible = true }.invoke(resumed)
                        assertEquals("music", destination)
                        assertSame("Navigation must not replace the playback service", service, MusicPlaybackService.instance)
                    }
                }
            } finally {
                instrumentation.uiAutomation.dropShellPermissionIdentity()
                instrumentation.runOnMainSync { service.stopPlayback() }
            }
        }
    }
}
