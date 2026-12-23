package com.vysp3r.anthology

import android.app.job.JobParameters
import android.app.job.JobService
import android.content.Context
import android.os.SystemClock
import org.json.JSONObject
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicBoolean

/** Rotate after each member, including reused copies. Persist the turn before
 * starting I/O so a repeatedly interrupted large transfer cannot monopolize a job. */
internal class PlaylistBatch(
    private val context: Context,
    private val store: ManagedMediaStore,
    private val available: () -> Boolean,
    private val list: (String, JSONObject, () -> Boolean) -> JSONObject,
    private val transfer: (JSONObject, JSONObject, String, JSONObject?, () -> Boolean) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis
) {
    fun run(): Boolean {
        val states = PlaylistDownloads.states(context)
        val owners = states.flatMap { state ->
            val entries = state.getJSONArray("selections")
            (0 until entries.length()).map { entries.getJSONObject(it) to state }
        }.toMap()
        val plans = owners.keys.toMutableList()
        var turn = plans.maxOfOrNull { it.optLong("turn") } ?: 0
        val loaded = mutableSetOf<JSONObject>()
        var attempts = 20
        var verifications = 20
        var snapshots = 20
        while (available() && attempts > 0 && verifications > 0) {
            val item = PlaylistPass.next(plans,clock()) ?: break
            if (item !in loaded && snapshots == 0) break
            val state = owners.getValue(item)
            val profile = state.getString("profileId")
            val device = state.getString("deviceId")
            val surface = PlaylistDownloads.surface(item)
            val active = { available() && PlaylistDownloads.active(context,state,item) }
            if (!PlaylistDownloads.checkpoint(context,state,item) { it.put("turn",++turn) }) {
                plans.remove(item)
                continue
            }
            if (loaded.add(item)) {
                snapshots--
                try {
                    val body = JSONObject().put("action","list").put("surface",surface).put("membersOnly",true)
                        .put("kind",item.getString("kind")).put("id",item.getString("id"))
                    if (item.has("members")) body.put("cursor",item.getString("cursor"))
                    val page = list(profile,body,active)
                    if (!active()) throw InterruptedIOException()
                    val members = page.getJSONArray("memberIds")
                    require(page.getBoolean("membershipComplete") && page.getBoolean("snapshotSafe"))
                    if (!item.has("members") && members.length() <= 5000) {
                        PlaylistDownloads.reconcile(context,state,item,
                            (0 until members.length()).map(members::getString).toSet(),store,available)
                    }
                    if (!PlaylistDownloads.checkpoint(context,state,item) { PlaylistPass.snapshot(it,page) }) {
                        plans.remove(item)
                        continue
                    }
                } catch (failure: Exception) {
                    if (active()) PlaylistDownloads.checkpoint(context,state,item) { PlaylistPass.listFailure(it,failure,clock()) }
                    plans.remove(item)
                    continue
                }
            }
            if (!PlaylistPass.pending(item)) continue
            val media = PlaylistPass.member(item)
            attempts--
            val success = try {
                val existing = if (surface=="music") store.completeMusic(profile,device,media) else null
                if (existing != null) { attempts++; verifications-- }
                transfer(state,item,media,existing,active)
                true
            } catch (_: Exception) {
                false
            }
            if (!active() || !PlaylistDownloads.checkpoint(context,state,item) { PlaylistPass.record(it,success,clock()) }) {
                plans.remove(item)
            }
        }
        // Include work enqueued during the last transfer, even if its scheduler
        // request coalesced with the currently running job.
        return PlaylistDownloads.states(context).any { state ->
            val entries = state.getJSONArray("selections")
            (0 until entries.length()).any { PlaylistPass.pending(entries.getJSONObject(it)) }
        }
    }
}

class PlaylistDownloadWorker : JobService() {
    @Volatile private var current: JobParameters? = null
    @Volatile private var network: UnmeteredDownloads? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (!running.compareAndSet(false,true)) { jobFinished(params,true); return true }
        current = params
        Thread {
            var retry = false
            var more = false
            val deadline = SystemClock.elapsedRealtime() + 8*60*1000L
            try {
                val guard = UnmeteredDownloads(this)
                network = guard
                val available = { current === params && guard.available() && SystemClock.elapsedRealtime() < deadline }
                if (params.jobId == 7314 && available()) PlaylistDownloads.refresh(this,periodic = true)
                ManagedMediaStore(this).use { store ->
                    more = PlaylistBatch(this,store,available,
                        { profile,body,active -> NativeMusicApi.action(this,profile,body,"playlist-downloads",active,guard::track) },
                        { state,item,media,existing,active -> transfer(store,guard,state,item,media,existing,active) }
                    ).run()
                }
                for (state in PlaylistDownloads.states(this)) {
                    val entries = state.getJSONArray("selections")
                    for (i in 0 until entries.length()) {
                        val item = entries.getJSONObject(i)
                        if (item.optString("status") == "removing" && available()) {
                            PlaylistDownloads.operation(this,JSONObject().put("action","remove")
                                .put("deviceId",state.getString("deviceId")).put("descriptor",item)
                                .put("removingGeneration",item.getString("generation")),state.getString("profileId"))
                        }
                    }
                }
            } catch (_: Exception) {
                retry = true
            } finally {
                try { network?.close() } catch (_: IllegalArgumentException) { /* Already unregistered. */ }
                network = null
                running.set(false)
                if (current === params) {
                    jobFinished(params,retry)
                    if (more && !retry) PlaylistDownloads.schedule(this,true,true)
                }
            }
        }.start()
        return true
    }

    private fun transfer(store: ManagedMediaStore, guard: UnmeteredDownloads, state: JSONObject, item: JSONObject,
        media: String, existing: JSONObject?, active: () -> Boolean) {
        if (!active()) throw InterruptedIOException()
        val surface = PlaylistDownloads.surface(item)
        val prepared = existing ?: NativeMusicApi.action(this,state.getString("profileId"),
            JSONObject().put("action","prepare").put("surface",surface).put("audioOnly",item.optBoolean("audioOnly"))
                .put("height",item.optInt("height",DownloadPreferences.maxVideoHeight(this)))
                .put("mediaId",media).put("deviceId",state.getString("deviceId")),"playlist-downloads",active,guard::track)
        val manifests = prepared.optJSONArray("manifests") ?: org.json.JSONArray().put(prepared)
        require(manifests.length() in 1..2)
        val requests = (0 until manifests.length()).map {
            PlaylistDownloads.claim(this,state,item,manifests.getJSONObject(it),store)
        }
        val pair = prepared.optJSONObject("pair")?.let { PlaylistDownloads.pair(this,state,item,it,requests) }
        for (request in requests) {
            if (!active()) throw InterruptedIOException()
            if (pair != null) request.put("pair",pair)
            val manifest = store.operation("get",request) as JSONObject
            if (manifest.optString("state")!="complete") NativeMediaDownloader.download(this,store,request,active,guard::track)
            else {
                store.operation("verify",request)
                if (pair != null) NativeMediaPairCompletion.complete(store,request)
            }
        }
        if (pair != null) {
            val args = JSONObject(requests.first().toString()).put("key",pair.getString("key"))
            check((store.operation("getPair",args) as? JSONObject)?.optString("state") == "complete")
        }
        PlaylistDownloads.reconcileMedia(this,state,item,media,requests.map { it.getString("key") }.toSet(),store,active)
        if (pair != null) PlaylistDownloads.pairComplete(this,state,item,pair.getString("key"))
    }

    override fun onStopJob(params: JobParameters): Boolean {
        if (current?.jobId == params.jobId) { current = null; network?.close() }
        return true
    }
    companion object { private val running = AtomicBoolean(false) }
}
