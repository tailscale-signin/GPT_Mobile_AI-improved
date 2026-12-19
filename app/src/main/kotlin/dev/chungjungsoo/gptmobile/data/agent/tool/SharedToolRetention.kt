package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import java.lang.ref.WeakReference
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Conservative payload accounting, not an allocator measurement. No serialized copy
 * of a result is created. Strings are charged as UTF-16 plus object overhead, and
 * each collection/node is charged separately, even when references are shared. */
internal object SharedToolRetention {
    fun bytes(result: AgentToolResult, key: List<String>, limit: Long): Long? {
        // These opaque objects belong to a particular rejection, not reusable reads.
        if (result.repeatAdmissionEvidence != null || result.inventoryPaginationEvidence != null || result.searchValidationEvidence != null) return null
        val budget = Budget(limit)
        if (!budget.add(512) ||
            !key.all(budget::text) ||
            !budget.text(result.callId) ||
            !budget.content(result.content) ||
            !budget.content(result.traceContent) ||
            !budget.content(result.retainedContent) ||
            !budget.text(result.statisticsProducerId) ||
            !budget.text(result.errorCode) ||
            !budget.text(result.optionalAssistKey) ||
            !budget.text(result.measurement?.timingSource) ||
            !budget.json(result.executionReceipt) ||
            !budget.json(result.savedPageReading)
        ) {
            return null
        }
        for (value in result.assistMetadata) if (!budget.json(value)) return null
        for (value in result.media) {
            if (!budget.add(64) || !budget.text(value.uri) || !budget.text(value.mimeType) || !budget.text(value.sha256)) return null
        }
        for (value in result.personalData) {
            if (!budget.add(128) ||
                !budget.text(value.sourceToolId) ||
                !budget.text(value.sourceProfileUid) ||
                !budget.text(value.sourceRef) ||
                !budget.text(value.sourceConnectionUid) ||
                !budget.add(value.categories.size.toLong() * 32) ||
                !value.sourceRecipients.all(budget::text)
            ) {
                return null
            }
        }
        result.admissionValidator?.let {
            if (!budget.add(64) || !budget.text(it.callId) || !budget.text(it.toolName) || !budget.text(it.schemaHash) || !budget.text(it.sourceHash)) return null
        }
        return budget.used
    }

    private class Budget(private val limit: Long) {
        var used = 0L
            private set

        fun add(bytes: Long): Boolean {
            if (bytes > limit - used) return false
            used += bytes
            return true
        }

        fun text(value: String?): Boolean = value == null || add(48L + value.length.toLong() * 2)

        fun content(value: ToolResultContent?): Boolean = when (value) {
            null -> true
            is ToolResultContent.Text -> add(32) && text(value.text)
            is ToolResultContent.Json -> add(32) && json(value.value)
            is ToolResultContent.ResourceLinks -> add(32) && value.links.all { add(48) && text(it.uri) && text(it.name) && text(it.mimeType) }
        }

        // Depth and node overhead also bound traversal of adversarial empty JSON.
        fun json(value: JsonElement?, depth: Int = 0): Boolean = value == null ||
            (
                depth <= 64 &&
                    add(64) &&
                    when (value) {
                        is JsonObject -> value.all { (key, child) -> text(key) && json(child, depth + 1) }
                        is JsonArray -> value.all { json(it, depth + 1) }
                        is JsonPrimitive -> text(value.content)
                    }
                )
    }
}

/** Application memory callbacks must not keep turn-scoped brokers alive. */
internal object SharedToolMemoryPressure {
    private val brokers = mutableListOf<WeakReference<SharedToolCallBroker>>()

    @Synchronized
    fun register(broker: SharedToolCallBroker) {
        brokers.removeAll { it.get() == null }
        brokers.add(WeakReference(broker))
    }

    fun trim() {
        val live = synchronized(this) {
            brokers.removeAll { it.get() == null }
            brokers.mapNotNull { it.get() }
        }
        live.forEach(SharedToolCallBroker::trimMemory)
    }
}
