package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Counts observation records, correlated incidents and attempts separately in a bounded export pass. */
internal class DiagnosticExportSummary(private val maximumIdentities: Int = 16_384, private val incidentCorrelationLimited: Boolean = false) {
    private var eventRecords = 0L
    private var continuationRecords = 0L
    private var duplicateBatches = 0L
    private var duplicateOccurrences = 0L
    private var failureRecords = 0L
    private var representedSourceRecords = 0L
    private var unidentifiedFailedRunRecords = 0L
    private var unidentifiedFailedModelRecords = 0L
    private var identitiesLimited = false
    private var exportedRecords = 0L
    private var omittedRecords = 0L
    private var omittedEventRecords = 0L
    private var omittedContinuationRecords = 0L
    private var omittedUnidentifiedRecords = 0L
    private var truncatedRecords = 0L
    private var invalidRecords = 0L
    private var redactedBodyRecords = 0L
    private var unknownOutcomeRecords = 0L
    private var missingEventIdentities = 0L
    private var unlocatedOmissions = 0L
    private var phaseAggregatedOccurrences = 0L
    private var phaseSampleRecords = 0L
    private var captureDropped = 0L
    private var captureCriticalDropped = 0L
    private var sourceFailures = 0
    private var snapshotMetadata: JsonObject? = null
    private val omissionReasons = linkedMapOf<String, Long>()
    private val incidents = hashSetOf<String>()
    private val recoveredIncidents = hashSetOf<String>()
    private val failedRuns = hashSetOf<String>()
    private val failedInvocations = hashSetOf<String>()
    private val unsentInvocations = hashSetOf<String>()
    private var catalogFailureRecords = 0L
    private val failedCatalogDependencies = hashSetOf<String>()
    private val operationCounts = DiagnosticOperationCounts(maximumIdentities)

    fun snapshot(metadata: JsonObject, dropped: Long, criticalDropped: Long, failedSources: Int) {
        snapshotMetadata = metadata
        captureDropped = dropped.coerceAtLeast(0)
        captureCriticalDropped = criticalDropped.coerceAtLeast(0)
        sourceFailures = failedSources.coerceAtLeast(0)
    }

    fun accept(line: String) {
        exportedRecords++
        val row = if (line.length <= 32 * 1024 && diagnosticUtf8Length(line, 64 * 1024) >= 0) {
            try {
                Json.parseToJsonElement(line) as? JsonObject
            } catch (_: IllegalArgumentException) {
                null
            }
        } else {
            null
        }
        if (row == null) {
            invalidRecords++
            unknownOutcomeRecords++
            return
        }
        val omitted = row["contentOmitted"] == JsonPrimitive(true) || row.diagnosticText("message") == DiagnosticProcessingBudget.OMITTED
        val truncated = listOf("truncated", "truncatedAtSource", "truncatedAtExport").any { row[it] == JsonPrimitive(true) }
        if (truncated) truncatedRecords++
        if (omitted) {
            omittedRecords++
            when (row.diagnosticText("sourceRecordKind") ?: row.diagnosticText("kind")?.uppercase(java.util.Locale.ROOT)) {
                "EVENT" -> omittedEventRecords++
                "CONTINUATION" -> omittedContinuationRecords++
                else -> omittedUnidentifiedRecords++
            }
            val reason = row.diagnosticText("omissionReason")?.takeIf { it.length <= 64 && it.matches(Regex("[A-Z_]+")) } ?: "UNSPECIFIED_SOURCE_OMISSION"
            if (reason in omissionReasons || omissionReasons.size < 32) omissionReasons[reason] = (omissionReasons[reason] ?: 0) + 1
            if (row.diagnosticText("captureSource") !in retainedLogSources) unlocatedOmissions++
        }
        if ("[private payload redacted]" in line || "[redacted]" in line) redactedBodyRecords++
        if (row.diagnosticText("kind") in setOf("event", "continuation", "omitted_event") && row.diagnosticText("eventId") == null) missingEventIdentities++
        if (omitted && (row["observedFailure"] as? JsonPrimitive)?.booleanOrNull == null || truncated && row["observedFailure"] != JsonPrimitive(true) || row.diagnosticText("classification") == "UNAVAILABLE") unknownOutcomeRecords++
        when (row.diagnosticText("kind")) {
            "duplicate_reference_batch" -> {
                duplicateBatches++
                val occurrences = (row["referenceCount"] as? JsonPrimitive)?.longOrNull ?: 0L
                duplicateOccurrences += occurrences
                representedSourceRecords += occurrences
            }
            "event", "continuation", "omitted_event" -> {
                if (row.diagnosticText("kind") == "event") {
                    eventRecords++
                } else if (row.diagnosticText("kind") == "continuation") {
                    continuationRecords++
                }
                if (row.diagnosticText("captureSource") in retainedLogSources) representedSourceRecords++
                if ((row["duplicate"] as? JsonPrimitive)?.booleanOrNull == true) return
                operationCounts.accept(row)
                if (row.diagnosticText("incidentOutcome") in setOf("RECOVERED_METADATA_READ", "RECOVERED_TOOL_DISCOVERY")) add(recoveredIncidents, row.diagnosticText("incidentId"))
                if ((row["observedFailure"] as? JsonPrimitive)?.booleanOrNull == true) failureRecords++
                if ((row["countAsIssue"] as? JsonPrimitive)?.booleanOrNull == true) add(incidents, row.diagnosticText("incidentId"))
                val fields = row["fields"] as? JsonObject ?: return
                if (row.diagnosticText("tag") in setOf("GitHubEvidencePhase", "ProtectedCheckpointPhase")) phaseSampleRecords++
                if (row.diagnosticText("tag") == "ToolCatalog" && fields.diagnosticText("discoveryState") == "FAILED") {
                    catalogFailureRecords++
                    add(failedCatalogDependencies, row.diagnosticText("incidentId"))
                }
                if (row.diagnosticText("eventName") == "DIAGNOSTIC_PHASE_AGGREGATE") {
                    phaseAggregatedOccurrences += ((fields["aggregatedOccurrences"] as? JsonPrimitive)?.longOrNull ?: 0).coerceAtLeast(0)
                }
                val status = fields.diagnosticText("status")
                val waiting = row.diagnosticText("dispatchState") == "WAITING_FOR_USER" || fields["waitingForChoice"] == JsonPrimitive(true) || fields.diagnosticText("errorCode") == "GITHUB_CHOICE_PENDING"
                if (!waiting && row.diagnosticText("eventName") == "RUN_TERMINAL" && status in setOf("FAILED", "PARTIAL", "BLOCKED", "EVIDENCE_MISSING")) {
                    val runId = row.diagnosticText("runId") ?: fields.diagnosticText("runId")
                    if (runId == null) unidentifiedFailedRunRecords++ else add(failedRuns, runId)
                }
                if (!waiting && status in setOf("FAILED", "PARTIAL", "NOT_DISPATCHED")) {
                    val invocationId = row.diagnosticText("invocationId")
                    if (invocationId == null && row.diagnosticText("tag") == "Model") unidentifiedFailedModelRecords++
                    add(failedInvocations, invocationId)
                    // A failed admission retains status=FAILED while its typed
                    // dispatch evidence proves that no request left the process.
                    val execution = diagnosticExecutionEvidence(fields, row.diagnosticText("eventName").orEmpty())
                    if (((row["dispatched"] as? JsonPrimitive)?.booleanOrNull ?: execution.dispatched) == false) {
                        add(unsentInvocations, invocationId)
                    }
                }
            }
        }
    }

    private fun add(values: MutableSet<String>, id: String?) {
        if (id == null || id in values) return
        if (values.size < maximumIdentities) values.add(id) else identitiesLimited = true
    }

    fun line(retainedSourceOccurrences: Long): String {
        val sourcesReconcile = representedSourceRecords == retainedSourceOccurrences
        val partial = omittedRecords > 0 || truncatedRecords > 0 || invalidRecords > 0 || !sourcesReconcile || sourceFailures > 0 || captureDropped > 0 || captureCriticalDropped > 0
        return buildJsonObject {
            put("schema", 7)
            put("kind", "diagnostic_export_summary")
            put("countAsIssue", false)
            put("scope", "RETAINED_EXPORT")
            put(
                "countCoverage",
                when {
                    identitiesLimited -> "IDENTITY_LIMIT_LOWER_BOUND"
                    incidentCorrelationLimited -> "INCIDENT_CORRELATION_WINDOW_LIMIT"
                    partial -> "PARTIAL_EXPORT_LOWER_BOUND"
                    missingEventIdentities > 0 -> "UNIDENTIFIED_EVENTS_LOWER_BOUND"
                    unidentifiedFailedRunRecords > 0 || unidentifiedFailedModelRecords > 0 -> "UNIDENTIFIED_ATTEMPTS_LOWER_BOUND"
                    else -> "COMPLETE_FOR_EXPORTED_RECORDS"
                }
            )
            put("eventRecords", eventRecords)
            put("continuationRecords", continuationRecords)
            put("exportedRecords", exportedRecords)
            put("omittedRecords", omittedRecords)
            put("omittedEventRecords", omittedEventRecords)
            put("omittedContinuationRecords", omittedContinuationRecords)
            put("omittedUnidentifiedRecords", omittedUnidentifiedRecords)
            put("truncatedRecords", truncatedRecords)
            put("invalidRecords", invalidRecords)
            put("redactedBodyRecords", redactedBodyRecords)
            put("unknownOutcomeRecords", unknownOutcomeRecords)
            put("missingEventIdentities", missingEventIdentities)
            put("unlocatedOmissions", unlocatedOmissions)
            put("omissionReasons", JsonObject(omissionReasons.mapValues { JsonPrimitive(it.value) }))
            put("aggregatedPhaseOccurrences", phaseAggregatedOccurrences)
            put("phaseSampleRecords", phaseSampleRecords)
            put("observedPhaseOccurrences", phaseSampleRecords + phaseAggregatedOccurrences)
            put("duplicateReferenceBatches", duplicateBatches)
            put("duplicateOccurrences", duplicateOccurrences)
            put("observedFailureRecords", failureRecords)
            put("observedFailureRecordsAreLowerBound", partial || identitiesLimited || incidentCorrelationLimited || missingEventIdentities > 0)
            put("wholeSessionFailureCount", JsonNull)
            put("wholeSessionHealth", "UNKNOWN_RETAINED_EXPORT_ONLY")
            put(
                "retainedExportAssessment",
                if (partial) {
                    "INCOMPLETE_EVIDENCE"
                } else if (failureRecords > 0) {
                    "FAILURES_OBSERVED"
                } else {
                    "NO_FAILURE_OBSERVED"
                }
            )
            put("correlatedIncidents", incidents.size)
            val recovered = incidents.count { it in recoveredIncidents }
            put("recoveredIncidents", recovered)
            put("unresolvedIncidents", incidents.size - recovered)
            put("observedCatalogFailureRecords", catalogFailureRecords)
            put("recoveredCatalogDependencies", failedCatalogDependencies.count { it in recoveredIncidents })
            put("unresolvedCatalogDependencies", failedCatalogDependencies.count { it !in recoveredIncidents })
            put("catalogFailureTaskImpact", "NOT_MEASURED")
            put("failedRunAttempts", failedRuns.size)
            put("failedModelAttempts", failedInvocations.size)
            put("notDispatchedModelAttempts", unsentInvocations.size)
            put("runAttemptCountingUnit", "RUN_ID")
            put("modelAttemptCountingUnit", "INVOCATION_ID")
            operationCounts.fields().forEach { (key, value) -> put(key, value) }
            put("unidentifiedFailedRunRecords", unidentifiedFailedRunRecords)
            put("unidentifiedFailedModelRecords", unidentifiedFailedModelRecords)
            put("retainedSourceOccurrences", retainedSourceOccurrences)
            put("representedSourceOccurrences", representedSourceRecords)
            put("sourceCountsReconcile", sourcesReconcile)
            put("unrepresentedSourceOccurrences", (retainedSourceOccurrences - representedSourceRecords).coerceAtLeast(0))
            put("representedSourceCoveragePermille", if (retainedSourceOccurrences > 0) (representedSourceRecords.coerceAtMost(retainedSourceOccurrences) * 1000 / retainedSourceOccurrences) else null)
            put("captureDroppedRecords", captureDropped)
            put("captureDroppedCriticalRecords", captureCriticalDropped)
            put("failedCaptureSources", sourceFailures)
            snapshotMetadata?.let { put("snapshot", it) }
            put("independentDefectCount", null as Int?)
            put("countingNotes", "A failed run can contain failed model invocations and several failure records. Physical retries may share an invocation ID; only retained HTTP transport boundaries establish the separate physical count. Preparation alone is not dispatch. Dependency counts use the latest retained acceptance snapshot per task, deduplicate shared explicit dependencies and remain unknown when coverage is incomplete. Recovered metadata reads retain their observed failure records and correlated incident, but are excluded from unresolved incidents. These counts overlap and are not a count of independent bugs.")
        }.toString()
    }

    private companion object {
        val retainedLogSources = setOf("current.log", "previous.log", "critical.log", "critical-previous.log")
    }
}
