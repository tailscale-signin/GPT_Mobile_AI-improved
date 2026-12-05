package dev.chungjungsoo.gptmobile.data.diagnostics

/** Application parsing evidence only. HTTP success and completed inference are separate observations. */
internal data class ParsedMetadataObservation(
    val source: Source,
    val scopeHash: String,
    val outcome: Outcome,
    val valueHash: String? = null,
    val httpStatus: Int? = null
) {
    enum class Source { LLAMA_PROPS, GATEWAY_SELECTED_MODEL }
    enum class Outcome { CAPACITY_VALIDATED, UNVERIFIED, HTTP_REJECTED, TIMED_OUT, READ_FAILED, CANCELLED, RUNTIME_CHANGED, IDENTITY_MISMATCH }

    init {
        require(scopeHash.matches(HASH))
        require(valueHash == null || valueHash.matches(HASH))
        require(outcome != Outcome.CAPACITY_VALIDATED || valueHash != null)
        require(httpStatus == null || httpStatus in 100..599)
    }

    fun message(omittedDetailCount: Long = 0, firstMonotonicMs: Long? = null, lastMonotonicMs: Long? = null): String = buildString {
        append(if (omittedDetailCount == 0L) "PARSED_METADATA_OBSERVATION" else "PARSED_METADATA_COALESCED")
        append(" · source=${source.name} · scopeHash=$scopeHash · metadataOutcome=${outcome.name}")
        append(" · valueHash=${valueHash ?: "UNOBSERVED"} · httpStatus=${httpStatus ?: "UNOBSERVED"}")
        append(" · observationScope=SELECTED_MODEL_CAPACITY · inference=UNOBSERVED · omittedDetailCount=$omittedDetailCount")
        if (firstMonotonicMs != null) append(" · firstMonotonicMs=$firstMonotonicMs")
        if (lastMonotonicMs != null) append(" · lastMonotonicMs=$lastMonotonicMs")
    }

    private companion object {
        val HASH = Regex("[a-f0-9]{64}")
    }
}
