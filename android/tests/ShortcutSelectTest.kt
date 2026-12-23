package com.vysp3r.anthology

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.view.KeyEvent
import android.webkit.WebView
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ShortcutSelectTest {
    @Test fun heldCenterAndEnterVariantsDispatchContextInsteadOfClick() {
        InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences("glasshaven-permissions", 0).edit().putBoolean("explained-v1", true).commit()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val loaded = CountDownLatch(1)
            lateinit var web: WebView
            scenario.onActivity { activity ->
                web = WebView(activity)
                web.settings.javaScriptEnabled = true
                activity.setContentView(web)
                MainActivity::class.java.getDeclaredField("glasshavenWebView").apply { isAccessible = true }.set(activity, web)
                web.webViewClient = object : android.webkit.WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) { loaded.countDown() }
                }
                web.loadDataWithBaseURL("https://home.vysp3r.com/", """
                    <a href="#opened" class="service-card" aria-haspopup="dialog">Service</a>
                    <script>window.contexts=0;window.clicks=0;
                    document.querySelector('a').addEventListener('contextmenu',e=>{e.preventDefault();contexts++});
                    document.querySelector('a').addEventListener('click',e=>{e.preventDefault();clicks++});</script>
                """.trimIndent(), "text/html", "UTF-8", null)
            }
            assertTrue(loaded.await(10, TimeUnit.SECONDS))
            for (code in listOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)) {
                val focused = CountDownLatch(1)
                scenario.onActivity { web.requestFocus(); web.evaluateJavascript("document.querySelector('a').focus()") { focused.countDown() } }
                assertTrue(focused.await(5, TimeUnit.SECONDS))
                val complete = CountDownLatch(1)
                var result = ""
                scenario.onActivity { activity ->
                    val down = android.os.SystemClock.uptimeMillis()
                    assertTrue(activity.dispatchKeyEvent(KeyEvent(down, down, KeyEvent.ACTION_DOWN, code, 0)))
                    assertTrue(activity.dispatchKeyEvent(KeyEvent(down, down + 800, KeyEvent.ACTION_UP, code, 0)))
                    web.evaluateJavascript("[contexts,clicks]") { result = it; complete.countDown() }
                }
                assertTrue(complete.await(5, TimeUnit.SECONDS))
                assertEquals(0, org.json.JSONArray(result).getInt(1))
            }
            val complete = CountDownLatch(1)
            var result = ""
            scenario.onActivity { web.evaluateJavascript("contexts") { result = it; complete.countDown() } }
            assertTrue(complete.await(5, TimeUnit.SECONDS))
            assertEquals("3", result)
            for ((index, code) in listOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER).withIndex()) {
                val clicked = CountDownLatch(1)
                scenario.onActivity { activity ->
                    val down = android.os.SystemClock.uptimeMillis()
                    activity.dispatchKeyEvent(KeyEvent(down, down, KeyEvent.ACTION_DOWN, code, 0))
                    activity.dispatchKeyEvent(KeyEvent(down, down + 100, KeyEvent.ACTION_UP, code, 0))
                    web.postDelayed({ web.evaluateJavascript("[contexts,clicks]") { result = it; clicked.countDown() } }, 250)
                }
                assertTrue(clicked.await(5, TimeUnit.SECONDS))
                assertEquals(3, org.json.JSONArray(result).getInt(0))
                assertEquals(index + 1, org.json.JSONArray(result).getInt(1))
            }
        }
    }
}
