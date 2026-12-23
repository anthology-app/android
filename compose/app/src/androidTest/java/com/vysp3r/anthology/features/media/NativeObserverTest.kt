package com.vysp3r.anthology.features.media

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.MainActivity
import com.vysp3r.anthology.MusicPlaybackService
import org.junit.Assert.*
import org.junit.Test

class NativeObserverTest {
    @Test fun hiddenServiceNotifiesNativeCoordinatorWithoutWakingBrowserObserver() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        var browser = 0
        var native = 0
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            activity.onActivity { it.startService(Intent(it, MusicPlaybackService::class.java)) }
            repeat(40) { if (MusicPlaybackService.instance == null) Thread.sleep(50) }
            instrumentation.runOnMainSync {
                val service = requireNotNull(MusicPlaybackService.instance)
                try {
                    service.visibility(false)
                    MusicPlaybackService.observer = { browser++ }
                    MusicPlaybackService.nativeObserver = { native++ }
                    MusicPlaybackService::class.java.getDeclaredMethod("publish", Boolean::class.javaPrimitiveType)
                        .apply { isAccessible = true }.invoke(service, true)
                    assertEquals(0, browser)
                    assertEquals(1, native)
                } finally {
                    MusicPlaybackService.observer = null
                    MusicPlaybackService.nativeObserver = null
                    service.stopPlayback()
                }
            }
        }
    }
}
