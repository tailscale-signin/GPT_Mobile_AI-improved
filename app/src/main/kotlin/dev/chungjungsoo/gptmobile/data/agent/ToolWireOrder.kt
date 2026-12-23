package dev.chungjungsoo.gptmobile.data.agent

/**
 * Provider prompt caches match a request from its first token, and tool definitions
 * precede the conversation. Moving one schema to the front therefore charges the whole
 * unchanged history again. Selection and budget fitting are already final here: this
 * only keeps contracts that were sent last round in the positions they already hold.
 */
internal object ToolWireOrder {
    fun stabilize(previous: List<AgentToolDefinition>, current: List<AgentToolDefinition>): List<AgentToolDefinition> {
        if (previous.isEmpty() || current.size < 2) return current
        val byName = current.associateBy { it.name }
        if (byName.size != current.size) return current
        // A changed contract is new wire content even when its name was sent before.
        val retained = previous.mapNotNull { prior -> byName[prior.name]?.takeIf { it == prior } }
        if (retained.isEmpty()) return current
        val names = retained.mapTo(hashSetOf()) { it.name }
        return retained + current.filterNot { it.name in names }
    }
}
