package com.vysp3r.anthology.features.media

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import com.vysp3r.anthology.ManagedMediaStore
import com.vysp3r.anthology.NativeSecurity
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class DownloadResumeTest {
    @Test fun explicitResumePreservesLegacyChunkSizeAndExistingBytes() = runBlocking<Unit> {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val fixture = "resume-${UUID.randomUUID()}"
        val directory = File(base.cacheDir, fixture).apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = directory
            override fun getSharedPreferences(name: String, mode: Int) = base.getSharedPreferences(fixture, mode)
        }
        val device = "fixture-device-0001"
        val key = "$fixture|$device|ABCDEFGHIJK|140|revision"
        val args = JSONObject().put("profileId", fixture).put("deviceId", device).put("key", key)
        val queued = mutableListOf<JSONObject>()
        try {
            NativeSecurity.saveGrant(context, JSONObject().put("profileId", fixture).put("musicOwner", fixture).put("videoOwner", "video-$fixture"))
            val store = ManagedMediaStore(context)
            store.operation("begin", JSONObject(args.toString()).put("manifest", JSONObject().put("mediaId", "ABCDEFGHIJK").put("formatId", "140")
                .put("revision", "revision").put("kind", "audio").put("mimeType", "audio/mp4").put("expectedBytes", 8).put("chunkSize", 4)))
            store.putJobChunk(args, 0, byteArrayOf(1, 2, 3, 4))
            val downloads = MediaDownloads(context, fixture, device, "music") { queued.add(JSONObject(it.toString())) }
            val entry = requireNotNull(MediaDocuments.entry(JSONObject().put("id", "ABCDEFGHIJK").put("type", "song").put("title", "Fixture")))
            val prepared = JSONObject().put("formats", JSONArray().put(JSONObject().put("itag", 140).put("contentRevision", "revision")
                .put("contentLength", 8).put("hasAudio", true).put("hasVideo", false).put("mimeType", "audio/mp4")))
            downloads.resume(downloads.list().single())
            assertEquals(key, queued.single().getString("key"))
            queued.clear()
            downloads.enqueue(entry, prepared)
            assertEquals(1, queued.size); assertEquals(key, queued.single().getString("key"))
            val resumed = store.operation("get", args) as JSONObject
            assertEquals(4, resumed.getInt("chunkSize")); assertEquals(4, resumed.getInt("storedBytes"))
            val missing = store.operation("missingChunks", args) as JSONArray
            assertEquals(1, missing.length()); assertEquals(1, missing.getInt(0))
        } finally {
            NativeSecurity.prefs(context).edit().clear().commit()
            directory.deleteRecursively()
        }
    }
}
