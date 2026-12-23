package com.vysp3r.anthology

import android.app.*
import android.content.*
import android.media.*
import android.media.session.*
import android.os.*
import com.vysp3r.anthology.features.media.MiniPlayerSelection
import com.vysp3r.anthology.features.media.PlaybackHandoff
import com.vysp3r.anthology.features.media.MusicAutoplay
import com.vysp3r.anthology.local.LocalLibrary
import org.json.JSONObject
import org.json.JSONArray
import java.util.concurrent.Executors

/** One queue, one MediaPlayer, one MediaSession, regardless of UI visibility. */
class MusicPlaybackService: Service() {
    private val mediaIdPattern = Regex("[A-Za-z0-9_-]{11}")
    private val main=Handler(Looper.getMainLooper())
    private val startupTiming=MusicStartupTiming({SystemClock.elapsedRealtime()}) { android.util.Log.i("AnthologyMusic",it) }
    private var startupProbe:Runnable?=null
    private fun cancelStartupTiming(status:String="aborted") {
        startupProbe?.let { main.removeCallbacks(it) };startupProbe=null;startupTiming.finish(status)
    }
    private fun observeStartup() {
        startupProbe?.let { main.removeCallbacks(it) }
        val current=sequence;val engine=player ?: return
        val baseline=engine.currentPosition;val deadline=SystemClock.elapsedRealtime()+60000
        val probe=object:Runnable {
            override fun run() {
                if(current!=sequence || engine!==player || !playWhenReady || !startupTiming.active()) return
                if(SystemClock.elapsedRealtime()>=deadline) { cancelStartupTiming("timeout");return }
                val advancing=try { engine.isPlaying && engine.currentPosition>baseline } catch(_:Exception){false}
                if(advancing) { startupTiming.finish();startupProbe=null }
                else main.postDelayed(this,50)
            }
        }
        startupProbe=probe;main.postDelayed(probe,50)
    }
    private var likeRevision=0L
    private var likeRequestGeneration=0L
    fun refreshLikedState() { likeRefreshAt=0;publish(true) }
    private var likeKey=""
    private var liked:Boolean?=null
    private var likeBusy=false
    private var likeRefreshAt=0L
    private var likeAction=""
    private fun likeAvailable()=prepared && liked!=null && !likeBusy
    private fun refreshLike() {
        val key="$profile:${item.optString("id")}"
        if(key!=likeKey) { likeRequestGeneration++;likeKey=key;liked=null;likeBusy=false;likeRefreshAt=0;likeAction="" }
        if(!prepared || likeBusy || SystemClock.elapsedRealtime()<likeRefreshAt) return
        updateLike(null)
    }
    private fun updateLike(desired:Boolean?) {
        val owner=profile;val media=item.optString("id");val key=likeKey
        if(NativeSecurity.grant(this)?.optString("profileId")!=owner || !media.matches(mediaIdPattern)) return
        val requestGeneration=++likeRequestGeneration
        val metadata=JSONObject(item.toString()).put("type","song")
        likeBusy=true;likeRefreshAt=SystemClock.elapsedRealtime()+if(visible) 15000 else 60000
        if(desired!=null) publish(true)
        maintenance.execute {
            var result:Boolean?=null;var failed=false
            try {
                val body=JSONObject().put("action",if(desired==null) "like-status" else "set-like").put("mediaId",media)
                if(desired!=null) body.put("liked",desired).put("item",metadata)
                result=NativeMusicApi.action(this,owner,body).getBoolean("liked")
            } catch(_:Exception) {
                failed=true
                // An uncertain write is reconciled by reading, never by toggling again.
                if(desired!=null) try { result=NativeMusicApi.action(this,owner,JSONObject().put("action","like-status").put("mediaId",media)).getBoolean("liked") } catch(_:Exception) {}
            }
            if (desired != null && result != null && NativeSecurity.grant(this)?.optString("profileId") == owner)
                runCatching { PlaylistDownloads.refresh(this, periodic = false) }
            main.post {
                // Returning to the same song must not revive an older request.
                if(instance!==this || requestGeneration!=likeRequestGeneration || key!=likeKey || profile!=owner || item.optString("id")!=media || NativeSecurity.localOwner(this)?.optString("profileId")!=owner) return@post
                if(desired!=null || liked!=null && result!=liked) likeRevision++
                likeBusy=false;liked=result;likeAction=if(result==null) "" else "music-like:"+java.util.UUID.randomUUID().toString()
                if(desired!=null && failed && result!=desired) android.widget.Toast.makeText(this,"Couldn't update Liked songs. Try again when connected.",android.widget.Toast.LENGTH_SHORT).show()
                publish(true)
            }
        }
    }
    private fun handleLike(action:String?) {
        if(action==null || action!=likeAction || !likeAvailable() || likeKey!="$profile:${item.optString("id")}") return
        updateLike(!liked!!)
    }
    private val worker=Executors.newSingleThreadExecutor()
    @Volatile private var preparationConnection:javax.net.ssl.HttpsURLConnection?=null
    private val maintenance=Executors.newFixedThreadPool(2)
    private val buffering=java.util.concurrent.ThreadPoolExecutor(1,1,0L,java.util.concurrent.TimeUnit.MILLISECONDS,java.util.concurrent.LinkedBlockingQueue<Runnable>())
    @Volatile private var bufferTicket=0
    private var bufferTask:java.util.concurrent.Future<*>?=null
    private var bufferRetryAt=0L
    private val nextBuffers=java.util.concurrent.ConcurrentHashMap<String,NextBuffer>()
    private class NextBuffer(val profile:String,val device:String,val media:String,val quality:String) {
        @Volatile var cancelled=false
        @Volatile var connection:javax.net.ssl.HttpsURLConnection?=null
        var value:JSONObject?=null
        var source:android.media.MediaDataSource?=null
        var localKey=""
        @Synchronized fun cancel(){ cancelled=true; connection?.disconnect();source?.close();source=null }
        @Synchronized fun take():Pair<JSONObject,android.media.MediaDataSource>? {
            val ready=value ?: return null; val audio=source ?: return null
            cancelled=true;(audio as? MusicRangeSource)?.cancelPrefetch();source=null;return Pair(ready,audio)
        }
    }
    private fun cancelBuffering(dropNext:Boolean=true) {
        bufferTicket++;bufferTask?.cancel(true);bufferTask=null;buffering.purge();bufferRetryAt=0
        if(dropNext) { nextBuffers.values.forEach { it.cancel() };nextBuffers.clear() }
        else nextBuffers.values.filter { synchronized(it) { it.source==null } }.forEach { it.connection?.disconnect() }
    }
    private fun upcoming():String? = MusicTrackBuffer.nextIndex(index,queue.length(),repeat)?.let { queue.getJSONObject(it).getString("id") }
    private fun bufferAhead() {
        if(!prepared || !playWhenReady || offline || localOnly || !networkAvailable || waitingForConnection || (!visible && !background)) return
        val owner=profile; val deviceId=device
        val audio=source as? MusicRangeSource
        val targets=PublicPlaybackPolicy.upcomingIndices(index,queue.length(),repeat,PlaybackPreferences.preloadCount(this,profile))
            .map { queue.getJSONObject(it) }.filterNot { it.has("manifestKey") }.map { it.getString("id") }.ifEmpty {
                if (PlaybackPreferences.preloadCount(this, profile) > 0)
                    listOfNotNull(readyAutoplay?.takeIf { canUseAutoplay() }?.getString("id"))
                else emptyList()
            }.distinct()
        val mayPrepare=MusicTrackBuffer.prepareNext(position(),player?.duration?.toLong() ?: 0,audio==null || audio.fullyBuffered())
        val nextQuality=NativeMusicQuality.resolve(this,quality,false)
        nextBuffers.values.filter { it.media !in targets || it.quality!=nextQuality }.forEach { nextBuffers.remove(it.media,it);it.cancel() }
        if(bufferTask!=null || SystemClock.elapsedRealtime()<bufferRetryAt) return
        val needsCurrent=audio!=null && !audio.fullyBuffered()
        val target=if(mayPrepare) targets.firstOrNull { id -> nextBuffers[id]?.let { synchronized(it) { it.source!=null && ((it.source as? MusicRangeSource)?.openingBuffered()!=false) } }!=true } else null
        if(!needsCurrent && target==null) return
        val ticket=bufferTicket
        val duration=player?.duration?.toLong() ?: 0
        val pending=target?.let { nextBuffers.getOrPut(it) { NextBuffer(owner,deviceId,it,nextQuality) } }
        fun active()=ticket==bufferTicket && NativeSecurity.isLocalOwner(this, owner) && !Thread.currentThread().isInterrupted
        bufferTask=buffering.submit {
            var failed=false
            try {
                // Prepare one successor per bounded pass; current-song bytes have priority.
                // Ready later successors survive a normal queue advance.
                if(active() && pending!=null && !pending.cancelled) {
                    val existing=synchronized(pending) { pending.source }
                    if(existing==null) {
                        val grant=NativeSecurity.localOwner(this) ?: throw SecurityException()
                        val saved=cacheStore.completedMusic(grant.getString("musicOwner"),deviceId,pending.media)
                        var cache:MusicRangeCache?=null
                        var preparedSource:android.media.MediaDataSource?=saved?.second
                        try {
                            val value=if(saved!=null) {
                                val manifest=saved.first;val metadata=manifest.optJSONObject("metadata") ?: JSONObject()
                                JSONObject().put("deviceOwner",grant.getString("musicOwner")).put("generation","native-local").put("listening",JSONObject().put("eligible",metadata.opt("listeningEligible")==true))
                                    .put("selected",JSONObject().put("itag",manifest.getString("formatId")).put("contentRevision",manifest.getString("revision")))
                                    .put("item",JSONObject().put("id",pending.media).put("title",metadata.optString("title")).put("artist",metadata.optString("channel")).put("durationSeconds",metadata.optDouble("durationSeconds",0.0)))
                            } else NativeMusicApi.action(this,owner,JSONObject().put("action","prepare").put("mediaId",pending.media).put("deviceId",deviceId).put("quality",pending.quality).put("background",true).put("purpose", "playback"),
                                active={active() && !pending.cancelled},onConnection={pending.connection=it;if(pending.cancelled) it?.disconnect()})
                            if(preparedSource==null) {
                                cache=try { cacheStore.musicCache(value.getString("deviceOwner"),deviceId,pending.media,value.getJSONObject("selected"),JSONObject(value.getJSONObject("item").toString()).put("listeningEligible",value.optJSONObject("listening")?.opt("eligible")==true)) } catch(_:Exception) { null }
                                preparedSource=MusicRangeSource(this,owner,deviceId,pending.media,value.getJSONObject("selected"),diskCache=cache)
                            }
                            synchronized(pending) {
                                if(!active() || pending.cancelled) { preparedSource.close();return@submit }
                                pending.value=value;pending.source=preparedSource;pending.localKey=saved?.first?.optString("key") ?: ""
                            }
                        } catch(e:Exception) { preparedSource?.close();cache?.close();throw e }
                    }
                }
                if(pending==null || audio?.hasPreloadReserve(duration)!=true) audio?.bufferRemaining(maxChunks=4) { active() }
                if(active() && (audio==null || audio.hasPreloadReserve(duration)) && pending!=null && !pending.cancelled) {
                    (synchronized(pending) { pending.source } as? MusicRangeSource)?.bufferRemaining(maxChunks=2,openingOnly=true) {
                        active() && !pending.cancelled && (audio==null || audio.hasPreloadReserve(duration))
                    }
                }
            } catch(_:Exception) { failed=true }
            finally { main.post {
                if(ticket==bufferTicket) {
                    bufferTask=null
                    // Speculative failure must never pause or advance the playing song.
                    bufferRetryAt=SystemClock.elapsedRealtime()+if(failed) 15000L else 2000L
                    if(failed && pending!=null && synchronized(pending) { pending.source==null }) { pending.cancel();nextBuffers.remove(pending.media,pending) }
                }
            } }
        }
    }
    private var flushing=false
    private var checkingAuthorization=false
    private lateinit var session:MediaSession
    private var player:MediaPlayer?=null
    private var volumeNormalization: android.media.audiofx.AudioEffect? = null
    private var normalizationUnavailable = false
    private var source:android.media.MediaDataSource?=null
    private val cacheStore by lazy { ManagedMediaStore(this) }
    private var focus:AudioFocusRequest?=null
    private var focusEpoch = 0L
    private var queue=JSONArray(); private var index=0; private var repeat="off"
    private var readyAutoplay: JSONObject? = null
    private var autoplayOrigin = ""
    private var autoplaySkips = 0
    private val unavailableAutoplay = linkedSetOf<String>()
    private var automaticallySelected = false
    private var device=""; private var profile=""; private var quality="auto"
    private var requestedBackground=false
    private var background:Boolean
        get()=requestedBackground || CarMusicResume.enabled(this,profile)
        set(value){requestedBackground=value}
    private var visible=true; private var prepared=false; private var loading=false
    private var item=JSONObject(); private var selected=JSONObject(); private var deviceOwner=""; private var generation=""
    @Volatile private var sequence=0; private var error=""; private var state="idle"
    private var retryAllowed=false
    private var retryReason=""
    private var checkpoint=0L
    private var playId=""; private var started=0L; private var played=0.0; private var previousPosition=0L; private var previousAt=0L; private var lastReport=0L
    private var resumeFocus=false
    private var bluetooth:BluetoothMusicResume?=null
    private var bluetoothPending=false
    private var offline=false
    private var localOnly=false
    private var listeningEligible=false
    private var localSource=false
    private var localKey=""
    private val unusableLocalKeys=mutableSetOf<String>()
    private var volume=1f
    private var playWhenReady=false
    private var resumePosition=0L
    private var recoveryAttempts=0
    private var recoveryTask:Runnable?=null
    private var progressAt=0L
    private var stableSince=0L
    private var preparingAt=0L
    private var ducked=false
    private var preparationLock:PowerManager.WakeLock?=null
    private var publishedSession=""
    private var artwork:android.graphics.Bitmap?=null
    private var artworkTask:java.util.concurrent.Future<*>?=null
    private var artworkTicket=0
    private var artworkMedia=""
    private fun clearArtwork() { artworkTicket++; artworkTask?.cancel(true); artworkTask=null; artwork=null; artworkMedia="" }
    private fun loadArtwork() {
        val media=item.optString("id"); val owner=profile; val url=item.optString("artwork")
        val deviceId=device
        if(NativeSecurity.localOwner(this)?.optString("profileId")!=owner || !media.matches(mediaIdPattern)) return
        if(artworkMedia==media) {
            val existing=artwork
            if(existing!=null) maintenance.submit { runCatching {
                ManagedMediaStore(this).use { store ->
                store.saveMusicArtwork(owner,deviceId,store.musicArtworkTargets(owner,deviceId,media),existing) { owner==profile && media==item.optString("id") }
                }
            } }
            return
        }
        val online=!localOnly && queue.optJSONObject(index)?.has("manifestKey") != true && networkAvailable && NativeSecurity.grant(this)?.optString("profileId")==owner
        clearArtwork(); artworkMedia=media; val ticket=artworkTicket
        artworkTask=maintenance.submit {
            val bitmap=try {
                ManagedMediaStore(this).use { store ->
                val local=runCatching { store.musicArtwork(owner,deviceId,media)?.let { MusicArtwork.decode(it) } }.getOrNull()
                local ?: if(online) {
                    val targets=store.musicArtworkTargets(owner,deviceId,media)
                    MusicArtwork.load(this,owner,media,url)?.also { image ->
                        runCatching { store.saveMusicArtwork(owner,deviceId,targets,image) { ticket==artworkTicket && owner==profile && !Thread.currentThread().isInterrupted } }
                    }
                } else null
                }
            } catch(_:Exception) { null }
            main.post {
                if(ticket!=artworkTicket || owner!=profile || item.optString("id")!=media || NativeSecurity.localOwner(this)?.optString("profileId")!=owner) { bitmap?.recycle(); return@post }
                artworkTask=null; artwork=bitmap; if(bitmap==null) artworkMedia=""; publish(force=true)
            }
        }
    }
    private var lastAuthorization=0L
    private var connectivity:MusicConnectivity?=null
    @Volatile private var networkAvailable=true
    private var waitingForConnection=false
    private var lastCarSave=0L
    private var carResumeTask:Runnable?=null
    private var offlineArgs:JSONObject?=null
    private val outbox by lazy { ListeningOutbox(this) }
    private val ownerChanges = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if(key=="music-preload-$profile") main.post { cancelBuffering();bufferAhead() }
        if(key=="music-speed-$profile") main.post { applySpeed();publish(true) }
        if(key=="music-normalize-volume-$profile") main.post { applyVolumeNormalization() }
        if(key in setOf("local-owner", "local-revoked", "grant")) main.post {
            if(instance===this && queue.length()>0 && NativeSecurity.localOwner(this)?.optString("profileId")!=profile) stopPlayback()
        }
    }
    private val noisy=object:BroadcastReceiver(){ override fun onReceive(c:Context?,i:Intent?){ pause() } }
    override fun onBind(intent:Intent?) : IBinder? = null
    override fun onCreate() {
        super.onCreate(); instance=this
        NativeSecurity.prefs(this).registerOnSharedPreferenceChangeListener(ownerChanges)
        session=MediaSession(this,"Anthology Music")
        session.setSessionActivity(musicActivity())
        session.setCallback(object:MediaSession.Callback(){
            override fun onPlay(){ play() }; override fun onPause(){ pause() }; override fun onStop(){ stopPlayback() }
            override fun onSkipToNext(){ next(false) }; override fun onSkipToPrevious(){ previous() }; override fun onSeekTo(pos:Long){ seek(pos) }
            override fun onCustomAction(action:String,extras:Bundle?){ handleLike(action) }
            override fun onMediaButtonEvent(intent:Intent):Boolean = super.onMediaButtonEvent(intent)
        })
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS)
        session.isActive=true
        val filter=IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        if(Build.VERSION.SDK_INT>=33) registerReceiver(noisy,filter,Context.RECEIVER_NOT_EXPORTED) else registerReceiver(noisy,filter)
        bluetooth=BluetoothMusicResume(this) { resumeOnBluetooth() }
        networkAvailable = com.vysp3r.anthology.security.OfflineContent.connected(this)
        connectivity=MusicConnectivity(this) { handleConnectionChange(it) }
        scheduleTick()
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        if(intent?.action?.startsWith("music-like:")==true) handleLike(intent.action)
        when(intent?.action) {
            "car-resume" -> resumeCar()
            "pause" -> pause(); "play" -> play(); "next" -> next(false); "previous" -> previous(); "stop" -> stopPlayback()
        }
        return START_NOT_STICKY
    }
    fun load(args:JSONObject,requestedAt:Long=SystemClock.elapsedRealtime()) {
        val grant=NativeSecurity.localOwner(this) ?: throw SecurityException()
        val incoming=args.getJSONArray("items"); require(incoming.length() > 0 && args.getInt("index") in 0 until incoming.length())
        for(i in 0 until incoming.length()) require(incoming.getJSONObject(i).getString("id").matches(mediaIdPattern))
        require(args.getString("deviceId").matches(Regex("[A-Za-z0-9_.:-]{16,128}")))
        finishReport("skipped"); clearArtwork()
        profile=grant.getString("profileId"); device=args.getString("deviceId"); background=args.optBoolean("background")
        queue=MusicAutoplay.withOccurrences(incoming); index=args.getInt("index"); require(index in 0 until queue.length())
        autoplayOrigin = ""
        quality=args.optString("quality","auto"); require(quality in listOf("auto","low","normal","high"))
        offline=false; offlineArgs=null; localOnly=args.optBoolean("localOnly",false)
        prepare(args.optDouble("position",0.0),!args.optBoolean("paused"),requestedAt=requestedAt)
    }
    fun loadOffline(args:JSONObject) {
        retryReason=""; recoveryAttempts=0
        offlineArgs=JSONObject(args.toString()); localOnly=args.optBoolean("localOnly",false)
        val grant=NativeSecurity.localOwner(this) ?: throw SecurityException()
        finishReport("skipped"); clearArtwork(); cancelRecovery(); sequence++; val current=sequence; releasePlayer(retainUpcoming=true); loading=true; state="loading"; error=""; offline=true;localSource=true;localKey=""
        startupTiming.start(kind="offline");startupTiming.source("local")
        waitingForConnection=false; playWhenReady=true; resumePosition=(args.optDouble("position",0.0)*1000).toLong().coerceAtLeast(0); preparingAt=SystemClock.elapsedRealtime()
        profile=grant.getString("profileId"); device=args.getString("deviceId"); background=args.optBoolean("background"); deviceOwner=grant.getString("musicOwner")
        require(args.getString("profileId")==deviceOwner)
        PlaybackHandoff.beginMusic()
        startForeground(7312,notification()); holdPreparationLock()
        val owner = profile
        worker.execute {
            try {
                LocalLibrary.playbackHistoryPaused(this, owner)
                val result=ManagedMediaStore(this).offline(args)
                main.post {
                    if(current!=sequence){result.second.close();return@post}
                    try {
                        startupTiming.stage("source-ready")
                        val m=result.first; source=result.second; selected=JSONObject().put("itag",m.getString("formatId")).put("contentRevision",m.getString("revision")); generation="native-offline"
                        val metadata=m.getJSONObject("metadata");listeningEligible=metadata.opt("listeningEligible")==true; item=JSONObject().put("id",m.getString("mediaId")).put("title",metadata.optString("title")).put("artist",metadata.optString("channel")).put("durationSeconds",metadata.optDouble("durationSeconds"))
                        queue=JSONArray().put(JSONObject(item.toString()).put("kind","audio")); index=0
                        loadArtwork()
                        val next=MediaPlayer(); player=next
                        next.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                        next.setWakeMode(this,PowerManager.PARTIAL_WAKE_LOCK); next.setVolume(volume,volume); next.setDataSource(source!!)
                        next.setOnPreparedListener { if(current==sequence) {
                            startupTiming.stage("decoder-ready")
                            prepared=true;loading=resumePosition>0;state=if(loading) "loading" else "paused";playId=java.util.UUID.randomUUID().toString();checkpoint=0;started=System.currentTimeMillis();played=0.0;previousAt=0
                            applyVolumeNormalization()
                            fun ready(){if(current==sequence){next.setOnSeekCompleteListener { if(current==sequence) { saveCarQueue(); publish(true) } };loading=false;state="paused";if(playWhenReady) play() else {releasePreparationLock();publish()}}}
                            if(resumePosition>0){next.setOnSeekCompleteListener {next.setOnSeekCompleteListener(null);ready()};seek(resumePosition)} else ready()
                        } }
                        next.setOnCompletionListener { finishReport("completed"); pause(); state="ended";publish() }
                        next.setOnErrorListener { _,_,_ -> if(current==sequence) failure();true }; next.prepareAsync()
                    } catch(_:Exception){failure()}
                }
            } catch(_:Exception){main.post {if(current==sequence) failure()}}
        }
    }
    private fun prepare(position:Double=0.0,autoPlay:Boolean=true,recovering:Boolean=false,requestedAt:Long=SystemClock.elapsedRealtime(),trigger:String="selection") {
        if(!recovering) { unusableLocalKeys.clear(); retryReason="" }
        if (!recovering) {
            readyAutoplay = null
            val track = queue.getJSONObject(index)
            val origin = MusicAutoplay.origin(track)
            if (origin != autoplayOrigin) {
                autoplayOrigin = origin
                autoplaySkips = 0
                unavailableAutoplay.clear()
            }
            automaticallySelected = trigger == "automatic" && MusicAutoplay.suggested(track)
            // Copy only when there are stale suggestions to drop.
            var retained: JSONArray? = null
            for (i in index + 1 until queue.length()) {
                val candidate = queue.getJSONObject(i)
                if (MusicAutoplay.suggested(candidate) && candidate.optString("autoplayOrigin") != origin) {
                    if (retained == null) retained = JSONArray().apply {
                        for (j in 0 until i) put(queue.getJSONObject(j))
                    }
                } else retained?.put(candidate)
            }
            retained?.let { queue = it }
        }
        if (autoPlay && !recovering && trigger != "automatic") PlaybackHandoff.beginMusic()
        MiniPlayerSelection.restored(profile, "music")
        localSource=false;localKey=""
        val excluded=unusableLocalKeys.toSet()
        val exactKey = queue.getJSONObject(index).optString("manifestKey").takeIf { it.isNotBlank() }
        val promotedBuffer=nextBuffers[queue.getJSONObject(index).getString("id")]?.takeIf { exactKey == null && !recovering && it.profile==profile && it.device==device }
        val promoted=promotedBuffer?.take()
        if(promoted!=null && promotedBuffer!=null) nextBuffers.remove(promotedBuffer.media,promotedBuffer)
        cancelRecovery(); sequence++; val current=sequence; releasePlayer(retainUpcoming=true); loading=true; state="loading"; error=""
        waitingForConnection=false; playWhenReady=autoPlay; resumePosition=(position*1000).toLong().coerceAtLeast(0)
        preparingAt=SystemClock.elapsedRealtime(); previousAt=0; stableSince=0
        if(autoPlay) startupTiming.start(requestedAt,if(recovering) "recovery" else trigger)
        if(!recovering) recoveryAttempts=0
        val media=queue.getJSONObject(index).getString("id")
        val requestedItem = JSONObject(queue.getJSONObject(index).toString())
        if(artworkMedia!=media) clearArtwork()
        if(!recovering) item=JSONObject(requestedItem.toString()).put("artist",requestedItem.optString("author"))
        val owner=profile; val deviceId=device; val selectedQuality=NativeMusicQuality.resolve(this,quality,recovering)
        // Foreground start occurs while the user's play action is visible, before
        // asynchronous preparation and audio focus on Android 15+.
        startForeground(7312,notification()); holdPreparationLock()
        saveCarQueue(); publish()
        worker.execute {
            try {
                if(current!=sequence || Thread.currentThread().isInterrupted) { promoted?.second?.close();return@execute }
                val nativeGrant=NativeSecurity.localOwner(this) ?: throw SecurityException()
                require(nativeGrant.getString("profileId")==owner)
                LocalLibrary.playbackHistoryPaused(this, owner)
                val rejected=excluded.toMutableSet()
                val mediaOwner = nativeGrant.getString("musicOwner")
                val saved = when {
                    exactKey != null -> cacheStore.selectedMusic(mediaOwner, deviceId, media, exactKey)
                    promoted != null -> null
                    else -> try { cacheStore.completedMusic(mediaOwner, deviceId, media, excluded) { rejected.add(it) } }
                        catch (error: SecurityException) { throw error }
                        catch (_: Exception) { null }
                }
                val value=promoted?.first ?: if(saved!=null) {
                    val manifest=saved.first;val metadata=manifest.optJSONObject("metadata") ?: JSONObject()
                    JSONObject().put("deviceOwner",nativeGrant.getString("musicOwner")).put("generation","native-local").put("listening",JSONObject().put("eligible",metadata.opt("listeningEligible")==true))
                        .put("selected",JSONObject().put("itag",manifest.getString("formatId")).put("contentRevision",manifest.getString("revision")))
                        .put("item",JSONObject().put("id",media).put("title",metadata.optString("title")).put("artist",metadata.optString("channel")).put("durationSeconds",metadata.optDouble("durationSeconds",0.0)))
                } else if(localOnly) throw java.io.IOException("Saved song is unavailable while offline")
                else if (!networkAvailable) throw java.io.IOException("Waiting for connection")
                else NativeMusicApi.action(this, owner, JSONObject().put("action", "prepare").put("mediaId", media)
                    .put("deviceId", deviceId).put("quality", selectedQuality).put("purpose", "playback")
                    .put("refresh", recovering).put("item", requestedItem),
                    active = { current == sequence && !Thread.currentThread().isInterrupted && NativeSecurity.isLocalOwner(this, owner) },
                    onConnection = { preparationConnection = it; if (current != sequence) it?.disconnect() })
                val diskCache=if(saved!=null || promoted!=null || value.getJSONObject("selected").has("playbackSourceId")) null else try { cacheStore.musicCache(value.getString("deviceOwner"),deviceId,media,value.getJSONObject("selected"),JSONObject(value.getJSONObject("item").toString()).put("listeningEligible",value.optJSONObject("listening")?.opt("eligible")==true),rejected) } catch(_:Exception) { null }
                main.post {
                    if(current!=sequence) { saved?.second?.close();promoted?.second?.close();diskCache?.close(); return@post }
                    try {
                        unusableLocalKeys.addAll(rejected)
                        localSource=saved!=null || promotedBuffer?.localKey?.isNotEmpty()==true;localKey=saved?.first?.optString("key") ?: promotedBuffer?.localKey ?: ""
                        startupTiming.source(if(localSource) "local" else if(promoted!=null) "prepared" else "stream");startupTiming.stage("source-ready")
                        listeningEligible=value.optJSONObject("listening")?.opt("eligible")==true
                        selected=value.getJSONObject("selected"); item=value.getJSONObject("item"); generation=value.getString("generation"); deviceOwner=value.getString("deviceOwner")
                        // Extraction may describe the video counterpart. Keep the
                        // title the listener selected in the queue.
                        queue.getJSONObject(index).optString("title").takeIf { it.isNotBlank() }?.let { item.put("title",it) }
                        loadArtwork()
                        source=promoted?.second ?: saved?.second ?: MusicRangeSource(this,profile,device,media,selected,diskCache=diskCache)
                        (source as? MusicRangeSource)?.onDemandRead={
                            nextBuffers.values.forEach { pending ->
                                (synchronized(pending) { pending.source } as? MusicRangeSource)?.cancelPrefetch()
                            }
                        }
                        val next=MediaPlayer(); player=next
                        next.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                        next.setWakeMode(this,PowerManager.PARTIAL_WAKE_LOCK)
                        next.setVolume(volume,volume)
                        next.setDataSource(source!!)
                        next.setOnPreparedListener {
                            if(current!=sequence) return@setOnPreparedListener
                            startupTiming.stage("decoder-ready")
                            prepared=true; loading=resumePosition>0; state=if(loading) "loading" else "paused"
                            applyVolumeNormalization()
                            if(!recovering || playId.isEmpty()) { playId=java.util.UUID.randomUUID().toString(); checkpoint=0; started=System.currentTimeMillis(); played=0.0 }
                            previousAt=0; previousPosition=resumePosition; progressAt=SystemClock.elapsedRealtime()
                            fun ready(){ if(current==sequence) { next.setOnSeekCompleteListener { if(current==sequence) { saveCarQueue(); publish(true) } }; loading=false; state="paused"; if(playWhenReady && (visible || background)) play() else { releasePreparationLock(); stopForeground(false); publish() } } }
                            if(resumePosition>0) { next.setOnSeekCompleteListener { next.setOnSeekCompleteListener(null); ready() }; seek(resumePosition) } else ready()
                        }
                        next.setOnCompletionListener { if(current==sequence) {
                            val expected=maxOf(next.duration.toLong(),(item.optDouble("durationSeconds",0.0)*1000).toLong())
                            if(maxOf(next.currentPosition.toLong(), previousPosition, resumePosition) < expected-8000) failure()
                            else this@MusicPlaybackService.next(true)
                        } }
                        next.setOnErrorListener { _,_,_ -> if(current==sequence) failure((source as? MusicRangeSource)?.authorizationFailed!=true); true }
                        next.prepareAsync()
                    } catch(_:Exception){ failure() }
                }
            } catch (e: Exception) {
                promoted?.second?.close()
                main.post {
                    if (current != sequence) return@post
                    val unavailable = e is PublicMusicAgeRestricted || e is PublicMusicUnavailable
                    if (unavailable && skipUnavailableAutoplay()) return@post
                    failure(exactKey == null && e !is SecurityException && !unavailable, message = when {
                        exactKey != null -> "The selected download could not be read."
                        unavailable -> e.message
                        else -> null
                    })
                }
            }
        }
    }
    fun saveCarQueue(){
        if(profile.isEmpty() || queue.length()==0 || !CarMusicResume.enabled(this,profile)) return
        val args=if(offline) offlineArgs?.let{JSONObject(it.toString())} ?: return else JSONObject().put("items",queue).put("index",index).put("deviceId",device).put("quality",quality).put("position",position()/1000.0)
        args.put("background",true).put("paused",false).put("position",position()/1000.0)
        CarMusicResume.save(this,JSONObject().put("profileId",profile).put("offline",offline).put("args",args))
    }
    fun bluetoothDisconnected(){
        // Another headset/speaker may still be connected; do not interrupt that route.
        if(bluetooth?.hasOutput()!=true) pause()
    }
    private fun resumeCar(){
        startForeground(7312,notification())
        if(playWhenReady || carResumeTask!=null) return
        val saved=CarMusicResume.restore(this)
        if(saved==null) { if(queue.length()==0) stopPlayback(); return }
        val owner=saved.getString("profileId"); val current=sequence
        if(queue.length()==0) visible=false
        background=true
        carResumeTask=Runnable {
            carResumeTask=null
            if(current!=sequence || !CarMusicResume.enabled(this,owner) || NativeSecurity.localOwner(this)?.optString("profileId")!=owner || bluetooth?.hasOutput()!=true) { if(queue.length()==0) stopPlayback(); return@Runnable }
            try { if(saved.optBoolean("offline")) loadOffline(saved.getJSONObject("args")) else load(saved.getJSONObject("args")) }
            catch(_:Exception){stopPlayback()}
        }
        main.postDelayed(carResumeTask!!,1000)
    }
    private fun cancelRecovery(){ recoveryTask?.let { main.removeCallbacks(it) }; recoveryTask=null }
    private fun holdPreparationLock(){
        val lock=preparationLock ?: (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"glasshaven:music-prepare").apply { setReferenceCounted(false); preparationLock=this }
        lock.acquire(60000)
    }
    private fun releasePreparationLock(){ preparationLock?.let { if(it.isHeld) it.release() } }
    private fun position():Long = if(prepared) try { player?.currentPosition?.toLong() ?: resumePosition } catch(_:Exception){ resumePosition } else resumePosition
    private fun waitForConnection(){
        cancelRecovery(); loading=false; waitingForConnection=true; state="waiting"; error=""
        releasePreparationLock(); publish()
    }
    private fun handleConnectionChange(available:Boolean){
        networkAvailable=available
        if(!available) {
            if(recoveryTask!=null && playWhenReady && !offline) waitForConnection()
            return
        }
        if(artwork==null && artworkTask==null) loadArtwork()
        if(!waitingForConnection || !playWhenReady || offline || (!visible && !background) || queue.length()==0) return
        if(NativeSecurity.localOwner(this)?.optString("profileId")!=profile) { stopPlayback(); return }
        // Coalesce route/validation notifications, and let DNS/VPN settle.
        cancelRecovery()
        waitingForConnection=false; recoveryAttempts=0; loading=true; state="loading"
        preparingAt=SystemClock.elapsedRealtime(); val current=sequence
        holdPreparationLock()
        recoveryTask=Runnable { recoveryTask=null
            if(current==sequence && playWhenReady && (visible || background)) prepare(resumePosition/1000.0,true,true)
        }
        main.postDelayed(recoveryTask!!,1000); publish()
    }
    private fun failure(retryable:Boolean=true, message: String? = null){
        cancelStartupTiming("error")
        retryReason = message ?: when {
            offline || localSource -> "Saved audio could not be decoded."
            !networkAvailable -> "Network connection lost."
            !retryable -> "Audio source expired or access was refused."
            else -> "Audio stream interrupted."
        }
        retryAllowed=retryable
        if(localSource && localKey.isNotEmpty()) unusableLocalKeys.add(localKey)
        val lastPosition=position(); if(lastPosition>0 || resumePosition==0L) resumePosition=lastPosition
        previousAt=0; stableSince=0
        cancelRecovery(); sequence++; val current=sequence
        releasePlayer(); loading=false
        val canResume=retryable && !offline && !localOnly && playWhenReady && (visible || background) && queue.length()>0 && NativeSecurity.localOwner(this)?.optString("profileId")==profile
        if(canResume && !networkAvailable && !localSource) { waitForConnection(); return }
        if(canResume && recoveryAttempts<3) {
            val delay=longArrayOf(1000,3000,8000)[recoveryAttempts++]
            state="loading"; loading=true; preparingAt=SystemClock.elapsedRealtime(); error=""
            holdPreparationLock()
            recoveryTask=Runnable { recoveryTask=null; if(current==sequence && playWhenReady && (visible || background)) prepare(resumePosition/1000.0,true,true) }
            main.postDelayed(recoveryTask!!,delay)
        } else {
            error=retryReason + if (retryAllowed && !offline) " Retry to resume." else ""
            PlaybackHandoff.finishMusic()
            state="error"; waitingForConnection=false; playWhenReady=false; releasePreparationLock()
            // Removing the MediaStyle notification can send a delayed SystemUI
            // stop to the same session after the user has started another song.
            // Leave a paused control as for pause(). Explicit Stop still removes it.
            stopForeground(false)
        }
        publish()
    }
    internal fun handleAudioFocus(change:Int) {
        when(change) {
                AudioManager.AUDIOFOCUS_LOSS -> pause()
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> { resumeFocus=playWhenReady; pause(keepFocusResume=true) }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> { ducked=true; player?.setVolume(volume*.2f,volume*.2f) }
                AudioManager.AUDIOFOCUS_GAIN -> { ducked=false; player?.setVolume(volume,volume); if(resumeFocus){ resumeFocus=false; play() } }
        }
    }
    private fun abandonFocus() {
        val request = focus ?: return
        focus = null
        focusEpoch++
        (getSystemService(AUDIO_SERVICE) as AudioManager).abandonAudioFocusRequest(request)
    }

    private fun requestFocus(): Boolean {
        val manager = getSystemService(AUDIO_SERVICE) as AudioManager
        val request = focus ?: run {
            val ticket = ++focusEpoch
            AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setOnAudioFocusChangeListener({ change ->
                    // A cancelled start may have already queued a loss or gain.
                    if (ticket == focusEpoch) handleAudioFocus(change)
                }, main)
                .build().also { focus = it }
        }
        val granted = manager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (!granted) abandonFocus()
        return granted
    }
    private fun resumeOnBluetooth() {
        if(bluetoothPending || loading || player?.isPlaying==true || queue.length()==0 || (!visible && !background) || !BluetoothMusicResume.enabled(this,profile)) return
        val grant=NativeSecurity.localOwner(this) ?: return
        if(grant.optString("profileId")!=profile) return
        val owner=profile; val current=sequence
        bluetoothPending=true
        worker.execute {
            val authorized=try { NativeSecurity.checkLocal(this)?.optString("profileId")==owner } catch(_:Exception){ false }
            main.post {
                bluetoothPending=false
                if(!authorized || current!=sequence || owner!=profile || NativeSecurity.localOwner(this)?.optString("profileId")!=owner || !BluetoothMusicResume.enabled(this,owner) || bluetooth?.hasOutput()!=true || (!visible && !background)) return@post
                try { play() } catch(_:Exception){ failure() }
            }
        }
    }
    fun play(){
        if(NativeSecurity.localOwner(this)?.optString("profileId")!=profile) { stopPlayback(); return }
        if(!visible && !background) return
        if (!prepared && !loading && offline) {
            offlineArgs?.let { loadOffline(JSONObject(it.toString()).put("position", resumePosition / 1000.0)) }
            return
        }
        if (!prepared && !PlaybackHandoff.musicPending) PlaybackHandoff.beginMusic()
        playWhenReady=true
        if(!prepared) { if(!loading && !offline && queue.length()>0) { recoveryAttempts=0; prepare(resumePosition/1000.0,true,true) }; return }
        startForeground(7312,notification())
        if(requestFocus()){ MiniPlayerSelection.playMusic(profile); if(!startupTiming.active() && player?.isPlaying!=true) { startupTiming.start(kind="resume");startupTiming.source(if(localSource || offline) "local" else "stream") }; player?.start(); autoplaySkips=0; applySpeed(); if(startupTiming.active() && startupProbe==null) observeStartup(); state="playing"; previousAt=0; progressAt=SystemClock.elapsedRealtime(); releasePreparationLock(); publish() }
        else { PlaybackHandoff.finishMusic(); cancelStartupTiming();playWhenReady=false; state="paused"; releasePreparationLock(); stopForeground(false); publish() }
    }
    private fun applySpeed() {
        if (prepared && player?.isPlaying==true) runCatching {
            player?.playbackParams = (player?.playbackParams ?: PlaybackParams()).setSpeed(PlaybackPreferences.musicSpeed(this, profile))
        }
    }
    private fun applyVolumeNormalization() {
        val activePlayer = player ?: return
        if (!prepared) return
        if (!PlaybackPreferences.normalizeMusicVolume(this, profile) || item.optBoolean("isLive")) {
            releaseVolumeNormalization()
            normalizationUnavailable = false
        } else if (volumeNormalization == null && MusicVolumeNormalization.supported) {
            volumeNormalization = MusicVolumeNormalization.attach(activePlayer.audioSessionId)
            if (volumeNormalization == null && !normalizationUnavailable) {
                normalizationUnavailable = true
                android.widget.Toast.makeText(this, "Music volume normalization is unavailable on this device.", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun releaseVolumeNormalization() {
        val effect = volumeNormalization ?: return
        volumeNormalization = null
        runCatching { effect.release() }
    }
    internal fun cancelPreparation() {
        if (!playWhenReady || (!loading && !waitingForConnection)) return
        pause(handoff = true)
        if (loading && !offline) {
            sequence++
            releasePlayer()
            loading = false
            publish(true)
        }
    }

    internal fun yieldToVideo() {
        if (playWhenReady || resumeFocus) pause(handoff = true)
    }

    fun pause(keepFocusResume:Boolean=false, handoff:Boolean=false){
        if (!handoff) PlaybackHandoff.pause()
        cancelStartupTiming();clearAutoplayReplay(); carResumeTask?.let{main.removeCallbacks(it)};carResumeTask=null; waitingForConnection=false; if(!keepFocusResume) resumeFocus=false; playWhenReady=false; if(recoveryTask!=null) { cancelRecovery(); loading=false }; sample(); if(prepared) player?.pause(); if(state!="ended") state="paused"; previousAt=0; releasePreparationLock(); report("paused"); if(!resumeFocus) abandonFocus(); stopForeground(false); saveCarQueue(); publish() }
    fun seek(position:Long){ if(!prepared) return; if(state=="playing") cancelStartupTiming();sample(); previousAt=0; resumePosition=position.coerceIn(0,player!!.duration.toLong()); progressAt=SystemClock.elapsedRealtime(); if(Build.VERSION.SDK_INT>=26) player?.seekTo(resumePosition,MediaPlayer.SEEK_CLOSEST) else player?.seekTo(resumePosition.toInt()); publish(force=true) }
    private fun canUseAutoplay() = !offline && !localOnly && repeat == "off" &&
        NativeSecurity.prefs(this).getBoolean("compose-music-autoplay-$profile", false)

    internal data class AutoplaySelection(val sequence: Int, val queue: JSONArray, val index: Int,
        val unavailable: Set<String>)

    internal fun autoplaySelection() = if (canUseAutoplay() && playWhenReady && state == "playing" && index in 0 until queue.length())
        AutoplaySelection(sequence, queue, index, unavailableAutoplay.toSet()) else null

    internal fun prepareAutoplay(expected: AutoplaySelection, replay: JSONObject?): Boolean {
        if (autoplaySelection() != expected) return false
        readyAutoplay = replay
        return true
    }

    internal fun appendAutoplay(expected: AutoplaySelection, additions: List<JSONObject>): Boolean {
        if (autoplaySelection() != expected) return false
        val (items, current) = MusicAutoplay.append(queue, index, additions) ?: return false
        queue = items
        index = current
        readyAutoplay = null
        cancelBuffering(dropNext = false)
        publish()
        return true
    }

    internal fun clearAutoplayReplay() {
        readyAutoplay = null
        cancelBuffering()
    }

    private fun nextAutoplayEligibleTrack(): Int? = (index + 1 until queue.length()).firstOrNull { position ->
        val track = queue.getJSONObject(position)
        !MusicAutoplay.suggested(track) || track.getString("id") !in unavailableAutoplay
    }

    private fun skipUnavailableAutoplay(): Boolean {
        if (!canUseAutoplay() || !automaticallySelected || !playWhenReady || autoplaySkips >= 5) return false
        unavailableAutoplay.add(queue.getJSONObject(index).getString("id"))
        if (unavailableAutoplay.size > MusicAutoplay.recentLimit) unavailableAutoplay.remove(unavailableAutoplay.first())
        val target = nextAutoplayEligibleTrack() ?: return false
        autoplaySkips++
        index = target
        prepare(trigger = "automatic")
        return true
    }

    fun next(natural: Boolean) {
        if (offline) { seek(0); return }
        if (queue.length() == 0) return
        finishReport(if (natural) "completed" else "skipped")
        val upcoming = nextAutoplayEligibleTrack()
        val target = when {
            natural && repeat == "one" -> index
            upcoming != null -> upcoming
            repeat == "all" -> 0
            else -> {
                val replay = readyAutoplay?.takeIf { canUseAutoplay() && playWhenReady }
                val appended = replay?.let { MusicAutoplay.append(queue, index, listOf(it)) }
                if (appended != null) {
                    queue = appended.first
                    queue.length() - 1
                } else if (replay?.optString("id") == queue.getJSONObject(index).optString("id")) index else null
            }
        }
        if (target == null) {
            pause()
            state = "ended"
            publish()
            return
        }
        index = target
        prepare(trigger = if (natural) "automatic" else "selection")
    }
    fun previous(){ if(prepared && (player?.currentPosition ?: 0)>3000) seek(0) else if(index>0){ finishReport("skipped"); index--; prepare() } }
    fun command(args:JSONObject) {
        require(NativeSecurity.localOwner(this)?.optString("profileId")==profile)
        when(args.getString("action")) {
            "play" -> play(); "pause" -> pause(); "seek" -> seek((args.getDouble("position")*1000).toLong()); "next" -> next(false); "previous" -> previous(); "stop" -> stopPlayback()
            "speed" -> { val value=args.getDouble("value");require(value.isFinite() && value in .5..2.0);NativeSecurity.prefs(this).edit().putFloat("music-speed-$profile",value.toFloat()).apply();applySpeed();publish(true) }
            "volume" -> { volume=args.getDouble("value").toFloat().coerceIn(0f,1f);val effective=volume*if(ducked) .2f else 1f;player?.setVolume(effective,effective) }
            "quality" -> { val next=args.getString("quality"); require(next in listOf("auto","low","normal","high")); quality=next;cancelBuffering() }
            "background" -> { background=args.getBoolean("enabled"); if(!background && !visible) pause() }
            "repeat" -> { val value=args.getString("mode"); require(value in listOf("off","all","one")); repeat=value; clearAutoplayReplay(); publish() }
            "queue" -> {
                val items = args.getJSONArray("items")
                require(items.length() > 0 && args.getInt("index") == index &&
                    items.getJSONObject(index).getString("id") == queue.getJSONObject(index).getString("id"))
                val incoming = (0 until items.length()).map(items::getJSONObject)
                require(incoming.all { it.getString("id").matches(mediaIdPattern) })
                queue = MusicAutoplay.withOccurrences(items)
                clearAutoplayReplay()
                publish()
            }
        }
    }
    fun visibility(value:Boolean){ visible=value; scheduleTick(); if(!value && !background) pause() else if(value) { likeRefreshAt=0; publish(force=true) } }
    private fun sample(){
        if(!prepared || player?.isPlaying!=true){ previousAt=0; return }
        val now=SystemClock.elapsedRealtime(); val position=player!!.currentPosition.toLong()
        if(previousAt>0){ val wall=(now-previousAt)/1000.0; val progress=(position-previousPosition)/1000.0; if(wall in 0.0..3.0 && progress>0 && progress<=wall+0.75) played+=minOf(wall,progress) }
        if(position!=previousPosition) { resumePosition=position; progressAt=now; if(stableSince==0L) stableSince=now; if(now-stableSince>=30000) recoveryAttempts=0 }
        previousAt=now; previousPosition=position
    }
    private fun report(outcome:String){
        if(playId.isEmpty() || deviceOwner.isEmpty() || LocalLibrary.playbackHistoryPaused(this, profile)) return
        val record=JSONObject().put("action","listening").put("deviceOwner",deviceOwner).put("deviceId",device).put("playId",playId)
            .put("checkpoint",++checkpoint).put("mediaId",item.optString("id")).put("startedAt",started/1000.0).put("lastObservedAt",System.currentTimeMillis()/1000.0)
            .put("playedSeconds",played).put("positionSeconds",position()/1000.0).put("outcome",outcome).put("source",if(offline || localSource) "offline" else "online")
            .put("item", JSONObject(item.toString()).put("type", "song"))
            .put("durationSeconds", item.optDouble("durationSeconds", 0.0))
            .put("completed", outcome == "completed")
        val owner=profile
        try { outbox.save(owner,record) } catch(_:Exception) { error="Listening history could not be saved. Check device storage before continuing."; pauseForOutbox() }
        if(!flushing) {
            flushing=true
            maintenance.execute { try { outbox.flush() } finally { main.post { flushing=false } } }
        }

    }
    private fun pauseForOutbox(){ if(prepared) player?.pause(); state="paused"; previousAt=0 }
    /** Explicit history deletion suppresses this in-flight play, without restarting audio. */
    fun discardCurrentListening(owner:String) { if(profile==owner) { playId=""; played=0.0; previousAt=0 } }
    private fun finishReport(outcome:String){ sample(); report(outcome); playId="" }
    private val playbackTick = Runnable { tickScheduled=false; tick() }
    private var tickScheduled=false
    private fun scheduleTick() {
        val delay=MusicBatteryPolicy.tickMillis(visible, playWhenReady, loading, waitingForConnection)
        if(delay==null) { main.removeCallbacks(playbackTick); tickScheduled=false; return }
        if(!tickScheduled) { tickScheduled=true; main.postDelayed(playbackTick,delay) }
    }
    private fun tick(){
        if(instance!==this) return
        if(profile.isNotEmpty() && !NativeSecurity.isLocalOwner(this, profile)){ stopPlayback(); return }
        sample()
        bufferAhead()
        val now=SystemClock.elapsedRealtime()
        if (playWhenReady && !offline) {
            if (loading && now - preparingAt > 45_000) failure(message = "Audio preparation timed out.")
            else if (prepared && state == "playing" && now - progressAt > 25_000) failure(message = "Audio position stopped advancing.")
        }
        if(playWhenReady && !waitingForConnection && now-lastAuthorization>=60000){ lastAuthorization=now
            if(!checkingAuthorization) {
                checkingAuthorization=true; val owner=profile; val current=sequence
                maintenance.execute { try { if(NativeSecurity.checkLocal(this)?.optString("profileId")!=owner) throw SecurityException() }
                    catch(_:SecurityException){ main.post { if(current==sequence && owner==profile) stopPlayback() } } catch(_:Exception){}
                    finally { main.post { checkingAuthorization=false } } }
            }
        }
        if(prepared && player?.isPlaying==true && now-lastReport>=if(visible) 15000 else 60000){ lastReport=now; report("playing") }
        if(playWhenReady && now-lastCarSave>=30000) { lastCarSave=now; saveCarQueue() }
        publish()
    }
    /** Local optional visualizer attaches to this engine only; never exposes an unowned session. */
    fun visibleArtwork(owner:String,media:String):android.graphics.Bitmap? = artwork.takeIf { owner == profile && media == artworkMedia }

    fun snapshot():JSONObject = JSONObject().put("profileId",profile).put("items",queue).put("index",index).put("repeat",repeat).put("item",item)
        .put("likeRevision",likeRevision).put("speed",PlaybackPreferences.musicSpeed(this,profile))
        .put("retryReason", retryReason).put("recoveryAttempts", recoveryAttempts)
        .put("canRetry",state=="error" && retryAllowed && !offline && queue.length()>0)
        .put("state",state).put("playWhenReady",playWhenReady).put("error",error).put("position",position()/1000.0)
        .put("duration",if(prepared) (player?.duration ?: 0)/1000.0 else item.optDouble("durationSeconds",0.0)).put("background",background).put("localOnly",localOnly)
        .put("owner",JSONObject().put("profileId",deviceOwner).put("deviceId",device).put("gatewayGeneration",generation).put("mediaId",item.optString("id")).put("formatId",selected.optString("itag")).put("contentRevision",selected.optString("contentRevision")).put("purpose",if(offline || localSource) "offline" else "playback"))
    private fun publish(force:Boolean=false){
        scheduleTick()
        refreshLike()
        val playing=prepared && player?.isPlaying==true
        val sessionKey="$state:$playing:$loading:$liked:${likeAvailable()}:$likeAction:${item.optString("id")}:${item.optString("title")}:${item.optString("artist")}:${if(prepared) player!!.duration else 0}"
        val changed=force || publishedSession!=sessionKey
        if(changed) {
        publishedSession=sessionKey
        session.setPlaybackState(PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_STOP)
            .apply { if(likeAvailable()) addCustomAction(likeAction,if(liked==true) "Remove from Liked songs" else "Like song",if(liked==true) R.drawable.ic_music_heart else R.drawable.ic_music_heart_outline) }
            .setState(if(playing) PlaybackState.STATE_PLAYING else if(loading || waitingForConnection) PlaybackState.STATE_BUFFERING else PlaybackState.STATE_PAUSED,position(),if(playing) PlaybackPreferences.musicSpeed(this,profile) else 0f).build())
        session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE,item.optString("title","Anthology Music")).putString(MediaMetadata.METADATA_KEY_ARTIST,item.optString("artist")).putLong(MediaMetadata.METADATA_KEY_DURATION,if(prepared) player!!.duration.toLong() else 0)
            .putString(MediaMetadata.METADATA_KEY_ALBUM,item.optString("album"))
            .apply { artwork?.let { putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART,it); putBitmap(MediaMetadata.METADATA_KEY_ART,it); putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON,it) } }.build())
        if(prepared || loading || waitingForConnection || state == "error") (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(7312,notification())
        }
        // Android owns playback while hidden; do not wake WebView to redraw it.
        if(visible) observer?.invoke(snapshot())
        // The standalone native coordinator needs queue progress while hidden.
        // This callback never dispatches to WebView and retains the existing tick cadence.
        nativeObserver?.invoke(snapshot())
    }
    private fun musicActivity():PendingIntent = PendingIntent.getActivity(
        this,7312,Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT).setAction("com.vysp3r.anthology.OPEN_MUSIC"),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun notification():Notification {
        val manager=getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if(Build.VERSION.SDK_INT>=26) manager.createNotificationChannel(NotificationChannel("music","Music playback",NotificationManager.IMPORTANCE_LOW))
        fun action(name:String)=PendingIntent.getService(this,name.hashCode(),Intent(this,MusicPlaybackService::class.java).setAction(name),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val open=musicActivity()
        val b=if(Build.VERSION.SDK_INT>=26) Notification.Builder(this,"music") else Notification.Builder(this)
        return b.setSmallIcon(android.R.drawable.ic_media_play).setContentTitle("Anthology Music").setContentText(when {
                waitingForConnection -> "Waiting for connection · will resume automatically"
                state == "error" -> "Playback stopped · open Music for details"
                else -> "Music playback"
            })
            .setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(open).setLargeIcon(artwork)
            .addAction(android.R.drawable.ic_media_previous,"Previous",action("previous"))
            .addAction(if(playWhenReady) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,"Play / pause",action(if(playWhenReady) "pause" else "play"))
            .addAction(android.R.drawable.ic_media_next,"Next",action("next"))
            .apply { if(likeAvailable()) addAction(if(liked==true) R.drawable.ic_music_heart else R.drawable.ic_music_heart_outline,if(liked==true) "Remove from Liked songs" else "Like song",action(likeAction)) }
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0,1,2)).build()
    }
    private fun releasePlayer(retainUpcoming:Boolean=false){ preparationConnection?.disconnect();preparationConnection=null;cancelStartupTiming();cancelBuffering(dropNext=!retainUpcoming);prepared=false;listeningEligible=false; releasePreparationLock(); releaseVolumeNormalization(); source?.close(); player?.setOnPreparedListener(null); player?.setOnErrorListener(null); player?.setOnCompletionListener(null); player?.setOnSeekCompleteListener(null); player?.release(); player=null; source=null }
    fun stopPlayback(){ PlaybackHandoff.pause(); clearArtwork();saveCarQueue();carResumeTask?.let{main.removeCallbacks(it)};carResumeTask=null; waitingForConnection=false; cancelRecovery(); playWhenReady=false; loading=false; sequence++; finishReport("stopped"); releasePlayer(); state="stopped"; queue=JSONArray(); stopForeground(true); publish(); stopSelf() }
    override fun onTaskRemoved(rootIntent:Intent?){ if(!background) stopPlayback() }
    override fun onDestroy(){ NativeSecurity.prefs(this).unregisterOnSharedPreferenceChangeListener(ownerChanges); clearArtwork(); connectivity?.close(); connectivity=null; bluetooth?.close(); bluetooth=null; sequence++; finishReport("stopped"); releasePlayer(); worker.shutdownNow(); buffering.shutdownNow(); maintenance.shutdown(); abandonFocus(); session.release(); unregisterReceiver(noisy); main.removeCallbacksAndMessages(null); instance=null; super.onDestroy() }
    companion object { var instance:MusicPlaybackService?=null; var observer:((JSONObject)->Unit)?=null; var nativeObserver:((JSONObject)->Unit)?=null }
}
