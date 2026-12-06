package com.meowtaversegames.cadence

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.google.android.gms.tasks.Task
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.TransactionOptions
import com.meowtaversegames.cadence.core.focus.*
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** SDK adapter. Listener/UI/cache state belongs to main; transaction functions run on SDK workers. */
class FocusSync(private val context: Context, private val store: LocalStore,
    private val changed: (FocusFields?, FocusFields?) -> Unit) {
    var current by mutableStateOf(store.focus.current)
        private set
    private var writeState by mutableStateOf(FocusWriteState())
    val writing: Boolean get() = writeState.writing
    val writeProblem: String? get() = writeState.problem
    var syncProblem by mutableStateOf<String?>(null)
        private set
    private var auth: FirebaseAuth? = null
    private var db: FirebaseFirestore? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private var refreshJob: Job? = null
    private var writeJob: Job? = null
    private var errorJob: Job? = null
    private var uid: String? = null
    private var registered = false
    private var lastCleanup: Pair<String?, Long?>? = null
    private val accountGeneration = java.util.concurrent.atomic.AtomicLong()
    private val controller = FocusListenerController({ auth?.currentUser?.uid }, { account, callbacks ->
        val registration = reference(account).addSnapshotListener(context.mainExecutor, MetadataChanges.INCLUDE) { snapshot, error ->
            if (error != null) callbacks.error(listenerErrorCode(error, error.code.name))
            else if (snapshot != null) callbacks.snapshot(focusFields(snapshot.data), snapshot.metadata.isFromCache)
        }
        val remove: () -> Unit = { registration.remove() }
        remove
    }, { delay, callback ->
        val action = Runnable { callback() }
        handler.postDelayed(action, delay)
        val cancel: () -> Unit = { handler.removeCallbacks(action) }
        cancel
    }, ::accept, { syncProblem = it })
    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_USER_PRESENT) foreground()
        }
    }

    fun initialize(authentication: FirebaseAuth, firestore: FirebaseFirestore) {
        auth = authentication; db = firestore
        if (!registered) {
            ContextCompat.registerReceiver(context, unlockReceiver, IntentFilter(Intent.ACTION_USER_PRESENT),
                ContextCompat.RECEIVER_NOT_EXPORTED)
            registered = true
        }
    }

    fun accountChanged(next: String?) {
        if (uid != next) {
            uid = next
            accountGeneration.incrementAndGet()
            lastCleanup = null
            refreshJob?.cancel(); writeJob?.cancel(); errorJob?.cancel()
            writeState = FocusWriteState()
        }
        controller.accountChanged(next)
    }

    private fun accept(fields: FocusFields?) {
        val before = current
        if (store.focus.accept(fields, System.currentTimeMillis())) {
            current = store.focus.current
            changed(before, current)
        }
    }

    fun foreground() {
        if (db == null) return
        accountChanged(auth?.currentUser?.uid)
        controller.resume()
        if (refreshJob?.isActive == true) return
        val ticket = controller.readTicket() ?: return
        refreshJob = scope.launch {
            try { controller.serverResult(ticket, readServer(ticket.uid)) }
            catch (_: TimeoutCancellationException) { store.log("focus_refresh_timeout") }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { store.log("focus_refresh_failed") }
        }
    }

    private fun reference(account: String) = db!!.collection("users").document(account).collection("focus").document("current")
    private fun record(account: String, id: String) = db!!.collection("users").document(account).collection("focusSessions").document(id)
    private suspend fun readServer(account: String): FocusFields? = withTimeout(5_000) {
        focusFields(reference(account).get(Source.SERVER).awaitFocus().data)
    }
    private suspend fun recordExists(account: String, id: String?): Boolean = id != null && withTimeout(5_000) {
        record(account, id).get(Source.SERVER).awaitFocus().exists()
    }

    fun start(phase: String, minutes: Int) {
        val ticket = controller.readTicket() ?: return
        if (!canStartFocus(auth?.currentUser != null, current, System.currentTimeMillis(), writing)) return
        if ((phase to minutes) !in setOf("focus" to 25, "focus" to 50, "break" to 5, "break" to 10)) return
        writeState = FocusWriteState(writing = true); errorJob?.cancel()
        writeJob = scope.launch {
            try {
                val result = awaitFocusStart { write(ticket, phase, minutes) }
                if (controller.accepts(ticket)) {
                    writeState = result
                    if (result.problem != null) clearWriteProblemLater()
                }
            }
            catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) {
                if (controller.accepts(ticket)) {
                    val rejection = generateSequence<Throwable>(error) { it.cause }.filterIsInstance<FocusWriteRejected>().firstOrNull()
                    val code = rejection?.reason ?: when (error) {
                        is FirebaseFirestoreException -> error.code.name
                        is FocusWriteRejected -> error.reason
                        is FocusReadTimeout -> "DEADLINE_EXCEEDED"
                        else -> null
                    }
                    writeState = FocusWriteState(problem = focusWriteFailure(code))
                    store.log("focus_write_failed")
                    clearWriteProblemLater()
                }
            } finally { if (controller.accepts(ticket)) writeState = writeState.copy(writing = false) }
        }
    }

    private fun clearWriteProblemLater() {
        errorJob = scope.launch { delay(8_000); writeState = writeState.copy(problem = null) }
    }

    private suspend fun write(ticket: FocusListenerController.ReadTicket, phase: String, minutes: Int) {
        var startId = Focus.newSessionId(System.currentTimeMillis())
        var skipRecord: String? = null
        var retries = 0
        var waited = false
        while (controller.accepts(ticket)) {
            val attempt = AtomicReference<FocusAttempt?>()
            try {
                transaction(ticket, FocusOperation.Start(phase, minutes, startId), skipRecord, attempt)
                foreground()
                return
            } catch (error: FirebaseFirestoreException) {
                if (error.code != FirebaseFirestoreException.Code.PERMISSION_DENIED) throw error
                val previous = attempt.get() ?: throw error
                var fresh = retryRead(ticket)
                var choice = focusRetry(previous, fresh, System.currentTimeMillis(), retries, waited)
                if (choice == FocusRetry.CHECK_RECORDS) {
                    val oldExists = retryRecord(ticket, previous.recordId)
                    val newExists = retryRecord(ticket, previous.startId)
                    choice = focusRetry(previous, fresh, System.currentTimeMillis(), retries, waited, true,
                        oldExists, newExists, skipRecord == previous.recordId && skipRecord != null)
                    if (choice == FocusRetry.REPAIR_RECORDS) {
                        if (oldExists) skipRecord = previous.recordId
                        if (newExists) startId = Focus.newSessionId(System.currentTimeMillis())
                    }
                }
                when (choice) {
                    FocusRetry.RELOAD -> skipRecord = null
                    FocusRetry.REPAIR_RECORDS -> Unit
                    FocusRetry.WAIT_FOR_BOUNDARY -> {
                        waited = true
                        delay(2_000)
                        fresh = retryRead(ticket)
                        if (!canStartFocus(true, fresh, System.currentTimeMillis())) throw FocusWriteRejected("not_applicable")
                    }
                    else -> throw error
                }
                retries++
            }
        }
        throw FocusWriteRejected("UNAUTHENTICATED")
    }

    private suspend fun retryRead(ticket: FocusListenerController.ReadTicket): FocusFields? {
        checkAccount(ticket)
        return try { readServer(ticket.uid) } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive() // Preserve the outer 15-second deadline / account cancellation.
            throw FocusReadTimeout()
        }
    }
    private suspend fun retryRecord(ticket: FocusListenerController.ReadTicket, id: String?): Boolean {
        checkAccount(ticket)
        return try { recordExists(ticket.uid, id) } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive() // Preserve the outer 15-second deadline / account cancellation.
            throw FocusReadTimeout()
        }
    }
    private fun checkAccount(ticket: FocusListenerController.ReadTicket) {
        if (!controller.accepts(ticket)) throw FocusWriteRejected("UNAUTHENTICATED")
    }

    private suspend fun transaction(ticket: FocusListenerController.ReadTicket, operation: FocusOperation,
        skipRecord: String?, attempt: AtomicReference<FocusAttempt?>) {
        checkAccount(ticket)
        val database = db ?: throw FocusWriteRejected("UNAUTHENTICATED")
        val authentication = auth!!
        val generation = accountGeneration.get()
        // Clean has one SDK attempt too. Starts can use SDK conflict retries, each rechecking the block.
        val options = TransactionOptions.Builder().setMaxAttempts(if (operation == FocusOperation.Clean) 1 else 5).build()
        database.runTransaction(options) { tx ->
            if (accountGeneration.get() != generation || authentication.currentUser?.uid != ticket.uid) throw FocusWriteRejected("UNAUTHENTICATED")
            val ref = reference(ticket.uid)
            val fields = focusFields(tx.get(ref).data)
            val now = System.currentTimeMillis()
            if (operation is FocusOperation.Start && !canStartFocus(true, fields, now)) throw FocusWriteRejected("not_applicable")
            val result = Focus.apply(fields, now, "android", operation)
            if (result !is FocusResult.Applied) throw FocusWriteRejected((result as FocusResult.Rejected).reason)
            attempt.set(FocusAttempt(fields, now, (operation as? FocusOperation.Start)?.sessionId, result.record?.sessionId))
            tx.set(ref, focusFirestoreValues(result.current))
            result.record?.takeUnless { it.sessionId == skipRecord }?.let {
                tx.set(record(ticket.uid, it.sessionId), focusFirestoreValues(it.fields))
            }
            Unit
        }.awaitFocus()
    }

    /** Called only after boundary-alarm reconciliation. Never await cleanup on the receiver/UI. */
    fun cleanAtBoundary() {
        val ticket = controller.readTicket() ?: return
        if (writing || Focus.assess(current, System.currentTimeMillis()).state != FocusState.UNCLEAN) return
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val online = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        if (!online) return
        val key = current?.focusText("sessionId") to current?.focusLong("rev")
        if (lastCleanup == key) return
        lastCleanup = key
        writeState = writeState.copy(writing = true)
        writeJob = scope.launch {
            try { transaction(ticket, FocusOperation.Clean, null, AtomicReference()) }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { store.log("focus_cleanup_failed") }
            finally { if (controller.accepts(ticket)) writeState = writeState.copy(writing = false) }
        }
    }

    fun close() {
        accountGeneration.incrementAndGet()
        controller.close(); scope.cancel()
        if (registered) context.unregisterReceiver(unlockReceiver)
        registered = false
    }
}

private class FocusWriteRejected(val reason: String) : Exception(reason)
private class FocusReadTimeout : Exception()

/** Cancellation/timeout ignores late task completion; transactions themselves are never queued offline. */
private suspend fun <T> Task<T>.awaitFocus(): T = suspendCancellableCoroutine { continuation ->
    addOnCompleteListener { task ->
        if (continuation.isActive) {
            if (task.isSuccessful) continuation.resume(task.result)
            else continuation.resumeWithException(task.exception ?: FocusWriteRejected("not_applicable"))
        }
    }
}
