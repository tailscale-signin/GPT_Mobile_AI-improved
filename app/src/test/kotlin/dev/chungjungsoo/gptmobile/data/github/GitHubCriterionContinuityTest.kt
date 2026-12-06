package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubCriterionContinuityTest {
    private val now = 1_000_000L
    private val context = buildJsonObject {
        put("repository", "owner/repo")
        put("head_sha", "a".repeat(40))
        put("policy_sha256", "b".repeat(64))
        put("profile", "primary")
    }
    private fun receipt(id: String, immutable: Boolean = true) = buildJsonObject {
        put("receipt_id", id)
        put("binding", "task")
        put("repository", "owner/repo")
        put("tool", "github_read")
        put("trusted", true)
        put("success", true)
        put("verification_eligible", true)
        put("immutable", immutable)
        put("observed_at_ms", now - 100)
        put("epoch", 0)
        put("result", buildJsonObject { put("value", "observed source") })
    }
    private fun row(id: Int, state: String) = buildJsonObject {
        put("id", "criterion-$id")
        put("requirement", "Requirement $id")
        put("status", state)
        put("acceptance_state", state)
        put("acceptance", if (state == "PASS") "Verified from exact source" else "Later extraction unavailable")
        if (state == "PASS") put("receipt_ids", JsonArray(listOf(JsonPrimitive("evidence-$id"))))
    }
    private fun report(rows: List<JsonObject>) = buildJsonObject {
        put("binding", "task")
        put("request_digest", "c".repeat(64))
        put("completion_verified", false)
        put("requirements", JsonArray(rows))
    }
    private val evidence = (1..3).associate { "evidence-$it" to receipt("evidence-$it") }
    private fun qualified() = GitHubCriterionContinuity.record(report((1..7).map { row(it, if (it <= 3) "PASS" else "NOT_TESTED") }), evidence, context, now, 0)
    private fun progress() = report((1..7).map { row(it, "BLOCKED") })
    private fun requirements(report: JsonObject) = report.getValue("requirements").jsonArray.map { it.jsonObject }

    @Test fun extractionOutagePreservesThreeOfSevenQualifiedCriteria() {
        val kept = GitHubCriterionContinuity.preserve(qualified(), progress(), evidence, context, now + 100, 0)
        val rows = requirements(kept)
        assertEquals(3, rows.count { it["acceptance_state"] == JsonPrimitive("PASS") })
        assertEquals(4, kept.getValue("remaining_requirements").jsonArray.size)
        assertTrue(rows.take(3).all { it["evaluation_state"] == JsonPrimitive("NOT_REEVALUATED") })
        assertEquals(JsonPrimitive(false), kept["completion_verified"])
        assertEquals(JsonPrimitive(false), kept.getValue("criterion_continuity_summary").jsonObject["execution_authority"])
    }

    @Test fun newIndependentEvidenceDoesNotEraseExistingQualification() {
        val extra = evidence + ("unrelated" to receipt("unrelated"))
        val kept = GitHubCriterionContinuity.preserve(qualified(), progress(), extra, context, now + 100, 0)
        assertEquals(3, requirements(kept).count { it["acceptance_state"] == JsonPrimitive("PASS") })
    }

    @Test fun changedLinkedReceiptInvalidatesOnlyItsCriterion() {
        val changed = evidence + ("evidence-2" to JsonObject(evidence.getValue("evidence-2") + ("result" to buildJsonObject { put("value", "changed") })))
        val kept = requirements(GitHubCriterionContinuity.preserve(qualified(), progress(), changed, context, now + 100, 0))
        assertEquals(2, kept.count { it["acceptance_state"] == JsonPrimitive("PASS") })
        assertEquals(JsonPrimitive("SUPPORT_RECEIPT_CHANGED"), kept[1]["invalidation_reason"])
        assertEquals(JsonPrimitive("INVALIDATED"), kept[1]["evaluation_state"])
        assertEquals(JsonPrimitive(false), kept[1].getValue("last_qualified_assessment").jsonObject["current_acceptance"])
    }

    @Test fun revokedOrMissingSupportCannotKeepAPass() {
        for (changed in listOf(evidence - "evidence-1", evidence + ("evidence-1" to JsonObject(evidence.getValue("evidence-1") + ("verification_eligible" to JsonPrimitive(false)))))) {
            val rows = requirements(GitHubCriterionContinuity.preserve(qualified(), progress(), changed, context, now + 100, 0))
            assertFalse(rows[0]["acceptance_state"] == JsonPrimitive("PASS"))
            assertEquals(JsonPrimitive("INVALIDATED"), rows[0]["evaluation_state"])
            assertEquals(2, rows.count { it["acceptance_state"] == JsonPrimitive("PASS") })
        }
    }

    @Test fun revisionProfileAndPolicyChangesInvalidateRetainedQualification() {
        for (field in listOf("head_sha", "profile", "policy_sha256")) {
            val changed = JsonObject(context + (field to JsonPrimitive("changed")))
            val rows = requirements(GitHubCriterionContinuity.preserve(qualified(), progress(), evidence, changed, now + 100, 0))
            assertEquals(0, rows.count { it["acceptance_state"] == JsonPrimitive("PASS") })
            assertEquals(JsonPrimitive("SOURCE_OR_POLICY_CHANGED"), rows.first()["invalidation_reason"])
        }
    }

    @Test fun changedTaskAndCriterionCannotBorrowAPreviousAssessment() {
        val other = JsonObject(progress() + ("request_digest" to JsonPrimitive("d".repeat(64))))
        assertEquals(JsonPrimitive("TASK_SCOPE_CHANGED"), requirements(GitHubCriterionContinuity.preserve(qualified(), other, evidence, context, now + 100, 0)).first()["invalidation_reason"])
        val changed = report((1..7).map { if (it == 1) JsonObject(row(it, "BLOCKED") + ("requirement" to JsonPrimitive("A different requirement"))) else row(it, "BLOCKED") })
        assertEquals(JsonPrimitive("CRITERION_CHANGED"), requirements(GitHubCriterionContinuity.preserve(qualified(), changed, evidence, context, now + 100, 0)).first()["invalidation_reason"])
    }

    @Test fun mutableObservationExpiryAndEpochChangesRequireRefresh() {
        val mutable = evidence + ("evidence-1" to receipt("evidence-1", immutable = false))
        val prior = GitHubCriterionContinuity.record(report(listOf(row(1, "PASS"))), mutable, context, now, 0)
        for ((time, epoch) in listOf(now + GitHubEvidencePolicy.MAX_AGE_MS + 1 to 0L, now + 100 to 1L)) {
            val current = GitHubCriterionContinuity.preserve(prior, report(listOf(row(1, "BLOCKED"))), mutable, context, time, epoch)
            assertEquals(JsonPrimitive("MUTABLE_EVIDENCE_EXPIRED_OR_REVISION_CHANGED"), requirements(current).single()["invalidation_reason"])
            assertFalse(requirements(current).single()["acceptance_state"] == JsonPrimitive("PASS"))
        }
    }

    @Test fun retainedBasisSurvivesRepeatedProgressWithoutPretendingANewEvaluation() {
        val prior = qualified()
        val first = GitHubCriterionContinuity.preserve(prior, progress(), evidence, context, now + 100, 0)
        val second = GitHubCriterionContinuity.preserve(first, progress(), evidence, context, now + 200, 0)
        assertEquals(requirements(prior).first()[GitHubCriterionContinuity.KEY], requirements(second).first()[GitHubCriterionContinuity.KEY])
        assertEquals(3, requirements(second).count { it["acceptance_state"] == JsonPrimitive("PASS") })
    }

    @Test fun priorStateWithoutNativeBasisRemainsHistoricalOnly() {
        val legacy = report((1..7).map { row(it, "PASS") })
        val kept = requirements(GitHubCriterionContinuity.preserve(legacy, progress(), evidence, context, now, 0))
        assertTrue(kept.all { it["acceptance_state"] == JsonPrimitive("BLOCKED") })
        assertEquals(JsonPrimitive("QUALIFICATION_BASIS_UNAVAILABLE"), kept.first()["invalidation_reason"])
        assertEquals(JsonPrimitive("NOT_REEVALUATED"), kept.first()["evaluation_state"])
    }

    @Test fun newNativeFailureCannotBeReplacedByAnOldPass() {
        val current = report(listOf(row(1, "FAIL")))
        val rows = requirements(GitHubCriterionContinuity.preserve(qualified(), current, evidence, context, now, 0))
        assertEquals(JsonPrimitive("FAIL"), rows.single()["acceptance_state"])
        assertFalse("retained_assessment" in rows.single())
    }

    @Test fun conflictingCriterionIdentitiesCannotCarryQualification() {
        val duplicated = report(listOf(row(1, "PASS"), row(1, "PASS")))
        assertEquals(progress(), GitHubCriterionContinuity.preserve(duplicated, progress(), evidence, context, now, 0))
    }

    @Test fun changedUnderlyingSourceReceiptInvalidatesAProjectedView() {
        val parent = receipt("original")
        val child = JsonObject(receipt("evidence-1") + ("source_observation_receipt_id" to JsonPrimitive("original")))
        val observed = mapOf("original" to parent, "evidence-1" to child)
        val prior = GitHubCriterionContinuity.record(report(listOf(row(1, "PASS"))), observed, context, now, 0)
        val changed = observed + ("original" to JsonObject(parent + ("result" to buildJsonObject { put("value", "changed source") })))
        val current = GitHubCriterionContinuity.preserve(prior, report(listOf(row(1, "BLOCKED"))), changed, context, now + 10, 0)
        assertEquals(JsonPrimitive("SUPPORT_RECEIPT_CHANGED"), requirements(current).single()["invalidation_reason"])
    }
}
