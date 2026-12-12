package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkRun
import dev.chungjungsoo.gptmobile.data.localruntime.EngineLoadReceipt
import dev.chungjungsoo.gptmobile.data.localruntime.LocalEngineSpec
import dev.chungjungsoo.gptmobile.data.localruntime.LocalSamplerConfig
import dev.chungjungsoo.gptmobile.data.model.LocalRuntimeBackend

internal data class BenchmarkRepeatLocalEvidence(
    val backend: LocalRuntimeBackend,
    val engine: LocalEngineSpec,
    val load: BenchmarkRepeatLoadSettings,
    val cases: Map<String, Set<BenchmarkRepeatGenerationSettings>>
)

internal data class BenchmarkRepeatLoadSettings(
    val artifact: String,
    val runtime: String,
    val backend: String,
    val driver: String?,
    val context: Int,
    val cpuThreads: Int,
    val promptThreads: Int?,
    val batch: Int?,
    val microBatch: Int?,
    val offloadLayers: Int?,
    val template: String?,
    val tokenizer: String?
)

internal data class BenchmarkRepeatGenerationSettings(
    val load: BenchmarkRepeatLoadSettings,
    val sampler: LocalSamplerConfig,
    val outputTokens: Int,
    val thinking: Boolean?,
    val speculativeDecoding: Boolean?,
    val structuredOutput: String?,
    val schemaDigest: String?,
    val context: Int,
    val cpuThreads: Int,
    val promptThreads: Int?,
    val batch: Int?,
    val microBatch: Int?
)

/** Requested profile identity cannot stand in for the model and settings that actually ran. */
internal fun benchmarkRepeatLocalEvidence(run: BenchmarkRun): BenchmarkRepeatLocalEvidence? {
    val snapshot = run.runtimeSnapshot ?: return null
    val backend = snapshot.backend ?: return null
    val engine = snapshot.engineSpec ?: return null
    val gguf = backend in setOf(LocalRuntimeBackend.LLAMA_CPP, LocalRuntimeBackend.GENIEX_LLAMA_CPP)
    val load = snapshot.engineLoadReceipt?.repeatSettings(gguf) ?: return null
    val samples = run.samples.filterNot { it.warmup || it.dispositionOnly }
    if (samples.isEmpty() || samples.map { it.testId }.distinct().size != samples.size) return null
    val cases = linkedMapOf<String, Set<BenchmarkRepeatGenerationSettings>>()
    for (sample in samples) {
        val entered = sample.runtimeExecutions.filter { it.knownDispatched }
        if (entered.isEmpty()) return null
        val settings = linkedSetOf<BenchmarkRepeatGenerationSettings>()
        for (receipt in entered) {
            val engineLoad = receipt.engineLoad ?: return null
            val observed = engineLoad.repeatSettings(gguf) ?: return null
            if (observed.artifact != load.artifact || observed.runtime != load.runtime || observed.backend != load.backend) return null
            val generation = receipt.configuration ?: return null
            if (!receipt.hasNativeTerminal ||
                receipt.engineInstanceId.isNullOrBlank() ||
                receipt.engineInstanceId != engineLoad.engineInstanceId ||
                receipt.engineInstanceId != generation.engineInstanceId
            ) {
                return null
            }
            val sampler = generation.effectiveSampler ?: generation.appliedSampler ?: return null
            val output = (generation.effectiveOutputTokens ?: generation.appliedOutputTokens)?.takeIf { it > 0 } ?: return null
            val context = (generation.contextTokens ?: observed.context).takeIf { it > 0 } ?: return null
            val cpu = (generation.cpuThreads ?: observed.cpuThreads).takeIf { it > 0 } ?: return null
            val prompt = generation.promptThreads ?: observed.promptThreads
            val batch = generation.batchTokens ?: observed.batch
            val micro = generation.microBatchTokens ?: observed.microBatch
            if (gguf && (prompt == null || prompt <= 0 || batch == null || batch <= 0 || micro == null || micro <= 0)) return null
            settings += BenchmarkRepeatGenerationSettings(
                observed, sampler, output, generation.appliedThinking, generation.appliedSpeculativeDecoding,
                generation.structuredOutputMode, generation.effectiveResponseSchemaDigest ?: generation.appliedResponseSchemaDigest,
                context, cpu, prompt, batch, micro
            )
        }
        cases[sample.testId] = settings
    }
    return BenchmarkRepeatLocalEvidence(backend, engine, load, cases)
}

private fun EngineLoadReceipt.repeatSettings(gguf: Boolean): BenchmarkRepeatLoadSettings? {
    fun String?.known(): Boolean = !isNullOrBlank() && lowercase() !in setOf("unknown", "unreported", "legacy")
    if (outcome != "loaded" || completedAtElapsedMs == null || !artifactDigest.known() || !runtimeRevision.known() || !actualBackend.known()) return null
    if (!actualBackend.equals("CPU", ignoreCase = true) && !driverIdentity.known()) return null
    val context = contextTokens?.takeIf { it > 0 } ?: return null
    val cpu = cpuThreads?.takeIf { it > 0 } ?: return null
    if (gguf && (promptThreads == null || promptThreads <= 0 || batchTokens == null || batchTokens <= 0 || microBatchTokens == null || microBatchTokens <= 0 || actualOffloadLayers == null || actualOffloadLayers < 0)) return null
    return BenchmarkRepeatLoadSettings(artifactDigest, runtimeRevision, checkNotNull(actualBackend), driverIdentity, context, cpu, promptThreads, batchTokens, microBatchTokens, actualOffloadLayers, templateIdentity, tokenizerIdentity)
}
