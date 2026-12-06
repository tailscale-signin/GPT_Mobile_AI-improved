package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.lerp
import dev.chungjungsoo.gptmobile.data.voice.VoiceMicrophoneAction
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import dev.chungjungsoo.gptmobile.data.voice.microphoneAction

/** Pending capture and accepted/queued replies stay active through their preparation phases. */
internal fun voiceActivityActive(state: VoiceState): Boolean = state.microphoneAction != VoiceMicrophoneAction.LISTEN

@Composable
internal fun rememberVoiceActivityColorFraction(active: Boolean, motionEnabled: Boolean = voiceMotionEnabled()): State<Float> {
    val fraction = remember { Animatable(if (active) 1f else 0f) }
    LaunchedEffect(active, motionEnabled) {
        val target = if (active) 1f else 0f
        if (motionEnabled) {
            if (fraction.value != target) fraction.animateTo(target, tween(2000, easing = LinearEasing))
        } else {
            fraction.snapTo(target)
        }
    }
    return fraction.asState()
}

/** Remove chroma while retaining luminance, alpha and the theme's light/dark contrast. */
internal fun voiceActivityColor(color: Color, fraction: Float): Color {
    val progress = fraction.takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: 0f
    if (progress == 1f || color == Color.Unspecified) return color
    val linear = color.convert(ColorSpaces.LinearSrgb)
    val luminance = .2126f * linear.red + .7152f * linear.green + .0722f * linear.blue
    val neutral = Color(luminance, luminance, luminance, color.alpha, ColorSpaces.LinearSrgb).convert(color.colorSpace)
    return if (progress == 0f) neutral else lerp(neutral, color, progress)
}

/** Scope every central text/container role together, including reviewed text and recovery controls. */
internal fun voiceActivityColorScheme(colors: ColorScheme, fraction: Float): ColorScheme = colors.copy(
    primary = voiceActivityColor(colors.primary, fraction),
    onPrimary = voiceActivityColor(colors.onPrimary, fraction),
    primaryContainer = voiceActivityColor(colors.primaryContainer, fraction),
    onPrimaryContainer = voiceActivityColor(colors.onPrimaryContainer, fraction),
    inversePrimary = voiceActivityColor(colors.inversePrimary, fraction),
    secondary = voiceActivityColor(colors.secondary, fraction),
    onSecondary = voiceActivityColor(colors.onSecondary, fraction),
    secondaryContainer = voiceActivityColor(colors.secondaryContainer, fraction),
    onSecondaryContainer = voiceActivityColor(colors.onSecondaryContainer, fraction),
    tertiary = voiceActivityColor(colors.tertiary, fraction),
    onTertiary = voiceActivityColor(colors.onTertiary, fraction),
    tertiaryContainer = voiceActivityColor(colors.tertiaryContainer, fraction),
    onTertiaryContainer = voiceActivityColor(colors.onTertiaryContainer, fraction),
    background = voiceActivityColor(colors.background, fraction),
    onBackground = voiceActivityColor(colors.onBackground, fraction),
    surface = voiceActivityColor(colors.surface, fraction),
    onSurface = voiceActivityColor(colors.onSurface, fraction),
    surfaceVariant = voiceActivityColor(colors.surfaceVariant, fraction),
    onSurfaceVariant = voiceActivityColor(colors.onSurfaceVariant, fraction),
    surfaceTint = voiceActivityColor(colors.surfaceTint, fraction),
    inverseSurface = voiceActivityColor(colors.inverseSurface, fraction),
    inverseOnSurface = voiceActivityColor(colors.inverseOnSurface, fraction),
    error = voiceActivityColor(colors.error, fraction),
    onError = voiceActivityColor(colors.onError, fraction),
    errorContainer = voiceActivityColor(colors.errorContainer, fraction),
    onErrorContainer = voiceActivityColor(colors.onErrorContainer, fraction),
    outline = voiceActivityColor(colors.outline, fraction),
    outlineVariant = voiceActivityColor(colors.outlineVariant, fraction),
    scrim = voiceActivityColor(colors.scrim, fraction),
    surfaceBright = voiceActivityColor(colors.surfaceBright, fraction),
    surfaceDim = voiceActivityColor(colors.surfaceDim, fraction),
    surfaceContainer = voiceActivityColor(colors.surfaceContainer, fraction),
    surfaceContainerHigh = voiceActivityColor(colors.surfaceContainerHigh, fraction),
    surfaceContainerHighest = voiceActivityColor(colors.surfaceContainerHighest, fraction),
    surfaceContainerLow = voiceActivityColor(colors.surfaceContainerLow, fraction),
    surfaceContainerLowest = voiceActivityColor(colors.surfaceContainerLowest, fraction),
    primaryFixed = voiceActivityColor(colors.primaryFixed, fraction),
    primaryFixedDim = voiceActivityColor(colors.primaryFixedDim, fraction),
    onPrimaryFixed = voiceActivityColor(colors.onPrimaryFixed, fraction),
    onPrimaryFixedVariant = voiceActivityColor(colors.onPrimaryFixedVariant, fraction),
    secondaryFixed = voiceActivityColor(colors.secondaryFixed, fraction),
    secondaryFixedDim = voiceActivityColor(colors.secondaryFixedDim, fraction),
    onSecondaryFixed = voiceActivityColor(colors.onSecondaryFixed, fraction),
    onSecondaryFixedVariant = voiceActivityColor(colors.onSecondaryFixedVariant, fraction),
    tertiaryFixed = voiceActivityColor(colors.tertiaryFixed, fraction),
    tertiaryFixedDim = voiceActivityColor(colors.tertiaryFixedDim, fraction),
    onTertiaryFixed = voiceActivityColor(colors.onTertiaryFixed, fraction),
    onTertiaryFixedVariant = voiceActivityColor(colors.onTertiaryFixedVariant, fraction)
)
