package dev.chungjungsoo.gptmobile.presentation.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import dev.chungjungsoo.gptmobile.data.dto.NexusPalettes
import dev.chungjungsoo.gptmobile.data.dto.ThemePresets
import dev.chungjungsoo.gptmobile.data.dto.ThemeSetting
import dev.chungjungsoo.gptmobile.data.dto.withStableProfileIds
import dev.chungjungsoo.gptmobile.data.model.DynamicTheme
import dev.chungjungsoo.gptmobile.data.model.ThemeMode
import dev.chungjungsoo.gptmobile.presentation.ui.chat.composerColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusColorSchemeTest {
    @Test
    fun newAndClassicIdentitiesAreUniqueAndRestoreWithoutChangingSavedColours() {
        assertTrue(NexusPalettes.dark.size > NexusPalettes.light.size)
        assertTrue(NexusPalettes.dark.all { it.mode == ThemeMode.DARK })
        assertTrue(NexusPalettes.light.all { it.mode == ThemeMode.LIGHT })
        val profiles = ThemePresets.profiles
        assertEquals(profiles.size, profiles.distinctBy { it.id }.size)
        assertEquals(0xFF00FFDEL, profiles.single { it.id == "builtin:cyan" }.palette.primary)
        profiles.forEach {
            val stored = ThemeSetting(themeMode = it.mode, customPalette = it.palette, activeProfileId = it.id)
            assertEquals(stored, stored.withStableProfileIds())
        }
    }

    @Test
    fun implicitAndExplicitDefaultsMatchForBothSystemModes() {
        assertEquals("nexus:tide", ThemePresets.defaultProfile.id)
        val defaultScheme = resolveThemeColorScheme(DynamicTheme.OFF, true, null, null)
        assertEquals(Color(0xFF040A0E), defaultScheme.background)
        assertEquals(defaultScheme.background, defaultScheme.surface)
        assertEquals(defaultScheme.background, defaultScheme.surfaceContainerHighest)
        assertEquals(Color(0xFF8EE8DD), defaultScheme.primary)
        assertEquals(defaultScheme.primary, defaultScheme.secondary)
        assertEquals(0xFF9DBEFFL, NexusPalettes.dark.single { it.id == "nexus:orbit" }.palette.primary)
        for (dark in listOf(false, true)) {
            val preset = NexusPalettes.defaultFor(dark)
            val scheme = resolveThemeColorScheme(DynamicTheme.OFF, dark, null, null)
            assertEquals(Color(preset.palette.primary), scheme.primary)
            assertEquals(Color(preset.palette.background), scheme.background)
            assertEquals(Color(preset.palette.surface), scheme.surface)
        }
    }

    @Test
    fun everyNewPresetKeepsItsExactColoursAndReadableChatControls() {
        NexusPalettes.profiles.forEach { preset ->
            val palette = preset.palette
            val scheme = resolveThemeColorScheme(DynamicTheme.OFF, preset.mode == ThemeMode.DARK, null, palette)
            assertEquals(Color(palette.background), scheme.background)
            assertEquals(Color(palette.surface), scheme.surface)
            assertEquals(Color(palette.primary), scheme.primary)
            assertEquals(Color(palette.secondary), scheme.secondary)
            assertNotEquals(scheme.primaryContainer, scheme.secondaryContainer)
            assertNotEquals(scheme.surfaceContainerLow, scheme.surfaceContainerHigh)
            val input = composerColors(scheme)
            val checks = paletteContrastChecks(scheme) + listOf(
                ContrastCheck("Primary on raised card", contrastRatio(scheme.primary, scheme.surfaceContainerHighest)),
                ContrastCheck("Secondary button", contrastRatio(scheme.onSecondary, scheme.secondary)),
                ContrastCheck("Secondary card", contrastRatio(scheme.onSecondaryContainer, scheme.secondaryContainer)),
                ContrastCheck("Tertiary card", contrastRatio(scheme.onTertiaryContainer, scheme.tertiaryContainer)),
                ContrastCheck("Inverse link", contrastRatio(scheme.inversePrimary, scheme.inverseSurface)),
                ContrastCheck("Fixed button", contrastRatio(scheme.onPrimaryFixedVariant, scheme.primaryFixedDim)),
                ContrastCheck("Input", contrastRatio(input.text, input.surface), 7.0),
                ContrastCheck("Placeholder", contrastRatio(input.placeholder, input.surface)),
                ContrastCheck("Send button", contrastRatio(input.onButton, input.button))
            )
            val failures = checks.filterNot { it.passes }
            assertTrue("${preset.name} failed $failures", failures.isEmpty())
        }
    }

    @Test
    fun wallpaperWinsAndSwitchingItOffRestoresTheCustomColours() {
        val custom = NexusPalettes.light.first().palette
        val wallpaper = darkColorScheme(primary = Color(0xFFC9D2FF))
        assertEquals(wallpaper.primary, resolveThemeColorScheme(DynamicTheme.ON, true, null, custom, wallpaper).primary)
        assertEquals(Color.White, resolveThemeColorScheme(DynamicTheme.OFF, true, null, custom, wallpaper).background)
        assertEquals(Color.Black, resolveThemeColorScheme(DynamicTheme.OFF, true, null, NexusPalettes.dark.single { it.id == "nexus:eclipse" }.palette).background)
        assertEquals(Color(0xFFAABBCC), resolveThemeColorScheme(DynamicTheme.OFF, true, 0xFFAABBCC, null).primary)
    }
}
