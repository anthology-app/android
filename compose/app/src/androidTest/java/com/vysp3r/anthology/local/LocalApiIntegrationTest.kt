package com.vysp3r.anthology.local

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.NativeMusicApi
import com.vysp3r.anthology.NativeHttpException
import com.vysp3r.anthology.LocalMediaStreams
import com.vysp3r.anthology.api.NativeApiClient
import com.vysp3r.anthology.api.OperationState
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** Context constructor exercises the production local dispatch with synthetic, non-provider IDs. */
class LocalApiIntegrationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private var initialDatabases = emptySet<String>()
    @Before fun prepareLocalDevice() {
        initialDatabases = context.databaseList().toSet()
        NativeSecurity.clear(context)
        NativeSecurity.ensureLocal(context)
    }
    @After fun cleanLocalDevice() {
        NativeSecurity.clear(context)
        context.databaseList().filter { it !in initialDatabases && it.startsWith("anthology-library-") }.forEach { context.deleteDatabase(it) }
    }
    private fun command(action: String) = JSONObject().put("action", action)
    private fun fixture(id: String = "synthetic-local-id") = JSONObject().put("id", id).put("title", "Synthetic local item").put("type", "song")

    @Test fun productionFacadePersistsEditsAndPlaylistReceiptsWithoutAccountOrProvider() = runBlocking {
        val first = NativeApiClient(context)
        assertFalse(first.hasSessionCookie())
        first.post("music", command("signal").put("kind", "like").put("subjectId", "synthetic-local-id").put("item", fixture()))
        val operation = NativeApiClient.newOperationId()
        val create = command("create-playlist").put("name", "Offline fixture playlist")
        val playlist = first.post("music", create, operation).getJSONObject("playlist").getString("id")
        first.post("music", command("add-playlist-item").put("playlistId", playlist).put("item", fixture()))
        val reopened = NativeApiClient(context)
        assertEquals(playlist, reopened.post("music", create, operation).getJSONObject("playlist").getString("id"))
        assertEquals(OperationState.Complete, reopened.operation(operation).state)
        assertEquals(1, reopened.get("music").getJSONObject("library").getJSONArray("likes").length())
        assertEquals(1, reopened.post("music", command("playlist-items").put("playlistId", playlist)).getJSONArray("items").length())
        assertEquals(0, reopened.get("video").getJSONObject("library").getJSONArray("likes").length())
    }

    @Test fun progressAndClearHistoryKeepLibraryAndQueueMetadata() = runBlocking {
        val api = NativeApiClient(context)
        api.post("video", command("signal").put("kind", "like").put("subjectId", "synthetic-local-id").put("item", fixture().put("type", "video")))
        api.post("video", command("playback-progress").put("mediaId", "synthetic-local-id").put("item", fixture())
            .put("positionSeconds", 37).put("durationSeconds", 200).put("completed", false))
        api.post("video", command("save-queue").put("queue", JSONObject().put("index", 0).put("position", 37)
            .put("items", JSONArray().put(fixture().put("url", "https://example.invalid/ephemeral").put("headers", JSONObject().put("Authorization", "fixture"))))))
        val recent = api.get("video").getJSONObject("library").getJSONArray("history").getJSONObject(0)
        assertEquals(37.0, recent.getDouble("positionSeconds"), 0.001)
        api.post("video", command("clear-history"))
        val library = api.get("video").getJSONObject("library")
        assertEquals(0, library.getJSONArray("history").length())
        assertEquals(1, library.getJSONArray("likes").length())
        val saved = api.post("video", command("queue")).getJSONArray("items").getJSONObject(0)
        assertFalse(saved.has("url")); assertFalse(saved.has("headers"))
    }

    @Test fun observersReceiveCommittedEditsAndUnsubscribeWithoutIdlePolling() = runBlocking {
        val api = NativeApiClient(context)
        val changes = AtomicInteger()
        val subscription = LocalLibrary.observeChanges(context, "music") { changes.incrementAndGet() }
        try {
            api.get("music")
            api.post("music", command("like-status").put("mediaId", "synthetic-local-id"))
            assertEquals(0, changes.get())
            api.post("music", command("signal").put("kind", "like").put("subjectId", "synthetic-local-id").put("item", fixture()))
            assertEquals(1, changes.get())
            subscription.close()
            api.post("music", command("remove-signal").put("kind", "like").put("subjectId", "synthetic-local-id").put("item", fixture()))
            assertEquals(1, changes.get())
        } finally { subscription.close() }
    }

    @Test fun nativeAdapterRecordsHistoryAndLikesWithoutServerCredentials() = runBlocking {
        val profile = NativeSecurity.localOwner(context)!!.getString("profileId")
        assertFalse(NativeSecurity.prefs(context).contains("grant"))
        val song = fixture("abcdefghijk")
        NativeMusicApi.action(context, profile, command("set-like").put("mediaId", "abcdefghijk").put("liked", true).put("item", song))
        NativeMusicApi.action(context, profile, command("listening").put("mediaId", "abcdefghijk").put("positionSeconds", 21).put("playedSeconds", 20))
        assertTrue(NativeMusicApi.action(context, profile, command("like-status").put("mediaId", "abcdefghijk")).getBoolean("liked"))
        val snapshot = NativeApiClient(context).get("music").getJSONObject("library")
        assertEquals(21.0, snapshot.getJSONArray("history").getJSONObject(0).getDouble("positionSeconds"), 0.001)
        val playlist = NativeMusicApi.action(context, profile, command("list").put("kind", "liked").put("id", "liked"), "playlist-downloads")
        assertTrue(playlist.getBoolean("membershipComplete"))
        assertEquals("abcdefghijk", playlist.getJSONArray("memberIds").getString(0))
    }

    @Test fun nativeRangesUsePublicHandlesAndDoNotForwardApplicationCredentials() {
        val profile = NativeSecurity.localOwner(context)!!.getString("profileId")
        val handle = LocalMediaStreams.register("https://rr1---fixture.googlevideo.com/videoplayback?fixture=1")
        val connection = NativeMusicApi.connection(context, "music-media/$handle/fixture-device-0001", profile)
        try {
            assertEquals("rr1---fixture.googlevideo.com", connection.url.host)
            assertNull(connection.getRequestProperty("Authorization"))
            assertNull(connection.getRequestProperty("Cookie"))
        } finally { connection.disconnect() }
        try { NativeMusicApi.connection(context, "music", profile); fail("Retired server route accepted") }
        catch (_: IllegalArgumentException) { }
        try { NativeMusicApi.connection(context, "music-media/$handle/fixture-device-0001", "different-local-owner"); fail("Wrong owner accepted") }
        catch (_: SecurityException) { }
    }

    @Test fun downloadResumeRequiresTheSameRepresentationRevisionAndLength() {
        val format = JSONObject().put("itag", 140).put("contentRevision", "fixture-revision").put("contentLength", 4096)
        val formats = JSONObject().put("formats", JSONArray().put(format))
        val request = JSONObject().put("formatId", "140").put("revision", "fixture-revision").put("expectedBytes", 4096)
        assertEquals(140, NativeMusicApi.selectExactFormat(formats, request).getInt("itag"))
        for (invalid in listOf(JSONObject(request.toString()).put("revision", "changed"), JSONObject(request.toString()).put("expectedBytes", 4097))) {
            try { NativeMusicApi.selectExactFormat(formats, invalid); fail("Changed representation was accepted for resuming") }
            catch (failure: NativeHttpException) { assertEquals(409, failure.status) }
        }
    }
}
