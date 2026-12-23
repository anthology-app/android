package com.vysp3r.anthology.sync

import android.annotation.SuppressLint
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.*
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.local.LocalLibrary
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Synthetic credentials, isolated preferences/libraries and injected exchanges; no desktop/provider requests. */
@SuppressLint("RestrictedApi")
class SyncSchedulingTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val base get() = instrumentation.targetContext
    private val nowName = "anthology-library-sync-now"
    private val continueName = "anthology-library-sync-continue"
    private val tag = "anthology-library-sync"

    private fun fixture(test: suspend (Context, SyncCredential) -> Unit) = runBlocking {
        if (Build.VERSION.SDK_INT >= 37) instrumentation.uiAutomation.grantRuntimePermission(base.packageName, SyncManager.LOCAL_PERMISSION)
        val fixture = "sync-scheduling-${UUID.randomUUID()}"
        val directory = File(base.cacheDir, fixture).apply { mkdirs() }
        val preferenceNames = mutableSetOf<String>()
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = directory
            override fun getDatabasePath(name: String): File = File(directory, name)
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                val isolated = "$fixture-$name"
                preferenceNames += isolated
                return base.getSharedPreferences(isolated, mode)
            }
        }
        NativeSecurity.saveGrant(context, JSONObject().put("profileId", fixture).put("musicOwner", "$fixture-music").put("videoOwner", "$fixture-video"))
        NativeSecurity.ensureLocal(context)
        val credential = LocalLibrary(context).use { library ->
            val value = SyncCredential("https://127.0.0.1:9", "1".repeat(64), "synthetic-" + "2".repeat(48), library.syncDeviceId(), "3".repeat(32), "4".repeat(32), fixture)
            library.syncAttach(value.group, value.epoch)
            value
        }
        SyncSecrets.write(context, credential)
        SyncManager.preferences(context).edit().putBoolean("enabled", true).putInt("generation", 1).commit()
        try { test(context, credential) }
        finally {
            // Do not delete the shared Keystore alias: other isolated test credentials may use it.
            SyncManager.preferences(context).edit().putBoolean("enabled", false).putBoolean("running", false).commit()
            preferenceNames.toList().forEach { base.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit() }
            val digest = MessageDigest.getInstance("SHA-256").digest(fixture.toByteArray()).joinToString("") { "%02x".format(it) }
            base.deleteDatabase("anthology-library-$digest.sqlite")
            directory.deleteRecursively()
        }
    }
    private fun response(credential: SyncCredential, cursor: Long, more: Boolean) = JSONObject()
        .put("version", 1).put("group_id", credential.group).put("epoch", credential.epoch)
        .put("cursor", cursor).put("more", more).put("changes", JSONArray()).put("ack", JSONArray())
    private fun waitFor(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 8000
        while (SystemClock.elapsedRealtime() < deadline) { if (condition()) return; Thread.sleep(25) }
        fail(message)
    }
    private fun works(manager: WorkManager, name: String) = manager.getWorkInfosForUniqueWork(name).get(5, TimeUnit.SECONDS)

    @Test fun boundedSuccessfulCatchUpContinuesAtExhaustedRetryCountAndFinishesItsAck() = fixture { context, credential ->
        var calls = 0
        val continuations = mutableListOf<Boolean>()
        val result = LibrarySyncSession.run(context, runAttemptCount = 5, userRequested = true, exchange = { actual, request ->
            assertEquals(credential, actual)
            val status = SyncManager.status(context)
            assertTrue(status.running)
            assertEquals(calls, status.batches)
            assertEquals(calls.toLong(), request.getLong("cursor"))
            calls++
            response(credential, calls.toLong(), true).put("remaining", (20 - calls).toLong())
        }, continuation = { continuations += it })
        assertEquals(ListenableWorker.Result.success(), result)
        assertEquals(12, calls)
        assertEquals(listOf(true), continuations)
        val first = SyncManager.status(context)
        assertTrue(first.catchingUp); assertFalse(first.running)
        assertEquals(12, first.batches); assertEquals(0, first.received)
        assertEquals(8L, first.receiveRemaining)
        assertTrue(first.transferActive)
        assertTrue(first.lastActivity > 0); assertEquals(0L, first.lastSuccess); assertNull(first.error)
        LocalLibrary(context).use { assertEquals(12L, it.syncRequest(false, false).getLong("cursor")) }

        // One more incoming batch, a final tail, then an empty durable cursor acknowledgement.
        val cursors = mutableListOf<Long>()
        val completed = LibrarySyncSession.run(context, runAttemptCount = 5, userRequested = true, exchange = { _, request ->
            calls++; cursors += request.getLong("cursor")
            when (calls) {
                13 -> response(credential, 13, true)
                14 -> {
                    assertNull(SyncManager.status(context).receiveRemaining) // An older host omits the total.
                    response(credential, 14, false)
                }
                else -> response(credential, 14, false)
            }
        }, continuation = { continuations += it })
        assertEquals(ListenableWorker.Result.success(), completed)
        assertEquals(listOf(12L, 13L, 14L), cursors)
        assertEquals(15, calls); assertEquals(listOf(true), continuations)
        val final = SyncManager.status(context)
        assertFalse(final.catchingUp); assertFalse(final.running)
        assertEquals(15, final.batches); assertEquals(0, final.received)
        assertEquals(0L, final.receiveRemaining)
        assertFalse(final.transferActive)
        assertTrue(final.lastSuccess > 0); assertNull(final.error)
    }

    @Test fun uploadProgressCountsTheFullEligibleOutboxAndResumesAfterFailure() = fixture { context, credential ->
        val prefs = SyncManager.preferences(context)
        prefs.edit().putBoolean("enabled", false).putBoolean("share_history", true).commit()
        LocalLibrary(context).use { library ->
            val privateItem = JSONObject().put("id", "zzzzzzzzzzz").put("type", "video").put("title", "Private fixture")
            library.action("video", JSONObject().put("action", "playback-progress").put("mediaId", "zzzzzzzzzzz")
                .put("item", privateItem).put("playId", "private").put("positionSeconds", 25))
            repeat(140) { index ->
                val id = index.toString().padStart(11, '0')
                val item = JSONObject().put("id", id).put("type", "video").put("title", "Sync fixture")
                library.action("video", JSONObject().put("action", "set-like").put("mediaId", id)
                    .put("liked", true).put("item", item))
            }
        }
        prefs.edit().putBoolean("enabled", true).commit()
        fun acknowledge(request: JSONObject): JSONObject {
            val changes = request.getJSONArray("changes")
            val ack = JSONArray()
            repeat(changes.length()) { ack.put(changes.getJSONObject(it).getString("id")) }
            if (ack.length() > 0) ack.put(ack.getString(0))
            return response(credential, 0, false).put("ack", ack)
        }
        var calls = 0
        val interrupted = LibrarySyncSession.run(context, exchange = { _, request ->
            val status = SyncManager.status(context)
            when (++calls) {
                1 -> {
                    assertEquals(0, status.sent)
                    assertEquals(280, status.sendRemaining)
                    assertEquals(128, request.getJSONArray("changes").length())
                    acknowledge(request)
                }
                else -> {
                    assertEquals(128, status.sent)
                    assertEquals(152, status.sendRemaining)
                    throw java.io.IOException("Synthetic interruption")
                }
            }
        })
        assertEquals(ListenableWorker.Result.retry(), interrupted)
        assertTrue(SyncManager.status(context).transferActive)
        val completed = LibrarySyncSession.run(context, exchange = { _, request ->
            val status = SyncManager.status(context)
            assertEquals(if (calls++ == 2) 128 else 256, status.sent)
            acknowledge(request)
        })
        assertEquals(ListenableWorker.Result.success(), completed)
        val final = SyncManager.status(context)
        assertEquals(280, final.sent)
        assertEquals(0, final.sendRemaining)
        assertFalse(final.transferActive)
    }

    @Test fun timeBudgetAfterCommittedProgressYieldsWithoutConsumingTheRetryBudget() = fixture { context, credential ->
        LocalLibrary(context).use { it.syncRequest(false, false) }
        var calls = 0
        val continuations = mutableListOf<Boolean>()
        val result = LibrarySyncSession.run(context, runAttemptCount = 5, userRequested = true,
            exchange = { _, request ->
                calls++
                if (calls == 1) response(credential, request.getLong("cursor") + 1, true)
                else awaitCancellation()
            }, continuation = { continuations += it }, sessionTimeoutMillis = 100)
        assertEquals(ListenableWorker.Result.success(), result)
        assertEquals(2, calls)
        assertEquals(listOf(true), continuations)
        val status = SyncManager.status(context)
        assertTrue(status.catchingUp); assertFalse(status.running)
        assertEquals(1, status.batches); assertEquals(0, status.received)
        assertTrue(status.lastActivity > 0); assertEquals(0L, status.lastSuccess); assertNull(status.error)
        LocalLibrary(context).use { assertEquals(1L, it.syncRequest(false, false).getLong("cursor")) }
    }

    @Test fun timeBudgetWithoutCommittedProgressStillStopsAfterExhaustedRetries() = fixture { context, _ ->
        var continuations = 0
        val result = LibrarySyncSession.run(context, runAttemptCount = 5,
            exchange = { _, _ -> awaitCancellation() }, continuation = { continuations++ }, sessionTimeoutMillis = 100)
        assertEquals(ListenableWorker.Result.failure(), result)
        assertEquals(0, continuations)
        val status = SyncManager.status(context)
        assertFalse(status.running); assertEquals(0, status.batches); assertEquals(0L, status.lastSuccess)
        assertTrue(status.error.orEmpty().contains("timed out repeatedly"))
        LocalLibrary(context).use { assertEquals(0L, it.syncRequest(false, false).getLong("cursor")) }
    }

    @Test fun nonAdvancingDesktopTailFailsInsteadOfSchedulingAnInfiniteContinuation() = fixture { context, credential ->
        var calls = 0; var continuations = 0
        val result = LibrarySyncSession.run(context, exchange = { _, request ->
            calls++; response(credential, request.getLong("cursor"), true)
        }, continuation = { continuations++ })
        assertEquals(ListenableWorker.Result.failure(), result)
        assertEquals(1, calls); assertEquals(0, continuations)
        assertEquals(0L, SyncManager.status(context).lastSuccess)
        assertFalse(SyncManager.status(context).running)
        assertTrue(SyncManager.status(context).error.orEmpty().contains("stopped advancing"))
    }

    @Test fun recoveryErrorsStopAutomaticAttemptsAndManualCheckCanResume() = fixture { context, credential ->
        for ((code, recovery) in listOf("group_mismatch" to SyncRecovery.PAIR_AGAIN, "version_mismatch" to SyncRecovery.UPDATE_APPS)) {
            var calls = 0
            val failed = LibrarySyncSession.run(context, userRequested = true, exchange = { _, _ ->
                calls++
                throw SyncHttpFailure(409, code)
            })
            assertEquals(ListenableWorker.Result.failure(), failed)
            assertEquals(recovery, SyncManager.status(context).recovery)
            assertEquals(ListenableWorker.Result.success(), LibrarySyncSession.run(context, exchange = { _, _ ->
                calls++
                response(credential, 0, false)
            }))
            assertEquals(1, calls)
            assertEquals(ListenableWorker.Result.success(), LibrarySyncSession.run(context, userRequested = true, exchange = { _, _ ->
                response(credential, 0, false)
            }))
            assertNull(SyncManager.status(context).recovery)
        }
    }

    @Test fun completionConfirmsTheEmptyOutboxAfterSharingNegotiation() = fixture { context, credential ->
        SyncManager.preferences(context).edit().putBoolean("share_history", true).commit()
        var calls = 0
        val result = LibrarySyncSession.run(context, exchange = { _, request ->
            val uploadComplete = request.getBoolean("upload_complete")
            assertEquals(calls++ > 0, uploadComplete)
            assertEquals(0, request.getJSONArray("changes").length())
            assertEquals(0L, SyncManager.status(context).lastSuccess)
            response(credential, 0, false).put("complete", uploadComplete)
        }, continuation = { fail("Completion fits in one session") })
        assertEquals(ListenableWorker.Result.success(), result)
        assertEquals(2, calls)
        assertTrue(SyncManager.status(context).lastSuccess > 0)
    }

    @Test fun acknowledgementOnlyWorkDoesNotClaimDesktopChangesAreWaiting() = fixture { context, credential ->
        var calls = 0
        val result = LibrarySyncSession.run(context, exchange = { _, request ->
            calls++
            if (calls == 2) {
                assertFalse(SyncManager.status(context).catchingUp)
                assertEquals(1, SyncManager.status(context).batches)
                assertEquals(1L, request.getLong("ack"))
            }
            response(credential, 1, false)
        }, continuation = { fail("The final acknowledgement fits in the session") })
        assertEquals(ListenableWorker.Result.success(), result)
        assertEquals(2, calls); assertFalse(SyncManager.status(context).catchingUp)
        assertTrue(SyncManager.status(context).lastSuccess > 0)
    }

    @Test fun syncNowReplacesPendingBackoffAndUsesManualConstraints() = fixture { context, _ ->
        val manager = WorkManager.getInstance(context)
        SyncManager.operation.withLock {
            manager.cancelUniqueWork(nowName).result.get(5, TimeUnit.SECONDS)
            manager.cancelUniqueWork(continueName).result.get(5, TimeUnit.SECONDS)
            val oldIds = works(manager, nowName).map { it.id }.toSet()
            val delayed = OneTimeWorkRequestBuilder<LibrarySyncWorker>().setInitialDelay(1, TimeUnit.DAYS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).addTag(tag).build()
            try {
                manager.enqueueUniqueWork(nowName, ExistingWorkPolicy.REPLACE, delayed).result.get(5, TimeUnit.SECONDS)
                // Place the disposable WorkSpec in the same persisted attempt state as a failed/backed-off transfer.
                // Room is an implementation dependency of the pinned WorkManager runtime, not
                // part of this app's compile API. Keep fixture seeding behind reflection.
                val database = manager.javaClass.getMethod("getWorkDatabase").invoke(manager)
                val dao = database.javaClass.getMethod("workSpecDao").invoke(database)
                val increment = dao.javaClass.getMethod("incrementWorkSpecRunAttemptCount", String::class.java)
                repeat(5) { increment.invoke(dao, delayed.id.toString()) }
                assertEquals(5, manager.getWorkInfoById(delayed.id).get(5, TimeUnit.SECONDS)!!.runAttemptCount)
                SyncScheduler.now(context)
                waitFor("Sync now kept the backed-off request") {
                    works(manager, nowName).any { it.id !in oldIds && it.id != delayed.id }
                }
                val replacement = works(manager, nowName).single { it.id !in oldIds && it.id != delayed.id }
                assertNotEquals(delayed.id, replacement.id)
                assertEquals(Constraints.NONE, replacement.constraints)
                assertEquals(0L, replacement.initialDelayMillis)
                waitFor("The old pending transfer remained runnable") {
                    val old = manager.getWorkInfoById(delayed.id).get(5, TimeUnit.SECONDS)
                    old == null || old.state == WorkInfo.State.CANCELLED
                }
            } finally {
                manager.cancelUniqueWork(nowName).result.get(5, TimeUnit.SECONDS)
                manager.cancelUniqueWork(continueName).result.get(5, TimeUnit.SECONDS)
            }
        }
    }

    @Test fun editsDuringRunningWorkQueueOneDurableSuccessor() = fixture { context, _ ->
        val manager = WorkManager.getInstance(context)
        SyncManager.operation.withLock {
            manager.cancelUniqueWork(nowName).result.get(5, TimeUnit.SECONDS)
            try {
                val predecessor = OneTimeWorkRequestBuilder<LibrarySyncWorker>().setInitialDelay(1, TimeUnit.DAYS).addTag(tag).build()
                manager.enqueueUniqueWork(nowName, ExistingWorkPolicy.REPLACE, predecessor).result.get(5, TimeUnit.SECONDS)
                // Model a worker after its final read, with WorkManager still marking it running.
                val database = manager.javaClass.getMethod("getWorkDatabase").invoke(manager)
                val dao = database.javaClass.getMethod("workSpecDao").invoke(database)
                dao.javaClass.getMethod("setState", WorkInfo.State::class.java, String::class.java)
                    .invoke(dao, WorkInfo.State.RUNNING, predecessor.id.toString())
                repeat(4) { SyncScheduler.changed(context) }
                waitFor("The running transfer swallowed the edit") {
                    works(manager, nowName).any { it.state == WorkInfo.State.BLOCKED }
                }
                val queued = works(manager, nowName).single { it.state == WorkInfo.State.BLOCKED }
                assertEquals(5000L, queued.initialDelayMillis)
                assertEquals(NetworkType.CONNECTED, queued.constraints.requiredNetworkType)
                assertEquals(1, works(manager, nowName).count { it.state == WorkInfo.State.RUNNING })
            } finally {
                manager.cancelUniqueWork(nowName).result.get(5, TimeUnit.SECONDS)
            }
        }
    }

    @Test fun catchUpSuccessorsAreDurablyChainedAndRetainAutomaticConstraints() = fixture { context, _ ->
        val manager = WorkManager.getInstance(context)
        SyncManager.operation.withLock {
            manager.cancelUniqueWork(continueName).result.get(5, TimeUnit.SECONDS)
            val oldIds = works(manager, continueName).map { it.id }.toSet()
            val predecessor = OneTimeWorkRequestBuilder<LibrarySyncWorker>().setInitialDelay(1, TimeUnit.DAYS).addTag(tag).build()
            try {
                manager.enqueueUniqueWork(continueName, ExistingWorkPolicy.REPLACE, predecessor).result.get(5, TimeUnit.SECONDS)
                SyncScheduler.continueCatchUp(context, false)
                SyncScheduler.continueCatchUp(context, true)
                waitFor("A successful bounded session dropped its successor") { works(manager, continueName).count { it.id !in oldIds } == 3 }
                val children = works(manager, continueName).filter { it.id !in oldIds && it.id != predecessor.id }
                assertEquals(2, children.size)
                assertTrue(children.all { it.state == WorkInfo.State.BLOCKED && it.initialDelayMillis == 0L })
                val automatic = children.single { it.constraints.requiredNetworkType == NetworkType.CONNECTED }
                assertTrue(automatic.constraints.requiresBatteryNotLow()); assertTrue(automatic.constraints.requiresStorageNotLow())
                assertEquals(Constraints.NONE, children.single { it.id != automatic.id }.constraints)
            } finally { manager.cancelUniqueWork(continueName).result.get(5, TimeUnit.SECONDS) }
        }
    }

    @Test fun disabledSyncEnqueuesNeitherManualNorCatchUpWork() = fixture { context, _ ->
        val manager = WorkManager.getInstance(context)
        manager.cancelAllWorkByTag(tag).result.get(5, TimeUnit.SECONDS)
        val before = manager.getWorkInfosByTag(tag).get(5, TimeUnit.SECONDS).map { it.id }.toSet()
        SyncManager.preferences(context).edit().putBoolean("enabled", false).commit()
        SyncScheduler.now(context); SyncScheduler.changed(context); SyncScheduler.continueCatchUp(context, true); SyncScheduler.reconcile(context)
        val after = manager.getWorkInfosByTag(tag).get(5, TimeUnit.SECONDS)
        assertTrue(after.all { it.id in before })
        assertTrue(after.none { !it.state.isFinished })
    }

    @Test fun everySessionNegotiatesHostConsentBeforeSendingActivityOrItsMetadata() = fixture { context, credential ->
        val prefs = SyncManager.preferences(context)
        prefs.edit().putBoolean("share_history", true).putBoolean("share_resume", true).commit()
        LocalLibrary(context).use { library ->
            library.action("video", JSONObject().put("action", "playback-progress").put("mediaId", "abcdefghijk")
                .put("item", JSONObject().put("id", "abcdefghijk").put("type", "video").put("title", "Synthetic private activity"))
                .put("playId", "consent-fixture").put("positionSeconds", 20))
        }
        for (hostAllows in listOf(false, true, false)) {
            var calls = 0
            var sentActivity = false
            val result = LibrarySyncSession.run(context, exchange = { _, request ->
                val changes = request.getJSONArray("changes")
                if (calls++ == 0) {
                    assertEquals("Initial negotiation must not reveal activity-only identities", 0, changes.length())
                    assertTrue(request.getBoolean("share_history")); assertTrue(request.getBoolean("share_resume"))
                }
                if (changes.length() > 0) {
                    assertTrue(hostAllows)
                    sentActivity = true
                }
                response(credential, 0, false).put("share_history", hostAllows).put("share_resume", hostAllows)
                    .put("ack", JSONArray((0 until changes.length()).map { changes.getJSONObject(it).getString("id") }))
            }, continuation = { fail("Consent fixture must finish within one run") })
            assertEquals(ListenableWorker.Result.success(), result)
            assertEquals(hostAllows, sentActivity)
            val status = SyncManager.status(context)
            assertNull(status.error)
            if (hostAllows) assertNull(status.sharingNotice)
            else assertTrue(status.sharingNotice.orEmpty().contains("history and playback progress"))
        }
    }
}
