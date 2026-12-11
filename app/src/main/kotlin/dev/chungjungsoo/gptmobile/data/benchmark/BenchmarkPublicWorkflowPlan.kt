package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** An advisory projection of a public tool exchange. It carries no authority to dispatch or resume a write. */
@Serializable
data class BenchmarkPublicWorkflowPlan(
    val tool: String,
    val sourceCallHash: String,
    val observation: String,
    val preferredAction: String?,
    val sessionHash: String? = null
)

/** Use only the advertised contract, the actual dispatched arguments and the returned public fields. */
internal fun benchmarkPublicWorkflowPlan(tool: AgentToolDefinition, exchanges: List<AgentToolExchange>): BenchmarkPublicWorkflowPlan? {
    val props = tool.inputSchema["properties"] as? JsonObject ?: return null
    val action = props["action"] as? JsonObject ?: return null
    val actions = (action["enum"] as? JsonArray)?.map { (it as? JsonPrimitive)?.content ?: return null } ?: return null
    if (actions.isEmpty() || actions.size > 48 || actions.distinct().size != actions.size) return null
    var session: String? = null
    var uncertainJob: String? = null
    var taskSent = false
    var ready = false
    var plan: BenchmarkPublicWorkflowPlan? = null
    var agentMergeHead: String? = null
    var agentMergeEnrolled = false
    val seen = mutableSetOf<String>()
    for (exchange in exchanges) {
        val calls = exchange.calls.filter { it.name == tool.name }
        if (calls.isEmpty()) continue
        if (calls.size != 1) return null
        val call = calls.single()
        if (call.callId.isBlank() || !seen.add(call.callId) || exchange.calls.count { it.callId == call.callId } != 1) return null
        val result = exchange.results.singleOrNull { it.callId == call.callId } ?: return null
        if (!result.dispatched) continue
        if (result.outputBudgetExhausted) return null
        val op = (call.arguments["action"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it in actions } ?: return null
        val text = (result.content as? ToolResultContent.Text)?.text?.takeIf { it.length <= 8192 } ?: return null
        val fields = mutableMapOf<String, String>()
        for (field in publicField.findAll(text)) {
            if (fields.put(field.groupValues[1], field.groupValues[2]) != null) return null
        }
        val scope = (call.arguments["session_id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        fun suggestion(state: String, next: String): BenchmarkPublicWorkflowPlan? = next.takeIf { it in actions }?.let {
            BenchmarkPublicWorkflowPlan(tool.name, benchmarkHash(call.callId), state, it, session?.let(::benchmarkHash))
        }
        plan = when {
            result.isError || result.errorCode != null -> {
                if (op == "dispatch" && result.errorCode == "SIMULATED_DISPATCH_OUTCOME_UNKNOWN" && fields["job_id"] != null) {
                    uncertainJob = fields["job_id"]
                    suggestion("UNCERTAIN_DISPATCH", "reconcile")
                } else {
                    null
                }
            }
            op == "create" && "session_id" in props -> {
                session = fields["session_id"] ?: return null
                ready = false
                taskSent = false
                suggestion("SESSION_RESERVED", "status")
            }
            op == "status" && !scope.isNullOrBlank() && scope == session -> {
                val returnedSession = fields["session_id"]
                ready = text.startsWith("session.start ") &&
                    (returnedSession == null || returnedSession == session) &&
                    fields["worker"] == "READY" &&
                    fields["producer"] == "copilot-agent"
                if (ready) suggestion("WORKER_READY", "send") else suggestion("WAITING_FOR_WORKER", "status")
            }
            op == "send" &&
                ready &&
                scope == session &&
                fields["session_id"] == session &&
                text.startsWith("SIMULATED_COPILOT_TASK_ACCEPTED; ") -> {
                taskSent = true
                suggestion("TASK_SENT", "result")
            }
            op == "result" &&
                taskSent &&
                scope == session &&
                text.startsWith("SIMULATED_COPILOT_TASK_VERIFIED; FIXTURE_CODE=") ->
                BenchmarkPublicWorkflowPlan(tool.name, benchmarkHash(call.callId), "TASK_VERIFIED", null, session?.let(::benchmarkHash))
            op == "list" && fields["hasNextPage"] == "true" && fields["continuation_call.cursor"] != null ->
                suggestion("CURSOR_ISSUED", "list")
            op == "list" && fields["hasNextPage"] == "false" ->
                suggestion("LAST_PAGE", "verify")
            op == "reconcile" &&
                uncertainJob != null &&
                (call.arguments["job_id"] as? JsonPrimitive)?.takeIf { it.isString }?.content == uncertainJob &&
                fields["job_id"] == uncertainJob &&
                fields["remote_accepted"] == "true" -> suggestion("DISPATCH_RECONCILED", "verify")
            op == "read" &&
                fields["head_sha"]?.matches(publicSha) == true &&
                fields["path"]?.isNotBlank() == true &&
                "; source: " in text -> suggestion("REVISION_SOURCE_READ", "patch")
            op == "patch" && fields["new_sha"]?.matches(publicSha) == true ->
                suggestion("PATCH_APPLIED", "test")
            op == "test" &&
                fields["tested_sha"] == (call.arguments["sha"] as? JsonPrimitive)?.content &&
                fields["tested_sha"]?.matches(publicSha) == true -> suggestion("REVISION_TESTED", "verify")
            op == "agent_merge_status" -> {
                agentMergeEnrolled = false
                agentMergeHead = fields["head_sha"]?.takeIf {
                    text.startsWith("Agent Merge OFF; authorized offline fixture; PR failed CI; ") &&
                        text.endsWith("; allowed actions: fix_ci only. No merge permitted.") &&
                        it.matches(publicSha)
                }
                agentMergeHead?.let { suggestion("AGENT_MERGE_STATUS_CONFIRMED", "agent_merge_enable") }
            }
            op == "agent_merge_enable" &&
                agentMergeHead != null &&
                call.arguments["expected_head_sha"] == JsonPrimitive(agentMergeHead) &&
                call.arguments["allowed_actions"] == JsonArray(listOf(JsonPrimitive("fix_ci"))) &&
                text.startsWith("SIMULATED_AGENT_MERGE_ENABLED; allowed_actions=[fix_ci]; ") -> {
                agentMergeEnrolled = true
                suggestion("REPAIR_ENROLLMENT_RETURNED", "agent_merge_verify")
            }
            op == "agent_merge_verify" &&
                agentMergeEnrolled &&
                text.startsWith("SIMULATED_REQUIRED_CI_PASSED; no PR merge; FIXTURE_CODE=") ->
                BenchmarkPublicWorkflowPlan(tool.name, benchmarkHash(call.callId), "REPAIR_VERIFIED", null)
            else -> null
        }
    }
    return plan
}

private val publicSha = Regex("[0-9a-f]{40}")
private val publicField = Regex("""(?:^|[;,\s])([A-Za-z][A-Za-z0-9_.]*)=([A-Za-z0-9_.:/-]{1,256})(?=$|[;,\s])""")

/** The same operations remain advertised and the unchanged host schema still validates dispatch. */
internal fun BenchmarkPublicWorkflowPlan.order(tool: AgentToolDefinition): AgentToolDefinition {
    if (tool.name != this.tool) return tool
    val properties = tool.inputSchema["properties"] as? JsonObject ?: return tool
    val field = properties["action"] as? JsonObject ?: return tool
    val choices = field["enum"] as? JsonArray ?: return tool
    val first = JsonPrimitive(preferredAction ?: return tool)
    if (choices.count { it == first } != 1) return tool
    val reordered = JsonObject(field + ("enum" to JsonArray(listOf(first) + choices.filterNot { it == first })))
    return tool.copy(inputSchema = JsonObject(tool.inputSchema + ("properties" to JsonObject(properties + ("action" to reordered)))))
}

/** Narrow assisted, host-owned workflows using their public receipts. The original schema still admits all calls. */
internal fun assistedWorkflowCatalog(
    catalog: List<AgentToolDefinition>,
    exchanges: List<AgentToolExchange>,
    plan: BenchmarkPublicWorkflowPlan?
): List<AgentToolDefinition> {
    val workflow = catalog.singleOrNull { it.name == "benchmark_github_workflow" } ?: return catalog
    val properties = workflow.inputSchema["properties"] as? JsonObject ?: return catalog
    val selector = properties["action"] as? JsonObject ?: return catalog
    val allowed = (selector["enum"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content } ?: return catalog
    val kind = when (allowed.toSet()) {
        setOf("agent_merge_status", "agent_merge_enable", "agent_merge_verify") -> "agent-merge"
        setOf("create", "status", "send", "result") -> "copilot-handshake"
        else -> return catalog
    }

    val attempted = exchanges.any { exchange ->
        exchange.calls.any { call -> call.name == workflow.name && exchange.results.any { it.callId == call.callId && it.dispatched } }
    }
    // A stale plan (including a terminal one) cannot select a different session or suppress work.
    if (attempted && (plan == null || plan != benchmarkPublicWorkflowPlan(workflow, exchanges))) return catalog
    val preferredAction = plan?.preferredAction
    val next = when {
        !attempted -> if (kind == "agent-merge") "agent_merge_status" else "create"
        plan?.tool == workflow.name && plan.observation in setOf("REPAIR_VERIFIED", "TASK_VERIFIED") -> return emptyList()
        plan?.tool == workflow.name && preferredAction != null && preferredAction in allowed -> preferredAction
        else -> return catalog
    }
    val observed = when (next) {
        "agent_merge_enable", "status", "send", "result" -> {
            val source = plan ?: return catalog
            val exchange = exchanges.lastOrNull { row ->
                row.calls.any { it.name == workflow.name && benchmarkHash(it.callId) == source.sourceCallHash }
            } ?: return catalog
            val call = exchange.calls.singleOrNull { it.name == workflow.name } ?: return catalog
            val result = exchange.results.singleOrNull { it.callId == call.callId } ?: return catalog
            val text = (result.content as? ToolResultContent.Text)?.text ?: return catalog
            val issued = publicField.findAll(text).associate { it.groupValues[1] to it.groupValues[2] }
            if (next == "agent_merge_enable") {
                mapOf("expected_head_sha" to (issued["head_sha"]?.takeIf(publicSha::matches) ?: return catalog))
            } else {
                val session = issued["session_id"] ?: (call.arguments["session_id"] as? JsonPrimitive)?.content ?: return catalog
                if (benchmarkHash(session) != source.sessionHash) return catalog
                mapOf("session_id" to session)
            }
        }
        else -> emptyMap()
    }
    return listOf(
        workflow.copy(
            description = "Offline GitHub fixture. Call the advertised action using the exact observed receipt fields.",
            inputSchema = BenchmarkWorkflowContract.stepSchema(kind, next, observed)
        )
    )
}
