package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.provider.modelText
import dev.chungjungsoo.gptmobile.data.context.PreparedTurnPlan
import dev.chungjungsoo.gptmobile.data.context.PreparedTurnScope
import dev.chungjungsoo.gptmobile.data.research.researchHash
import java.util.Collections
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Owns the exact selected schemas and delivered replay before an asynchronous provider
 * serializer starts. Final RequestAdmission still binds the complete wire, runtime,
 * permissions and budget; this plan never grants execution or proves source inspection.
 */
internal class PreparedTurn private constructor(
    val tools: List<AgentToolDefinition>,
    val exchanges: List<AgentToolExchange>
) {
    val plan: PreparedTurnPlan = run {
        val schemas = JsonArray(
            tools.map { tool ->
                buildJsonObject {
                    put("name", tool.name)
                    put("description", tool.description)
                    put("input_schema", tool.inputSchema)
                    put("contract_schema", tool.contractSchema)
                    put("contract_version", tool.contractVersion.toString())
                    put("visible", tool.modelVisible)
                    put("capabilities", JsonArray(tool.capabilities.map { JsonPrimitive(it.name) }.sortedBy { it.content }))
                    put("dependencies", JsonArray(tool.dependsOn.sorted().map(::JsonPrimitive)))
                }
            }
        )
        val replay = JsonArray(
            exchanges.map { exchange ->
                buildJsonObject {
                    put(
                        "calls",
                        JsonArray(
                            exchange.calls.map { call ->
                                val original = call.providerInvocation()
                                buildJsonObject {
                                    put("id", call.callId)
                                    put("name", original.name)
                                    put("arguments", original.arguments)
                                }
                            }
                        )
                    )
                    put(
                        "results",
                        JsonArray(
                            exchange.results.map { result ->
                                buildJsonObject {
                                    put("id", result.callId)
                                    put("error", result.isError)
                                    put("body", result.modelText())
                                }
                            }
                        )
                    )
                }
            }
        )
        PreparedTurnPlan(researchHash(schemas.toString()), researchHash(replay.toString()), tools.count { it.modelVisible }, exchanges.sumOf { it.results.size })
    }

    fun stream(session: AgentProviderSession): Flow<ProviderEvent> =
        session.streamRound(tools, exchanges).flowOn(PreparedTurnScope(plan))

    companion object {
        fun freeze(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): PreparedTurn =
            PreparedTurn(frozenList(tools.map(::freezeDefinition)), freezeExchanges(exchanges))

        /** Safe to reuse only after comparing the entire source definition, including documentation. */
        fun freezeDefinition(tool: AgentToolDefinition): AgentToolDefinition = tool.copy(
            inputSchema = freezeObject(tool.inputSchema),
            capabilities = Collections.unmodifiableSet(tool.capabilities.toSet()),
            dependsOn = Collections.unmodifiableSet(tool.dependsOn.toSet()),
            workflowLinks = frozenList(tool.workflowLinks),
            schemaProjection = tool.schemaProjection?.let { AgentToolSchemaProjection(freezeObject(it.contract), freezeObject(it.wire)) }
        )

        fun freezeExchanges(exchanges: List<AgentToolExchange>): List<AgentToolExchange> = frozenList(
            exchanges.map { exchange ->
                AgentToolExchange(
                    frozenList(
                        exchange.calls.map { call ->
                            call.copy(arguments = freezeObject(call.arguments), originalInvocation = call.originalInvocation?.let { it.copy(arguments = freezeObject(it.arguments)) })
                        }
                    ),
                    frozenList(
                        exchange.results.map { result ->
                            // Serializers consume content, assist metadata and reading notes.
                            // Bulk retained/trace evidence stays in its existing owner; copying
                            // it here would rescan omitted source bytes on every provider round.
                            result.copy(
                                content = freezeContent(result.content),
                                assistMetadata = frozenList(result.assistMetadata.map(::freezeObject)),
                                media = frozenList(result.media),
                                personalData = frozenList(result.personalData),
                                savedPageReading = result.savedPageReading?.let(::freezeObject)
                            )
                        }
                    )
                )
            }
        )

        private fun freezeContent(content: ToolResultContent): ToolResultContent = when (content) {
            is ToolResultContent.Text -> content
            is ToolResultContent.Json -> ToolResultContent.Json(freezeJson(content.value))
            is ToolResultContent.ResourceLinks -> ToolResultContent.ResourceLinks(frozenList(content.links))
        }

        private fun freezeObject(value: JsonObject): JsonObject = freezeJson(value) as JsonObject

        private fun freezeJson(value: JsonElement): JsonElement = when (value) {
            is JsonObject -> JsonObject(Collections.unmodifiableMap(value.mapValues { freezeJson(it.value) }))
            is JsonArray -> JsonArray(frozenList(value.map(::freezeJson)))
            else -> value
        }

        private fun <T> frozenList(values: List<T>): List<T> = Collections.unmodifiableList(values.toList())
    }
}
