package dev.chungjungsoo.gptmobile.data.agent.tool

internal enum class EngineeringCheckStatus { QUEUED, IN_PROGRESS, COMPLETED }

internal enum class EngineeringCheckConclusion {
    SUCCESS,
    FAILURE,
    CANCELLED,
    TIMED_OUT,
    ACTION_REQUIRED,
    NEUTRAL,
    SKIPPED,
    UNKNOWN
}

internal data class EngineeringCheckReceipt(
    val name: String,
    val status: EngineeringCheckStatus,
    val conclusion: EngineeringCheckConclusion? = null,
    val headSha: String,
    val runId: Long? = null,
    val appId: Long? = null,
    val source: String = "check_run",
    val startedAt: String? = null
)

internal data class EngineeringRequiredCheck(val name: String, val appId: Long? = null)

internal enum class EngineeringCiVerdict { PENDING, PASSED, FAILED, BLOCKED }

/** Absence of a required check never counts as a pass. */
internal object GitHubEngineeringCiPolicy {
    fun evaluate(
        expectedHeadSha: String,
        requiredNames: Set<String>,
        receipts: List<EngineeringCheckReceipt>
    ): EngineeringCiVerdict = evaluateRules(expectedHeadSha, requiredNames.map { EngineeringRequiredCheck(it) }.toSet(), receipts)

    fun evaluateRules(
        expectedHeadSha: String,
        required: Set<EngineeringRequiredCheck>,
        receipts: List<EngineeringCheckReceipt>
    ): EngineeringCiVerdict {
        if (required.isEmpty()) return EngineeringCiVerdict.PENDING
        val byName = receipts.filter { it.headSha == expectedHeadSha }.groupBy { it.name }
        var pending = false
        for (rule in required) {
            val attempt = currentAttempt(expectedHeadSha, rule, byName[rule.name].orEmpty())
            when (val result = verdict(attempt)) {
                EngineeringCiVerdict.PENDING -> pending = true
                EngineeringCiVerdict.PASSED -> Unit
                else -> return result
            }
        }
        return if (pending) EngineeringCiVerdict.PENDING else EngineeringCiVerdict.PASSED
    }

    /** Both the gate and its display must resolve the same check, producer and attempt. */
    fun currentAttempt(
        expectedHeadSha: String,
        rule: EngineeringRequiredCheck,
        receipts: List<EngineeringCheckReceipt>
    ): EngineeringCheckReceipt? {
        val candidates = receipts.filter {
            it.headSha == expectedHeadSha &&
                it.name == rule.name &&
                (rule.appId == null || it.appId == rule.appId && it.source == "check_run")
        }
        // Same-named checks from different apps or a legacy status are not interchangeable.
        val attempts = candidates.groupBy { it.source to it.appId }.values.singleOrNull() ?: return null
        if (attempts.size == 1) return attempts.single()
        if (attempts.any { it.runId == null } || attempts.distinctBy { it.runId }.size != attempts.size) return null
        return attempts.maxBy { requireNotNull(it.runId) }
    }

    fun verdict(current: EngineeringCheckReceipt?): EngineeringCiVerdict {
        if (current == null || current.status != EngineeringCheckStatus.COMPLETED) return EngineeringCiVerdict.PENDING
        return when (current.conclusion) {
            EngineeringCheckConclusion.SUCCESS -> EngineeringCiVerdict.PASSED
            EngineeringCheckConclusion.FAILURE, EngineeringCheckConclusion.CANCELLED,
            EngineeringCheckConclusion.TIMED_OUT -> EngineeringCiVerdict.FAILED
            EngineeringCheckConclusion.NEUTRAL, EngineeringCheckConclusion.SKIPPED,
            EngineeringCheckConclusion.ACTION_REQUIRED, EngineeringCheckConclusion.UNKNOWN, null -> EngineeringCiVerdict.BLOCKED
        }
    }
}
