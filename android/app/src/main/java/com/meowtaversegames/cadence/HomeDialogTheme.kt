package com.meowtaversegames.cadence

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider

/** Only the device theme determines modal colors; wallpaper text styling must not enter them. */
internal class HomeDialogAppearance(darkTheme: Boolean) {
    val colors = if (darkTheme) darkColorScheme() else lightColorScheme()
    val typography = Typography()
    val textStyle = typography.bodyLarge
}

@Composable
internal fun HomeDialogTheme(content: @Composable () -> Unit) {
    val appearance = HomeDialogAppearance(isSystemInDarkTheme())
    // MaterialTheme / ProvideTextStyle merge with the parent, retaining its explicit color and
    // shadow. Replace the local directly before Material's dialog/button content colors apply.
    CompositionLocalProvider(LocalTextStyle provides appearance.textStyle) {
        MaterialTheme(colorScheme = appearance.colors, typography = appearance.typography) {
            CompositionLocalProvider(LocalContentColor provides appearance.colors.onBackground, content = content)
        }
    }
}
