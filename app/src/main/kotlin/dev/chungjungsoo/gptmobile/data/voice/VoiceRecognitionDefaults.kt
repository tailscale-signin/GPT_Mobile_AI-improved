package dev.chungjungsoo.gptmobile.data.voice

import android.content.Context
import android.os.Build
import dev.chungjungsoo.gptmobile.data.localruntime.QnnEnvironment
import dev.chungjungsoo.gptmobile.data.localruntime.QualcommSocSupport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Automatic placement is a preference, not an assertion that a native graph has executed. */
internal object VoiceRecognitionDefaults {
    fun isAutomatic(savedCompute: Any?, savedAutomatic: Any?): Boolean =
        savedAutomatic as? Boolean ?: VoiceRecognitionCompute.entries.none { it.name == savedCompute }

    suspend fun compute(context: Context, model: VoiceRecognitionModel): VoiceRecognitionCompute = withContext(Dispatchers.IO) {
        if (!dev.chungjungsoo.gptmobile.RuntimePlugin.VOICE.bundled) return@withContext VoiceRecognitionCompute.CPU
        compute(
            model,
            Build.SOC_MODEL.orEmpty(),
            runtimeReady = {
                if (VoiceRecognitionRetirement.process.blocked) {
                    false
                } else {
                    val prepared = QnnEnvironment.prepareForExecution(context.applicationContext)
                    prepared.prerequisitesReady && prepared.libraryDigestStatus == "TRUSTED_HASH_PASS"
                }
            }
        )
    }

    internal fun compute(
        model: VoiceRecognitionModel,
        socModel: String,
        runtimeReady: () -> Boolean
    ): VoiceRecognitionCompute {
        val accelerated = VoiceRecognitionModelCatalog.pack(model, VoiceRecognitionCompute.NPU) ?: return VoiceRecognitionCompute.CPU
        val expectedSoc = accelerated.requiredSocModel ?: return VoiceRecognitionCompute.CPU
        if (QualcommSocSupport.canonicalSoc(socModel) != expectedSoc) return VoiceRecognitionCompute.CPU
        return try {
            // Placement is resolved before capture. A missing selected model is an
            // installation prerequisite, never permission to substitute another route.
            if (runtimeReady()) VoiceRecognitionCompute.NPU else VoiceRecognitionCompute.CPU
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            VoiceRecognitionCompute.CPU
        }
    }
}
