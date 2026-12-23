package com.vysp3r.anthology.security

import android.content.Context
import android.content.ContextWrapper
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import java.io.File
import java.util.UUID
import kotlin.coroutines.resume

/** Opt-in exact-home TLS fixture only. The runner installs a disposable CA and fixed CONNECT proxy. */
object LegacyServiceWorkerFixture {
    suspend fun exercise() {
        val base=ApplicationProvider.getApplicationContext<Context>()
        val key="glasshaven-service-worker-upgrade-fixture-"+UUID.randomUUID()
        val directory=File(base.cacheDir,key).apply{mkdirs()}
        val context=object:ContextWrapper(base){
            override fun getFilesDir()=directory
            override fun getSharedPreferences(ignored:String,mode:Int)=base.getSharedPreferences(key,mode)
        }
        suspend fun evaluate(view:WebView,script:String):String=withTimeout(5000){
            suspendCancellableCoroutine { continuation -> view.evaluateJavascript(script){if(continuation.isActive)continuation.resume(it)} }
        }
        try {
            withContext(Dispatchers.Main) {
                val seed=WebView(base)
                try {
                    seed.settings.javaScriptEnabled=true
                    seed.settings.domStorageEnabled=true
                    seed.settings.allowFileAccess=false
                    seed.settings.allowContentAccess=false
                    val loaded=CompletableDeferred<Unit>()
                    seed.webViewClient=object:WebViewClient(){
                        override fun onPageFinished(view:WebView,url:String){if(url=="https://home.vysp3r.com/api/native-test/worker-seed")loaded.complete(Unit)}
                    }
                    seed.loadUrl("https://home.vysp3r.com/api/native-test/worker-seed")
                    withTimeout(20000){loaded.await()}
                    withTimeout(30000){
                        while(evaluate(seed,"window.workerReady===true && !!navigator.serviceWorker.controller")!="true") {
                            assertEquals("\"\"",evaluate(seed,"window.workerError||''"));delay(50)
                        }
                    }
                    assertEquals("\"https://home.vysp3r.com/service-worker.js\"",evaluate(seed,"navigator.serviceWorker.controller.scriptURL"))
                    assertEquals("true",evaluate(seed,"localStorage.setItem(${JSONObject.quote(key)},'retained-worker-original');localStorage.getItem('fixture-untrusted-dashboard-executed')===null"))
                }finally{seed.destroy()}
                val reader=WebView(base)
                try {
                    loadLocalMigrationDocument(reader)
                    assertTrue(reader.settings.blockNetworkLoads)
                    assertTrue(reader.title.orEmpty().startsWith("local-migration-"))
                    assertNotEquals(reader.url!!.substringAfterLast('/'),reader.title)
                    assertEquals("true",evaluate(reader,"!!navigator.serviceWorker.controller && navigator.serviceWorker.controller.scriptURL==='https://home.vysp3r.com/service-worker.js'"))
                    assertEquals("\"retained-worker-original\"",evaluate(reader,"localStorage.getItem(${JSONObject.quote(key)})"))
                    assertEquals("null",evaluate(reader,"localStorage.getItem('fixture-untrusted-dashboard-executed')"))
                }finally{reader.destroy()}
            }
            LegacyStorageMigration(context).use { storage ->
                storage.importExisting()
                assertEquals("retained-worker-original",storage.read("preferences",key)!!.getString("value"))
            }
            withContext(Dispatchers.Main) {
                val reader=WebView(base)
                try {
                    loadLocalMigrationDocument(reader)
                    assertEquals("true",evaluate(reader,"!!navigator.serviceWorker.controller"))
                    assertEquals("\"retained-worker-original\"",evaluate(reader,"localStorage.getItem(${JSONObject.quote(key)})"))
                    assertEquals("null",evaluate(reader,"localStorage.getItem('fixture-untrusted-dashboard-executed')"))
                }finally{reader.destroy()}
            }
            withContext(Dispatchers.Main) {
                val seed=WebView(base)
                try {
                    seed.settings.javaScriptEnabled=true;seed.settings.domStorageEnabled=true
                    val loaded=CompletableDeferred<Unit>()
                    seed.webViewClient=object:WebViewClient(){
                        override fun onPageFinished(view:WebView,url:String){if(url=="https://home.vysp3r.com/api/native-test/worker-seed")loaded.complete(Unit)}
                    }
                    seed.loadUrl("https://home.vysp3r.com/api/native-test/worker-seed")
                    withTimeout(20000){loaded.await()}
                    evaluate(seed,"navigator.serviceWorker.register('/adversarial-worker.js',{scope:'/'});true")
                    withTimeout(30000){
                        while(evaluate(seed,"!!navigator.serviceWorker.controller && navigator.serviceWorker.controller.scriptURL==='https://home.vysp3r.com/adversarial-worker.js'")!="true")delay(50)
                    }
                    val attacked=WebView(base)
                    try {
                        try {
                            loadLocalMigrationDocument(attacked)
                            // Some providers run native interception before the worker. That
                            // is secure only when the independent private document proof wins.
                            assertNotEquals(attacked.url!!.substringAfterLast('/'),attacked.title)
                            assertEquals("true",evaluate(attacked,"!!navigator.serviceWorker.controller && navigator.serviceWorker.controller.scriptURL==='https://home.vysp3r.com/adversarial-worker.js'"))
                        } catch(failure:IllegalStateException) {
                            assertTrue(failure.message.orEmpty().contains("marker mismatch"))
                            assertFalse("Untrusted worker document gained JavaScript",attacked.settings.javaScriptEnabled)
                            assertEquals(attacked.url!!.substringAfterLast('/'),attacked.title)
                        }
                        assertEquals("null",evaluate(seed,"localStorage.getItem('fixture-untrusted-dashboard-executed')"))
                    }finally{attacked.destroy()}
                }finally{seed.destroy()}
            }
        }finally{
            context.getSharedPreferences(key,0).edit().clear().commit()
            directory.deleteRecursively()
            // The original WebView data, cache and worker registration deliberately remain.
            // The disposable emulator is the isolation boundary, not an app-state wipe.
        }
    }
}
