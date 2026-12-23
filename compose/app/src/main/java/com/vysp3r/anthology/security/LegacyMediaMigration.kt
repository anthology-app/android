package com.vysp3r.anthology.security

import com.vysp3r.anthology.LegacyMediaKeys

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import kotlinx.coroutines.*
import com.vysp3r.anthology.ManagedMediaStore
import com.vysp3r.anthology.NativeSecurity
import org.json.JSONObject
import org.json.JSONArray
import org.json.JSONTokener
import kotlin.coroutines.resume

/** Local origin storage reader only. No remote document, network, bridge, or deletion. */
class LegacyMediaMigration(private val context: Context, private val migrationView: () -> WebView = { WebView(context) }) {
    @SuppressLint("SetJavaScriptEnabled")
    suspend fun migrate(profileId: String, authorized: () -> Boolean): Int = withContext(Dispatchers.Main) {
        fun checkOwner() { check(authorized() && NativeSecurity.localOwner(context)?.optString("profileId") == profileId) { "Media owner changed" } }
        checkOwner()
        val owner = NativeSecurity.localOwner(context)!!
        val prefs = NativeSecurity.prefs(context)
        fun completedKey(mediaOwner:String,deviceId:String,databaseName:String)=
            "legacy-media-scan-v1:"+hash("$profileId|$mediaOwner|$deviceId|$databaseName".toByteArray())
        val identities = listOf("musicOwner" to LegacyMediaKeys.MUSIC_DEVICE_ID, "videoOwner" to LegacyMediaKeys.VIDEOS_DEVICE_ID).mapNotNull { (name,device) ->
            val id = owner.optString(name); val deviceId = prefs.getString(device,null)
            if(id.isBlank() || deviceId.isNullOrBlank()) null else Triple(id,deviceId,if(name=="musicOwner") "youtube-music-phase3-device-media" else "youtube-phase4-device-media")
        }.flatMap { (id,deviceId,database) ->
            listOf(Triple(id,deviceId,database),Triple(id,deviceId,"phase2-device-media-v2"))
        }.distinct().filterNot { (mediaOwner,deviceId,databaseName) -> prefs.getBoolean(completedKey(mediaOwner,deviceId,databaseName),false) }
        if(identities.isEmpty())return@withContext 0
        val view = migrationView()
        val store = ManagedMediaStore(context)
        var copied = 0
        try {
            loadLocalMigrationDocument(view)
            for ((mediaOwner,deviceId,databaseName) in identities) {
                val ownerKey="$mediaOwner|$deviceId"
                suspend fun native(operation:String, value:JSONObject):Any = withContext(Dispatchers.IO) {
                    checkOwner()
                    store.operation(operation,value.put("profileId",mediaOwner).put("deviceId",deviceId))
                }
                for (kind in listOf("manifests","groups")) {
                    var after:String?=null
                    var count=0
                    while(true) {
                        check(count++<100_000) { "Legacy media migration record limit" }
                        checkOwner()
                        val record = read(view,kind,ownerKey,after,databaseName)
                        if(record == null) break
                        after=record.getString("key")
                        require(record.optString("state") in setOf("complete","partial")) { "Legacy media needs recovery; original retained" }
                        val completeSource=record.optString("state")=="complete"
                        require(record.getString("ownerKey")==ownerKey && record.getString("key").startsWith("$ownerKey|"))
                        if(kind=="groups") {
                            require(completeSource) { "Incomplete legacy media group; original retained" }
                            val marker="legacy-media-pair:"+hash(record.getString("key").toByteArray())
                            val sourceDigest=hash(record.toString().toByteArray())
                            val existing=native("getPair",JSONObject().put("key",record.getString("key"))) as? JSONObject
                            if(existing!=null && existing.optString("state")=="complete" && prefs.getString(marker,null)==sourceDigest) continue
                            native("verify",JSONObject().put("key",record.getString("videoKey")))
                            native("verify",JSONObject().put("key",record.getString("audioKey")))
                            native("completePair",JSONObject().put("key",record.getString("key")).put("pair",record))
                            checkOwner();check(prefs.edit().putString(marker,sourceDigest).commit());copied++
                        } else {
                            val key=record.getString("key")
                            val started=native("begin",JSONObject().put("key",key).put("manifest",record)) as JSONObject
                            val checkpointName="legacy-media-import:"+hash("$ownerKey|$key".toByteArray())
                            val sourceDigest=hash(record.toString().toByteArray())
                            if(started.optString("state")=="complete") {
                                if(!completeSource) {
                                    // A newer native completion supersedes the old paused source.
                                    native("verify",JSONObject().put("key",key))
                                    continue
                                }
                                require(started.getString("contentIntegrity")==record.getString("contentIntegrity"))
                                val expected="$sourceDigest:${started.getString("contentIntegrity")}"
                                if(prefs.getString(checkpointName,null)!=expected) {
                                    native("verify",JSONObject().put("key",key))
                                    checkOwner();check(prefs.edit().putString(checkpointName,expected).commit())
                                }
                                continue
                            }
                            if(!completeSource && prefs.getString(checkpointName,null)=="partial:$sourceDigest:${started.optLong("storedBytes")}") continue
                            var integrity:String?=null
                            if(completeSource) {
                                val chunkCount=record.getInt("chunkCount");require(chunkCount in 1..16384)
                                val digests=ArrayList<String>(chunkCount)
                                var total=0L
                                for(index in 0 until chunkCount) {
                                    checkOwner()
                                    val chunk=readChunk(view,key,index,ownerKey,databaseName) ?: error("Complete legacy media is missing a chunk")
                                    val length=chunk.getInt("length")
                                    require(length.toLong()==minOf(record.getLong("chunkSize"),record.getLong("expectedBytes")-total))
                                    digests.add("$index:$length:${chunk.getString("digest")}");total+=length
                                }
                                require(total==record.getLong("expectedBytes"))
                                integrity=hash("$total:${digests.joinToString("|")}".toByteArray())
                                require(integrity==record.getString("contentIntegrity"))
                            }
                            val missing=native("missingChunks",JSONObject().put("key",key)) as JSONArray
                            require(missing.length()<=16384)
                            for (i in 0 until missing.length()) {
                                val index=missing.getInt(i)
                                val chunk=readChunk(view,key,index,ownerKey,databaseName)
                                if(chunk==null){check(!completeSource){"Complete legacy media is missing a chunk"};continue}
                                val length=chunk.getInt("length");require(length in 1..8388608)
                                var offset=0
                                while(offset<length) {
                                    checkOwner()
                                    val end=minOf(length,offset+65536)
                                    val data=evaluate(view,"(()=>{let s='';for(const b of window.__mediaChunk.subarray($offset,$end))s+=String.fromCharCode(b);return btoa(s)})()")
                                    native("putPart",JSONObject().put("key",key).put("index",index).put("offset",offset).put("last",end==length).put("data",data))
                                    offset=end
                                }
                                evaluate(view,"window.__mediaChunk=null")
                            }
                            if(completeSource) {
                                val complete=native("complete",JSONObject().put("key",key)) as JSONObject
                                require(complete.getString("contentIntegrity")==integrity)
                                native("verify",JSONObject().put("key",key))
                                checkOwner();check(prefs.edit().putString(checkpointName,"$sourceDigest:$integrity").commit())
                            } else {
                                val partial=native("get",JSONObject().put("key",key)) as JSONObject
                                checkOwner();check(prefs.edit().putString(checkpointName,"partial:$sourceDigest:${partial.getLong("storedBytes")}").commit())
                            }
                            copied++
                        }
                    }
                }
                withContext(Dispatchers.IO) { synchronized(NativeSecurity) {
                    checkOwner()
                    check(prefs.edit().putBoolean(completedKey(mediaOwner,deviceId,databaseName),true).commit())
                } }
            }
            copied
        } finally { view.stopLoading();view.destroy() }
    }
    private suspend fun read(view:WebView,kind:String,owner:String,after:String?,databaseName:String):JSONObject? {
        val range=after?.let { "IDBKeyRange.lowerBound(${JSONObject.quote(it)},true)" } ?: "null"
        val value=request(view,databaseName,"""
            const tx=db.transaction('$kind','readonly');const r=tx.objectStore('$kind').openCursor($range);
            r.onerror=()=>fail();r.onsuccess=()=>{const c=r.result;if(!c){done(null);return}
            if(c.value.ownerKey!==${JSONObject.quote(owner)}){c.continue();return}if(JSON.stringify(c.value).length>65536){fail();return}done(c.value)};
        """.trimIndent())
        if(value==JSONObject.NULL)return null
        return (value as JSONObject).also { require(it.toString().length<=65536) }
    }
    private suspend fun readChunk(view:WebView,key:String,index:Int,owner:String,databaseName:String):JSONObject? = request(view,databaseName,"""
        const tx=db.transaction('chunks','readonly');const r=tx.objectStore('chunks').get(${JSONObject.quote("$key|$index")});
        r.onerror=()=>fail();r.onsuccess=()=>{const v=r.result;if(!v){done(null);return}if(v.ownerKey!==${JSONObject.quote(owner)}||v.manifestKey!==${JSONObject.quote(key)}||v.index!==$index){fail();return}
        const b=v.data instanceof ArrayBuffer?new Uint8Array(v.data):new Uint8Array(v.data.buffer,v.data.byteOffset,v.data.byteLength);
        if(b.length!==v.byteLength||b.length>8388608){fail();return}
        crypto.subtle.digest('SHA-256',b).then(hash=>{const digest=Array.from(new Uint8Array(hash),x=>x.toString(16).padStart(2,'0')).join('');
        if(digest!==v.digest){fail();return}window.__mediaChunk=b;done({length:b.length,digest})}).catch(fail)};
    """.trimIndent()).let { if(it==JSONObject.NULL)null else it as JSONObject }
    private fun hash(bytes:ByteArray)=java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
    private suspend fun request(view:WebView,databaseName:String,body:String):Any {
        evaluate(view,"""
            (()=>{window.__mediaResult={ready:false};const r=indexedDB.open(${JSONObject.quote(databaseName)});
            let missing=false;r.onupgradeneeded=()=>{missing=true;r.transaction.abort()};
            r.onerror=()=>{window.__mediaResult=missing?{ready:true,value:null}:{ready:true,error:true}};
            r.onsuccess=()=>{const db=r.result;const done=value=>{window.__mediaResult={ready:true,value};db.close()};const fail=()=>{window.__mediaResult={ready:true,error:true};db.close()};
            if(db.version>3||!db.objectStoreNames.contains('manifests')||!db.objectStoreNames.contains('groups')||!db.objectStoreNames.contains('chunks')){fail();return}try{$body}catch(e){fail()}};return true})()
        """.trimIndent())
        return withTimeout(15_000) {
            var result:JSONObject
            do { delay(20);result=JSONObject(evaluate(view,"JSON.stringify(window.__mediaResult)")) } while(!result.optBoolean("ready"))
            check(!result.optBoolean("error")){"Legacy media remains in original storage; retry migration"}
            result.get("value")
        }
    }
    private suspend fun evaluate(view:WebView,script:String):String=withTimeout(10_000) { suspendCancellableCoroutine { continuation ->
        view.evaluateJavascript(script){raw->if(continuation.isActive)continuation.resume(JSONTokener(raw).nextValue()?.toString()?:"null")}
    } }
}
