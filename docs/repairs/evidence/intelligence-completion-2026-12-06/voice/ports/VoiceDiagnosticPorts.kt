package dev.chungjungsoo.gptmobile.data.voice
class VoiceDiagnosticTrace(private val now: () -> Long = { 0 }) {
    val performance = VoicePerformanceHistory()
    fun advance(generation: Long, reset: Boolean = false) = Probe()
    fun beginReply(generation: Long, fromCapture: Boolean = false) = Probe()
    fun incidentFields(): Map<String, Any?> = emptyMap()
    fun retain() = Unit
    fun close() = Unit
    class Probe {
        fun reportFailure(code: String, cause: Throwable? = null, fields: Map<String, Any?> = emptyMap()) = Unit
        fun phase(phase: VoicePhase) = Unit
        fun access(permission: Boolean, foreground: Boolean, muted: Boolean) = Unit
        fun permission(granted: Boolean) = Unit
        fun requestAccepted() = Unit
        fun speechEnded() = Unit
        fun recognized(length: Int) = Unit
        fun finalTranscript() = Unit
        fun openingAudioStarted(lookup: Boolean) = Unit
        fun responseText() = Unit
        fun publishableSpeech() = Unit
        fun queued() = Unit
        fun captionAlignment(alignment: String) = Unit
        fun playbackFailure(failure: VoicePlaybackFailure) = Unit
        fun playbackFallback(failure: VoicePlaybackFailure, outcome: String) = Unit
        fun replyFailure(fields: Map<String, Any?>) = Unit
        fun muted(muted: Boolean) = Unit
    }
}
class VoiceSpeechExecutionEvidence
enum class VoiceWordCueProvenance { NATIVE_DURATION, ESTIMATED, ASR_ALIGNMENT, FORCED_ALIGNMENT, SYNTHESIS_SEGMENT }
internal data class VoiceThinkingCue(val text: String, val lookup: Boolean = false)
internal typealias SpokenRangeObserver = (Int, String, IntRange) -> Unit
internal interface VoicePhraseEngineFactory
internal data class LocalVoiceAsset(val name: String, val bytes: Long, val sha256: String, val urls: List<String>)
internal object KokoroModelPack { const val US_LEXICON = "lexicon-us-en.txt"; const val GB_LEXICON = "lexicon-gb-en.txt" }
internal enum class VoiceInterruptionStatus { OFF, STARTING, READY, DETECTED, UNAVAILABLE }
internal interface VoiceInterruptionInput {
    val interruptionState: kotlinx.coroutines.flow.StateFlow<VoiceInterruptionStatus>
    fun startInterruptionMonitoring(outputLevel: () -> Float?, interrupted: () -> Unit)
    fun stopInterruptionMonitoring()
    fun stopInterruptionMonitoring(waitMillis:Long, released:(Boolean)->Unit) { stopInterruptionMonitoring(); released(true) }
    fun afterInterruptionStopped(released: () -> Unit) { stopInterruptionMonitoring(); released() }
}
internal abstract class MoonshineVoiceRecognizer : VoiceRecognitionInput {
    var listeningStyle = VoiceListeningStyle.NATURAL
    var captureBatchMs = 40
    override fun finishListening() = Unit
}

internal class VoiceLiveCaptionHealthSnapshot
internal interface LocalVoiceAssetSource
internal class LocalVoiceModelStore(root:java.io.File,assets:List<LocalVoiceAsset>,revision:String,sourceFactory:()->LocalVoiceAssetSource)
enum class VoiceRecognitionModel { DEFAULT;
 fun supportsLanguage(tag:String):Boolean = error("Recognition model selection is outside these cases")
 fun supportsAutomaticLanguages(tags:List<String>):Boolean = error("Recognition model selection is outside these cases")
}
