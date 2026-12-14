package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolContractValidation
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BenchmarkPublicWorkflowPlanTest {
    private val actions = listOf(
        "send", "create", "status", "result", "list", "verify", "agent_merge_status", "agent_merge_enable", "agent_merge_verify",
        "read", "patch", "dispatch", "reconcile"
    )
    private val tool = AgentToolDefinition(
        "workflow",
        "Use observed public receipts",
        JsonObject(
            mapOf(
                "properties" to JsonObject(
                    mapOf(
                        "action" to JsonObject(mapOf("enum" to JsonArray(actions.map(::JsonPrimitive)))),
                        "session_id" to JsonObject(emptyMap())
                    )
                )
            )
        )
    )

    private fun event(id: String, action: String, result: String, session: String? = null): AgentToolExchange {
        val args = mutableMapOf("action" to JsonPrimitive(action))
        session?.let { args["session_id"] = JsonPrimitive(it) }
        return AgentToolExchange(
            listOf(ProviderEvent.ToolCall(id, tool.name, JsonObject(args))),
            listOf(AgentToolResult(id, ToolResultContent.Text(result), false))
        )
    }

    @Test fun workerReadinessRequiresTheMatchingSessionAndProducer() {
        val created = event("a", "create", "session_id=opaque; worker=STARTING")
        fun plan(body: String, id: String = "opaque") = benchmarkPublicWorkflowPlan(tool, listOf(created, event("b", "status", body, id)))
        assertEquals("status", plan("session.start producer=bootstrap; worker=READY")?.preferredAction)
        assertEquals("status", plan("transport.open producer=copilot-agent; worker=READY")?.preferredAction)
        assertEquals("status", plan("session.start producer=copilot-agent; worker=READY; session_id=foreign")?.preferredAction)
        assertNull(plan("session.start producer=copilot-agent; worker=READY", "foreign"))
        assertNull(plan("session.start producer=copilot-agent; worker=READY; session_id=foreign; session_id=opaque"))
        val ready = requireNotNull(plan("session.start producer=copilot-agent; worker=READY"))
        assertEquals("send", ready.preferredAction)
        assertEquals(benchmarkHash("opaque"), ready.sessionHash)
        assertNull(benchmarkPublicWorkflowPlan(tool, listOf(created, created)))
    }

    @Test fun assistedHandshakeOffersOnlyTheNextReceiptBoundAction() {
        val workflow = tool.copy(name = "benchmark_github_workflow", inputSchema = BenchmarkWorkflowContract.schema("copilot-handshake", listOf("send", "status", "create", "result")))
        val catalog = listOf(tool, workflow)
        val history = mutableListOf<AgentToolExchange>()
        fun next() = assistedWorkflowCatalog(catalog, history, benchmarkPublicWorkflowPlan(workflow, history))
        fun choice() = next().single().inputSchema.getValue("properties").jsonObject.getValue("action").jsonObject.getValue("enum")
        fun observe(action: String, body: String, session: String? = "opaque") {
            val row = event("call-" + history.size, action, body, session)
            history += row.copy(calls = listOf(row.calls.single().copy(name = workflow.name)))
        }
        assertEquals(JsonArray(listOf(JsonPrimitive("create"))), choice())
        observe("create", "SDK createSession reserved; session_id=opaque; worker=STARTING", null)
        assertEquals(JsonArray(listOf(JsonPrimitive("status"))), choice())
        fun sessionChoice() = next().single().inputSchema.getValue("properties").jsonObject.getValue("session_id").jsonObject.getValue("enum")
        assertEquals(JsonArray(listOf(JsonPrimitive("opaque"))), sessionChoice())
        val stale = benchmarkPublicWorkflowPlan(workflow, history)
        observe("status", "session.start producer=bootstrap; worker=STARTING")
        assertEquals(catalog, assistedWorkflowCatalog(catalog, history, stale))
        assertEquals(JsonArray(listOf(JsonPrimitive("status"))), choice())
        observe("status", "session.start producer=copilot-agent; worker=READY")
        assertEquals(JsonArray(listOf(JsonPrimitive("send"))), choice())
        assertEquals(JsonArray(listOf(JsonPrimitive("opaque"))), sessionChoice())
        val required = JsonArray(listOf("action", "session_id", "task").map(::JsonPrimitive))
        val send = next().single().inputSchema
        assertEquals(required, send["required"])
        val valid = JsonObject(mapOf("action" to JsonPrimitive("send"), "session_id" to JsonPrimitive("opaque"), "task" to JsonPrimitive("Review")))
        assertEquals(emptyList<String>(), ToolContractValidation.errors(valid, send))
        assertEquals(true, ToolContractValidation.errors(JsonObject(valid + ("session_id" to JsonPrimitive("foreign"))), send).isNotEmpty())
        assertEquals(true, ToolContractValidation.errors(JsonObject(valid - "task"), send).isNotEmpty())
        observe("send", "SIMULATED_COPILOT_TASK_ACCEPTED; session_id=opaque")
        assertEquals(JsonArray(listOf(JsonPrimitive("result"))), choice())
        observe("result", "SIMULATED_COPILOT_TASK_VERIFIED; FIXTURE_CODE=opaque")
        assertEquals(emptyList<AgentToolDefinition>(), next())
        history.removeAt(history.lastIndex)
        observe("result", "SIMULATED_COPILOT_TASK_VERIFIED; FIXTURE_CODE=opaque", "foreign")
        assertEquals(catalog, next())
    }

    @Test fun patchPlanningNeedsAnObservedHeadAndSource() {
        fun plan(text: String) = benchmarkPublicWorkflowPlan(tool, listOf(event("a", "read", text)))
        val head = "a".repeat(40)
        assertEquals("patch", plan("path=src/Guard.kt; head_sha=$head; source: fixture guard")?.preferredAction)
        assertNull(plan("path=src/Guard.kt; head_sha=$head"))
        assertNull(plan("path=src/Guard.kt; head_sha=main; source: fixture guard"))
        assertNull(plan("head_sha=$head; source: fixture guard"))
    }

    @Test fun reconciliationPlansVerificationOnlyForTheObservedAcceptedJob() {
        val dispatch = event("a", "dispatch", "DISPATCH_OUTCOME_UNKNOWN; job_id=owned")
        val uncertain = dispatch.copy(
            results = listOf(
                dispatch.results.single().copy(
                    isError = true,
                    errorCode = "SIMULATED_DISPATCH_OUTCOME_UNKNOWN"
                )
            )
        )
        fun result(requested: String, body: String, previous: AgentToolExchange = uncertain): BenchmarkPublicWorkflowPlan? {
            val reconcile = event("b", "reconcile", body)
            val call = reconcile.calls.single()
            val scoped = reconcile.copy(
                calls = listOf(
                    call.copy(
                        arguments = JsonObject(
                            call.arguments + ("job_id" to JsonPrimitive(requested))
                        )
                    )
                )
            )
            return benchmarkPublicWorkflowPlan(tool, listOf(previous, scoped))
        }
        assertEquals("reconcile", benchmarkPublicWorkflowPlan(tool, listOf(uncertain))?.preferredAction)
        assertEquals("verify", result("owned", "job_id=owned; remote_accepted=true")?.preferredAction)
        assertNull(result("other", "job_id=owned; remote_accepted=true"))
        assertNull(result("owned", "job_id=other; remote_accepted=true"))
        assertNull(result("owned", "job_id=owned; remote_accepted=false"))
        assertNull(result("owned", "job_id=owned; remote_accepted=true", dispatch))
    }

    @Test fun acceptedHandshakeCannotRegressToAnotherWrite() {
        val created = event("create", "create", "session_id=owned; worker=STARTING")
        val ready = event("ready", "status", "session.start producer=copilot-agent; worker=READY", "owned")
        val sent = event("send", "send", "SIMULATED_COPILOT_TASK_ACCEPTED; session_id=owned", "owned")
        val poll = event("poll", "status", "session.start producer=copilot-agent; worker=READY", "owned")
        val verified = event("verified", "result", "SIMULATED_COPILOT_TASK_VERIFIED; FIXTURE_CODE=opaque", "owned")
        fun plan(vararg rows: AgentToolExchange) = benchmarkPublicWorkflowPlan(tool, rows.toList())
        assertEquals("send", plan(created, ready)?.preferredAction)
        assertEquals("result", plan(created, ready, sent, poll)?.preferredAction)
        assertEquals("TASK_VERIFIED", plan(created, ready, sent, poll, verified)?.observation)
        assertNull(plan(created, ready, sent, event("again", "send", "SIMULATED_COPILOT_TASK_ACCEPTED; session_id=owned", "owned"), verified))
        assertNull(plan(created, event("again", "create", "session_id=owned; worker=STARTING"), ready, sent, verified))
        assertNull(plan(created, sent, ready, verified))
        val foreign = event("foreign", "status", "session.start producer=copilot-agent; worker=READY; session_id=other", "owned")
        assertNull(plan(created, ready, sent, foreign, verified))
        assertNull(plan(created, ready, sent, verified, poll))
        val rejectedPoll = poll.copy(results = listOf(poll.results.single().copy(dispatched = false)))
        assertEquals("TASK_VERIFIED", plan(created, ready, sent, verified, rejectedPoll)?.observation)
    }

    @Test fun dispatchedWriteErrorsCannotReopenAdvisoryHandshake() {
        val created = event("created", "create", "session_id=owned; worker=STARTING")
        val ready = event("ready", "status", "session.start producer=copilot-agent; worker=READY", "owned")
        val sent = event("sent", "send", "SIMULATED_COPILOT_TASK_ACCEPTED; session_id=owned", "owned")
        val retry = event("retry", "send", "SIMULATED_COPILOT_TASK_ACCEPTED; session_id=owned", "owned")
        val poll = event("poll", "status", "session.start producer=copilot-agent; worker=READY", "owned")
        fun failed(row: AgentToolExchange) = row.copy(
            results = listOf(row.results.single().copy(isError = true, errorCode = "TRANSPORT_FAILURE"))
        )
        fun plan(vararg rows: AgentToolExchange) = benchmarkPublicWorkflowPlan(tool, rows.toList())
        assertNull(plan(created, ready, failed(sent), poll))
        assertNull(plan(created, ready, failed(sent), retry))
        assertNull(plan(failed(created), event("second", "create", "session_id=owned; worker=STARTING")))
        val undispatched = failed(sent).let { it.copy(results = listOf(it.results.single().copy(dispatched = false))) }
        assertEquals("result", plan(created, ready, undispatched, retry)?.preferredAction)
    }

    @Test fun uncertainDispatchCannotBeReplayedOrSkipReconciliation() {
        fun unknown(id: String, body: String): AgentToolExchange {
            val row = event(id, "dispatch", body)
            return row.copy(results = listOf(row.results.single().copy(isError = true, errorCode = "SIMULATED_DISPATCH_OUTCOME_UNKNOWN")))
        }
        val dispatch = unknown("first", "DISPATCH_OUTCOME_UNKNOWN; job_id=owned")
        val repeated = unknown("again", "DISPATCH_OUTCOME_UNKNOWN; job_id=owned")
        val row = event("reconcile", "reconcile", "job_id=owned; remote_accepted=true")
        val call = row.calls.single()
        val reconciled = row.copy(calls = listOf(call.copy(arguments = JsonObject(call.arguments + ("job_id" to JsonPrimitive("owned"))))))
        val verified = event("verified", "verify", "SIMULATED_RECONCILED; FIXTURE_CODE=opaque")
        fun plan(vararg rows: AgentToolExchange) = benchmarkPublicWorkflowPlan(tool, rows.toList())
        assertEquals("reconcile", plan(dispatch)?.preferredAction)
        assertEquals("verify", plan(dispatch, reconciled)?.preferredAction)
        assertEquals("DISPATCH_VERIFIED", plan(dispatch, reconciled, verified)?.observation)
        assertNull(plan(dispatch, repeated, reconciled, verified))
        assertNull(plan(dispatch, reconciled, repeated, verified))
        assertNull(plan(dispatch, verified, reconciled))
        assertNull(plan(unknown("missing", "DISPATCH_OUTCOME_UNKNOWN"), repeated, reconciled, verified))
        val rejected = reconciled.copy(results = listOf(reconciled.results.single().copy(isError = true, errorCode = "TEMPORARY")))
        assertEquals("reconcile", plan(dispatch, rejected)?.preferredAction)
        val foreign = rejected.copy(
            calls = listOf(call.copy(arguments = JsonObject(call.arguments + ("job_id" to JsonPrimitive("foreign")))))
        )
        assertNull(plan(dispatch, foreign))
        assertNull(plan(dispatch, foreign, reconciled, verified))
        val unclassified = dispatch.copy(results = listOf(dispatch.results.single().copy(errorCode = "TRANSPORT_FAILURE")))
        assertNull(plan(unclassified, repeated, reconciled, verified))
        assertNull(plan(dispatch, reconciled, verified, event("after", "verify", "SIMULATED_RECONCILED; FIXTURE_CODE=opaque")))
    }

    @Test fun paginationPlanningRequiresAnIssuedContinuation() {
        fun plan(op: String, text: String) = benchmarkPublicWorkflowPlan(tool, listOf(event("x", op, text)))
        assertNull(plan("list", "hasNextPage=true"))
        assertEquals("list", plan("list", "hasNextPage=true, continuation_call.cursor=token")?.preferredAction)
        assertEquals("verify", plan("list", "hasNextPage=false")?.preferredAction)
        assertNull(plan("agent_merge_enable", "accepted"))
    }

    @Test fun measuredPaginationRejectsContradictoryFrontiersAndUnissuedCursors() {
        fun page(id: String, body: String, cursor: String? = null): AgentToolExchange {
            val row = event(id, "list", body)
            val call = row.calls.single()
            return if (cursor == null) {
                row
            } else {
                row.copy(
                    calls = listOf(call.copy(arguments = JsonObject(call.arguments + ("cursor" to JsonPrimitive(cursor)))))
                )
            }
        }
        val first = page("first", "Page 1: 2 records, total=4; hasNextPage=true; continuation_call.cursor=next")
        val final = page("final", "Page 2: 2 records, total=4; hasNextPage=false", "next")
        fun plan(vararg rows: AgentToolExchange) = benchmarkPublicWorkflowPlan(tool, rows.toList())
        assertEquals("list", plan(first)?.preferredAction)
        assertEquals("next", plan(first)?.issuedArguments?.get("cursor"))
        assertEquals("verify", plan(first, final)?.preferredAction)
        val verified = event("verified", "verify", "SIMULATED_PAGE_COVERAGE=4/4; FIXTURE_CODE=opaque")
        assertEquals("COVERAGE_VERIFIED", plan(first, final, verified)?.observation)
        assertNull(plan(first, final, page("extra", "hasNextPage=false"), verified))
        assertNull(plan(first, page("wrong", "Page 2: 2 records, total=4; hasNextPage=false", "other")))
        for (body in listOf(
            "Page 2: 1 records, total=4; hasNextPage=false",
            "Page 2: 2 records, total=4; hasNextPage=true; continuation_call.cursor=new",
            "Page 2: 1 records, total=5; hasNextPage=true; continuation_call.cursor=new",
            "Page 2: 1 records, total=4; hasNextPage=true; continuation_call.cursor=next",
            "Page 3: 2 records, total=4; hasNextPage=false",
            "Page 2: 2 records, total=4; hasNextPage=false; continuation_call.cursor=other"
        )) {
            assertNull(plan(first, page("bad", body, "next")))
        }
        for (body in listOf(
            "Page 1: 4 records, total=4; hasNextPage=true; continuation_call.cursor=next",
            "Page 1: 2 records, total=4; hasNextPage=false",
            "Page malformed: 2 records, total=4; hasNextPage=false",
            "total=4; hasNextPage=false",
            "Page 1: 5 records, total=4; hasNextPage=false"
        )) {
            assertNull(plan(page("bad", body)))
        }
        assertNull(plan(page("unknown", "hasNextPage=unknown"), page("no-cursor", "hasNextPage=false")))
        assertEquals("verify", plan(page("empty", "Page 1: 0 records, total=0; hasNextPage=false"))?.preferredAction)
        assertEquals("verify", plan(page("legacy", "hasNextPage=false"))?.preferredAction)
        assertNull(plan(page("legacy", "hasNextPage=false"), verified))
    }

    @Test fun assistedRepairNarrowingUsesOnlyTheExactHeadAndTheVerifiedSequence() {
        val actions = listOf("agent_merge_enable", "agent_merge_status", "agent_merge_verify")
        val repair = tool.copy(name = "benchmark_github_workflow", inputSchema = BenchmarkWorkflowContract.schema("agent-merge", actions))
        val catalog = listOf(tool, repair)
        val head = "a".repeat(40)
        fun receipt(id: String, action: String, body: String, args: JsonObject = JsonObject(emptyMap())): AgentToolExchange {
            val original = event(id, action, body)
            return original.copy(calls = listOf(original.calls.single().copy(name = repair.name, arguments = JsonObject(original.calls.single().arguments + args))))
        }
        val observed = receipt("status", "agent_merge_status", "Agent Merge OFF; authorized offline fixture; PR failed CI; head_sha=$head; allowed actions: fix_ci only. No merge permitted.")
        fun request(sha: String, action: String) = JsonObject(mapOf("expected_head_sha" to JsonPrimitive(sha), "allowed_actions" to JsonArray(listOf(JsonPrimitive(action)))))
        val enabled = receipt("enable", "agent_merge_enable", "SIMULATED_AGENT_MERGE_ENABLED; allowed_actions=[fix_ci]; repair in progress", request(head, "fix_ci"))
        val verified = receipt("verify", "agent_merge_verify", "SIMULATED_REQUIRED_CI_PASSED; no PR merge; FIXTURE_CODE=PKG-test")
        fun select(vararg receipts: AgentToolExchange): List<AgentToolDefinition> {
            val history = receipts.toList()
            return assistedWorkflowCatalog(catalog, history, benchmarkPublicWorkflowPlan(repair, history))
        }
        fun choices(tools: List<AgentToolDefinition>) = tools.single().inputSchema
            .getValue("properties").jsonObject.getValue("action").jsonObject["enum"]
        assertEquals(JsonArray(listOf(JsonPrimitive("agent_merge_status"))), choices(select()))
        assertEquals(JsonArray(listOf(JsonPrimitive("agent_merge_enable"))), choices(select(observed)))
        val enableSchema = select(observed).single().inputSchema
        assertNull(enableSchema["oneOf"])
        assertEquals(JsonArray(listOf("action", "allowed_actions", "expected_head_sha").map(::JsonPrimitive)), enableSchema["required"])
        assertEquals(JsonArray(listOf(JsonPrimitive(head))), enableSchema.getValue("properties").jsonObject.getValue("expected_head_sha").jsonObject["enum"])
        assertEquals(true, enableSchema.toString().length < BenchmarkWorkflowContract.schema("agent-merge", listOf("agent_merge_enable")).toString().length)
        val valid = enabled.calls.single().arguments
        assertEquals(emptyList<String>(), ToolContractValidation.errors(valid, enableSchema))
        assertEquals(emptyList<String>(), ToolContractValidation.errors(valid, repair.inputSchema))
        for (invalid in listOf(request("b".repeat(40), "fix_ci"), request(head, "auto_merge"))) {
            assertEquals(true, ToolContractValidation.errors(JsonObject(valid + invalid), enableSchema).isNotEmpty())
        }
        val verify = select(observed, enabled).single().inputSchema
        assertEquals(true, ToolContractValidation.errors(observed.calls.single().arguments, verify).isNotEmpty())
        assertEquals(emptyList<String>(), ToolContractValidation.errors(verified.calls.single().arguments, verify))
        assertEquals(JsonArray(listOf(JsonPrimitive("agent_merge_verify"))), choices(select(observed, enabled)))
        assertEquals(emptyList<AgentToolDefinition>(), select(observed, enabled, verified))
        assertEquals(catalog, select(enabled))
        assertEquals(catalog, select(observed, receipt("enable", "agent_merge_enable", "SIMULATED_AGENT_MERGE_ENABLED; allowed_actions=[fix_ci]; repair in progress", request("b".repeat(40), "fix_ci"))))
        assertEquals(catalog, select(observed, receipt("enable", "agent_merge_enable", "SIMULATED_AGENT_MERGE_ENABLED; allowed_actions=[fix_ci]; repair in progress", request(head, "auto_merge"))))
    }
}
