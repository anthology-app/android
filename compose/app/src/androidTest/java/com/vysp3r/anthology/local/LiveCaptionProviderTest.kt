package com.vysp3r.anthology.local

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.LocalMediaProvider
import com.vysp3r.anthology.LocalMediaStreams
import com.vysp3r.anthology.NativeSecurity
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Explicit public caption extraction/bytes probe. Automatic tracks are checked only when offered. */
class LiveCaptionProviderTest {
    @Test fun publicManualAndAvailableAutomaticCaptionsResolveWithoutPersistingSignedAddresses() {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("liveProvider") == "true")
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        awaitPublicProviderNetwork(context); NativeSecurity.ensureLocal(context)
        val provider = LocalMediaProvider(context)
        val ids = arguments.getString("captionMediaId")?.let(::listOf) ?: listOf("jNQXAC9IVRw", "Ks-_Mh1QhMc")
        var manual = false; var automatic = false
        for (id in ids) {
            val response = provider.request("video", JSONObject().put("action", "captions").put("mediaId", id).put("refresh", true))
            val tracks = response.getJSONArray("captions")
            val all = (0 until tracks.length()).map { tracks.getJSONObject(it) }
            val selected = listOfNotNull(all.firstOrNull { !it.getBoolean("automatic") }, all.firstOrNull { it.getBoolean("automatic") })
            for (track in selected) {
                assertTrue(track.getString("language").isNotBlank())
                assertTrue(track.getString("label").isNotBlank())
                assertFalse(track.toString().contains("https://"))
                val caption = provider.request("video", JSONObject().put("action", "caption").put("mediaId", id).put("trackId", track.getString("id")))
                assertEquals(track.getString("language"), caption.getString("language"))
                assertEquals(track.getBoolean("automatic"), caption.getBoolean("automatic"))
                val bytes = LocalMediaStreams.manifestBytes(caption.getString("manifestUrl"))
                assertTrue("Public caption response was empty", bytes.size > 20)
                assertTrue(caption.getString("mimeType") in setOf("text/vtt", "application/ttml+xml", "application/x-subrip"))
                if (track.getBoolean("automatic")) automatic = true else manual = true
            }
            if (manual && automatic) break
        }
        android.util.Log.i("LiveCaptionProviderTest", "Verified public captions: manual=$manual automatic=$automatic")
        assertTrue("Neither sampled recording offered an extractable public caption track", manual || automatic)
    }

    @Test fun publicTopCommentsCanLoadAnotherPage() {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("liveProvider") == "true")
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        awaitPublicProviderNetwork(context)
        val provider = LocalMediaProvider(context)
        val request = JSONObject().put("action", "top-comments")
            .put("mediaId", arguments.getString("commentsMediaId") ?: "jNQXAC9IVRw")
        val first = provider.request("video", request)
        assertTrue("Public comments page was empty", first.getJSONArray("comments").length() > 0)
        val next = first.getString("continuation")
        assertTrue("Sampled video did not offer another public comments page", next.isNotBlank())
        val second = provider.request("video", request.put("continuation", next))
        assertTrue("Public comments continuation was empty", second.getJSONArray("comments").length() > 0)
    }
}
