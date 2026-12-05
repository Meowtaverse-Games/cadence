package com.meowtaversegames.cadence

import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.meowtaversegames.cadence.core.focus.*
import org.junit.Assert.*
import org.junit.Test

internal fun syntheticFocus(phase: String = "focus", start: Long = 1_800_000_000_000L): FocusFields {
    val result = Focus.apply(null, start, "android", FocusOperation.Start(phase, 25, "synthetic-session")) as FocusResult.Applied
    return result.current.mapValues { (_, value) -> if (value == FocusValue.ServerTime) FocusValue.Number(start.toString()) else value }
}
internal fun number(value: Long) = FocusValue.Number(value.toString())

class FocusValuesTest {
    @Test fun sdkValuesAreStrictAndTimestampFractionsRoundDown() {
        assertNull(focusFields(null))
        assertEquals(number(25), focusFields(mapOf("plannedMinutes" to 25L))!!["plannedMinutes"])
        for (value in listOf(25.0, 25, Double.NaN, true, null, emptyMap<String, Any>(), emptyList<Any>())) {
            assertEquals(FocusValue.Invalid, focusFields(mapOf("plannedMinutes" to value))!!["plannedMinutes"])
        }
        assertEquals(number(1_800_000_000_123L), focusFields(mapOf("startedAt" to Timestamp(1_800_000_000, 123_999_999)))!!["startedAt"])
        assertEquals(number(-1), focusFields(mapOf("startedAt" to Timestamp(-1, 999_999_999)))!!["startedAt"])
        assertEquals(FocusValue.Text("break"), focusFields(mapOf("phase" to "break"))!!["phase"])
    }
    @Test fun everyTimestampKeyIsWrittenAsTimestampAndOtherNumbersAreLong() {
        for (key in listOf("startedAt", "runningSince", "pausedAt", "releasedAt", "updatedAt", "endedAt")) {
            assertEquals(Timestamp(-1, 999_000_000), focusFirestoreValues(mapOf(key to number(-1)))[key])
            assertEquals(FieldValue.serverTimestamp(), focusFirestoreValues(mapOf(key to FocusValue.ServerTime))[key])
        }
        val values = focusFirestoreValues(syntheticFocus())
        assertEquals(25L, values["plannedMinutes"])
        assertEquals(1L, values["rev"])
        assertEquals("focus", values["phase"])
        assertEquals(syntheticFocus(), focusFields(values))
    }
    @Test fun operationWritesKeepServerTransformsAndRecordMilliseconds() {
        val start = 1_800_000_000_000L
        val result = Focus.apply(syntheticFocus(start = start), start + 1_500_000, "android", FocusOperation.Clean) as FocusResult.Applied
        val record = focusFirestoreValues(result.record!!.fields)
        assertEquals(Timestamp(1_800_001_500, 0), record["endedAt"])
        assertEquals(Timestamp(1_800_000_000, 0), record["startedAt"])
        assertEquals(1_500_000L, record["activeMs"])
        assertEquals(FieldValue.serverTimestamp(), focusFirestoreValues(result.current)["updatedAt"])
    }
    @Test fun cacheSurvivesRestartAndMissingReplacesOldInterval() {
        var disk: String? = null
        fun cache() = FocusCache({ disk }, { disk = it }, {})
        val first = cache()
        val fields = syntheticFocus()
        assertTrue(first.accept(fields, 1_800_000_001_000))
        assertEquals(fields, cache().current)
        assertTrue(first.accept(null, 1_800_000_001_000))
        assertEquals("null", disk)
        assertNull(cache().current)
    }
    @Test fun invalidSnapshotKeepsOnlyLastValidIntervalUntilItsDeadline() {
        val cache = FocusCache({ null }, {}, {})
        val start = 1_800_000_000_000L
        val fields = syntheticFocus(start = start)
        cache.accept(fields, start)
        assertFalse(cache.accept(fields + ("rev" to FocusValue.Invalid), start + 1))
        assertTrue(Focus.assess(cache.current, start + 1_499_999).blocked)
        assertFalse(Focus.assess(cache.current, start + 1_500_000).blocked)
        assertNull(FocusCache({ "broken" }, {}, {}).current)
    }
    @Test fun writeFailureStillAdoptsLatestAndGraceSurvivesRestart() {
        val start = 1_800_000_000_000L
        val paused = (Focus.apply(syntheticFocus(start = start), start + 1_000, "api", FocusOperation.Pause) as FocusResult.Applied)
            .current.mapValues { (_, v) -> if (v == FocusValue.ServerTime) number(start + 1_000) else v }
        val cache = FocusCache({ null }, { throw IllegalStateException() }, {})
        assertTrue(cache.accept(paused, start + 1_000))
        assertEquals(paused, cache.current)
        val restarted = FocusCache({ FocusJson.encode(paused) }, {}, {})
        assertTrue(Focus.assess(restarted.current, start + 60_999).blocked)
        assertFalse(Focus.assess(restarted.current, start + 61_000).blocked)
    }
}
