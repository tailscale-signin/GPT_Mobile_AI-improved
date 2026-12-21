package dev.chungjungsoo.gptmobile.presentation.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import dev.chungjungsoo.gptmobile.data.model.ReadingColors
import dev.chungjungsoo.gptmobile.data.model.ReadingComfortSettings

internal val LocalReadingComfort = staticCompositionLocalOf { ReadingComfortSettings() }
internal val LocalReadingMotionEnabled = staticCompositionLocalOf { true }

internal fun ReadingColors.palette(current: ColorScheme): ColorScheme {
    val (background, foreground, raised) = when (this) {
        ReadingColors.THEME -> return current
        ReadingColors.SOFT_DARK -> Triple(Color(0xFF141619), Color(0xFFE4E6EA), Color(0xFF20232A))
        ReadingColors.AMOLED -> Triple(Color.Black, Color(0xFFE5E7EB), Color(0xFF151518))
        ReadingColors.SOFT_LIGHT -> Triple(Color(0xFFFAFAFC), Color(0xFF202124), Color(0xFFEDEEF4))
        ReadingColors.WARM_PAPER -> Triple(Color(0xFFF3EDE1), Color(0xFF352E25), Color(0xFFE8DECB))
        ReadingColors.HIGH_CONTRAST -> Triple(Color.Black, Color.White, Color(0xFF191919))
    }
    val dark = background.luminance() < 0.18f
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        background = background,
        onBackground = foreground,
        surface = background,
        onSurface = foreground,
        onSurfaceVariant = foreground,
        surfaceVariant = raised,
        surfaceDim = background,
        surfaceBright = raised,
        surfaceContainerLowest = background,
        surfaceContainerLow = background,
        surfaceContainer = raised,
        surfaceContainerHigh = raised,
        surfaceContainerHighest = raised
    )
}
