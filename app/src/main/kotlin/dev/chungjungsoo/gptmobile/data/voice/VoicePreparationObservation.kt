package dev.chungjungsoo.gptmobile.data.voice

import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicReference

internal enum class VoicePreparationCancellationOrigin { PREWARM_CANCELLED, MODEL_RELEASE_REQUESTED, PLAYBACK_ENDED, STOP_REQUESTED, OUTPUT_CLOSED, FACTORY_CANCELLATION }
internal enum class VoicePreparationOutcome { READY, CANCELLED, FAILED }

/** One preparation is one outcome. Factory selection/initialization is not inference or acoustic proof. */
internal class VoicePreparationObservation(val factory: VoicePhraseEngineFactory, private val operationId: String) {
    private val cancellation = AtomicReference<VoicePreparationCancellationOrigin?>()

    fun cancel(origin: VoicePreparationCancellationOrigin) {
        cancellation.compareAndSet(null, origin)
    }

    fun terminal(failure: Throwable?, prepared: Boolean, cleanupPending: Boolean, elapsedMillis: Long): Pair<String, String> {
        val outcome = when {
            prepared -> VoicePreparationOutcome.READY
            failure is CancellationException -> VoicePreparationOutcome.CANCELLED
            else -> VoicePreparationOutcome.FAILED
        }
        val origin = if (outcome == VoicePreparationOutcome.CANCELLED) (cancellation.get() ?: VoicePreparationCancellationOrigin.FACTORY_CANCELLATION).name else "NONE"
        val type = failure?.javaClass?.simpleName?.take(80)?.filter { it.isLetterOrDigit() || it == '_' } ?: "none"
        val identity = MessageDigest.getInstance("SHA-256").digest(factory.identity.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        val message = "speech_preparation_outcome · operationId=$operationId · engineId=$operationId · stage=MODEL_PREPARATION · outcome=$outcome · selectedBackend=${factory.selectedBackend.name} · factoryIdentityHash=$identity · cancellationOrigin=$origin · cleanupPending=$cleanupPending · exceptionType=$type · durationMs=${elapsedMillis.coerceAtLeast(0)} · executionQualification=NOT_OBSERVED · captionQualification=NOT_MEASURED"
        return message to if (outcome == VoicePreparationOutcome.FAILED || cleanupPending) "W" else "I"
    }
}
