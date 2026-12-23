package com.vysp3r.anthology

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class NativeStorageTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private fun owner():JSONObject {
        val owner="test-"+java.util.UUID.randomUUID().toString()
        NativeSecurity.saveGrant(context,JSONObject().put("profileId",owner).put("musicOwner",owner).put("videoOwner","video-$owner").put("token","A".repeat(43)))
        NativeSecurity.prefs(context).edit().remove("media-tree").remove("media-external").commit()
        return JSONObject().put("profileId",owner).put("deviceId","instrumentation-device")
    }
    private fun manifest(args:JSONObject,bytes:Long=8,chunk:Long=4):JSONObject {
        val key="${args.getString("profileId")}|${args.getString("deviceId")}|ABCDEFGHIJK|140|revision"
        return args.put("key",key).put("manifest",JSONObject().put("mediaId","ABCDEFGHIJK").put("formatId","140").put("revision","revision")
            .put("kind","audio").put("mimeType","audio/mp4").put("expectedBytes",bytes).put("chunkSize",chunk).put("expectedSha256","").put("chunkHashes",org.json.JSONArray())
            .put("metadata",JSONObject().put("title","Private synthetic title")))
    }
    @Test fun interruptedChunksResumeAndCompleteAtomically() {
        val args=manifest(owner()); val first=ManagedMediaStore(context)
        first.operation("begin",args)
        first.putJobChunk(args,0,byteArrayOf(1,2,3,4))
        try { first.operation("complete",args); fail("Partial media completed") } catch(_:Exception){}
        val reopened=ManagedMediaStore(context)
        assertEquals("[1]",reopened.operation("missingChunks",args).toString())
        assertEquals("partial",(reopened.operation("get",args) as JSONObject).getString("state"))
        reopened.putJobChunk(args,1,byteArrayOf(5,6,7,8))
        assertEquals("complete",(reopened.operation("complete",args) as JSONObject).getString("state"))
        assertEquals(true,reopened.operation("verify",args))
        try { reopened.putJobChunk(args,1,byteArrayOf(0,0,0,0));fail("Modified complete download") } catch(_:Exception){}
        assertEquals(true,reopened.operation("remove",args.put("confirmation","REMOVE DOWNLOAD")))
    }
    @Test fun expiredOnlineGrantStillAllowsLocalPlaybackAndSignOutLocksIt() {
        val args=manifest(owner()); val store=ManagedMediaStore(context)
        store.operation("begin",args);store.putJobChunk(args,0,byteArrayOf(1,2,3,4));store.putJobChunk(args,1,byteArrayOf(5,6,7,8));store.operation("complete",args)
        val grant=NativeSecurity.grant(context)!!.put("expiresAt",System.currentTimeMillis()-1)
        NativeSecurity.saveGrant(context,grant)
        assertNull(NativeSecurity.grant(context))
        val source=store.offline(args).second;val out=ByteArray(4)
        assertEquals(4,source.readAt(0,out,0,4));assertArrayEquals(byteArrayOf(1,2,3,4),out)
        try { NativeMusicApi.connection(context,"music",grant.getString("profileId"));fail("Expired session authorized network access") } catch(_:SecurityException) {}
        NativeSecurity.clear(context)
        try { source.readAt(0,out,0,4);fail("Sign-out left local source unlocked") } catch(_:IllegalArgumentException) {}
        source.close()
        try { store.operation("list",args);fail("Sign-out exposed saved library") } catch(_:SecurityException) {}
    }
    @Test fun profileSwitchCannotReadOrDeletePriorMedia() {
        val args=manifest(owner()); val store=ManagedMediaStore(context);store.operation("begin",args)
        owner()
        try { store.operation("get",args);fail("Other profile read native manifest") } catch(_:Exception){}
        try { store.operation("remove",args.put("confirmation","REMOVE DOWNLOAD"));fail("Other profile deleted native media") } catch(_:Exception){}
        NativeSecurity.clear(context)
        try { store.operation("list",args);fail("Signed out profile read media") } catch(_:Exception){}
    }
    private fun hash(bytes:ByteArray)=java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private fun isolatedContext()=object:android.content.ContextWrapper(context) {
        private val directory=java.io.File(context.cacheDir,"media-test-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        override fun getFilesDir()=directory
    }
    @Test fun audioAndVideoBytesArePlaintextAndCorruptionIsRejected() {
        for(kind in listOf("audio","video")) {
            val local=isolatedContext();val args=manifest(owner());val store=ManagedMediaStore(local)
            args.getJSONObject("manifest").put("kind",kind).put("mimeType","$kind/mp4")
            store.operation("begin",args)
            store.putJobChunk(args,0,byteArrayOf(1,2,3,4));store.putJobChunk(args,1,byteArrayOf(5,6,7,8))
            store.operation("complete",args)
            android.database.sqlite.SQLiteDatabase.openDatabase(java.io.File(local.filesDir,"managed-media.sqlite").path,null,0).use { db ->
                db.rawQuery("SELECT value,encoding FROM manifests",null).use { c ->
                    assertTrue(c.moveToFirst());assertEquals(0,c.getInt(1))
                    assertEquals(kind,JSONObject(String(c.getBlob(0))).getString("kind"))
                }
                db.rawQuery("SELECT location,encoding FROM chunks ORDER BY idx",null).use { c ->
                    assertTrue(c.moveToFirst());assertEquals(0,c.getInt(1))
                    val file=java.io.File(local.filesDir,"managed-chunks/${c.getString(0)}")
                    assertArrayEquals(byteArrayOf(1,2,3,4),file.readBytes())
                    assertEquals(true,ManagedMediaStore(local).operation("verify",args))
                    file.writeBytes(byteArrayOf(9,2,3,4))
                    try { store.operation("verify",args);fail("Corrupt plaintext accepted") } catch(_:Exception) {}
                }
            }
        }
    }
    @Test fun legacySchemaAndEncryptedPartialDownloadResumeWithPlaintextChunks() {
        val local=isolatedContext();val args=manifest(owner());val key=args.getString("key")
        val owner="${args.getString("profileId")}|${args.getString("deviceId")}"
        val m=JSONObject(args.getJSONObject("manifest").toString()).put("key",key).put("ownerKey",owner)
            .put("profileId",args.getString("profileId")).put("deviceId",args.getString("deviceId"))
            .put("chunkCount",2).put("storedBytes",4).put("state","partial").put("_tree","").put("_external","")
        val bytes=byteArrayOf(1,2,3,4);val name="${java.util.UUID.randomUUID()}.ghm"
        java.io.File(local.filesDir,"managed-chunks").mkdirs()
        java.io.File(local.filesDir,"managed-chunks/$name").writeBytes(NativeSecurity.encrypt(bytes,"chunk:$key:0"))
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(java.io.File(local.filesDir,"managed-media.sqlite"),null).use { db ->
            db.execSQL("CREATE TABLE manifests (id TEXT PRIMARY KEY, owner TEXT NOT NULL, value BLOB NOT NULL)")
            db.execSQL("CREATE TABLE pairs (id TEXT PRIMARY KEY, owner TEXT NOT NULL, value BLOB NOT NULL)")
            db.execSQL("CREATE TABLE chunks (id TEXT NOT NULL, idx INTEGER NOT NULL, location TEXT NOT NULL, digest TEXT NOT NULL, size INTEGER NOT NULL, PRIMARY KEY(id,idx))")
            db.execSQL("INSERT INTO manifests VALUES (?,?,?)",arrayOf(hash(key.toByteArray()),hash(owner.toByteArray()),NativeSecurity.encrypt(m.toString().toByteArray(),"manifests:${hash(key.toByteArray())}")))
            db.execSQL("INSERT INTO pairs VALUES (?,?,?)",arrayOf(hash(key.toByteArray()),hash(owner.toByteArray()),NativeSecurity.encrypt(m.toString().toByteArray(),"pairs:${hash(key.toByteArray())}")))
            db.execSQL("INSERT INTO chunks VALUES (?,?,?,?,?)",arrayOf<Any>(hash(key.toByteArray()),0,name,hash(bytes),4))
        }
        val store=ManagedMediaStore(local)
        assertEquals(1,(store.operation("list",args) as org.json.JSONArray).length())
        assertEquals(key,(store.operation("getPair",args) as JSONObject).getString("key"))
        assertEquals(1,(store.operation("listPairs",args) as org.json.JSONArray).length())
        assertEquals("[1]",store.operation("missingChunks",args).toString())
        store.putJobChunk(args,1,byteArrayOf(5,6,7,8));store.operation("complete",args)
        val reopened=ManagedMediaStore(local)
        assertEquals(true,reopened.operation("verify",args))
        assertArrayEquals(bytes,android.util.Base64.decode(reopened.operation("readPart",args.put("index",0).put("offset",0)) as String,android.util.Base64.NO_WRAP))
        android.database.sqlite.SQLiteDatabase.openDatabase(java.io.File(local.filesDir,"managed-media.sqlite").path,null,0).use { db ->
            db.rawQuery("SELECT encoding FROM chunks ORDER BY idx",null).use { c ->
                assertTrue(c.moveToFirst());assertEquals(1,c.getInt(0));assertTrue(c.moveToNext());assertEquals(0,c.getInt(0))
            }
        }
    }
    @Test fun unavailableSafFolderNeverCompletesOrDropsVerifiedInternalDownloads() {
        val args=manifest(owner());NativeSecurity.prefs(context).edit().putString("media-tree","content://missing.sd.provider/tree/missing").commit()
        val store=ManagedMediaStore(context);store.operation("begin",args)
        try{store.putJobChunk(args,0,byteArrayOf(1,2,3,4));fail("Unavailable SD write succeeded")}catch(_:Exception){}
        assertEquals("partial",(store.operation("get",args) as JSONObject).getString("state"))
        assertEquals(0L,(store.operation("get",args) as JSONObject).getLong("storedBytes"))
        try{store.operation("complete",args);fail("Unavailable SD marked complete")}catch(_:Exception){}
    }
    @Test fun appExternalStorageSurvivesPreferenceChangeAndRejectsArbitraryPaths() {
        val root=context.getExternalFilesDirs(null).filterNotNull().first()
        val args=manifest(owner()); val store=ManagedMediaStore(context)
        NativeSecurity.prefs(context).edit().putString("media-external",root.absolutePath).commit()
        val begun=store.operation("begin",args) as JSONObject
        assertFalse(begun.has("_external"))
        NativeSecurity.prefs(context).edit().remove("media-external").commit()
        store.putJobChunk(args,0,byteArrayOf(1,2,3,4))
        store.putJobChunk(args,1,byteArrayOf(5,6,7,8))
        store.operation("complete",args)
        assertEquals(true,ManagedMediaStore(context).operation("verify",args))
        assertEquals(true,store.operation("remove",args.put("confirmation","REMOVE DOWNLOAD")))
        val invalid=manifest(owner())
        NativeSecurity.prefs(context).edit().putString("media-external",context.filesDir.absolutePath).commit()
        store.operation("begin",invalid)
        try { store.putJobChunk(invalid,0,byteArrayOf(1,2,3,4)); fail("Non-external directory accepted") } catch(_:Exception) {}
        assertEquals(0L,(store.operation("get",invalid) as JSONObject).getLong("storedBytes"))
        NativeSecurity.prefs(context).edit().remove("media-external").commit()
    }
    @Test fun deletionRequiresExactConfirmation() {
        val args=manifest(owner());val store=ManagedMediaStore(context);store.operation("begin",args)
        for(value in listOf("", "yes", "remove download")){try{store.operation("remove",args.put("confirmation",value));fail("Weak deletion accepted")}catch(_:Exception){}}
        assertNotEquals(JSONObject.NULL,store.operation("get",args))
    }
}
