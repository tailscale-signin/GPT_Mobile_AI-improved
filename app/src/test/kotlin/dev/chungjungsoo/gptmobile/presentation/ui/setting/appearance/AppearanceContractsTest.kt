package dev.chungjungsoo.gptmobile.presentation.ui.setting.appearance

import dev.chungjungsoo.gptmobile.data.dto.ThemePresets
import dev.chungjungsoo.gptmobile.data.dto.ThemeSetting
import dev.chungjungsoo.gptmobile.data.dto.withStableProfileIds
import dev.chungjungsoo.gptmobile.data.model.DynamicTheme
import dev.chungjungsoo.gptmobile.data.model.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppearanceContractsTest {
    @Test fun legacyDuplicateNamesReceiveStableDistinctIds() {
        val profile = ThemePresets.defaultProfile.copy(name = "Duplicate")
        val old = ThemeSetting(savedProfiles = listOf(profile, profile))
        val upgraded = old.withStableProfileIds()
        assertEquals(2, upgraded.savedProfiles.map { it.id }.distinct().size)
        assertEquals(upgraded, old.withStableProfileIds())
        assertEquals(upgraded, upgraded.withStableProfileIds())
    }

    @Test fun applyingDraftPreservesConcurrentSavedLibraryChanges() {
        val source = ThemeSetting()
        val draft = AppearanceDraft.from(source).copy(mode = ThemeMode.LIGHT)
        val newest = source.copy(savedProfiles = listOf(ThemePresets.defaultProfile))
        assertEquals(newest.savedProfiles, draft.applyTo(newest).savedProfiles)
        assertEquals(ThemeMode.LIGHT, draft.applyTo(newest).themeMode)
    }

    @Test fun hexRejectsOverlongInputInsteadOfTruncating() {
        assertEquals(0xFF00FFDEL, parseThemeHex("#00ffde"))
        assertNull(parseThemeHex("#00FFDE00"))
        assertNull(parseThemeHex("#000"))
        assertNull(parseThemeHex("#GGGGGG"))
    }

    @Test fun namesCountUnicodeCodepoints() {
        assertEquals("😀".repeat(40), validName("😀".repeat(40)))
        assertTrue(runCatching { validName("😀".repeat(41)) }.isFailure)
        assertTrue(runCatching { validName("   ") }.isFailure)
    }

    @Test fun explicitIdentityDisambiguatesEqualPalettesAndDeletionPreservesColours() {
        val a = ThemePresets.defaultProfile.copy(id = "saved:a", name = "A")
        val b = a.copy(id = "saved:b", name = "B")
        val theme = ThemeSetting(customPalette = a.palette, savedProfiles = listOf(a, b), activeProfileId = b.id)
        assertEquals(b.id, theme.withStableProfileIds().activeProfileId)
        assertEquals(b.id, theme.copy(savedProfiles = listOf(a, b.copy(name = "Renamed"))).withStableProfileIds().activeProfileId)
        val removed = theme.copy(savedProfiles = listOf(a)).withStableProfileIds()
        assertEquals("custom", removed.activeProfileId)
        assertEquals(a.palette, removed.customPalette)
        assertEquals("custom", theme.copy(activeProfileId = null).withStableProfileIds().activeProfileId)
    }

    @Test fun systemModeSwitchesBetweenDefaultPalettesAndWallpaperOverridesSelection() {
        val default = ThemePresets.defaultProfile
        val fixed = AppearanceDraft(ThemeMode.DARK, DynamicTheme.OFF, default.palette.primary, default.palette, default.id)
        assertEquals(fixed, fixed.withDisplayMode(ThemeMode.DARK))
        val system = fixed.withDisplayMode(ThemeMode.SYSTEM)
        assertNull(system.palette)
        assertEquals("nexus:snow", system.selectedProfile(emptyList(), systemDark = false)?.id)
        assertEquals("nexus:orbit", system.selectedProfile(emptyList(), systemDark = true)?.id)
        assertNull(fixed.copy(dynamic = DynamicTheme.ON).selectedProfile(emptyList(), systemDark = true))
    }

    @Test fun modeChangeDoesNotEraseSavedOrEditedColours() {
        val saved = ThemePresets.defaultProfile.copy(id = "saved:mytheme")
        val fixed = AppearanceDraft(ThemeMode.DARK, DynamicTheme.OFF, saved.palette.primary, saved.palette, saved.id)
        assertEquals(saved.palette, fixed.withDisplayMode(ThemeMode.LIGHT).palette)
        val edited = fixed.copy(activeProfileId = "custom", palette = saved.palette.copy(secondary = 0xFF89CDEF))
        assertEquals(edited.palette, edited.withDisplayMode(ThemeMode.SYSTEM).palette)
    }

    @Test fun wallpaperOverrideRetainsTheSelectedPaletteAcrossRestart() {
        val profile = ThemePresets.defaultProfile
        val before = ThemeSetting(
            customPalette = profile.palette,
            customPrimaryArgb = profile.palette.primary,
            activeProfileId = profile.id
        )
        val wallpaper = before.copy(dynamicTheme = DynamicTheme.ON).withStableProfileIds()
        assertNull(AppearanceDraft.from(wallpaper).selectedProfile(emptyList(), systemDark = true))
        assertEquals(before, wallpaper.copy(dynamicTheme = DynamicTheme.OFF).withStableProfileIds())
    }
}
