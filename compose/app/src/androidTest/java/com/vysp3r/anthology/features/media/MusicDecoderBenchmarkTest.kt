package com.vysp3r.anthology.features.media

import android.media.MediaDataSource
import android.media.MediaPlayer
import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.MusicRangeSource
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** Real codecs and managed device storage (new plaintext entries), controlled transport. Never contacts production. */
@UnstableApi
class MusicDecoderBenchmarkTest {
    private val instrumentation get()=InstrumentationRegistry.getInstrumentation()
    private fun main(block:()->Unit)=instrumentation.runOnMainSync(block)
    private class Transport(private val bytes:ByteArray,private val cached:Boolean):HttpsURLConnection(URL("https://home.vysp3r.com")) {
        @Volatile private var stopped=false
        private fun start()=getRequestProperty("Range").substringAfter("bytes=").substringBefore('-').toInt()
        private fun end()=getRequestProperty("Range").substringAfter('-').toInt()
        override fun connect() {}
        override fun disconnect() { stopped=true }
        override fun usingProxy()=false
        override fun getResponseCode():Int { SystemClock.sleep(if(cached) 20 else 40);return 206 }
        override fun getHeaderField(name:String)=if(name=="Content-Range") "bytes ${start()}-${end()}/${bytes.size}" else null
        override fun getInputStream():InputStream = object:ByteArrayInputStream(bytes,start(),end()-start()+1) {
            override fun read(b:ByteArray,off:Int,len:Int):Int {
                if(stopped) throw java.io.InterruptedIOException()
                val n=super.read(b,off,minOf(len,16384))
                if(n>0) SystemClock.sleep((n*1000L/(if(cached) 2097152 else 262144)).coerceAtLeast(1))
                return n
            }
        }
        override fun getCipherSuite()="fixture"
        override fun getLocalCertificates():Array<java.security.cert.Certificate>?=null
        override fun getServerCertificates():Array<java.security.cert.Certificate> = emptyArray()
    }
    /** Both players read exactly the same validated range/managed source. */
    private class SourceAdapter(private val source:MediaDataSource):BaseDataSource(false) {
        private var position=0L
        private var remaining=0L
        override fun open(dataSpec:DataSpec):Long {
            transferInitializing(dataSpec);position=dataSpec.position
            remaining=if(dataSpec.length==C.LENGTH_UNSET.toLong()) source.size-position else minOf(dataSpec.length,source.size-position)
            transferStarted(dataSpec);return remaining
        }
        override fun read(buffer:ByteArray,offset:Int,length:Int):Int {
            if(length==0) return 0
            if(remaining<=0) return C.RESULT_END_OF_INPUT
            val count=source.readAt(position,buffer,offset,minOf(length.toLong(),remaining).toInt())
            if(count>0) {position+=count;remaining-=count;bytesTransferred(count)}
            return count
        }
        override fun getUri():Uri=Uri.parse("https://fixture.invalid/music")
        override fun close() { transferEnded() }
    }
    @Test fun compareCodecsCachesAndPlayers() = OfflineDecoderTest().fixture { context,store,profile,device ->
        val codecs=listOf("aac","opus")
        val modes=listOf("cold","server-cache-model","device-cache","prepared")
        val fixtures=codecs.associateWith { codec -> instrumentation.context.assets.open("media/startup-$codec.${if(codec=="aac") "m4a" else "webm"}").use { it.readBytes() } }
        val keys=codecs.associateWith { codec ->
            val bytes=fixtures.getValue(codec);val id=if(codec=="aac") "BENCHAAC001" else "BENCHOPUS01";val format=if(codec=="aac") "140" else "251";val key="$profile|$device|$id|$format|benchmark-v1"
            val args=JSONObject().put("profileId",profile).put("deviceId",device).put("key",key)
            val manifest=JSONObject().put("mediaId",id).put("formatId",format).put("revision","benchmark-v1")
                .put("kind","audio").put("mimeType",if(codec=="aac") "audio/mp4" else "audio/webm")
                .put("expectedBytes",bytes.size).put("chunkSize",262144)
                .put("metadata",JSONObject().put("title","Synthetic decoder benchmark").put("durationSeconds",120))
            store.operation("begin",JSONObject(args.toString()).put("manifest",manifest))
            var offset=0
            while(offset<bytes.size) {store.putJobChunk(args,offset/262144,bytes.copyOfRange(offset,minOf(offset+262144,bytes.size)));offset+=262144}
            store.operation("complete",args);key
        }
        // Twenty samples per cell: report median and nearest-rank p95. Rotate
        // modes and players to spread cold initialization across the comparison.
        val repeats=InstrumentationRegistry.getArguments().getString("benchmarkRepeats")?.toIntOrNull()?.coerceIn(1,20) ?: 20
        repeat(repeats) { repetition -> for(codec in codecs) for(mode in modes.let { it.drop(repetition%4)+it.take(repetition%4) }) {
            for(engine in if(repetition%2==0) listOf("platform","media3") else listOf("media3","platform")) {
                val bytes=fixtures.getValue(codec);var requests=0
                val range=if(mode=="device-cache") null else MusicRangeSource(context,profile,device,"BENCHMARK01",
                    JSONObject().put("handle","A".repeat(32)).put("itag",140).put("contentRevision","benchmark-v1").put("contentLength",bytes.size),
                    {requests++;Transport(bytes,mode=="server-cache-model")})
                if(mode=="prepared") range!!.bufferRemaining(maxChunks=2,openingOnly=true) {true}
                val preparedRequests=requests
                val started=SystemClock.elapsedRealtime()
                val source=range ?: store.offline(JSONObject().put("profileId",profile).put("deviceId",device).put("key",keys.getValue(codec))).second
                var platform:MediaPlayer?=null;var media3:ExoPlayer?=null;var error="";var readyAt=0L
                try {
                    main {
                        if(engine=="platform") platform=MediaPlayer().apply {
                            setVolume(0f,0f);setDataSource(source)
                            setOnErrorListener { _,what,extra -> error="platform:$what:$extra";true }
                            setOnPreparedListener {readyAt=SystemClock.elapsedRealtime();start()}
                            prepareAsync()
                        } else media3=ExoPlayer.Builder(context)
                            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(15000,30000,500,1000).build())
                            .build().apply {
                                volume=0f
                                addListener(object:Player.Listener {
                                    override fun onPlayerError(value:PlaybackException) {error="media3:${value.errorCode}"}
                                    override fun onPlaybackStateChanged(state:Int) {if(state==Player.STATE_READY && readyAt==0L) readyAt=SystemClock.elapsedRealtime()}
                                })
                                setMediaSource(ProgressiveMediaSource.Factory(DataSource.Factory {SourceAdapter(source)})
                                    .createMediaSource(MediaItem.fromUri("https://fixture.invalid/music.${if(codec=="aac") "m4a" else "webm"}")))
                                playWhenReady=true;prepare()
                            }
                    }
                    fun awaitProgress(after:Long):Long {
                        val deadline=SystemClock.elapsedRealtime()+20000
                        while(SystemClock.elapsedRealtime()<deadline) {
                            var advanced=false
                            main {
                                assertEquals("$engine $codec $mode decoder error","",error)
                                advanced=if(platform!=null) platform!!.isPlaying && platform!!.currentPosition>after else media3!!.isPlaying && media3!!.currentPosition>after
                            }
                            if(advanced) return SystemClock.elapsedRealtime()
                            SystemClock.sleep(20)
                        }
                        throw AssertionError("$engine $codec $mode progress stalled")
                    }
                    val first=awaitProgress(0)-started
                    var seek=-1L
                    if(repetition==0) {
                        val seeking=SystemClock.elapsedRealtime()
                        main {if(platform!=null) platform!!.seekTo(60000,MediaPlayer.SEEK_CLOSEST) else media3!!.seekTo(60000)}
                        seek=awaitProgress(60200)-seeking
                    }
                    println("MUSIC_CODEC_BENCHMARK engine=$engine codec=$codec mode=$mode repeat=$repetition firstProgressMs=$first readyMs=${readyAt-started} seekMs=$seek requests=${requests-preparedRequests}")
                } finally {main {platform?.release();media3?.release()};source.close()}
            }
        } }
    }
}
