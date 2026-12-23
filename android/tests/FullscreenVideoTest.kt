package com.vysp3r.anthology

import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FullscreenVideoTest {
    @Test fun customViewRestoresInlinePlayerAndDelegatesCallbacks() {
        // Closing Tauri's last activity terminates its process, including the
        // instrumentation runner. Leave teardown to the isolated emulator.
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        run {
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity { activity ->
                fun findWeb(view: View): WebView? {
                    if (view is WebView) return view
                    if (view is android.view.ViewGroup) for (index in 0 until view.childCount) {
                        findWeb(view.getChildAt(index))?.let { return it }
                    }
                    return null
                }
                val actual = findWeb(activity.window.decorView)
                assertNotNull(actual)
                assertTrue("Wry fullscreen wrapper must be installed", actual!!.webChromeClient is FullscreenChromeClient)
                val web = WebView(activity)
                var title = ""
                val client = FullscreenChromeClient(activity, web, object : WebChromeClient() {
                    override fun onReceivedTitle(view: WebView, value: String) { title = value }
                })
                var exits = 0
                val fullscreen = View(activity)
                client.onShowCustomView(fullscreen) { exits++ }
                assertNotNull(fullscreen.parent)
                assertTrue(fullscreen.isHardwareAccelerated)
                assertEquals(View.INVISIBLE, web.visibility)
                assertEquals(0, exits)
                var duplicateExits = 0
                client.onShowCustomView(View(activity)) { duplicateExits++ }
                assertEquals(1, duplicateExits)
                client.onReceivedTitle(web, "delegated")
                assertEquals("delegated", title)
                assertTrue(client.exit())
                assertEquals(1, exits)
                assertNull(fullscreen.parent)
                assertEquals(View.VISIBLE, web.visibility)
                assertFalse(client.exit())
                client.onHideCustomView()
                assertEquals(1, exits)
                web.destroy()
            }
        }
    }
}
