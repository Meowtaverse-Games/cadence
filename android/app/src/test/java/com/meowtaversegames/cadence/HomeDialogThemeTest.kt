package com.meowtaversegames.cadence

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.*
import org.junit.Test

class HomeDialogThemeTest {
    @Test fun lightDeviceWithWhiteHomeText() = checkAppearance(false, Color.White)
    @Test fun lightDeviceWithBlackHomeText() = checkAppearance(false, Color.Black)
    @Test fun darkDeviceWithWhiteHomeText() = checkAppearance(true, Color.White)
    @Test fun darkDeviceWithBlackHomeText() = checkAppearance(true, Color.Black)

    private fun checkAppearance(darkTheme: Boolean, homeText: Color) {
        val appearance = HomeDialogAppearance(darkTheme)
        val colors = appearance.colors
        val typography = appearance.typography
        val launcherStyle = typography.bodyLarge.copy(color = homeText, shadow = Shadow(Color.Black))

        // This is why nesting MaterialTheme alone is insufficient: unspecified values merge.
        val inherited = launcherStyle.merge(typography.bodyLarge).merge(typography.labelLarge)
        assertEquals(homeText, inherited.color)
        assertNotNull(inherited.shadow)

        // HomeDialogTheme replaces LocalTextStyle with this root before Material merges slots.
        val roles = listOf(
            typography.headlineSmall to colors.onSurface,
            typography.bodyMedium to colors.onSurfaceVariant,
            typography.labelLarge to colors.primary,
            typography.bodyLarge to colors.onSurface,
            typography.bodySmall to colors.error,
        )
        for ((slotStyle, contentColor) in roles) {
            val style = appearance.textStyle.merge(slotStyle)
            assertEquals(Color.Unspecified, style.color)
            assertNull(style.shadow)
            // Material Text prefers style.color over LocalContentColor when color is unspecified.
            val textColor = style.color.takeOrElse { contentColor }
            assertEquals(contentColor, textColor)
            // AlertDialog uses surfaceContainerHigh; the widget picker uses surface.
            for (background in listOf(colors.surfaceContainerHigh, colors.surface)) {
                val contrast = contrastRatio(textColor.toArgb(), background.toArgb())
                assertTrue("dark=$darkTheme home=$homeText color=$textColor contrast=$contrast", contrast >= 4.5)
            }
        }

        // Material3 TextButton's disabled onSurfaceVariant/0.38 must survive Text's style precedence.
        val disabled = colors.onSurfaceVariant.copy(alpha = .38f)
        val buttonStyle = appearance.textStyle.merge(typography.labelLarge)
        assertEquals(disabled, buttonStyle.color.takeOrElse { disabled })
        assertNull(buttonStyle.shadow)
    }
}
