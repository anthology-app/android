package com.vysp3r.anthology

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.core.app.ActivityScenario
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class StartupAppearanceTest {
    @Test fun startupColorsArriveBeforePageScriptsOnlyOnOwnedOrigins() {
        org.junit.Assume.assumeTrue(androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            var view: android.webkit.WebView? = null
            var expected = ""
            for (origin in listOf("http://tauri.localhost", "https://home.vysp3r.com", "https://redlib.vysp3r.com")) {
                val complete = CountDownLatch(1)
                var result = ""
                scenario.onActivity { activity ->
                    val web = view ?: android.webkit.WebView(activity).also {
                        view = it
                        it.settings.javaScriptEnabled = true
                        MaterialAppearance.installStartup(activity, it)
                    }
                    expected = String.format(java.util.Locale.ROOT, "#%06x", activity.getColor(R.color.glasshaven_startup_background) and 0xffffff)
                    web.webViewClient = object : android.webkit.WebViewClient() {
                        override fun shouldInterceptRequest(v: android.webkit.WebView, r: android.webkit.WebResourceRequest) =
                            android.webkit.WebResourceResponse("text/html", "UTF-8", "<html><head><script>window.firstColor=document.documentElement.style.getPropertyValue('--native-startup-background');</script></head><body>Startup</body></html>".byteInputStream())
                        override fun onPageFinished(v: android.webkit.WebView, url: String) {
                            v.evaluateJavascript("window.firstColor") { result = it; complete.countDown() }
                        }
                    }
                    web.loadUrl("$origin/index.html")
                }
                assertTrue(complete.await(10, TimeUnit.SECONDS))
                assertEquals(org.json.JSONObject.quote(if (origin == "https://redlib.vysp3r.com") "" else expected), result)
            }
            scenario.onActivity { view?.destroy() }
        }
    }
}
