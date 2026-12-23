package com.vysp3r.anthology.features.media

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.vysp3r.anthology.ListeningOutbox
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.local.LocalLibrary
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class ListeningOutboxTest {
    private fun fixture(test: (Context) -> Unit) {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val name = "outbox-fixture-${UUID.randomUUID()}"
        val directory = File(base.cacheDir, name).apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = directory
            override fun getDatabasePath(name: String) = File(directory, name)
            override fun getSharedPreferences(ignored: String, mode: Int) = base.getSharedPreferences(name, mode)
        }
        try { test(context) } finally {
            NativeSecurity.prefs(context).edit().clear().commit()
            directory.deleteRecursively()
        }
    }
    private fun owner(context: Context, profile: String) = NativeSecurity.saveGrant(context,
        JSONObject().put("profileId", profile).put("expiresAt", System.currentTimeMillis() + 60_000))
    private fun record(id: String) = JSONObject().put("playId", id).put("action", "listening")

    @Test fun servicePersistsOfflineHistoryWithoutServerEligibility() = fixture { context ->
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val profile = "outbox-${UUID.randomUUID()}"
        owner(context, profile)
        LocalLibrary(context).use { assertFalse(it.historyPaused()) }
        lateinit var service: com.vysp3r.anthology.MusicPlaybackService
        instrumentation.runOnMainSync {
            service = com.vysp3r.anthology.MusicPlaybackService()
            ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java).apply { isAccessible = true }.invoke(service, context)
            fun field(name: String, value: Any) = service.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(service, value)
            field("profile", profile); field("playId", "synthetic-play"); field("deviceOwner", profile); field("localOnly", true)
            // Keep delivery under the fixture's control after enabling the local owner.
            field("flushing", true)
            field("item", JSONObject().put("id", "ABCDEFGHIJK").put("title", "Offline fixture"))
            val report = service.javaClass.getDeclaredMethod("report", String::class.java).apply { isAccessible = true }
            report.invoke(service, "completed")
            assertTrue(File(context.filesDir, "listening-outbox.sqlite").exists())
        }
        val delivered = mutableListOf<String>()
        ListeningOutbox(context) { _, value ->
            delivered.add(value.getString("playId"))
            assertEquals("Offline fixture", value.getJSONObject("item").getString("title"))
            assertTrue(value.getBoolean("completed"))
        }.use { it.flush() }
        assertEquals(listOf("synthetic-play"), delivered)
        // No Service lifecycle was started: close only the lazily created fixture database.
        val delegate = service.javaClass.getDeclaredField("outbox\$delegate").apply { isAccessible = true }.get(service) as Lazy<*>
        (delegate.value as ListeningOutbox).close()
        for (name in listOf("worker", "buffering", "maintenance")) {
            (service.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(service) as java.util.concurrent.ExecutorService).shutdownNow()
        }
    }
    @Test fun activeProfileIsNotStarvedByOtherProfilesAndTheirRecordsRemain() = fixture { context ->
        val delivered = mutableListOf<Pair<String,String>>()
        ListeningOutbox(context) { profile, value -> delivered.add(profile to value.getString("playId")) }.use { outbox ->
            repeat(30) { outbox.save("inactive", record("inactive-$it")) }
            repeat(26) { outbox.save("active", record("active-$it")) }
            owner(context, "active")
            outbox.flush()
            assertEquals(25, delivered.size)
            assertTrue(delivered.all { it.first == "active" })
            outbox.flush()
            assertEquals(26, delivered.size)
            owner(context, "inactive")
            outbox.flush(); outbox.flush()
            assertEquals(56, delivered.size)
            assertEquals(56, delivered.map { it.second }.toSet().size)
        }
    }
    @Test fun profileChangeDuringFlushStopsOldOwnerAndRetainsUnsentReports() = fixture { context ->
        val delivered = mutableListOf<String>()
        ListeningOutbox(context) { _, value ->
            delivered.add(value.getString("playId"))
            if (delivered.size == 1) owner(context, "other")
        }.use { outbox ->
            outbox.save("active", record("first")); outbox.save("active", record("second"))
            owner(context, "active"); outbox.flush()
            assertEquals(listOf("first"), delivered)
            owner(context, "active"); outbox.flush()
            assertEquals(listOf("first", "second"), delivered)
        }
    }
}
