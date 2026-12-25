package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubProofObligationsTest {
    private val head = "b".repeat(40)
    private val base = "a".repeat(40)
    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject
    private fun receipt(name: String, sha: String, arguments: JsonObject, result: JsonObject, headObservation: Boolean = false) = buildJsonObject {
        put("binding", "task")
        put("repository", "owner/repo")
        put("branch", "feature")
        put("tool", name)
        put("trusted", true)
        put("success", true)
        put("verification_eligible", true)
        put("repository_role", "WRITE_DESTINATION")
        put("source_head_sha", sha)
        put("head_observation", headObservation)
        put("arguments", arguments)
        put("result", result)
    }
    private fun run(status: String = "in_progress") = receipt("github_ci", head, json("""{"action":"run","run_id":42,"expected_head_sha":"$head"}"""), json("""{"id":42,"head_sha":"$head","status":"$status"}"""))
    private fun source() = receipt("github_read", base, json("""{"commit_sha":"$base","ranges":[{"path":"src/Parser.kt","start_line":1,"end_line":64}]}"""), json("""{"commit_sha":"$base","items":[]}"""))
    private fun observedHead(sha: String) = receipt("github_context", sha, json("""{"action":"status","ref":"feature"}"""), json("""{"commit_sha":"$sha"}"""), headObservation = true)
    private fun onMain(value: JsonObject) = JsonObject(value + ("branch" to JsonPrimitive("main")))
    private fun pullContext() = onMain(receipt("github_pr", head, json("""{"action":"context","pull_number":12,"verify_live":true}"""), json("""{"pull_request":{"number":12,"head":{"sha":"$head","ref":"feature","repo":{"full_name":"owner/repo"}},"base":{"sha":"$base","ref":"main","repo":{"full_name":"owner/repo"}}}}""")))
    private fun sourceBinding() = json("""{"schema":"github.task-source-binding.v1","selector":"LATEST_OPEN_PR","binding":"task","repository":"owner/repo","tool_connection":"","branch":"feature","head_sha":"$head","base_sha":"$base","pull_number":12,"head_observation_receipt_id":"pr-head","authorization_source":"CURRENT_ACCEPTED_TASK_AND_DISPATCH_POLICY","changes_saved_workspace":false}""")

    @Test fun comparisonBaseSourceCannotRetirePendingCiAtTheAcceptedHead() {
        val records = linkedMapOf("head" to observedHead(head), "pending" to run(), "base-source" to source())
        assertTrue(GitHubProofObligations.observed(records))
        // Missing head observations retain uncertainty; a source read supplies no transition authority.
        assertTrue(GitHubProofObligations.observed(records - "head"))
        assertFalse(GitHubProofObligations.observed(mapOf("base-source" to source())))
    }

    @Test fun matchingTerminalRunOrNativeCurrentHeadTransitionRetiresTheOldPendingRun() {
        val records = linkedMapOf("head" to observedHead(head), "pending" to run(), "base-source" to source())
        assertFalse(GitHubProofObligations.observed(records + ("terminal" to run("completed"))))
        assertFalse(GitHubProofObligations.observed(records + ("new-head" to observedHead("c".repeat(40)))))
        val publication = receipt("github_commit", "c".repeat(40), json("""{"action":"commit_staged_patch"}"""), json("""{"sha":"${"c".repeat(40)}","remote_state_verified":true}"""), headObservation = true)
        // Publication retires the older CI head but creates its own readback obligation.
        assertTrue(GitHubProofObligations.observed(records + ("published" to publication)))
    }

    @Test fun foreignBranchesCachedHeadsAndInvalidObservationsCannotCancelAPendingReserve() {
        val records = linkedMapOf("head" to observedHead(head), "pending" to run())
        val later = observedHead("c".repeat(40))
        for (change in listOf(
            "branch" to JsonPrimitive("other-feature"), "binding" to JsonPrimitive("other-task"),
            "repository" to JsonPrimitive("other/repo"), "shared_result" to JsonPrimitive(true),
            "source_observation_receipt_id" to JsonPrimitive("cached-head"), "trusted" to JsonPrimitive(false),
            "verification_eligible" to JsonPrimitive(false), "repository_role" to JsonPrimitive("READ_SOURCE"),
            "success" to JsonPrimitive(false), "head_observation" to JsonPrimitive(false)
        )) {
            assertTrue("change=$change", GitHubProofObligations.observed(records + ("unrelated" to JsonObject(later + change))))
        }
    }

    @Test fun selectedPullHeadKeepsItsReserveAcrossTheOlderWorkspaceAndBaseSourceObservations() {
        val records = linkedMapOf("main-head" to onMain(observedHead(base)), "pr-head" to pullContext(), "pending" to onMain(run()), "base-source" to onMain(source()))
        assertTrue(GitHubProofObligations.observed(records, sourceBinding()))
        // A newer main observation is still not a transition on this PR branch.
        assertTrue(GitHubProofObligations.observed(records + ("new-main" to onMain(observedHead("c".repeat(40)))), sourceBinding()))
        assertFalse(GitHubProofObligations.observed(records + ("terminal" to onMain(run("completed"))), sourceBinding()))
        // A native observation of the selected PR branch after the binding's
        // actual metadata anchor can retire the old revision's pending checks.
        assertFalse(GitHubProofObligations.observed(records + ("new-feature" to observedHead("c".repeat(40))), sourceBinding()))
        assertTrue(GitHubProofObligations.observed(linkedMapOf("older-feature" to observedHead("c".repeat(40))) + records, sourceBinding()))
    }

    @Test fun aSourceHintCannotInventAnAnchorOrBorrowAnotherTasksBranch() {
        val records = linkedMapOf("main-head" to onMain(observedHead(base)), "pr-head" to pullContext(), "pending" to onMain(run()))
        // Without a native selected-PR binding, this fixture's only accepted
        // branch observation remains main at A; an arbitrary hint cannot move it.
        assertFalse(GitHubProofObligations.observed(records))
        for (change in listOf(
            "schema" to JsonPrimitive("model.hint"), "selector" to JsonPrimitive("UNRESOLVED"),
            "head_observation_receipt_id" to JsonPrimitive("missing"), "head_sha" to JsonPrimitive("c".repeat(40)),
            "binding" to JsonPrimitive("other-task"), "repository" to JsonPrimitive("other/repo"),
            "tool_connection" to JsonPrimitive("other"), "branch" to JsonPrimitive("other-feature"),
            "authorization_source" to JsonPrimitive("MODEL_OUTPUT"), "changes_saved_workspace" to JsonPrimitive(true)
        )) {
            assertFalse("change=$change", GitHubProofObligations.observed(records, JsonObject(sourceBinding() + change)))
        }
        for (change in listOf(
            "trusted" to JsonPrimitive(false),
            "verification_eligible" to JsonPrimitive(false),
            "success" to JsonPrimitive(false),
            "shared_result" to JsonPrimitive(true),
            "source_observation_receipt_id" to JsonPrimitive("cached"),
            "repository_role" to JsonPrimitive("READ_SOURCE")
        )) {
            assertFalse("anchor change=$change", GitHubProofObligations.observed(records + ("pr-head" to JsonObject(pullContext() + change)), sourceBinding()))
        }
    }
}
