package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubSelfTestGraphTest {
    @Test fun returningToTheSameHeadCannotReviveAnOldIndexCursor() {
        val oldBatch = graph("index", """"has_more":true,"index_cursor":"old-batch"""")
        val other = json(status().toString().replace(sha, "b".repeat(40)))
        val history = listOf(status(), oldBatch, other, status())
        assertTrue(GitHubSelfTestGraph.available(listOf(tool), history).isEmpty())
        assertEquals(json("""{"action":"index"}"""), GitHubSelfTestGraph.available(listOf(tool), history + missing()).single().arguments)
    }

    @Test fun partialPhoneGraphOffersExactBoundedSourceWithoutClaimingCompilerOrTests() {
        val source = AgentToolDefinition("github_read__selected", "Read", json("""{"type":"object","properties":{"action":{"enum":["ranges"]},"owner":{"type":"string"},"repo":{"type":"string"},"commit_sha":{"type":"string"},"ranges":{"type":"array"}},"additionalProperties":false}"""))
        val partial = graph("status", """"has_more":true,"bounded_qualification_supported":true,"index_required_for_targeted_read":false,"qualification_candidate_paths":["src/Parser.kt","test/ParserTest.kt"]""").fromSource("phone")
        val receipts = listOf(status(), partial)
        val calls = GitHubSelfTestGraph.available(listOf(tool, source), receipts)
        val read = calls.single { it.name == source.name }
        assertEquals(JsonPrimitive(sha), read.arguments["commit_sha"])
        assertEquals(JsonPrimitive("owner"), read.arguments["owner"])
        assertEquals(2, (read.arguments["ranges"] as JsonArray).size)
        val summary = GitHubSelfTestGraph.qualification(receipts)
        assertEquals(JsonPrimitive(false), summary["graph_complete"])
        assertEquals(JsonPrimitive(false), summary["compiler_execution_inferred_from_graph"])
        assertEquals(JsonPrimitive(false), summary["test_execution_inferred_from_graph"])
        assertTrue(GitHubSelfTestGraph.available(listOf(source.copy(name = "github_read__foreign")), receipts).isEmpty())
        val attempted = json("""{"binding":"task","repository":"owner/repo","trusted":true,"success":true,"tool":"${source.name}","arguments":${read.arguments},"result":{}}""")
        assertTrue(GitHubSelfTestGraph.available(listOf(source), receipts + attempted).isEmpty())
    }

    private val sha = "a".repeat(40)
    private val tool = AgentToolDefinition("repository_graph__selected", "Graph", json("""{"type":"object","required":["action"],"additionalProperties":false,"properties":{"action":{"enum":["status","index","architecture","query","node","callers","callees","path","impact","contracts","diff","diagnose","notes","requirements","wiki","metrics","prs","note","federated","provider"]},"map_source":{"type":"string","enum":["phone","gateway"]},"query":{"type":"string"},"symbol":{"type":"string"},"options":{"type":"object"}}}"""))
    private fun json(value: String) = Json.parseToJsonElement(value) as JsonObject
    private fun status() = json("""{"binding":"task","repository":"owner/repo","workspace_branch":"main","trusted":true,"success":true,"dispatched":true,"evidence_origin":"LIVE","tool":"github_context__selected","arguments":{"action":"status"},"result":{"branch":"main","commit_sha":"$sha"}}""")
    private fun graph(action: String, root: String, options: String = "", head: String = sha, scope: String = "owner/repo") = json(
        """{"binding":"task","repository":"$scope","trusted":true,"success":true,"tool":"${tool.name}","arguments":{"action":"$action"$options},"result":{$root,"graph":{"repository":"$scope","branch":"main","commit_sha":"$head"}}}"""
    )

    @Test fun reachabilityRequiresTheSelectedPathAndRevisionBoundEvidence() {
        val options = ""","map_source":"gateway","options":{"paths":["src/app.py"]}"""
        fun result(path: String, blob: String, status: String = "ANALYZED") =
            graph("unreachable", """"status":"$status","path":"$path","blob_sha":"$blob","commit_sha":"$sha","has_more":false,"stale":false""", options)

        assertFalse(GitHubSelfTestGraph.incomplete("unreachable", result("src/app.py", sha)))
        assertTrue(GitHubSelfTestGraph.incomplete("unreachable", result("src/other.py", sha)))
        assertTrue(GitHubSelfTestGraph.incomplete("unreachable", result("src/app.py", "missing")))
        assertTrue(GitHubSelfTestGraph.incomplete("unreachable", result("src/app.py", sha, "PARTIAL")))
    }

    @Test fun reachabilityContinuationRequiresTheRetainedPathBlobAndCursorChain() {
        fun page(input: String?, next: String?, blob: String = sha): JsonObject {
            val cursor = input?.let { ""","result_cursor":"$it"""" }.orEmpty()
            val options = ""","map_source":"gateway","options":{"paths":["src/app.py"]$cursor}"""
            val continuation = next?.let { ""","next_cursor":"$it"""" }.orEmpty()
            return graph("unreachable", """"status":"ANALYZED","path":"src/app.py","blob_sha":"$blob","commit_sha":"$sha","has_more":${next != null},"stale":false$continuation""", options)
        }
        val first = page(null, "cursor_A")
        val second = page("cursor_A", "cursor_B")
        val terminal = page("cursor_B", null)
        val selectedTool = tool.copy(inputSchema = json("""{"type":"object","required":["action"],"properties":{"action":{"enum":["unreachable"]},"options":{"type":"object"},"map_source":{"type":"string"}}}"""))
        val prepared = graph("index", """"has_more":false""", ""","map_source":"gateway"""")
        fun planned(vararg pages: JsonObject) = GitHubSelfTestGraph.available(listOf(selectedTool), listOf(status(), prepared) + pages)
        val next = planned(first).single().arguments.getValue("options").jsonObject
        assertEquals(JsonPrimitive("cursor_A"), next["result_cursor"])
        assertEquals(Json.parseToJsonElement("""["src/app.py"]"""), next["paths"])
        assertEquals(JsonPrimitive("cursor_B"), planned(first, second).single().arguments.getValue("options").jsonObject["result_cursor"])
        assertTrue(planned(second).isEmpty())
        assertTrue(planned(first, second, terminal).isEmpty())
        assertFalse(GitHubSelfTestGraph.incomplete("unreachable", terminal, listOf(first, second)))
        assertTrue(GitHubSelfTestGraph.incomplete("unreachable", terminal, listOf(second)))
        assertTrue(GitHubSelfTestGraph.incomplete("unreachable", terminal, listOf(first, page("cursor_A", "cursor_B", "b".repeat(40)))))
        assertTrue(GitHubSelfTestGraph.incomplete("unreachable", page("cursor_B", null, "b".repeat(40)), listOf(first, second)))
    }

    private fun missing() = graph("status", """"status":"NOT_INDEXED","next_action":"index"""")
    private fun indexed() = graph("index", """"has_more":false""")
    private fun calls(vararg receipts: JsonObject) = GitHubSelfTestGraph.available(listOf(tool), listOf(status()) + receipts)
    private fun JsonObject.fromSource(source: String) = JsonObject(this + ("arguments" to JsonObject(getValue("arguments").jsonObject + ("map_source" to JsonPrimitive(source)))))
    private fun pendingGateway() = json("""{"tool":"${tool.name}","binding":"task","repository":"owner/repo","branch":"main","trusted":true,"call_id":"index-call","arguments":{"action":"index"},"execution":{"schema":"gptmobile.repository-graph.v1","call_id":"index-call","action":"index","phase":"UNKNOWN_OUTCOME","index_outcome_unknown":true,"graph_index_attempt_hash":"${"a".repeat(64)}"}}""")

    @Test fun sourceSharingRejectionBlocksOnlyItsExactRevisionAndDoesNotInventAnIndexAttempt() {
        val denied = JsonObject(
            missing().fromSource("gateway") + mapOf(
                "success" to JsonPrimitive(false),
                "dispatched" to JsonPrimitive(false),
                "error_code" to JsonPrimitive(GatewayGraphSharing.BLOCKER_CODE),
                "execution" to json("""{"phase":"PRECHECK_REJECTED","target_revision":"$sha","map_source":"gateway"}""")
            )
        )
        val receipts = listOf(status(), denied)
        assertTrue(GitHubSelfTestGraph.sourceSharingBlocked(receipts))
        assertTrue(calls(denied).isEmpty())
        assertEquals(listOf(GatewayGraphSharing.GUIDANCE), GitHubSelfTestGraph.requiredInputs("query", receipts))
        val unrelated = JsonObject(denied + ("execution" to json("""{"phase":"PRECHECK_REJECTED","target_revision":"${"b".repeat(40)}","map_source":"gateway"}""")))
        assertFalse(GitHubSelfTestGraph.sourceSharingBlocked(listOf(status(), unrelated)))
        assertFalse(GitHubSelfTestGraph.sourceSharingBlocked(listOf(status(), denied.fromSource("phone"))))
        assertFalse(GitHubSelfTestGraph.sourceSharingBlocked(receipts + missing().fromSource("gateway")))
        assertFalse(GitHubSelfTestGraph.sourceSharingBlocked(receipts + indexed().fromSource("phone")))
    }

    @Test fun pendingIndexUsesTheOriginalConnectionAndAttemptOncePerContinue() {
        val hash = "a".repeat(64)
        val pending = pendingGateway()
        val call = requireNotNull(GitHubSelfTestGraph.statusForPendingIndex(pending, listOf(tool), emptyList(), "continue-1"))
        assertEquals(json("""{"action":"status","map_source":"gateway","options":{"expected_index_attempt_hash":"$hash"}}"""), call.arguments)
        val completed = listOf(json("""{"call_id":"${call.callId}"}"""))
        assertNull(GitHubSelfTestGraph.statusForPendingIndex(pending, listOf(tool), completed, "continue-1"))
        assertNull(GitHubSelfTestGraph.statusForPendingIndex(pending, emptyList(), completed, "continue-2"))
        assertTrue(GitHubSelfTestGraph.statusForPendingIndex(pending, listOf(tool), completed, "continue-2") != null)
    }

    @Test fun pendingRecoveryPreservesExplicitGatewayAndRequiresTypedLegacyOwnership() {
        val legacy = pendingGateway()
        val explicit = legacy.fromSource("gateway")
        for (pending in listOf(legacy, explicit)) {
            val call = requireNotNull(GitHubSelfTestGraph.statusForPendingIndex(pending, listOf(tool), emptyList(), "request"))
            assertEquals(tool.name, call.name)
            assertEquals(JsonPrimitive("gateway"), call.arguments["map_source"])
            assertEquals(JsonPrimitive("a".repeat(64)), call.arguments.getValue("options").jsonObject["expected_index_attempt_hash"])
        }
        val execution = legacy.getValue("execution").jsonObject
        for (unowned in listOf(
            legacy.fromSource("phone"),
            legacy.fromSource("unknown"),
            JsonObject(legacy - "execution" + ("result" to execution)),
            JsonObject(legacy + ("trusted" to JsonPrimitive(false))),
            JsonObject(legacy + ("verification_eligible" to JsonPrimitive(false))),
            JsonObject(legacy - "binding"),
            JsonObject(legacy - "repository"),
            JsonObject(legacy - "branch"),
            JsonObject(legacy + ("execution" to JsonObject(execution + ("schema" to JsonPrimitive("foreign.schema"))))),
            JsonObject(legacy + ("execution" to JsonObject(execution + ("call_id" to JsonPrimitive("another-call"))))),
            JsonObject(legacy + ("execution" to JsonObject(execution + ("map_source" to JsonPrimitive("phone"))))),
            JsonObject(legacy + ("execution" to JsonObject(execution + ("action" to JsonPrimitive("query"))))),
            JsonObject(legacy + ("execution" to JsonObject(execution + ("index_outcome_unknown" to JsonPrimitive(false)))))
        )) {
            assertNull(unowned.toString(), GitHubSelfTestGraph.statusForPendingIndex(unowned, listOf(tool), emptyList(), "request"))
        }
    }

    @Test fun savedJobAndCursorFollowUpsRetainTheirExplicitMapSource() {
        val jobCalls = mutableListOf<String>()
        for (source in listOf("phone", "gateway")) {
            val queued = graph("index", """"has_more":true,"index_job":{"id":"saved-job","generation":1,"state":"QUEUED"}""").fromSource(source)
            val call = requireNotNull(GitHubSelfTestGraph.statusForSavedIndex(listOf(tool), listOf(status(), queued), "request"))
            assertEquals(json("""{"action":"status","map_source":"$source"}"""), call.arguments)
            jobCalls += call.callId
            val batch = graph("index", """"has_more":true,"index_cursor":"source-owned-cursor"""").fromSource(source)
            assertEquals(json("""{"action":"index","map_source":"$source","options":{"index_cursor":"source-owned-cursor"}}"""), calls(batch).single().arguments)
            val failed = JsonObject(batch + ("success" to JsonPrimitive(false)))
            assertEquals(json("""{"action":"status","map_source":"$source"}"""), calls(failed).single().arguments)
        }
        assertFalse("Independent map sources must not share a status-request identity", jobCalls[0] == jobCalls[1])
    }

    @Test fun phoneAndGatewayObservationsCannotConsumeEachOthersCursorOrSettleTheirJobs() {
        val phone = graph("index", """"has_more":true,"index_cursor":"same-cursor"""", """, "options":{"index_cursor":"same-cursor"}""").fromSource("phone")
        val gateway = graph("index", """"has_more":true,"index_cursor":"same-cursor"""").fromSource("gateway")
        assertEquals(json("""{"action":"index","map_source":"gateway","options":{"index_cursor":"same-cursor"}}"""), calls(phone, gateway).single().arguments)

        val queued = graph("index", """"has_more":true,"index_job":{"id":"same-job","generation":1,"state":"QUEUED"}""").fromSource("gateway")
        val completed = graph("status", """"has_more":false,"index_job":{"id":"same-job","generation":1,"state":"COMPLETED"}""")
        val phoneComplete = completed.fromSource("phone")
        val gatewayComplete = completed.fromSource("gateway")
        assertTrue(GitHubSelfTestGraph.incomplete("index", queued, listOf(status(), queued, phoneComplete)))
        assertFalse(GitHubSelfTestGraph.incomplete("index", queued, listOf(status(), queued, gatewayComplete, phoneComplete)))
    }

    @Test fun activeIndexRespectsHostRetryTimesAndPreservesTheAnalysisWindow() {
        fun observations(time: String, state: String = "QUEUED") = listOf(
            status(),
            graph("index", """"index_job":{"id":"job","generation":1,"state":"$state","next_attempt_at":$time,"queue_reason":"INDEX_WORKER","recovery_action":"WAIT_FOR_INDEX"}""").fromSource("gateway")
        )
        val active = observations("101.25")
        assertEquals(1250L, GitHubSelfTestGraph.finalStatusDelay(active, 100000L, 20000L))
        assertEquals(1000L, GitHubSelfTestGraph.finalStatusDelay(observations("99"), 100000L, 20000L))
        assertNull(GitHubSelfTestGraph.finalStatusDelay(active, 100000L, 8000L))
        assertNull(GitHubSelfTestGraph.finalStatusDelay(observations("152"), 100000L, 60000L))
        assertNull(GitHubSelfTestGraph.finalStatusDelay(observations("100", "PAUSED"), 100000L, 60000L))
        assertNull(GitHubSelfTestGraph.finalStatusDelay(observations("100", "COMPLETED"), 100000L, 6000L))
        val summary = GitHubSelfTestGraph.qualification(active)
        assertEquals(JsonPrimitive(false), summary["graph_complete"])
        assertEquals(JsonPrimitive("gateway"), summary["map_source"])
        assertEquals(JsonPrimitive("QUEUED"), summary["index_state"])
        assertEquals(JsonPrimitive("WAIT_FOR_INDEX"), summary["recovery_action"])
        assertTrue(GitHubSelfTestGraph.available(listOf(tool), active).isEmpty())
    }

    @Test fun successfulIndexTransportCannotHideExplicitlyIncompleteGatewayCoverage() {
        val queued = graph("index", """"index_job":{"id":"job","generation":1,"state":"QUEUED"}""").fromSource("gateway")
        fun snapshot(coverage: Boolean): JsonObject {
            val row = graph("status", """"has_more":false,"index_job":{"id":"job","generation":1,"state":"COMPLETED"}""").fromSource("gateway")
            val result = row["result"] as JsonObject
            val metadata = result["graph"] as JsonObject
            val fields = mapOf("processing_complete" to JsonPrimitive(true), "coverage_complete" to JsonPrimitive(coverage))
            return JsonObject(row + ("result" to JsonObject(result + ("graph" to JsonObject(metadata + fields)))))
        }
        for (coverage in listOf(false, true)) {
            val observations = listOf(status(), queued, snapshot(coverage))
            assertEquals(JsonPrimitive(coverage), GitHubSelfTestGraph.qualification(observations)["graph_complete"])
            assertEquals(!coverage, GitHubSelfTestGraph.incomplete("index", queued, observations))
        }
    }

    @Test fun savedJobWithNoOtherReadyReadsOffersOnlyAStatusRecheck() {
        val task = "Test all tools read only"
        val records = linkedMapOf("source" to status(), "job" to graph("index", """"has_more":true,"index_job":{"id":"saved-job","generation":1,"state":"QUEUED"}"""))
        val checkpoint = json(
            """{"authorized_catalog":{"complete":true},
            "capabilities":[{"id":"repository_graph:query","required":true,"status":"BLOCKED","blocker_code":"CONTINUATION_REQUIRED"}],
            "preparation":{"schema":"github.integration-preparation.v1","status":"PREREQUISITES_REQUIRED","request_digest":"${GitHubEvidenceBook.digest(task)}",
                "budget":{"acquisition_allowed":true},"ready_read_count":0,"ready_reads":[]}}"""
        )
        fun stop(request: String = task, tools: List<AgentToolDefinition> = listOf(tool), receipts: Map<String, JsonObject> = records, calls: Int = 8) =
            GitHubIntegrationReport.stopReason(request, receipts, tools, calls, checkpoint)
        val active = stop()
        assertEquals(JsonPrimitive("RESUME_UNVERIFIED_REQUIREMENTS"), active["recovery_action"])
        assertEquals("PARTIAL", GitHubIntegrationReport.taskOutcome(active))
        assertEquals(JsonPrimitive(1), active["independent_read_candidates"])
        assertTrue(active.getValue("detail").toString().contains("saved indexing job"))
        val emptyPlan = json(
            """{"schema":"github.checklist-schedule.v1","receipt_set_digest":"${GitHubChecklistSchedule.receiptSetDigest(records)}",
            "candidate_count":0,"admitted_candidate_count":0,"blocked_candidate_count":0,"acquisition_allowed":true,"candidates":[]}"""
        )
        fun planned(plan: JsonObject) = GitHubIntegrationReport.stopReason(task, records, listOf(tool), 8, JsonObject(checkpoint + ("execution_plan" to plan)))
        assertTrue(GitHubIntegrationReport.resumableReads(planned(emptyPlan)))
        assertFalse(GitHubIntegrationReport.resumableReads(planned(JsonObject(emptyPlan + ("acquisition_allowed" to JsonPrimitive(false))))))
        assertFalse(GitHubIntegrationReport.resumableReads(planned(JsonObject(emptyPlan + ("blocked_candidate_count" to JsonPrimitive(1))))))
        assertFalse(GitHubIntegrationReport.resumableReads(planned(JsonObject(emptyPlan + ("receipt_set_digest" to JsonPrimitive("stale"))))))
        val complete = graph("status", """"has_more":false,"index_job":{"id":"saved-job","generation":1,"state":"COMPLETED"}""")
        for (blocked in listOf(stop(receipts = records + ("final" to complete)), stop(request = "Test other tools"), stop(tools = listOf(tool.copy(name = "repository_graph__foreign"))), stop(calls = 0))) {
            assertFalse(GitHubIntegrationReport.resumableReads(blocked))
            assertFalse("independent_read_candidates" in blocked)
        }
    }

    @Test fun savedJobsObserveOncePerRequestAndNeverLaunchCompetingCursorBatches() {
        fun saved(action: String, state: String, complete: Boolean = false) = graph(
            action,
            """"has_more":${!complete},"index_cursor":"owned-by-job","index_job":{"id":"saved-job","generation":1,"state":"$state"}"""
        )
        val queued = saved("index", "QUEUED")
        val receipts = listOf(status(), missing(), queued)
        assertTrue(GitHubSelfTestGraph.available(listOf(tool), receipts).isEmpty())
        val first = requireNotNull(GitHubSelfTestGraph.statusForSavedIndex(listOf(tool), receipts, "request-1"))
        assertEquals(json("""{"action":"status"}"""), first.arguments)
        val running = JsonObject(saved("status", "RUNNING") + ("call_id" to JsonPrimitive(first.callId)))
        val observed = receipts + running
        assertNull(GitHubSelfTestGraph.statusForSavedIndex(listOf(tool), observed, "request-1"))
        assertTrue(GitHubSelfTestGraph.statusForSavedIndex(listOf(tool), observed, "request-2") != null)
        assertNull(GitHubSelfTestGraph.statusForSavedIndex(emptyList(), observed, "request-2"))
        assertTrue(GitHubSelfTestGraph.available(listOf(tool), observed).isEmpty())
        assertEquals(GitHubCriterionBlocker.CONTINUATION_REQUIRED, GitHubSelfTestGraph.blocker("query", observed))
        assertTrue(GitHubSelfTestGraph.requiredInputs("index", observed).single().contains("saved indexing job"))
        val completed = observed + saved("status", "COMPLETED", complete = true)
        assertNull(GitHubSelfTestGraph.statusForSavedIndex(listOf(tool), completed, "request-2"))
        assertEquals(JsonPrimitive("architecture"), GitHubSelfTestGraph.available(listOf(tool), completed).first().arguments["action"])
        assertTrue(GitHubSelfTestGraph.incomplete("index", queued, observed))
        assertFalse(GitHubSelfTestGraph.incomplete("index", queued, completed))
        for (mismatch in listOf(
            graph("status", """"has_more":false,"index_job":{"id":"other-job","generation":1,"state":"COMPLETED"}"""),
            graph("status", """"has_more":false,"index_job":{"id":"saved-job","generation":2,"state":"COMPLETED"}"""),
            graph("status", """"has_more":false,"index_job":{"id":"saved-job","generation":1,"state":"RUNNING"}"""),
            graph("status", """"has_more":false,"index_job":{"id":"saved-job","generation":1,"state":"FAILED"}"""),
            graph("status", """"has_more":false,"index_job":{"id":"saved-job","generation":1,"state":"CANCELLED"}"""),
            graph("status", """"has_more":false,"index_job":{"id":"saved-job","generation":1,"state":"UNKNOWN"}"""),
            graph("status", """"has_more":false,"index_job":{"id":"saved-job","generation":1,"state":"COMPLETED"}""", head = "b".repeat(40))
        )) {
            assertTrue(GitHubSelfTestGraph.incomplete("index", queued, observed + mismatch))
        }
    }

    @Test fun completedJobAcknowledgementGetsItsSnapshotAndForeignJobStateCannotBePolled() {
        val acknowledgement = graph("index", """"index_job":{"id":"saved-job","generation":1,"state":"COMPLETED"}""")
        assertTrue(GitHubSelfTestGraph.statusForSavedIndex(listOf(tool), listOf(status(), acknowledgement), "request") != null)
        val queued = graph("index", """"index_job":{"id":"saved-job","generation":1,"state":"QUEUED"}""")
        for (foreign in listOf(
            JsonObject(queued + ("binding" to JsonPrimitive("other-task"))),
            JsonObject(queued + ("trusted" to JsonPrimitive(false))),
            JsonObject(queued + ("verification_eligible" to JsonPrimitive(false))),
            JsonObject(queued + ("repository_role" to JsonPrimitive("READ_SOURCE"))),
            graph("index", """"index_job":{"id":"saved-job","generation":1,"state":"QUEUED"}""", head = "b".repeat(40))
        )) {
            assertNull(GitHubSelfTestGraph.statusForSavedIndex(listOf(tool), listOf(status(), foreign), "request"))
        }
    }

    @Test fun boundedPhoneQualificationUnlocksReadProbesWithoutClaimingFullIndexCoverage() {
        val observed = graph("status", """"has_more":true,"bounded_qualification_supported":true,"qualification_candidate_paths":["src/Foo.kt","src/FooTest.kt"]""")
        val next = calls(observed).single()
        val options = """{"qualification_scope":"BOUNDED_SOURCE_SAMPLE","paths":["src/Foo.kt","src/FooTest.kt"]}"""
        assertEquals(json("""{"action":"index","options":$options}"""), next.arguments)
        val sample = graph("index", """"has_more":false,"complete":false,"qualification_scope":"BOUNDED_SOURCE_SAMPLE","qualification_complete":true,"qualification_paths":["src/Foo.kt","src/FooTest.kt"]""", """, "options":$options""")
        assertFalse(GitHubSelfTestGraph.incomplete("index", sample))
        val result = sample.getValue("result").jsonObject
        val graph = result.getValue("graph").jsonObject
        val partial = JsonObject(graph + mapOf("processing_complete" to JsonPrimitive(false), "coverage_complete" to JsonPrimitive(false)))
        val scoped = JsonObject(sample + ("result" to JsonObject(result + ("graph" to partial))))
        val summary = GitHubSelfTestGraph.qualification(listOf(status(), observed, scoped))
        assertEquals(JsonPrimitive(true), summary["bounded_graph_sample_complete"])
        assertEquals(JsonPrimitive(false), summary["graph_complete"])
        assertEquals(JsonPrimitive("architecture"), calls(observed, scoped).first().arguments["action"])
        val architecture = calls(observed, sample).first()
        assertEquals(JsonPrimitive("architecture"), architecture.arguments["action"])
        assertEquals(json(options), architecture.arguments["options"])
        assertFalse(calls(observed, sample).any { it.arguments["action"] == JsonPrimitive("index") })
        val failedSample = graph("index", """"has_more":false,"qualification_scope":"BOUNDED_SOURCE_SAMPLE","qualification_complete":false,"qualification_paths":["src/Foo.kt","src/FooTest.kt"]""", """, "options":$options""")
        assertTrue(GitHubSelfTestGraph.incomplete("index", failedSample))
        assertTrue(calls(observed, failedSample).isEmpty())
        val mismatched = graph("index", """"has_more":false,"qualification_scope":"BOUNDED_SOURCE_SAMPLE","qualification_complete":true,"qualification_paths":["src/Other.kt"]""", """, "options":$options""")
        assertTrue(GitHubSelfTestGraph.incomplete("index", mismatched))
    }

    private fun JsonObject.completedOn(source: String): JsonObject {
        val action = getValue("arguments").jsonObject.getValue("action")
        val execution = json("""{"schema":"gptmobile.repository-graph.v1","call_id":"native","action":$action,"phase":"COMPLETED","map_source":"$source","source_head_sha":"$sha","repository_scope":"owner/repo"}""")
        return JsonObject(this + mapOf("call_id" to JsonPrimitive("native"), "execution" to execution))
    }

    @Test fun phoneSampleOffersOnePinnedContextBundleAndNeverChoosesAnUnindexedDirectory() {
        val graphTool = tool.copy(inputSchema = json(tool.inputSchema.toString().replace("\"query\",", "\"task_context_bundle\",\"query\",")))
        val options = """{"qualification_scope":"BOUNDED_SOURCE_SAMPLE","paths":["src/Foo.kt"]}"""
        val sample = graph("index", """"has_more":false,"qualification_scope":"BOUNDED_SOURCE_SAMPLE","qualification_complete":true,"qualification_paths":["src/Foo.kt"]""", """, "options":$options""").completedOn("phone")
        val architecture = graph("architecture", """"nodes":[{"id":"src","kind":"directory","path":"src","indexed":false},{"id":"out","kind":"function","path":"src/Other.kt","indexed":true},{"id":"foo","kind":"function","path":"src/Foo.kt","indexed":true}]""").completedOn("phone")
        val history = listOf(status(), sample, architecture)
        val ready = GitHubSelfTestReads.available(listOf(graphTool), history).associateBy { it.arguments["action"] }
        val bundle = requireNotNull(ready[JsonPrimitive("task_context_bundle")])
        assertEquals(json("""{"action":"task_context_bundle","map_source":"phone","query":"src/Foo.kt","options":{"commit_sha":"$sha","response_detail":"compact","budget_bytes":8192}}"""), bundle.arguments)
        assertEquals(JsonPrimitive("src/Foo.kt"), ready[JsonPrimitive("query")]?.arguments?.get("query"))
        assertEquals(JsonPrimitive("foo"), ready[JsonPrimitive("impact")]?.arguments?.get("symbol"))
        val completed = json("""{"binding":"task","repository":"owner/repo","trusted":true,"success":true,"tool":"${tool.name}","arguments":${bundle.arguments},"result":{"repository":"owner/repo","commit_sha":"$sha","branch":"main"}}""")
        assertTrue(GitHubSelfTestGraph.available(listOf(graphTool), history + completed).none { it.arguments["action"] == JsonPrimitive("task_context_bundle") })
        assertTrue(GitHubSelfTestGraph.available(listOf(tool), history).none { it.arguments["action"] == JsonPrimitive("task_context_bundle") })
        assertTrue(GitHubSelfTestGraph.available(listOf(graphTool), listOf(status(), sample.completedOn("gateway"))).none { it.arguments["action"] == JsonPrimitive("task_context_bundle") })
    }

    @Test fun phoneReadFollowsOnlyOneIssuedPageWithAdvancingNodeAndEdgeOffsets() {
        val sample = """"qualification_scope":"BOUNDED_SOURCE_SAMPLE","qualification_complete":true,"qualification_paths":["src/Foo.kt"]"""
        val options = """{"qualification_scope":"BOUNDED_SOURCE_SAMPLE","paths":["src/Foo.kt"]}"""
        val index = graph("index", """"has_more":false,$sample""", """, "options":$options""").completedOn("phone")
        for (action in listOf("metrics", "architecture", "query", "callers", "callees", "impact")) {
            val query = action == "query"
            val selector = when (action) {
                "query" -> ""","query":"src/Foo.kt""""
                "callers", "callees", "impact" -> ""","symbol":"foo""""
                else -> ""
            }
            val args = json("""{"action":"$action"$selector,"options":$options}""")
            val pinned = JsonObject(json(options) + (args - "options") + mapOf("ref" to JsonPrimitive("main"), "commit_sha" to JsonPrimitive(sha)))
            val prefix = if (query) "phone-query-v1" else "phone-v1"
            val suffix = if (query) "1:1" else "1"
            val cursor = "$prefix:${"c".repeat(24)}:${PhoneRepositoryGraph.queryIdentity(pinned)}:$suffix"
            val first = json(
                """{"binding":"task","repository":"owner/repo","trusted":true,"success":true,"tool":"${tool.name}","arguments":$args,"result":{"has_more":true,"next_cursor":"$cursor","nodes":[{"id":"foo","path":"src/Foo.kt"}],"edges":[{}],"total_matches":3,"total_links":3,"result_offset":0,"edge_result_offset":0,$sample,"graph":{"source":"phone","repository":"owner/repo","commit_sha":"$sha","branch":"main",$sample}}}"""
            ).completedOn("phone")
            fun pages(vararg records: JsonObject) = GitHubSelfTestGraph.available(listOf(tool), listOf(status(), index) + records, bounded = true)
                .filter { (it.arguments["options"] as? JsonObject)?.containsKey("result_cursor") == true }
            val page = pages(first).single()
            assertEquals(JsonPrimitive(cursor), page.arguments.getValue("options").jsonObject["result_cursor"])
            assertEquals(JsonPrimitive("phone"), page.arguments["map_source"])
            assertTrue(pages(first, JsonObject(first + ("arguments" to page.arguments))).isEmpty())
            assertTrue(pages(first, JsonObject(first + ("success" to JsonPrimitive(false)))).isEmpty())
            assertTrue(pages(json(first.toString().replace(cursor, cursor.substringBeforeLast(":") + ":0"))).isEmpty())
            assertTrue(pages(json(first.toString().replace(PhoneRepositoryGraph.queryIdentity(pinned), "f".repeat(24)))).isEmpty())
        }
    }

    /** The recorded map had 8,141 rows. No second page could ever finish such a list, so three checks stayed partial. */
    @Test fun oneFollowingMapPageProvesTheOperationWithoutTheWholeList() {
        val sample = """"qualification_scope":"BOUNDED_SOURCE_SAMPLE","qualification_complete":true,"qualification_paths":["src/Foo.kt"]"""
        val options = """{"qualification_scope":"BOUNDED_SOURCE_SAMPLE","paths":["src/Foo.kt"]}"""
        val context = json("""{"binding":"task","repository":"owner/repo","branch":"main","commit_sha":"$sha"}""")
        val arguments = json("""{"action":"metrics","options":$options}""")
        val pinned = JsonObject(json(options) + (arguments - "options") + mapOf("ref" to JsonPrimitive("main"), "commit_sha" to JsonPrimitive(sha)))
        val cursor = "phone-v1:${"c".repeat(24)}:${PhoneRepositoryGraph.queryIdentity(pinned)}:2"
        fun page(arguments: JsonObject, offset: Int, rows: Int, more: Boolean = true) = json(
            """{"binding":"task","repository":"owner/repo","trusted":true,"success":true,"tool":"${tool.name}","arguments":$arguments,"result":{"status":"INDEXED","has_more":$more,"next_cursor":"$cursor",
            "nodes":[${(1..rows).joinToString { "{}" }}],"total_matches":8141,"result_offset":$offset,$sample,"graph":{"source":"phone","repository":"owner/repo","commit_sha":"$sha","branch":"main","processing_complete":true,"graph_truncated":false,$sample}}}"""
        ).completedOn("phone")
        val first = page(arguments, 0, 2)
        val following = JsonObject(arguments + mapOf("map_source" to JsonPrimitive("phone"), "options" to JsonObject(json(options) + ("result_cursor" to JsonPrimitive(cursor)))))
        fun proven(vararg history: JsonObject) = GitHubSelfTestGraph.completedSampleOperation("metrics", history.last(), context, history.toList())
        assertFalse(proven(first))
        assertTrue(proven(first, page(following, 2, 2)))
        // A gap, a repeated page, an empty page and a page without its first one prove nothing.
        assertFalse(proven(first, page(following, 3, 2)))
        assertFalse(proven(first, page(following, 0, 2)))
        assertFalse(proven(first, page(following, 2, 0)))
        assertFalse(proven(page(following, 2, 2)))
    }

    /** The recorded test asked who calls a build setting. Nobody calls a setting, and three checks passed on empty answers. */
    @Test fun relationshipProbesUseASymbolThatAnObservedCallLinks() {
        val fields = """"status":"INDEXED","has_more":false,"qualification_scope":"BOUNDED_SOURCE_SAMPLE","qualification_complete":true,"qualification_paths":["src/Foo.kt"]"""
        val options = """, "map_source":"phone","options":{"qualification_scope":"BOUNDED_SOURCE_SAMPLE","paths":["src/Foo.kt"]}"""
        val index = graph("index", fields, options).completedOn("phone")
        val setting = """{"id":"setting","kind":"variable","path":"src/Foo.kt","indexed":true}"""
        fun query(edges: String) = graph("query", """$fields,"nodes":[$setting],"edges":[$edges]""", options).completedOn("phone")
        fun symbols(edges: String) = GitHubSelfTestReads.available(listOf(tool), listOf(status(), index, query(edges)))
            .filter { it.arguments.containsKey("symbol") }.associate { it.arguments.getValue("action") to it.arguments["symbol"] }
        val declared = """{"source":"src/Foo.kt","target":"setting","relation":"declares"}"""
        val call = """{"source":"src/Foo.kt","target":"/symbol/run","relation":"call_candidate","source_sha":"$sha"}"""
        val linked = symbols("$declared,$call")
        assertEquals(JsonPrimitive("setting"), linked[JsonPrimitive("node")])
        assertEquals(JsonPrimitive("/symbol/run"), linked[JsonPrimitive("callers")])
        assertEquals(JsonPrimitive("src/Foo.kt"), linked[JsonPrimitive("callees")])
        assertEquals(JsonPrimitive("/symbol/run"), linked[JsonPrimitive("impact")])
        // A declaration, a self reference and a call of another revision link nothing.
        val foreign = call.replace(sha, "b".repeat(40))
        val recursive = call.replace("\"/symbol/run\"", "\"src/Foo.kt\"")
        for (edges in listOf("", declared, foreign, recursive)) {
            assertEquals(edges, setOf(JsonPrimitive("setting")), symbols(edges).values.toSet())
        }
    }

    @Test fun anEmptyRelationshipAnswerIsNoProofWhenACallWasKnown() {
        val sample = """"qualification_scope":"BOUNDED_SOURCE_SAMPLE","qualification_complete":true,"qualification_paths":["src/Foo.kt"]"""
        val context = json("""{"binding":"task","repository":"owner/repo","branch":"main","commit_sha":"$sha"}""")
        fun read(action: String, edges: String) = json(
            """{"binding":"task","repository":"owner/repo","branch":"main","trusted":true,"success":true,"tool":"${tool.name}",
            "arguments":{"action":"$action","map_source":"phone","options":{"qualification_scope":"BOUNDED_SOURCE_SAMPLE","paths":["src/Foo.kt"]}},
            "result":{"status":"INDEXED","has_more":false,"nodes":[{"id":"run"}],"edges":[$edges],$sample,
            "graph":{"source":"phone","repository":"owner/repo","branch":"main","commit_sha":"$sha","processing_complete":true,"graph_truncated":false,$sample}}}"""
        ).completedOn("phone")
        fun proven(action: String, vararg history: JsonObject) = GitHubSelfTestGraph.completedSampleOperation(action, history.last(), context, history.toList())
        val call = """{"source":"src/Foo.kt","target":"run","relation":"call_candidate","source_sha":"$sha"}"""
        for (action in listOf("callers", "callees", "impact")) {
            assertFalse(action, proven(action, read("query", call), read(action, "")))
            assertTrue(action, proven(action, read("query", call), read(action, call)))
            // A sample without any call has nothing better to ask, and a call seen later changes no earlier answer.
            assertTrue(action, proven(action, read("query", ""), read(action, "")))
            val early = read(action, "")
            assertTrue(action, GitHubSelfTestGraph.completedSampleOperation(action, early, context, listOf(early, read("query", call))))
        }
        assertTrue(proven("node", read("query", call), read("node", "")))
    }

    @Test fun automaticMapChoicePinsNativeSourceAndRejectsConflictingOrUnboundReceipts() {
        val gateway = indexed().completedOn("gateway")
        val reads = calls(gateway)
        assertTrue(reads.any { it.arguments["action"] == JsonPrimitive("prs") })
        assertTrue(reads.all { it.arguments["map_source"] == JsonPrimitive("gateway") })
        assertTrue(calls(gateway.fromSource("phone")).isEmpty())
        assertTrue(calls(JsonObject(gateway + ("call_id" to JsonPrimitive("different")))).isEmpty())
        val execution = gateway.getValue("execution").jsonObject
        assertTrue(calls(JsonObject(gateway + ("execution" to JsonObject(execution + ("source_head_sha" to JsonPrimitive("b".repeat(40))))))).isEmpty())
    }

    @Test fun repositoryAuditKeepsGatewayGapsVisibleAndDoesNotExpandToOrganizationDiscovery() {
        val contextTool = AgentToolDefinition("github_context__selected", "Context", json("""{"properties":{"action":{"enum":["status","repositories","organization_repositories"]}}}"""))
        val receipts = linkedMapOf("selected" to status(), "graph" to indexed().completedOn("phone"))
        fun rows(request: String) = GitHubTestChecklist.rows(receipts, listOf(tool, contextTool), request).filterIsInstance<JsonObject>().associateBy { it["id"] }
        val request = "Test all GitHub tools\n" + GitHubIntegrationTestMode.READ_ONLY.marker
        val observed = rows(request)
        for (action in listOf("diff", "diagnose", "contracts", "prs", "notes", "requirements", "wiki", "federated")) {
            val row = observed.getValue(JsonPrimitive("repository_graph:$action"))
            // Visible with its reason, never passed, and no failure of a phone that has no Gateway.
            assertEquals(JsonPrimitive(false), row["required"])
            assertEquals(JsonPrimitive(GitHubInapplicableChecks.GATEWAY_NOT_CONNECTED), row["exclusion_reason"])
            assertEquals(JsonPrimitive("GATEWAY_REQUIRED"), row["repository_graph_observation"])
            assertFalse(row["status"] in setOf(JsonPrimitive("PASSED"), JsonPrimitive("RECOVERED")))
            assertNull(row["next_call"])
        }
        val summary = GitHubInapplicableChecks.summary(observed.values.toList()).single { "Gateway" in it }
        assertTrue(summary, summary.startsWith("**Not run (") && "diff" in summary && "was not run" in summary)
        val key = JsonPrimitive("github_context:organization_repositories")
        assertEquals(JsonPrimitive(false), observed.getValue(key)["required"])
        assertEquals(JsonPrimitive("OUT_OF_SCOPE"), observed.getValue(key)["status"])
        val explicit = rows("$request\nInclude organization repositories").getValue(key)
        assertEquals(JsonPrimitive(true), explicit["required"])
        assertNull(explicit["next_call"])
    }

    @Test fun missingGraphPreparesIndexAndEveryConfirmedBatchUsesItsExactCursor() {
        assertTrue(calls().isEmpty())
        assertEquals(json("""{"action":"index"}"""), calls(missing()).single().arguments)
        val first = graph("index", """"has_more":true,"index_cursor":"next-1"""")
        val next = calls(missing(), first).single()
        assertEquals(json("""{"action":"index","options":{"index_cursor":"next-1"}}"""), next.arguments)
        // Restoring the same receipts retains the same preparation identity.
        assertEquals(next, calls(missing(), first).single())
        val second = graph("index", """"has_more":true,"index_cursor":"next-2"""", """, "options":{"index_cursor":"next-1"}""")
        assertEquals(json("""{"action":"index","options":{"index_cursor":"next-2"}}"""), calls(missing(), first, second).single().arguments)
        assertEquals("architecture", (calls(missing(), first, second, indexed()).first().arguments["action"] as JsonPrimitive).content)
        assertTrue(calls(missing(), graph("index", """"has_more":true""")).isEmpty())
    }

    @Test fun localGraphIndexingStaysOutsideFixtureMutationsAndCanCompleteItsCapability() {
        val indexTool = AgentToolDefinition(tool.name, tool.description, json("""{"type":"object","required":["action"],"properties":{"action":{"enum":["status","index"]},"options":{"type":"object"}}}"""))
        val contextTool = AgentToolDefinition("github_context__selected", "Selected context", json("""{"properties":{"action":{"enum":["status"]}}}"""))
        val tools = listOf(contextTool, indexTool)
        val receipts = linkedMapOf("selected" to status(), "graph" to missing())
        fun row() = GitHubTestChecklist.rows(receipts, tools, "test all tools").filterIsInstance<JsonObject>()
            .single { it["id"] == JsonPrimitive("repository_graph:index") }
        val pending = row()
        assertEquals(JsonPrimitive("NOT_APPLICABLE"), pending["fixture_state"])
        assertFalse(pending["applicability"] == JsonPrimitive("OWNED_FIXTURE_REQUIRED"))
        assertFalse(pending["blocker_code"] == JsonPrimitive("OWNED_FIXTURE_REQUIRED"))
        assertEquals(json("""{"action":"index"}"""), (pending["next_call"] as JsonObject)["arguments"])
        assertFalse(GitHubTestChecklist.capabilitiesComplete("test all tools", receipts, tools))
        receipts["index"] = indexed()
        assertEquals(JsonPrimitive("PASSED"), row()["status"])
        assertEquals(JsonPrimitive("NOT_APPLICABLE"), row()["fixture_state"])
        assertTrue(GitHubTestChecklist.capabilitiesComplete("test all tools", receipts, tools))
        assertFalse(dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(tool.name, json("""{"action":"index"}""")))
    }

    @Test fun failedOrUnconfirmedIndexNeverReplaysAndSelectorsNeverCrossRepositoryRevisionOrGateway() {
        val attempt = graph("index", """"has_more":true,"index_cursor":"next-1"""")
        val failed = JsonObject(attempt + mapOf("success" to JsonPrimitive(false), "error_code" to JsonPrimitive("GRAPH_INDEX_OUTCOME_UNKNOWN")))
        assertEquals(json("""{"action":"status"}"""), calls(missing(), failed).single().arguments)
        assertTrue(calls(missing(), failed, missing()).isEmpty())
        assertTrue(calls(missing(), JsonObject(attempt + ("trusted" to JsonPrimitive(false)))).single().arguments["options"] == null)
        for (foreign in listOf(
            graph("status", """"has_more":true,"index_cursor":"foreign"""", head = "b".repeat(40)),
            graph("status", """"has_more":true,"index_cursor":"foreign"""", scope = "other/repo"),
            JsonObject(attempt + ("binding" to JsonPrimitive("other-task"))),
            JsonObject(attempt + ("verification_eligible" to JsonPrimitive(false))),
            JsonObject(attempt + ("repository_role" to JsonPrimitive("READ_SOURCE")))
        )) {
            assertTrue(calls(foreign).isEmpty())
        }
        val other = AgentToolDefinition("repository_graph__other", tool.description, tool.inputSchema)
        assertTrue(GitHubSelfTestGraph.available(listOf(other), listOf(status(), missing())).isEmpty())
        val repeated = graph("index", """"has_more":true,"index_cursor":"same"""", """, "options":{"index_cursor":"same"}""")
        assertTrue(calls(repeated).isEmpty())
    }

    @Test fun unconfirmedIndexReconcilesOnceAndOnlyNewObservedProgressPermitsAnotherBatch() {
        val failed = JsonObject(graph("index", """"has_more":true""") + mapOf("success" to JsonPrimitive(false), "error_code" to JsonPrimitive("GRAPH_INDEX_OUTCOME_UNKNOWN")))
        val first = calls(missing(), failed).single()
        assertEquals(first, calls(missing(), failed).single())
        assertEquals(JsonPrimitive("status"), first.arguments["action"])
        val failedStatus = JsonObject(missing() + ("success" to JsonPrimitive(false)))
        assertTrue(calls(missing(), failed, failedStatus).isEmpty())
        val progress = graph("status", """"has_more":true,"index_cursor":"confirmed-next"""")
        assertEquals(json("""{"action":"index","options":{"index_cursor":"confirmed-next"}}"""), calls(missing(), failed, progress).single().arguments)
        assertEquals(GitHubCriterionBlocker.GRAPH_INDEX_UNCONFIRMED, GitHubSelfTestGraph.blocker("query", listOf(status(), missing(), failed, missing())))
        val complete = graph("status", """"has_more":false""")
        assertEquals(JsonPrimitive("architecture"), calls(missing(), failed, complete).first().arguments["action"])
    }

    @Test fun independentReadsAndSourceDependenciesPrecedeEveryIndexBatch() {
        val context = AgentToolDefinition(
            "github_context__selected",
            "Repository",
            json("""{"type":"object","properties":{"action":{"enum":["status","repository"]},"verify_live":{"type":"boolean"}},"required":["action"],"additionalProperties":false}""")
        )
        val workflow = AgentToolDefinition(
            "github_ci__selected",
            "Workflow definitions",
            json("""{"type":"object","properties":{"action":{"enum":["definitions"]},"commit_sha":{"type":"string"},"verify_live":{"type":"boolean"}},"required":["action","commit_sha"],"additionalProperties":false}""")
        )
        val tools = listOf(tool, context, workflow)
        val repository = json("""{"binding":"task","repository":"owner/repo","trusted":true,"success":true,"tool":"${context.name}","arguments":{"action":"repository","verify_live":true},"result":{}}""")
        val definitions = json("""{"binding":"task","repository":"owner/repo","trusted":true,"success":true,"tool":"${workflow.name}","arguments":{"action":"definitions","commit_sha":"$sha","verify_live":true},"result":{}}""")
        val preparations = listOf(missing(), graph("index", """"has_more":true,"index_cursor":"next-page""""))
        for (preparation in preparations) {
            val receipts = listOf(status(), preparation)
            assertEquals(context.name, GitHubSelfTestReads.next(tools, receipts)?.name)
            assertEquals(workflow.name, GitHubSelfTestReads.next(tools, receipts + repository)?.name)
            val index = GitHubSelfTestReads.next(tools, receipts + repository + definitions)
            assertEquals(tool.name, index?.name)
            assertEquals(JsonPrimitive("index"), index?.arguments?.get("action"))
            assertEquals(GitHubSelfTestGraph.available(tools, receipts).single(), index)
        }
        // Restoring many unfinished batches must not restore their old priority.
        val restored = listOf(status(), missing()) + (1..110).map { page ->
            graph("index", """"has_more":true,"index_cursor":"page-$page"""", """, "options":{"index_cursor":"page-${page - 1}"}""")
        }
        assertEquals(context.name, GitHubSelfTestReads.next(tools, restored)?.name)
        assertEquals(json("""{"action":"index","options":{"index_cursor":"page-110"}}"""), GitHubSelfTestReads.next(tools, restored + repository + definitions)?.arguments)
        val failed = JsonObject(graph("index", """"has_more":true""") + mapOf("success" to JsonPrimitive(false), "error_code" to JsonPrimitive("GRAPH_INDEX_OUTCOME_UNKNOWN")))
        val reconciliation = GitHubSelfTestReads.next(tools, listOf(status(), missing(), failed))
        assertEquals(tool.name, reconciliation?.name)
        assertEquals(JsonPrimitive("status"), reconciliation?.arguments?.get("action"))
        assertTrue(GitHubSelfTestReads.isDependency(requireNotNull(reconciliation)))
    }

    @Test fun graphPreparationRequiresTaskBindingAndReportsMapPrerequisitesInsteadOfRepositoryInputs() {
        assertTrue(GitHubSelfTestGraph.available(listOf(tool), listOf(JsonObject(status() - "binding"), JsonObject(missing() - "binding"))).isEmpty())
        fun row(vararg records: JsonObject) = GitHubTestChecklist.rows((listOf(status()) + records).mapIndexed { index, receipt -> index.toString() to receipt }.toMap(), listOf(tool), "test all tools")
            .filterIsInstance<JsonObject>().single { it["id"] == JsonPrimitive("repository_graph:query") }
        assertEquals(JsonPrimitive("GRAPH_INDEX_REQUIRED"), row(missing())["blocker_code"])
        assertEquals(JsonPrimitive("GRAPH_INDEX_REQUIRED"), row(missing(), graph("query", """"status":"NOT_INDEXED""""))["blocker_code"])
        assertEquals(JsonPrimitive("GRAPH_INPUT_REQUIRED"), row(indexed())["blocker_code"])
        val incomplete = graph("index", """"has_more":true,"index_cursor":"next"""")
        assertEquals(JsonPrimitive("CONTINUATION_REQUIRED"), row(incomplete)["blocker_code"])
        assertTrue((row(indexed())["required_inputs"] as JsonArray).toString().contains("architecture"))
    }

    @Test fun indexedArchitectureAndQuerySupplyRealBoundedSelectors() {
        val architecture = graph("architecture", """"communities":[{"files":["src/Producer.kt","src/Consumer.kt"]}],"dependencies":{"src/Consumer.kt":["src/Producer.kt"]}""").fromSource("gateway")
        val prepared = calls(indexed().fromSource("gateway"), architecture).associateBy { it.arguments["action"] }
        assertEquals(json("""{"action":"query","map_source":"gateway","query":"src/Producer.kt","options":{"limit":8,"depth":1}}"""), prepared[JsonPrimitive("query")]?.arguments)
        assertEquals(json("""{"action":"contracts","map_source":"gateway","options":{"producer":"src/Producer.kt","consumer":"src/Consumer.kt"}}"""), prepared[JsonPrimitive("contracts")]?.arguments)
        val query = graph("query", """"nodes":[{"id":"node-1","path":"src/Producer.kt","commit_sha":"$sha"},{"id":"node-2","path":"src/Consumer.kt","commit_sha":"$sha"}],"edges":[{"source":"node-1","target":"node-2"}]}""".dropLast(1)).fromSource("gateway")
        val selected = calls(indexed().fromSource("gateway"), architecture, query).associateBy { it.arguments["action"] }
        listOf("node", "callers", "callees", "impact").forEach { action -> assertEquals(JsonPrimitive("node-1"), selected[JsonPrimitive(action)]?.arguments?.get("symbol")) }
        assertEquals(json("""{"source":"node-1","target":"node-2","depth":2}"""), selected[JsonPrimitive("path")]?.arguments?.get("options"))
        assertNull(selected[JsonPrimitive("diff")])
        assertNull(selected[JsonPrimitive("diagnose")])
        assertTrue(selected.keys.none { it in listOf("note", "federated", "provider").map(::JsonPrimitive) })
        assertTrue(GitHubSelfTestGraph.requiredInputs("diff", listOf(status(), indexed())).single().contains("base_sha"))
    }

    @Test fun pagedArchitectureSuppliesQueryAndContractsWhilePathUsesActualQueryRelationships() {
        // The gateway's paged nodes inherit the graph envelope SHA and omit
        // communities, dependencies and per-node commit_sha.
        val architecture = graph(
            "architecture",
            """
            "status":"FOUND","total_files":2,"total_relationships":1,"repository_files":2,
            "nodes":[
              {"id":"file-consumer","name":"Consumer.kt","kind":"file","path":"src/Consumer.kt","line":1,"end_line":20,"blob_sha":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb","parser":"tree-sitter"},
              {"id":"file-producer","name":"Producer.kt","kind":"file","path":"src/Producer.kt","line":1,"end_line":10,"blob_sha":"cccccccccccccccccccccccccccccccccccccccc","parser":"tree-sitter"}
            ],
            "edges":[{"source":"file-consumer","target":"file-producer","relation":"depends_on","confidence":"INFERRED"}],
            "has_more":false,"next_cursor":null,"result_cursor":null,"truncated":false,"returned_nodes":2,"returned_edges":1,"page_offset":0
            """.trimIndent()
        ).fromSource("gateway")
        val prepared = calls(indexed().fromSource("gateway"), architecture).associateBy { it.arguments["action"] }
        assertEquals(json("""{"action":"query","map_source":"gateway","query":"src/Consumer.kt","options":{"limit":8,"depth":1}}"""), prepared[JsonPrimitive("query")]?.arguments)
        assertEquals(json("""{"producer":"src/Producer.kt","consumer":"src/Consumer.kt"}"""), prepared[JsonPrimitive("contracts")]?.arguments?.get("options"))
        assertNull(prepared[JsonPrimitive("path")])
        val query = graph(
            "query",
            """
            "status":"FOUND","total_matches":2,
            "nodes":[
              {"id":"consumer-call","name":"consume","kind":"function","path":"src/Consumer.kt","line":3,"end_line":8},
              {"id":"producer-call","name":"produce","kind":"function","path":"src/Producer.kt","line":2,"end_line":5}
            ],
            "edges":[{"source":"consumer-call","target":"producer-call","relation":"calls","confidence":"RESOLVED","line":4}],
            "has_more":false,"next_cursor":null,"result_cursor":null,"truncated":false,"returned_nodes":2,"returned_edges":1,"page_offset":0
            """.trimIndent()
        ).fromSource("gateway")
        val selected = calls(indexed().fromSource("gateway"), architecture, query).associateBy { it.arguments["action"] }
        listOf("node", "callers", "callees", "impact").forEach { action ->
            assertEquals(JsonPrimitive("consumer-call"), selected[JsonPrimitive(action)]?.arguments?.get("symbol"))
        }
        assertEquals(json("""{"source":"consumer-call","target":"producer-call","depth":2}"""), selected[JsonPrimitive("path")]?.arguments?.get("options"))
    }

    @Test fun pagedSelectorsIgnoreForeignNodeRevisionsAndNonStringPaths() {
        val architecture = graph(
            "architecture",
            """
            "nodes":[
              {"id":"foreign","path":"foreign.kt","commit_sha":"${"b".repeat(40)}"},
              {"id":"invalid","path":42},
              {"id":"","path":"missing-id.kt"},
              {"id":"selected-file","kind":"file","path":"src/Selected.kt","commit_sha":"$sha"}
            ],"edges":[],"has_more":false,"returned_nodes":4,"returned_edges":0,"page_offset":0
            """.trimIndent()
        )
        val selected = calls(indexed(), architecture).associateBy { it.arguments["action"] }
        assertEquals(JsonPrimitive("src/Selected.kt"), selected[JsonPrimitive("query")]?.arguments?.get("query"))
        assertEquals(JsonPrimitive("selected-file"), selected[JsonPrimitive("node")]?.arguments?.get("symbol"))
        assertNull(selected[JsonPrimitive("path")])
        assertNull(selected[JsonPrimitive("contracts")])
    }

    @Test fun diagnoseUsesOnlyObservedLogsForTheExactRevision() {
        fun logs(head: String) = json("""{"binding":"task","repository":"owner/repo","trusted":true,"success":true,"tool":"github_ci","arguments":{"action":"logs","expected_head_sha":"$head"},"result":{"excerpts":[{"line":1,"text":"error in src/Producer.kt"}]}}""")
        assertTrue(calls(indexed().fromSource("gateway"), logs("b".repeat(40))).none { it.arguments["action"] == JsonPrimitive("diagnose") })
        val diagnose = calls(indexed().fromSource("gateway"), logs(sha)).single { it.arguments["action"] == JsonPrimitive("diagnose") }
        assertEquals(json("""{"log":"error in src/Producer.kt"}"""), diagnose.arguments["options"])
    }

    @Test fun phonePreparationKeepsSupportedReadsWithoutSchedulingGatewayOnlyAnalysis() {
        val architecture = graph("architecture", """"nodes":[{"id":"consumer","path":"src/Consumer.kt"},{"id":"producer","path":"src/Producer.kt"}],"edges":[{"source":"consumer","target":"producer","relation":"depends_on"}]""")
        val query = graph("query", """"nodes":[{"id":"consumer","path":"src/Consumer.kt"},{"id":"producer","path":"src/Producer.kt"}],"edges":[{"source":"consumer","target":"producer","relation":"call_candidate"}]""")
        val logs = json("""{"binding":"task","repository":"owner/repo","trusted":true,"success":true,"tool":"github_ci","arguments":{"action":"logs","expected_head_sha":"$sha"},"result":{"excerpts":[{"text":"error in src/Consumer.kt"}]}}""")
        for (source in listOf(null, "phone")) {
            fun selected(receipt: JsonObject) = if (source == null) receipt else receipt.fromSource(source)
            val initial = calls(selected(indexed()))
            assertEquals(setOf("architecture", "metrics"), initial.map { (it.arguments["action"] as JsonPrimitive).content }.toSet())
            val reads = calls(selected(indexed()), selected(architecture), selected(query), logs)
            assertEquals(setOf("metrics", "node", "callers", "callees", "impact", "path"), reads.map { (it.arguments["action"] as JsonPrimitive).content }.toSet())
            assertTrue((initial + reads).all { it.arguments["map_source"] == source?.let(::JsonPrimitive) })
        }
        val gateway = calls(indexed().fromSource("gateway"), architecture.fromSource("gateway"), query.fromSource("gateway"), logs)
        val gatewayActions = gateway.map { (it.arguments["action"] as JsonPrimitive).content }.toSet()
        assertTrue(gatewayActions.containsAll(listOf("notes", "requirements", "wiki", "prs", "contracts", "diagnose")))
        assertTrue(gateway.all { it.arguments["map_source"] == JsonPrimitive("gateway") })
    }

    @Test fun partialIndexStaysBlockedWithItsContinuationAndPreservesVerificationBudget() {
        val partial = graph("index", """"has_more":true,"index_cursor":"next"""")
        val receipts = linkedMapOf("selected" to status(), "graph" to missing(), "index" to partial)
        val row = GitHubTestChecklist.rows(receipts, listOf(tool), "test all tools").filterIsInstance<JsonObject>().single { it["id"] == JsonPrimitive("repository_graph:index") }
        assertEquals(JsonPrimitive("BLOCKED"), row["status"])
        assertEquals(JsonPrimitive("CONTINUATION_REQUIRED"), row["blocker_code"])
        assertEquals(JsonPrimitive("PARTIAL"), row["inventory_status"])
        assertEquals(json("""{"action":"index","options":{"index_cursor":"next"}}"""), (row["next_call"] as? JsonObject)?.get("arguments"))
        assertNull(GitHubTestChecklist.nextCall("test all tools", listOf(tool), receipts, remainingToolCalls = 0))
        val continuation = json("""{"action":"index","options":{"index_cursor":"next"}}""")
        assertEquals(continuation, GitHubTestChecklist.nextCall("test all tools", listOf(tool), receipts, remainingToolCalls = 2)?.arguments)
        val staged = json("""{"binding":"task","repository":"owner/repo","trusted":true,"success":true,"tool":"github_write","arguments":{},"result":{"status":"STAGED","stage_id":"graph-proof","committed":false}}""")
        val observed = receipts + ("staged" to staged)
        val contract = json("""{"tool_call_limit":32,"acceptance_criteria":["Run validation tests"]}""")
        val budget = GitHubChecklistBudget.checkpoint(observed, current = 3, acceptedContract = contract)
        assertEquals(JsonPrimitive(GitHubChecklistBudget.VERIFICATION_RESERVE), budget["verification_reserve"])
        val reserve = (budget.getValue("verification_reserve") as JsonPrimitive).content.toInt()
        assertNull(GitHubTestChecklist.nextCall("test all tools", listOf(tool), observed, remainingToolCalls = reserve, verificationReserve = reserve))
        assertEquals(continuation, GitHubTestChecklist.nextCall("test all tools", listOf(tool), observed, remainingToolCalls = reserve + 1, verificationReserve = reserve)?.arguments)
        val withoutSelected = receipts - "selected"
        assertNull(GitHubTestChecklist.nextCall("test all tools", listOf(tool), withoutSelected, remainingToolCalls = 3))
        val cachedSelected = JsonObject(status() + ("evidence_origin" to JsonPrimitive("CACHED")))
        assertNull(GitHubTestChecklist.nextCall("test all tools", listOf(tool), withoutSelected + ("selected" to cachedSelected), remainingToolCalls = 3))
        assertTrue(GitHubSelfTestGraph.incomplete("query", graph("query", """"status":"NOT_INDEXED"""")))
        assertFalse(GitHubSelfTestGraph.incomplete("status", missing()))
        val before = GitHubTestChecklist.rows(mapOf("selected" to status(), "graph" to missing()), listOf(tool), "test all tools").filterIsInstance<JsonObject>().single { it["id"] == JsonPrimitive("repository_graph:query") }
        assertTrue((before["required_inputs"] as JsonArray).toString().contains("action=index"))
    }
}
