package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.voice.SpeechLanguage
import dev.chungjungsoo.gptmobile.data.voice.VoiceLanguageOutput
import dev.chungjungsoo.gptmobile.data.voice.VoicePortugueseProfile
import dev.chungjungsoo.gptmobile.data.voice.VoiceReplyLanguages
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationPair

/** The settings page keeps language controls inline; the conversation's quick picker stays available. */
@Composable
internal fun VoiceReplyLanguageSettings(
    selected: String,
    profiles: List<SpeechLanguage>,
    select: (String) -> Unit,
    translationMode: Boolean,
    changeTranslationMode: (Boolean) -> Unit,
    translationPair: VoiceTranslationPair,
    changeTranslationPair: (VoiceTranslationPair) -> Unit,
    portugueseProfile: VoicePortugueseProfile,
    changePortugueseProfile: (VoicePortugueseProfile) -> Unit,
    translationSetup: @Composable () -> Unit,
    portugueseSetup: @Composable () -> Unit = {}
) {
    VoiceSettingSwitch("Translate only", translationMode, changeTranslationMode)
    if (translationMode) {
        Text("Speak either language to translate into the other. Questions and instructions are translated directly.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        VoiceTranslationPairSettings(translationPair, changeTranslationPair)
        translationSetup()
    } else {
        VoiceChoice("Reply language", selected, profiles.map { it.tag to it.label }, select)
        if (profiles.firstOrNull { it.tag == selected }?.voices?.isEmpty() == true) {
            Text("Text replies are available. A compatible speaking voice is not installed.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (!translationMode && selected == "pt-PT" || translationMode && "pt-PT" in listOf(translationPair.baseLanguage, translationPair.translationLanguage)) {
        VoicePortugueseProfileChoices(portugueseProfile, changePortugueseProfile)
        portugueseSetup()
    }
}

@Composable
internal fun VoiceTranslationPairSettings(value: VoiceTranslationPair, change: (VoiceTranslationPair) -> Unit) {
    val pair = value.normalized()
    val choices = VoiceReplyLanguages.translationProfiles
    val base = choices.first { it.tag == pair.baseLanguage }
    val target = choices.first { it.tag == pair.translationLanguage }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.testTag("voice_translation_base_language")) {
            VoiceChoice("Base language", base.tag, choices.filter { it.tag != target.tag }.map { it.tag to it.label }, { tag ->
                change(pair.copy(baseLanguage = tag, baseRate = null, baseOutput = VoiceLanguageOutput.defaultForLanguage(tag), sourceLanguage = if (pair.sourceLanguage == base.tag) tag else pair.sourceLanguage).normalized())
            })
        }
        Column(Modifier.testTag("voice_translation_base_voice")) {
            if (base.tag == "pt-PT") {
                VoiceChoice("Portuguese output", pair.baseOutput.name, VoiceLanguageOutput.entries.map { it.name to if (it == VoiceLanguageOutput.SPOKEN) "Spoken" else "Text only" }, {
                    change(pair.copy(baseOutput = VoiceLanguageOutput.valueOf(it)).normalized())
                })
            }
            if (base.voices.isEmpty()) {
                Text("${base.label} · Text only; no compatible voice is installed.", style = MaterialTheme.typography.bodySmall)
            } else {
                VoiceChoice("Voice for ${base.label}", pair.baseVoiceId, base.voices.map { it to VoiceReplyLanguages.voiceLabel(it) }, {
                    change(pair.copy(baseVoiceId = it, baseOutput = VoiceLanguageOutput.SPOKEN).normalized())
                })
            }
        }
        Column(Modifier.testTag("voice_translation_target_language")) {
            VoiceChoice("Translation language", target.tag, choices.filter { it.tag != base.tag }.map { it.tag to it.label }, { tag ->
                change(pair.copy(translationLanguage = tag, translationRate = null, translationOutput = VoiceLanguageOutput.defaultForLanguage(tag), sourceLanguage = if (pair.sourceLanguage == target.tag) tag else pair.sourceLanguage).normalized())
            })
        }
        Column(Modifier.testTag("voice_translation_target_voice")) {
            if (target.tag == "pt-PT") {
                VoiceChoice("Portuguese output", pair.translationOutput.name, VoiceLanguageOutput.entries.map { it.name to if (it == VoiceLanguageOutput.SPOKEN) "Spoken" else "Text only" }, {
                    change(pair.copy(translationOutput = VoiceLanguageOutput.valueOf(it)).normalized())
                })
            }
            if (target.voices.isEmpty()) {
                Text("${target.label} · Text only; no compatible voice is installed.", style = MaterialTheme.typography.bodySmall)
            } else {
                VoiceChoice("Voice for ${target.label}", pair.translationVoiceId, target.voices.map { it to VoiceReplyLanguages.voiceLabel(it) }, {
                    change(pair.copy(translationVoiceId = it, translationOutput = VoiceLanguageOutput.SPOKEN).normalized())
                })
            }
        }
        TranslationRateChoice(base.label, pair.baseRate) { change(pair.copy(baseRate = it)) }
        TranslationRateChoice(target.label, pair.translationRate) { change(pair.copy(translationRate = it)) }
        Column(Modifier.testTag("voice_translation_source_language")) {
            val automatic = if (pair.requiresExplicitSource) "Choose the spoken variety" else "Auto · either language"
            VoiceChoice("Spoken language", pair.sourceLanguage.orEmpty(), listOf("" to automatic, base.tag to base.label, target.tag to target.label), {
                change(pair.copy(sourceLanguage = it.takeIf(String::isNotEmpty)).normalized())
            })
            if (pair.requiresExplicitSource) Text("Choose the spoken variety to set the translation direction.", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun TranslationRateChoice(label: String, selected: Float?, change: (Float?) -> Unit) {
    val rates = listOf(0.75f, 0.9f, 1f, 1.1f, 1.25f, 1.5f)
    VoiceChoice(
        "Speed for $label",
        selected?.toString().orEmpty(),
        listOf("" to "Voice default") + rates.map { it.toString() to "${it}×" },
        { change(it.toFloatOrNull()) }
    )
}
