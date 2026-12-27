package dev.chungjungsoo.gptmobile.presentation.ui.voice

import android.content.Context
import androidx.lifecycle.ViewModel
import dagger.Lazy
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.voice.AndroidVoiceAudio
import dev.chungjungsoo.gptmobile.data.voice.KokoroModelPack
import dev.chungjungsoo.gptmobile.data.voice.KokoroOutput
import dev.chungjungsoo.gptmobile.data.voice.KokoroVoice
import dev.chungjungsoo.gptmobile.data.voice.VoiceAudio
import dev.chungjungsoo.gptmobile.data.voice.VoiceLanguageOutput
import dev.chungjungsoo.gptmobile.data.voice.VoiceMicrophoneLease
import dev.chungjungsoo.gptmobile.data.voice.VoicePluginAudio
import dev.chungjungsoo.gptmobile.data.voice.VoiceRecognitionInput
import dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechBackend
import dev.chungjungsoo.gptmobile.data.voice.createKokoroVoiceOutput
import dev.chungjungsoo.gptmobile.data.workspace.AssistFeedStore
import dev.chungjungsoo.gptmobile.data.workspace.AssistStore
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

internal fun voiceHighlightBusy(background: VoiceBackgroundPlayback): Boolean =
    background.notification.value != null || VoiceSpeechBenchmarkViewModel.audioOwnership.value != null || VoiceMicrophoneLease.isHeld()

/** Output only. No recognition model, microphone request or hands-free session is created. */
private class NoHighlightCapture : VoiceRecognitionInput {
    override var languageTag = ""
    override fun listen(listener: VoiceAudio.Listener) = error("Voice highlights only play audio")
    override fun stop() = Unit
    override fun close() = Unit
}

@HiltViewModel
internal class VoiceHighlightEnvironment @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferences: Lazy<VoicePreferenceStore>,
    private val privacy: PrivacyModeStore,
    private val assistant: AssistStore,
    private val feed: AssistFeedStore,
    private val background: VoiceBackgroundPlayback
) : ViewModel() {
    fun busy() = voiceHighlightBusy(background)
    val captions: Boolean get() = feed.state.value.preferences.voiceCaptions

    fun permitted(remote: Boolean): Boolean {
        val p = feed.state.value.preferences
        return assistant.options.value.enabled &&
            !privacy.state.value.enabled &&
            p.voiceHighlights &&
            p.showHighlights &&
            (!remote || p.voiceRemoteSpeech)
    }

    fun current(output: VoiceHighlightOutput, owner: VoiceBackendViewModel): Boolean =
        preferences.get().preferences.value == output.preferences &&
            owner.state.value.loaded &&
            owner.state.value.factory === output.backend.factory &&
            permitted(output.remote)

    suspend fun prepare(owner: VoiceBackendViewModel, allowRemoteSpeech: Boolean, warming: Boolean): VoiceHighlightOutput? {
        val prefs = preferences.get().preferences.filterNotNull().first()
        val voice = prefs.synthesis.nativeVoice(prefs.kokoroVoice)
        owner.configurePortuguese(prefs.portugueseProfile)
        owner.configureSpeech(voice, prefs.rate, prefs.kokoroBucket, prefs.incrementalSpeech, prefs.nativeModelVariant, prefs.synthesis)
        val backend = owner.state.first { it.loaded }
        val profile = backend.synthesisProfile(prefs.synthesis)
        val language = if (prefs.replyLanguageExplicit) prefs.replyLanguage else profile.tag
        val mode = if (prefs.replyLanguageExplicit) prefs.replyOutput else VoiceLanguageOutput.defaultForLanguage(language)
        val selection = selectVoicePlayback(backend.factory, profile, null, language, mode)
        if (!selection.canSpeak) return null
        val gateway = backend.backend == VoiceSpeechBackend.GATEWAY_CUDA || selection.factory.selectedBackend == VoiceSpeechBackend.GATEWAY_CUDA
        // Never open a Gateway session for an alert or send tokens without both live and caller consent.
        val route = VoiceHighlightRoute.choose(gateway, warming, allowRemoteSpeech, permitted(true), selection.requireLocalOutput)
        if (route == VoiceHighlightRoute.NONE) return null
        val remote = route == VoiceHighlightRoute.GATEWAY
        val models = if (route != VoiceHighlightRoute.OFFLINE_ANDROID) {
            withContext(Dispatchers.IO) {
                KokoroModelPack.store(File(context.noBackupFilesDir, "voice-models"), variant = prefs.nativeModelVariant).also {
                    if (selection.factory.requiresKokoroAssets) it.refreshIfIdle(forceVerification = false)
                }
            }
        } else {
            null
        }
        if (busy() || !permitted(remote) || preferences.get().preferences.value != prefs || owner.state.value.factory !== backend.factory || !owner.state.value.loaded) return null
        val privacyContext = { ConversationPrivacyContext(null, privacy.snapshot().enabled) }
        val system = AndroidVoiceAudio(context)
        var native: KokoroOutput? = null
        var ready = false
        try {
            system.bindConversationPrivacy(privacyContext)
            system.synthesisLanguageTag = selection.profile.tag
            system.speechRate = prefs.rate
            system.selectedVoice = prefs.voice.takeIf { it.isNotBlank() }
            system.allowOnlineSpeech = false
            native = models?.let { createKokoroVoiceOutput(context, it, system::playbackAttributes, { system.speechRate }, privacyContext) }
            val audio = VoicePluginAudio(system, NoHighlightCapture(), native, system::captureOfflineSpeech, {})
            val dictionaryLanguage = selection.profile.dictionaryLanguage
            audio.requireLocalOutput = selection.requireLocalOutput
            audio.kokoroVoice = voice
            audio.configurePronunciation(prefs.tuning.dictionary(dictionaryLanguage), prefs.tuning.pronunciationLanguage(dictionaryLanguage))
            audio.configureSpeechVolume(prefs.tuning.speechVolume)
            native?.configureEngine(selection.factory)
            native?.configureThreads(prefs.kokoroThreads)
            native?.configurePacing(prefs.pause, prefs.performance)
            native?.configureCaptionAlignment(captions)
            native?.configureCaptionOffset(prefs.tuning.captionOffsetMs)
            return VoiceHighlightOutput(prefs, backend, audio, native, voice, remote, captions).also { ready = true }
        } finally {
            if (!ready) {
                native?.close()
                system.close()
            }
        }
    }
}

internal class VoiceHighlightOutput(
    val preferences: VoicePreferences,
    val backend: VoiceBackendSettings,
    val audio: VoicePluginAudio,
    val native: KokoroOutput?,
    val voice: KokoroVoice,
    val remote: Boolean,
    var captions: Boolean
)
