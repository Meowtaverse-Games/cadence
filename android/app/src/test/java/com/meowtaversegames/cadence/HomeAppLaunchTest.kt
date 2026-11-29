package com.meowtaversegames.cadence

import org.junit.Assert.*
import org.junit.Test

class HomeAppLaunchTest {
    @Test fun successfulLaunchCountsTheFreshlyResolvedPackageAfterLaunching() {
        val calls = mutableListOf<String>()
        val result = launchHomeApp("example.newbrowser", false, emptySet(), false,
            { calls += "launch" }, { calls += it })
        assertEquals(HomeLaunchResult.STARTED, result)
        assertEquals(listOf("launch", "example.newbrowser"), calls)
    }

    @Test fun blockedLaunchNeitherOpensNorReplacesTheCount() {
        val result = launchHomeApp("example.browser", true, setOf("example.browser"), false,
            { fail("Must not launch") }, { fail("Must not replace count") })
        assertEquals(HomeLaunchResult.IGNORED, result)
    }

    @Test fun noticePreventsLaunchingUntilDismissedIncludingAccessibilityActions() {
        var launches = 0
        var starts = 0
        assertEquals(HomeLaunchResult.IGNORED, launchHomeApp("example.camera", false, emptySet(), true,
            { launches++ }, { starts++ }))
        assertEquals(0, launches)
        assertEquals(0, starts)
        assertEquals(HomeLaunchResult.STARTED, launchHomeApp("example.camera", false, emptySet(), false,
            { launches++ }, { starts++ }))
        assertEquals(1, launches)
        assertEquals(1, starts)
    }

    @Test fun failedLaunchDoesNotChangeTheCount() {
        val result = launchHomeApp("example.camera", false, emptySet(), false,
            { throw SecurityException("synthetic launch denial") }, { fail("Must not replace count") })
        assertEquals(HomeLaunchResult.FAILED, result)
    }

    @Test fun successfulUnlimitedLaunchClearsPreviousSessionJustLikeARowLaunch() {
        val limits = ReadValue(mapOf("example.browser" to 5), false)
        var session: AppLimitSession? = null
        val started: (String) -> Unit = { session = startAppLimit(it, limits, emptySet(), 20_000) }
        launchHomeApp("example.browser", false, emptySet(), false, {}, started)
        assertEquals("example.browser", session?.packageName)
        launchHomeApp("example.camera", false, emptySet(), false, {}, started)
        assertNull(session)
    }

    @Test fun bookkeepingFailureIsNotClassifiedAsLaunchFailure() {
        val failure = IllegalStateException("synthetic bookkeeping failure")
        var launched = false
        val result = runCatching {
            launchHomeApp("example.browser", false, emptySet(), false, { launched = true }, { throw failure })
        }
        assertTrue(launched)
        assertSame(failure, result.exceptionOrNull())
    }
}
