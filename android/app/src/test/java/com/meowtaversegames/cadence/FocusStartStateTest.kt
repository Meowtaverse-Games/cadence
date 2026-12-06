package com.meowtaversegames.cadence

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class FocusStartStateTest {
    @Test fun successfulStartEndsWritingWithoutProblem() = runBlocking {
        assertEquals(15_000L, FOCUS_START_TIMEOUT_MS)
        assertEquals(FocusWriteState(), awaitFocusStart { })
    }

    @Test fun deadlineCoversReadsTransactionAndRetryAndReleasesMenu() = runBlocking {
        val phases = mutableListOf<String>()
        val result = awaitFocusStart(timeoutMillis = 50) {
            phases += "read"
            phases += "transaction"
            phases += "retry"
            awaitCancellation()
        }
        assertEquals(listOf("read", "transaction", "retry"), phases)
        assertFalse(result.writing)
        assertEquals(FOCUS_START_UNCONFIRMED, result.problem)
        assertTrue(canStartFocus(true, null, 1_800_000_000_000L, result.writing))
    }

    @Test fun lateRemoteCompletionDoesNotTurnUnconfirmedIntoFailure() = runBlocking {
        val remote = CompletableDeferred<Unit>()
        val result = awaitFocusStart(timeoutMillis = 20) { remote.await() }
        remote.complete(Unit) // The remote SDK operation may succeed even after the local wait ends.
        assertEquals(FocusWriteState(problem = FOCUS_START_UNCONFIRMED), result)
        assertTrue(remote.isCompleted)
    }

    @Test fun signOutCancellationIsNotReportedAsTimeout() = runBlocking {
        var result: FocusWriteState? = null
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            result = awaitFocusStart { awaitCancellation() }
        }
        job.cancelAndJoin()
        assertNull(result)
    }

    @Test fun definiteFailureIsPropagatedToExistingFailureHandling() = runBlocking {
        val failure = IllegalStateException("synthetic refusal")
        try {
            awaitFocusStart { throw failure }
            fail("Expected failure")
        } catch (actual: IllegalStateException) {
            assertEquals(failure.javaClass, actual.javaClass)
            assertEquals(failure.message, actual.message)
        }
    }
}
