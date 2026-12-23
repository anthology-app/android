package com.vysp3r.anthology.sync

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.local.LocalLibrary
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/** Explicitly opt-in loopback interoperability check against tests/sync_fixture_host.vala.
 * No provider, public host, real library, or production credential is used. */
class DesktopSyncIntegrationTest {
    @Test fun pinnedDesktopPairMergeRetryAndRevocation() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val fixture = File(context.filesDir, "sync-fixture.json")
        assumeTrue("Start the synthetic desktop fixture host and copy its descriptor first", fixture.isFile)
        val descriptor = JSONObject(fixture.readText())
        assumeTrue("The ordinary fixture requires history sharing", !descriptor.optBoolean("history_disabled"))
        if (Build.VERSION.SDK_INT >= 37) InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, SyncManager.LOCAL_PERMISSION)
        NativeSecurity.ensureLocal(context)
        SyncManager.preferences(context).edit().clear().commit()
        SyncManager.setEnabled(context, true)
        SyncManager.sharing(context, true, true)
        val existingDesktopMediaPlays = LocalLibrary(context).use { library ->
            val history = library.bootstrap("video").getJSONObject("library").getJSONArray("history")
            (0 until history.length()).map { history.getJSONObject(it) }
                .firstOrNull { it.getString("mediaId") == "aaaaaaaaaaa" }?.getLong("plays") ?: 0L
        }
        LocalLibrary(context).use { library ->
            val item = JSONObject().put("id", "bbbbbbbbbbb").put("title", "Android synthetic fixture").put("type", "song").put("durationSeconds", 200)
            library.action("music", JSONObject().put("action", "set-like").put("mediaId", "bbbbbbbbbbb").put("liked", true).put("item", item))
            library.action("music", JSONObject().put("action", "listening").put("mediaId", "bbbbbbbbbbb").put("item", item)
                .put("playId", UUID.randomUUID().toString()).put("checkpoint", 1).put("positionSeconds", 45).put("durationSeconds", 200))
        }
        val pairing = SyncPairing.parse(descriptor.getString("pairing_code"))
        val actor = LocalLibrary(context).use { it.syncDeviceId() }
        val request = JSONObject().put("version", 1).put("secret", pairing.secret).put("device_id", actor).put("device_name", "Synthetic Android fixture")
        var wrongIdentityRejected = false
        try { SyncTransport.post(pairing.address, "0".repeat(64), "/sync/v1/pair", request) }
        catch (_: javax.net.ssl.SSLException) { wrongIdentityRejected = true }
        assertTrue("An unpaired certificate was accepted", wrongIdentityRejected)
        var badSecretRejected = false
        try { SyncTransport.post(pairing.address, pairing.fingerprint, "/sync/v1/pair", JSONObject(request.toString()).put("secret", "0".repeat(64))) }
        catch (failure: SyncHttpFailure) { badSecretRejected = failure.status in setOf(401, 403) }
        assertTrue("An incorrect pairing secret was accepted", badSecretRejected)
        SyncManager.pair(context, descriptor.getString("pairing_code"))
        assertEquals(androidx.work.ListenableWorker.Result.success(), LibrarySyncSession.run(context))
        SyncManager.operation.withLock {
            val credential = SyncSecrets.read(context)!!
            LocalLibrary(context).use { library ->
                val initial = library.syncRequest(true, true)
                SyncTransport.post(credential.address, credential.fingerprint, "/sync/v1/exchange", initial, credential.token)
                val retried = SyncTransport.post(credential.address, credential.fingerprint, "/sync/v1/exchange", initial, credential.token)
                library.syncApply(retried)
                repeat(12) {
                    val response = SyncTransport.post(credential.address, credential.fingerprint, "/sync/v1/exchange", library.syncRequest(true, true), credential.token)
                    library.syncApply(response)
                    if (!response.optBoolean("more") && library.syncPending() == 0) return@repeat
                }
                val video = library.bootstrap("video").getJSONObject("library")
                assertTrue((0 until video.getJSONArray("likes").length()).any { video.getJSONArray("likes").getJSONObject(it).optString("subjectId") == "aaaaaaaaaaa" })
                val history = video.getJSONArray("history")
                val play = (0 until history.length()).map { history.getJSONObject(it) }.first { it.getString("mediaId") == "aaaaaaaaaaa" }
                assertEquals(existingDesktopMediaPlays + 2L, play.getLong("plays"))
                val positions = video.getJSONArray("positions")
                val position = (0 until positions.length()).map { positions.getJSONObject(it) }.first { it.getString("mediaId") == "aaaaaaaaaaa" }
                assertEquals(96.0, position.getDouble("positionSeconds"), .001)
                val lists = video.getJSONArray("playlists")
                val list = (0 until lists.length()).map { lists.getJSONObject(it) }.first { it.getString("name") == "Desktop fixture" }
                val entries = library.action("video", JSONObject().put("action", "playlist-items").put("playlistId", list.getString("id")))!!.getJSONArray("items")
                assertEquals(2, entries.length()); assertNotEquals(entries.getJSONObject(0).getString("entryId"), entries.getJSONObject(1).getString("entryId"))
                val musicLikes = library.bootstrap("music").getJSONObject("library").getJSONArray("likes")
                assertTrue((0 until musicLikes.length()).any { musicLikes.getJSONObject(it).optString("subjectId") == "bbbbbbbbbbb" })
            }
            SyncTransport.post(credential.address, credential.fingerprint, "/sync/v1/disconnect", JSONObject().put("version", 1), credential.token)
            var revoked = false
            try { SyncTransport.post(credential.address, credential.fingerprint, "/sync/v1/exchange", JSONObject().put("version", 1), credential.token) }
            catch (failure: SyncHttpFailure) { revoked = failure.status in setOf(401, 403) }
            assertTrue("Revoked credentials were accepted", revoked)
        }
        SyncManager.forget(context)
        assertFalse(SyncManager.enabled(context)); assertNull(SyncSecrets.read(context))
        fixture.delete()
        Unit
    }

    @Test fun hostPrivacyDoesNotStarvePortableEditsBehindManyHistoryChanges() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val fixture = File(context.filesDir, "sync-fixture.json")
        assumeTrue("Start the synthetic desktop fixture with history_disabled first", fixture.isFile)
        val descriptor = JSONObject(fixture.readText())
        assumeTrue("This regression requires a host with history sharing off", descriptor.optBoolean("history_disabled"))
        if (Build.VERSION.SDK_INT >= 37) InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, SyncManager.LOCAL_PERMISSION)
        NativeSecurity.ensureLocal(context)
        SyncManager.preferences(context).edit().clear().commit()
        SyncManager.setEnabled(context, true)
        SyncManager.sharing(context, true, true)
        LocalLibrary(context).use { library ->
            val item = JSONObject().put("id", "ddddddddddd").put("title", "Synthetic withheld history").put("type", "song").put("durationSeconds", 200)
            repeat(160) {
                library.action("music", JSONObject().put("action", "listening").put("mediaId", "ddddddddddd").put("item", item)
                    .put("playId", UUID.randomUUID().toString()).put("checkpoint", 1).put("positionSeconds", 20).put("durationSeconds", 200))
            }
            library.action("music", JSONObject().put("action", "set-like").put("mediaId", "eeeeeeeeeee").put("liked", true)
                .put("item", JSONObject().put("id", "eeeeeeeeeee").put("type", "song").put("title", "Portable edit after withheld history")))
        }
        SyncManager.pair(context, descriptor.getString("pairing_code"))
        assertEquals(androidx.work.ListenableWorker.Result.success(), LibrarySyncSession.run(context))
        LocalLibrary(context).use { library ->
            assertEquals("Withheld history must not block later portable edits", 0, library.syncRequest(false, false).getJSONArray("changes").length())
            assertTrue("Private history remains durably pending", library.syncRequest(true, true).getJSONArray("changes").length() > 0)
        }
        assertNull(SyncManager.status(context).error)
        assertTrue(SyncManager.status(context).sharingNotice.orEmpty().contains("off on Desktop"))
        SyncManager.forget(context)
        fixture.delete()
        Unit
    }

}
