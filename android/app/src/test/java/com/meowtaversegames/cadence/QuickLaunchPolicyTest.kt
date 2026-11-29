package com.meowtaversegames.cadence

import org.junit.Assert.*
import org.junit.Test

class QuickLaunchPolicyTest {
    @Test fun visibilityCoversSearchImeResolutionAndBlockingCombinations() {
        for (resolved in listOf(false, true)) for (focused in listOf(false, true))
            for (searching in listOf(false, true)) for (ime in listOf(false, true))
                for (blocked in listOf(false, true)) for (targeted in listOf(false, true)) {
                    val targets = if (targeted) setOf("example.browser") else emptySet()
                    assertEquals("resolved=$resolved focused=$focused search=$searching ime=$ime blocked=$blocked targeted=$targeted",
                        resolved && !focused && !searching && !ime && (!blocked || !targeted),
                        quickLaunchVisible(if (resolved) "example.browser" else null, focused, searching, ime, blocked, targets))
                }
    }

    @Test fun blockingHidesOnlyTheTargetButtonAndRestoresItInFreeTime() {
        val targets = setOf("example.browser")
        assertFalse(quickLaunchVisible("example.browser", false, false, false, true, targets))
        assertTrue(quickLaunchVisible("example.camera", false, false, false, true, targets))
        assertTrue(quickLaunchVisible("example.browser", false, false, false, false, targets))
    }

    @Test fun orbsFloatInOppositePhasesWithTheSpecifiedPeriod() {
        for (time in listOf(0f, 400f, 800f, 1600f, 2400f, 3200f)) {
            val camera = quickLaunchMotion(time, QuickLaunchKind.CAMERA, 1f)
            val browser = quickLaunchMotion(time, QuickLaunchKind.BROWSER, 1f)
            assertEquals(camera.offsetDp, -browser.offsetDp, .0001f)
            assertEquals(camera.offsetDp, quickLaunchMotion(time + 3200f, QuickLaunchKind.CAMERA, 1f).offsetDp, .0001f)
        }
        assertEquals(3f, quickLaunchMotion(800f, QuickLaunchKind.CAMERA, 1f).offsetDp, .0001f)
        assertEquals(-3f, quickLaunchMotion(2400f, QuickLaunchKind.CAMERA, 1f).offsetDp, .0001f)
    }

    @Test fun haloBreathesBetweenSpecifiedBoundsAndRepeats() {
        assertEquals(.375f, quickLaunchMotion(0f, QuickLaunchKind.CAMERA, 1f).haloAlpha, .0001f)
        assertEquals(.5f, quickLaunchMotion(600f, QuickLaunchKind.CAMERA, 1f).haloAlpha, .0001f)
        assertEquals(.25f, quickLaunchMotion(1800f, QuickLaunchKind.CAMERA, 1f).haloAlpha, .0001f)
        for (time in 0..2400 step 100) {
            val motion = quickLaunchMotion(time.toFloat(), QuickLaunchKind.BROWSER, 1f)
            assertTrue(motion.haloAlpha in .25f.. .5f)
            assertEquals(motion.haloAlpha, quickLaunchMotion(time + 2400f, QuickLaunchKind.BROWSER, 1f).haloAlpha, .0001f)
        }
    }

    @Test fun zeroAnimatorScaleFreezesBothOrbsAtMiddleBrightness() {
        for (kind in QuickLaunchKind.entries) for (time in listOf(0f, 600f, 800f, 100000f)) {
            assertEquals(QuickLaunchMotion(0f, .375f), quickLaunchMotion(time, kind, 0f))
        }
    }

    @Test fun nonzeroAnimatorScaleScalesAnimationTime() {
        for (kind in QuickLaunchKind.entries) {
            assertEquals(quickLaunchMotion(400f, kind, 1f), quickLaunchMotion(800f, kind, 2f))
        }
    }

    @Test fun listClearanceIncludesVisibleOrbsHaloAndDrift() {
        assertEquals(0, quickLaunchReservedDp(0))
        assertEquals(82, quickLaunchReservedDp(1))
        assertEquals(152, quickLaunchReservedDp(2))
    }

    @Test fun glassAndSymbolMetricsMatchTheHomeSpecification() {
        assertEquals(56, QuickLaunchStyle.diameterDp)
        assertTrue(QuickLaunchStyle.diameterDp >= 48)
        assertEquals(14, QuickLaunchStyle.gapDp)
        assertEquals(10, QuickLaunchStyle.haloExtentDp)
        assertEquals(3, QuickLaunchStyle.driftDp)
        assertEquals(3200, QuickLaunchStyle.driftPeriodMillis)
        assertEquals(2400, QuickLaunchStyle.haloPeriodMillis)
        assertEquals(.32f, QuickLaunchStyle.plateAlpha, .0001f)
        assertEquals(.35f, QuickLaunchStyle.highlightAlpha, .0001f)
        assertEquals(1, QuickLaunchStyle.borderDp)
        assertEquals(.5f, QuickLaunchStyle.borderTopAlpha, .0001f)
        assertEquals(.15f, QuickLaunchStyle.borderBottomAlpha, .0001f)
        assertEquals(.25f, QuickLaunchStyle.haloMinAlpha, .0001f)
        assertEquals(.5f, QuickLaunchStyle.haloMaxAlpha, .0001f)
        assertEquals(.375f, QuickLaunchStyle.haloMidAlpha, .0001f)
        assertEquals(.9f, QuickLaunchStyle.pressedScale, .0001f)
        assertEquals(26, QuickLaunchStyle.symbolDp)
        assertEquals(2, QuickLaunchStyle.symbolStrokeDp)
        assertEquals(0xFFFFFF, QuickLaunchStyle.plateRgb(true))
        assertEquals(0x000000, QuickLaunchStyle.plateRgb(false))
        for (darkText in listOf(false, true)) {
            assertEquals(CategoryGlass.plateRgb(darkText), QuickLaunchStyle.plateRgb(darkText))
        }
    }
}
