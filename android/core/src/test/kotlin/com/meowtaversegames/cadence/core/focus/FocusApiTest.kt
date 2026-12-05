package com.meowtaversegames.cadence.core.focus

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class FocusApiTest {
    @Test
    fun generatedIdUsesUtcAndInjectableRandomness() {
        val first = Focus.newSessionId(0, Random(42))
        assertTrue(first.matches(Regex("19700101T000000Z-[a-z0-9]{12}")))
        assertTrue(Focus.validSessionId(first))
        assertEquals(first, Focus.newSessionId(0, Random(42)))
        assertNotEquals(first, Focus.newSessionId(0, Random(43)))
    }

    @Test
    fun numericValuesAreExactAndNotCoerced() {
        val d = mapOf("schemaVersion" to FocusValue.Number("1"), "rev" to FocusValue.Number("1"),
            "phase" to FocusValue.Text("none"), "source" to FocusValue.Text("api"),
            "updatedAt" to FocusValue.Number("0"))
        assertTrue(Focus.validDocument(d + ("rev" to FocusValue.Number("25.0"))))
        for (bad in listOf("1.5", "9223372036854775808", "NaN", "Infinity")) {
            assertFalse(Focus.validDocument(d + ("rev" to FocusValue.Number(bad))))
        }
        assertFalse(Focus.validDocument(d + ("updatedAt" to FocusValue.ServerTime)))
        assertEquals(FocusResult.Rejected("numeric_overflow"),
            Focus.apply(d + ("rev" to FocusValue.Number(Long.MAX_VALUE.toString())),
                0, "api", FocusOperation.Start("focus", 25, "abcdefgh")))
    }
}
