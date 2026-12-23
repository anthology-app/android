package com.vysp3r.anthology.features.media

import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.api.NativeApiClient
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@UnstableApi
class VideoPreparationTest {
    @Test fun failedInitialPreparationRetainsPlayIntentAndExplicitPauseAcrossRetry() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        OfflineDecoderTest().fixture { context, _, profile, device ->
            val requests = AtomicInteger()
            val api = NativeApiClient(connectionFactory = {
                requests.incrementAndGet()
                throw IOException("Synthetic unavailable connection")
            })
            val entry = requireNotNull(MediaDocuments.entry(JSONObject().put("id", "PREPARE0001").put("title", "Preparation fixture")))
            fun main(action: () -> Unit) = instrumentation.runOnMainSync(action)
            fun awaitFailure() {
                val deadline = android.os.SystemClock.elapsedRealtime() + 5000
                while (android.os.SystemClock.elapsedRealtime() < deadline) {
                    var failed = false
                    main { failed = NativeVideoSession.error != null }
                    if (failed) return
                    Thread.sleep(25)
                }
                fail("Preparation did not report the fixture failure")
            }
            main { NativeVideoSession.openSingle(context, profile, entry, device, api, MediaDownloads(context, profile, device, "video")) }
            awaitFailure()
            main {
                assertTrue("Retry must retain the initial request to play", NativeVideoSession.player!!.playWhenReady)
                NativeVideoSession.retry()
            }
            awaitFailure()
            main {
                assertTrue(NativeVideoSession.player!!.playWhenReady)
                NativeVideoSession.player!!.pause()
                NativeVideoSession.retry()
            }
            awaitFailure()
            main { assertFalse("Retry must preserve an explicit pause", NativeVideoSession.player!!.playWhenReady) }
            assertEquals(3, requests.get())
        }
    }
}
