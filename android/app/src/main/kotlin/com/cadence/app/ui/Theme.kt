@file:Suppress("MemberVisibilityCanBePrivate")

package com.cadence.app.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Cadence theme definition. Uses Material 3 color schemes based on theme mode.
 * Purple/indigo primary palette as requested.
 */

@Composable
fun CadenceTheme(themeMode: String, content: @Composable () -> Unit) {
    val colorScheme: ColorScheme? = when (themeMode) {
        "dark" -> darkColorScheme(
            primary = Color(0xFF9C27B0),
            onPrimary = Color(0xFFFFFFFF),
            primaryContainer = Color(0xFF7B1FA2),
            onPrimaryContainer = Color(0xFFFFFFFF),
            secondary = Color(0xFFBA68C8),
            onSecondary = Color(0xFFFFFFFF),
            secondaryContainer = Color(0xFF9C27B0),
            onSecondaryContainer = Color(0xFFFFFFFF),
            tertiary = Color(0xFF957DAD),
            onTertiary = Color(0xFFFFFFFF),
            tertiaryContainer = Color(0xFF6D4C7F),
            onTertiaryContainer = Color(0xFFFFFFFF),
            error = Color(0xFFEF9A9A),
            onError = Color(0xFFFFFFFF),
            errorContainer = Color(0xFF442626),
            onErrorContainer = Color(0xFFFFFFFF),
            background = Color(0xFF121212),
            onBackground = Color(0xFFFFFFFF),
            surface = Color(0xFF121212),
            onSurface = Color(0xFFFFFFFF),
            surfaceVariant = Color(0xFF424242),
            onSurfaceVariant = Color(0xFFFFFFFF),
            outline = Color(0xFF9E9E9E),
            outlineVariant = Color(0xFF616161),
            inverseSurface = Color(0xFFFAFAFA),
            inverseOnSurface = Color(0xFF000000),
            inversePrimary = Color(0xFF9C27B0)
        )
        "system" -> null
        else -> lightColorScheme(
            primary = Color(0xFF673AB7),
            onPrimary = Color(0xFFFFFFFF),
            primaryContainer = Color(0xFF512DA8),
            onPrimaryContainer = Color(0xFFFFFFFF),
            secondary = Color(0xFFAB47BC),
            onSecondary = Color(0xFFFFFFFF),
            secondaryContainer = Color(0xFF9C27B0),
            onSecondaryContainer = Color(0xFFFFFFFF),
            tertiary = Color(0xFF957DAD),
            onTertiary = Color(0xFFFFFFFF),
            tertiaryContainer = Color(0xFF6D4C7F),
            onTertiaryContainer = Color(0xFFFFFFFF),
            error = Color(0xFFE57373),
            onError = Color(0xFFFFFFFF),
            errorContainer = Color(0xFFFCD4D4),
            onErrorContainer = Color(0xFF442626),
            background = Color(0xFFFFFFFF),
            onBackground = Color(0xFF000000),
            surface = Color(0xFFFFFFFF),
            onSurface = Color(0xFF000000),
            surfaceVariant = Color(0xFFF5F5F5),
            onSurfaceVariant = Color(0xFF424242),
            outline = Color(0xFFBDBDBD),
            outlineVariant = Color(0xFF9E9E9E),
            inverseSurface = Color(0xFF121212),
            inverseOnSurface = Color(0xFFFFFFFF),
            inversePrimary = Color(0xFF673AB7)
        )
    }
    if (colorScheme != null) {
        MaterialTheme(colorScheme = colorScheme, content = content)
    } else {
        MaterialTheme(content = content)
    }
}
