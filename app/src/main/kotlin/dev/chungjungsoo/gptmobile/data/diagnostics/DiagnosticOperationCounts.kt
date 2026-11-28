package dev.chungjungsoo.gptmobile.data.diagnostics

import dev.chungjungsoo.gptmobile.data.github.GitHubAcceptanceDependencies
import java.security.MessageDigest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Bounded observed dispatches and latest retained acceptance dependencies, never inferred defects. */
internal class DiagnosticOperationCounts(private val maximumIdentities: Int = 16_384) {
    private val physical = hashSetOf<String>()
    private val transmitted = hashSetOf<String>()
    private var physicalLimited = false
    private var unidentifiedPhysicalRecords = 0L
    private data class DependencyRow(val hashes: Set<String>, val complete: Boolean)
    private data class Snapshot(
        val digest: String?,
        var atMillis: Long,
        val total: Long?,
        val complete: Boolean,
        val rows: MutableMap<String, DependencyRow> = linkedMapOf(),
        var invalid: Boolean = false
    )
    private val snapshots = linkedMapOf<String, Snapshot>()
    private var dependencyUnits = 0
    private var dependencyLimited = false
    private var unidentifiedDependencyRecords = 0L
    private val transportStages = setOf("HTTP_CALL_START", "REQUEST_BODY_END", "RESPONSE_HEADERS")

    fun accept(row: JsonObject) {
        if (row.text("kind") != "event" || row["duplicate"] == JsonPrimitive(true)) return
        val fields = row["fields"] as? JsonObject
        if (row.text("eventName") == "PROVIDER_TRANSPORT_RECEIPT" && fields?.text("stage") in transportStages) {
            val attempt = fields?.text("physicalAttemptId")?.takeIf { it.matches(Regex("[A-Za-z0-9_.:-]{1,128}")) && it !in setOf("unknown", "unavailable") }
            if (attempt == null) {
                unidentifiedPhysicalRecords++
            } else {
                addPhysical(physical, attempt)
                if (fields.text("stage") in setOf("REQUEST_BODY_END", "RESPONSE_HEADERS")) addPhysical(transmitted, attempt)
            }
        }
        val acceptance = row["acceptance"] as? JsonObject ?: return
        if (acceptance.text("schema") !in setOf("github.acceptance-summary.v1", "github.acceptance-criterion.v1")) return
        val run = acceptance.text("run_id") ?: row.text("runId")
        if (run.isNullOrBlank() || run.length > 128) {
            unidentifiedDependencyRecords++
            return
        }
        if (acceptance.text("schema") == "github.acceptance-summary.v1") {
            observeSummary(run, acceptance, row.number("occurredAtMillis"))
        } else {
            observeCriterion(run, acceptance)
        }
    }

    private fun addPhysical(target: MutableSet<String>, id: String) {
        if (id in target) return
        if (target.size < maximumIdentities) target += id else physicalLimited = true
    }

    private fun observeSummary(run: String, value: JsonObject, at: Long?) {
        if (at == null) {
            unidentifiedDependencyRecords++
            return
        }
        val old = snapshots[run]
        if (old != null && at < old.atMillis) return
        val digest = value.text("criteria_sha256")?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }
        val total = value.number("total")?.takeIf { it >= 0 }
        val complete = total != null && value.number("included") == total && value.number("omitted") == 0L && value["diagnostics_complete"] == JsonPrimitive(true)
        if (old != null && !old.invalid && old.digest == digest && old.total == total && old.complete == complete) {
            old.atMillis = maxOf(old.atMillis, at)
            return
        }
        if (old == null && snapshots.size >= minOf(128, maximumIdentities)) {
            dependencyLimited = true
            return
        }
        if (old != null) dependencyUnits -= old.rows.values.sumOf { 1 + it.hashes.size }
        snapshots[run] = Snapshot(digest, at, total, complete, invalid = old != null && at == old.atMillis)
    }

    private fun observeCriterion(run: String, value: JsonObject) {
        val snapshot = snapshots[run]
        if (snapshot == null) {
            unidentifiedDependencyRecords++
            return
        }
        if (snapshot.digest == null || value.text("criteria_sha256") != snapshot.digest || snapshot.invalid) return
        val criterion = value["criterion"] as? JsonObject ?: return
        val id = criterion.text("id_sha256")?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }
        val required = (criterion["required"] as? JsonPrimitive)?.booleanOrNull
        val state = criterion.text("state")
        val rowDigest = MessageDigest.getInstance("SHA-256").digest(criterion.toString().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        if (id == null || required == null || state !in setOf("PASS", "FAIL", "BLOCKED", "NOT_TESTED") || value.text("criterion_sha256") != rowDigest) {
            snapshot.invalid = true
            return
        }
        val pending = GitHubAcceptanceDependencies.read(criterion)
        val observation = if (!required || state == "PASS") DependencyRow(emptySet(), true) else DependencyRow(pending?.hashes.orEmpty(), pending?.complete == true)
        val old = snapshot.rows[id]
        if (old != null) {
            if (old != observation) snapshot.invalid = true
            return
        }
        if (dependencyUnits + 1 + observation.hashes.size > maximumIdentities) {
            dependencyLimited = true
            return
        }
        snapshot.rows[id] = observation
        dependencyUnits += 1 + observation.hashes.size
    }

    fun fields(): JsonObject {
        val knownDependencies = snapshots.values.filterNot { it.invalid }.sumOf { snapshot -> snapshot.rows.values.flatMap { it.hashes }.toSet().size }
        val dependenciesComplete = snapshots.isNotEmpty() &&
            !dependencyLimited &&
            unidentifiedDependencyRecords == 0L &&
            snapshots.values.all { snapshot ->
                !snapshot.invalid && snapshot.digest != null && snapshot.complete && snapshot.rows.size.toLong() == snapshot.total && snapshot.rows.values.all { it.complete }
            }
        return buildJsonObject {
            put("physicalAttempts", physical.size.takeIf { it > 0 })
            put("observedPhysicalAttempts", physical.size)
            put("observedTransmittedPhysicalAttempts", transmitted.size)
            put("physicalAttemptCountingUnit", "PHYSICAL_ATTEMPT_ID")
            put("physicalAttemptScope", "EXPORTED_PROVIDER_HTTP_TRANSPORT")
            put("unidentifiedPhysicalAttemptRecords", unidentifiedPhysicalRecords)
            put(
                "physicalAttemptCoverage",
                when {
                    physicalLimited -> "IDENTITY_LIMIT_LOWER_BOUND"
                    unidentifiedPhysicalRecords > 0 -> "MISSING_IDENTITIES_LOWER_BOUND"
                    physical.isEmpty() -> "NOT_OBSERVED"
                    else -> "EXPORTED_TRANSPORT_OBSERVATIONS_ONLY"
                }
            )
            put("unresolvedDependencies", knownDependencies.takeIf { dependenciesComplete })
            put("observedUnresolvedDependencies", knownDependencies)
            put("dependencyCountingUnit", "TASK_SCOPED_DEPENDENCY_ID")
            put("dependencyCountScope", "LATEST_RETAINED_REQUEST_ACCEPTANCE")
            put("dependencyTasksObserved", snapshots.size)
            put("unidentifiedDependencyRecords", unidentifiedDependencyRecords)
            put(
                "dependencyCountCoverage",
                when {
                    dependencyLimited -> "IDENTITY_LIMIT_LOWER_BOUND"
                    snapshots.isEmpty() -> "NOT_OBSERVED"
                    dependenciesComplete -> "COMPLETE_FOR_LATEST_RETAINED_ACCEPTANCE"
                    else -> "PARTIAL_ACCEPTANCE_EVIDENCE"
                }
            )
        }
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
}
