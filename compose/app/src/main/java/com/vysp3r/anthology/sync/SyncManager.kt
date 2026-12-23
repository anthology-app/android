package com.vysp3r.anthology.sync

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.work.*
import androidx.work.ListenableWorker.Result
import com.vysp3r.anthology.NativeSecurity
import com.vysp3r.anthology.local.LocalLibrary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.security.cert.CertificateException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

enum class SyncRecovery { PAIR_AGAIN, UPDATE_APPS }

data class SyncStatus(val enabled: Boolean, val paired: Boolean, val address: String,
    val fingerprint: String, val history: Boolean, val resume: Boolean, val lastSuccess: Long,
    val pending: Int, val error: String?, val running: Boolean, val catchingUp: Boolean = false,
    val batches: Int = 0, val received: Int = 0, val lastActivity: Long = 0,
    val sharingNotice: String? = null, val receiveRemaining: Long? = null, val transferActive: Boolean = false,
    val sent: Int = 0, val sendRemaining: Int? = null, val recovery: SyncRecovery? = null)

object SyncEvents {
    private val mutable = MutableStateFlow(0L)
    val libraryRevision = mutable.asStateFlow()
    internal fun committed() { synchronized(this) { mutable.value++ } }
}

object SyncManager {
    const val LOCAL_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
    internal val operation = Mutex()
    fun preferences(context: Context) = SyncSecrets.preferences(context)
    fun hasNetworkPermission(context: Context) = Build.VERSION.SDK_INT < 37 ||
        ContextCompat.checkSelfPermission(context, LOCAL_PERMISSION) == android.content.pm.PackageManager.PERMISSION_GRANTED
    fun enabled(context: Context) = preferences(context).getBoolean("enabled", false)
    fun status(context: Context): SyncStatus {
        val prefs = preferences(context)
        return SyncStatus(prefs.getBoolean("enabled", false), prefs.getBoolean("paired", false),
            prefs.getString("address", "").orEmpty(), prefs.getString("fingerprint", "").orEmpty(),
            prefs.getBoolean("share_history", false), prefs.getBoolean("share_resume", false),
            prefs.getLong("last_success", 0), prefs.getInt("pending", 0), prefs.getString("error", null), prefs.getBoolean("running", false), prefs.getBoolean("incoming_more", false),
            prefs.getInt("transfer_batches", 0), prefs.getInt("transfer_received", 0), prefs.getLong("last_activity", 0),
            prefs.getString("sharing_notice", null), prefs.getLong("receive_remaining", -1).takeIf { it >= 0 },
            prefs.getBoolean("transfer_active", false), prefs.getInt("transfer_sent", 0),
            prefs.getInt("send_remaining", -1).takeIf { it >= 0 },
            SyncRecovery.entries.firstOrNull { it.name == prefs.getString("recovery", null) })
    }

    suspend fun setEnabled(context: Context, value: Boolean) = withContext(Dispatchers.IO) {
        val prefs = preferences(context)
        if (value) require(hasNetworkPermission(context)) { "Allow local network access to reach your desktop." }
        check(prefs.edit().putBoolean("enabled", value).putInt("generation", prefs.getInt("generation", 0) + 1)
            .putBoolean("running", false).remove("error").remove("recovery").commit())
        if (!value) SyncTransport.cancelAll()
        SyncScheduler.reconcile(context)
    }

    suspend fun sharing(context: Context, history: Boolean, resume: Boolean) = withContext(Dispatchers.IO) {
        val prefs = preferences(context)
        val backfill = history && !prefs.getBoolean("share_history", false) || resume && !prefs.getBoolean("share_resume", false)
        check(prefs.edit().putBoolean("share_history", history).putBoolean("share_resume", resume)
            .putInt("generation", prefs.getInt("generation", 0) + 1).remove("sharing_notice")
            .remove("transfer_sent").remove("send_remaining").commit())
        SyncTransport.cancelAll()
        if (backfill) {
            LocalLibrary(context).use { it.syncResetCursor() }
            prefs.edit().remove("receive_remaining").remove("transfer_received").remove("transfer_batches")
                .remove("transfer_active").remove("incoming_more").apply()
        }
        SyncScheduler.changed(context)
    }

    suspend fun pair(context: Context, text: String, addressOverride: String = "") = withContext(Dispatchers.IO) {
        operation.withLock {
            require(enabled(context)) { "Enable sync before pairing." }
            require(hasNetworkPermission(context)) { "Allow local network access to reach your desktop." }
            require(!preferences(context).getBoolean("paired", false)) { "Forget the current desktop before pairing another library." }
            val code = SyncPairing.parse(text)
            val address = if (addressOverride.isBlank()) code.address else SyncPairing.address(addressOverride)
            val generation = preferences(context).getInt("generation", 0)
            val owner = NativeSecurity.localOwner(context)?.getString("profileId") ?: error("Open your library before pairing.")
            LocalLibrary(context).use { library ->
                val device = library.syncDeviceId()
                val response = try { withTimeout(25000) { SyncTransport.post(address, code.fingerprint, "/sync/v1/pair",
                    JSONObject().put("version", 1).put("secret", code.secret).put("device_id", device)
                        .put("device_name", "${Build.MANUFACTURER} ${Build.MODEL}".take(100))) } }
                catch (_: TimeoutCancellationException) { throw java.io.IOException("Pairing timed out") }
                catch (failure: SyncHttpFailure) {
                    if (failure.status in setOf(401, 403)) throw IllegalArgumentException("The pairing code expired or was already used. Create a new code on desktop.")
                    throw failure
                }
                require(response.getString("device_id") == device && response.getString("token").matches(Regex("[A-Za-z0-9_-]{32,256}"))) {
                    "The desktop returned invalid device credentials. Create a new pairing code."
                }
                require(enabled(context) && preferences(context).getInt("generation", 0) == generation) { "Pairing was cancelled." }
                val credential = SyncCredential(address, code.fingerprint, response.getString("token"), device,
                    response.getString("group_id"), response.getString("epoch"), owner)
                library.syncAttach(credential.group, credential.epoch)
                SyncSecrets.write(context, credential)
                preferences(context).edit().remove("error").apply()
            }
        }
        SyncScheduler.reconcile(context)
    }

    suspend fun updateAddress(context: Context, address: String) = withContext(Dispatchers.IO) {
        operation.withLock {
            val credential = SyncSecrets.read(context) ?: error("Pair your desktop first.")
            SyncSecrets.write(context, credential.copy(address = SyncPairing.address(address)))
            preferences(context).edit().remove("error").remove("recovery").apply()
        }
        SyncScheduler.now(context)
    }

    suspend fun forget(context: Context) = withContext(Dispatchers.IO + NonCancellable) {
        val credential = runCatching { SyncSecrets.read(context) }.getOrNull()
        val revoke = enabled(context) && hasNetworkPermission(context)
        setEnabled(context, false)
        operation.withLock {
            // Revocation on an unreachable desktop can also be completed in desktop device settings.
            if (revoke && credential != null) runCatching { withTimeout(8000) {
                SyncTransport.post(credential.address, credential.fingerprint, "/sync/v1/disconnect", JSONObject().put("version", 1), credential.token)
            } }
            LocalLibrary(context).use { it.syncForget() }
            SyncSecrets.forget(context)
        }
    }

    internal fun error(context: Context, value: String, recovery: SyncRecovery? = null) {
        preferences(context).edit().putString("error", value).putString("recovery", recovery?.name).apply()
    }

    fun message(failure: Exception): String = when (failure) {
        is SyncHttpFailure -> when {
            failure.code in setOf("pairing_expired", "pairing_invalid", "pairing_used") -> "The pairing code expired or was already used. Create a new code on desktop."
            failure.code == "group_mismatch" -> "This desktop belongs to a different library. Forget the desktop and pair your library again."
            failure.status == 401 || failure.status == 403 -> "This device is no longer authorized. Forget the desktop and pair again."
            failure.status == 426 || failure.code in setOf("version_mismatch", "protocol_mismatch") -> "The apps use different sync versions. Update both apps."
            failure.status == 413 -> "A sync batch exceeded the limit. Update both apps and try again."
            failure.status == 400 -> "The apps could not agree on a valid sync batch. Update both apps and try again. Your local changes are kept."
            else -> "The desktop could not complete sync. Keep it open and try Sync now."
        }
        is SSLException, is CertificateException -> "The desktop certificate could not be verified. Check its fingerprint and certificate dates; pair again if the desktop identity changed."
        is SecurityException -> "Local network access is unavailable. Allow it in Android permissions and try Sync now."
        is IllegalArgumentException, is IllegalStateException -> failure.message?.takeIf { it.length < 240 && !it.contains("token", true) }
            ?: "The sync response is incompatible. Update both apps and try again."
        else -> "Desktop is unavailable. Keep Anthology open on your desktop and check its LAN or VPN address. Changes remain saved here."
    }
}

/** Persistent, battery-aware client scheduling. Disabled sync creates no transfer work. */
object SyncScheduler {
    private const val TAG = "anthology-library-sync"
    private const val NOW = "anthology-library-sync-now"
    private const val PERIODIC = "anthology-library-sync-periodic"
    internal const val CONTINUE = "anthology-library-sync-continue"
    internal const val USER_REQUESTED = "user_requested"
    private val editScheduler = Executors.newSingleThreadExecutor()
    fun work(context: Context) = WorkManager.getInstance(context).getWorkInfosByTagFlow(TAG)
    private fun constraints() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED)
        .setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()
    fun reconcile(context: Context) {
        val manager = WorkManager.getInstance(context)
        if (!SyncManager.enabled(context) || !SyncManager.status(context).paired || !SyncManager.hasNetworkPermission(context)) {
            manager.cancelAllWorkByTag(TAG)
            return
        }
        val periodic = PeriodicWorkRequestBuilder<LibrarySyncWorker>(15, TimeUnit.MINUTES, 5, TimeUnit.MINUTES)
            .setConstraints(constraints()).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).addTag(TAG).build()
        manager.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, periodic)
        enqueue(context, 0)
    }
    fun changed(context: Context) {
        val app = context.applicationContext
        if (!canSchedule(app)) return
        editScheduler.execute {
            if (!canSchedule(app)) return@execute
            val manager = WorkManager.getInstance(app)
            try {
                // A queued worker will see the committed edit. A running worker may
                // already have made its final outbox read and needs a successor.
                val work = manager.getWorkInfosForUniqueWork(NOW).get()
                if (work.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }) return@execute
                if (!canSchedule(app)) return@execute
                val followUp = request(5, false)
                manager.enqueueUniqueWork(NOW, ExistingWorkPolicy.APPEND_OR_REPLACE, followUp).result.get()
                if (!canSchedule(app)) manager.cancelWorkById(followUp.id)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (_: ExecutionException) {
                Log.w("LibrarySync", "Could not schedule a follow-up sync")
            }
        }
    }
    /** Explicit user intent replaces a pending backoff; automatic edits still coalesce. */
    fun now(context: Context) {
        if (!canSchedule(context)) return
        val manager = WorkManager.getInstance(context)
        manager.cancelUniqueWork(CONTINUE)
        manager.enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE, request(0, true))
    }
    private fun canSchedule(context: Context) = SyncManager.enabled(context) && SyncManager.status(context).paired && SyncManager.hasNetworkPermission(context)
    private fun request(delay: Long, userRequested: Boolean): OneTimeWorkRequest = OneTimeWorkRequestBuilder<LibrarySyncWorker>()
        // Manual LAN/VPN sync also works without a validated internet connection or
        // BatteryNotLow. Automatic work retains its existing battery/storage policy.
        .setConstraints(if (userRequested) Constraints.NONE else constraints())
        .setInputData(workDataOf(USER_REQUESTED to userRequested))
        .setInitialDelay(delay, TimeUnit.SECONDS).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).addTag(TAG).build()
    internal fun continueCatchUp(context: Context, userRequested: Boolean) {
        if (!canSchedule(context)) return
        // KEEP would discard this request while its predecessor is still running.
        // A durable chain gives each successful bounded session an immediate successor.
        WorkManager.getInstance(context).enqueueUniqueWork(CONTINUE, ExistingWorkPolicy.APPEND_OR_REPLACE, request(0, userRequested))
    }
    private fun enqueue(context: Context, delay: Long) {
        if (!SyncManager.enabled(context) || !SyncManager.status(context).paired || !SyncManager.hasNetworkPermission(context)) return
        WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, request(delay, false))
    }
}

class LibrarySyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = LibrarySyncSession.run(applicationContext, runAttemptCount, inputData.getBoolean(SyncScheduler.USER_REQUESTED, false))
}

/** The bounded transfer session is also callable by local interoperability fixtures. */
internal object LibrarySyncSession {
    suspend fun run(context: Context, runAttemptCount: Int = 0, userRequested: Boolean = false,
        exchange: suspend (SyncCredential, JSONObject) -> JSONObject = { credential, request ->
            SyncTransport.post(credential.address, credential.fingerprint, "/sync/v1/exchange", request, credential.token)
        }, continuation: ((Boolean) -> Unit)? = null, sessionTimeoutMillis: Long = 90000): ListenableWorker.Result = withContext(Dispatchers.IO) {
        require(sessionTimeoutMillis in 1..90000)
        if (!SyncManager.enabled(context)) return@withContext Result.success()
        if (!SyncManager.hasNetworkPermission(context)) {
            SyncManager.error(context, "Allow local network access in Sync settings to reach your desktop.")
            return@withContext Result.failure()
        }
        SyncManager.operation.withLock {
            val prefs = SyncManager.preferences(context)
            val generation = prefs.getInt("generation", 0)
            fun current() = SyncManager.enabled(context) && prefs.getInt("generation", 0) == generation
            if (!current() || (!userRequested && SyncManager.status(context).recovery != null))
                return@withLock Result.success()
            prefs.edit().putBoolean("running", true).apply()
            var committedThisRun = false
            try {
                val credential = SyncSecrets.read(context) ?: return@withLock Result.success()
                require(credential.owner == NativeSecurity.localOwner(context)?.optString("profileId")) {
                    "Library ownership changed. Forget this pairing and pair your desktop again."
                }
                var more = false
                var recoveredEpoch = false
                var hostPrivacy: String? = null
                // Negotiate fresh host consent before transmitting activity or
                // catalog metadata authorized only by that activity on each run.
                var negotiatedHistory = false
                var negotiatedResume = false
                var sharingNegotiated = false
                val resuming = prefs.getBoolean("transfer_active", false) || prefs.getBoolean("incoming_more", false)
                var batches = if (resuming) prefs.getInt("transfer_batches", 0) else 0
                var received = if (resuming) prefs.getInt("transfer_received", 0) else 0
                var sent = if (resuming) prefs.getInt("transfer_sent", 0) else 0
                var uploadCountKnown = resuming && prefs.contains("send_remaining")
                if (!resuming) prefs.edit().remove("transfer_sent").remove("send_remaining").apply()
                withTimeout(sessionTimeoutMillis) {
                    LocalLibrary(context).use { library ->
                        repeat(12) {
                            if (!current()) return@withTimeout
                            val options = SyncManager.status(context)
                            val request = library.syncRequest(options.history && negotiatedHistory, options.resume && negotiatedResume)
                                .put("version", 1).put("share_history", options.history).put("share_resume", options.resume)
                            if (!request.has("group_id")) request.put("group_id", credential.group)
                            if (!request.has("epoch")) request.put("epoch", credential.epoch)
                            val outgoing = request.getJSONArray("changes")
                            val uploadComplete = outgoing.length() == 0 &&
                                (sharingNegotiated || (!options.history && !options.resume))
                            request.put("upload_complete", uploadComplete)
                            if (!uploadCountKnown) {
                                val pending = library.syncPending()
                                prefs.edit().putInt("send_remaining", pending).putInt("pending", pending)
                                    .putBoolean("transfer_active", resuming || pending > 0).apply()
                                uploadCountKnown = true
                            }
                            val response = try { exchange(credential, request) }
                            catch (failure: SyncHttpFailure) {
                                val reset = failure.response
                                if (failure.status == 409 && failure.recovery == null && !recoveredEpoch && reset != null && reset.optString("group_id") == credential.group &&
                                    reset.optString("epoch").isNotBlank()) {
                                    library.syncAttach(credential.group, reset.getString("epoch"))
                                    SyncSecrets.write(context, credential.copy(epoch = reset.getString("epoch")))
                                    recoveredEpoch = true; more = true; negotiatedHistory = false; negotiatedResume = false; sharingNegotiated = false
                                    received = 0; batches = 0; sent = 0; uploadCountKnown = false
                                    prefs.edit().remove("receive_remaining").remove("transfer_received").remove("transfer_batches")
                                        .remove("transfer_sent").remove("send_remaining").apply()
                                    return@repeat
                                }
                                throw failure
                            }
                            if (response.getString("group_id") != credential.group)
                                throw SyncHttpFailure(409, "group_mismatch")
                            if (!current()) return@withTimeout
                            require(!response.optBoolean("more") || response.optBoolean("reset") || response.getLong("cursor") > request.getLong("cursor")) {
                                "Desktop catch-up stopped advancing. Keep desktop open, update both apps and try Sync now. Saved transfer progress is retained."
                            }
                            val effectiveHistory = options.history && response.optBoolean("share_history", false)
                            val effectiveResume = options.resume && response.optBoolean("share_resume", false)
                            // Apply with this response's negotiated choices; the desktop may have
                            // enabled a previously withheld category and reset its cursor.
                            library.syncApply(response, effectiveHistory, effectiveResume)
                            committedThisRun = true
                            if (response.optBoolean("reset")) {
                                SyncSecrets.write(context, credential.copy(epoch = response.getString("epoch")))
                                received = 0; batches = 0; sent = 0
                            }
                            if (!response.optBoolean("more")) SyncEvents.committed()
                            negotiatedHistory = effectiveHistory; negotiatedResume = effectiveResume; sharingNegotiated = true
                            val withheld = listOfNotNull("history".takeIf { options.history && !effectiveHistory },
                                "playback progress".takeIf { options.resume && !effectiveResume })
                            hostPrivacy = withheld.takeIf { it.isNotEmpty() }?.let {
                                "Sharing is off on Desktop for ${it.joinToString(" and ")}. Enable it there to share this activity."
                            }
                            val remaining = library.syncPending()
                            val acknowledgements = response.getJSONArray("ack")
                            val acknowledged = (0 until acknowledgements.length()).mapTo(mutableSetOf()) { acknowledgements.getString(it) }
                            sent += (0 until outgoing.length()).count { outgoing.getJSONObject(it).getString("id") in acknowledged }
                            if (!current()) return@withTimeout
                            // A final empty exchange durably acknowledges the just-applied cursor.
                            val needsAck = response.getLong("cursor") > request.optLong("ack", 0)
                            val receiving = response.optBoolean("more")
                            val needsCompletion = response.has("complete") && !response.getBoolean("complete")
                            more = receiving || remaining > 0 || needsAck
                            require(!needsCompletion || more || !uploadComplete || response.optBoolean("reset")) {
                                "Desktop could not confirm sync completion. Update both apps and try Sync now."
                            }
                            more = more || needsCompletion
                            val receiveRemaining = if (receiving)
                                response.optLong("remaining", -1).takeIf { it in 0..9007199254740991L } ?: -1
                            else 0
                            batches++; received += response.getJSONArray("changes").length()
                            prefs.edit().putInt("pending", remaining).putBoolean("incoming_more", receiving)
                                .putLong("receive_remaining", receiveRemaining).putBoolean("transfer_active", more)
                                .putInt("transfer_batches", batches).putInt("transfer_received", received)
                                .putInt("transfer_sent", sent).putInt("send_remaining", remaining)
                                .putLong("last_activity", System.currentTimeMillis()).remove("error").remove("recovery")
                                .putString("sharing_notice", hostPrivacy).apply()
                            if (!more) return@withTimeout
                        }
                    }
                }
                if (!current()) return@withLock Result.success()
                val pending = LocalLibrary(context).use { it.syncPending() }
                val update = prefs.edit().putInt("pending", pending).remove("error").remove("recovery").putString("sharing_notice", hostPrivacy)
                if (!more) update.putLong("last_success", System.currentTimeMillis())
                update.apply()
                if (more) {
                    if (continuation != null) continuation(userRequested) else SyncScheduler.continueCatchUp(context, userRequested)
                }
                Result.success()
            } catch (_: TimeoutCancellationException) {
                if (current() && committedThisRun) {
                    // The time budget is another bounded yield when earlier pages
                    // committed successfully; large libraries must not consume retries.
                    prefs.edit().remove("error").apply()
                    if (continuation != null) continuation(userRequested) else SyncScheduler.continueCatchUp(context, userRequested)
                    return@withLock Result.success()
                }
                if (current()) SyncManager.error(context, if (runAttemptCount < 5)
                    "Sync is taking longer than expected. Saved transfer progress is kept; Android will retry. Use Sync now to retry immediately."
                    else "Sync timed out repeatedly. Saved transfer progress is kept. Keep desktop open and tap Sync now to retry.")
                if (current() && runAttemptCount < 5) Result.retry() else Result.failure()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                val recovery = (failure as? SyncHttpFailure)?.recovery
                val permanent = recovery != null || failure is SSLException || failure is CertificateException ||
                    failure is IllegalArgumentException || failure is IllegalStateException ||
                    failure is SyncHttpFailure && failure.status in setOf(400, 413)
                if (current()) {
                    val retryMessage = if (!permanent && runAttemptCount >= 5) " Automatic retries stopped; tap Sync now to retry." else ""
                    SyncManager.error(context, SyncManager.message(failure) + retryMessage, recovery)
                }
                if (!current() || permanent || runAttemptCount >= 5) Result.failure() else Result.retry()
            } finally { prefs.edit().putBoolean("running", false).apply() }
        }
    }
}
