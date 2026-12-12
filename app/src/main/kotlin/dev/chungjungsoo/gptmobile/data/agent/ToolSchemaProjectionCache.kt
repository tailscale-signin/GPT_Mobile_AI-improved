package dev.chungjungsoo.gptmobile.data.agent

/**
 * Run-local reuse of exact action schemas. The complete copied definition is the
 * cache identity, so annotation, capability, dependency and contract changes all
 * invalidate it. A hit is never authorization; callers still intersect live tools.
 */
internal class ToolSchemaProjectionCache(private val capacity: Int = 128) {
    init {
        require(capacity in 1..512)
    }

    private data class Key(val name: String, val action: String?, val concise: Boolean)
    private data class Entry(val source: AgentToolDefinition, val projection: AgentToolDefinition?)
    private val entries = LinkedHashMap<Key, Entry>(16, 0.75f, true)

    /** Revocation or a serializer/authority change retires the former exact offer immediately. */
    @Synchronized
    fun retainAuthorized(definitions: Collection<AgentToolDefinition>) {
        val allowed = definitions.filter { it.modelVisible }.associateBy { it.name }
        entries.entries.removeAll { (_, entry) -> allowed[entry.source.name] != entry.source }
    }

    @Synchronized
    fun project(tool: AgentToolDefinition, action: String? = null, concise: Boolean = false): AgentToolDefinition? {
        val key = Key(tool.name, action, concise)
        entries[key]?.takeIf { it.source == tool }?.let { return it.projection }
        val source = PreparedTurn.freezeDefinition(tool)
        val selected = when {
            action != null -> GitHubActionSchema.project(source, action)
            concise -> GitHubActionSchema.compactRead(source)
            else -> source
        }?.let(PreparedTurn::freezeDefinition)
        entries[key] = Entry(source, selected)
        while (entries.size > capacity) entries.remove(entries.keys.first())
        return selected
    }
}
