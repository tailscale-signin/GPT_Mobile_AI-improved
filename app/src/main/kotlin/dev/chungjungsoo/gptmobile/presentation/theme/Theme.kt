package dev.chungjungsoo.gptmobile.presentation.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import dev.chungjungsoo.gptmobile.data.dto.CustomThemePalette
import dev.chungjungsoo.gptmobile.data.model.DynamicTheme
import dev.chungjungsoo.gptmobile.data.model.ThemeMode

@Immutable
data class ExtendedColorScheme(
    val customColor1: ColorFamily,
    val chatGPTOfficialColor: ColorFamily,
    val customColor2: ColorFamily
)

val extendedLight = ExtendedColorScheme(
    ColorFamily(customColor1Light, onCustomColor1Light, customColor1ContainerLight, onCustomColor1ContainerLight),
    ColorFamily(chatGPTOfficialColorLight, onChatGPTOfficialColorLight, chatGPTOfficialColorContainerLight, onChatGPTOfficialColorContainerLight),
    ColorFamily(customColor2Light, onCustomColor2Light, customColor2ContainerLight, onCustomColor2ContainerLight)
)

val extendedDark = ExtendedColorScheme(
    ColorFamily(customColor1Dark, onCustomColor1Dark, customColor1ContainerDark, onCustomColor1ContainerDark),
    ColorFamily(chatGPTOfficialColorDark, onChatGPTOfficialColorDark, chatGPTOfficialColorContainerDark, onChatGPTOfficialColorContainerDark),
    ColorFamily(customColor2Dark, onCustomColor2Dark, customColor2ContainerDark, onCustomColor2ContainerDark)
)

val extendedLightMediumContrast = ExtendedColorScheme(
    ColorFamily(customColor1LightMediumContrast, onCustomColor1LightMediumContrast, customColor1ContainerLightMediumContrast, onCustomColor1ContainerLightMediumContrast),
    ColorFamily(chatGPTOfficialColorLightMediumContrast, onChatGPTOfficialColorLightMediumContrast, chatGPTOfficialColorContainerLightMediumContrast, onChatGPTOfficialColorContainerLightMediumContrast),
    ColorFamily(customColor2LightMediumContrast, onCustomColor2LightMediumContrast, customColor2ContainerLightMediumContrast, onCustomColor2ContainerLightMediumContrast)
)

val extendedLightHighContrast = ExtendedColorScheme(
    ColorFamily(customColor1LightHighContrast, onCustomColor1LightHighContrast, customColor1ContainerLightHighContrast, onCustomColor1ContainerLightHighContrast),
    ColorFamily(chatGPTOfficialColorLightHighContrast, onChatGPTOfficialColorLightHighContrast, chatGPTOfficialColorContainerLightHighContrast, onChatGPTOfficialColorContainerLightHighContrast),
    ColorFamily(customColor2LightHighContrast, onCustomColor2LightHighContrast, customColor2ContainerLightHighContrast, onCustomColor2ContainerLightHighContrast)
)

val extendedDarkMediumContrast = ExtendedColorScheme(
    ColorFamily(customColor1DarkMediumContrast, onCustomColor1DarkMediumContrast, customColor1ContainerDarkMediumContrast, onCustomColor1ContainerDarkMediumContrast),
    ColorFamily(chatGPTOfficialColorDarkMediumContrast, onChatGPTOfficialColorDarkMediumContrast, chatGPTOfficialColorContainerDarkMediumContrast, onChatGPTOfficialColorContainerDarkMediumContrast),
    ColorFamily(customColor2DarkMediumContrast, onCustomColor2DarkMediumContrast, customColor2ContainerDarkMediumContrast, onCustomColor2ContainerDarkMediumContrast)
)

val extendedDarkHighContrast = ExtendedColorScheme(
    ColorFamily(customColor1DarkHighContrast, onCustomColor1DarkHighContrast, customColor1ContainerDarkHighContrast, onCustomColor1ContainerDarkHighContrast),
    ColorFamily(chatGPTOfficialColorDarkHighContrast, onChatGPTOfficialColorDarkHighContrast, chatGPTOfficialColorContainerDarkHighContrast, onChatGPTOfficialColorContainerDarkHighContrast),
    ColorFamily(customColor2DarkHighContrast, onCustomColor2DarkHighContrast, customColor2ContainerDarkHighContrast, onCustomColor2ContainerDarkHighContrast)
)

@Immutable
data class ColorFamily(
    val color: Color,
    val onColor: Color,
    val colorContainer: Color,
    val onColorContainer: Color
)

val unspecified_scheme = ColorFamily(Color.Unspecified, Color.Unspecified, Color.Unspecified, Color.Unspecified)

@Composable
fun GPTMobileTheme(
    dynamicTheme: DynamicTheme = DynamicTheme.OFF,
    themeMode: ThemeMode = ThemeMode.DARK,
    customPrimaryArgb: Long? = null,
    customPalette: CustomThemePalette? = null,
    content: @Composable () -> Unit
) {
    val useDarkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }
    val colorScheme = rememberThemeColorScheme(dynamicTheme, useDarkTheme, customPrimaryArgb, customPalette)
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.setDecorFitsSystemWindows(window, false)
            val light = colorScheme.background.luminance() > 0.179f
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = light
                isAppearanceLightNavigationBars = light
            }
        }
    }
    MaterialTheme(colorScheme = colorScheme, typography = AppTypography, content = content)
}

/** Share the exact same resolution and wallpaper invalidation in the gallery and the app. */
@Composable
internal fun rememberThemeColorScheme(
    dynamic: DynamicTheme,
    dark: Boolean,
    primary: Long?,
    palette: CustomThemePalette?
): ColorScheme {
    val wallpaper = if (dynamic == DynamicTheme.ON) {
        val context = LocalContext.current
        remember(context, LocalConfiguration.current, dark) {
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
    } else {
        null
    }
    return remember(dynamic, dark, primary, palette, wallpaper) {
        resolveThemeColorScheme(dynamic, dark, primary, palette, wallpaper)
    }
}
