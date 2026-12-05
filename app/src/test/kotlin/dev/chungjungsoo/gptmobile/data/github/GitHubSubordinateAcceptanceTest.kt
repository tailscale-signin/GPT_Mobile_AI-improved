package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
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

class GitHubSubordinateAcceptanceTest {
    private val request = "Examine correctness bugs, offer solutions and update the intelligence system"
    private val head = "a".repeat(40)
    private val previous = "b".repeat(40)
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    private fun criterion(task: String = request) = GitHubAcceptanceContract.criteria(task, listOf(task)).single()
    private fun receipt(tool: String, arguments: JsonObject, result: JsonObject, sha: String = head) = buildJsonObject {
        put("tool", tool)
        put("arguments", arguments)
        put("result", result)
        put("trusted", true)
        put("success", true)
        put("verification_eligible", true)
        put("dispatched", true)
        put("repository", "owner/repo")
        put("binding", "accepted-task")
        put("source_head_sha", sha)
    }

    private fun source(sha: String = head) = receipt(
        "github_read",
        json("""{"commit_sha":"$sha","ranges":[{"path":"app.kt","start_line":1,"end_line":2}]}"""),
        json("""{"commit_sha":"$sha","items":[{"path":"app.kt","sha":"${"d".repeat(40)}","expected_blob_sha":"${"d".repeat(40)}","commit_sha":"$sha","start_line":1,"end_line":2,"total_lines":2,"content":"fun repaired() = true\n","range_complete":true}]}"""),
        sha
    )

    private fun publication(sha: String = head) = receipt(
        "github_write",
        json("""{"action":"commit","branch":"feature/repair","expected_head_sha":"$previous"}"""),
        json("""{"sha":"$sha","committed":true,"branch":"feature/repair","remote_state_verified":true,"receipt_verified":true}"""),
        sha
    )

    private fun tests(sha: String = head, attempt: Int = 1, conclusion: String = "success") = receipt(
        "github_ci",
        json("""{"action":"jobs","run_id":42,"page":1}"""),
        json("""{"head_sha":"$sha","run_id":42,"run_attempt":$attempt,"page":1,"has_more":false,"total_count":1,"jobs":[{"id":7,"name":"Behavior tests","status":"completed","conclusion":"$conclusion"}]}"""),
        sha
    )

    private fun acceptance() = json("""{"implementation_receipts":["change"],"test_receipts":["tests"]}""")
    private fun proof(receipts: Map<String, JsonObject>, task: String = request, sourceBinding: JsonObject? = null) = GitHubCriterionAcceptance.subordinateProof(criterion(task), acceptance(), receipts.keys, receipts, 1000, sourceBinding)
    private fun work(proof: JsonArray) = buildJsonObject {
        put("id", criterion().id)
        put("criterion_contract", criterion().json())
        put("proof_obligations", proof)
        put("acceptance_mismatch", "SUBORDINATE_PROOF_REQUIRED")
    }

    @Test fun mixedIntentKeepsItsOriginalCriterionWhileExposingStableProofSteps() {
        val criterion = criterion()
        assertEquals(request, criterion.text)
        assertEquals(GitHubRequestCompletion.id(request), criterion.id)
        assertEquals(request, request.substring(requireNotNull(criterion.sourceStart), requireNotNull(criterion.sourceEnd)))
        assertEquals(listOf("DIAGNOSIS", "REPORT", "CHANGE", "VALIDATION"), criterion.proofObligations.map { it.phase })
        assertTrue(criterion.proofObligations.all { it.parentId == criterion.id && it.json()["execution_authority"] == JsonPrimitive(false) })
        assertEquals(criterion, criterion())
        val contract = buildJsonObject {
            put("requested_actions", request)
            put("request_digest", GitHubEvidenceBook.digest(request))
            put("acceptance_criteria", JsonArray(listOf(JsonPrimitive(request))))
            put("tool_call_limit", 48)
            put("deadline_at_ms", 12345)
            put("binding", "accepted-task")
        }
        val restored = GitHubAcceptanceContract.refineRetained(contract)
        assertEquals(contract, JsonObject(restored - "acceptance_contract"))
        assertEquals(restored, GitHubAcceptanceContract.refineRetained(restored))
    }

    @Test fun issueInventoryCannotProveDiagnosisOrAnImplementation() {
        val inventory = receipt("github_issue", json("""{"action":"list"}"""), json("""{"items":[],"complete":true,"has_more":false}"""))
        val proof = proof(mapOf("inventory" to inventory))
        assertTrue(proof.none { it.jsonObject["acceptance_state"] == JsonPrimitive("PASS") })
        assertEquals(listOf("github_search", "github_read"), GitHubAcceptanceWork.step(work(proof))?.tools)
        assertTrue(GitHubAcceptanceWork.recoverableProofGap(work(proof)))
    }

    @Test fun proofPlanningMovesFromDiagnosisToChangeToExactRevisionValidation() {
        val diagnosed = proof(mapOf("source" to source()))
        assertEquals(JsonPrimitive("PASS"), diagnosed[0].jsonObject["acceptance_state"])
        assertEquals(JsonPrimitive("NOT_TESTED"), diagnosed[2].jsonObject["acceptance_state"])
        assertEquals(listOf("github_context", "github_read", "github_ci"), GitHubAcceptanceWork.step(work(diagnosed))?.tools)
        val implemented = proof(mapOf("source" to source(), "change" to publication()))
        assertEquals(JsonPrimitive("PASS"), implemented[2].jsonObject["acceptance_state"])
        assertEquals(JsonPrimitive("NOT_TESTED"), implemented[3].jsonObject["acceptance_state"])
        assertEquals(listOf("github_ci"), GitHubAcceptanceWork.step(work(implemented))?.tools)
        val complete = proof(mapOf("source" to source(), "change" to publication(), "tests" to tests()))
        assertTrue(complete.all { it.jsonObject["acceptance_state"] == JsonPrimitive("PASS") })
    }

    @Test fun theExistingCompletionEvaluatorRequiresEverySubordinateProof() {
        val claim = json("""{"kind":"fact","status":"VERIFIED","receipt_id":"source"}""")
        val answer = buildJsonObject { put("acceptance", buildJsonObject { put(criterion().id, acceptance()) }) }
        val rows = linkedMapOf("source" to source(), "change" to publication())
        val partial = GitHubRequestCompletion.evaluate(request, listOf(claim), answer, rows, 1000)
        assertEquals(JsonPrimitive(false), partial["completion_verified"])
        assertEquals(JsonPrimitive("SUBORDINATE_PROOF_REQUIRED"), partial.getValue("requirements").jsonArray.single().jsonObject["acceptance_mismatch"])
        rows["tests"] = tests()
        val complete = GitHubRequestCompletion.evaluate(request, listOf(claim), answer, rows, 1000)
        assertEquals(JsonPrimitive(true), complete["completion_verified"])
        rows["newer-attempt"] = tests(attempt = 2, conclusion = "failure")
        assertEquals(JsonPrimitive(false), GitHubRequestCompletion.evaluate(request, listOf(claim), answer, rows, 1000)["completion_verified"])
    }

    @Test fun conditionsAndClosureRemainUnresolvedUntilTheirOwnProofExists() {
        val task = "Examine correctness bugs and implement the fix only if the diagnosis confirms it is needed"
        val receipts = mapOf("source" to source(), "change" to publication(), "tests" to tests())
        val proof = proof(receipts, task)
        assertEquals(listOf("DIAGNOSIS", "CONDITIONAL_RESOLUTION", "CHANGE", "VALIDATION"), criterion(task).proofObligations.map { it.phase })
        assertEquals(JsonPrimitive("PASS"), proof[0].jsonObject["acceptance_state"])
        assertEquals(JsonPrimitive("NOT_TESTED"), proof[1].jsonObject["acceptance_state"])
        assertEquals(JsonPrimitive("BLOCKED"), proof[2].jsonObject["acceptance_state"])
        assertTrue(requireNotNull(GitHubAcceptanceWork.step(work(proof))).action.contains("original condition"))
        val closure = "Examine correctness bugs and close issue #12 only after its fix passes validation"
        assertTrue(GitHubRequestCompletion.requestsExecution(closure))
        assertTrue(criterion(closure).proofObligations.any { it.phase == "CONDITIONAL_RESOLUTION" })
        assertTrue(proof(receipts, closure).any { it.jsonObject["acceptance_state"] != JsonPrimitive("PASS") })
        assertFalse(GitHubRequestCompletion.requestsExecution("Examine bugs and offer solutions. Do not close issues or publish changes."))
        assertTrue(criterion("Explain this example: `implement the fix and close the issue`").proofObligations.isEmpty())
    }

    @Test fun changedPrRevisionsInvalidateSourceChangeAndTestProofTogether() {
        val selected = json("""{"repository":"owner/repo","binding":"accepted-task","head_sha":"$head","base_sha":"$previous"}""")
        val receipts = mapOf("source" to source(previous), "change" to publication(previous), "tests" to tests(previous))
        assertEquals(JsonPrimitive("NOT_TESTED"), proof(receipts, sourceBinding = selected).first().jsonObject["acceptance_state"])
        assertEquals(GitHubAcceptanceLedger.State.BLOCKED, GitHubRequestCompletion.engineeringAcceptance(acceptance(), receipts, "owner/repo", expectedHeadSha = head).state)
        assertFalse(proof(receipts, sourceBinding = selected).any { it.jsonObject["acceptance_state"] == JsonPrimitive("PASS") })
    }
}
