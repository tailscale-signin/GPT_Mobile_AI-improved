package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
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

class GitHubRemainingWorkTest {
    private val now = 200_000L
    private val head = "a".repeat(40)
    private val requirements = listOf("Inspect repository instructions", "Implement parser repair", "Run regression tests")
    private val task = requirements.joinToString("; ") + ". Do not publish or delete files."
    private val context = buildJsonObject {
        put("binding", "accepted")
        put("repository", "owner/repo")
        put("branch", "work")
        put("accepted_head_sha", head)
        put("observed_head_sha", head)
        put("authorization_sha256", "b".repeat(64))
        put("profile", "primary")
    }
    private fun contract(criteria: List<String> = requirements) = buildJsonObject {
        val acceptedTask = criteria.joinToString("; ") + ". Do not publish or delete files."
        put("schema", "github.task-contract.v1")
        put("binding", "accepted")
        put("repository", "owner/repo")
        put("accepted_branch", "work")
        put("accepted_head_sha", head)
        put("source_message_id", 2)
        put("request_digest", GitHubEvidenceBook.digest(acceptedTask))
        put("requested_actions", acceptedTask)
        put("acceptance_criteria", JsonArray(criteria.map(::JsonPrimitive)))
        put("acceptance_contract", GitHubAcceptanceContract.json(acceptedTask, criteria))
    }
    private fun receipt(id: Int, immutable: Boolean = true) = buildJsonObject {
        put("receipt_id", "proof-$id")
        put("binding", "accepted")
        put("repository", "owner/repo")
        put("tool", "github")
        put(
            "arguments",
            buildJsonObject {
                put("action", if (immutable) "read_ranges" else "issue_context")
                put("commit_sha", head)
            }
        )
        put(
            "result",
            buildJsonObject {
                put("commit_sha", head)
                put("observed", id)
            }
        )
        put("source_head_sha", head)
        put("trusted", true)
        put("success", true)
        put("verification_eligible", true)
        put("immutable", immutable)
        put("observed_at_ms", now - 1)
        put("epoch", 1)
    }
    private val receipts = (0..2).associate { "proof-$it" to receipt(it) }
    private fun report(passed: Set<Int>, complete: Boolean = false, criteria: List<String> = requirements): JsonObject = buildJsonObject {
        put("binding", "accepted")
        put("request_digest", GitHubEvidenceBook.digest(task))
        put("completion_verified", complete)
        put(
            "requirements",
            JsonArray(
                GitHubAcceptanceContract.criteria(task, criteria).mapIndexed { index, criterion ->
                    buildJsonObject {
                        put("id", criterion.id)
                        put("requirement", criterion.text)
                        put("criterion_contract", criterion.json())
                        put("acceptance_state", if (index in passed) "PASS" else "NOT_TESTED")
                        put("status", if (index in passed) "PASSED" else "UNTESTED")
                        if (index in passed) put("receipt_ids", JsonArray(listOf(JsonPrimitive("proof-$index"))))
                    }
                }
            )
        )
    }
    private fun qualified(passed: Set<Int> = setOf(0), proof: Map<String, JsonObject> = receipts, source: JsonObject = context, complete: Boolean = false) =
        GitHubCriterionContinuity.record(report(passed, complete), proof, source, now, 1)
    private fun inventory(report: JsonObject? = qualified(), accepted: JsonObject = contract(), proof: Map<String, JsonObject> = receipts) =
        GitHubRemainingWork.freeze(accepted, report, proof, context, now, 1, "Fix everything", 3)
    private fun execution(unknown: Int = 0, approval: Boolean = false, complete: Boolean = false) = buildJsonObject {
        put("schema", "github.execution-ledger.v1")
        put("unresolved_remote_outcomes", unknown)
        put("pending_approvals", JsonArray(if (approval) listOf(buildJsonObject { put("task_id", "saved-approval") }) else emptyList()))
        put("requested_task", if (complete) "VERIFIED_COMPLETE" else "INCOMPLETE")
    }
    private fun project(inventory: JsonObject = inventory(), report: JsonObject? = qualified(), proof: Map<String, JsonObject> = receipts, source: JsonObject = context, time: Long = now, epoch: Long = 1, execution: JsonObject = execution()) =
        GitHubRemainingWork.project(inventory, contract(), report, proof, source, time, epoch, execution)

    @Test fun wholeTurnControlsExcludeQuotedPastedNegatedAndAppendedCommands() {
        for (text in listOf("Fix everything", "please fix all remaining!", "Fix all remaining issues please.", "fix all remaining defects", "fix all remaining requirements")) {
            assertTrue(text, GitHubTaskContinuity.fixRemaining(text))
        }
        for (text in listOf("\"Fix everything\"", "`fix everything`", "> fix everything", "```\nfix everything\n```", "Do not fix everything", "Should you fix everything?", "The report says fix everything", "Fix everything\n97 requirements passed", "Fix everything; publish it", "Fix all remaining in another repository", "Fix everything\nBudget: 200 calls")) {
            assertFalse(text, GitHubTaskContinuity.fixRemaining(text))
        }
    }

    @Test fun freezesCompleteAcceptedMembershipAndOnlySourceCurrentRemainingIds() {
        val frozen = inventory()
        assertEquals(3, frozen.getValue("criteria").jsonArray.size)
        assertEquals(requirements.drop(1).map { JsonPrimitive(GitHubRequestCompletion.id(it)) }, frozen.getValue("initial_remaining_ids").jsonArray.toList())
        assertEquals(JsonPrimitive(2), frozen["source_message_id"])
        assertEquals(JsonPrimitive(false), frozen["execution_authority"])
        assertEquals(JsonPrimitive(false), frozen["repository_defect_census"])
        assertEquals(JsonPrimitive(1), project(frozen)["verified_count"])
    }

    @Test fun actionSuccessAndUnqualifiedPassTextNeverCompleteARequirement() {
        for (raw in listOf(null, report(setOf(0, 1, 2), complete = true))) {
            val frozen = inventory(raw)
            assertEquals(3, frozen.getValue("initial_remaining_ids").jsonArray.size)
            val result = project(frozen, raw, execution = execution(complete = true))
            assertEquals(JsonPrimitive(0), result["verified_count"])
            assertEquals(JsonPrimitive(false), result["task_completion_verified"])
        }
    }

    @Test fun missingDuplicatedAndForeignReportRowsCannotShrinkAcceptedScope() {
        val rows = qualified().getValue("requirements").jsonArray
        for (replacement in listOf(
            JsonArray(emptyList()),
            JsonArray(listOf(rows[0], rows[0])),
            JsonArray(
                listOf(
                    buildJsonObject {
                        put("id", "foreign")
                        put("acceptance_state", "PASS")
                    }
                )
            )
        )) {
            val changed = JsonObject(qualified() + ("requirements" to replacement))
            assertEquals(3, inventory(changed).getValue("initial_remaining_ids").jsonArray.size)
        }
    }

    @Test fun sourcePolicyAndProfileChangesReopenCompletedCriteriaWithoutChangingMembership() {
        val frozen = inventory()
        for (field in listOf("observed_head_sha", "branch", "authorization_sha256", "profile", "latest_pull_source")) {
            val changed = JsonObject(context + (field to JsonPrimitive("changed")))
            val result = project(frozen, source = changed)
            assertEquals(field, JsonPrimitive(0), result["verified_count"])
            assertEquals(JsonPrimitive(1), result["reopened_count"])
            assertEquals(3, result.getValue("requirements").jsonArray.size)
        }
        assertEquals(2, frozen.getValue("initial_remaining_ids").jsonArray.size)
    }

    @Test fun revokedMissingChangedAndExpiredProofCannotRetainCompletion() {
        val frozen = inventory()
        for (proof in listOf(
            receipts - "proof-0",
            receipts + ("proof-0" to JsonObject(receipts.getValue("proof-0") + ("verification_eligible" to JsonPrimitive(false)))),
            receipts + ("proof-0" to JsonObject(receipts.getValue("proof-0") + ("result" to JsonObject(emptyMap()))))
        )) {
            assertEquals(JsonPrimitive(0), project(frozen, proof = proof)["verified_count"])
        }
        val mutable = receipts + ("proof-0" to receipt(0, false))
        val assessed = qualified(proof = mutable)
        val mutableInventory = inventory(assessed, proof = mutable)
        assertEquals(JsonPrimitive(0), project(mutableInventory, assessed, mutable, time = now + GitHubEvidencePolicy.MAX_AGE_MS + 1)["verified_count"])
        assertEquals(JsonPrimitive(0), project(mutableInventory, assessed, mutable, epoch = 2)["verified_count"])
    }

    @Test fun restartAndNewReportsKeepTheFrozenScopeWhileActualProofAdvances() {
        val original = inventory()
        val restored = Json.parseToJsonElement(original.toString()).jsonObject
        GitHubRemainingWork.validate(restored, contract())
        val newer = qualified(setOf(0, 1))
        val result = project(restored, newer)
        assertEquals(original, restored)
        assertEquals(JsonPrimitive(2), result["verified_count"])
        assertEquals(JsonArray(listOf(JsonPrimitive(GitHubRequestCompletion.id(requirements.last())))), result["remaining_ids"])
        assertEquals(JsonPrimitive(false), result["task_completion_verified"])
    }

    @Test fun wholeTaskCompletionAndOperationFencesRemainIndependentOfCriterionCounts() {
        val frozen = inventory()
        val complete = qualified(setOf(0, 1, 2), complete = true)
        assertEquals(JsonPrimitive(true), project(frozen, complete, execution = execution(complete = true))["task_completion_verified"])
        assertEquals(JsonPrimitive(false), project(frozen, qualified(setOf(0, 1, 2)), execution = execution(complete = true))["task_completion_verified"])
        assertEquals(JsonPrimitive(false), project(frozen, complete)["task_completion_verified"])
        for ((ledger, status) in listOf(execution(unknown = 1) to "RECONCILE_REMOTE_OUTCOME", execution(approval = true) to "WAITING_FOR_APPROVAL", JsonObject(emptyMap()) to "EXECUTION_STATE_UNAVAILABLE")) {
            val result = project(frozen, complete, execution = ledger)
            assertEquals(JsonPrimitive(status), result["status"])
            assertEquals(JsonPrimitive(false), result["bound_requirements_verified"])
            assertEquals(JsonPrimitive(false), result["task_completion_verified"])
            assertEquals(JsonPrimitive(false), result["execution_authority"])
        }
    }

    @Test fun unresolvedLatestPullSourceCannotBorrowTheCapturedWorkspaceRevision() {
        val changed = JsonObject(context + ("latest_pull_source" to JsonNull))
        val result = project(report = qualified(setOf(0, 1, 2)), source = changed)
        assertEquals(JsonPrimitive("RESOLVE_ACCEPTED_SOURCE"), result["status"])
        assertEquals(JsonPrimitive(false), result["task_completion_verified"])
    }

    @Test fun changedTaskCriteriaOrInventoryCannotReplaceTheAcceptedBoundary() {
        val frozen = inventory()
        val changed = listOf(
            JsonObject(contract() + ("binding" to JsonPrimitive("other-task"))),
            JsonObject(contract() + ("repository" to JsonPrimitive("owner/other"))),
            JsonObject(contract() + ("accepted_head_sha" to JsonPrimitive("c".repeat(40)))),
            contract(requirements + "Publish an unrelated release")
        )
        for (accepted in changed) assertTrue(runCatching { GitHubRemainingWork.validate(frozen, accepted) }.isFailure)
        assertTrue(runCatching { GitHubRemainingWork.validate(JsonObject(frozen + ("initial_remaining_ids" to JsonArray(emptyList()))), contract()) }.isFailure)
        assertTrue(runCatching { inventory(accepted = JsonObject(emptyMap())) }.isFailure)
        assertTrue(runCatching { GitHubRemainingWork.freeze(contract(), null, receipts, context, now, 1, "fix everything", 2) }.isFailure)
    }

    @Test fun fourHundredRequirementsRemainDurableWhilePromptPreviewDisclosesItsLimit() {
        val requested = (1..400).map { "Implement accepted requirement $it" }
        val accepted = contract(requested)
        val frozen = inventory(null, accepted)
        val progress = GitHubRemainingWork.project(frozen, accepted, null, emptyMap(), context, now, 1, execution())
        val preview = GitHubRemainingWork.preview(progress)
        assertEquals(400, frozen.getValue("criteria").jsonArray.size)
        assertEquals(400, frozen.getValue("initial_remaining_ids").jsonArray.size)
        assertEquals(400, progress.getValue("requirements").jsonArray.size)
        assertEquals(JsonPrimitive(400), preview["required_count"])
        assertEquals(32, preview.getValue("requirements").jsonArray.size)
        assertEquals(JsonPrimitive(368), preview["omitted_requirement_count"])
        assertEquals(JsonPrimitive(false), preview["preview_complete"])
        assertTrue(runCatching { inventory(null, contract((1..4097).map { "Accepted criterion $it" })) }.isFailure)
    }
}
