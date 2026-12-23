package com.vysp3r.anthology.sync

import org.junit.Assert.*
import org.junit.Test

class SyncErrorTest {
    @Test fun expiredAndUsedPairingCodesRequestANewInvitationBeforeAuthorizationAdvice() {
        for (code in listOf("pairing_invalid", "pairing_expired", "pairing_used")) {
            val message = SyncManager.message(SyncHttpFailure(403, code))
            assertTrue(code, message.contains("Create a new code"))
            assertFalse(code, message.contains("Forget"))
        }
    }

    @Test fun aDifferentLibraryRequiresExplicitPairingAgain() {
        val message = SyncManager.message(SyncHttpFailure(409, "group_mismatch"))
        assertTrue(message.contains("different library"))
        assertTrue(message.contains("Forget the desktop"))
        assertTrue(message.contains("pair your library again"))
    }

    @Test fun revocationStillRequiresForgettingTheOldCredential() {
        for (status in listOf(401, 403)) assertTrue(SyncManager.message(SyncHttpFailure(status, "unauthorized")).contains("no longer authorized"))
    }

    @Test fun protocolMismatchRequestsUpdatesWithoutLosingLocalChanges() {
        val message = SyncManager.message(SyncHttpFailure(426, "version_mismatch"))
        assertTrue(message.contains("different sync versions"))
        assertTrue(message.contains("Update both apps"))
    }
}
