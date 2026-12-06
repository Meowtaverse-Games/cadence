package com.meowtaversegames.cadence

import com.meowtaversegames.cadence.core.focus.FocusFields
import org.junit.Assert.*
import org.junit.Test

class FocusListenerControllerTest {
    private class Harness {
        var uid: String? = "synthetic-user"
        val listeners = mutableListOf<FocusCallbacks>()
        val timers = mutableListOf<Pair<Long, () -> Unit>>()
        val accepted = mutableListOf<FocusFields?>()
        var removed = 0
        var cancelled = 0
        var problem: String? = null
        val controller = FocusListenerController({ uid }, { _, callbacks ->
            listeners += callbacks
            val remove: () -> Unit = { removed++ }
            remove
        }, { delay, callback ->
            timers += delay to callback
            val cancel: () -> Unit = { cancelled++ }
            cancel
        }, { accepted += it }, { problem = it })
        init { controller.accountChanged(uid) }
    }
    @Test fun cachedAndServerSnapshotsAreBothAcceptedAndMissingClears() {
        val h = Harness()
        h.listeners.single().snapshot(syntheticFocus(), true)
        h.listeners.single().snapshot(null, false)
        assertEquals(listOf(syntheticFocus(), null), h.accepted)
        h.controller.resume()
        assertEquals(1, h.listeners.size)
    }
    @Test fun cachedMissingDoesNotErasePersistentIntervalOrSupersedeServerRead() {
        var disk = FocusJson.encode(syntheticFocus())
        val cache = FocusCache({ disk }, { disk = it }, {})
        var callbacks: FocusCallbacks? = null
        val controller = FocusListenerController({ "synthetic-user" }, { _, cb ->
            callbacks = cb
            val remove: () -> Unit = {}
            remove
        }, { _, _ -> {} }, { cache.accept(it, 1_800_000_001_000L) }, {})
        controller.accountChanged("synthetic-user")
        val ticket = controller.readTicket()!!
        callbacks!!.snapshot(null, true)
        assertEquals(syntheticFocus(), cache.current)
        assertEquals(syntheticFocus(), FocusCache({ disk }, {}, {}).current)
        controller.serverResult(ticket, null)
        assertNull(cache.current)
        assertEquals("null", disk)
    }

    @Test fun signOutRejectsLateSnapshotsReadsErrorsAndRetryTimers() {
        val h = Harness()
        val ticket = h.controller.readTicket()!!
        val old = h.listeners.single()
        old.error("UNAVAILABLE")
        assertEquals(30_000L, h.timers.single().first)
        h.uid = null; h.controller.accountChanged(null)
        old.snapshot(syntheticFocus(), false)
        old.error("PERMISSION_DENIED")
        h.controller.serverResult(ticket, syntheticFocus())
        h.timers.single().second()
        assertTrue(h.accepted.isEmpty())
        assertEquals(1, h.listeners.size)
        assertNull(h.controller.readTicket())
        assertNull(h.problem)
    }
    @Test fun retryDelayIsBoundedAndSuccessfulServerSnapshotResetsIt() {
        val h = Harness()
        for (delay in listOf(30_000L, 60_000L, 300_000L, 300_000L)) {
            h.listeners.last().error("PERMISSION_DENIED")
            assertEquals(delay, h.timers.last().first)
            h.timers.last().second()
        }
        h.listeners.last().snapshot(syntheticFocus(), false)
        assertNull(h.problem)
        h.listeners.last().error("UNAVAILABLE")
        assertEquals(30_000L, h.timers.last().first)
    }
    @Test fun authFailureNeedsSignInAndCloseInvalidatesAllWork() {
        val h = Harness()
        h.listeners.single().error("UNAUTHENTICATED")
        h.controller.resume()
        assertEquals(SIGN_IN_REQUIRED, h.problem)
        assertEquals(1, h.listeners.size)
        assertTrue(h.timers.isEmpty())
        assertNull(h.controller.readTicket())
        h.uid = null; h.controller.accountChanged(null)
        h.uid = "synthetic-other"; h.controller.accountChanged(h.uid)
        val ticket = h.controller.readTicket()!!
        h.controller.close()
        h.listeners.last().snapshot(syntheticFocus(), false)
        h.controller.serverResult(ticket, syntheticFocus())
        assertTrue(h.accepted.isEmpty())
    }
    @Test fun newerListenerSnapshotWinsOverInFlightServerGet() {
        val h = Harness()
        val ticket = h.controller.readTicket()!!
        h.listeners.single().snapshot(null, false)
        h.controller.serverResult(ticket, syntheticFocus())
        assertEquals(listOf<FocusFields?>(null), h.accepted)
        h.controller.serverResult(h.controller.readTicket()!!, syntheticFocus())
        assertEquals(syntheticFocus(), h.accepted.last())
    }
    @Test fun oldAccountCannotPublishAfterSigningBackIntoSameUid() {
        val h = Harness()
        val ticket = h.controller.readTicket()!!
        val old = h.listeners.single()
        h.uid = null; h.controller.accountChanged(null)
        h.uid = "synthetic-user"; h.controller.accountChanged(h.uid)
        old.snapshot(syntheticFocus(), false)
        h.controller.serverResult(ticket, syntheticFocus())
        assertTrue(h.accepted.isEmpty())
    }
    @Test fun synchronousRegistrationFailureRemovesReturnedListener() {
        var removed = false
        val c = FocusListenerController({ "synthetic-user" }, { _, cb ->
            cb.error("UNAUTHENTICATED")
            val remove: () -> Unit = { removed = true }
            remove
        }, { _, _ -> {} }, {}, {})
        c.accountChanged("synthetic-user")
        assertTrue(removed)
        assertNull(c.readTicket())
    }
}
