package dev.chungjungsoo.gptmobile.presentation.common

import dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringBinding
import dev.chungjungsoo.gptmobile.data.github.GatewayJobSummary

/** Evaluate literal terms only on the metadata already selected by the calling screen. */
internal class GatewayHistoryQuery(query: String) {
    private val terms = query.split(Regex("[\\s\\p{Z}]+")).filter(String::isNotEmpty).distinct()

    private fun matches(vararg fields: String?): Boolean = terms.all { term ->
        fields.any { it?.contains(term, ignoreCase = true) == true }
    }

    fun <T> catalog(rows: List<T>, summary: (T) -> GatewayJobSummary): List<T> {
        if (terms.isEmpty()) return rows
        return rows.filter { row ->
            with(summary(row)) {
                matches(
                    displayTitle, repository, branch, sourceBranch, workingBranch, sourceSha,
                    qualifiedRevision, model, jobId, jobKind, state, schedulingState, phase, recoveryPr?.let { "#$it" }
                )
            }
        }
    }

    fun conversation(rows: List<GatewayEngineeringBinding>, chatId: Int): List<GatewayEngineeringBinding> = rows.filter { binding ->
        val request = binding.request
        val job = binding.job
        binding.chatId == chatId &&
            (
                terms.isEmpty() ||
                    matches(
                        request.objective, request.repository, request.branch, request.requestId, request.model,
                        job?.branch, job?.id, job?.state, job?.headSha, job?.pr?.let { "#$it" }
                    )
                )
    }

    companion object {
        const val MAX_LENGTH = 160
    }
}
