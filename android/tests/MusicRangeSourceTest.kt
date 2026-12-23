package com.vysp3r.anthology

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.net.URL
import java.io.ByteArrayInputStream
import java.io.IOException
import javax.net.ssl.HttpsURLConnection

@RunWith(AndroidJUnit4::class)
class MusicRangeSourceTest {
    @Test fun cancelledSpeculativeRenewalKeepsItsLaneAndLeavesDemandPlaybackUsable() {
        lateinit var source:MusicRangeSource
        var connections=0;var renewals=0
        source=MusicRangeSource(context,"owner","device","ABCDEFGHIJK",selected(),{
            if(++connections==1) Response(status=410) else Response()
        },renew={ body ->
            renewals++;assertTrue(body.getBoolean("background"));source.cancelPrefetch()
            JSONObject().put("selected",selected())
        },backoff={fail("Cancelled renewal was retried")})
        try {
            try {source.bufferRemaining {true};fail("Cancelled prefetch completed")} catch(_:IOException) {}
            assertEquals(1,renewals);assertEquals(1,connections)
            assertEquals(8,source.readAt(0,ByteArray(8),0,8));assertEquals(2,connections)
            assertFalse(source.authorizationFailed)
        } finally {source.close()}
    }
    @Test fun openingPrefetchStaysBoundedAcrossRepeatedScheduling() {
        val length=8*262144;var calls=0
        val source=MusicRangeSource(context,"owner","device","ABCDEFGHIJK",selected().put("contentLength",length),{
            calls++
            object:Response(body=ByteArray(262144)) {
                override fun getHeaderField(name:String)="${getRequestProperty("Range").replace("="," ")}/$length"
            }
        })
        try {
            repeat(3) { source.bufferRemaining(maxChunks=2,openingOnly=true) { true } }
            assertEquals(2,calls);assertTrue(source.openingBuffered());assertFalse(source.fullyBuffered())
            assertFalse(source.hasPreloadReserve(120000))
            source.bufferRemaining(maxChunks=2) { true }
            assertTrue(source.hasPreloadReserve(120000));assertFalse(source.fullyBuffered())
            source.readAt(262144,ByteArray(8),0,8)
            assertFalse(source.hasPreloadReserve(120000))
        } finally { source.close() }
    }
    @Test fun demandReadInterruptsBlockedPrefetchWithoutRetryingOrPoisoningSource() {
        val entered=java.util.concurrent.CountDownLatch(1);val disconnected=java.util.concurrent.CountDownLatch(1)
        val calls=java.util.concurrent.atomic.AtomicInteger();val writes=java.util.concurrent.atomic.AtomicInteger()
        val disk=object:MusicRangeCache {
            override fun read(position:Long):ByteArray?=null
            override fun write(position:Long,bytes:ByteArray) { writes.incrementAndGet() }
            override fun close() {}
        }
        val source=MusicRangeSource(context,"owner","device","ABCDEFGHIJK",selected(),{
            if(calls.incrementAndGet()==1) object:Response() {
                override fun getInputStream():java.io.InputStream {
                    entered.countDown();check(disconnected.await(3,java.util.concurrent.TimeUnit.SECONDS));throw IOException("Cancelled fixture")
                }
                override fun disconnect() { super.disconnect();disconnected.countDown() }
            } else Response()
        },backoff={fail("Cancelled prefetch retried")},diskCache=disk)
        val pool=java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val prefetch=pool.submit { try {source.bufferRemaining {true}} catch(_:java.io.InterruptedIOException) {} catch(_:IOException) {} }
            assertTrue(entered.await(3,java.util.concurrent.TimeUnit.SECONDS))
            val read=pool.submit<Int> {source.readAt(0,ByteArray(8),0,8)}
            assertEquals(8,read.get(2,java.util.concurrent.TimeUnit.SECONDS).toInt())
            prefetch.get(2,java.util.concurrent.TimeUnit.SECONDS)
            assertEquals(2,calls.get());assertEquals(1,writes.get());assertFalse(source.authorizationFailed)
        } finally { source.close();pool.shutdownNow() }
    }
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private fun selected(handle:String="A".repeat(32))=JSONObject().put("handle",handle).put("itag",140).put("contentRevision","exact").put("contentLength",8)
    private open class Response(val status:Int=206,val body:ByteArray=byteArrayOf(1,2,3,4,5,6,7,8),val range:String="bytes 0-7/8"):HttpsURLConnection(URL("https://home.vysp3r.com")) {
        var disconnected=false
        override fun connect() {}
        override fun disconnect(){ disconnected=true }
        override fun usingProxy()=false
        override fun getResponseCode()=status
        override fun getHeaderField(name:String)=if(name=="Content-Range") range else null
        override fun getInputStream():java.io.InputStream=ByteArrayInputStream(body)
        override fun getCipherSuite()="test"
        override fun getLocalCertificates():Array<java.security.cert.Certificate>?=null
        override fun getServerCertificates():Array<java.security.cert.Certificate> = emptyArray()
    }
    @Test fun truncatedReadRetriesAtomicallyAndCachesOnlyCompleteBytes() {
        val responses=java.util.ArrayDeque(listOf(Response(body=byteArrayOf(99)),Response()))
        val waits=mutableListOf<Long>();var calls=0
        val source=MusicRangeSource(context,"owner","device","ABCDEFGHIJK",selected(),{calls++;responses.removeFirst()}, {throw AssertionError("No renewal for a short read")},{waits.add(it)})
        val bytes=ByteArray(8)
        assertEquals(8,source.readAt(0,bytes,0,8));assertArrayEquals(byteArrayOf(1,2,3,4,5,6,7,8),bytes)
        assertEquals(4,source.readAt(4,bytes,0,4));assertEquals(2,calls);assertEquals(listOf(500L),waits)
        assertEquals(0,source.readAt(0,bytes,0,0));source.close();assertEquals(-1,source.readAt(0,bytes,0,8))
    }
    @Test fun overloadDoesNotRenewAndPersistentOutageIsBounded() {
        var calls=0;var waits=0
        val source=MusicRangeSource(context,"owner","device","ABCDEFGHIJK",selected(),{calls++;Response(429)}, {throw AssertionError("Overload must not extract again")},{waits++})
        try { source.readAt(0,ByteArray(8),0,8);fail("Outage accepted") } catch(_:IOException){}
        assertEquals(3,calls);assertEquals(2,waits)
    }
    @Test fun staleHandleRenewsExactBytesOnceAndRejectsChangedRevision() {
        for(changed in listOf(false,true)) {
            var calls=0;var renewals=0
            val source=MusicRangeSource(context,"owner","device","ABCDEFGHIJK",selected(),{calls++;if(calls==1) Response(410) else Response()}, {request ->
                renewals++;assertEquals(140,request.getInt("itag"));assertEquals(8,request.getInt("expectedBytes"));assertEquals("exact",request.getString("revision"))
                JSONObject().put("selected",selected("B".repeat(32)).put("contentRevision",if(changed) "changed" else "exact"))
            },{})
            if(changed) { try { source.readAt(0,ByteArray(8),0,8);fail("Revision change accepted") } catch(_:IllegalArgumentException){} }
            else assertEquals(8,source.readAt(0,ByteArray(8),0,8))
            assertEquals(1,renewals);assertEquals(if(changed) 1 else 2,calls)
        }
    }
    @Test fun expiredPublicUrlsRenewWithoutRevokingLocalAccess() {
        for (status in listOf(401,403)) {
            var calls=0;var renewals=0
            val source=MusicRangeSource(context,"owner","device","ABCDEFGHIJK",selected(),{
                calls++;if(calls==1) Response(status) else Response()
            },{request ->
                renewals++;assertEquals(140,request.getInt("itag"));assertEquals("exact",request.getString("revision"))
                JSONObject().put("selected",selected("B".repeat(32)))
            },{})
            try {
                assertEquals(8,source.readAt(0,ByteArray(8),0,8))
                assertFalse(source.authorizationFailed);assertEquals(1,renewals);assertEquals(2,calls)
            } finally { source.close() }
        }
    }
    @Test fun followsAllowlistedRedirectWithTheExactRequestedRange() {
        val target = "https://r2.googlevideo.com/videoplayback?fixture=1"
        val first = object : Response(302) {
            override fun getHeaderField(name: String): String? = if (name == "Location") target else null
        }
        val second = Response()
        val paths = mutableListOf<String>()
        val source = MusicRangeSource(context, "owner", "device", "ABCDEFGHIJK", selected(), {
            paths += it
            if (paths.size == 1) first else second
        }, renew = { error("Redirects do not require extraction") }, backoff = { error("Redirects do not consume retry budget") })
        try {
            val output = ByteArray(8)
            assertEquals(8, source.readAt(0, output, 0, 8))
            assertArrayEquals(second.body, output)
            assertEquals(listOf("music-media/${"A".repeat(32)}/device", target), paths)
            assertEquals("bytes=0-7", first.getRequestProperty("Range"))
            assertEquals("bytes=0-7", second.getRequestProperty("Range"))
            assertTrue(first.disconnected && second.disconnected)
        } finally { source.close() }
    }

    @Test fun rejectsMediaRedirectOutsideThePublicCdn() {
        var attempts = 0
        val source = MusicRangeSource(context, "owner", "device", "ABCDEFGHIJK", selected(), {
            attempts++
            object : Response(302) {
                override fun getHeaderField(name: String): String? = if (name == "Location") "https://example.com/track" else null
            }
        }, renew = { error("Rejected redirects must not renew") }, backoff = { error("Rejected redirects must not retry") })
        try {
            try { source.readAt(0, ByteArray(8), 0, 8); fail("Unapproved redirect was followed") }
            catch (_: IllegalStateException) { assertEquals(1, attempts) }
        } finally { source.close() }
    }

    @Test fun localOwnershipFailureNeverRetriesOrRenews() {
        var calls=0
        val source=MusicRangeSource(context,"owner","device","ABCDEFGHIJK",selected(),{
            calls++;throw SecurityException("Local library changed")
        },{throw AssertionError("No renewal for a changed owner")},{throw AssertionError("No retry for a changed owner")})
        try {
            try { source.readAt(0,ByteArray(8),0,8);fail("Ownership failure ignored") } catch(_:SecurityException){}
            assertTrue(source.authorizationFailed);assertEquals(1,calls)
        } finally { source.close() }
    }
    @Test fun listeningCacheReusesExactBytesWithoutNetworkAndIgnoresStorageFailure() {
        var writes=0;var closes=0
        val disk=object:MusicRangeCache {
            override fun read(position:Long):ByteArray?=byteArrayOf(1,2,3,4,5,6,7,8)
            override fun write(position:Long,bytes:ByteArray){writes++}
            override fun close(){closes++}
        }
        val source=MusicRangeSource(context,"owner","device","ABCDEFGHIJK",selected(),{throw AssertionError("Cached read fetched network")},diskCache=disk)
        val bytes=ByteArray(4);assertEquals(4,source.readAt(4,bytes,0,4));assertArrayEquals(byteArrayOf(5,6,7,8),bytes)
        source.close();assertEquals(0,writes);assertEquals(1,closes)
        val broken=object:MusicRangeCache {
            override fun read(position:Long):ByteArray? {throw IOException("Unavailable card")}
            override fun write(position:Long,bytes:ByteArray){throw IOException("Full disk")}
            override fun close(){}
        }
        val fallback=MusicRangeSource(context,"owner","device","ABCDEFGHIJK",selected(),{Response()},diskCache=broken)
        assertEquals(4,fallback.readAt(4,bytes,0,4));assertArrayEquals(byteArrayOf(5,6,7,8),bytes);fallback.close()
    }

    @Test fun readAheadFetchesWholeSongOnceAndPlaysDuringOutage() {
        val size=262144;val length=size*2+17;var calls=0;var online=true
        val ranges=mutableListOf<String>()
        val source=MusicRangeSource(context,"owner","device","ABCDEFGHIJK",selected().put("contentLength",length),{
            check(online);calls++
            object:HttpsURLConnection(URL("https://home.vysp3r.com")) {
                override fun connect(){};override fun disconnect(){};override fun usingProxy()=false
                override fun getResponseCode()=206
                private fun start()=getRequestProperty("Range").substringAfter("bytes=").substringBefore("-").toInt()
                private fun end()=getRequestProperty("Range").substringAfter("-").toInt()
                override fun getHeaderField(name:String)="bytes ${start()}-${end()}/$length"
                override fun getInputStream():java.io.InputStream { ranges.add(getRequestProperty("Range"));return ByteArrayInputStream(ByteArray(end()-start()+1){((start()+it)%251).toByte()}) }
                override fun getCipherSuite()="test";override fun getLocalCertificates():Array<java.security.cert.Certificate>?=null
                override fun getServerCertificates():Array<java.security.cert.Certificate> = emptyArray()
            }
        },startupRangeBytes=32768)
        try {
            assertEquals(8,source.readAt(0,ByteArray(8),0,8))
            source.bufferRemaining(maxChunks=1) { true };assertFalse(source.fullyBuffered());assertEquals(2,calls)
            source.bufferRemaining(maxChunks=1) { true };assertFalse(source.fullyBuffered());assertEquals(3,calls)
            source.bufferRemaining(maxChunks=1) { true };assertTrue(source.fullyBuffered());assertEquals(4,calls)
            online=false
            for(position in listOf(size.toLong(),0L,(size*2).toLong())) {
                val bytes=ByteArray(8);assertEquals(8,source.readAt(position,bytes,0,8))
                assertArrayEquals(ByteArray(8){((position+it)%251).toByte()},bytes)
            }
            source.bufferRemaining { true };assertEquals(4,calls)
            assertEquals(listOf("bytes=0-32767","bytes=32768-262143","bytes=262144-524287","bytes=524288-524304"),ranges)
        } finally { source.close() }
    }
    @Test fun cancelledReadAheadDoesNotFetchOrDisablePlayback() {
        var calls=0
        val source=MusicRangeSource(context,"owner","device","ABCDEFGHIJK",selected(),{calls++;Response()})
        try {
            source.bufferRemaining { false };assertEquals(0,calls)
            assertEquals(8,source.readAt(0,ByteArray(8),0,8));assertEquals(1,calls)
        } finally {source.close()}
    }

    @Test fun cachedAudioRemainsReadableWhileAheadRequestIsBlocked() {
        val entered=java.util.concurrent.CountDownLatch(1);val release=java.util.concurrent.CountDownLatch(1)
        var calls=0
        val source=MusicRangeSource(context,"owner","device","ABCDEFGHIJK",selected().put("contentLength",262152),{
            calls++
            if(calls==1) Response(body=ByteArray(262144){7},range="bytes 0-262143/262152")
            else object:Response(body=ByteArray(8){8},range="bytes 262144-262151/262152") {
                override fun getInputStream():java.io.InputStream {entered.countDown();check(release.await(5,java.util.concurrent.TimeUnit.SECONDS));return super.getInputStream()}
            }
        },startupRangeBytes=262144)
        val pool=java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            source.readAt(0,ByteArray(8),0,8)
            val prefetch=pool.submit {source.bufferRemaining {true}}
            assertTrue(entered.await(3,java.util.concurrent.TimeUnit.SECONDS))
            val read=pool.submit<Int> {source.readAt(0,ByteArray(8),0,8)}
            assertEquals(8,read.get(1,java.util.concurrent.TimeUnit.SECONDS).toInt())
            release.countDown();prefetch.get(3,java.util.concurrent.TimeUnit.SECONDS);assertTrue(source.fullyBuffered())
        } finally {release.countDown();source.close();pool.shutdownNow()}
    }

}
