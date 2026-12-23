package com.vysp3r.anthology.features.media

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.vysp3r.anthology.ManagedMediaStore
import com.vysp3r.anthology.NativeSecurity
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class MediaStoreInvalidationTest {
    @Test fun onlyWritesInvalidateAndClosingAnObserverStopsDelivery() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val fixture = "media-invalidation-${UUID.randomUUID()}"
        val directory = File(base.cacheDir, fixture).apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getFilesDir() = directory
            override fun getSharedPreferences(name: String, mode: Int) = base.getSharedPreferences(fixture, mode)
        }
        val owner = "music-$fixture"
        val device = "fixture-device-0001"
        val key = "$owner|$device|ABCDEFGHIJK|140|revision"
        fun args() = JSONObject().put("profileId", owner).put("deviceId", device).put("key", key)
        var notifications = 0
        val observer = ManagedMediaStore.observeChanges { notifications++ }
        // Consumer failure cannot turn an already committed storage write into a failed action.
        val brokenObserver = ManagedMediaStore.observeChanges { error("Synthetic observer failure") }
        try {
            NativeSecurity.saveGrant(context, JSONObject().put("profileId", fixture).put("musicOwner", owner).put("videoOwner", "video-$fixture"))
            ManagedMediaStore(context).use { store ->
                store.operation("begin", args().put("manifest", JSONObject().put("mediaId", "ABCDEFGHIJK").put("formatId", "140")
                    .put("revision", "revision").put("kind", "audio").put("mimeType", "audio/mp4").put("expectedBytes", 4).put("chunkSize", 4)))
                val afterBegin = notifications
                assertTrue(afterBegin > 0)
                store.operation("list", args()); store.operation("get", args())
                assertEquals(afterBegin, notifications)
                store.putJobChunk(args(), 0, byteArrayOf(1, 2, 3, 4))
                store.operation("complete", args())
                assertTrue(notifications >= afterBegin + 2)
                val beforeRemove = notifications
                store.operation("remove", args().put("confirmation", "REMOVE DOWNLOAD"))
                assertTrue(notifications > beforeRemove)
                observer.close()
                val afterClose = notifications
                store.operation("remove", args().put("confirmation", "REMOVE DOWNLOAD"))
                assertEquals(afterClose, notifications)
            }
        } finally {
            observer.close(); brokenObserver.close()
            NativeSecurity.prefs(context).edit().clear().commit()
            directory.deleteRecursively()
        }
    }
}
