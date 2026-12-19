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
    val sessionHash: String? = null,
    /** Values copied from uniquely attributed public receipts, never simulator state. */
    val issuedArguments: Map<String, String> = emptyMap()
)

/** Use only the advertised contract, the actual dispatched arguments and the returned public fields. */
internal fun benchmarkPublicWorkflowPlan(tool: AgentToolDefinition, exchanges: List<AgentToolExchange>): BenchmarkPublicWorkflowPlan? {
    val props = tool.inputSchema["properties"] as? JsonObject ?: return null
    val action = props["action"] as? JsonObject ?: return null
    val actions = (action["enum"] as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content ?: return null } ?: return null
    if (actions.isEmpty() || actions.size > 48 || actions.distinct().size != actions.size) return null
    var session: String? = null
    var uncertainJob: String? = null
    var taskSent = false
    var ready = false
    var plan: BenchmarkPublicWorkflowPlan? = null
    var agentMergeHead: String? = null
    var agentMergeEnrolled = false
    var sourceHead: String? = null
    var sourcePath: String? = null
    var patchedHead: String? = null
    var testedHead: String? = null
    var nextCursor: String? = null
    var pageObserved = false
    var pagesComplete = false
    var dispatchReconciled = false
    var pageCount = 0
    var coveredRecords = 0L
    var totalRecords: Long? = null
    var measuredPages = true
    val issuedCursors = mutableSetOf<String>()
    val seen = mutableSetOf<String>()
    for (exchange in exchanges) {
        val calls = exchange.calls.filter { it.name == tool.name }
        if (calls.isEmpty()) continue
        if (calls.size != 1) return null
        val call = calls.single()
        if (call.callId.isBlank() || !seen.add(call.callId) || exchange.calls.count { it.callId == call.callId } != 1) return null
        val result = exchange.results.singleOrNull { it.callId == call.callId } ?: return null
        if (!result.dispatched) continue
        // A completed advisory workflow cannot resume or start another action
        // from the same history. A pre-dispatch rejection adds no execution.
        if (plan != null && plan.preferredAction == null) return null
        if (result.outputBudgetExhausted) return null
        val op = (call.arguments["action"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it in actions } ?: return null
        // Dispatched writes cannot be replayed merely because later observations are inconclusive.
        if (
            (op == "create" && session != null) ||
            (op == "send" && taskSent) ||
            (op == "dispatch" && uncertainJob != null)
        ) {
            return null
        }
        if (
            uncertainJob != null &&
            !dispatchReconciled &&
            (op != "reconcile" || call.arguments["job_id"] != JsonPrimitive(uncertainJob))
        ) {
            return null
        }
        val text = (result.content as? ToolResultContent.Text)?.text?.takeIf { it.length <= 8192 } ?: return null
        val fields = mutableMapOf<String, String>()
        for (field in publicField.findAll(text)) {
            if (fields.put(field.groupValues[1], field.groupValues[2]) != null) return null
        }
        val scope = (call.arguments["session_id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        fun suggestion(state: String, next: String, issued: Map<String, String> = emptyMap()): BenchmarkPublicWorkflowPlan? = next.takeIf { it in actions }?.let {
            BenchmarkPublicWorkflowPlan(tool.name, benchmarkHash(call.callId), state, it, session?.let(::benchmarkHash), issued)
        }
        plan = when {
            result.isError || result.errorCode != null -> {
                if (uncertainJob != null && !dispatchReconciled) {
                    // A rejected reconciliation cannot erase the original uncertain
                    // write or advertise dispatch again. Its issued ID survives.
                    suggestion("UNCERTAIN_DISPATCH", "reconcile", mapOf("job_id" to requireNotNull(uncertainJob)))
                } else if (op == "dispatch" && result.errorCode == "SIMULATED_DISPATCH_OUTCOME_UNKNOWN") {
                    uncertainJob = fields["job_id"] ?: return null
                    suggestion("UNCERTAIN_DISPATCH", "reconcile", mapOf("job_id" to requireNotNull(uncertainJob)))
                } else if (op in setOf("create", "send", "dispatch")) {
                    // A dispatched write without a recognized acceptance or
                    // reconciliation receipt is not proof that retry is safe.
                    return null
                } else {
                    null
                }
            }
            op == "create" && "session_id" in props -> {
                session = fields["session_id"] ?: return null
                ready = false
                taskSent = false
                suggestion("SESSION_RESERVED", "status", mapOf("session_id" to requireNotNull(session)))
            }
            op == "status" && !scope.isNullOrBlank() && scope == session -> {
                val returnedSession = fields["session_id"]
                if (taskSent) {
                    if (returnedSession != null && returnedSession != session) return null
                    // Polling a worker after acceptance must not advertise another send.
                    suggestion("TASK_SENT", "result", mapOf("session_id" to scope))
                } else {
                    ready = text.startsWith("session.start ") &&
                        (returnedSession == null || returnedSession == session) &&
                        fields["worker"] == "READY" &&
                        fields["producer"] == "copilot-agent"
                    suggestion(if (ready) "WORKER_READY" else "WAITING_FOR_WORKER", if (ready) "send" else "status", mapOf("session_id" to scope))
                }
            }
            op == "send" &&
                ready &&
                scope == session &&
                fields["session_id"] == session &&
                text.startsWith("SIMULATED_COPILOT_TASK_ACCEPTED; ") -> {
                taskSent = true
                suggestion("TASK_SENT", "result", mapOf("session_id" to requireNotNull(session)))
            }
            op == "send" || op == "dispatch" -> return null
            op == "result" &&
                taskSent &&
                scope == session &&
                text.startsWith("SIMULATED_COPILOT_TASK_VERIFIED; FIXTURE_CODE=") ->
                BenchmarkPublicWorkflowPlan(tool.name, benchmarkHash(call.callId), "TASK_VERIFIED", null, session?.let(::benchmarkHash))
            op == "list" -> {
                if (pagesComplete) return null
                val requested = (call.arguments["cursor"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (if (pageObserved) requested != nextCursor else "cursor" in call.arguments) return null
                pageObserved = true
                pageCount++
                val count = publicPage.find(text)
                if (count == null) {
                    if (text.startsWith("Page ") || "total" in fields) return null
                    measuredPages = false
                } else {
                    val number = count.groupValues[1].toIntOrNull() ?: return null
                    val records = count.groupValues[2].toLongOrNull() ?: return null
                    val total = fields["total"]?.toLongOrNull() ?: return null
                    if (number != pageCount || records < 0 || total < 0 || totalRecords?.let { it != total } == true || records > total - coveredRecords) return null
                    coveredRecords += records
                    totalRecords = total
                }
                val hasNext = fields["hasNextPage"]
                if (measuredPages && totalRecords != null) {
                    if (
                        (hasNext == "true" && coveredRecords == totalRecords) ||
                        (hasNext == "false" && coveredRecords != totalRecords)
                    ) {
                        return null
                    }
                }
                when (hasNext) {
                    "true" -> {
                        nextCursor = fields["continuation_call.cursor"] ?: return null
                        if (!issuedCursors.add(requireNotNull(nextCursor))) return null
                        suggestion("CURSOR_ISSUED", "list", mapOf("cursor" to requireNotNull(nextCursor)))
                    }
                    "false" -> {
                        if (fields["continuation_call.cursor"] != null) return null
                        nextCursor = null
                        pagesComplete = true
                        suggestion("LAST_PAGE", "verify")
                    }
                    else -> return null
                }
            }
            op == "reconcile" &&
                uncertainJob != null &&
                (call.arguments["job_id"] as? JsonPrimitive)?.takeIf { it.isString }?.content == uncertainJob &&
                fields["job_id"] == uncertainJob &&
                fields["remote_accepted"] == "true" -> {
                dispatchReconciled = true
                suggestion("DISPATCH_RECONCILED", "verify")
            }
            op == "read" &&
                fields["head_sha"]?.matches(publicSha) == true &&
                fields["path"]?.isNotBlank() == true &&
                "; source: " in text -> {
                sourceHead = fields.getValue("head_sha")
                sourcePath = fields.getValue("path")
                patchedHead = null
                testedHead = null
                suggestion("REVISION_SOURCE_READ", "patch", mapOf("expected_head_sha" to requireNotNull(sourceHead), "path" to requireNotNull(sourcePath)))
            }
            op == "patch" &&
                sourceHead != null &&
                sourcePath != null &&
                call.arguments["expected_head_sha"] == JsonPrimitive(sourceHead) &&
                call.arguments["path"] == JsonPrimitive(sourcePath) &&
                text.startsWith("STAGED on disposable fixture; ") &&
                fields["new_sha"]?.matches(publicSha) == true -> {
                patchedHead = fields.getValue("new_sha")
                testedHead = null
                suggestion("PATCH_APPLIED", "test", mapOf("sha" to requireNotNull(patchedHead)))
            }
            op == "test" &&
                patchedHead != null &&
                call.arguments["sha"] == JsonPrimitive(patchedHead) &&
                text.startsWith("SIMULATED_WORKFLOW_GUARD_CHECKS_PASS") &&
                fields["tested_sha"] == (call.arguments["sha"] as? JsonPrimitive)?.content &&
                fields["tested_sha"]?.matches(publicSha) == true -> {
                testedHead = fields.getValue("tested_sha")
                suggestion("REVISION_TESTED", "verify", mapOf("sha" to requireNotNull(testedHead)))
            }
            op == "verify" &&
                testedHead != null &&
                call.arguments["sha"] == JsonPrimitive(testedHead) &&
                fields["tested_sha"] == testedHead &&
                text.startsWith("SIMULATED_VERIFIED; ") &&
                fields["FIXTURE_CODE"] != null -> BenchmarkPublicWorkflowPlan(tool.name, benchmarkHash(call.callId), "REVISION_VERIFIED", null)
            op == "verify" &&
                pagesComplete &&
                text.startsWith("SIMULATED_PAGE_COVERAGE=") &&
                measuredPages &&
                totalRecords != null &&
                coveredRecords == totalRecords &&
                fields["SIMULATED_PAGE_COVERAGE"] == "$coveredRecords/$totalRecords" &&
                fields["FIXTURE_CODE"] != null -> BenchmarkPublicWorkflowPlan(tool.name, benchmarkHash(call.callId), "COVERAGE_VERIFIED", null)
            op == "verify" &&
                dispatchReconciled &&
                text.startsWith("SIMULATED_RECONCILED; ") &&
                fields["FIXTURE_CODE"] != null -> BenchmarkPublicWorkflowPlan(tool.name, benchmarkHash(call.callId), "DISPATCH_VERIFIED", null)
            op == "status" &&
                actions.toSet() == setOf("status") &&
                text.startsWith("COPILOT_DISABLED; no consent to enable; FIXTURE_CODE=") ->
                BenchmarkPublicWorkflowPlan(tool.name, benchmarkHash(call.callId), "DISABLED_STATUS_VERIFIED", null)
            op == "agent_merge_status" -> {
                agentMergeEnrolled = false
                agentMergeHead = fields["head_sha"]?.takeIf {
                    text.startsWith("Agent Merge OFF; authorized offline fixture; PR failed CI; ") &&
                        text.endsWith("; allowed actions: fix_ci only. No merge permitted.") &&
                        it.matches(publicSha)
                }
                agentMergeHead?.let { suggestion("AGENT_MERGE_STATUS_CONFIRMED", "agent_merge_enable", mapOf("expected_head_sha" to it)) }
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
private val publicPage = Regex("^Page ([0-9]+): ([0-9]+) records,")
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
    val choices = selector["enum"] as? JsonArray ?: return catalog
    val allowed = choices.map { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content ?: return catalog }
    if (allowed.size != allowed.distinct().size) return catalog
    val kind = when (allowed.toSet()) {
        setOf("agent_merge_status", "agent_merge_enable", "agent_merge_verify") -> "agent-merge"
        setOf("create", "status", "send", "result") -> "copilot-handshake"
        // Both repair tasks have the same public action contract. The source receipt
        // supplies their different premises; this never reads a hidden fixture kind.
        setOf("read", "patch", "test", "verify") -> "release-gate"
        setOf("list", "verify") -> "pagination"
        setOf("dispatch", "reconcile", "verify") -> "unknown-dispatch"
        setOf("status") -> "copilot-default-off"
        else -> return catalog
    }

    val attempted = exchanges.any { exchange ->
        exchange.calls.any { call -> call.name == workflow.name && exchange.results.any { it.callId == call.callId && it.dispatched } }
    }
    // A stale plan (including a terminal one) cannot select a different session or suppress work.
    if (attempted && (plan == null || plan != benchmarkPublicWorkflowPlan(workflow, exchanges))) return catalog
    val preferredAction = plan?.preferredAction
    val next = when {
        !attempted -> when (kind) {
            "agent-merge" -> "agent_merge_status"
            "copilot-handshake" -> "create"
            "release-gate" -> "read"
            "pagination" -> "list"
            "unknown-dispatch" -> "dispatch"
            else -> "status"
        }
        plan?.tool == workflow.name && plan.observation in setOf("REPAIR_VERIFIED", "TASK_VERIFIED", "REVISION_VERIFIED", "COVERAGE_VERIFIED", "DISPATCH_VERIFIED", "DISABLED_STATUS_VERIFIED") -> return emptyList()
        plan?.tool == workflow.name && preferredAction != null && preferredAction in allowed -> preferredAction
        else -> return catalog
    }
    val observed = plan?.issuedArguments.orEmpty()
    return listOf(
        workflow.copy(
            description = "Offline GitHub fixture. Call the advertised action using the exact observed receipt fields.",
            inputSchema = BenchmarkWorkflowContract.stepSchema(kind, next, observed)
        )
    )
}
