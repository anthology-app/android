package com.vysp3r.anthology.features.media

import android.graphics.Bitmap
import com.vysp3r.anthology.LegacyMediaKeys
import com.vysp3r.anthology.ManagedMediaStore
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.api.NativeApiClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MediaArtworkRepositoryTest {
    @Test fun rowsReuseOneStoreAndBitmapButEpochOwnerAndCloseInvalidateAccess() = runBlocking {
        VideoPlaylistDownloadsTest.Fixture().use { fixture ->
            val context = fixture.context
            val profile = fixture.id
            NativeSecurity.prefs(context).edit().putString(LegacyMediaKeys.MUSIC_DEVICE_ID, fixture.device).commit()
            val api = NativeApiClient(context)
            // An explicit copy can adopt a cached cover but must never fetch one.
            val address = "https://i.ytimg.com/vi/ABCDEFGHIJK/hqdefault.jpg"
            val hash = java.security.MessageDigest.getInstance("SHA-256").digest(address.toByteArray())
                .joinToString("") { "%02x".format(it) }
            val file = context.cacheDir.resolve("public-artwork").apply { mkdirs() }.resolve(hash)
            fun seed() {
                val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
                try {
                    file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                } finally { bitmap.recycle() }
            }
            var epoch = 0L
            var opens = 0
            lateinit var opened: ManagedMediaStore
            val repository = MediaArtworkRepository(context, profile, api, false, { epoch }, {
                opens++
                ManagedMediaStore(context).also { opened = it }
            })
            fun song(id: String) = MediaEntry(id, "Song", "Artist", "song", true,
                JSONObject().put("artwork", address).put("manifestKey", "fixture-$id"))
            val firstSong = song("ABCDEFGHIJK")
            try {
                seed()
                val first = requireNotNull(repository.load(firstSong, "music") {})
                assertTrue(file.delete())
                assertSame(first, repository.load(firstSong, "music") {})
                assertNull(repository.load(song("LMNOPQRSTUV"), "music") {})
                seed()
                assertNotNull(repository.load(song("LMNOPQRSTUV"), "music") {})
                epoch++
                val refreshed = requireNotNull(repository.load(firstSong, "music") {})
                assertNotSame(first, refreshed)
                assertEquals(1, opens)
                NativeSecurity.saveGrant(context, JSONObject().put("profileId", "different-profile")
                    .put("musicOwner", "different-profile").put("videoOwner", "different-profile"))
                assertNull(repository.load(firstSong, "music") {})
                repository.close()
                NativeSecurity.saveGrant(context, JSONObject().put("profileId", profile)
                    .put("musicOwner", "music-$profile").put("videoOwner", "video-$profile"))
                assertNull(repository.load(firstSong, "music") {})
                val field = ManagedMediaStore::class.java.getDeclaredField("database").apply { isAccessible = true }
                val database = field.get(opened) as android.database.sqlite.SQLiteDatabase
                withTimeout(5000) { while (database.isOpen) delay(10) }
            } finally { repository.close() }
        }
    }
}
