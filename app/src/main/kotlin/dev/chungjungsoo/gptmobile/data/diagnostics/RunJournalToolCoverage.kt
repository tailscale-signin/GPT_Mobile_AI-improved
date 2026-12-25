package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.Serializable

/** Execution outcome is independent of whether a tool returned a transport response. */
@Serializable
internal enum class JournalToolOutcome {
    SUCCEEDED,
    FAILED,
    BUDGET_EXHAUSTED,
    NOT_DISPATCHED,
    PENDING,
    IDENTITY_MISMATCH;

    val successful: Boolean?
        get() = when (this) {
            SUCCEEDED -> true
            FAILED, BUDGET_EXHAUSTED -> false
            NOT_DISPATCHED, PENDING, IDENTITY_MISMATCH -> null
        }
}

internal fun classifyJournalToolOutcome(
    identityMatches: Boolean,
    pending: Boolean,
    dispatched: Boolean,
    error: Boolean,
    budgetExhausted: Boolean
): JournalToolOutcome = when {
    !identityMatches -> JournalToolOutcome.IDENTITY_MISMATCH
    pending -> JournalToolOutcome.PENDING
    budgetExhausted -> JournalToolOutcome.BUDGET_EXHAUSTED
    error -> JournalToolOutcome.FAILED
    !dispatched -> JournalToolOutcome.NOT_DISPATCHED
    else -> JournalToolOutcome.SUCCEEDED
}

/** Correlates retained journal observations only. Missing events do not establish execution failure. */
@Serializable
internal data class RunJournalToolCoverageSnapshot(
    val admittedCalls: Int,
    val resultCalls: Int,
    val pairedCalls: Int,
    val resultWithoutAdmission: Int,
    val admissionWithoutResult: Int,
    val ambiguousCalls: Int,
    val successfulResultCalls: Int,
    val failedResultCalls: Int,
    val unknownResultCalls: Int,
    val unidentifiedEvents: Long,
    val identityLimitReached: Boolean,
    val scope: String = "RETAINED_RUN_JOURNAL",
    val taskCompletion: String = "NOT_MEASURED"
)

/** Bounded and order independent so restored batches can arrive in any order. */
internal class RunJournalToolCoverage(private val maximumIdentities: Int = 16_384) {
    init {
        require(maximumIdentities > 0)
    }

    private data class Call(var admissions: Int = 0, var results: Int = 0, var outcomes: Int = 0)
    private val calls = linkedMapOf<String, Call>()
    private var unidentified = 0L
    private var limited = false

    fun observe(kind: String, digest: String?, successful: Boolean?) {
        if (kind != "TOOL_ADMITTED" && kind != "TOOL_RESULT") return
        if (digest == null || !digest.matches(Regex("[a-f0-9]{64}"))) {
            unidentified++
            return
        }
        val call = calls[digest] ?: run {
            if (calls.size >= maximumIdentities) {
                limited = true
                return
            }
            Call().also { calls[digest] = it }
        }
        if (kind == "TOOL_ADMITTED") {
            call.admissions = (call.admissions + 1).coerceAtMost(2)
        } else {
            call.results = (call.results + 1).coerceAtMost(2)
            call.outcomes = call.outcomes or when (successful) {
                true -> 1
                false -> 2
                null -> 4
            }
        }
    }

    fun snapshot() = RunJournalToolCoverageSnapshot(
        admittedCalls = calls.values.count { it.admissions > 0 },
        resultCalls = calls.values.count { it.results > 0 },
        pairedCalls = calls.values.count { it.admissions == 1 && it.results == 1 },
        resultWithoutAdmission = calls.values.count { it.admissions == 0 && it.results > 0 },
        admissionWithoutResult = calls.values.count { it.admissions > 0 && it.results == 0 },
        ambiguousCalls = calls.values.count { it.admissions > 1 || it.results > 1 },
        successfulResultCalls = calls.values.count { it.results == 1 && it.outcomes == 1 },
        failedResultCalls = calls.values.count { it.results == 1 && it.outcomes == 2 },
        unknownResultCalls = calls.values.count { it.results == 1 && it.outcomes == 4 },
        unidentifiedEvents = unidentified,
        identityLimitReached = limited
    )
}
