package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubChecklistProgressEvidenceTest {
    private val sha = "a".repeat(40)
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    private val source = json("""{"receipt_id":"source","binding":"task","repository":"o/r","trusted":true,"success":true,"tool":"github_context","arguments":{"action":"status"},"result":{"branch":"main","commit_sha":"$sha"}}""")
    private fun graph(position: Int, timestamp: Int = 0) = json("""{"receipt_id":"graph-$position-$timestamp","call_id":"call-$position-$timestamp","binding":"task","repository":"o/r","trusted":true,"success":true,"tool":"repository_graph","arguments":{"action":"index"},"execution":{"schema":"gptmobile.repository-graph.v1","call_id":"call-$position-$timestamp","action":"index","phase":"COMPLETED","map_source":"phone","repository_scope":"o/r","scope_hash":"${"b".repeat(64)}","source_head_sha":"$sha"},"result":{"graph":{"repository":"o/r","commit_sha":"$sha","tree_sha":"${"d".repeat(40)}"},"prepared_through":$position,"total_paths":100,"index_cursor":"phone-index:${"c".repeat(32)}:$position","has_more":true,"observed_at_ms":$timestamp}}""")
    private fun snapshot(vararg rows: JsonObject) = GitHubChecklistProgressEvidence.snapshot(mapOf("source" to source) + rows.associateBy { it.getValue("receipt_id").toString() }, emptyList())

    @Test fun conformanceProgressRequiresBoundUniqueTerminalExecutionEvidence() {
        val digest = GitHubEvidenceBook.digest("test all tools read only")
        val operation = json("""{"id":"github_context:status","required":true,"status":"PASSED","acceptance_state":"PASS","successful_receipt_ids":["source"]}""")
        val proof = json("""{"operation":"github_context:status","required":true,"terminal":true,"status":"PASSED","execution_observed":true,"qualifying_receipt_ids":["source"]}""")
        val report = json("""{"schema":"github.capability-conformance-report.v1","revision_state":{"qualification_eligible":true},"completion_verified":true}""")
        val checkpoint = json("""{"request_digest":"$digest","acceptance_ledger":{"request_digest":"$digest"},"requirements":[{"required":true,"acceptance_state":"PASS"}]}""")
        fun withProof(proofs: List<JsonObject>) = JsonObject(
            checkpoint + mapOf(
                "capabilities" to JsonArray(listOf(operation)),
                "conformance_report" to JsonObject(report + ("per_operation_results" to JsonArray(proofs)))
            )
        )

        val valid = withProof(listOf(proof))
        assertTrue(GitHubTestChecklist.progressSummary(valid, null).contains("Checks: 1/1 verified"))
        assertTrue(GitHubTestChecklist.progressSummary(valid, null).contains("All requested criteria are verified"))
        val invalidatedRevision = JsonObject(
            valid.getValue("conformance_report").jsonObject +
                ("revision_state" to json("""{"state":"INVALIDATED","qualification_eligible":false}"""))
        )
        val invalid = listOf(
            withProof(emptyList()),
            withProof(listOf(proof, proof)),
            withProof(listOf(JsonObject(proof - "terminal"))),
            withProof(listOf(JsonObject(proof + ("execution_observed" to JsonPrimitive(false))))),
            withProof(listOf(JsonObject(proof + ("qualifying_receipt_ids" to JsonArray(listOf(JsonPrimitive("foreign"))))))),
            JsonObject(valid - "request_digest"),
            JsonObject(valid + ("request_digest" to JsonPrimitive("b".repeat(64)))),
            JsonObject(valid + ("conformance_report" to JsonPrimitive("malformed"))),
            JsonObject(valid + ("conformance_report" to invalidatedRevision))
        )
        invalid.forEach { entry ->
            val summary = GitHubTestChecklist.progressSummary(entry, null)
            assertTrue(summary, summary.contains("Checks: 0/1 verified"))
            assertFalse(summary, summary.contains("All requested criteria are verified"))
        }
        assertTrue(GitHubTestChecklist.progressSummary(JsonObject(valid - "conformance_report"), null).contains("Checks: 1/1 verified"))
    }

    @Test fun advancedGraphPreparationChangesDurableProgressButReplaysAndEvictionDoNot() {
        val initial = snapshot(graph(1))
        val advanced = snapshot(graph(1), graph(2))
        assertNotEquals(initial, advanced)
        assertEquals(advanced, snapshot(graph(1), graph(2), graph(2, 9999)))
        assertEquals(advanced, snapshot(graph(1), graph(2), graph(1, 10000)))
        assertEquals(advanced, snapshot(json(graph(1).toString()), json(graph(2).toString())))
    }

    @Test fun cursorOnlyUnknownAndObsoleteGraphObservationsCannotAdvanceTheDurableDigest() {
        val initial = graph(1)
        val body = initial.getValue("result").jsonObject
        val execution = initial.getValue("execution").jsonObject
        val invalid = listOf(
            JsonObject(initial + ("result" to JsonObject(body + ("index_cursor" to JsonPrimitive("phone-index:${"c".repeat(32)}:99"))))),
            JsonObject(initial + ("result" to JsonObject(body + ("source_current" to JsonPrimitive(false))))),
            JsonObject(initial + ("execution" to JsonObject(execution + ("index_outcome_unknown" to JsonPrimitive(true))))),
            JsonObject(initial + ("execution" to JsonObject(execution + ("repository_scope" to JsonPrimitive("o/foreign"))))),
            JsonObject(initial + ("execution" to JsonObject(execution + ("call_id" to JsonPrimitive("other-call")))))
        )
        invalid.forEach { assertEquals(snapshot(), snapshot(it)) }
    }

    @Test fun newInputsChangeProgressWhileRefreshedReceiptIdsDoNot() {
        val call = ProviderEvent.ToolCall("read", "github_issue", json("""{"action":"context","issue_number":42}"""))
        fun issue(id: String) = json("""{"receipt_id":"$id","binding":"task","repository":"o/r","trusted":true,"success":true,"tool":"github_issue","arguments":{"action":"list"},"result":{"issues":[{"number":42}]}}""")
        fun inputs(records: Map<String, JsonObject>) = GitHubChecklistProgressEvidence.snapshot(mapOf("source" to source) + records, listOf(call))
        assertNotEquals(inputs(emptyMap()), inputs(mapOf("issue" to issue("first"))))
        assertEquals(inputs(mapOf("issue" to issue("first"))), inputs(mapOf("issue" to issue("refreshed"))))
    }

    @Test fun reorderingKnownInventoryCannotResetTheChecklistStagnationCounter() {
        val task = "Test all GitHub tools ${GitHubChecklistScope.BOUNDED_SCOPE}\n${GitHubIntegrationTestMode.READ_ONLY.marker}"
        val tools = listOf(AgentToolDefinition("github_issue", "Read issue context", json("""{"type":"object","properties":{"action":{"const":"context"},"issue_number":{"type":"integer"},"verify_live":{"type":"boolean"}},"required":["action","issue_number"]}""")))
        fun inventory(numbers: List<Int>) = json("""{"receipt_id":"issues","binding":"task","repository":"o/r","trusted":true,"success":true,"tool":"github_issue","arguments":{"action":"list"},"result":{"complete":true,"issues":[${numbers.joinToString { "{\"number\":$it}" }}]}}""")
        val before = mapOf("source" to source, "issues" to inventory(listOf(42, 43)))
        val after = before + ("issues" to inventory(listOf(43, 42)))
        assertEquals(JsonPrimitive(42), GitHubSelfTestReads.available(tools, before.values.toList(), task).first().arguments["issue_number"])
        assertEquals(JsonPrimitive(43), GitHubSelfTestReads.available(tools, after.values.toList(), task).first().arguments["issue_number"])
        assertEquals(GitHubTestChecklist.progressDigest(task, before, tools), GitHubTestChecklist.progressDigest(task, after, tools))
    }
}
