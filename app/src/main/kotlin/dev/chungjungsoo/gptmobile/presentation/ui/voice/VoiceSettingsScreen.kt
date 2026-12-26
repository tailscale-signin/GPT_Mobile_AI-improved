package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.R
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.voice.KokoroModelVariant
import dev.chungjungsoo.gptmobile.data.voice.KokoroVoice
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState
import dev.chungjungsoo.gptmobile.data.voice.MediaPipeKokoroBucket
import dev.chungjungsoo.gptmobile.data.voice.VoiceCpuSchedulingPolicy
import dev.chungjungsoo.gptmobile.data.voice.VoicePauseDuration
import dev.chungjungsoo.gptmobile.data.voice.VoicePerformanceMode
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionCompute
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionConfiguration
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionEngine
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionModel
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechBackend
import dev.chungjungsoo.gptmobile.data.voice.VoiceState
import dev.chungjungsoo.gptmobile.data.voice.VoiceSynthesisPreferences

internal data class VoiceSettingsUiState(
    val profiles: List<PlatformV2>,
    val activeProfiles: List<String>,
    val session: VoiceState,
    val saveError: String?,
    val localModel: LocalVoiceModelState,
    val language: String,
    val recognitionBackend: VoiceRecognitionBackend,
    val recognitionConfiguration: VoiceRecognitionConfiguration,
    val recognitionComputeAutomatic: Boolean,
    val recognitionAutomaticReady: Boolean,
    val recognitionEvidence: Map<String, String>,
    val synthesis: VoiceSynthesisPreferences,
    val kokoroVoice: KokoroVoice?,
    val editBeforeSend: Boolean,
    val captions: Boolean,
    val spokenReplies: Boolean,
    val buttonSounds: Boolean,
    val kokoroModel: LocalVoiceModelState,
    val kokoroThreads: Int,
    val rate: Float,
    val pause: VoicePauseDuration,
    val performance: VoicePerformanceMode,
    val speakWhileGenerating: Boolean,
    val kokoroBucket: MediaPipeKokoroBucket,
    val incrementalSpeech: Boolean,
    val nativeModelVariant: KokoroModelVariant,
    val modelChangeRunning: Boolean,
    val modelChangeError: String?,
    val benchmarkRunning: Boolean = false,
    val speechBackend: VoiceSpeechBackend = VoiceSpeechBackend.DEFAULT,
    val quickReplies: Boolean = true,
    val translationTextSize: Int = 36,
    val bilingualTranslation: Boolean = true
)

internal class VoiceSettingsActions(
    val done: () -> Unit,
    val selectProfile: (String) -> Unit,
    val installLocalModel: () -> Unit,
    val cancelLocalModelInstall: () -> Unit,
    val removeLocalModel: () -> Unit,
    val changeLanguage: (String, VoiceRecognitionBackend) -> Unit,
    val selectRecognitionModel: (VoiceRecognitionModel) -> Unit,
    val selectRecognitionCompute: (VoiceRecognitionCompute) -> Unit,
    val selectAutomaticRecognitionCompute: () -> Unit,
    val selectRecognitionThreads: (Int) -> Unit,
    val changeReview: (Boolean) -> Unit,
    val changeCaptions: (Boolean) -> Unit,
    val changeQuickReplies: (Boolean) -> Unit = {},
    val changeTranslationTextSize: (Int) -> Unit = {},
    val changeBilingualTranslation: (Boolean) -> Unit = {},
    val changeSpokenReplies: (Boolean) -> Unit,
    val changeButtonSounds: (Boolean) -> Unit,
    val selectKokoroThreads: (Int) -> Unit,
    val installKokoroModel: () -> Unit,
    val cancelKokoroInstall: () -> Unit,
    val removeKokoroModel: () -> Unit,
    val selectNativeModelVariant: (KokoroModelVariant) -> Unit,
    val previewKokoro: (KokoroVoice, (String?) -> Unit) -> Unit,
    val changeRate: (Float) -> Unit,
    val changePause: (VoicePauseDuration) -> Unit,
    val changePerformance: (VoicePerformanceMode) -> Unit,
    val useConversationalFast: () -> Unit,
    val useNaturalSpeech: () -> Unit,
    val changeSpeakWhileGenerating: (Boolean) -> Unit,
    val changeKokoroBucket: (MediaPipeKokoroBucket) -> Unit,
    val changeIncrementalSpeech: (Boolean) -> Unit
)

internal enum class VoiceSettingsTab(val label: String, val icon: ImageVector) {
    VOICE("Voice", Icons.Rounded.GraphicEq),
    LANGUAGES("Languages", Icons.Rounded.Language),
    SETUP("Setup", Icons.Rounded.Tune)
}

@Composable
internal fun VoiceSettingsScreen(
    state: VoiceSettingsUiState,
    actions: VoiceSettingsActions,
    voiceContent: @Composable () -> Unit,
    languageContent: @Composable () -> Unit,
    engineContent: @Composable () -> Unit,
    tuningContent: @Composable (VoiceSettingsTab) -> Unit,
    benchmarkContent: @Composable () -> Unit
) {
    var selectedTab by rememberSaveable { mutableStateOf(VoiceSettingsTab.VOICE) }
    var replayIntroduction by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.benchmarkRunning) {
        if (state.benchmarkRunning) {
            replayIntroduction = false
            selectedTab = VoiceSettingsTab.SETUP
        }
    }
    if (replayIntroduction) {
        VoiceIntroductionReplay { replayIntroduction = false }
        return
    }
    VoiceSettingsPage(actions.done, selectedTab, { selectedTab = it }) {
        state.saveError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        state.modelChangeError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (state.benchmarkRunning) {
            Text("A voice benchmark is running. Settings resume when it finishes or you stop it.")
            benchmarkContent()
        } else if (state.modelChangeRunning) {
            Text("Finishing the previous speech engine before changing models…")
            CircularProgressIndicator()
        } else {
            when (selectedTab) {
                VoiceSettingsTab.VOICE -> {
                    VoiceSettingsCard("Your voice", "Choose how replies sound.") {
                        voiceContent()
                        VoiceSpeechRateSetting(state.rate, actions.changeRate)
                    }
                    tuningContent(selectedTab)
                    VoiceSettingsCard("Conversation") {
                        VoiceChoice(
                            "AI profile",
                            state.activeProfiles.singleOrNull().orEmpty(),
                            state.profiles.filter { it.enabled }.map { it.uid to it.name.ifBlank { it.model } },
                            actions.selectProfile,
                            enabled = !state.session.awaitingReply
                        )
                        VoiceSettingSwitch("AI reply captions", state.captions, actions.changeCaptions)
                        VoiceSettingSwitch("Intelligent quick replies", state.quickReplies, actions.changeQuickReplies)
                        VoiceSettingSwitch("Spoken replies", state.spokenReplies, actions.changeSpokenReplies)
                        VoiceSettingSwitch("Review before sending", state.editBeforeSend, actions.changeReview)
                        VoiceSettingSwitch("Button sounds", state.buttonSounds, actions.changeButtonSounds)
                    }
                }
                VoiceSettingsTab.LANGUAGES -> {
                    VoiceSettingsCard("Reply & translation") { languageContent() }
                    VoiceSettingsCard("Translation display") {
                        VoiceSettingSwitch("Show original speech", state.bilingualTranslation, actions.changeBilingualTranslation)
                        listOf(22, 28, 36, 48).forEach { size ->
                            TextButton(onClick = { actions.changeTranslationTextSize(size) }) { Text("$size sp" + if (state.translationTextSize == size) " ✓" else "") }
                        }
                    }
                    VoiceSettingsCard("What you speak") {
                        RecognitionLanguageChoice(state.language, state.recognitionBackend, state.recognitionConfiguration.model, actions.changeLanguage)
                    }
                    tuningContent(selectedTab)
                }
                VoiceSettingsTab.SETUP -> {
                    TextButton(onClick = { replayIntroduction = true }, modifier = Modifier.testTag("voice_intro_replay")) {
                        Text(stringResource(R.string.voice_intro_replay))
                    }
                    val voice = dev.chungjungsoo.gptmobile.RuntimePlugin.VOICE
                    val installed = voice.available
                    VoiceSettingsCard("Speech & downloaded voices") {
                        if (installed) engineContent() else Text(voice.guidance)
                    }
                    if (installed) {
                        VoiceSettingsCard("Speech recognition") {
                            VoiceRecognitionModelChoices(
                                state.recognitionConfiguration.model,
                                state.recognitionConfiguration.compute,
                                state.recognitionConfiguration.threads,
                                state.language,
                                actions.selectRecognitionModel,
                                actions.selectRecognitionCompute,
                                actions.selectRecognitionThreads,
                                automaticCompute = state.recognitionComputeAutomatic,
                                selectAutomaticCompute = actions.selectAutomaticRecognitionCompute,
                                automaticComputeReady = state.recognitionAutomaticReady,
                                showAdvanced = false
                            )
                            if (state.recognitionBackend == VoiceRecognitionBackend.LOCAL_MOONSHINE) {
                                LocalVoiceSetupCard(state.localModel, actions.installLocalModel, actions.cancelLocalModelInstall, actions.removeLocalModel, showRemove = true, model = state.recognitionConfiguration.model, compute = state.recognitionConfiguration.compute)
                            }
                            VoiceRecognitionStatus(state.recognitionEvidence)
                        }
                    }
                    VoiceSettingsDisclosure("Advanced", "Timing, processing and diagnostics", "voice_settings_advanced") {
                        VoiceAdvancedPlaybackSettings(state, actions)
                        tuningContent(selectedTab)
                        if (voice.bundled) benchmarkContent()
                    }
                }
            }
        }
    }
}

@Composable
private fun VoiceRecognitionStatus(evidence: Map<String, String>) {
    when (evidence["recognitionFailure"]) {
        "ASR_RETIREMENT_UNCONFIRMED", "ASR_RETIREMENT_TIMEOUT" -> Text("The previous recognizer is still releasing its model. Restart the app if it cannot finish.", color = MaterialTheme.colorScheme.error)
        "ASR_RETIREMENT_SUPERSEDED" -> Text("The recognition selection changed during cleanup. Select the model again to retry removal.", color = MaterialTheme.colorScheme.error)
    }
    if (evidence["recognitionExecutionVerified"] == "true") {
        evidence["recognitionActualProvider"]?.let { Text("Last recognition processor: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
private fun VoiceAdvancedPlaybackSettings(state: VoiceSettingsUiState, actions: VoiceSettingsActions) {
    var previewError by remember(state.kokoroVoice) { mutableStateOf<String?>(null) }
    if (!state.speechBackend.isStreamingLocal) {
        if (state.speechBackend != VoiceSpeechBackend.GATEWAY_CUDA) {
            VoiceChoice("Native Kokoro model", state.nativeModelVariant.name, KokoroModelVariant.entries.map { it.name to it.displayName }, { actions.selectNativeModelVariant(KokoroModelVariant.valueOf(it)) })
        }
        KokoroPlaybackCard(
            state = state.kokoroModel,
            voice = state.kokoroVoice,
            threads = state.kokoroThreads,
            english = state.synthesis.language.startsWith("en-"),
            previewError = previewError,
            selectThreads = actions.selectKokoroThreads,
            install = actions.installKokoroModel,
            cancel = actions.cancelKokoroInstall,
            remove = {
                previewError = null
                actions.removeKokoroModel()
            },
            preview = { selected -> actions.previewKokoro(selected) { previewError = it } },
            showThreads = state.speechBackend.supportsCpuThreadCalibration
        )
    }
    if (state.speechBackend.isCompiledPocket) {
        VoiceChoice("Pocket decoder CPU threads", state.kokoroThreads.toString(), listOf("0" to "Automatic") + (1..VoiceCpuSchedulingPolicy.deviceLimit()).map { it.toString() to it.toString() }, { actions.selectKokoroThreads(it.toInt()) })
    } else if (state.speechBackend.isStreamingLocal && state.speechBackend != VoiceSpeechBackend.PORTUGUESE_CPU) {
        VoiceSettingSwitch("Keep one speech stream for each reply", state.incrementalSpeech, actions.changeIncrementalSpeech)
        if (state.speechBackend.streamingEngine()?.isKokoro == true) {
            VoiceChoice("Kokoro phrase capacity", state.kokoroBucket.name, MediaPipeKokoroBucket.entries.map { it.name to it.label }, { actions.changeKokoroBucket(MediaPipeKokoroBucket.valueOf(it)) })
        }
    }
    if (state.recognitionBackend == VoiceRecognitionBackend.LOCAL_MOONSHINE && state.recognitionConfiguration.model.engine == VoiceRecognitionEngine.SHERPA && state.recognitionConfiguration.compute != VoiceRecognitionCompute.NPU) {
        VoiceChoice("Recognition CPU threads", state.recognitionConfiguration.threads.toString(), listOf("0" to "Automatic") + listOf(1, 2, 3, 4, 6, 8).map { it.toString() to it.toString() }, { actions.selectRecognitionThreads(it.toInt()) })
    }
    VoiceChoice("Pause duration", state.pause.name, VoicePauseDuration.entries.map { it.name to it.label }, { actions.changePause(VoicePauseDuration.valueOf(it)) })
    VoiceChoice("Performance mode", state.performance.name, VoicePerformanceMode.entries.map { it.name to it.label }, { actions.changePerformance(VoicePerformanceMode.valueOf(it)) })
    VoiceSettingSwitch("Speak while the reply is generating", state.speakWhileGenerating, actions.changeSpeakWhileGenerating)
}

@Composable
internal fun VoiceSpeechRateSetting(value: Float, change: (Float) -> Unit) {
    var rate by remember(value) { mutableFloatStateOf(value) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Speech rate · ${String.format(LocalLocale.current.platformLocale, if (rate == STANDARD_SPEECH_RATE) "%.1f" else "%.2f", rate)}×", Modifier.weight(1f))
        if (value != STANDARD_SPEECH_RATE) TextButton(onClick = { change(STANDARD_SPEECH_RATE) }) { Text("Reset") }
    }
    Slider(
        value = rate,
        onValueChange = { rate = it },
        modifier = Modifier.semantics { contentDescription = "Speech rate" },
        valueRange = .5f..2f,
        steps = 29,
        onValueChangeFinished = {
            rate = Math.round(rate * 20) / 20f
            if (rate != value) change(rate)
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VoiceSettingsPage(
    onDone: () -> Unit,
    selectedTab: VoiceSettingsTab = VoiceSettingsTab.VOICE,
    selectTab: (VoiceSettingsTab) -> Unit = {},
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(Modifier.fillMaxSize().testTag("voice_settings_page"), color = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to voice chat") }
                Column(Modifier.weight(1f)) {
                    Text("Voice settings", style = MaterialTheme.typography.titleLarge)
                    Text("Make it sound like you", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                PrimaryScrollableTabRow(selectedTabIndex = selectedTab.ordinal, containerColor = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.primary, edgePadding = 0.dp, minTabWidth = maxWidth / 3) {
                    VoiceSettingsTab.entries.forEach { tab ->
                        Tab(
                            selected = selectedTab == tab,
                            onClick = { selectTab(tab) },
                            modifier = Modifier.testTag("voice_settings_tab_${tab.name.lowercase()}"),
                            text = { Text(tab.label, maxLines = 1, softWrap = false) },
                            icon = { Icon(tab.icon, null) },
                            selectedContentColor = MaterialTheme.colorScheme.primary,
                            unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            val pages = rememberSaveableStateHolder()
            pages.SaveableStateProvider(selectedTab.name) {
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp).testTag("voice_settings_content_${selectedTab.name.lowercase()}"),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    content = content
                )
            }
        }
    }
}

@Composable
internal fun VoiceSettingsCard(title: String, subtitle: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, contentColor = MaterialTheme.colorScheme.onSurface) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            content()
        }
    }
}

@Composable
internal fun VoiceSettingsDisclosure(title: String, subtitle: String, tag: String, content: @Composable ColumnScope.() -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Surface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, contentColor = MaterialTheme.colorScheme.onSurface) {
        Column(Modifier.padding(12.dp)) {
            TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth().testTag(tag)) {
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.Start) {
                    Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (expanded) "Collapse $title" else "Expand $title")
            }
            if (expanded) Column(Modifier.padding(6.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
        }
    }
}

@Composable
internal fun VoiceSettingsSection(title: String) {
    Text(title, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
}
