package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.incrementalSynthesis
import kotlinx.coroutines.asContextElement
import kotlinx.serialization.Serializable

/** Zero outputTokens means no explicit user output cap; dispatch still admits a finite per-request context reserve. */
@Serializable
data class TokenBudgetSettings(val contextTokens: Int = Int.MAX_VALUE, val outputTokens: Int = 0, val totalRunTokens: Int = Int.MAX_VALUE, val profileContextCeilings: Map<String, Int> = emptyMap(), val generationTimeoutMinutes: Int = 30, val responseCharacterLimit: Int = 1_048_576, val repetitionGuardEnabled: Boolean = true, val adaptiveToolCatalog: Boolean = true) {
    fun normalized() = copy(contextTokens = if (contextTokens == 0 || contextTokens == Int.MAX_VALUE) Int.MAX_VALUE else contextTokens.coerceIn(256, 1048576), outputTokens = outputTokens.coerceAtLeast(0), totalRunTokens = if (totalRunTokens == 0 || totalRunTokens == Int.MAX_VALUE) Int.MAX_VALUE else totalRunTokens.coerceIn(4096, 2097152), generationTimeoutMinutes = generationTimeoutMinutes.coerceIn(0, 1440), responseCharacterLimit = if (responseCharacterLimit == 0) 0 else responseCharacterLimit.coerceIn(4096, 16_777_216))
}

data class ContextPlan(val turns: List<ConversationTurn>, val system: String, val tools: List<AgentToolDefinition>, val toolResultBytes: Int, val outputTokens: Int?, val notice: String, val promptTokens: Int = 0, val multipass: CombinedCorpusMultipassPlan? = null, val authorizedTools: List<AgentToolDefinition> = tools, val toolOmissions: Map<String, ToolOmissionReason> = emptyMap(), val stagedGitHubOperations: List<String> = emptyList(), val capacity: PlannedContextCapacity? = null, val conversationCoverage: ConversationContextManifest? = null, val planningSafetyTokens: Int? = null)

enum class ToolOmissionReason { NOT_NEEDED, USER_DISABLED, UNSUPPORTED, CONTEXT_BUDGET, REQUIRED_UNAVAILABLE }

/** Conservative byte-based estimates. Provider-reported counts remain the accounting authority. */
object ContextBudgetService {
    private val voiceSchemaCosts = ThreadLocal<Map<AgentToolDefinition, Int>?>()
    internal fun withVoiceSchemaCosts(costs: Map<AgentToolDefinition, Int>) = voiceSchemaCosts.asContextElement(costs)
    internal fun toolSchemaTokens(tool: AgentToolDefinition): Int = voiceSchemaCosts.get()?.get(tool) ?: estimate(tool.name + tool.description + tool.inputSchema.toString())

    fun estimate(text: String): Int = TextTokenEstimate.estimate(text)

    /** Reserve authorized mandatory schemas before optional admission; retain original catalog order. */
    private fun selectReservedTools(
        tools: List<AgentToolDefinition>,
        requiredNames: Set<String>,
        available: Long
    ): Pair<List<AgentToolDefinition>, Int>? {
        val costs = tools.map { toolSchemaTokens(it).toLong() + 16 }
        val reserved = tools.indices.filter { tools[it].name in requiredNames }.sumOf { costs[it] }
        if (reserved > 0 && reserved > available) return null
        var remaining = (available - reserved).coerceAtLeast(0)
        var selectedCost = reserved
        val selected = tools.filterIndexed { index, tool ->
            if (tool.name in requiredNames) {
                true
            } else if (costs[index] <= remaining) {
                remaining -= costs[index]
                selectedCost += costs[index]
                true
            } else {
                false
            }
        }
        return selected to selectedCost.toInt()
    }

    /** Combined's frozen history is required input, so ordinary history-window eviction is forbidden. */
    fun planFullInput(turns: List<ConversationTurn>, system: String, settings: TokenBudgetSettings): ContextPlan {
        val config = settings.normalized()
        val cost = breakdown(turns, system, emptyList())
        val outputLimit = config.outputTokens.takeIf { it > 0 }
        val outputReserve = outputLimit ?: minOf(4096, config.contextTokens / 4)
        val safetyReserve = minOf(256, config.contextTokens / 16)
        val required = cost.total.toLong() + outputReserve + safetyReserve
        require(config.contextTokens == Int.MAX_VALUE || required <= config.contextTokens.toLong()) {
            "COMBINED_CONTEXT_CAPACITY: The complete frozen input needs approximately ${cost.total} prompt tokens, " +
                "$outputReserve output tokens and $safetyReserve safety tokens; capacity is ${config.contextTokens}. " +
                "No history or contribution was clipped and no substitute primary was selected. " +
                "Increase the pinned primary's context capacity or reduce the selected input explicitly. " +
                "Full-corpus multipass is not yet available."
        }
        return ContextPlan(
            turns = turns,
            system = system,
            tools = emptyList(),
            toolResultBytes = 0,
            outputTokens = outputLimit,
            notice = "Combined workflow: FULL_INPUT. Complete frozen history and contributions delivered; " +
                "${cost.total} estimated prompt tokens. Delivery does not establish semantic coverage.",
            promptTokens = cost.total,
            capacity = PlannedContextCapacity(config.contextTokens, if (config.contextTokens == Int.MAX_VALUE) CapacityProvenance.UNKNOWN else CapacityProvenance.DECLARED)
        )
    }

    /** Keep strict full-input planning available while allowing an explicit, bounded fallback. */
    fun planFullInputOrMultipass(
        turns: List<ConversationTurn>,
        system: String,
        settings: TokenBudgetSettings,
        combined: dev.chungjungsoo.gptmobile.data.agent.CombinedExecutionContext? = null
    ): ContextPlan =
        try {
            planFullInput(turns, system, settings)
        } catch (overflow: IllegalArgumentException) {
            if (combined?.requested?.let { it.singlePass && !it.incrementalSynthesis } == true || overflow.message?.startsWith("COMBINED_CONTEXT_CAPACITY:") != true) throw overflow
            val stages = CombinedCorpusMultipass.plan(turns, system, settings, combined)
            ContextPlan(
                turns = turns,
                system = system,
                tools = emptyList(),
                toolResultBytes = 0,
                outputTokens = settings.normalized().outputTokens.takeIf { it > 0 },
                notice = "Combined workflow: FULL_CORPUS_MULTIPASS; ${stages.passes.size} exact text inspections by the pinned primary. " +
                    "Every frozen span remains accessible; semantic coverage is not assumed.",
                promptTokens = stages.passes.first().estimatedPromptTokens,
                multipass = stages,
                capacity = PlannedContextCapacity(settings.normalized().contextTokens, CapacityProvenance.DECLARED)
            )
        }

    fun breakdown(turns: List<ConversationTurn>, system: String, tools: List<AgentToolDefinition>): ContextCostBreakdown = ContextCostBreakdown(
        system = estimate(system),
        toolSchemas = tools.sumOf { toolSchemaTokens(it).toLong() + 16 }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
        currentMessage = turns.filter { it.isCurrentTurn }.sumOf { estimate(it.userMessage.content).toLong() + estimate(it.assistantMessage?.content.orEmpty()) + 16 }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
        history = turns.filterNot { it.isCurrentTurn }.sumOf { estimate(it.userMessage.content).toLong() + estimate(it.assistantMessage?.content.orEmpty()) + 16 }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
        attachments = turns.sumOf { (it.userMessage.attachments.size.toLong() + (it.assistantMessage?.attachments?.size ?: 0)) * 2048 }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    )
    fun plan(turns: List<ConversationTurn>, system: String, tools: List<AgentToolDefinition>, settings: TokenBudgetSettings, toolResultReserveCap: Int? = null, planningProvenance: CapacityProvenance = CapacityProvenance.UNKNOWN, safetyReserveTokens: Int? = null, reserveEstimatedSafety: Boolean = false, continuityRequiredSchemas: Set<String>? = null, allowOutputReduction: Boolean = false, requiredSchemaNames: Set<String> = emptySet(), requestedTask: String? = null, minimumResultTokens: Int = 0): ContextPlan {
        val config = settings.normalized()
        val outputLimit = config.outputTokens.takeIf { it > 0 }
        val question = requestedTask ?: turns.lastOrNull { it.isCurrentTurn }?.userMessage?.content.orEmpty()
        val historical = turns.filterNot { it.isCurrentTurn }
        val protectedHistory = ConversationContextCoverage.protectedHistory(historical, question)
        val initialCoverage = ConversationContextCoverage.requireComplete(turns, turns, question)
        if (config.contextTokens == Int.MAX_VALUE) {
            return ContextPlan(
                turns,
                system,
                tools,
                256 * 1024,
                outputLimit,
                "Context: no app-imposed limit. The provider or local model's actual context capacity still applies.",
                promptTokens = breakdown(turns, system, tools).total,
                capacity = PlannedContextCapacity(config.contextTokens, planningProvenance),
                conversationCoverage = initialCoverage
            )
        }
        val requestedOutput = outputLimit ?: minOf(4096, config.contextTokens / 4)
        val evidenceReserve = minimumResultTokens.coerceIn(0, config.contextTokens)
        val estimatedSafety = reserveEstimatedSafety || evidenceReserve > 0
        var resultReserve = maxOf(evidenceReserve, if (tools.isEmpty()) 0 else minOf(config.contextTokens / 8, 8192, toolResultReserveCap?.coerceAtLeast(0) ?: Int.MAX_VALUE))
        val safety = safetyReserveTokens ?: minOf(256, config.contextTokens / 16)
        val estimatedSafetyFloor = if (evidenceReserve > 0) safety else safetyReserveTokens ?: 0
        fun cost(turn: ConversationTurn): Int {
            val attachments = turn.userMessage.attachments.size.toLong() + (turn.assistantMessage?.attachments?.size ?: 0)
            return (estimate(turn.userMessage.content).toLong() + estimate(turn.assistantMessage?.content.orEmpty()) + attachments * 2048 + 16).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }
        val current = turns.filter { it.isCurrentTurn }
        val currentTokens = estimate(system).toLong() + current.sumOf { cost(it).toLong() }
        // The caller may have frozen an adaptive target into outputTokens before
        // retrieval. Preserve explicit output, but let that authorized adaptive
        // target share capacity with exact required schemas and newly read evidence.
        val requiredSchemas = tools.filter { it.name in requiredSchemaNames }
        val requiredSchemaTokens = if (allowOutputReduction) requiredSchemas.sumOf { toolSchemaTokens(it).toLong() + 16 } else 0L
        val protectedHistoryTokens = protectedHistory.sumOf { cost(it).toLong() }
        val requiredInput = currentTokens + requiredSchemaTokens + protectedHistoryTokens
        fun inputSafety() = if (estimatedSafety) maxOf(RequestAdmission.estimateSafety(requiredInput + resultReserve), estimatedSafetyFloor.toLong()) else safety.toLong()
        val minimumOutput = minOf(requestedOutput, 512)
        if (allowOutputReduction && config.contextTokens.toLong() - requiredInput - resultReserve - inputSafety() < minimumOutput) {
            // A useful next result does not require the entire default 512-token
            // reservation on a 4K route. Keep at least 256 tokens for evidence
            // while preserving the adaptive output floor and exact required input.
            val minimumResults = minOf(resultReserve, maxOf(256, evidenceReserve))
            val inputAllowance = if (estimatedSafety) {
                minOf(RequestAdmission.maximumEstimatedPrompt(config.contextTokens.toLong() - minimumOutput), config.contextTokens.toLong() - minimumOutput - estimatedSafetyFloor)
            } else {
                config.contextTokens.toLong() - minimumOutput - safety
            }
            resultReserve = (inputAllowance - requiredInput).coerceIn(minimumResults.toLong(), resultReserve.toLong()).toInt()
        }
        val inputSafety = inputSafety()
        val headroom = config.contextTokens.toLong() - requiredInput - resultReserve - inputSafety
        val output = if ((outputLimit == null || allowOutputReduction) && headroom >= minimumOutput) {
            minOf(requestedOutput.toLong(), headroom).toInt()
        } else {
            requestedOutput
        }
        if (output > headroom) {
            if (protectedHistory.isNotEmpty() && currentTokens + requiredSchemaTokens + resultReserve + inputSafety + output <= config.contextTokens) {
                throw ConversationContextIncompleteException(ConversationContextCoverage.inspect(turns, current, question))
            }
            throw RequestCapacityException(
                "CONTEXT_CAPACITY_EXCEEDED",
                "The current message, system instructions, required schemas and reserved output exceed the planning context.",
                requiredInput,
                inputSafety,
                output.toLong(),
                config.contextTokens.toLong(),
                TokenMeasurementKind.UTF8_ESTIMATE,
                planningToolResultReserveTokens = resultReserve,
                planningInput = RequestCapacityException.PlanningInput(
                    breakdown(protectedHistory + current, system, if (allowOutputReduction) requiredSchemas else emptyList()),
                    if (config.contextTokens == settings.contextTokens) planningProvenance else CapacityProvenance.UNKNOWN
                )
            )
        }
        val promptLimit = if (estimatedSafety) {
            minOf(RequestAdmission.maximumEstimatedPrompt(config.contextTokens.toLong() - output), config.contextTokens.toLong() - output - estimatedSafetyFloor).minus(resultReserve).coerceAtLeast(0).toInt()
        } else {
            config.contextTokens - output - resultReserve - safety
        }
        var used = (currentTokens + protectedHistoryTokens).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val requiredSchemaCost = tools.filter { it.name in continuityRequiredSchemas.orEmpty() || it.name in requiredSchemaNames }
            .sumOf { toolSchemaTokens(it).toLong() + 16 }
        val continuity = if (continuityRequiredSchemas == null || historical.lastOrNull() in protectedHistory) {
            null
        } else {
            MemoryTokenWindow.continuityTurn(
                historical,
                minOf(1024L, config.contextTokens / 8L, (promptLimit.toLong() - used - requiredSchemaCost).coerceAtLeast(0)).toInt(),
                question,
                ::cost
            )
        }
        val continuityReserve = continuity?.let(::cost) ?: 0
        val selection = selectReservedTools(tools, requiredSchemaNames, promptLimit.toLong() - used - continuityReserve)
        if (selection == null) {
            val requiredTurns = protectedHistory + listOfNotNull(continuity) + current
            val requiredCosts = breakdown(requiredTurns, system, requiredSchemas)
            val requiredSafety = if (estimatedSafety) {
                maxOf(RequestAdmission.estimateSafety(requiredCosts.total.toLong() + resultReserve), estimatedSafetyFloor.toLong())
            } else {
                safety.toLong()
            }
            throw RequestCapacityException(
                "CONTEXT_CAPACITY_EXCEEDED",
                "The authorized required tool schemas cannot fit alongside the retained input and output reserve.",
                requiredCosts.total.toLong(),
                requiredSafety,
                output.toLong(),
                config.contextTokens.toLong(),
                TokenMeasurementKind.UTF8_ESTIMATE,
                planningToolResultReserveTokens = resultReserve,
                planningInput = RequestCapacityException.PlanningInput(
                    requiredCosts,
                    if (config.contextTokens == settings.contextTokens) planningProvenance else CapacityProvenance.UNKNOWN
                )
            )
        }
        val (selectedTools, selectedSchemaTokens) = selection
        used += selectedSchemaTokens
        val historyCandidates = historical.mapIndexed { index, turn -> if (index == historical.lastIndex) continuity ?: turn else turn }
        // The protected set is a chronological suffix (all, last, or none). Never
        // join selected turns back by value. A second equal occurrence costs tokens too.
        val optionalHistory = MemoryTokenWindow.forQuestion(historyCandidates.dropLast(protectedHistory.size), promptLimit - used, question, ::cost)
        val history = optionalHistory + protectedHistory
        used += optionalHistory.sumOf(::cost)
        val coverage = ConversationContextCoverage.requireComplete(turns, history + current, question)
        val omitted = turns.size - current.size - history.size
        if (evidenceReserve > 0 && tools.isEmpty()) {
            // Only initial planning can assign the remaining spare input. The
            // protected floor was removed before history selection; this does
            // not replenish the execution budget or borrow the reply allowance.
            val ceiling = minOf(config.contextTokens / 2, 32_768)
            resultReserve += minOf((promptLimit - used).coerceAtLeast(0), (ceiling - resultReserve).coerceAtLeast(0))
        }
        return ContextPlan(
            history + current,
            system,
            selectedTools,
            resultReserve * 3,
            output.takeIf { it < requestedOutput } ?: outputLimit,
            "Context estimate: $used prompt tokens, $output output reserved, $resultReserve tool-result tokens reserved. $omitted earlier turns and ${tools.size - selectedTools.size} tools omitted. Attachment costs are estimates; server limits may differ." +
                if (continuity != null && continuity !== historical.lastOrNull() && continuity in history) " The previous response is a labelled partial excerpt; its saved original is unchanged." else "",
            promptTokens = used,
            toolOmissions = tools.filterNot { it in selectedTools }.associate { it.name to ToolOmissionReason.CONTEXT_BUDGET },
            capacity = PlannedContextCapacity(config.contextTokens, planningProvenance),
            conversationCoverage = coverage,
            planningSafetyTokens = safety
        )
    }
}
