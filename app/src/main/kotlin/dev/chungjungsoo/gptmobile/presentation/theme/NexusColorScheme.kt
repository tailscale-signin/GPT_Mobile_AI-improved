package dev.chungjungsoo.gptmobile.presentation.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import dev.chungjungsoo.gptmobile.data.dto.CustomThemePalette
import dev.chungjungsoo.gptmobile.data.dto.NexusPalettes
import dev.chungjungsoo.gptmobile.data.model.DynamicTheme

private val darkBase = darkColorScheme()
private val lightBase = lightColorScheme()

private fun Color.mix(overlay: Color, amount: Float): Color = overlay.copy(alpha = amount).compositeOver(this)

private fun Color.foreground(): Color = if (luminance() > 0.179f) Color.Black else Color.White

/** Use a touch of the accent in body text, falling back to the highest contrast for custom colours. */
private fun Color.ink(accent: Color): Color {
    val strongest = foreground()
    return strongest.mix(accent, 0.1f).takeIf { contrastRatio(it, this) >= 7.0 } ?: strongest
}

/**
 * Preserve the four user-selected colours exactly, even for pure white and OLED black.
 * Elevation, selection, fixed accents and inverse roles are derived from the same palette.
 */
internal fun customPaletteColorScheme(baseScheme: ColorScheme, palette: CustomThemePalette): ColorScheme {
    val primary = Color(palette.primary)
    val secondary = Color(palette.secondary)
    val tertiary = primary.mix(secondary, 0.48f)
    val background = Color(palette.background)
    val surface = Color(palette.surface)
    val ink = surface.ink(primary)
    val dark = surface.foreground() == Color.White
    val highest = surface.mix(ink, 0.075f)
    fun container(accent: Color) = surface.mix(accent, if (dark) 0.18f else 0.12f)
    val primaryContainer = container(primary)
    // Distinguish action emphasis by tone when both accent swatches match.
    val secondaryContainer = if (secondary == primary) surface.mix(secondary, if (dark) 0.10f else 0.07f) else container(secondary)
    val tertiaryContainer = if (secondary == primary) surface.mix(tertiary, if (dark) 0.14f else 0.09f) else container(tertiary)
    val inverse = surface.mix(ink, 0.92f)
    return baseScheme.copy(
        primary = primary,
        onPrimary = primary.foreground(),
        primaryContainer = primaryContainer,
        onPrimaryContainer = primaryContainer.ink(primary),
        secondary = secondary,
        onSecondary = secondary.foreground(),
        secondaryContainer = secondaryContainer,
        onSecondaryContainer = secondaryContainer.ink(secondary),
        tertiary = tertiary,
        onTertiary = tertiary.foreground(),
        tertiaryContainer = tertiaryContainer,
        onTertiaryContainer = tertiaryContainer.ink(tertiary),
        background = background,
        onBackground = background.ink(primary),
        surface = surface,
        onSurface = ink,
        surfaceTint = primary,
        surfaceVariant = highest,
        onSurfaceVariant = surface.mix(ink, 0.76f),
        surfaceContainerLowest = background,
        surfaceContainerLow = background.mix(surface, 0.65f),
        surfaceContainer = surface,
        surfaceContainerHigh = surface.mix(ink, 0.04f),
        // Material 3 filled cards use this role. Keep matching card and canvas selections flat.
        surfaceContainerHighest = if (surface == background) surface else highest,
        surfaceDim = if (dark) background else highest,
        surfaceBright = if (dark) highest else background,
        outline = surface.mix(ink, 0.54f),
        outlineVariant = surface.mix(ink, 0.17f),
        scrim = Color.Black,
        inverseSurface = inverse,
        inverseOnSurface = inverse.ink(primary),
        inversePrimary = primary.mix(inverse.foreground(), 0.72f),
        primaryFixed = primary.mix(Color.White, 0.78f),
        primaryFixedDim = primary.mix(Color.White, 0.6f),
        onPrimaryFixed = primary.mix(Color.Black, 0.86f),
        onPrimaryFixedVariant = primary.mix(Color.Black, 0.72f),
        secondaryFixed = secondary.mix(Color.White, 0.78f),
        secondaryFixedDim = secondary.mix(Color.White, 0.6f),
        onSecondaryFixed = secondary.mix(Color.Black, 0.86f),
        onSecondaryFixedVariant = secondary.mix(Color.Black, 0.72f),
        tertiaryFixed = tertiary.mix(Color.White, 0.78f),
        tertiaryFixedDim = tertiary.mix(Color.White, 0.6f),
        onTertiaryFixed = tertiary.mix(Color.Black, 0.86f),
        onTertiaryFixedVariant = tertiary.mix(Color.Black, 0.72f)
    )
}

internal fun resolveThemeColorScheme(
    dynamicTheme: DynamicTheme,
    useDarkTheme: Boolean,
    customPrimaryArgb: Long?,
    customPalette: CustomThemePalette?,
    dynamicScheme: ColorScheme? = null
): ColorScheme {
    if (dynamicTheme == DynamicTheme.ON && dynamicScheme != null) return tintNeutralSurfaces(dynamicScheme)
    val defaults = NexusPalettes.defaultFor(useDarkTheme).palette
    val palette = when {
        dynamicTheme == DynamicTheme.ON -> defaults
        customPalette != null -> customPalette
        customPrimaryArgb != null -> defaults.copy(primary = customPrimaryArgb, secondary = customPrimaryArgb)
        else -> defaults
    }
    // Custom palettes are fixed across modes. Error roles must follow the visible surface.
    val base = if (Color(palette.surface).foreground() == Color.White) darkBase else lightBase
    return customPaletteColorScheme(base, palette)
}

/** Only wallpaper-derived neutrals get a subtle tint. User-picked neutral colours stay exact. */
internal fun tintNeutralSurfaces(scheme: ColorScheme): ColorScheme {
    fun isNeutral(color: Color): Boolean = maxOf(color.red, color.green, color.blue) - minOf(color.red, color.green, color.blue) < 0.06f
    fun tinted(color: Color): Color = if (isNeutral(color)) color.mix(scheme.primary, 0.05f) else color
    return scheme.copy(
        background = tinted(scheme.background),
        surface = tinted(scheme.surface),
        surfaceVariant = tinted(scheme.surfaceVariant),
        surfaceDim = tinted(scheme.surfaceDim),
        surfaceBright = tinted(scheme.surfaceBright),
        surfaceContainerLowest = tinted(scheme.surfaceContainerLowest),
        surfaceContainerLow = tinted(scheme.surfaceContainerLow),
        surfaceContainer = tinted(scheme.surfaceContainer),
        surfaceContainerHigh = tinted(scheme.surfaceContainerHigh),
        surfaceContainerHighest = tinted(scheme.surfaceContainerHighest)
    )
}
