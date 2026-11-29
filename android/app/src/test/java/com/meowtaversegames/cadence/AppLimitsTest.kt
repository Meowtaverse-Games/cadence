package com.meowtaversegames.cadence

import org.junit.Assert.*
import org.junit.Test

class AppLimitsTest {
    private val session = AppLimitSession("example.game", 20_000, 320_000)
    private fun event(time: Long, name: String = "example.game", type: ActivityEventType = ActivityEventType.RESUMED,
        activity: String = "Main") = ActivityEvent(time, ActivityKey(name, activity), type)
    private fun decide(events: List<ActivityEvent>?, interactive: Boolean = true, locked: Boolean = false,
        now: Long = session.deadline, value: AppLimitSession? = session) =
        decideAppLimit(value, events, interactive, locked, now, "example.home")

    @Test fun foregroundAtDeadlineNotifies() {
        assertEquals(AppLimitDecision.NOTICE, decide(listOf(event(20_000))))
    }
    @Test fun switchingToAnotherAppDoesNotNotify() {
        assertEquals(AppLimitDecision.NONE, decide(listOf(event(20_000), event(40_000, type = ActivityEventType.PAUSED),
            event(40_001, "example.other"))))
    }
    @Test fun returningThroughRecentsKeepsOriginalDeadline() {
        assertEquals(AppLimitDecision.NOTICE, decide(listOf(event(20_000), event(40_000, type = ActivityEventType.PAUSED),
            event(40_001, "example.other"), event(50_000, "example.other", ActivityEventType.PAUSED), event(50_001))))
    }
    @Test fun screenOffUsesLastResumedEvenAfterPauseAndStop() {
        assertEquals(AppLimitDecision.NOTICE, decide(listOf(event(20_000), event(40_000, type = ActivityEventType.PAUSED),
            event(40_001, type = ActivityEventType.STOPPED)), interactive = false))
    }
    @Test fun lockedScreenUsesLastResumedAndIgnoresHome() {
        assertEquals(AppLimitDecision.NOTICE, decide(listOf(event(20_000), event(40_000, type = ActivityEventType.PAUSED),
            event(40_001, "example.home")), locked = true))
    }
    @Test fun screenOffWithAnotherLastAppDoesNotNotify() {
        assertEquals(AppLimitDecision.NONE, decide(listOf(event(20_000), event(40_001, "example.other")), interactive = false))
    }
    @Test fun nullAndEmptyEventsNeverGuessForeground() {
        assertEquals(AppLimitDecision.NONE, decide(null))
        assertEquals(AppLimitDecision.NONE, decide(emptyList()))
        assertEquals(AppLimitDecision.NONE, decide(null, interactive = false))
    }
    @Test fun earlyAlarmReschedulesWithoutNeedingEvents() {
        assertEquals(AppLimitDecision.RESCHEDULE, decide(null, now = session.deadline - 1))
    }
    @Test fun absentSessionDoesNothingEvenWithForegroundEvents() {
        assertEquals(AppLimitDecision.NONE, decide(listOf(event(20_000)), value = null))
    }
    @Test fun oldInstanceStoppedAfterSameClassResumeDoesNotRemoveForeground() {
        assertEquals(AppLimitDecision.NOTICE, decide(listOf(event(20_000), event(21_000, type = ActivityEventType.PAUSED),
            event(22_000), event(23_000, type = ActivityEventType.STOPPED))))
    }
    @Test fun classesAreTrackedSeparatelyAndSplitScreenStillCounts() {
        assertEquals(AppLimitDecision.NOTICE, decide(listOf(event(20_000), event(21_000, activity = "Other"),
            event(22_000, type = ActivityEventType.PAUSED), event(23_000, "example.other"))))
    }
    @Test fun pipPausedTargetDoesNotCountWhileInteractive() {
        assertEquals(AppLimitDecision.NONE, decide(listOf(event(20_000), event(21_000, type = ActivityEventType.PAUSED))))
    }
    @Test fun queryWindowIncludesTenSecondLookbackButExcludesOlderAndFutureEvents() {
        assertEquals(AppLimitDecision.NOTICE, decide(listOf(event(10_000))))
        assertEquals(AppLimitDecision.NONE, decide(listOf(event(9_999))))
        assertEquals(AppLimitDecision.NONE, decide(listOf(event(320_001))))
    }
    @Test fun unsortedAndDuplicateEventsUseSameReducerRules() {
        assertEquals(AppLimitDecision.NOTICE, decide(listOf(event(22_000), event(21_000, type = ActivityEventType.PAUSED),
            event(20_000), event(22_000))))
    }
    @Test fun everyAllowedMinuteRoundTrips() {
        APP_LIMIT_MINUTES.forEach { minutes ->
            val limits = mapOf("example.game" to minutes)
            assertEquals(limits, AppLimitJson.decodeLimits(AppLimitJson.encodeLimits(limits)))
            val started = startAppLimit("example.game", ReadValue(limits, false), emptySet(), 20_000)
            assertEquals(20_000 + minutes * 60_000L, started?.deadline)
            assertEquals(started, AppLimitJson.decodeSession(AppLimitJson.encodeSession(started)))
        }
    }
    @Test fun unconfiguredProtectedAndFailedLimitsDoNotStart() {
        val good = ReadValue(mapOf("example.game" to 5), false)
        assertNull(startAppLimit("example.other", good, emptySet(), 20_000))
        assertNull(startAppLimit("example.game", good, setOf("example.game"), 20_000))
        assertNull(startAppLimit("example.game", good.copy(failed = true), emptySet(), 20_000))
    }
    @Test fun invalidMinutesRejectEntireFileRatherThanDropEntries() {
        listOf("0", "7", "121", "-5", "5.0", "\"5\"", "null", "true").forEach { value ->
            assertTrue(value, runCatching { AppLimitJson.decodeLimits("""{"example.valid":5,"example.invalid":$value}""") }.isFailure)
        }
    }
    @Test fun invalidPackageAndDocumentTypesAreRejected() {
        listOf("{", "[]", "null", """{"":5}""", """{"example. bad":5}""", """{"example.bad/Main":5}""").forEach {
            assertTrue(it, runCatching { AppLimitJson.decodeLimits(it) }.isFailure)
        }
    }
    @Test fun missingLimitsFileStartsEmptyAndAllowsSaving() {
        var file: String? = null
        val store = AppLimitStore({ file }, { file = it }, {})
        assertEquals(ReadValue(emptyMap<String, Int>(), false), store.read())
        store.save(mapOf("example.game" to 5))
        assertEquals(mapOf("example.game" to 5), store.read().value)
    }
    @Test fun corruptLimitsAreEmptyFailedAndPreservedOnSave() {
        var file = "broken"
        val store = AppLimitStore({ file }, { file = it }, {})
        assertEquals(ReadValue(emptyMap<String, Int>(), true), store.read())
        assertTrue(runCatching { store.save(emptyMap()) }.isFailure)
        assertEquals("broken", file)
    }
    @Test fun ioFailureHasNoLastGoodFallbackAndRecoveryAllowsSaving() {
        var unreadable = false
        var file = """{"example.game":5}"""
        val store = AppLimitStore({ if (unreadable) error("synthetic read failure") else file }, { file = it }, {})
        assertEquals(5, store.read().value?.get("example.game"))
        unreadable = true
        assertTrue(store.read().failed)
        assertTrue(store.read().value.orEmpty().isEmpty())
        assertTrue(runCatching { store.save(emptyMap()) }.isFailure)
        unreadable = false
        store.save(emptyMap())
        assertEquals("{}", file)
    }
    @Test fun savingRereadsToProtectFileCorruptedAfterInitialRead() {
        var file = "{}"
        val store = AppLimitStore({ file }, { file = it }, {})
        assertFalse(store.read().failed)
        file = "broken"
        assertTrue(runCatching { store.save(mapOf("example.game" to 5)) }.isFailure)
        assertEquals("broken", file)
    }
    @Test fun missingSessionIsNoneAndPersistedSessionSurvivesStoreRecreation() {
        var file: String? = null
        fun store() = AppLimitSessionStore({ file }, { file = it }, {})
        assertEquals(AppLimitDecision.NONE, decide(null, value = store().read().value))
        store().save(session)
        assertEquals(session, store().read().value)
        store().save(null)
        assertNull(store().read().value)
    }
    @Test fun corruptSessionNeverNotifiesAndIsPreserved() {
        var file = "broken"
        val store = AppLimitSessionStore({ file }, { file = it }, {})
        assertTrue(store.read().failed)
        assertEquals(AppLimitDecision.NONE, decide(listOf(event(20_000)), value = store.read().value))
        assertTrue(runCatching { store.save(session) }.isFailure)
        assertTrue(runCatching { store.save(null) }.isFailure)
        assertEquals("broken", file)
    }
    @Test fun invalidSessionTimestampsAndDurationAreRejected() {
        listOf(session.copy(startedAt = -1), session.copy(deadline = session.startedAt),
            session.copy(deadline = session.deadline + 1)).forEach {
            assertTrue(runCatching { AppLimitJson.encodeSession(it) }.isFailure)
        }
        assertTrue(runCatching { AppLimitJson.decodeSession("""{"packageName":2,"startedAt":20000,"deadline":320000}""") }.isFailure)
    }
    @Test fun deliveryRoundTripsWithAcknowledgementAndCheckedFlag() {
        val delivery = AppLimitDelivery("synthetic-token", session, 320_000, 321_000, true)
        assertEquals(delivery, AppLimitDeliveryJson.decode(AppLimitDeliveryJson.encode(delivery)))
        assertNull(AppLimitDeliveryJson.decode(AppLimitDeliveryJson.encode(null)))
    }
    @Test fun fallbackIsDueOnlyOnceAfterThreeSecondsWithoutTimelyResume() {
        val delivery = AppLimitDelivery("synthetic-token", session, 320_000)
        assertFalse(appLimitDeliveryFailed(delivery, 322_999))
        assertTrue(appLimitDeliveryFailed(delivery, 323_000))
        assertFalse(appLimitDeliveryFailed(delivery.copy(acknowledgedAt = 323_000), 324_000))
        assertTrue(appLimitDeliveryFailed(delivery.copy(acknowledgedAt = 323_001), 324_000))
        assertFalse(appLimitDeliveryFailed(delivery.copy(checked = true), 324_000))
    }
}
