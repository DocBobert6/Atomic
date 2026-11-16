package app.atomic

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily

// Atomic — design tokens and theme.
//
// Hypothetical modern GBA ("the GBA grew up"): indigo on charcoal,
// clean modern sans, monospace only for numbers and stats.
// Layouts are landscape-first (wide rows, tray across the width);
// orientation itself is never locked in the manifest.
// SPDX-License-Identifier: GPL-3.0-or-later

object AtomicColors {
    val charcoal = Color(0xFF1A191E)
    val indigo = Color(0xFF4C2CFF)
    val surface = Color(0xFF232228)
    val surfaceHigh = Color(0xFF2E2D33)
    val onBackground = Color.White
    val onSurface = Color.White
    val muted = Color(0xFFA7A6AD)
}

private val atomicColorScheme = darkColorScheme(
    primary = AtomicColors.indigo,
    onPrimary = Color.White,
    background = AtomicColors.charcoal,
    onBackground = AtomicColors.onBackground,
    surface = AtomicColors.surface,
    onSurface = AtomicColors.onSurface,
    surfaceVariant = AtomicColors.surfaceHigh,
    onSurfaceVariant = AtomicColors.muted,
    secondary = AtomicColors.indigo,
)

/** Monospace style for frame times, stats, and build info. */
val AtomicMono = TextStyle(fontFamily = FontFamily.Monospace)

private val atomicTypography = Typography()

/**
 * Atomic theme. Always the dark scheme: Atomic is indigo on charcoal
 * in every mode, so the system dark setting changes nothing here.
 */
@Composable
fun AtomicTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = atomicColorScheme,
        typography = atomicTypography,
        content = content,
    )
}
