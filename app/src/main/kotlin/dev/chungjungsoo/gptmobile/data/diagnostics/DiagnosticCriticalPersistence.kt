package dev.chungjungsoo.gptmobile.data.diagnostics

/** The sole disk writer can retain a bounded critical envelope when ordinary producers occupy their slots. */
internal fun persistDiagnosticEntry(
    entry: AppLogEntry,
    primary: DiagnosticProcessingBudget.Admission = DiagnosticProcessingBudget.admission,
    reserved: DiagnosticProcessingBudget.Admission = DiagnosticProcessingBudget.criticalMetadataAdmission,
    hasHeadroom: () -> Boolean = { DiagnosticRecordingBudget.permits(DiagnosticRecordingBudget.headroomBytes()) },
    persist: (AppLogEntry) -> Unit
): AppLogEntry? {
    var reason = DiagnosticProcessingBudget.Reason.SERIALIZATION_UNAVAILABLE
    val retained = primary.observed({ rejected, _ -> reason = rejected }) {
        persist(entry)
        entry
    }
    if (retained != null) return retained
    // A failed write may already have appended its critical copy. Never repeat
    // I/O failures, fatal errors or emergency refusals through a fallback.
    if (reason != DiagnosticProcessingBudget.Reason.PRODUCER_BUSY || !criticalDiagnosticRecord(entry.tag, entry.message, entry.level)) return null
    return reserved.optional {
        if (!hasHeadroom()) return@optional null
        val compact = entry.copy(message = DiagnosticEventEnvelope.criticalMetadata(entry.tag, entry.message, reason))
        persist(compact)
        compact
    }
}
