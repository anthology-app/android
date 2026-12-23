package com.vysp3r.anthology.security

import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebResourceError
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import com.vysp3r.anthology.NativeSecurity
import org.json.JSONObject
import org.json.JSONTokener
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Exact same-origin bundled reader. No remote bytes, native bridge, or dashboard document. */
@android.annotation.SuppressLint("SetJavaScriptEnabled")
internal suspend fun loadLocalMigrationDocument(view: WebView) = withTimeout(15_000) {
    val marker="local-migration-"+java.util.UUID.randomUUID().toString()
    // A controlling same-origin worker sees the navigation URL. It must not learn
    // the separate document proof needed before any JavaScript is enabled.
    val address=NativeSecurity.ORIGIN+"/api/dashboard-profiles/local-migration-"+java.util.UUID.randomUUID().toString()
    val html="<!doctype html><meta http-equiv='Content-Security-Policy' content=\"default-src 'none'; connect-src 'none'\"><title>$marker</title>"
    view.settings.apply {
        javaScriptEnabled=false;domStorageEnabled=true;allowFileAccess=false;allowContentAccess=false;blockNetworkLoads=true
    }
    suspendCancellableCoroutine<Unit> { continuation ->
        view.webViewClient=object:WebViewClient() {
            override fun shouldInterceptRequest(v:WebView,r:WebResourceRequest):WebResourceResponse =
                if(r.isForMainFrame && r.method=="GET" && r.url.toString()==address)
                    WebResourceResponse("text/html","UTF-8",200,"OK",mapOf("Cache-Control" to "no-store"),html.byteInputStream())
                else WebResourceResponse("text/plain","UTF-8",403,"Forbidden",emptyMap(),ByteArray(0).inputStream())
            override fun shouldOverrideUrlLoading(v:WebView,r:WebResourceRequest)=r.url.toString()!=address
            override fun onReceivedError(v:WebView,r:WebResourceRequest,error:WebResourceError) {
                if(r.isForMainFrame && continuation.isActive)continuation.resumeWithException(IllegalStateException("Local migration document failed (${error.errorCode})"))
            }
            override fun onPageFinished(v:WebView,url:String) {
                if(url!=address || !continuation.isActive)return
                if(v.title!=marker) {
                    continuation.resumeWithException(IllegalStateException("Local migration document marker mismatch"));return
                }
                v.settings.javaScriptEnabled=true
                v.evaluateJavascript("JSON.stringify({origin:location.origin,url:location.href,ready:document.readyState})") { raw ->
                    if(!continuation.isActive)return@evaluateJavascript
                    val state=runCatching {JSONObject(JSONTokener(raw).nextValue().toString())}.getOrNull()
                    if(state?.optString("origin")==NativeSecurity.ORIGIN && state.optString("url")==address && state.optString("ready")=="complete")continuation.resume(Unit)
                    else continuation.resumeWithException(IllegalStateException("Local migration origin was not ready"))
                }
            }
        }
        view.loadUrl(address)
    }
}
