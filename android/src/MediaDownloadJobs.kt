package com.vysp3r.anthology

import android.app.job.*
import android.content.*
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.io.File

class MediaDownloadJobs(private val context:Context) : java.io.Closeable {
    override fun close() = db.close()
    private val db=SQLiteDatabase.openOrCreateDatabase(File(context.filesDir,"media-jobs.sqlite"),null).apply { execSQL("CREATE TABLE IF NOT EXISTS jobs(id TEXT PRIMARY KEY, owner TEXT NOT NULL, payload BLOB NOT NULL, state TEXT NOT NULL)") }
    private fun digest(s:String)=java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString(""){"%02x".format(it)}
    private fun profile()=NativeSecurity.localOwner(context)?.getString("profileId") ?: throw SecurityException()
    @Synchronized fun enqueue(args:JSONObject):JSONObject {
        val owner=profile(); val key=args.getString("key"); val id=digest(key)
        val grant=NativeSecurity.localOwner(context)!!
        require(args.getString("profileId") in listOf(grant.getString("musicOwner"),grant.getString("videoOwner")))
        val device=args.getString("deviceId")
        require(device.matches(Regex("[A-Za-z0-9_.:-]{16,128}")))
        require(key.startsWith("${args.getString("profileId")}|$device|") && key.length<=800 && key.matches(Regex("[A-Za-z0-9_.:|\\-]+")))
        args.put("surface",if(args.getString("profileId")==grant.getString("musicOwner")) "music" else "video")
        db.rawQuery("SELECT COUNT(*) FROM jobs WHERE owner=? AND state='queued'",arrayOf(digest(owner))).use { it.moveToFirst(); require(it.getInt(0)<20) }
        db.execSQL("INSERT OR REPLACE INTO jobs VALUES(?,?,?,'queued')",arrayOf(id,digest(owner),NativeSecurity.encrypt(args.toString().toByteArray(),"job:$id")))
        schedule(context); ManagedMediaStore.jobChanged(); return JSONObject().put("job",id)
    }
    fun status(key:String):JSONObject {
        val id=digest(key); db.rawQuery("SELECT state FROM jobs WHERE id=? AND owner=?",arrayOf(id,digest(profile()))).use { return JSONObject().put("state",if(it.moveToFirst()) it.getString(0) else "unavailable") }
    }
    fun cancel(key:String) { db.execSQL("UPDATE jobs SET state='cancelled' WHERE id=? AND owner=?",arrayOf(digest(key),digest(profile()))); ManagedMediaStore.jobChanged() }
    fun pending():List<Pair<String,JSONObject>> {
        val list=mutableListOf<Pair<String,JSONObject>>()
        db.rawQuery("SELECT id,payload FROM jobs WHERE owner=? AND state='queued' LIMIT 20",arrayOf(digest(profile()))).use { c-> while(c.moveToNext()) list.add(Pair(c.getString(0),JSONObject(String(NativeSecurity.decrypt(c.getBlob(1),"job:${c.getString(0)}"))))) }
        return list
    }
    fun finish(id:String,state:String){db.execSQL("UPDATE jobs SET state=? WHERE id=? AND state='queued'",arrayOf(state,id)); ManagedMediaStore.jobChanged()}
    companion object {
        fun schedule(context:Context) {
            (context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler).schedule(JobInfo.Builder(7313,ComponentName(context,MediaDownloadWorker::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setMinimumLatency(0).setPersisted(true).build())
        }
    }
}
class MediaDownloadWorker:JobService() {
    @Volatile private var stopped=false
    @Volatile private var connection:javax.net.ssl.HttpsURLConnection?=null
    override fun onStartJob(params:JobParameters):Boolean {
        stopped=false
        Thread {
            var retry=false
            try {
                MediaDownloadJobs(this).use { jobs -> ManagedMediaStore(this).use { store ->
                for((id,args) in jobs.pending()) {
                    if(stopped) break
                    try { NativeMediaDownloader.download(this,store,args,{ !stopped && jobs.status(args.getString("key")).getString("state")=="queued" }, { value -> connection=value;if(stopped)value?.disconnect() }); jobs.finish(id,"complete") }
                    catch(_:SecurityException){ jobs.finish(id,"suspended") }
                    catch(_:java.io.InterruptedIOException){ retry=true }
                    catch(_:Exception){ jobs.finish(id,"failed") }
                }
                } }
            } catch(_:Exception){retry=true}
            if(!stopped) jobFinished(params,retry)
        }.start(); return true
    }
    override fun onStopJob(params:JobParameters):Boolean { stopped=true;connection?.disconnect();connection=null; return true }
}

object NativeMediaDownloader {
    private val activeTransfers = java.util.concurrent.ConcurrentHashMap<String, Int>()

    fun isTransferring(key: String): Boolean = activeTransfers.containsKey(key)

    fun download(context:Context,store:ManagedMediaStore,args:JSONObject,active:()->Boolean,onConnection:(javax.net.ssl.HttpsURLConnection?)->Unit = {}) {
        val key = args.getString("key")
        activeTransfers.merge(key, 1, Int::plus)
        ManagedMediaStore.jobChanged()
        try {
            transfer(context, store, args, active, onConnection)
        } finally {
            activeTransfers.computeIfPresent(key) { _, count -> (count - 1).takeIf { it > 0 } }
            ManagedMediaStore.jobChanged()
        }
    }

    private fun transfer(context:Context,store:ManagedMediaStore,args:JSONObject,active:()->Boolean,onConnection:(javax.net.ssl.HttpsURLConnection?)->Unit) {
        val profile=NativeSecurity.localOwner(context)?.getString("profileId") ?: throw SecurityException()
        val manifest=store.operation("get",args) as JSONObject
        val body=JSONObject().put("surface",args.getString("surface")).put("mediaId",manifest.getString("mediaId")).put("deviceId",args.getString("deviceId"))
            .put("formatId",manifest.getString("formatId")).put("revision",manifest.getString("revision")).put("expectedBytes",manifest.getLong("expectedBytes"))
        var selected=NativeMusicApi.action(context,profile,body,"download",active,onConnection).getJSONObject("selected")
        var renewals=0
        val missing=store.operation("missingChunks",args) as org.json.JSONArray
        val deadline=android.os.SystemClock.elapsedRealtime()+8*60*1000
        for(i in 0 until missing.length()) {
            val index=missing.getInt(i); val start=index*manifest.getLong("chunkSize"); val end=minOf(manifest.getLong("expectedBytes")-1,start+manifest.getLong("chunkSize")-1)
            val bytes=ByteArray((end-start+1).toInt()); var cursor=start; var splits=0
            var redirect: String? = null
            var redirects = 0
            while(cursor<=end) {
                if(!active() || android.os.SystemClock.elapsedRealtime()>deadline) throw java.io.InterruptedIOException()
                if(NativeSecurity.localOwner(context)?.getString("profileId")!=profile) throw SecurityException()
                if(!active()) throw java.io.InterruptedIOException()
                val path = redirect ?: "download-media/${args.getString("surface")}/${selected.getString("handle")}/${args.getString("deviceId")}"
                val c = NativeMusicApi.connection(context, path, profile)
                onConnection(c)
                try {
                    if(!active()) throw java.io.InterruptedIOException()
                    c.setRequestProperty("Range","bytes=$cursor-$end")
                    val status=c.responseCode
                    if (status in setOf(301, 302, 303, 307, 308)) {
                        check(redirects++ < 5) { "Too many media redirects" }
                        redirect = LocalMediaStreams.redirect(c)
                        continue
                    }
                    if (status in setOf(401, 403, 409, 410, 429, 502, 503, 504) && renewals++ < 3) {
                        selected = NativeMusicApi.action(context, profile, body.put("refresh", true), "download", active, onConnection).getJSONObject("selected")
                        redirect = null
                        redirects = 0
                        continue
                    }
                    if (status != 206) throw java.io.IOException("Download range rejected (HTTP $status)")
                    require(++splits <= 16)
                    val match = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)").matchEntire(c.getHeaderField("Content-Range").orEmpty())
                        ?: throw java.io.IOException("Invalid download byte range")
                    val first=match.groupValues[1].toLong(); val last=match.groupValues[2].toLong(); val total=match.groupValues[3].toLong()
                    require(first==cursor && last in cursor..end && total==manifest.getLong("expectedBytes"))
                    c.inputStream.use { input -> var position=(cursor-start).toInt(); val until=(last-start+1).toInt(); while(position<until){ if(!active()) throw java.io.InterruptedIOException();val count=input.read(bytes,position,minOf(32768,until-position));if(count<0)throw java.io.IOException();position+=count };require(input.read()==-1) }
                    cursor=last+1
                    redirect = null
                    redirects = 0
                } finally { c.disconnect(); onConnection(null) }
            }
            if(!active()) throw java.io.InterruptedIOException()
            store.putJobChunk(args,index,bytes)
        }
        if(!active()) throw java.io.InterruptedIOException()
        store.operation("complete",args)
        NativeMediaPairCompletion.complete(store,args)
        val pair = NativeMediaPairCompletion.descriptor(args)
        if (args.optString("surface") == "video" && (pair == null || pair.optString("videoKey") == args.optString("key"))) {
            // Download success must not depend on the public image service. Older downloads
            // and failed thumbnail requests can be filled in when their artwork is next shown.
            runCatching {
                val key = args.getString("key")
                val device = args.getString("deviceId")
                val media = manifest.getString("mediaId")
                val created = store.videoArtworkTarget(profile, device, key, media) ?: return@runCatching
                val address = manifest.optJSONObject("metadata")?.optString("artwork")?.takeIf(PublicArtwork::allowed)
                    ?: PublicArtwork.videoThumbnail(media) ?: return@runCatching
                val artworkDeadline = android.os.SystemClock.elapsedRealtime() + 12_000
                fun fetchingArtwork() = active() && android.os.SystemClock.elapsedRealtime() < artworkDeadline
                val bytes = PublicArtwork.bytes(address, active = ::fetchingArtwork, onConnection = onConnection)
                val bitmap = try { MusicArtwork.decode(bytes) } finally { bytes.fill(0) }
                if (bitmap != null) try {
                    store.saveVideoArtwork(profile, device, key, media, created, bitmap, active)
                } finally { bitmap.recycle() }
            }
        }
    }
}

/** Existing worker finalizes only the exact pair explicitly recorded in its encrypted job. */
object NativeMediaPairCompletion {
    fun descriptor(args:JSONObject):JSONObject? {
        val pair=args.optJSONObject("pair") ?: return null
        require(args.optString("surface")=="video")
        val prefix=args.getString("profileId")+"|"+args.getString("deviceId")+"|"
        val keys=listOf("key","videoKey","audioKey").map { pair.getString(it) }
        require(keys.distinct().size==3 && keys.all { it.startsWith(prefix) && it.length<=800 && it.matches(Regex("[A-Za-z0-9_.:|\\-]+")) })
        require(args.getString("key") in keys.drop(1) && pair.getString("mediaId").matches(Regex("[A-Za-z0-9_-]{11}")))
        return pair
    }
    fun complete(store:ManagedMediaStore,args:JSONObject) {
        val pair=descriptor(args) ?: return
        fun owned(key:String)=JSONObject().put("profileId",args.getString("profileId")).put("deviceId",args.getString("deviceId")).put("key",key)
        val video=store.operation("get",owned(pair.getString("videoKey"))) as? JSONObject
        val audio=store.operation("get",owned(pair.getString("audioKey"))) as? JSONObject
        // Each complete stream has already passed the existing chunk/content integrity verification.
        if(video?.optString("state")!="complete" || audio?.optString("state")!="complete") return
        store.operation("completePair",owned(pair.getString("key")).put("pair",pair))
    }
}
