package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStatus
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechCatalog
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechEngine
import dev.chungjungsoo.gptmobile.data.voice.PocketPortugal
import dev.chungjungsoo.gptmobile.data.voice.SpeechLanguage
import dev.chungjungsoo.gptmobile.data.voice.SpeechLanguages
import dev.chungjungsoo.gptmobile.data.voice.VoiceAzoresIsland
import dev.chungjungsoo.gptmobile.data.voice.VoiceLanguageOutput
import dev.chungjungsoo.gptmobile.data.voice.VoicePortugueseProfile
import dev.chungjungsoo.gptmobile.data.voice.VoicePortugueseRegion
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionCompute
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionConfiguration
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionModel
import dev.chungjungsoo.gptmobile.data.voice.VoiceReplyLanguages
import dev.chungjungsoo.gptmobile.data.voice.VoiceSynthesisPreferences
import dev.chungjungsoo.gptmobile.data.voice.VoiceTranslationPair
import java.util.Locale

@Composable
internal fun RecognitionLanguageChoice(language: String, backend: VoiceRecognitionBackend, model: VoiceRecognitionModel = VoiceRecognitionModel.DEFAULT, select: (String, VoiceRecognitionBackend) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    val runtime = dev.chungjungsoo.gptmobile.RuntimePlugin.VOICE
    val localSupported = runtime.available && model in VoiceRuntimeChoices.recognition(runtime.bundled)
    OutlinedButton(onClick = { choosing = true }, modifier = Modifier.fillMaxWidth()) {
        Text("Recognition language · ${Locale.forLanguageTag(language).displayName}")
    }
    if (choosing) {
        var search by remember { mutableStateOf("") }
        val options = remember(language) {
            (
                listOf(language, Locale.getDefault().toLanguageTag()) + Locale.getISOCountries().map { "en-$it" } +
                    Locale.getAvailableLocales().filter { it.language.isNotEmpty() && it.country.isNotEmpty() && it.variant.isEmpty() }
                        .map { it.toLanguageTag() }
                ).distinct().map { it to Locale.forLanguageTag(it).displayName }.sortedBy { it.second }
        }
        val matches = remember(options, search) { options.filter { (tag, name) -> name.contains(search, true) || tag.contains(search, true) } }
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text("Recognition language") },
            text = {
                Column {
                    OutlinedTextField(search, { search = it }, label = { Text("Find a language or region") }, singleLine = true)
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(matches, key = { it.first }) { (tag, name) ->
                            TextButton(onClick = {
                                val selectedBackend = when {
                                    !localSupported -> VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE
                                    model.supportsLanguage(language) -> backend
                                    else -> VoiceRecognitionBackend.LOCAL_MOONSHINE
                                }
                                select(tag, SpeechLanguages.recognitionBackend(tag, selectedBackend, model))
                                choosing = false
                            }) { Text("$name · $tag") }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosing = false }) { Text("Close") } }
        )
    }
    if (localSupported && model.supportsLanguage(language)) {
        VoiceChoice(
            "Recognition engine",
            backend.name,
            listOf(
                VoiceRecognitionBackend.LOCAL_MOONSHINE.name to model.title,
                VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE.name to "Android offline recognizer"
            ),
            { select(language, VoiceRecognitionBackend.valueOf(it)) }
        )
    }
    if (backend == VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE) {
        Text("Android offline recognition requires a language pack for the selected language and region on this phone.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun SynthesisLanguageChoices(value: VoiceSynthesisPreferences, kokoroVoices: Boolean, enabled: Boolean = true, change: (VoiceSynthesisPreferences) -> Unit) {
    val profiles = if (dev.chungjungsoo.gptmobile.RuntimePlugin.VOICE.bundled) SpeechLanguages.synthesis else SpeechLanguages.synthesis.filter { it.tag.startsWith("en-") }
    VoiceChoice("Installed voice language", value.profile.tag, profiles.map { it.tag to it.label }, { change(value.selectLanguage(it)) }, enabled)
    if (kokoroVoices) {
        VoiceChoice("Voice for ${value.profile.label}", value.voiceId, value.profile.voices.map { it to it.substringAfter('_').replaceFirstChar(Char::uppercaseChar) }, { change(value.selectVoice(it)) }, enabled)
    }
}

@Composable
internal fun VoiceReplyLanguageDialog(
    selected: String,
    translationMode: Boolean,
    changeTranslationMode: (Boolean) -> Unit,
    select: (String) -> Unit,
    dismiss: () -> Unit,
    profiles: List<SpeechLanguage> = SpeechLanguages.synthesis,
    translationPair: VoiceTranslationPair = VoiceTranslationPair(),
    changeTranslationPair: (VoiceTranslationPair) -> Unit = {},
    translationModel: LocalVoiceModelState? = null,
    pocketPortugalModel: LocalVoiceModelState? = null,
    installTranslationModel: () -> Unit = {},
    cancelTranslationModel: () -> Unit = {},
    installPocketPortugal: () -> Unit = {},
    cancelPocketPortugal: () -> Unit = {},
    translationSetupNotice: String? = null,
    translationRecognitionModel: LocalVoiceModelState? = null,
    translationRecognitionConfiguration: VoiceRecognitionConfiguration? = VoiceRecognitionConfiguration(VoiceRecognitionModel.NEMOTRON_3_5, VoiceRecognitionCompute.CPU),
    recognitionBackend: VoiceRecognitionBackend = VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE,
    recognitionConfiguration: VoiceRecognitionConfiguration = VoiceRecognitionConfiguration(),
    useLocalTranslationRecognition: () -> Unit = {},
    cancelTranslationRecognition: () -> Unit = {},
    forcedAlignmentModel: LocalVoiceModelState? = null,
    forcedAlignmentEnabled: Boolean = true,
    installForcedAlignment: () -> Unit = {},
    cancelForcedAlignment: () -> Unit = {},
    removeForcedAlignment: () -> Unit = {},
    portugueseProfile: VoicePortugueseProfile = VoicePortugueseProfile(),
    changePortugueseProfile: (VoicePortugueseProfile) -> Unit = {},
    portugueseModel: LocalVoiceModelState? = null,
    portugueseModelEnabled: Boolean = true,
    installPortugueseModel: () -> Unit = {},
    cancelPortugueseModel: () -> Unit = {},
    removePortugueseModel: () -> Unit = {}
) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (translationMode) "Translation languages" else "Reply language", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                Row(
                    Modifier.toggleable(translationMode, role = Role.Checkbox, onValueChange = changeTranslationMode)
                        .testTag("voice_translation_mode").padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Translate only", style = MaterialTheme.typography.labelMedium)
                    Checkbox(translationMode, onCheckedChange = null)
                }
            }
        },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp).testTag("voice_reply_language_list")) {
                item {
                    translationSetupNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 8.dp)) }
                    Text(
                        if (translationMode) {
                            "Speak either language to translate into the other. Speech is available when a matching voice is installed. Questions stay questions and commands stay commands; the app translates them without answering or carrying them out."
                        } else {
                            "Answer in the selected language. Languages without a compatible installed voice produce text-only replies."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                }
                if (translationMode) {
                    val pair = translationPair.normalized()
                    val choices = VoiceReplyLanguages.translationProfiles
                    val base = choices.first { it.tag == pair.baseLanguage }
                    val target = choices.first { it.tag == pair.translationLanguage }
                    item {
                        Column(Modifier.testTag("voice_translation_base_language")) {
                            VoiceChoice("Base language", base.tag, choices.filter { it.tag != target.tag }.map { it.tag to it.label }, { tag ->
                                changeTranslationPair(pair.copy(baseLanguage = tag, baseRate = null, baseOutput = VoiceLanguageOutput.defaultForLanguage(tag), sourceLanguage = if (pair.sourceLanguage == base.tag) tag else pair.sourceLanguage).normalized())
                            })
                        }
                    }
                    item {
                        Column(Modifier.testTag("voice_translation_base_voice").padding(bottom = 12.dp)) {
                            if (base.tag == "pt-PT") {
                                VoiceChoice("Portuguese output", pair.baseOutput.name, VoiceLanguageOutput.entries.map { it.name to if (it == VoiceLanguageOutput.SPOKEN) "Spoken" else "Text only" }, {
                                    changeTranslationPair(pair.copy(baseOutput = VoiceLanguageOutput.valueOf(it)).normalized())
                                })
                            }
                            if (base.voices.isEmpty()) {
                                Text("${base.label} · Text only; no compatible voice is installed.", style = MaterialTheme.typography.bodySmall)
                            } else {
                                VoiceChoice("Voice for ${base.label}", pair.baseVoiceId, base.voices.map { it to VoiceReplyLanguages.voiceLabel(it) }, {
                                    changeTranslationPair(pair.copy(baseVoiceId = it, baseOutput = VoiceLanguageOutput.SPOKEN).normalized())
                                })
                            }
                        }
                    }
                    item {
                        Column(Modifier.testTag("voice_translation_target_language")) {
                            VoiceChoice("Translation language", target.tag, choices.filter { it.tag != base.tag }.map { it.tag to it.label }, { tag ->
                                changeTranslationPair(pair.copy(translationLanguage = tag, translationRate = null, translationOutput = VoiceLanguageOutput.defaultForLanguage(tag), sourceLanguage = if (pair.sourceLanguage == target.tag) tag else pair.sourceLanguage).normalized())
                            })
                        }
                    }
                    item {
                        Column(Modifier.testTag("voice_translation_target_voice").padding(bottom = 12.dp)) {
                            if (target.tag == "pt-PT") {
                                VoiceChoice("Portuguese output", pair.translationOutput.name, VoiceLanguageOutput.entries.map { it.name to if (it == VoiceLanguageOutput.SPOKEN) "Spoken" else "Text only" }, {
                                    changeTranslationPair(pair.copy(translationOutput = VoiceLanguageOutput.valueOf(it)).normalized())
                                })
                            }
                            if (target.voices.isEmpty()) {
                                Text("${target.label} · Text only; no compatible voice is installed.", style = MaterialTheme.typography.bodySmall)
                            } else {
                                VoiceChoice("Voice for ${target.label}", pair.translationVoiceId, target.voices.map { it to VoiceReplyLanguages.voiceLabel(it) }, {
                                    changeTranslationPair(pair.copy(translationVoiceId = it, translationOutput = VoiceLanguageOutput.SPOKEN).normalized())
                                })
                            }
                        }
                    }
                    item {
                        Column(Modifier.testTag("voice_translation_source_language").padding(bottom = 12.dp)) {
                            val sourceChoices = if (pair.requiresExplicitSource) {
                                listOf("" to "Choose the spoken variety", base.tag to base.label, target.tag to target.label)
                            } else {
                                listOf("" to "Auto · either language", base.tag to base.label, target.tag to target.label)
                            }
                            VoiceChoice("Spoken language", pair.sourceLanguage.orEmpty(), sourceChoices, {
                                changeTranslationPair(pair.copy(sourceLanguage = it.takeIf(String::isNotEmpty)).normalized())
                            })
                            if (!pair.requiresExplicitSource) Text("Auto can use local Nemotron recognition for both languages. Android offline recognition is also available when this phone supports both languages. Choosing a source language lets you use another local model that supports it.", style = MaterialTheme.typography.bodySmall)
                            Text("If detection is unavailable or the words could belong to either language, choose the language you are speaking, then retry the saved text.", style = MaterialTheme.typography.bodySmall)
                            if (pair.requiresExplicitSource) Text("These are varieties of the same language. Choose the spoken variety explicitly; automatic detection cannot choose the direction.", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    item {
                        VoiceTranslationRecognitionSetup(
                            translationRecognitionModel,
                            recognitionBackend,
                            recognitionConfiguration,
                            useLocalTranslationRecognition,
                            cancelTranslationRecognition,
                            Modifier.padding(bottom = 12.dp),
                            targetConfiguration = translationRecognitionConfiguration
                        )
                    }
                    item {
                        TranslationVoicePack(translationModel, installTranslationModel, cancelTranslationModel)
                    }
                    item {
                        PocketForcedAlignmentModelCard(forcedAlignmentModel, forcedAlignmentEnabled, installForcedAlignment, cancelForcedAlignment, removeForcedAlignment)
                    }
                } else {
                    items(profiles, key = { it.tag }) { language ->
                        val checked = VoiceReplyLanguages.canonicalLanguage(language.tag) == VoiceReplyLanguages.canonicalLanguage(selected) &&
                            (language.tag != "pt-PT" || portugueseProfile.region == VoicePortugueseRegion.STANDARD)
                        Row(
                            Modifier.fillMaxWidth().selectable(checked, role = Role.RadioButton, onClick = {
                                if (language.tag == "pt-PT") changePortugueseProfile(VoicePortugueseProfile())
                                select(language.tag)
                            })
                                .testTag("voice_reply_language_${language.tag}").padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            RadioButton(selected = checked, onClick = null)
                            Column {
                                Text(language.label)
                                if (language.voices.isEmpty()) Text("Text only · voice unavailable", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    if (profiles.any { it.tag == "pt-PT" }) {
                        item(key = "azores") {
                            val checked = selected == "pt-PT" && portugueseProfile.region == VoicePortugueseRegion.AZORES
                            Row(
                                Modifier.fillMaxWidth().selectable(checked, role = Role.RadioButton, onClick = {
                                    changePortugueseProfile(
                                        portugueseProfile.takeIf { it.region == VoicePortugueseRegion.AZORES }
                                            ?: VoicePortugueseProfile(VoicePortugueseRegion.AZORES, VoiceAzoresIsland.SAO_MIGUEL)
                                    )
                                    select("pt-PT")
                                }).testTag("voice_reply_language_azores").padding(vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                RadioButton(checked, onClick = null)
                                Column {
                                    Text("Portuguese · Azores")
                                    Text("Portugal voices with experimental São Miguel pronunciation", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
                if (!translationMode && selected == "pt-PT" || translationMode && "pt-PT" in listOf(translationPair.baseLanguage, translationPair.translationLanguage)) {
                    item(key = "portuguese_profile") {
                        VoicePortugueseProfileChoices(portugueseProfile, changePortugueseProfile)
                        val pocketVoice = if (translationMode) {
                            translationPair.baseVoiceId == PocketPortugal.VOICE || translationPair.translationVoiceId == PocketPortugal.VOICE
                        } else {
                            profiles.any { PocketPortugal.VOICE in it.voices && it.voices.size == 1 }
                        }
                        if (pocketVoice) {
                            TranslationVoicePack(pocketPortugalModel, installPocketPortugal, cancelPocketPortugal, portugal = true)
                        } else {
                            PortugueseSpeechModelCard(portugueseModel, portugueseModelEnabled, installPortugueseModel, cancelPortugueseModel, removePortugueseModel)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("Done") } }
    )
}

@Composable
internal fun TranslationVoicePack(state: LocalVoiceModelState?, install: () -> Unit, cancel: () -> Unit, portugal: Boolean = false) {
    val model = MediaPipeSpeechCatalog.model(MediaPipeSpeechEngine.POCKET_MULTILINGUAL)
    val totalBytes = if (portugal) PocketPortugal.downloadBytes else model.downloadBytes
    val current = state ?: LocalVoiceModelState(totalBytes = totalBytes)
    Column(Modifier.testTag(if (portugal) "voice_pocket_portugal_pack" else "voice_translation_pack"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(if (portugal) "Pocket Multilingual · Tugão (Portugal)" else "Pocket Multilingual · Offline voices", style = MaterialTheme.typography.titleSmall)
        when (current.status) {
            LocalVoiceModelStatus.READY -> Text("Installed and verified", color = MaterialTheme.colorScheme.primary)
            LocalVoiceModelStatus.CHECKING -> Text("Checking the multilingual voice pack…")
            LocalVoiceModelStatus.DOWNLOADING -> {
                VoiceTransferProgress(current.transferStage, current.downloadedBytes, current.totalBytes)
                TextButton(onClick = cancel, modifier = Modifier.testTag("voice_translation_pack_cancel")) { Text("Cancel download") }
            }
            else -> {
                Text(if (portugal) "Tugão speaks European Portuguese. The Azores profile supports regional terms and your personal pronunciations." else "Includes seven languages. Tugão is the Portuguese (Portugal) voice.", style = MaterialTheme.typography.bodySmall)
                Button(onClick = install, modifier = Modifier.testTag("voice_translation_pack_install")) {
                    Text("Download ${if (portugal) "Tugão" else "multilingual voices"} · ${(totalBytes + 524_288) / 1_048_576} MiB")
                }
            }
        }
        current.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}
