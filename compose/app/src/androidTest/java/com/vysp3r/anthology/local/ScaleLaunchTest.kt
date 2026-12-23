package com.vysp3r.anthology.local

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.MainActivity
import com.vysp3r.anthology.NativeSecurity
import org.junit.Rule
import org.junit.Test

/** Opt in only on a freshly installed disposable guest. Keep the fixture for process starts. */
class ScaleLaunchTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun populatedFlipLauncher() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("scaleLaunch") == "true")
        val context = ApplicationProvider.getApplicationContext<Context>()
        check(NativeSecurity.localOwner(context) == null)
        NativeSecurity.ensureLocal(context)
        LocalLibrary(context).use { library -> seedScaleLibrary(library.databaseForTests()) }
        val start = SystemClock.elapsedRealtime()
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            fun first() {
                compose.waitUntil(30000) { compose.onAllNodesWithText("Song 5000").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Song 5000").assertIsDisplayed().assertIsFocused()
                compose.onNodeWithContentDescription("More").assertIsDisplayed()
            }
            first()
            Log.i("ScaleProbe", "activityToFocusMs=" + (SystemClock.elapsedRealtime() - start))
            val warm = SystemClock.elapsedRealtime()
            activity.recreate()
            first()
            Log.i("ScaleProbe", "recreateToFocusMs=" + (SystemClock.elapsedRealtime() - warm))
        }
    }
}
