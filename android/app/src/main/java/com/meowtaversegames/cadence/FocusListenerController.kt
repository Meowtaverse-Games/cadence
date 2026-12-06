package com.meowtaversegames.cadence

import com.meowtaversegames.cadence.core.focus.FocusFields

class FocusCallbacks(val snapshot: (FocusFields?, Boolean) -> Unit, val error: (String) -> Unit)

/** Main-thread lifecycle, including invalidation of reads and callbacks after account changes. */
class FocusListenerController(
    private val currentAccount: () -> String?,
    private val listen: (String, FocusCallbacks) -> (() -> Unit),
    private val schedule: (Long, () -> Unit) -> (() -> Unit),
    private val accept: (FocusFields?) -> Unit,
    private val problem: (String?) -> Unit,
) {
    private var account: String? = null
    private var generation = 0L
    private var listenerGeneration = 0L
    private var snapshotVersion = 0L
    private var remove: (() -> Unit)? = null
    private var cancelRetry: (() -> Unit)? = null
    private var failures = 0
    private var requiresSignIn = false
    private var closed = false
    data class ReadTicket(val uid: String, val generation: Long, val version: Long)

    fun accountChanged(uid: String?) {
        if (closed || account == uid) return
        generation++
        stopListener()
        cancelRetry?.invoke(); cancelRetry = null
        account = uid
        failures = 0
        requiresSignIn = false
        problem(null)
        attach()
    }

    fun resume() {
        accountChanged(currentAccount())
        attach()
    }

    fun readTicket(): ReadTicket? = account?.takeUnless { closed || requiresSignIn }
        ?.let { ReadTicket(it, generation, snapshotVersion) }

    fun accepts(ticket: ReadTicket): Boolean = !closed && account == ticket.uid &&
        currentAccount() == ticket.uid && generation == ticket.generation

    fun serverResult(ticket: ReadTicket, fields: FocusFields?) {
        // A newer listener delivery wins over a get that was already in flight.
        if (accepts(ticket) && snapshotVersion == ticket.version) {
            snapshotVersion++
            accept(fields)
        }
    }

    private fun attach() {
        val uid = account ?: return
        if (closed || requiresSignIn || remove != null) return
        cancelRetry?.invoke(); cancelRetry = null
        val token = ++listenerGeneration
        val removeNew = listen(uid, FocusCallbacks({ fields, fromCache ->
            if (token == listenerGeneration && !closed && currentAccount() == uid &&
                !(fromCache && fields == null)) {
                if (!fromCache) { failures = 0; problem(null) }
                snapshotVersion++
                accept(fields)
            }
        }, { code ->
            if (token == listenerGeneration && !closed) {
                stopListener()
                requiresSignIn = !listenerFailure(code).retry
                problem(if (requiresSignIn) SIGN_IN_REQUIRED else "手動の集中を同期できません")
                if (!requiresSignIn) {
                    val session = generation
                    val delay = listenerRetryDelayMillis(failures)
                    failures = (failures + 1).coerceAtMost(2)
                    cancelRetry = schedule(delay) {
                        if (!closed && generation == session && currentAccount() == uid) resume()
                    }
                }
            }
        }))
        if (token == listenerGeneration && !closed) remove = removeNew else removeNew()
    }

    private fun stopListener() { listenerGeneration++; remove?.invoke(); remove = null }
    fun close() {
        closed = true; generation++; stopListener()
        cancelRetry?.invoke(); cancelRetry = null
    }
}
