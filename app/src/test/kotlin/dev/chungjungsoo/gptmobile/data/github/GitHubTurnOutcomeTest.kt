package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentRunTerminalDiagnostics
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.presentation.ui.chat.githubExportVerification
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Uses the verdict fields that build 155 recorded for its status report and its tool self-test. */
class GitHubTurnOutcomeTest {
    private val response = "# Repository status\n\nBranch protection: access denied (HTTP 403)."
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    private operator fun JsonObject.plus(change: Pair<String, String>) = JsonObject(this + mapOf(change.first to Json.parseToJsonElement(change.second)))

    private fun execution(vararg kinds: Pair<String, Int>, unresolved: Int = 0, approvals: String = "[]"): String {
        val counts = mapOf("REMOTE_API_SUCCESS" to 14, "MUTATION_COMPLETED" to 0, "MUTATION_ACCEPTED" to 0, "MUTATION_VERIFIED" to 0, "PROPOSAL_PREPARED" to 0, "PENDING_APPROVAL" to 0, "UNKNOWN_OUTCOME" to 0) + kinds
        return """{"receipt_count":14,"observation_kinds":${counts.entries.joinToString(",", "{", "}") { "\"${it.key}\":${it.value}" }},"pending_approvals":$approvals,"unresolved_remote_outcomes":$unresolved,"requested_task":"INCOMPLETE"}"""
    }

    private fun shared(extra: String) = json(
        """{"binding":"${"a".repeat(64)}","completion_verified":false,"response_delivered":true,"response_sha256":"${GitHubEvidenceBook.digest(response)}","evidence_retention_complete":true,"owned_descendants_settled":true,"execution_ledger":${execution()},$extra}"""
    )

    private val status = shared(
        """"task_kind":"STATUS_HEALTH","task_state":"PARTIAL","task_outcome":"PARTIAL",
        "stop_reason":{"code":"STATUS_OBSERVATION_UNAVAILABLE","pending_continuations":0},
        "acceptance_ledger":{"requirements":[{"required":true,"state":"PASS"},{"required":true,"state":"BLOCKED"}]},
        "status_coverage":[{"item":"Recent commits","observed":true},{"item":"Required-check policy","observed":false,"branch_protection_http_status":403}]"""
    )

    private fun suite(requested: Int = 63, verified: Int = 58, failed: Int = 0, terminal: Boolean = true, changes: String = "NOT_OBSERVED") = shared(
        """"task_kind":"GENERAL","task_state":"BLOCKED","task_outcome":"BLOCKED",
        "acceptance_ledger":{"requirements":[{"required":true,"state":"NOT_TESTED"}]},
        "test_checklist":{"conformance_report":{"catalog_denominator_final":true,"all_requested_capabilities_have_terminal_result":$terminal,"cleanup_status":"NO_OWNED_RESOURCES_OBSERVED","source_changes_made":"$changes",
        "requested_counts":{"PASSED":$verified,"FAILED":$failed,"NOT_AUTHORIZED":1,"BLOCKED_PREREQUISITE":1,"INCONCLUSIVE":0,"PARTIAL":3,"CLEANUP_FAILED":0},
        "verification_summary":{"verified":$verified,"failed":$failed,"not_verified":${requested - verified - failed},"requested":$requested,"cleanup_unverified_count":0}}}"""
    )

    @Test fun oneRefusedReadLeavesAFinishedStatusReportWithOneNamedGap() {
        assertEquals(GitHubTurnOutcome.DONE_WITH_GAPS, GitHubTurnOutcome.of(status))
        assertEquals("Report ready · 1 of 2 checked. I couldn’t read the required-check policy. Merge readiness remains unknown.", GitHubTurnOutcome.notice(status))
    }

    @Test fun aSelfTestWithoutFailuresEndsWithItsUnconfirmedChecks() {
        assertEquals(GitHubTurnOutcome.DONE_WITH_GAPS, GitHubTurnOutcome.of(suite()))
        assertTrue(GitHubTurnOutcome.notice(suite()).startsWith("Report ready · 58 of 63 checks passed. No checks failed. 5 remain unconfirmed."))
        for (other in listOf(suite(failed = 1), suite(terminal = false), suite(changes = "OBSERVED"), suite(verified = 20))) {
            assertEquals(GitHubTurnOutcome.UNFINISHED, GitHubTurnOutcome.of(other))
        }
    }

    @Test fun unfinishedUncertainOrChangingWorkNeverCountsAsDone() {
        val open = listOf(
            status + ("stop_reason" to """{"code":"STATUS_READ_PENDING","pending_continuations":1}"""),
            status + ("stop_reason" to """{"code":"STATUS_OBSERVATION_UNAVAILABLE","pending_continuations":1}"""),
            // A gap without a recorded refusal can be a fault of the app.
            status + ("status_coverage" to """[{"item":"Recent commits","observed":true},{"item":"Recent failures","observed":false}]"""),
            status + ("status_coverage" to """[{"item":"Recent commits","observed":false},{"item":"Required-check policy","observed":false,"branch_protection_http_status":403}]"""),
            status + ("status_coverage" to """[{"item":"Required-check policy","observed":false,"branch_protection_http_status":403}]"""),
            status + ("status_coverage" to """[{"item":"Recent commits","observed":true},{"item":"Required-check policy","observed":false,"branch_protection_http_status":500}]"""),
            status + ("status_coverage" to """[{"item":"Recent commits","observed":true},null,{"item":"Rules","observed":false,"branch_rules_http_status":403}]"""),
            status + ("status_coverage" to """[{"item":"Rules","observed":true},{"item":"Rules","observed":false,"branch_rules_http_status":403}]"""),
            status + ("status_coverage" to """[{"item":"Recent commits","observed":true},{"item":"Rules","observed":"false","branch_rules_http_status":403}]"""),
            status + ("response_delivered" to "false"),
            status + ("evidence_retention_complete" to "false"),
            status + ("verification_internal_error" to "true"),
            status + ("requires_reconciliation" to "true"),
            status + ("execution_ledger" to execution(unresolved = 1)),
            status + ("execution_ledger" to execution("MUTATION_COMPLETED" to 1)),
            status + ("execution_ledger" to execution(approvals = """[{"id":"stage"}]""")),
            status + ("task_kind" to "\"GENERAL\"")
        )
        open.forEach { assertEquals(it.toString(), GitHubTurnOutcome.UNFINISHED, GitHubTurnOutcome.of(it)) }
        assertEquals(GitHubTurnOutcome.DONE, GitHubTurnOutcome.of(status + ("completion_verified" to "true")))
    }

    @Test fun theDurableGateAcceptsTheReportButKeepsItsCounts() {
        val receipt = GitHubRunAcceptance.capture(status, "run", 7, 1, 2)
        fun assess(text: String) = requireNotNull(GitHubRunAcceptance.assess(receipt, "run", 7, 1, 2, text))
        val acceptance = assess(response)
        assertEquals("VERIFIED_WITH_GAPS", acceptance.verification)
        assertEquals(2, acceptance.requiredCriteria)
        assertEquals(1, acceptance.verifiedCriteria)
        GitHubRunAcceptance.requireCompletion(true, true, acceptance)

        val terminal = AgentRunTerminalDiagnostics.from(AgentRunStatus.COMPLETED, null, acceptance)
        assertEquals("VERIFIED_WITH_GAPS", terminal.taskVerification)
        assertEquals("RESPONSE_FLOW_COMPLETED", terminal.reason)
        assertEquals("PARTIAL", AgentRunTerminalDiagnostics.from(AgentRunStatus.PARTIAL, null, acceptance).taskVerification)
        assertTrue(githubExportVerification(receipt, "run", 7, 1, 2, response, true).startsWith("Report ready · 1 of 2"))

        // The state belongs to the text that names the gaps. Another text loses it.
        assertEquals("PARTIAL", assess("Replaced").verification)
        assertThrows(IllegalStateException::class.java) { GitHubRunAcceptance.requireCompletion(true, true, assess("Replaced")) }
        val unfinished = GitHubRunAcceptance.capture(status + ("execution_ledger" to execution("MUTATION_ACCEPTED" to 1)), "run", 7, 1, 2)
        assertEquals(JsonPrimitive("PARTIAL"), unfinished["verification"])
    }
}
