package com.vysp3r.anthology.features.media

import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/** Can read immediately on subscription, then at most once per two seconds while writes arrive.
 * With no changes the collector suspends: there is no idle polling or directory scan.
 * Registration precedes the initial signal so writes during the first read are retained.
 */
internal suspend fun observeLocalMedia(
    subscribe: (() -> Unit) -> java.io.Closeable,
    refreshInitially: Boolean = true,
    refresh: suspend () -> Unit,
) {
    callbackFlow {
        val subscription = subscribe { trySend(Unit) }
        if (refreshInitially) trySend(Unit)
        awaitClose { subscription.close() }
    }.conflate().collect {
        refresh()
        delay(2_000)
    }
}
