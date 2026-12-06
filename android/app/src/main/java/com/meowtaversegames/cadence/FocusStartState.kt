package com.meowtaversegames.cadence

import kotlinx.coroutines.withTimeoutOrNull

const val FOCUS_START_TIMEOUT_MS = 15_000L
const val FOCUS_START_UNCONFIRMED = "集中を始められたか確かめられませんでした"

data class FocusWriteState(val writing: Boolean = false, val problem: String? = null)

/** The deadline covers the entire start operation, including all reads and retries. SDK completion
 * may arrive after cancellation; only the listener can confirm that remote outcome. */
suspend fun awaitFocusStart(timeoutMillis: Long = FOCUS_START_TIMEOUT_MS, start: suspend () -> Unit): FocusWriteState {
    val completed = withTimeoutOrNull(timeoutMillis) { start(); true } == true
    return FocusWriteState(problem = if (completed) null else FOCUS_START_UNCONFIRMED)
}
