package com.vysp3r.anthology

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.core.app.ActivityScenario
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class NativeBridgeTest {
    @Test fun homeMainFrameOnlyReceivesScopedDeviceContract() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val complete=CountDownLatch(1);var result="";var view:android.webkit.WebView?=null
            scenario.onActivity { activity ->
                val web=android.webkit.WebView(activity);view=web;web.settings.javaScriptEnabled=true
                DeviceBridge(activity,web).install()
                web.webViewClient=object:android.webkit.WebViewClient(){
                    override fun shouldInterceptRequest(v:android.webkit.WebView,r:android.webkit.WebResourceRequest)=android.webkit.WebResourceResponse("text/html","UTF-8",("<html><body>Scoped test</body></html>").byteInputStream())
                    override fun onPageFinished(v:android.webkit.WebView,url:String){
                        v.evaluateJavascript("typeof GlasshavenDevice",{ value -> result=value;complete.countDown() })
                    }
                }
                web.loadUrl("https://home.vysp3r.com/native-test")
            }
            assertTrue(complete.await(10,TimeUnit.SECONDS));assertEquals("\"object\"",result)
            val foreign=CountDownLatch(1)
            scenario.onActivity { _ ->
                view!!.webViewClient=object:android.webkit.WebViewClient(){
                    override fun shouldInterceptRequest(v:android.webkit.WebView,r:android.webkit.WebResourceRequest)=android.webkit.WebResourceResponse("text/html","UTF-8","<html>Other service</html>".byteInputStream())
                    override fun onPageFinished(v:android.webkit.WebView,url:String){v.evaluateJavascript("typeof GlasshavenDevice",{value->result=value;foreign.countDown()})}
                }
                view!!.loadUrl("https://redlib.vysp3r.com/")
            }
            assertTrue(foreign.await(10,TimeUnit.SECONDS));assertEquals("\"undefined\"",result)
            scenario.onActivity { _->view!!.destroy() }
        }
    }
}
