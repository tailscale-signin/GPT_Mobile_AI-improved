package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.benchmark.LocalBenchmarkCandidate
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.localruntime.OptimizationWorkload
import dev.chungjungsoo.gptmobile.data.localruntime.RuntimeQualificationKey

internal data class PhoneOptimizationProfileBinding(val uid: String, val model: String, val accelerator: String?, val maxTokens: Int?, val enabled: Boolean) {
    companion object {
        fun from(profile: PlatformV2) = PhoneOptimizationProfileBinding(profile.uid, profile.model, profile.accelerator, profile.maxTokens, profile.enabled)
    }
}

internal data class PhoneOptimizationPreview(
    val profile: PhoneOptimizationProfileBinding,
    val candidates: List<LocalBenchmarkCandidate>,
    val keys: List<RuntimeQualificationKey>,
    val sustained: Boolean,
    val omittedCandidates: Int,
    val workload: OptimizationWorkload = OptimizationWorkload.BALANCED
) {
    val plannedTrials: Int get() = candidates.size * 12
    val maximumMinutes: Int get() = if (sustained) 10 + 50 * candidates.size else 6
}
