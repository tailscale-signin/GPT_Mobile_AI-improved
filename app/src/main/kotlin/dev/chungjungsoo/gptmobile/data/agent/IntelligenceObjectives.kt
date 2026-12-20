package dev.chungjungsoo.gptmobile.data.agent

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * One graph for the admitted batch. Edges supplied by the host express ordering and proof
 * requirements separately. A saved receipt consumes no new work. Ranking can never add a
 * capability, cross a barrier or turn an ordering dependency into evidence.
 */
internal class IntelligenceObjectives(nodes: List<ToolBatchNode>, restored: Set<String>) {
    private val depth = HashMap<String, Int>()
    private val requiredBy = HashMap<String, Int>()
    private val ordinal = HashMap<String, Int>()

    init {
        require(nodes.size <= 1024)
        val successors = mutableMapOf<String, MutableList<String>>()
        val remaining = mutableMapOf<String, Int>()
        nodes.forEachIndexed { index, node ->
            val id = node.call.callId
            require(id.isNotBlank() && ordinal.put(id, index) == null) { "Missing or repeated objective." }
            require(node.dependencies.containsAll(node.failureDependencies))
            remaining[id] = node.dependencies.size
        }
        for (node in nodes) {
            for (parent in node.dependencies) {
                require(parent in ordinal && parent != node.call.callId) { "Unknown or self-referential objective." }
                successors.getOrPut(parent) { mutableListOf() }.add(node.call.callId)
                if (node.call.callId !in restored && parent in node.failureDependencies) {
                    requiredBy[parent] = (requiredBy[parent] ?: 0) + 1
                }
            }
        }
        val ordered = nodes.filter { it.dependencies.isEmpty() }.map { it.call.callId }.toMutableList()
        var cursor = 0
        while (cursor < ordered.size) {
            for (child in successors[ordered[cursor++]].orEmpty()) {
                val count = remaining.getValue(child) - 1
                remaining[child] = count
                if (count == 0) ordered.add(child)
            }
        }
        require(ordered.size == nodes.size) { "Tool batch has a dependency cycle." }
        for (id in ordered.asReversed()) {
            depth[id] = if (id in restored) 0 else 1 + (successors[id]?.maxOfOrNull { depth.getValue(it) } ?: 0)
        }
    }

    // Requested page size is a ranking hint only, never an estimate used to authorize spend.
    private fun cost(node: ToolBatchNode): Int {
        val arguments = node.call.arguments
        val count = (arguments["per_page"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
        return (count?.takeIf { it in 1..100 } ?: 100) * if (arguments["include_patches"] == JsonPrimitive(true)) 2 else 1
    }

    fun prioritize(pending: MutableList<ToolBatchNode>, scope: IntelligenceSchedulingScope?) {
        val original = compareByDescending<ToolBatchNode> { depth.getValue(it.call.callId) }
        val candidate = original.thenByDescending { requiredBy[it.call.callId] ?: 0 }
            .thenBy(::cost).thenBy { ordinal.getValue(it.call.callId) }
        var start = 0
        for (index in 0..pending.size) {
            if (index < pending.size && pending[index].parallelRead) continue
            val reads = pending.subList(start, index)
            reads.sortWith(original)
            if (scope != null && reads.size > 1) {
                val proposed = reads.sortedWith(candidate)
                scope.observe(reads.indices.count { proposed[it].call.callId != reads[it].call.callId })
                if (scope.enabled) proposed.forEachIndexed { position, item -> reads[position] = item }
            }
            start = index + 1
        }
    }

    fun unmet(node: ToolBatchNode, receipts: Map<String, AgentToolResult>): Set<String> =
        node.failureDependencies.filterTo(linkedSetOf()) { parent ->
            val result = receipts[parent]
            result == null ||
                result.callId != parent ||
                result.isError ||
                ToolReconciliationEvidence.requiresRetainedReconciliation(result) ||
                result.toolCallBudgetExhausted ||
                result.outputBudgetExhausted ||
                result.combinedWorkBudgetExhausted
        }
}

/** The default rollout measures changed order without causing a second dispatch. */
internal class IntelligenceSchedulingScope(val enabled: Boolean, val observe: (Int) -> Unit) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<IntelligenceSchedulingScope>
}
