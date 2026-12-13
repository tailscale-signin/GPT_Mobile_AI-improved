package dev.chungjungsoo.gptmobile.data.model

import kotlinx.serialization.Serializable

// Exact selected constructor fields; unrelated feature types are excluded.
@Serializable
data class AppFeatureSettings(
    val settingsHome: SettingsHomeConfiguration = SettingsHomeConfiguration(),
    val edgeFades: Boolean = true,
    val assistConfigVersion: Int = 1,
    val conversationCombined: Map<Int, ConversationCombinedSettings> = emptyMap(),
    val conversationIdentities: Map<Int, String> = emptyMap(),
    val deferredConversationCombined: Map<String, ConversationCombinedSettings> = emptyMap(),
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val deferredConversationIntelligenceEffort: Map<String, String> = emptyMap(),
    val combinedSettingsJournal: Map<Int, CombinedSettingsSaveOperation> = emptyMap(),
    val combinedSettingsDeletions: Map<Int, String> = emptyMap(),
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val conversationIntelligenceEffort: Map<Int, dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort> = emptyMap(),
)
