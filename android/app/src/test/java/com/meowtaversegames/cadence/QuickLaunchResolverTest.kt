package com.meowtaversegames.cadence

import android.content.ComponentName
import android.content.Intent
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.*

class QuickLaunchResolverTest {
    @Test fun browserCopiesOuterLauncherIntentInsteadOfItsBrowserSelector() {
        val outer = mock(Intent::class.java)
        val selector = mock(Intent::class.java)
        `when`(outer.selector).thenReturn(selector)
        assertExplicitCopy(outer)
    }

    @Test fun intentWithoutSelectorKeepsItsOriginalIdentity() {
        val camera = mock(Intent::class.java)
        `when`(camera.selector).thenReturn(null)
        assertExplicitCopy(camera)
    }

    // Android Intent is a stub in local JVM tests. Intercept its copy constructor to
    // check which intent supplies the action/categories/data, then check only the overrides.
    private fun assertExplicitCopy(source: Intent) {
        val component = mock(ComponentName::class.java)
        mockConstruction(Intent::class.java) { _, context ->
            assertEquals(1, context.arguments().size)
            assertSame(source, context.arguments().single())
        }.use { copies ->
            val launch = explicitQuickLaunchIntent(source, component)
            assertSame(copies.constructed().single(), launch)
            verify(launch).setSelector(null)
            verify(launch).setComponent(component)
            verify(launch).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            verify(source, never()).setSelector(any())
            verify(source, never()).setComponent(any())
            verify(source, never()).addFlags(anyInt())
        }
    }
}
