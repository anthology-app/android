package com.vysp3r.anthology.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.vysp3r.anthology.api.NativeApiException
import com.vysp3r.anthology.api.NativeWriteUncertainException
import java.io.IOException
import java.net.SocketTimeoutException

/** Only supplied where the global connection row is actually visible. */
val LocalConnectionNoticeShown = staticCompositionLocalOf { false }

private val repeatedConnectionMessages = setOf(
    "Could not connect to the media provider. Check your internet connection and try again.",
    "The request took too long. Check your connection and try again.",
    "This public content is unavailable without an account."
)

@Composable
fun requestStatusVisible(message: String, isError: Boolean = false): Boolean =
    shouldShowRequestStatus(message, isError, LocalConnectionNoticeShown.current)

internal fun shouldShowRequestStatus(message: String, isError: Boolean, connectionNoticeShown: Boolean): Boolean =
    message.isNotBlank() && !(isError && connectionNoticeShown && message in repeatedConnectionMessages)

/** Present bounded, local copy; exception messages can contain private URLs or server details. */
fun requestFailureMessage(failure: Exception, mayHaveChangedState: Boolean = false): String = when {
    failure is NativeWriteUncertainException && mayHaveChangedState ->
        "The change could not be confirmed. Check the current state before trying again."
    failure is NativeWriteUncertainException ->
        "The request could not be completed. Check your connection and try loading again."
    failure is NativeApiException && failure.code == "request_authorization_rejected" ->
        "This public content is unavailable without an account."
    failure is NativeApiException && failure.code == "authorization_unconfirmed" ->
        "The media provider could not be reached. Check your internet connection and try again."
    failure is NativeApiException -> when (failure.status) {
        401, 403 -> "This public content is unavailable without an account."
        404, 410 -> "This item is no longer available. Reload the list to see what is available."
        409 -> "The current state has changed. Reload it before making another change."
        429 -> "Too many requests. Wait a moment before trying again."
        in 500..599 -> "The service is temporarily unavailable. Try again later."
        else -> "The request could not be completed. Reload the current view before trying again."
    }
    mayHaveChangedState -> "The action could not be completed. Check the current state before trying again."
    failure is javax.net.ssl.SSLException -> "The secure connection could not be verified. Check the device clock or server certificate."
    failure is SocketTimeoutException -> "The request took too long. Check your connection and try again."
    failure is IOException -> "Could not connect to the media provider. Check your internet connection and try again."
    else -> "This content could not be loaded. Try loading it again."
}

@Composable
fun RequestStatus(message: String, modifier: Modifier = Modifier, isError: Boolean = false) {
    // Never hide app-specific, TLS, missing-cache or uncertain-write feedback.
    if (!requestStatusVisible(message, isError)) return
    Text(message, modifier=modifier.semantics { liveRegion=LiveRegionMode.Polite },
        color=if(isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        style=MaterialTheme.typography.bodyMedium)
}
