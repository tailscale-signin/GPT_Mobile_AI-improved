package dev.chungjungsoo.gptmobile.data.github

/** Reviewed native graph semantics. A descriptor classifies effects; it never grants access. */
internal object RepositoryGraphOperationCatalog {
    const val VERSION = "repository-graph.operations.v1"

    enum class Effect {
        REPOSITORY_READ,
        SOURCE_READ_WITH_CACHE,
        INDEX_PREPARATION,
        PERSISTENT_NOTE,
        CROSS_REPOSITORY_READ,
        EXTERNAL_PROVIDER_EXECUTION
    }

    enum class Authority {
        SELECTED_REPOSITORY_READ,
        SCOPED_INDEX_PREPARATION,
        EXACT_GRAPH_WRITE,
        EACH_REPOSITORY_READ,
        CONFIGURED_PROVIDER_EXECUTION
    }

    data class Operation(
        val action: String,
        val effect: Effect,
        val authority: Authority,
        val replayableRead: Boolean,
        val readOnly: Boolean
    )

    private fun read(action: String) = Operation(action, Effect.REPOSITORY_READ, Authority.SELECTED_REPOSITORY_READ, replayableRead = true, readOnly = true)

    val operations: List<Operation> = listOf(
        read("status"),
        Operation("index", Effect.INDEX_PREPARATION, Authority.SCOPED_INDEX_PREPARATION, replayableRead = false, readOnly = false),
        // The bounded phone source reader may fill its disposable encrypted cache.
        // It cannot publish repository changes or change the selected revision.
        Operation("task_context_bundle", Effect.SOURCE_READ_WITH_CACHE, Authority.SELECTED_REPOSITORY_READ, replayableRead = true, readOnly = true),
        read("query"), read("node"), read("callers"), read("callees"), read("path"), read("impact"), read("architecture"),
        read("diff"), read("diagnose"), read("contracts"), read("prs"),
        Operation("note", Effect.PERSISTENT_NOTE, Authority.EXACT_GRAPH_WRITE, replayableRead = false, readOnly = false),
        read("notes"), read("requirements"), read("wiki"), read("metrics"),
        // Additional repository and external provider authority must be rechecked
        // by their native executors; a name alone cannot opt into generic replay.
        Operation("federated", Effect.CROSS_REPOSITORY_READ, Authority.EACH_REPOSITORY_READ, replayableRead = false, readOnly = true),
        Operation("provider", Effect.EXTERNAL_PROVIDER_EXECUTION, Authority.CONFIGURED_PROVIDER_EXECUTION, replayableRead = false, readOnly = false),
        read("unreachable")
    )

    private val byAction = operations.associateBy(Operation::action)
    val actions: Set<String> = byAction.keys
    fun find(action: String): Operation? = byAction[action]
}
