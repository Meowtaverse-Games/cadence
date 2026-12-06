package com.meowtaversegames.cadence

import com.meowtaversegames.cadence.core.focus.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class FocusPolicyTest {
    private val start = 1_800_000_000_000L
    private fun at(delta: Long) = Instant.ofEpochMilli(start + delta)
    private val empty = BlockingDecision(false, null, null)
    private val focus = syntheticFocus()
    private fun paused(): FocusFields = (Focus.apply(focus, start + 1_000, "api", FocusOperation.Pause) as FocusResult.Applied)
        .current.mapValues { (_, v) -> if (v == FocusValue.ServerTime) number(start + 1_000) else v }

    @Test fun manualAndTimetableAreAUnionWithLaterEndAndEarliestBoundary() {
        val timetable = BlockingDecision(true, at(2_000_000), at(2_000_000))
        assertEquals(BlockingDecision(true, at(2_000_000), at(1_500_000)), combineFocus(timetable, focus, at(0), true))
        assertEquals(timetable, combineFocus(timetable, null, at(0), true))
        assertEquals(BlockingDecision(true, at(1_500_000), at(600_000)),
            combineFocus(BlockingDecision(true, at(600_000), at(600_000)), focus, at(0), true))
        assertEquals(BlockingDecision(false, at(1_500_000), at(1_500_000)), combineFocus(empty, focus, at(0), false))
        assertEquals(empty, combineFocus(empty, focus, at(1_500_000), true))
    }
    @Test fun unchangedRevOrMetadataDoesNotReserveAlarmButEndAndGraceDo() {
        assertFalse(focusNeedsReconcile(empty, focus, focus + ("rev" to number(2)), at(1), true))
        assertTrue(focusNeedsReconcile(empty, null, focus, at(1), true))
        assertTrue(focusNeedsReconcile(empty, focus, paused(), at(1_000), true))
        assertFalse(focusNeedsReconcile(empty, focus, null, at(1_500_000), true))
        val timetable = BlockingDecision(true, at(2_000_000), at(500))
        assertFalse(focusNeedsReconcile(timetable, focus, null, at(1), true))
    }
    @Test fun menuBlocksAllStartsInFocusAndGraceButNotDuringTimetable() {
        assertTrue(canStartFocus(true, null, start))
        assertFalse(canStartFocus(false, null, start))
        assertFalse(canStartFocus(true, focus, start))
        assertFalse(canStartFocus(true, paused(), start + 60_999))
        assertTrue(canStartFocus(true, paused(), start + 61_000))
        assertTrue(canStartFocus(true, syntheticFocus("break"), start))
        assertTrue(canStartFocus(true, focus, start + 1_500_000))
        assertFalse(canStartFocus(true, null, start, writing = true))
        assertFalse(canStartFocus(true, mapOf("bad" to FocusValue.Invalid), start))
    }
    @Test fun statusPreservesManualAndOverallDeadlinesAndPausedMinutes() {
        assertEquals("手動の集中 · ${clockText(at(1_500_000))} まで", focusStatusText(focus, start))
        assertEquals("休憩 · ${clockText(at(1_500_000))} まで", focusStatusText(syntheticFocus("break"), start))
        assertEquals("一時停止中 · 残り 25 分", focusStatusText(paused(), start + 61_000))
        assertEquals("集中を外しました · ${clockText(at(61_000))} まで", focusStatusText(paused(), start + 60_000))
        val combined = combinedFocusStatus(BlockingDecision(true, at(2_000_000), at(2_000_000)), paused(), at(60_000))!!
        assertTrue(combined.contains("集中を外しました · ${clockText(at(61_000))} まで"))
        assertTrue(combined.startsWith("集中の時間 · ${clockText(at(2_000_000))} まで（時間割を含む）"))
        assertNull(focusStatusText(focus, start + 1_500_000))
    }
    @Test fun ceilingSchedulesEntryEvenWithoutService() {
        val fields = syntheticFocus(start = start + 14_460_001 - 1_500_000)
        assertEquals(BlockingDecision(false, null, at(1)), combineFocus(empty, fields, at(0), true))
        assertEquals(BlockingDecision(true, at(14_460_001), at(14_460_001)), combineFocus(empty, fields, at(1), true))
    }
    @Test fun retryFollowsRevisionThenRecordThenBoundaryOrder() {
        val old = syntheticFocus("break")
        val attempt = FocusAttempt(old, start + 1_500_000, "new-session", "synthetic-session")
        assertEquals(FocusRetry.RELOAD, focusRetry(attempt, old + ("rev" to number(2)), attempt.now, 0, false))
        assertEquals(FocusRetry.CHECK_RECORDS, focusRetry(attempt, old, attempt.now, 0, false))
        assertEquals(FocusRetry.REPAIR_RECORDS, focusRetry(attempt, old, attempt.now, 0, false, true, true, true))
        assertEquals(FocusRetry.REPAIR_RECORDS, focusRetry(attempt, old, attempt.now, 0, false, true, false, true))
        assertEquals(FocusRetry.WAIT_FOR_BOUNDARY, focusRetry(attempt, old, attempt.now, 1, false, true, true, false, true))
        assertEquals(FocusRetry.STOP, focusRetry(attempt, old, attempt.now, 2, true, true))
        assertEquals(FocusRetry.STOP, focusRetry(attempt, old + ("rev" to number(2)), attempt.now, 2, true))
        assertEquals(FocusRetry.STOP, focusRetry(attempt, old, attempt.now, 4, false))
        assertEquals(FocusRetry.STOP, focusRetry(attempt, old, attempt.now, 0, false, cleaning = true))
        assertEquals(FocusRetry.STOP, focusRetry(attempt, focus, start, 0, false))
    }
    @Test fun boundaryWindowIncludesBothFiveSecondEdgesOnlyOnce() {
        val old = syntheticFocus("break")
        for (offset in listOf(-5_001L, -5_000L, 0L, 5_000L, 5_001L)) {
            val attempt = FocusAttempt(old, start + 1_500_000 + offset, "new-session", "synthetic-session")
            assertEquals(if (offset in -5_000..5_000) FocusRetry.WAIT_FOR_BOUNDARY else FocusRetry.STOP,
                focusRetry(attempt, old, attempt.now, 0, false, true))
            assertEquals(FocusRetry.STOP, focusRetry(attempt, old, attempt.now, 0, true, true))
        }
        assertEquals(FocusRetry.STOP, focusRetry(FocusAttempt(null, start, "new-session", null), null, start, 0, false, true))
    }
}
