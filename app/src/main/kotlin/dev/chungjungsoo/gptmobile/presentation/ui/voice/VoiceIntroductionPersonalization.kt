package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechVoices
import dev.chungjungsoo.gptmobile.data.voice.PortugueseSpeechCatalog
import dev.chungjungsoo.gptmobile.data.voice.SpeechLanguages
import dev.chungjungsoo.gptmobile.data.voice.VoiceLanguageOutput
import dev.chungjungsoo.gptmobile.data.voice.VoiceReplyLanguages
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechBackend
import java.util.Locale

/** A candidate voice can be heard before it is committed; all choices use the current engine's catalog. */
@Composable
internal fun VoiceIntroductionPersonalization(
    preferences: VoicePreferences,
    backend: VoiceBackendSettings,
    speechReady: Boolean,
    previewState: VoiceSetupPreviewState,
    save: (VoicePreferences) -> Unit,
    selectStreamingVoice: (String) -> Unit,
    preview: (String, VoicePreferences) -> Unit,
    stopPreview: () -> Unit,
    setup: () -> Unit,
    next: () -> Unit
) {
    val engine = backend.backend.streamingEngine()
    val languages = when {
        backend.backend == VoiceSpeechBackend.PORTUGUESE_CPU -> listOf(PortugueseSpeechCatalog.profile)
        backend.backend.isCompiledPocket -> listOf(backend.synthesisProfile(preferences.synthesis))
        engine != null && !engine.isKokoro -> MediaPipeSpeechVoices.profiles(engine)
        else -> SpeechLanguages.synthesis
    }
    val profile = backend.synthesisProfile(preferences.synthesis)
    val selectedVoice = if (backend.backend.usesKokoroVoices) preferences.synthesis.voiceId else backend.streamingVoiceId
    var candidate by rememberSaveable(backend.backend.name, profile.tag, selectedVoice) { mutableStateOf(selectedVoice.orEmpty()) }
    val candidateVoice = candidate.takeIf { it in profile.voices } ?: profile.voices.firstOrNull().orEmpty()
    val recognitionLanguages = (listOf(preferences.language) + preferences.recognitionModel.supportedLanguages).distinct()
        .map { it to Locale.forLanguageTag(it).displayName }

    fun commitVoice() {
        if (candidateVoice.isBlank() || candidateVoice == selectedVoice) return
        stopPreview()
        if (backend.backend.usesKokoroVoices) {
            save(preferences.copy(synthesis = preferences.synthesis.selectVoice(candidateVoice), replyLanguage = profile.tag, replyLanguageExplicit = true, replyOutput = VoiceLanguageOutput.SPOKEN))
        } else {
            selectStreamingVoice(candidateVoice)
            save(preferences.copy(replyLanguage = profile.tag, replyLanguageExplicit = true, replyOutput = VoiceLanguageOutput.SPOKEN))
        }
    }

    Column(Modifier.fillMaxWidth().testTag("voice_intro_preferences"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        VoiceChoice(stringResource(R.string.voice_intro_spoken_language), preferences.language, recognitionLanguages, { language ->
            stopPreview()
            save(preferences.copy(language = language, recognitionBackend = SpeechLanguages.recognitionBackend(language, preferences.recognitionBackend, preferences.recognitionModel)))
        }, enabled = backend.loaded)
        VoiceChoice(stringResource(R.string.voice_intro_reply_language), profile.tag, languages.map { it.tag to it.label }, { language ->
            stopPreview()
            val target = languages.firstOrNull { it.tag == language } ?: return@VoiceChoice
            if (!backend.backend.usesKokoroVoices && selectedVoice !in target.voices) target.voices.firstOrNull()?.let(selectStreamingVoice)
            save(preferences.copy(synthesis = preferences.synthesis.selectLanguage(language), replyLanguage = language, replyLanguageExplicit = true, replyOutput = VoiceLanguageOutput.SPOKEN))
        }, enabled = backend.loaded)
        VoiceChoice(
            stringResource(R.string.voice_intro_voice),
            candidateVoice,
            profile.voices.map {
                it to if (backend.backend.usesKokoroVoices) it.substringAfter('_').replaceFirstChar(Char::uppercaseChar) else VoiceReplyLanguages.voiceLabel(it)
            },
            {
                stopPreview()
                candidate = it
            },
            enabled = backend.loaded
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    if (previewState.playing || previewState.preparing) {
                        stopPreview()
                    } else {
                        val selected = if (backend.backend.usesKokoroVoices) preferences.copy(synthesis = preferences.synthesis.selectVoice(candidateVoice)) else preferences
                        preview(candidateVoice, selected)
                    }
                },
                enabled = backend.loaded && speechReady && candidateVoice.isNotEmpty(),
                modifier = Modifier.weight(1f).testTag("voice_intro_preview")
            ) {
                Text(stringResource(if (previewState.playing || previewState.preparing) R.string.voice_intro_preview_stop else R.string.voice_intro_preview))
            }
            if (candidateVoice != selectedVoice) {
                TextButton(onClick = ::commitVoice, enabled = backend.loaded, modifier = Modifier.testTag("voice_intro_use_voice")) {
                    Text(stringResource(R.string.voice_intro_use_voice))
                }
            }
        }
        when {
            previewState.error != null -> Text(previewState.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            previewState.preparing -> Text(stringResource(R.string.voice_intro_preview_wait), style = MaterialTheme.typography.bodySmall)
            !speechReady -> Text(stringResource(R.string.voice_intro_preview_needs_pack), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            previewState.completed -> Text(stringResource(R.string.voice_intro_preview_completed), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
        VoiceSpeechRateSetting(preferences.rate) {
            stopPreview()
            save(preferences.copy(rate = it))
        }
        VoiceSettingSwitch(stringResource(R.string.voice_intro_captions), preferences.captions) { save(preferences.copy(captions = it)) }
        Text(stringResource(R.string.voice_intro_caption_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = {
            stopPreview()
            setup()
        }) { Text(stringResource(R.string.voice_intro_more_languages)) }
        Button(onClick = {
            commitVoice()
            stopPreview()
            next()
        }, enabled = backend.loaded, modifier = Modifier.fillMaxWidth().testTag("voice_intro_personalize_continue")) {
            Text(stringResource(R.string.voice_intro_continue))
        }
    }
}
