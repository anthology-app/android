package com.vysp3r.anthology

import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class MusicArtworkTest {
    @Test fun localAudioRequestsArtworkOnlyWithOnlineAuthorization() {
        val context=androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val owner="artwork-${java.util.UUID.randomUUID()}"
        val service=MusicPlaybackService()
        android.content.ContextWrapper::class.java.getDeclaredMethod("attachBaseContext",android.content.Context::class.java).apply { isAccessible=true }.invoke(service,context)
        fun field(name:String)=MusicPlaybackService::class.java.getDeclaredField(name).apply { isAccessible=true }
        fun invoke(name:String)=MusicPlaybackService::class.java.getDeclaredMethod(name).apply { isAccessible=true }.invoke(service)
        val executor=field("maintenance").get(service) as java.util.concurrent.ExecutorService
        // Hold both workers so the test observes scheduling without contacting a server.
        val release=java.util.concurrent.CountDownLatch(1)
        val ready=java.util.concurrent.CountDownLatch(2)
        repeat(2) { executor.submit { ready.countDown();release.await() } }
        assertTrue(ready.await(5,java.util.concurrent.TimeUnit.SECONDS))
        try {
            field("profile").set(service,owner)
            field("item").set(service,org.json.JSONObject().put("id","ABCDEFGHIJK"))
            field("localSource").setBoolean(service,true)
            for (offline in listOf(false,true)) {
                field("offline").setBoolean(service,offline)
                NativeSecurity.saveGrant(context,org.json.JSONObject().put("profileId",owner).put("musicOwner",owner).put("token","A".repeat(43)).put("expiresAt",System.currentTimeMillis()+60000))
                invoke("loadArtwork")
                assertNotNull("Local audio must schedule system artwork",field("artworkTask").get(service))
                invoke("clearArtwork")
                field("networkAvailable").setBoolean(service,false)
                invoke("loadArtwork");assertNotNull("Offline playback still reads saved artwork",field("artworkTask").get(service));invoke("clearArtwork")
                field("networkAvailable").setBoolean(service,true)
                NativeSecurity.saveGrant(context,org.json.JSONObject().put("profileId",owner).put("musicOwner",owner).put("token","A".repeat(43)).put("expiresAt",1))
                invoke("loadArtwork");assertNotNull("Local-only playback still reads saved artwork",field("artworkTask").get(service));invoke("clearArtwork")
            }
        } finally {
            invoke("clearArtwork");executor.shutdownNow();release.countDown()
            (field("worker").get(service) as java.util.concurrent.ExecutorService).shutdownNow()
            (field("buffering").get(service) as java.util.concurrent.ExecutorService).shutdownNow()
            NativeSecurity.clear(context)
        }
    }
    @Test fun artworkAcceptsPublicThumbnailsWithoutBackendCapabilities() {
        val address = "https://i.ytimg.com/vi/ABCDEFGHIJK/hqdefault.jpg"
        assertEquals(address, MusicArtwork.relay(address))
        for (url in listOf("https://evil.example/image", "/api/dashboard-youtube-music/artwork/" + "a".repeat(32),
            "https://ytimg.com.evil.example/image", "https://user@i.ytimg.com/image")) assertNull(MusicArtwork.relay(url))
    }
    @Test fun indexedArtworkFindsExistingEncryptedManifestsByMedia() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val profile = "artwork-index-${UUID.randomUUID()}"
        val device = "artwork-fixture-device"
        val media = "ARTWORK0001"
        val key = "$profile|$device|$media|140|fixture"
        val keyHash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        val args = JSONObject().put("profileId", profile).put("deviceId", device).put("key", key)
        NativeSecurity.saveGrant(context, JSONObject().put("profileId", profile).put("musicOwner", profile).put("videoOwner", "$profile-video"))

        try {
            ManagedMediaStore(context).use { store ->
                val manifest = JSONObject().put("mediaId", media).put("formatId", "140").put("revision", "fixture")
                    .put("kind", "audio").put("mimeType", "audio/mp4").put("expectedBytes", 8).put("chunkSize", 8)
                store.operation("begin", JSONObject(args.toString()).put("manifest", manifest))
                val cover = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
                try { assertTrue(store.saveMusicArtwork(profile, device, store.musicArtworkTargets(profile, device, media), cover)) }
                finally { cover.recycle() }
                val artwork = requireNotNull(store.musicArtwork(profile, device, media))

                SQLiteDatabase.openDatabase(File(context.filesDir, "managed-media.sqlite").path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                    val plaintext = db.rawQuery("SELECT value FROM manifests WHERE id=?", arrayOf(keyHash)).use { cursor ->
                        assertTrue(cursor.moveToFirst())
                        cursor.getBlob(0)
                    }
                    val encrypted = NativeSecurity.encrypt(plaintext, "manifests:$keyHash")
                    db.execSQL("UPDATE manifests SET value=?,encoding=1,audio_lookup=NULL WHERE id=?", arrayOf(encrypted, keyHash))
                }
                assertNull(store.musicArtwork(profile, device, "ARTWORK0002"))
                assertEquals(setOf(key), store.musicArtworkTargets(profile, device, media).keys)
                assertArrayEquals(artwork, store.musicArtwork(profile, device, media))
            }
        } finally {
            ManagedMediaStore(context).use {
                it.operation("cleanup", JSONObject(args.toString()).put("confirmation", "REMOVE ALL DEVICE MEDIA"))
            }
            NativeSecurity.clear(context)
        }
    }

    @Test fun bitmapIsBoundedForSystemMedia() {
        val original=Bitmap.createBitmap(1024,1024,Bitmap.Config.ARGB_8888)
        val output=ByteArrayOutputStream();original.compress(Bitmap.CompressFormat.PNG,100,output);original.recycle()
        val result=MusicArtwork.decode(output.toByteArray())!!
        assertTrue(result.width<=512 && result.height<=512);result.recycle()
        for(bytes in listOf(byteArrayOf(1,2,3),ByteArray(1048577))) {
            try { MusicArtwork.decode(bytes);fail("Invalid image accepted") } catch(_:IllegalArgumentException) { }
        }
    }
}
