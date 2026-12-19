package dev.chungjungsoo.gptmobile.data.benchmark

/** Join the same physical control observation without inventing a provider response or usage. */
internal class BenchmarkReasoningEvidenceCollector {
    private val retained = mutableListOf<BenchmarkReasoningControlEvidence>()
    val observations: List<BenchmarkReasoningControlEvidence> get() = retained.toList()
    var truncated: Boolean = false
        private set

    fun clear() {
        retained.clear()
        truncated = false
    }

    fun accept(evidence: BenchmarkReasoningControlEvidence) {
        if (evidence in retained) return
        val immutable = evidence.withoutResponseObservation()
        val index = retained.indexOfFirst { previous ->
            evidence.physicalAttemptIdHash != null &&
                previous.physicalAttemptIdHash == evidence.physicalAttemptIdHash &&
                previous.invocationIdHash == evidence.invocationIdHash &&
                previous.withoutResponseObservation() == immutable &&
                (previous.acknowledgedEffort == null || evidence.acknowledgedEffort == null || previous.acknowledgedEffort == evidence.acknowledgedEffort) &&
                (previous.requestIdHash == null || evidence.requestIdHash == null || previous.requestIdHash == evidence.requestIdHash) &&
                (previous.generationIdHash == null || evidence.generationIdHash == null || previous.generationIdHash == evidence.generationIdHash)
        }
        if (index >= 0) {
            val previous = retained[index]
            retained[index] = evidence.copy(
                requestIdHash = evidence.requestIdHash ?: previous.requestIdHash,
                generationIdHash = evidence.generationIdHash ?: previous.generationIdHash,
                acknowledgedEffort = evidence.acknowledgedEffort ?: previous.acknowledgedEffort
            )
        } else if (retained.size < 32) {
            retained.add(evidence)
        } else {
            truncated = true
        }
    }
}

private fun BenchmarkReasoningControlEvidence.withoutResponseObservation() =
    copy(requestIdHash = null, generationIdHash = null, acknowledgedEffort = null)
