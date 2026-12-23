package com.vysp3r.anthology.ui

import com.vysp3r.anthology.api.NativeApiException
import com.vysp3r.anthology.api.NativeWriteUncertainException
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class RequestStatusTest {
    @Test fun privateTransportAndServerDetailsNeverBecomeUserCopy() {
        val privateDetail = "https://private.example/media?token=secret"
        for (failure in listOf(IOException(privateDetail), IllegalStateException(privateDetail),
            NativeApiException(503, privateDetail, true, message=privateDetail))) {
            assertFalse(requestFailureMessage(failure).contains(privateDetail))
            assertFalse(requestFailureMessage(failure, true).contains(privateDetail))
        }
    }
    @Test fun uncertainMutationsRequireInspectionInsteadOfRetryAdvice() {
        val failure = NativeWriteUncertainException("synthetic", IOException("private"))
        assertTrue(requestFailureMessage(failure, true).contains("Check the current state"))
        assertFalse(requestFailureMessage(failure, true).contains("try loading again"))
        assertTrue(requestFailureMessage(failure).contains("try loading again"))
        assertTrue(shouldShowRequestStatus(requestFailureMessage(failure, true), true, true))
        assertTrue(shouldShowRequestStatus(requestFailureMessage(IOException("offline"), true), true, true))
        assertFalse(shouldShowRequestStatus(requestFailureMessage(IOException("offline")), true, true))
        assertTrue(shouldShowRequestStatus(requestFailureMessage(IOException("offline")), true, false))
        assertTrue(shouldShowRequestStatus("No saved content on this device", true, true))
        assertTrue(shouldShowRequestStatus(requestFailureMessage(javax.net.ssl.SSLException("private")), true, true))
        assertTrue(shouldShowRequestStatus(requestFailureMessage(NativeApiException(503, "unavailable", true)), true, true))
    }
    @Test fun unavailablePublicContentConflictAndRateLimitsHaveDistinctRecovery() {
        assertTrue(requestFailureMessage(NativeApiException(401, "expired", false)).contains("unavailable without an account"))
        assertFalse(requestFailureMessage(NativeApiException(401, "request_authorization_rejected", false)).contains("expired"))
        assertFalse(requestFailureMessage(NativeApiException(401, "authorization_unconfirmed", false)).contains("expired"))
        assertTrue(requestFailureMessage(NativeApiException(409, "conflict", false)).contains("before making another change"))
        assertTrue(requestFailureMessage(NativeApiException(429, "limited", true)).contains("Wait"))
    }
}
