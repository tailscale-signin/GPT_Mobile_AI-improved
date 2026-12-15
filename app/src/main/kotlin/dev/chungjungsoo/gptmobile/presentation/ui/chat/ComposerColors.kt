package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

@Immutable
internal data class ComposerColors(
    val surface: Color,
    val text: Color,
    val placeholder: Color,
    val accent: Color,
    val outline: Color,
    val focusedOutline: Color,
    val button: Color,
    val onButton: Color
)

/** An opaque recessed plate: bright transcript content can never lighten the input. */
internal fun composerColors(scheme: ColorScheme): ComposerColors {
    val background = scheme.background.copy(alpha = 1f)
    val target = background.luminance() * 0.60f
    val tinted = lerp(background, scheme.primary.copy(alpha = 1f), 0.10f)
    var low = 0f
    var high = 1f
    repeat(24) {
        val middle = (low + high) / 2f
        if (lerp(Color.Black, tinted, middle).luminance() > target) high = middle else low = middle
    }
    val surface = if (target <= 0f) Color.Black else lerp(Color.Black, tinted, low)
    val accent = composerContrast(scheme.primary.copy(alpha = 1f), surface, 4.5f)
    val text = composerContrast(lerp(scheme.onSurface.copy(alpha = 1f), accent, 0.08f), surface, 7f)
    val placeholder = composerContrast(lerp(surface, accent, 0.62f), surface, 4.5f)
    val button = lerp(surface, accent, 0.22f)
    return ComposerColors(
        surface,
        text,
        placeholder,
        accent,
        lerp(surface, accent, 0.30f),
        lerp(surface, accent, 0.65f),
        button,
        composerContrast(accent, button, 4.5f)
    )
}

internal fun composerContrastRatio(first: Color, second: Color): Float {
    val a = first.luminance()
    val b = second.luminance()
    return (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
}

private fun composerContrast(candidate: Color, surface: Color, minimum: Float): Color {
    if (composerContrastRatio(candidate, surface) >= minimum) return candidate
    val end = if (composerContrastRatio(Color.White, surface) >= composerContrastRatio(Color.Black, surface)) Color.White else Color.Black
    var low = 0f
    var high = 1f
    repeat(24) {
        val middle = (low + high) / 2f
        if (composerContrastRatio(lerp(candidate, end, middle), surface) < minimum) low = middle else high = middle
    }
    return lerp(candidate, end, high)
}

@Composable
internal fun rememberComposerColors(): ComposerColors {
    val scheme = MaterialTheme.colorScheme
    return remember(scheme) { composerColors(scheme) }
}
