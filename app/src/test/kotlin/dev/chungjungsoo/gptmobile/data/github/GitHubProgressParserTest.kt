package dev.chungjungsoo.gptmobile.data.github

import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubProgressParserTest {
    private val head = "1".repeat(40)
    private val otherHead = "2".repeat(40)

    @Test
    fun implementationEvidenceAndQualificationRemainDistinct() {
        val result = GitHubProgressParser.architecture(ledger())
        assertEquals(3, result.total)
        assertEquals(1, result.identified)
        assertEquals(1, result.partial)
        assertEquals(1, result.missing)
        assertEquals(2, result.hostEvidenceCount)
        assertEquals(1, result.sourceBoundRecords)
        assertEquals(1, result.receiptRecords)
        assertEquals(2, result.evidenceLinked)
        assertEquals(1, result.qualificationPassed)
        assertEquals(2, result.qualificationTotal)
        assertEquals("Host scope only", result.requirements.first().scope)
        assertEquals("Linux host", result.scenarios.first().receipt?.environment)
    }

    @Test
    fun rejectsUnknownStatusesDuplicateIdsAndDanglingEvidence() {
        assertThrows(IllegalArgumentException::class.java) { GitHubProgressParser.architecture(ledger().replace("PARTIAL", "MAYBE_COMPLETE")) }
        assertThrows(IllegalArgumentException::class.java) { GitHubProgressParser.architecture(ledger().replace("A03", "A02")) }
        assertThrows(IllegalArgumentException::class.java) { GitHubProgressParser.architecture(ledger().replace("[\"e2\"]", "[\"absent\"]")) }
    }

    @Test
    fun aPassingScenarioNeedsBoundReceiptMetadata() {
        assertThrows(IllegalArgumentException::class.java) { GitHubProgressParser.architecture(ledger().replace("NOT_QUALIFIED", "PASSED")) }
        assertThrows(IllegalArgumentException::class.java) {
            GitHubProgressParser.architecture(ledger().replace("docs/qualification/pass.json", "../outside.json"))
        }
    }

    @Test
    fun malformedAndOversizedDocumentsFailWithoutProducingPercentages() {
        assertThrows(RuntimeException::class.java) { GitHubProgressParser.architecture("{broken") }
        assertThrows(RuntimeException::class.java) { GitHubProgressParser.architecture("{}") }
        assertThrows(IllegalArgumentException::class.java) { GitHubProgressParser.architecture(" ".repeat(4 * 1024 * 1024 + 1)) }
        assertThrows(IllegalArgumentException::class.java) { GitHubProgressParser.architecture("é".repeat(2 * 1024 * 1024 + 1)) }
        assertThrows(IllegalArgumentException::class.java) { GitHubProgressParser.architecture("[".repeat(65) + "0" + "]".repeat(65)) }
        val escapedBrackets = ledger().replace("Host scope only", "A quoted path contains [".repeat(100))
        assertEquals(3, GitHubProgressParser.architecture(escapedBrackets).total)
    }

    @Test
    fun ciUsesLatestRunAndAttemptPerWorkflowEventAndBranchAtExactHead() {
        val rows = listOf(
            run(1, 10, "completed", "success"),
            run(2, 10, "completed", "failure"),
            run(3, 10, "queued", event = "pull_request"),
            run(4, 11, "in_progress"),
            run(5, 12, "completed", "success", revision = otherHead),
            JsonObject(run(6, 13, "completed", "success") + ("parent_id" to JsonPrimitive("4"))),
            run(4, 11, "completed", "success", attempt = 2)
        )
        val result = GitHubProgressParser.ci(rows, head, complete = true, expectedTotal = 4)
        assertTrue(result.complete)
        assertEquals(3, result.total)
        assertEquals(4, result.loadedRunCount)
        assertEquals(1, result.passed)
        assertEquals(1, result.failed)
        assertEquals(1, result.queued)
        assertEquals(0, result.running)
        assertEquals(2, result.workflows.single { it.id == "4" }.attempt)
        assertTrue(result.workflows.all { it.headSha == head })
    }

    @Test
    fun ciPreservesIncompleteUnknownSkippedAndCancelledOutcomes() {
        val rows = listOf(
            run(1, 10, "completed", "skipped"),
            run(2, 11, "completed", "cancelled"),
            run(3, 12, "completed"),
            run(4, 13, "waiting")
        )
        val result = GitHubProgressParser.ci(rows, head, complete = true, expectedTotal = 5)
        assertFalse(result.complete)
        assertEquals(0, result.passed)
        assertEquals(1, result.skipped)
        assertEquals(1, result.cancelled)
        assertEquals(1, result.unknown)
        assertEquals(1, result.pending)
        val empty = GitHubProgressParser.ci(emptyList(), head, complete = true)
        assertEquals(0, empty.total)
        assertEquals(0, empty.passed)
    }

    @Test
    fun ciMissingIdentityCannotMakeItsInventoryComplete() {
        val broken = JsonObject(run(1, 10, "completed", "success") - "id")
        val result = GitHubProgressParser.ci(listOf(broken), head, complete = true)
        assertFalse(result.complete)
        assertEquals(0, result.passed)
        val ungrouped = GitHubProgressParser.ci(listOf(JsonObject(run(1, 10, "completed", "success") - "workflow_id")), head, complete = true)
        assertFalse(ungrouped.complete)
        assertEquals(1, ungrouped.total)
    }

    @Test
    fun pullRequestKeepsUnknownMergeabilityAndMissingCounts() {
        val result = GitHubProgressParser.pullRequest(
            json(
                """{"number":12,"title":"A change","state":"open","draft":true,"mergeable":null,"head":{"sha":"$head","ref":"feature","repo":{"full_name":"owner/repo"}},"changed_files":-1}"""
            )
        )
        assertTrue(result.draft == true)
        assertNull(result.mergeable)
        assertNull(result.merged)
        assertNull(result.commits)
        assertNull(result.changedFiles)
    }

    @Test
    fun qualificationUsesMeasuredTimingAndRetainsCoverageLimits() {
        val result = requireNotNull(GitHubProgressParser.qualification(indexReceipt(), receipt()))
        assertEquals(head, result.sourceRevision)
        assertEquals("Linux live HTTP", result.environment)
        assertEquals("24.76", result.metrics.single { it.label == "Incremental indexing speedup" }.value)
        assertEquals("232.57", result.metrics.single { it.label == "Cold indexing" }.value)
        assertEquals("10019", result.metrics.single { it.label == "Repository files processed" }.value)
        assertTrue(result.limitations.any { "227" in it })
        assertTrue(result.limitations.any { "unsupported" in it })
        assertTrue(result.limitations.any { "coverage" in it })
        assertThrows(IllegalArgumentException::class.java) {
            GitHubProgressParser.qualification(indexReceipt(), receipt().copy(revision = otherHead))
        }
    }

    @Test
    fun zeroNegativeAndNonfiniteDurationsNeverManufactureSpeedup() {
        for (duration in listOf("0", "-1", "1e309")) {
            val result = requireNotNull(GitHubProgressParser.qualification(indexReceipt().replace("9391.12", duration), receipt()))
            assertFalse(result.metrics.any { it.label == "Incremental indexing speedup" })
        }
    }

    @Test
    fun changedFileInventoryRetainsExactCoverageAndDuration() {
        val text = """{"source_revision":"$head","scenario":"Inspect thousands of changed files","environment":"Linux","end_to_end_status":"PASSED","coverage":{"expected":5304,"observed_unique":5304,"complete":true,"missing":0},"elapsed_seconds":39.739}"""
        val result = requireNotNull(GitHubProgressParser.qualification(text, receipt()))
        assertEquals("5304/5304", result.metrics.single { it.label == "Changed-file inventory verified" }.value)
        assertEquals("39.74", result.metrics.single { it.label == "Inventory inspection time" }.value)
        assertThrows(IllegalArgumentException::class.java) {
            GitHubProgressParser.qualification(text.replace("\"observed_unique\":5304", "\"observed_unique\":5303"), receipt())
        }
    }

    @Test
    fun commitHighlightsUseSourceMessagesAndDeduplicateHashes() {
        val first = json("""{"sha":"$head","commit":{"message":"Fix readback\n\nDetailed evidence"},"html_url":"https://github.com/owner/repo/commit/$head"}""")
        val result = GitHubProgressParser.commits(listOf(first, first))
        assertEquals(1, result.size)
        assertEquals("Fix readback", result.single().title)
        assertEquals(head, result.single().sha)
    }

    @Test
    fun actualRepositoryLedgerAndCurrentQualificationReceiptsDecodeTogether() {
        val root = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .firstOrNull { File(it, GitHubProgressParser.LEDGER_PATH).isFile }
        assertNotNull("Run this repository integration test from within the source checkout", root)
        val ledger = File(root, GitHubProgressParser.LEDGER_PATH)
        val result = GitHubProgressParser.architecture(ledger.readText(Charsets.UTF_8))
        assertEquals(400, result.total)
        assertEquals(40, result.categories.size)
        assertEquals(18, result.qualificationTotal)
        assertEquals(result.total, result.identified + result.partial + result.missing)
        var performanceReceipts = 0
        for (scenario in result.scenarios) {
            val receipt = scenario.receipt ?: continue
            val raw = File(root, receipt.path).readBytes()
            val actual = MessageDigest.getInstance("SHA-256").digest(raw).joinToString("") { "%02x".format(it) }
            assertEquals("Receipt file must match the ledger before interpretation", receipt.sha256, actual)
            val benchmark = GitHubProgressParser.qualification(raw.toString(Charsets.UTF_8), receipt)
            if (benchmark != null) {
                performanceReceipts++
                assertEquals(receipt.revision, benchmark.sourceRevision)
                assertTrue(benchmark.metrics.isNotEmpty())
            }
        }
        assertTrue("Current live indexing and inventory receipts must be visible", performanceReceipts >= 2)
    }

    private fun run(id: Long, workflow: Long, status: String, conclusion: String? = null, revision: String = head, event: String = "push", attempt: Int = 1) = buildJsonObject {
        put("id", id)
        put("workflow_id", workflow)
        put("name", "Workflow $workflow")
        put("head_sha", revision)
        put("head_branch", "feature")
        put("event", event)
        put("status", status)
        put("conclusion", conclusion?.let(::JsonPrimitive) ?: JsonNull)
        put("run_attempt", attempt)
    }

    private fun receipt() = GitHubProgressReceipt("docs/qualification/index.json", head, "a".repeat(64))

    private fun indexReceipt() = """{"source_revision":"$head","scenario":"Index thousands of source files","environment":"Linux live HTTP","end_to_end_status":"PASSED","cold_index":{"metrics":{"index_ms":232570.84}},"incremental_index":{"files":10019,"states":{"partial":227,"unsupported":2},"coverage_complete":false,"metrics":{"index_ms":9391.12,"cache_hits":9995,"parsed_files":24}}}"""

    private fun ledger() = """{
        "generation":"Gateway 20.0 / Intelligence Engine 10.0","baseline_commit":"$head",
        "components":{"engine":{"source":"engine.py","test_suite":"test_engine.py"}},
        "host_evidence":{
            "e1":{"sha256":{"engine.py":"${"a".repeat(64)}"},"execution_receipt":{"path":"docs/receipt.json","sha256":"${"b".repeat(64)}"}},
            "e2":{"sha256":{"../outside.py":"${"a".repeat(64)}"},"execution_receipt":{"path":"../outside.json","sha256":"${"b".repeat(64)}"}}
        },
        "areas":{"A":{"area":"Execution","requirements":[
            {"id":"A01","criterion":"Retain work","component":"engine","status":"IMPLEMENTATION_IDENTIFIED","evidence":["e1"],"implementation_scope":"Host scope only"},
            {"id":"A02","criterion":"Restore work","component":"engine","status":"PARTIAL","evidence":["e2"]},
            {"id":"A03","criterion":"Publish work","component":"engine","status":"NO_IMPLEMENTATION_IDENTIFIED","evidence":[]}
        ]}},
        "mandatory_scenarios":[
            {"scenario":"Restart","requirements":["A01"],"end_to_end_status":"PASSED","end_to_end_receipt":{"path":"docs/qualification/pass.json","revision":"$head","sha256":"${"c".repeat(64)}","environment":"Linux host"}},
            {"scenario":"Android restart","requirements":["A02"],"end_to_end_status":"NOT_QUALIFIED"}
        ]
    }"""

    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject
}
