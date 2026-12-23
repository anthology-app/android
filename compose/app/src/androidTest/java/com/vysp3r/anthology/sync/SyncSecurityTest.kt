package com.vysp3r.anthology.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit

/** Synthetic device credentials only. No test contacts a provider or production service. */
class SyncSecurityTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    @After fun cleanup() = runBlocking { SyncManager.setEnabled(context, false); SyncSecrets.forget(context) }

    @Test fun credentialIsEncryptedByKeystoreAndExplicitForgetRemovesIt() {
        val value = SyncCredential("https://127.0.0.1:8743", "1".repeat(64), "synthetic-device-token-" + "2".repeat(40),
            "3".repeat(32), "4".repeat(32), "5".repeat(32), "synthetic-owner")
        SyncSecrets.write(context, value)
        val encrypted = SyncSecrets.preferences(context).getString("credential", null)!!
        assertFalse(encrypted.contains(value.token)); assertFalse(encrypted.contains(value.owner))
        assertEquals(value, SyncSecrets.read(context))
        SyncSecrets.forget(context)
        assertNull(SyncSecrets.read(context)); assertFalse(SyncManager.status(context).paired)
    }

    @Test fun disabledSyncSchedulesNoTransfers() = runBlocking {
        SyncSecrets.preferences(context).edit().clear().commit()
        SyncManager.setEnabled(context, false)
        SyncScheduler.changed(context); SyncScheduler.now(context); SyncScheduler.reconcile(context)
        val work = WorkManager.getInstance(context).getWorkInfosByTag("anthology-library-sync").get(5, TimeUnit.SECONDS)
        assertTrue(work.none { !it.state.isFinished })
        assertFalse(SyncManager.enabled(context))
    }
}
