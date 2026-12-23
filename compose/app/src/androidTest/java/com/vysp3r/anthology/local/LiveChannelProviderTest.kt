package com.vysp3r.anthology.local

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.LocalMediaProvider
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Explicit, bounded live channel/sort/continuation verification. No library edits or account state. */
class LiveChannelProviderTest {
    @Test fun publicChannelOrdersAndSubscriptionPagesUseRealProviderContinuations() {
        assumeTrue("Enable with -Pandroid.testInstrumentationRunnerArguments.liveProvider=true",
            InstrumentationRegistry.getArguments().getString("liveProvider") == "true")
        val context: Context = ApplicationProvider.getApplicationContext()
        awaitPublicProviderNetwork(context)
        val provider = LocalMediaProvider(context)
        val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "anthology-live-channel-probe").apply { isDaemon = true } }
        val deadline = android.os.SystemClock.elapsedRealtime() + 180000
        var requests = 0
        fun request(stage: String, body: JSONObject): JSONObject {
            check(++requests <= 10) { "Live channel probe exceeded its request budget" }
            val remaining = deadline - android.os.SystemClock.elapsedRealtime()
            if (remaining <= 0) throw AssertionError("Live channel probe exceeded its three-minute budget")
            val result = executor.submit<JSONObject> { provider.request("video", body) }
            try { return result.get(minOf(45000L, remaining), TimeUnit.MILLISECONDS) }
            catch (_: TimeoutException) { result.cancel(true); throw AssertionError("Public channel $stage timed out") }
            catch (failure: ExecutionException) {
                // Do not print provider bodies, continuation tokens, URLs or nested extractor errors.
                throw AssertionError("Public channel $stage failed (${failure.cause?.javaClass?.simpleName ?: "unknown"})")
            }
            catch (interrupted: InterruptedException) { result.cancel(true); Thread.currentThread().interrupt(); throw interrupted }
        }
        try {
            // Resolve a real public channel identity rather than hardcoding or guessing a channel ID.
            val known = try { request("sample details", JSONObject().put("action", "details").put("mediaId", "aqz-KE-bpKQ")).getJSONObject("item") }
                catch (interrupted: InterruptedException) { throw interrupted }
                catch (_: AssertionError) { null }
                catch (_: Exception) { null }
            val channel = known?.optString("channelId")?.takeIf { it.matches(Regex("UC[A-Za-z0-9_-]{2,248}")) }
            val identity: String
            val name: String
            if (channel != null) {
                identity = channel
                val metadata = requireNotNull(known)
                name = metadata.optString("author").ifBlank { metadata.optString("artist") }.ifBlank { "Public channel" }
            } else {
                val results = request("channel search", JSONObject().put("action", "search").put("query", "Blender Foundation").put("type", "channels")).getJSONArray("items")
                val selected = (0 until results.length()).map { results.getJSONObject(it) }.firstOrNull {
                    it.optString("type") == "channel" && it.optString("id").matches(Regex("UC[A-Za-z0-9_-]{2,248}"))
                } ?: throw AssertionError("Public search did not resolve a channel identity")
                identity = selected.getString("id"); name = selected.getString("title")
            }
            fun browse(order: String) = request("$order ordering", JSONObject().put("action", "browse").put("kind", "channel")
                .put("browseId", identity).put("tab", "videos").put("sort", order))
            fun validate(page: JSONObject, stage: String, order: String? = null): Set<String> {
                val items = page.getJSONArray("items")
                assertTrue("$stage returned no normalized public videos; warnings=${page.optJSONArray("providerWarnings")}", items.length() in 1..500)
                assertTrue("$stage was not a safe provider page; normalized=${items.length()}; warnings=${page.optJSONArray("providerWarnings")}", page.getBoolean("snapshotSafe"))
                if (order != null) assertEquals("$stage did not preserve the selected provider order", order, page.getString("selectedSort"))
                val ids = linkedSetOf<String>()
                for (index in 0 until items.length()) {
                    val row = items.getJSONObject(index)
                    assertTrue("$stage contained an invalid public video identity", row.getString("id").matches(Regex("[A-Za-z0-9_-]{11}")))
                    assertEquals("$stage did not normalize video type", "video", row.getString("type"))
                    assertTrue("$stage returned an unavailable row", row.optBoolean("available", true))
                    assertTrue("$stage returned an empty title", row.getString("title").isNotBlank())
                    assertEquals("$stage lost its resolved channel identity", identity, row.getString("channelId"))
                    for (key in listOf("relay", "handle", "manifestUrl", "formats", "streamUrl")) assertFalse("$stage exposed a playback capability", row.has(key))
                    ids += row.getString("id")
                }
                return ids
            }
            fun follow(page: JSONObject, order: String) {
                val token = page.optString("continuation").takeIf { it.isNotBlank() && it != "null" } ?: return
                val more = request("$order continuation", JSONObject().put("action", "continue").put("continuation", token))
                validate(more, "$order continuation", order)
            }
            val newest = browse("newest")
            validate(newest, "Newest channel page", "newest")
            follow(newest, "newest")
            val sorts = newest.getJSONArray("sorts").let { array -> (0 until array.length()).map { array.getString(it) }.toSet() }
            val alternatives = listOf("popular", "oldest").filter { it in sorts }
            assertTrue("The sampled public channel offered no Popular/Oldest endpoint; alternative ordering was not verified", alternatives.isNotEmpty())
            for (order in alternatives) {
                val page = browse(order)
                validate(page, "$order channel page", order)
                follow(page, order)
                android.util.Log.i("LiveChannelProviderTest", "Verified public channel order=$order; items=${page.getJSONArray("items").length()}")
            }
            val first = request("subscription first page", JSONObject().put("action", "subscription-page").put("browseId", identity).put("title", name))
            val before = validate(first, "Subscription first page", "newest")
            val token = first.optString("providerCursor").takeIf { it.isNotBlank() && it != "null" }
            assertNotNull("The sampled public channel offered no older-upload cursor; subscription continuation was not verified", token)
            val older = request("subscription older page", JSONObject().put("action", "subscription-page").put("browseId", identity)
                .put("title", name).put("providerCursor", requireNotNull(token)))
            val after = validate(older, "Subscription older page", "newest")
            assertTrue("The older-upload cursor repeated its entire first page", after.any { it !in before })
            android.util.Log.i("LiveChannelProviderTest", "Verified public default channel browse, offered orders=${alternatives.joinToString(",")}, subscription continuation; requests=$requests")
        } finally {
            executor.shutdownNow()
            executor.awaitTermination(15, TimeUnit.SECONDS)
        }
    }
}
