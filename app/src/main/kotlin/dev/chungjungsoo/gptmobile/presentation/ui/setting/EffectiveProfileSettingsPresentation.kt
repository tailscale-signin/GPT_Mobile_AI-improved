package dev.chungjungsoo.gptmobile.presentation.ui.setting

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.context.EffectiveProfileSettings
import dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPolicy
import dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference
import dev.chungjungsoo.gptmobile.data.context.ProfileRoutePreview
import dev.chungjungsoo.gptmobile.data.context.ProfileStreamingPolicy
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterPolicy

internal fun effectiveProfileSettings(
    profile: PlatformV2,
    preference: ProfileReasoningPreference,
    effort: IntelligenceEffort? = null,
    conversationReasoning: Boolean? = null
): EffectiveProfileSettings {
    val override = runCatching {
        if (profile.compatibleType == ClientType.OPENROUTER) OpenRouterPolicy.decodeProfile(profile.openRouterRouting).first?.stream else null
    }
    val conversation = conversationReasoning?.let { if (it) ReasoningMode.ON else ReasoningMode.OFF }
    return EffectiveProfileSettings(
        effort,
        ProfileReasoningPolicy.resolve(ProfileReasoningPolicy.forSlider(preference, effort), conversation, true),
        if (override.isSuccess) ProfileStreamingPolicy.resolve(profile.stream, override.getOrNull()) else null,
        profile.compatibleType.name,
        profile.model,
        override.isSuccess,
        ProfileRoutePreview.origin(profile.apiUrl)
    )
}

@Composable
internal fun EffectiveProfileSettingsPanel(settings: EffectiveProfileSettings, enabled: Boolean, onEditOverrides: (() -> Unit)?) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("effective_profile_settings")) {
        Text("Configured profile settings", style = MaterialTheme.typography.titleSmall)
        Text(settings.summary, style = MaterialTheme.typography.bodySmall)
        Text("Provider capabilities and the admitted request determine supported effort. Serving model and request delivery are recorded after dispatch.", style = MaterialTheme.typography.labelSmall)
        if (onEditOverrides != null && (!settings.overridesValid || settings.streaming?.source == "PROVIDER_OVERRIDE")) {
            TextButton(enabled = enabled, onClick = onEditOverrides) { Text("Edit provider overrides") }
        }
    }
}

@Composable
internal fun OpenRouterDeliveryControls(profile: PlatformV2, onSave: (String?) -> Unit) {
    val raw = profile.openRouterRouting?.takeIf { it.isNotBlank() } ?: return
    val (settings, policy) = runCatching { OpenRouterPolicy.decodeProfile(raw) }.getOrNull() ?: return
    val overrides = dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterProfileOverrides.parse(raw)
    if (profile.stream && settings?.stream == false) {
        Text("The OpenRouter override turns off live text for this profile.", style = MaterialTheme.typography.bodySmall)
        TextButton(
            enabled = profile.enabled,
            modifier = Modifier.testTag("openrouter_inherit_stream"),
            onClick = { onSave(overrides.inheritStreaming().raw.toString()) }
        ) { Text("Use profile streaming") }
    }
    if (policy?.allowFallbacks == false) {
        Text("Provider fallback is off for this profile. Your connection limits and privacy rules still apply when it is enabled.", style = MaterialTheme.typography.bodySmall)
        if (!settings?.fallbackModels.isNullOrEmpty()) {
            Text("This can also enable the configured alternative models outside GitHub mode.", style = MaterialTheme.typography.bodySmall)
        }
        TextButton(
            enabled = profile.enabled,
            modifier = Modifier.testTag("openrouter_enable_provider_fallback"),
            onClick = { onSave(overrides.allowProviderFallback().raw.toString()) }
        ) { Text("Allow provider fallback") }
    }
}
