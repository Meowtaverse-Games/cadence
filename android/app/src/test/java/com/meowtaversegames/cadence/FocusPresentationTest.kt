package com.meowtaversegames.cadence

import com.meowtaversegames.cadence.core.focus.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class FocusPresentationTest {
    private val start = 1_800_000_000_000L
    private fun at(ms: Long) = Instant.ofEpochMilli(start + ms)
    private val focus = syntheticFocus()
    private val none = BlockingDecision(false, null, null)
    private fun paused() = (Focus.apply(focus, start + 1_000, "api", FocusOperation.Pause) as FocusResult.Applied)
        .current.mapValues { (_, v) -> if (v == FocusValue.ServerTime) number(start + 1_000) else v }

    @Test fun timetableCopyRemainsUnchangedWithoutManualBlock() {
        val end = at(3_000_000)
        val expected = BlockingText("集中の時間です · ${clockText(end)} まで", "集中の時間です", "${clockText(end)} まで")
        val explicitNone = mapOf("schemaVersion" to number(1), "rev" to number(1),
            "phase" to FocusValue.Text("none"), "source" to FocusValue.Text("api"), "updatedAt" to number(start))
        for (fields in listOf(null, explicitNone, focus, syntheticFocus("break"), paused())) {
            assertEquals(expected, blockingText(end, fields, at(1_500_000)))
        }
        // A live break and a paused focus without grace must not replace timetable copy either.
        assertEquals(expected, blockingText(end, syntheticFocus("break"), at(61_000)))
        assertEquals(expected, blockingText(end, paused(), at(61_000)))
    }

    @Test fun manualOnlyAndOverlapUseTheLaterDeadlineInBothSurfaces() {
        for (scheduleEnd in listOf(null, at(600_000), at(2_000_000))) {
            val end = maxOf(scheduleEnd ?: at(0), at(1_500_000))
            assertEquals(BlockingText("手動の集中 · ${clockText(end)} まで", "手動の集中", "${clockText(end)} まで"),
                blockingText(scheduleEnd, focus, at(1_000)))
        }
    }

    @Test fun graceOnlyAndTimetableOverlapKeepGraceAndOverallDeadlinesDistinct() {
        val graceText = "集中を外しました · ${clockText(at(61_000))} まで"
        assertEquals(BlockingText(graceText, "集中を外しました", "${clockText(at(61_000))} まで"),
            blockingText(null, paused(), at(1_000)))
        assertEquals(graceText, blockingText(at(30_000), paused(), at(1_000)).notificationTitle)
        val total = "集中の時間です · ${clockText(at(2_000_000))} まで"
        assertEquals(BlockingText(total, total, graceText, graceText), blockingText(at(2_000_000), paused(), at(1_000)))
    }

    @Test fun replacementFocusWinsOverItsEarlierReleaseGrace() {
        val replaced = focus + ("releasedAt" to number(start))
        val expected = "手動の集中 · ${clockText(at(1_500_000))} まで"
        assertEquals(expected, focusStatusText(replaced, start + 1))
        assertEquals(expected, combinedFocusStatus(none, replaced, at(1)))
        assertEquals(expected, blockingText(null, replaced, at(1)).notificationTitle)
        assertEquals("${clockText(at(1_500_000))} まで", blockingText(null, replaced, at(1)).screenDeadline)
    }

    @Test fun laterOrEqualGraceWinsOverShortReplacementFocus() {
        for (remaining in listOf(30_000L, 60_000L)) {
            val replaced = focus + mapOf("releasedAt" to number(start), "remainingMs" to number(remaining))
            val expected = "集中を外しました · ${clockText(at(60_000))} まで"
            assertEquals(expected, focusStatusText(replaced, start + 1))
            assertEquals(expected, combinedFocusStatus(none, replaced, at(1)))
            assertEquals(expected, blockingText(null, replaced, at(1)).notificationTitle)
        }
    }

    @Test fun endAndGraceBoundariesChangeDecisionWithinTheSameClockMinute() {
        val fields = focus + ("remainingMs" to number(25_000))
        val before = combineFocus(none, fields, at(24_999), true)
        val after = combineFocus(none, fields, at(25_000), true)
        assertNotEquals(before, after)
        assertEquals(at(25_000), before.nextBoundary)
        assertNull(focusStatusText(fields, at(25_000).toEpochMilli()))
        val paused = paused()
        assertNotEquals(combineFocus(none, paused, at(60_999), true), combineFocus(none, paused, at(61_000), true))
        assertTrue(focusStatusText(paused, start + 60_999)!!.startsWith("集中を外しました"))
        assertTrue(focusStatusText(paused, start + 61_000)!!.startsWith("一時停止中"))
        assertTrue(canStartFocus(true, paused, start + 61_000))
    }
}
