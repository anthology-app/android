package com.vysp3r.anthology.api

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class NativeOperationJournalTest {
    @Test fun restartRetainsUncertaintyAndProfileIsolationWithoutRequestBodies() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(base.cacheDir, "synthetic-operations-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) { override fun getFilesDir() = directory }
        val id = NativeApiClient.newOperationId()
        val body = "synthetic mail body must never be persisted".toByteArray()
        try {
            NativeOperationJournal(context).use { journal ->
                journal.begin("fixture-profile", id, "mail", "send", body)
                assertEquals("pending", journal.pending("fixture-profile").single().status)
                assertTrue(journal.pending("different-profile").isEmpty())
            }
            NativeOperationJournal(context).use { journal ->
                journal.recoverInterrupted()
                assertEquals("uncertain", journal.pending("fixture-profile").single().status)
                try { journal.begin("fixture-profile", id, "mail", "send", body); fail("Uncertain operation was replayed") }
                catch (failure: NativeWriteUncertainException) { assertEquals(id, failure.operationId) }
                try { journal.begin("fixture-profile", id, "mail", "send", "different request".toByteArray()); fail("Identifier reused") }
                catch (_: IllegalArgumentException) { }
                journal.finish("fixture-profile", id, true)
                journal.finish("fixture-profile", id, false)
                assertTrue(journal.pending("fixture-profile").isEmpty())
            }
            directory.listFiles()?.filter { it.isFile }?.forEach { file ->
                assertFalse("Request body reached durable storage", file.readBytes().toString(Charsets.ISO_8859_1).contains(String(body)))
            }
        } finally { body.fill(0); directory.deleteRecursively() }
    }
}
