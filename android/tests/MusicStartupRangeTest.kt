package com.vysp3r.anthology

import android.media.MediaPlayer
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

class MusicStartupRangeTest {
    private val instrumentation get()=InstrumentationRegistry.getInstrumentation()
    private val context get()=instrumentation.targetContext
    private fun selected(length:Int)=JSONObject().put("handle","A".repeat(32)).put("itag",140).put("contentRevision","exact").put("contentLength",length)
    private class RangeConnection(private val bytes:ByteArray,private val delay:Boolean,private val ranges:MutableList<String>):HttpsURLConnection(URL("https://home.vysp3r.com")) {
        private fun start()=getRequestProperty("Range").substringAfter("bytes=").substringBefore('-').toInt()
        private fun end()=getRequestProperty("Range").substringAfter('-').toInt()
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy()=false
        override fun getResponseCode():Int { if(delay) SystemClock.sleep(20);return 206 }
        override fun getHeaderField(name:String)=if(name=="Content-Range") "bytes ${start()}-${end()}/${bytes.size}" else null
        override fun getInputStream():InputStream {
            synchronized(ranges) { ranges.add(getRequestProperty("Range")) }
            return object:ByteArrayInputStream(bytes,start(),end()-start()+1) {
                override fun read(b:ByteArray,off:Int,len:Int):Int {
                    val n=super.read(b,off,minOf(len,4096))
                    if(delay && n>0) SystemClock.sleep((n*1000L/131072).coerceAtLeast(1)) // 128 KiB/s
                    return n
                }
            }
        }
        override fun getCipherSuite()="fixture"
        override fun getLocalCertificates():Array<java.security.cert.Certificate>?=null
        override fun getServerCertificates():Array<java.security.cert.Certificate> = emptyArray()
    }
    @Test fun prefixRemainsMemoryOnlyAndCompletionFetchesOnlyTheRemainder() {
        val bytes=ByteArray(300000) { (it%251).toByte() };val ranges=mutableListOf<String>();val writes=mutableListOf<ByteArray>()
        val disk=object:MusicRangeCache {
            override fun read(position:Long):ByteArray?=null
            override fun write(position:Long,bytes:ByteArray) { assertEquals(0L,position);writes.add(bytes) }
            override fun close() {}
        }
        val source=MusicRangeSource(context,"owner","device","ABCDEFGHIJK",selected(bytes.size),{RangeConnection(bytes,false,ranges)},diskCache=disk,startupRangeBytes=32768)
        try {
            val first=ByteArray(65536)
            assertEquals(32768,source.readAt(0,first,0,first.size))
            assertTrue(writes.isEmpty());assertFalse(source.fullyBuffered())
            assertEquals(8,source.readAt(8,ByteArray(8),0,8));assertEquals(1,ranges.size)
            val rest=ByteArray(32);assertEquals(32,source.readAt(32768,rest,0,32))
            assertArrayEquals(bytes.copyOfRange(32768,32800),rest)
            assertEquals(listOf("bytes=0-32767","bytes=32768-262143"),ranges)
            assertEquals(1,writes.size);assertArrayEquals(bytes.copyOfRange(0,262144),writes.single())
        } finally { source.close() }
    }
    private fun wav():ByteArray {
        val count=44100*12;val dataSize=count*2
        return ByteBuffer.allocate(44+dataSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray());putInt(36+dataSize);put("WAVEfmt ".toByteArray());putInt(16)
            putShort(1);putShort(1);putInt(44100);putInt(88200);putShort(2);putShort(16)
            put("data".toByteArray());putInt(dataSize)
            repeat(count) { putShort((kotlin.math.sin(it*2*Math.PI*440/44100)*1000).toInt().toShort()) }
        }.array()
    }
    @Test fun realDecoderStartupAndSeekingUnderControlledTransport() {
        val bytes=wav()
        // Rotate order between repeats so cold decoder setup cannot always favor
        // one range size. Measurements are synthetic transport, not WAN results.
        for(repeat in 0..2) for(size in listOf(262144,32768,65536).let { it.drop(repeat)+it.take(repeat) }) {
            val ranges=mutableListOf<String>();var written=0
            val disk=object:MusicRangeCache {
                override fun read(position:Long):ByteArray?=null
                override fun write(position:Long,data:ByteArray) { assertEquals(minOf(262144,bytes.size-position.toInt()),data.size);written++ }
                override fun close() {}
            }
            val source=MusicRangeSource(context,"owner","device","ABCDEFGHIJK",selected(bytes.size),{RangeConnection(bytes,true,ranges)},diskCache=disk,startupRangeBytes=size)
            val ready=CountDownLatch(1);var player:MediaPlayer?=null;var error=false
            val started=SystemClock.elapsedRealtime()
            try {
                instrumentation.runOnMainSync {
                    player=MediaPlayer().apply {
                        setVolume(0f,0f);setDataSource(source)
                        setOnErrorListener { _,_,_ -> error=true;ready.countDown();true }
                        setOnPreparedListener { ready.countDown();start() }
                        prepareAsync()
                    }
                }
                assertTrue("Decoder preparation deadline",ready.await(20,TimeUnit.SECONDS));assertFalse(error)
                fun awaitProgress(after:Int):Long {
                    val deadline=SystemClock.elapsedRealtime()+15000
                    while(SystemClock.elapsedRealtime()<deadline) {
                        var progress=false
                        instrumentation.runOnMainSync { progress=player!!.isPlaying && player!!.currentPosition>after }
                        if(progress) return SystemClock.elapsedRealtime()
                        assertFalse(error);SystemClock.sleep(20)
                    }
                    throw AssertionError("Decoder progress stalled")
                }
                val first=awaitProgress(0)-started
                awaitProgress(1500)
                val sought=SystemClock.elapsedRealtime()
                instrumentation.runOnMainSync { player!!.seekTo(6000,MediaPlayer.SEEK_CLOSEST) }
                val seek=awaitProgress(6200)-sought
                println("MUSIC_STARTUP_BENCHMARK rangeBytes=$size repeat=$repeat firstProgressMs=$first seekMs=$seek requests=${ranges.size} completeCacheWrites=$written")
                assertFalse(error)
            } finally { instrumentation.runOnMainSync { player?.release() };source.close() }
        }
    }
}
