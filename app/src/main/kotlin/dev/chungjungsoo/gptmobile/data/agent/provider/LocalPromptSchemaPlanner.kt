package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.GitHubActionSchema
import dev.chungjungsoo.gptmobile.data.agent.ProgressiveToolCatalog
import dev.chungjungsoo.gptmobile.data.agent.ToolContractFingerprint
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.agent.tool.ProfileToolFailureKnowledge
import dev.chungjungsoo.gptmobile.data.context.RequestCapacityException
import dev.chungjungsoo.gptmobile.data.context.ToolSchemaDocumentation
import dev.chungjungsoo.gptmobile.data.github.GitHubLookupRoute
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/** Plans presentation only. The caller still binds current tools and spends its existing execution budget. */
internal object LocalPromptSchemaPlanner {
    data class Selection(val tools: List<AgentToolDefinition>, val input: String, val reusedFailure: Boolean)

    fun schemaSet(tools: List<AgentToolDefinition>): String = researchHash(
        tools.sortedBy { it.name }.joinToString("\n") {
            JsonArray(listOf(it.name, it.contractVersion.toString(), ToolContractFingerprint.definition(it), ToolContractFingerprint.exact(it.inputSchema), it.description, it.githubSelectedRepository.orEmpty(), it.githubSelectedRef.orEmpty()).map(::JsonPrimitive)).toString()
        }
    )

    fun planningKey(task: String, retainedContext: String, runtime: String, authority: String, tools: List<AgentToolDefinition>): String =
        researchHash(JsonArray(listOf(task, retainedContext, runtime, authority, schemaSet(tools)).map(::JsonPrimitive)).toString())

    /** The existing intent owners select a read; arbitrary prose never becomes a status request. */
    fun preferredRead(task: String, tools: List<AgentToolDefinition>, githubMode: Boolean): AgentToolDefinition? {
        if (!githubMode || Regex("(?i)\\b(available tools|what tools|capabilities|available actions)\\b").containsMatchIn(task)) return null
        val lookup = GitHubLookupRoute.from(task)
        val operation = lookup?.operation ?: "github_context".takeIf { "github_context" in GitHubOperationTool.taskTools(task) } ?: return null
        val candidates = tools.filter { it.modelVisible && GitHubOperationTool.operationName(it.name) == operation }
        // Ambiguous connections remain the model's explicit choice; never infer a new authority.
        if (candidates.map { it.name.substringAfter("__", "") }.distinct().size > 1) return null
        return candidates.firstNotNullOfOrNull { GitHubActionSchema.project(it, lookup?.action ?: "status") }
    }

    /**
     * Every candidate uses the final native serializer/admission supplied by the caller.
     * Neither a continuation-only estimate nor a fresh execution budget is sufficient.
     */
    suspend fun select(
        task: String,
        continuation: String,
        definitions: List<AgentToolDefinition>,
        githubMode: Boolean,
        planningKey: String,
        failures: ProfileToolFailureKnowledge.PlanningMemory,
        admit: suspend (String, List<AgentToolDefinition>) -> Unit
    ): Selection {
        val preferred = preferredRead(task, definitions, githubMode)
        val ranked = (listOfNotNull(preferred) + definitions.sortedBy { it.inputSchema.toString().toByteArray().size })
            .filter { it.name != ProgressiveToolCatalog.NAME }.distinctBy { schemaSet(listOf(it)) }
        var reused = false
        var lastFailure: RequestCapacityException? = null
        for (definition in ranked) {
            val candidates = listOf(definition, definition.copy(inputSchema = ToolSchemaDocumentation.compact(definition.inputSchema)))
                .distinct()
            for (candidate in candidates) {
                val selected = listOf(candidate)
                val fingerprint = schemaSet(selected)
                if (failures.failed(planningKey, fingerprint)) {
                    reused = true
                    continue
                }
                val input = continuation + "\n" + LocalPromptToolBridge.instruction(selected)
                try {
                    admit(input, selected)
                    return Selection(selected, input, reused)
                } catch (rejected: RequestCapacityException) {
                    lastFailure = rejected
                    failures.rejected(planningKey, fingerprint, rejected.budget?.dominantComponent?.name ?: "unknown")
                }
            }
        }
        val input = continuation + "\nNo additional schemas were admitted. Existing registered tools remain available; use only their supplied schemas."
        // A rejected schema is never mounted, even if the model continues with an already supplied tool.
        admit(input, emptyList())
        if (definitions.isNotEmpty()) {
            lastFailure?.let { throw it }
            check(!reused) { "LOCAL_SCHEMA_PLAN_EXHAUSTED: the same authorized schema contracts previously exceeded this local request budget. No additional schema or inference was dispatched. Select a smaller capability or a larger verified context." }
        }
        return Selection(emptyList(), input, reused)
    }
}
