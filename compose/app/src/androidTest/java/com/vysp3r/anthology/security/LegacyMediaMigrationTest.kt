package com.vysp3r.anthology.security

import android.content.Context
import android.content.ContextWrapper
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.*
import com.vysp3r.anthology.ManagedMediaStore
import com.vysp3r.anthology.NativeSecurity
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import kotlin.coroutines.resume

@RunWith(AndroidJUnit4::class)
class LegacyMediaMigrationTest {
    @Test fun genuineIndexedDbCopyPreservesOriginalAndRejectsWrongOwner() = runBlocking<Unit> {
        val base=ApplicationProvider.getApplicationContext<Context>()
        val fixture="fixture-${UUID.randomUUID()}"
        val directory=File(base.cacheDir,fixture).apply {mkdirs()}
        val context=object:ContextWrapper(base) {
            override fun getFilesDir()=directory
            override fun getSharedPreferences(name:String,mode:Int)=base.getSharedPreferences(fixture,mode)
        }
        val owner="$fixture|device"
        val key="$owner|video|140|revision"
        val partialKey="$owner|video|141|revision"
        val bytes=byteArrayOf(1,2,3,4)
        val hash=java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
        val integrity=java.security.MessageDigest.getInstance("SHA-256").digest("4:0:4:$hash".toByteArray()).joinToString(""){"%02x".format(it)}
        val manifest=JSONObject().put("key",key).put("ownerKey",owner).put("state","complete").put("mediaId","video")
            .put("formatId","140").put("revision","revision").put("kind","audio").put("mimeType","audio/mp4")
            .put("codecs","mp4a.40.2").put("expectedBytes",4).put("storedBytes",4).put("chunkSize",4).put("chunkCount",1)
            .put("contentIntegrity",integrity).put("expectedSha256",hash).put("chunkHashes",JSONArray().put(hash))
        val partial=JSONObject(manifest.toString()).put("key",partialKey).put("formatId","141").put("state","partial")
            .put("expectedBytes",8).put("storedBytes",4).put("chunkCount",2).put("contentIntegrity","").put("expectedSha256","")
            .put("chunkHashes",JSONArray().put(hash).put(""))
        suspend fun localScript(label:String,script:String):String=withContext(Dispatchers.Main) {
            val view=WebView(base)
            try {
                loadLocalMigrationDocument(view)
                suspend fun evaluate(value:String)=suspendCancellableCoroutine<String>{continuation->view.evaluateJavascript(value){if(continuation.isActive)continuation.resume(it)}}
                evaluate("window.testResult=null;window.onerror=(message)=>{window.testResult=String(message)};try{$script}catch(error){window.testResult=String(error)}")
                withTimeout(15_000){var result:String;do{delay(20);result=evaluate("window.testResult")}while(result=="null");result}
            } catch (failure: TimeoutCancellationException) {
                throw IllegalStateException("Legacy IndexedDB fixture timed out during $label", failure)
            } finally { view.destroy() }
        }
        var primaryFailure: Throwable? = null
        try {
            val seed=localScript("seed", """
                const r=indexedDB.open('youtube-music-phase3-device-media',3);r.onupgradeneeded=()=>{const d=r.result;for(const [name,key] of [['manifests','key'],['chunks','id'],['groups','key']]){const store=d.objectStoreNames.contains(name)?r.transaction.objectStore(name):d.createObjectStore(name,{keyPath:key});if(!store.indexNames.contains('owner'))store.createIndex('owner','ownerKey');if(name==='chunks'&&!store.indexNames.contains('manifest'))store.createIndex('manifest','manifestKey')}};
                r.onblocked=()=>window.testResult='blocked';r.onerror=()=>window.testResult='error';r.onsuccess=()=>{const d=r.result;const t=d.transaction(['manifests','chunks'],'readwrite');
                t.objectStore('manifests').put($manifest);t.objectStore('manifests').put($partial);
                t.objectStore('chunks').put({id:${JSONObject.quote("$partialKey|0")},manifestKey:${JSONObject.quote(partialKey)},ownerKey:${JSONObject.quote(owner)},index:0,digest:'$hash',byteLength:4,data:new Uint8Array([1,2,3,4])});t.objectStore('chunks').put({id:${JSONObject.quote("$key|0")},manifestKey:${JSONObject.quote(key)},ownerKey:${JSONObject.quote(owner)},index:0,digest:'$hash',byteLength:4,data:new Uint8Array([1,2,3,4])});
                t.oncomplete=()=>{d.close();window.testResult='saved'};t.onerror=()=>{d.close();window.testResult='error'}};
            """.trimIndent())
            assertEquals("\"saved\"",seed)
            NativeSecurity.saveGrant(context,JSONObject().put("profileId",fixture).put("musicOwner",fixture))
            NativeSecurity.prefs(context).edit().putString("youtube-music-device-id","device").commit()
            var checks=0
            try { LegacyMediaMigration(context).migrate(fixture){++checks<6};fail("Interrupted migration accepted") }
            catch(_:IllegalStateException){}
            assertEquals(2,LegacyMediaMigration(context).migrate(fixture){true})
            val store=ManagedMediaStore(context)
            val args=JSONObject().put("profileId",fixture).put("deviceId","device").put("key",key)
            assertEquals(true,store.operation("verify",args))
            assertEquals("complete",(store.operation("get",args) as JSONObject).getString("state"))
            val partialArgs=JSONObject(args.toString()).put("key",partialKey)
            val copiedPartial=store.operation("get",partialArgs) as JSONObject
            assertEquals("partial",copiedPartial.getString("state"));assertEquals(4,copiedPartial.getInt("storedBytes"))
            val missing=store.operation("missingChunks",partialArgs) as JSONArray
            assertEquals(1,missing.length());assertEquals(1,missing.getInt(0))
            // Simulate process death before the terminal scan checkpoint, then an
            // explicitly resumed native partial finishing before migration retries.
            store.operation("putPart",JSONObject(partialArgs.toString()).put("index",1).put("offset",0).put("last",true)
                .put("data",android.util.Base64.encodeToString(byteArrayOf(5,6,7,8),android.util.Base64.NO_WRAP)))
            store.operation("complete",partialArgs)
            NativeSecurity.prefs(context).edit().also { edit ->
                NativeSecurity.prefs(context).all.keys.filter {it.startsWith("legacy-media-scan-v1:")}.forEach { edit.remove(it) }
            }.commit()
            assertEquals(0,LegacyMediaMigration(context).migrate(fixture){true})
            assertEquals("complete",(store.operation("get",partialArgs) as JSONObject).getString("state"))
            assertEquals(0,LegacyMediaMigration(context){error("Completed owner must not initialize a WebView")}.migrate(fixture){true})
            store.operation("remove",JSONObject(args.toString()).put("confirmation","REMOVE DOWNLOAD"))
            assertEquals(0,LegacyMediaMigration(context){error("Deleted native media must not be resurrected")}.migrate(fixture){true})
            assertEquals(JSONObject.NULL,store.operation("get",args))
            NativeSecurity.saveGrant(context,JSONObject().put("profileId","other-$fixture").put("musicOwner","other-$fixture"))
            try {
                LegacyMediaMigration(context){throw IllegalStateException("Other owner still needs its own scan")}.migrate("other-$fixture"){true}
                fail("Another owner inherited completed scan")
            }catch(expected:IllegalStateException){assertEquals("Other owner still needs its own scan",expected.message)}
            NativeSecurity.saveGrant(context,JSONObject().put("profileId",fixture).put("musicOwner",fixture))
            try { LegacyMediaMigration(context).migrate("wrong-owner"){true};fail("Wrong owner migrated") } catch(_:IllegalStateException){}
            val retained=localScript("retained", """
                const r=indexedDB.open('youtube-music-phase3-device-media');r.onsuccess=()=>{const d=r.result;const t=d.transaction('manifests','readonly');const q=t.objectStore('manifests').get(${JSONObject.quote(key)});q.onsuccess=()=>{window.testResult=Boolean(q.result);d.close()}};
            """.trimIndent())
            assertEquals("true",retained)
        } catch (failure: Throwable) {
            primaryFailure = failure
            throw failure
        } finally {
            try { localScript("cleanup", """
                const r=indexedDB.open('youtube-music-phase3-device-media');r.onsuccess=()=>{const d=r.result;const t=d.transaction(['manifests','chunks'],'readwrite');t.objectStore('manifests').delete(${JSONObject.quote(key)});t.objectStore('manifests').delete(${JSONObject.quote(partialKey)});t.objectStore('chunks').delete(${JSONObject.quote("$partialKey|0")});t.objectStore('chunks').delete(${JSONObject.quote("$key|0")});t.oncomplete=()=>{d.close();window.testResult=true}};
            """.trimIndent()) } catch (cleanup: Throwable) {
                if (primaryFailure != null) primaryFailure!!.addSuppressed(cleanup) else throw cleanup
            } finally {
                NativeSecurity.prefs(context).edit().clear().commit();directory.deleteRecursively()
            }
        }
    }
}
