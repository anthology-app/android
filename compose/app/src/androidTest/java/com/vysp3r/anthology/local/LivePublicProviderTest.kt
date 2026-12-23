package com.vysp3r.anthology.local

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.LocalMediaProvider
import com.vysp3r.anthology.NativeSecurity
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Airplane-mode acceptance restores Wi-Fi asynchronously before explicit live checks. */
internal fun awaitPublicProviderNetwork(context: Context) {
    val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
    val deadline = System.currentTimeMillis() + 30000
    while (System.currentTimeMillis() < deadline) {
        val capabilities = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
        if (capabilities?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true) return
        Thread.sleep(100)
    }
    throw AssertionError("Live provider checks require a validated internet connection")
}

/** Explicit live smoke check, separate from deterministic offline acceptance. No credentials. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class LivePublicProviderTest {
    private fun provider(): LocalMediaProvider {
        assumeTrue("Enable with -Pandroid.testInstrumentationRunnerArguments.liveProvider=true",
            InstrumentationRegistry.getArguments().getString("liveProvider") == "true")
        val context: Context = ApplicationProvider.getApplicationContext()
        awaitPublicProviderNetwork(context)
        NativeSecurity.ensureLocal(context)
        return LocalMediaProvider(context)
    }

    @Test fun publicSearchResolutionAndMediaBytes() {
        val provider = provider()
        val results = provider.request("video", JSONObject().put("action", "search").put("query", "Big Buck Bunny Blender Foundation").put("type", "videos"))
        assertTrue("Public search returned no items", results.getJSONArray("items").length() > 0)
        val formats = provider.request("video", JSONObject().put("action", "formats").put("mediaId", "aqz-KE-bpKQ")).getJSONArray("formats")
        assertTrue("No public media formats were resolved", formats.length() > 0)
        val chosen = (0 until formats.length()).map { formats.getJSONObject(it) }.firstOrNull {
            it.optBoolean("hasAudio") && it.optLong("contentLength") > 1024
        } ?: throw AssertionError("No audio representation with known size")
        // Exercise the application's bounded range/redirect boundary. Public CDN
        // capabilities may redirect; the production source validates each hop.
        val source = com.vysp3r.anthology.features.media.VideoRelaySource({ true })
        try {
            source.open(androidx.media3.datasource.DataSpec.Builder()
                .setUri(android.net.Uri.parse(chosen.getString("relay"))).setLength(1024).build())
            var received = 0; val buffer = ByteArray(1024)
            while (received < buffer.size) {
                val next = source.read(buffer, received, buffer.size-received)
                if (next < 0) break
                received += next
            }
            assertEquals("Public media request returned incomplete bytes", 1024, received)
        } finally { source.close() }
    }

    @Test fun musicSongsAlbumsArtistsAndPublicCollections() {
        val provider = provider()
        fun search(type: String): List<JSONObject> {
            val result = provider.request("music", JSONObject().put("action", "search").put("query", "Daft Punk").put("type", type))
            val items = result.getJSONArray("items")
            assertTrue("Public Music $type search returned no items", items.length() > 0)
            return (0 until items.length()).map { items.getJSONObject(it) }
        }
        assertTrue("Song search returned no playable identities", search("songs").any { it.getString("id").matches(Regex("[A-Za-z0-9_-]{11}")) })
        val album = search("albums").firstOrNull { it.optString("type") == "album" }
            ?: throw AssertionError("Music album results were not normalized")
        val albums = provider.request("music", JSONObject().put("action", "browse").put("kind", "album").put("browseId", album.getString("id")))
        assertTrue("Public album browse returned no items", albums.getJSONArray("items").length() > 0)
        assertTrue("Public album response lacks snapshot safety", albums.has("snapshotSafe"))
        val artist = search("artists").firstOrNull { it.optString("type") == "artist" }
            ?: throw AssertionError("Music artist results were not normalized")
        val artistPage = provider.request("music", JSONObject().put("action", "browse").put("kind", "artist").put("browseId", artist.getString("id")))
        assertTrue("Public artist browse returned no items", artistPage.getJSONArray("items").length() > 0)
        val playlist = search("playlists").firstOrNull { it.optString("type") == "playlist" }
            ?: throw AssertionError("Music playlist results were not normalized")
        val playlistPage = provider.request("music", JSONObject().put("action", "browse").put("kind", "playlist").put("browseId", playlist.getString("id")))
        assertTrue("Public playlist browse returned no items", playlistPage.getJSONArray("items").length() > 0)
    }
}
