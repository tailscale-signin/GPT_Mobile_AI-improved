package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.FeatureSettingsJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginSettingsTest {
    @Test
    fun defaultsAndAdvancedDestinations() {
        val defaults = AppFeatureSettings()
        assertTrue(defaults.gatewayPluginEnabled)
        assertFalse(defaults.localModelsEnabled)
        assertFalse(defaults.showSettingsOverview)
        assertFalse(defaults.ultraIntelligenceEnabled)
        val keys = visibleAdvancedKeys(defaults)
        assertTrue(keys.size + 1 in 10..20)
        assertTrue(keys.all { key -> advancedTargets.any { it.key == key } })
        assertFalse("ultra" in keys)
        assertEquals(keys + "ultra", visibleAdvancedKeys(defaults.copy(ultraIntelligenceEnabled = true)))
        assertFalse(SettingsSearchRegistry.entries.any { it.key == "debug.runs" })
    }

    @Test
    fun portablePreferencesSurviveChangesToOtherFields() {
        val defaults = AppFeatureSettings()
        val changed = defaults.copy(
            gatewayPluginEnabled = false,
            localModelsEnabled = true,
            ultraIntelligenceEnabled = true,
            showSettingsOverview = true
        )
        val raw = FeatureSettingsJson.merge(null, defaults, changed)
        val restored = FeatureSettingsJson.decode(FeatureSettingsJson.merge(raw, changed, changed.copy(compactChatList = true)))
        assertFalse(restored.gatewayPluginEnabled)
        assertTrue(restored.localModelsEnabled)
        assertTrue(restored.ultraIntelligenceEnabled)
        assertTrue(restored.showSettingsOverview)
        assertTrue(restored.compactChatList)
    }
}
