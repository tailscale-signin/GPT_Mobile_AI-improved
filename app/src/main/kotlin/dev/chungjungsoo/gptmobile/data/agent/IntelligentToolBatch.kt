package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.github.GitHubInventoryQuery
import dev.chungjungsoo.gptmobile.data.github.GitHubSemanticSummary
import dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary
import dev.chungjungsoo.gptmobile.data.research.ResearchTimeouts
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Scheduling metadata is local policy, never authority supplied by a model or a repository. */
internal data class ToolBatchNode(
    val call: ProviderEvent.ToolCall,
    val dependencies: Set<String>,
    val parallelRead: Boolean,
    val failureDependencies: Set<String> = dependencies,
    val schedulingLane: String = "default",
    val schedulesChildBatches: Boolean = false
)

data class ToolBatchProgress(val completed: Int, val total: Int, val active: Int, val failed: Int, val concurrency: Int, val elapsedMillis: Long) {
    val message: String get() = "Batch $completed/$total · $active running · ${total - completed - active} queued" +
        if (failed > 0) " · $failed need attention" else ""
}

internal fun parallelBatchRead(call: ProviderEvent.ToolCall, tool: AgentTool?): Boolean {
    if (tool == null || AgentToolCapability.USER_DECISION in tool.definition.capabilities) return false
    val native = if (call.name == "github") call.arguments else GitHubOperationTool.nativeArguments(call.name, call.arguments)
    // Context resolution changes the selected branch/snapshot, even when pinned.
    if ((native?.get("action") as? JsonPrimitive)?.content in setOf("resolve_context", "task_context")) return false
    if (GitHubAuthorizationBoundary.isReplayableRead(call.name, call.arguments)) return true
    return ResearchTimeouts.isAcademicRead(call.name) ||
        call.name in setOf("web_search", "read_url", "current_date", "read_file_slice")
}

/**
 * Only already requested, independently addressed native source reads can
 * accompany a local question. All other batches keep the decision barrier.
 * Admission, per-call permissions, budget and checkpointing still apply.
 */
internal fun independentQuestionReads(
    calls: List<ProviderEvent.ToolCall>,
    question: ProviderEvent.ToolCall,
    tools: Map<String, AgentTool>
): Boolean {
    if (calls.size !in 2..3 || calls.first() != question || question.name != "github_decide" || "resolution" in question.arguments) return false
    return calls.drop(1).all { call ->
        val tool = tools[call.name] ?: return@all false
        val repository = tool.definition.githubSelectedRepository ?: return@all false
        val owner = (call.arguments["owner"] as? JsonPrimitive)?.content ?: return@all false
        val repo = (call.arguments["repo"] as? JsonPrimitive)?.content ?: return@all false
        repository.equals("$owner/$repo", ignoreCase = true) &&
            GitHubOperationTool.operationName(call.name) in setOf("github_read", "github_search") &&
            GitHubOperationTool.immutableRead(call.name, call.arguments) &&
            parallelBatchRead(call, tool) &&
            "ref" !in call.arguments &&
            "evidence_id" !in call.arguments &&
            tool.definition.dependsOn.isEmpty() &&
            tool.definition.workflowLinks.none { it.sourceTool == question.name }
    }
}

/** Unknown tools and writes are barriers; independent reads on either side retain model order. */
internal fun planIntelligentBatch(calls: List<ProviderEvent.ToolCall>, tools: Map<String, AgentTool>): List<ToolBatchNode> {
    require(calls.map { it.callId }.distinct().size == calls.size)
    val nodes = mutableListOf<ToolBatchNode>()
    var barrier: String? = null
    var firstContext: ProviderEvent.ToolCall? = null
    var lastWorkspaceBarrier: String? = null
    fun action(call: ProviderEvent.ToolCall) = (call.arguments["action"] as? JsonPrimitive)?.content ?: when (GitHubOperationTool.operationName(call.name)) {
        "github_read" -> "ranges"
        "github_pr" -> "context"
        "github_ci" -> "runs"
        "github_commit" -> "commit_staged_patch"
        else -> "default"
    }
    calls.forEach { call ->
        val tool = tools[call.name]
        val read = parallelBatchRead(call, tool)
        val dependencies = mutableSetOf<String>()
        val discovery = tool != null && call.name == ProgressiveToolCatalog.NAME
        val initialContext = barrier == null &&
            tool != null &&
            GitHubOperationTool.operationName(call.name) == "github_context" &&
            action(call) in setOf("resolve", "default")
        barrier?.let(dependencies::add)
        if (!read) dependencies += nodes.map { it.call.callId }
        // Watches and local catalog selection do not change the workspace used by
        // an already-admitted read. Keep ordering and any earlier workspace barrier.
        val independentOfSelection = read &&
            barrier != lastWorkspaceBarrier &&
            (GitHubOperationTool.operationName(call.name) != null || GitHubAuthorizationBoundary.isReplayableRead(call.name, call.arguments)) &&
            "view_cursor" !in call.arguments &&
            "evidence_id" !in call.arguments
        val readBarrier = if (independentOfSelection) lastWorkspaceBarrier else barrier
        if (independentOfSelection) readBarrier?.let(dependencies::add)
        val required = when {
            discovery || initialContext -> mutableSetOf()
            read &&
                readBarrier != null &&
                readBarrier == firstContext?.callId &&
                (GitHubOperationTool.immutableRead(call.name, call.arguments) || independentlyScopedRuns(call, requireNotNull(firstContext), tools)) &&
                "evidence_id" !in call.arguments -> mutableSetOf()
            independentOfSelection -> listOfNotNull(readBarrier).toMutableSet()
            else -> dependencies.toMutableSet()
        }
        tool?.definition?.workflowLinks.orEmpty().filter { it.action == action(call) }.forEach { link ->
            nodes.lastOrNull { it.call.name == link.sourceTool && action(it.call) == link.sourceAction }?.let {
                dependencies += it.call.callId
                required += it.call.callId
            }
        }
        // Preserve ordering even for reads that carry their own target.
        nodes += ToolBatchNode(call, dependencies, read, required, toolExecutionLane(call, tool), schedulesChildBatches = tool?.coordinatesChildWork == true && tool.definition.schedulesChildBatches)
        if (initialContext) firstContext = call
        if (!read) {
            barrier = call.callId
            if (tool == null || !discovery && GitHubOperationTool.operationName(call.name) != "github_watch_checks") lastWorkspaceBarrier = call.callId
        }
    }
    return nodes
}

/** An explicitly addressed live run inventory can still execute after an initial context lookup fails. */
private fun independentlyScopedRuns(call: ProviderEvent.ToolCall, context: ProviderEvent.ToolCall, tools: Map<String, AgentTool>): Boolean {
    val args = call.arguments
    if (GitHubOperationTool.operationName(call.name) != "github_ci" || args["action"] != JsonPrimitive("runs") || "view_cursor" in args) return false
    val head = GitHubInventoryQuery.commitSha(args["head_sha"]) ?: return false
    if (listOf("commit_sha", "ref").any { it in args && GitHubInventoryQuery.commitSha(args[it]) != head }) return false
    if (call.name.substringAfter("__", "") != context.name.substringAfter("__", "")) return false
    val repository = tools[call.name]?.definition?.githubSelectedRepository ?: return false
    if (!repository.equals(tools[context.name]?.definition?.githubSelectedRepository, ignoreCase = true)) return false
    val owner = (args["owner"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() } ?: return false
    val repo = (args["repo"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() } ?: return false
    if (!repository.equals("${owner.content}/${repo.content}", ignoreCase = true)) return false
    return context.arguments.all { (key, value) ->
        when (key) {
            "action" -> value == JsonPrimitive("resolve")
            "owner", "repo", "branch" -> args[key] == value
            "ref", "commit_sha" -> GitHubInventoryQuery.commitSha(value) == head
            else -> false
        }
    }
}

/** Revalidate a previously successful selection when a new read actually depends on it. */
internal fun contextRefreshPrerequisite(
    nodes: List<ToolBatchNode>,
    admission: ToolBatchPlan,
    used: Map<String, Int>,
    exchanges: List<AgentToolExchange>,
    remaining: Int
): String? {
    val first = nodes.firstOrNull()?.call ?: return null
    if (remaining < 2 ||
        first.callId !in admission.perToolSuppressedIds ||
        GitHubOperationTool.operationName(first.name) != "github_context" ||
        (first.arguments["action"] ?: JsonPrimitive("resolve")) != JsonPrimitive("resolve") ||
        nodes.drop(1).any { !it.parallelRead }
    ) {
        return null
    }
    val admitted = admission.executable.mapTo(hashSetOf()) { it.callId }
    if (nodes.none { node ->
            first.callId in node.failureDependencies &&
                node.call.callId in admitted &&
                toolRepeatKey(node.call) !in used &&
                GitHubOperationTool.operationName(node.call.name) != null
        }
    ) {
        return null
    }
    for (exchange in exchanges.asReversed()) {
        val ids = exchange.calls.filter { it.name == first.name && it.arguments == first.arguments }.mapTo(hashSetOf()) { it.callId }
        val last = exchange.results.lastOrNull { it.callId in ids && !it.sharedResult } ?: continue
        return first.callId.takeIf { last.dispatched && !last.isError }
    }
    return null
}

/** A local revision rejection never dispatched a read. Re-open it once only after a later,
 * directly observed status confirms the bound repository and immutable SHA on the same connection. */
internal fun recoveredPinnedRead(
    nodes: List<ToolBatchNode>,
    admission: ToolBatchPlan,
    used: Map<String, Int>,
    exchanges: List<AgentToolExchange>,
    repositoryFor: (String) -> String?
): String? {
    val node = nodes.singleOrNull() ?: return null
    val call = node.call
    if (!node.parallelRead || node.dependencies.isNotEmpty() || call.callId !in admission.perToolSuppressedIds) return null
    if (GitHubOperationTool.operationName(call.name) !in setOf("github_read", "github_context", "github_ci", "github_search")) return null
    val key = toolRepeatKey(call)
    val limit = admission.repeatLimitSnapshots[call.callId]?.snapshot ?: return null
    if (limit.batchAdmissions != 0 || limit.priorAdmissions != limit.limit || used[key] != limit.limit) return null
    if ("view_cursor" in call.arguments || "evidence_id" in call.arguments) return null
    val pinFields = when (GitHubOperationTool.operationName(call.name) to call.arguments["action"]) {
        "github_context" to JsonPrimitive("checks") -> listOf("commit_sha", "ref")
        "github_ci" to JsonPrimitive("runs") -> {
            if ("head_sha" !in call.arguments && "commit_sha" !in call.arguments) return null
            listOf("commit_sha", "head_sha", "ref")
        }
        else -> listOf("commit_sha")
    }
    val pins = pinFields.filter(call.arguments::containsKey).map { field ->
        GitHubInventoryQuery.commitSha(call.arguments[field]) ?: return null
    }
    val head = pins.distinct().singleOrNull() ?: return null
    val repository = repositoryFor(call.name)?.takeIf { it.isNotBlank() } ?: return null
    val parts = repository.split('/')
    if (parts.size != 2 || parts.any(String::isBlank)) return null
    if (listOf("owner", "repo").zip(parts).any { (field, value) -> field in call.arguments && !(call.arguments[field] as? JsonPrimitive)?.content.equals(value, true) }) return null
    val contextName = "github_context" + call.name.substringAfter("__", "").takeIf(String::isNotBlank)?.let { "__$it" }.orEmpty()
    if (!repository.equals(repositoryFor(contextName), true)) return null
    var rejected = 0
    var confirmed = false
    val seen = mutableSetOf<String>()
    for (exchange in exchanges) {
        val prior = exchange.calls.filter { it.name == call.name && it.arguments == call.arguments }
        for (attempt in prior) {
            val result = exchange.results.singleOrNull { it.callId == attempt.callId } ?: return null
            if (attempt.callId == call.callId ||
                !seen.add(attempt.callId) ||
                !result.isError ||
                result.dispatched ||
                result.sharedResult ||
                result.executionReceipt?.get("requires_reconciliation") == JsonPrimitive(true) ||
                result.errorCode !in setOf("GITHUB_REF_UNAVAILABLE", "GITHUB_REPOSITORY_UNAVAILABLE")
            ) {
                return null
            }
            rejected++
            confirmed = false
        }
        if (confirmed &&
            exchange.calls.any {
                it.name.substringAfter("__", "") == call.name.substringAfter("__", "") &&
                    (!GitHubAuthorizationBoundary.isReplayableRead(it.name, it.arguments) || it.name == contextName && it.arguments["action"] == JsonPrimitive("resolve"))
            }
        ) {
            confirmed = false
        }
        // Ordering within a parallel round cannot prove a rejection preceded a repair.
        if (prior.isNotEmpty() || rejected != limit.limit || exchange.calls.size != 1) continue
        val refresh = exchange.calls.single()
        if (refresh.name != contextName || refresh.arguments["action"] !in setOf(JsonPrimitive("status"), JsonPrimitive("resolve"))) continue
        confirmed = false
        val response = exchange.results.singleOrNull { it.callId == refresh.callId } ?: continue
        val proof = response.executionReceipt ?: continue
        if (response.isError ||
            !response.dispatched ||
            response.sharedResult ||
            response.outputBudgetExhausted ||
            proof["schema"] != JsonPrimitive("github.dispatch.v1") ||
            proof["phase"] != JsonPrimitive("OBSERVED") ||
            proof["parent_result_successful"] != JsonPrimitive(true) ||
            proof["mutation_requests"] != JsonPrimitive(0) ||
            (proof["read_response_observations"] as? JsonPrimitive)?.intOrNull?.let { it > 0 } != true ||
            listOf("call_id", "saved_view_source_call_id").any { it in proof && proof[it] != JsonPrimitive(refresh.callId) }
        ) {
            continue
        }
        val scope = proof["resource_context"] as? JsonObject ?: continue
        if (!listOf("owner", "repo").zip(parts).all { (field, value) -> (scope[field] as? JsonPrimitive)?.content.equals(value, true) }) continue
        val raw = ((response.retainedContent ?: response.content) as? ToolResultContent.Json)?.value as? JsonObject ?: continue
        val data = GitHubSemanticSummary.data(raw)
        confirmed = GitHubInventoryQuery.commitSha(data["commit_sha"]) == head && raw["observationTruncated"] != JsonPrimitive(true) && data["observationTruncated"] != JsonPrimitive(true)
    }
    return call.callId.takeIf { confirmed && rejected == limit.limit }
}

/** One collection owns one window; feedback survives rounds without crossing runs or profiles. */
internal class AdaptiveBatchScope(maximum: Int, issueReadWidth: Int? = null) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<AdaptiveBatchScope>
    val window = AdaptiveBatchWindow(maximum, issueReadWidth)
}

/** Bounded AIMD window. It never exceeds the profile's existing tool budget. */
internal class AdaptiveBatchWindow(maximum: Int, private val issueReadWidth: Int? = null) {
    val maximum = maximum.coerceIn(1, 20)
    var concurrency = minOf(5, this.maximum)
        private set
    private var healthy = 0
    private data class Lane(var concurrency: Int, var healthy: Int = 0, var latency: Double = 0.0, var samples: Int = 0)
    private val lanes = linkedMapOf<String, Lane>()
    private fun lane(key: String): Lane = lanes.getOrPut(key) {
        if (lanes.size >= 128) lanes.remove(lanes.keys.first())
        Lane(GitHubRoundPolicy.initialLaneWidth(key, maximum, issueReadWidth))
    }

    fun capacity(key: String): Int = if (key == "default") concurrency else lane(key).concurrency

    fun observe(key: String, result: AgentToolResult, elapsedMillis: Long) {
        if (result.sharedResult) return
        val state = lane(key)
        val congestion = result.errorCode in setOf(
            "GITHUB_CIRCUIT_OPEN", "GITHUB_TRANSIENT_SERVER", "GITHUB_RATE_LIMITED", "RATE_LIMITED",
            "PROVIDER_RATE_LIMITED", "SERVICE_UNAVAILABLE", "NETWORK_TIMEOUT", "READ_DEADLINE", "TIMEOUT"
        )
        // Invalid arguments, authorization denials and domain failures say nothing
        // about service capacity. They cannot slow unrelated reads or train latency.
        if ((!result.dispatched || result.isError) && !congestion) return
        val slow = state.samples >= 3 && elapsedMillis > maxOf(2_000.0, state.latency * 3)
        if (congestion || slow) {
            state.concurrency = maxOf(1, state.concurrency / 2)
            state.healthy = 0
        } else if (++state.healthy >= state.concurrency) {
            val ceiling = GitHubRoundPolicy.laneCeiling(key, maximum, issueReadWidth)
            state.concurrency = minOf(ceiling, state.concurrency + 1)
            state.healthy = 0
        }
        if (!result.isError) {
            state.latency = if (state.samples++ == 0) elapsedMillis.toDouble() else state.latency * .8 + elapsedMillis * .2
        }
        if (key == "default") concurrency = state.concurrency
    }
    fun observe(failed: Boolean, elapsedMillis: Long) {
        if (failed || elapsedMillis >= 15_000) {
            concurrency = maxOf(1, concurrency / 2)
            healthy = 0
        } else if (++healthy >= concurrency) {
            concurrency = minOf(maximum, concurrency + 1)
            healthy = 0
        }
    }
}

/** Alias identity comes from the admitted tool; endpoint partitioning grants no authority. */
internal fun toolExecutionLane(call: ProviderEvent.ToolCall, tool: AgentTool?): String {
    val admitted = tool?.definition?.name ?: return "unknown"
    val family = if (admitted == "github" && call.arguments["action"] == JsonPrimitive("issue_context")) {
        "github_issue"
    } else {
        GitHubOperationTool.operationName(admitted)
    }
    if (family != null || admitted == "github") {
        return "github:${admitted.substringAfter("__", "native")}:${family ?: "native"}"
    }
    if (admitted == "read_url") {
        val host = runCatching { java.net.URI((call.arguments["url"] as? JsonPrimitive)?.content.orEmpty()).host?.lowercase() }.getOrNull()
        return "read_url:${host.orEmpty().take(253)}"
    }
    return admitted
}

/** An exempt coordinator's local children must use the same scheduler, including writes and unknown tools. */
internal class ChildBatchSchedulingScope : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ChildBatchSchedulingScope>
}

/** Bound live work; only coordinators whose children re-enter this scheduler leave its permits to those children. */
private object ToolExecutionCapacity {
    private val permits = Semaphore(20)
    suspend fun <T> run(schedulesChildBatches: Boolean, block: suspend () -> T): T =
        if (schedulesChildBatches) withContext(ChildBatchSchedulingScope()) { block() } else permits.withPermit { block() }
}

/** Completion callbacks run on the collecting coroutine, never concurrently in child workers. */
internal class IntelligentToolBatch(private val window: AdaptiveBatchWindow, private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    suspend fun execute(
        nodes: List<ToolBatchNode>,
        dispatch: suspend (ProviderEvent.ToolCall) -> AgentToolResult,
        completed: suspend (ProviderEvent.ToolCall, AgentToolResult) -> Unit,
        progress: suspend (ToolBatchProgress) -> Unit,
        restored: Map<String, AgentToolResult> = emptyMap()
    ): List<AgentToolResult> = coroutineScope {
        val batchScope = this
        val objectives = IntelligenceObjectives(nodes, restored.keys)
        val ids = nodes.mapTo(hashSetOf()) { it.call.callId }
        val barriers = nodes.filterNot { it.parallelRead }.mapTo(hashSetOf()) { it.call.callId }
        data class Completion(val node: ToolBatchNode, val result: AgentToolResult, val elapsed: Long)
        val receipts = restored.filterKeys { it in ids }.toMutableMap()
        val pending = nodes.filterNot { it.call.callId in receipts }.toMutableList()
        objectives.prioritize(pending, coroutineContext[IntelligenceSchedulingScope])
        val active = linkedMapOf<String, String>()
        val channel = Channel<Completion>(window.maximum)
        val started = now()
        // Report the lane that actually gates a homogeneous read batch. A prior
        // congestion response may have reduced it while other reads are still active.
        val singleReadLane = nodes.filter { it.parallelRead }.map { it.schedulingLane }.distinct().singleOrNull()
        suspend fun report() {
            val capacity = singleReadLane?.let(window::capacity) ?: window.concurrency
            progress(ToolBatchProgress(receipts.size, nodes.size, active.size, receipts.values.count { it.isError }, maxOf(active.size, capacity), (now() - started).coerceAtLeast(0)))
        }
        try {
            report()
            while (receipts.size < nodes.size) {
                val before = receipts.size
                for (node in pending.toList()) {
                    if (!receipts.keys.containsAll(node.dependencies)) continue
                    val failedDependencies = objectives.unmet(node, receipts)
                    if (failedDependencies.isNotEmpty()) {
                        val result = ToolDependencyDiagnostics.rejection(node.call.callId, ToolDependencyDiagnostics.State.FAILED, node.dependencies, failedDependencies, "A prerequisite failed or has an unknown outcome. This operation was not dispatched. Replan using the retained receipts.")
                        receipts[node.call.callId] = result
                        pending.remove(node)
                        completed(node.call, result)
                        continue
                    }
                    if (active.size >= window.maximum || active.values.count { it == node.schedulingLane } >= window.capacity(node.schedulingLane) || active.keys.any { it in barriers } || !node.parallelRead && active.isNotEmpty()) continue
                    pending.remove(node)
                    active[node.call.callId] = node.schedulingLane
                    launch {
                        try {
                            val completion = ToolExecutionCapacity.run(node.schedulesChildBatches) {
                                val start = now()
                                Completion(node, dispatch(node.call), (now() - start).coerceAtLeast(0))
                            }
                            channel.send(completion)
                        } catch (cancelled: CancellationException) {
                            // A child cancelling itself does not cancel a coroutineScope.
                            // End the collector too; it cannot wait for this receipt.
                            batchScope.cancel(cancelled)
                            throw cancelled
                        }
                    }
                    if (!node.parallelRead) break
                }
                report()
                if (active.isEmpty()) {
                    if (pending.isNotEmpty() && receipts.size > before) continue
                    check(pending.isEmpty()) { "Tool batch dependencies cannot advance." }
                    break
                }
                val next = channel.receive()
                active.remove(next.node.call.callId)
                receipts[next.node.call.callId] = next.result
                if (next.node.parallelRead) window.observe(next.node.schedulingLane, next.result, next.elapsed)
                completed(next.node.call, next.result)
                report()
            }
            nodes.map { receipts.getValue(it.call.callId) }
        } finally {
            channel.close()
        }
    }
}

/** Admission may run prerequisites alone, but never a dependent whose sources were excluded. */
internal fun dependencyClosedPlan(plan: ToolBatchPlan, nodes: List<ToolBatchNode>, retainedIds: Set<String> = emptySet()): ToolBatchPlan {
    val admitted = plan.executable.mapTo(hashSetOf()) { it.callId }
    val requiredDependencies = nodes.associate { it.call.callId to it.failureDependencies }
    do {
        val excluded = admitted.filter { !admitted.containsAll(requiredDependencies[it].orEmpty()) }
        admitted.removeAll(excluded.toSet())
    } while (excluded.isNotEmpty())
    val removed = plan.executable.filter { it.callId !in admitted }
    return plan.copy(
        executable = plan.executable.filter { it.callId in admitted },
        deferred = plan.deferred + removed,
        dependencyDeferredIds = removed.mapTo(hashSetOf()) { it.callId },
        acceptedByName = plan.acceptedByName.mapValues { (key, count) -> (count - removed.count { it.callId !in retainedIds && toolRepeatKey(it) == key }).coerceAtLeast(0) }
    )
}
