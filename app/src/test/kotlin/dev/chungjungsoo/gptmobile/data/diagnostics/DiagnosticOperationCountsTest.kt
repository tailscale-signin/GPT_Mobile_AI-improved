package dev.chungjungsoo.gptmobile.data.diagnostics

import dev.chungjungsoo.gptmobile.data.github.GitHubAcceptanceDependencies
import java.security.MessageDigest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test

class DiagnosticOperationCountsTest {
    @Test fun twoPhysicalRetriesWithinOneInvocationRemainDistinctAndPreparationIsNotDispatch() {
        val counts = DiagnosticOperationCounts()
        counts.accept(transport("attempt-a", "HTTP_CALL_START"))
        counts.accept(transport("attempt-a", "REQUEST_BODY_END"))
        counts.accept(transport("attempt-a", "RESPONSE_HEADERS"))
        counts.accept(transport("attempt-b", "HTTP_CALL_START"))
        counts.accept(transport("attempt-c", "REQUEST_SERIALIZED"))
        counts.accept(JsonObject(transport("attempt-d", "HTTP_CALL_START") + ("duplicate" to JsonPrimitive(true))))
        val result = counts.fields()
        assertEquals(JsonPrimitive(2), result["physicalAttempts"])
        assertEquals(JsonPrimitive(1), result["observedTransmittedPhysicalAttempts"])
        assertEquals(JsonPrimitive("PHYSICAL_ATTEMPT_ID"), result["physicalAttemptCountingUnit"])
        assertEquals(JsonNull, result["unresolvedDependencies"])
    }

    @Test fun missingDispatchIdentitiesAndPreparationNeverBecomeZeroProvenAttempts() {
        val counts = DiagnosticOperationCounts()
        counts.accept(transport(null, "HTTP_CALL_START"))
        counts.accept(transport("prepared", "REQUEST_SERIALIZED"))
        assertEquals(JsonNull, counts.fields()["physicalAttempts"])
        assertEquals(JsonPrimitive("MISSING_IDENTITIES_LOWER_BOUND"), counts.fields()["physicalAttemptCoverage"])
        assertEquals(JsonPrimitive(1L), counts.fields()["unidentifiedPhysicalAttemptRecords"])
    }

    @Test fun sharedExplicitDependenciesDeduplicateWithinTaskButNotAcrossTasks() {
        val counts = DiagnosticOperationCounts()
        counts.accept(summary("run-a", "a", 1, 2))
        counts.accept(criterion("run-a", "a", "1", listOf("required-tool")))
        counts.accept(criterion("run-a", "a", "2", listOf("required-tool")))
        counts.accept(summary("run-b", "b", 1, 1))
        counts.accept(criterion("run-b", "b", "1", listOf("required-tool")))
        assertEquals(JsonPrimitive(2), counts.fields()["unresolvedDependencies"])
        assertEquals(JsonPrimitive("COMPLETE_FOR_LATEST_RETAINED_ACCEPTANCE"), counts.fields()["dependencyCountCoverage"])
    }

    @Test fun newSnapshotReplacesOldBlockersAndLateOldRecordsCannotResurrectThem() {
        val counts = DiagnosticOperationCounts()
        counts.accept(summary("run", "a", 1, 1))
        counts.accept(criterion("run", "a", "1", listOf("tool")))
        assertEquals(JsonPrimitive(1), counts.fields()["unresolvedDependencies"])
        counts.accept(summary("run", "b", 2, 1))
        // A newer partial export cannot inherit an old unresolved dependency.
        assertEquals(JsonNull, counts.fields()["unresolvedDependencies"])
        assertEquals(JsonPrimitive(0), counts.fields()["observedUnresolvedDependencies"])
        counts.accept(criterion("run", "b", "1", emptyList(), state = "PASS"))
        counts.accept(summary("run", "a", 1, 1))
        counts.accept(criterion("run", "a", "1", listOf("tool")))
        assertEquals(JsonPrimitive(0), counts.fields()["unresolvedDependencies"])
    }

    @Test fun absentDependencyEvidenceAndMissingCriteriaRemainUnknown() {
        val counts = DiagnosticOperationCounts()
        counts.accept(summary("run", "a", 1, 2))
        counts.accept(criterion("run", "a", "1", null))
        assertEquals(JsonNull, counts.fields()["unresolvedDependencies"])
        assertEquals(JsonPrimitive("PARTIAL_ACCEPTANCE_EVIDENCE"), counts.fields()["dependencyCountCoverage"])
    }

    @Test fun truncatedDependencyIdentitiesRetainAnHonestLowerBound() {
        val counts = DiagnosticOperationCounts()
        counts.accept(summary("run", "a", 1, 1))
        counts.accept(criterion("run", "a", "1", (1..40).map { "dependency-" + it }))
        assertEquals(JsonNull, counts.fields()["unresolvedDependencies"])
        assertEquals(JsonPrimitive(32), counts.fields()["observedUnresolvedDependencies"])
    }

    @Test fun identityCapsAndSameTimeContradictionsAreExplicit() {
        val counts = DiagnosticOperationCounts(maximumIdentities = 1)
        counts.accept(transport("attempt-a", "HTTP_CALL_START"))
        counts.accept(transport("attempt-b", "HTTP_CALL_START"))
        counts.accept(summary("run", "a", 1, 1))
        counts.accept(criterion("run", "a", "1", listOf("tool")))
        assertEquals(JsonPrimitive("IDENTITY_LIMIT_LOWER_BOUND"), counts.fields()["physicalAttemptCoverage"])
        assertEquals(JsonPrimitive("IDENTITY_LIMIT_LOWER_BOUND"), counts.fields()["dependencyCountCoverage"])
        val conflicting = DiagnosticOperationCounts()
        conflicting.accept(summary("run", "a", 1, 0))
        conflicting.accept(summary("run", "b", 1, 0))
        assertEquals(JsonNull, conflicting.fields()["unresolvedDependencies"])
        conflicting.accept(summary("run", "b", 2, 0))
        assertEquals(JsonPrimitive(0), conflicting.fields()["unresolvedDependencies"])
    }

    @Test fun corruptedCriterionDigestDoesNotEstablishDependencyCompleteness() {
        val counts = DiagnosticOperationCounts()
        counts.accept(summary("run", "a", 1, 1))
        val row = criterion("run", "a", "1", listOf("tool"))
        val payload = row["acceptance"] as JsonObject
        counts.accept(JsonObject(row + ("acceptance" to JsonObject(payload + ("criterion_sha256" to JsonPrimitive("b".repeat(64)))))))
        assertEquals(JsonNull, counts.fields()["unresolvedDependencies"])
        assertEquals(JsonPrimitive(0), counts.fields()["observedUnresolvedDependencies"])
    }

    private fun transport(attempt: String?, stage: String) = buildJsonObject {
        put("kind", "event")
        put("eventName", "PROVIDER_TRANSPORT_RECEIPT")
        put("invocationId", "one-logical-invocation")
        put(
            "fields",
            buildJsonObject {
                put("physicalAttemptId", attempt)
                put("stage", stage)
            }
        )
    }

    private fun summary(run: String, digest: String, at: Long, total: Int) = buildJsonObject {
        put("kind", "event")
        put("occurredAtMillis", at)
        put(
            "acceptance",
            buildJsonObject {
                put("schema", "github.acceptance-summary.v1")
                put("run_id", run)
                put("criteria_sha256", digest.repeat(64))
                put("total", total)
                put("included", total)
                put("omitted", 0)
                put("diagnostics_complete", true)
            }
        )
    }

    private fun criterion(run: String, digest: String, id: String, pending: List<String>?, state: String = "BLOCKED"): JsonObject {
        val projection = GitHubAcceptanceDependencies.project(buildJsonObject { pending?.let { put("pending_dependencies", JsonArray(it.map(::JsonPrimitive))) } })
        val criterion = buildJsonObject {
            put("id_sha256", id.repeat(64))
            put("required", true)
            put("state", state)
            projection.forEach { (key, value) -> put(key, value) }
        }
        val rowDigest = MessageDigest.getInstance("SHA-256").digest(criterion.toString().toByteArray()).joinToString("") { "%02x".format(it) }
        return buildJsonObject {
            put("kind", "event")
            put(
                "acceptance",
                buildJsonObject {
                    put("schema", "github.acceptance-criterion.v1")
                    put("run_id", run)
                    put("criteria_sha256", digest.repeat(64))
                    put("criterion", criterion)
                    put("criterion_sha256", rowDigest)
                }
            )
        }
    }
}
