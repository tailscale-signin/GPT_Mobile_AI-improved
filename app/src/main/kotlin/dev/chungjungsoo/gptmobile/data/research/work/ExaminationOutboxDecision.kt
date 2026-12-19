package dev.chungjungsoo.gptmobile.data.research.work

internal enum class ExaminationOutboxDecision { RECONSIDER, WAIT_CONFIGURATION, WAIT_USER }

/** A timer, display edit or duplicate wake never grants permission to retry blocked work. */
internal fun examinationOutboxDecision(waitingReason: String?, waitingRevision: String?, currentRevision: String): ExaminationOutboxDecision = when {
    waitingReason in setOf("USER_PAUSED", "EXECUTION_PAUSED", "OUTPUT_INVALID", "SOURCE_BLOCKED", "CAPACITY_EXHAUSTED") -> ExaminationOutboxDecision.WAIT_USER
    waitingReason != null && waitingRevision == currentRevision -> ExaminationOutboxDecision.WAIT_CONFIGURATION
    else -> ExaminationOutboxDecision.RECONSIDER
}
