package dev.chungjungsoo.gptmobile.data.context

import kotlinx.serialization.Serializable

@Serializable
enum class EngineeringMode { OFF, QUICK, STANDARD, DEEP, ENGINEERING_MAX, ADAPTIVE, ULTRA_MAX }

@Serializable
data class EngineeringProfileSettings(
    val mode: EngineeringMode = EngineeringMode.OFF,
    val contextTarget: Int = 65_536,
    val outputTarget: Int = 16_384,
    val reasoningTarget: Int = 16_384,
    val githubOnly: Boolean = true
)

/** Targets are bounded by existing user limits; physical admission remains authoritative. */
object EngineeringAdaptivePolicy {
    fun mode(config: EngineeringProfileSettings, task: String): EngineeringMode {
        if (config.mode != EngineeringMode.ADAPTIVE) return config.mode
        val text = task.lowercase(java.util.Locale.ROOT)
        return when {
            Regex("multi.file|architecture|dependencies|multiple.*fail|verification.*fail|failed.*test|rebase|migration").containsMatchIn(text) -> EngineeringMode.ENGINEERING_MAX
            Regex("implement|debug|fix|patch|refactor|review|audit|diagnos|investigat|(?:problems|issues|bugs).*?(?:solutions|causes)").containsMatchIn(text) -> EngineeringMode.DEEP
            Regex("list|status|show.*branch|find.*file").containsMatchIn(text) -> EngineeringMode.QUICK
            else -> EngineeringMode.STANDARD
        }
    }

    /** Resolved tool scope determines whether unknown route capacity needs a bounded reserve. */
    internal fun forToolContext(config: EngineeringProfileSettings?, task: String, existing: TokenBudgetSettings, boundGitHubWorkspace: Boolean, requireExecution: Boolean = true, availableTools: Int = 0, unknownToolWindow: Int = ReplayAllowance.UNKNOWN_TOOL_CONTEXT, route: EngineeringWorkingWindow.Route? = null): TokenBudgetSettings =
        forPreparation(config, task, existing, boundGitHubWorkspace, ReplayAllowance.needsConservativeToolReserve(boundGitHubWorkspace, requireExecution, availableTools), unknownToolWindow, route)

    /** Resolve newly known tool scope before building its prompt; retain every earlier ceiling. */
    internal fun forResolvedTools(config: EngineeringProfileSettings?, task: String, prepared: TokenBudgetSettings, routeContextTokens: Int, boundGitHubWorkspace: Boolean, requireExecution: Boolean, availableTools: Int, unknownToolWindow: Int = ReplayAllowance.UNKNOWN_TOOL_CONTEXT, route: EngineeringWorkingWindow.Route? = null): TokenBudgetSettings {
        val selected = forToolContext(config, task, prepared.copy(contextTokens = routeContextTokens), boundGitHubWorkspace, requireExecution, availableTools, unknownToolWindow, route)
        return selected.copy(contextTokens = minOf(prepared.normalized().contextTokens, selected.contextTokens))
    }

    /** A task preset cannot turn unknown route capacity into a larger known ceiling. */
    internal fun forPreparation(config: EngineeringProfileSettings?, task: String, existing: TokenBudgetSettings, boundGitHubWorkspace: Boolean = false, toolEvidenceRequired: Boolean = false, unknownToolWindow: Int = ReplayAllowance.UNKNOWN_TOOL_CONTEXT, route: EngineeringWorkingWindow.Route? = null): TokenBudgetSettings {
        val bounded = ReplayAllowance.conservativeToolPlanningBudget(existing, toolEvidenceRequired, unknownToolWindow)
        return config?.let { budgets(it, task, bounded, boundGitHubWorkspace, route) } ?: bounded
    }

    /** A mode that the person fixed keeps its preset. [route] widens only what the app chose from the wording. */
    internal fun budgets(config: EngineeringProfileSettings, task: String, existing: TokenBudgetSettings, boundGitHubWorkspace: Boolean = false, route: EngineeringWorkingWindow.Route? = null): TokenBudgetSettings {
        if (config.mode == EngineeringMode.OFF) return existing
        if (config.githubOnly && !boundGitHubWorkspace && !Regex("(?i)github|repository|\\brepo\\b|\\bcommit\\b|pull request|\\bci\\b").containsMatchIn(task)) return existing
        val selected = mode(config, task)
        val contextPreset = when (selected) {
            EngineeringMode.QUICK -> 8_192
            EngineeringMode.STANDARD -> 16_384
            EngineeringMode.DEEP -> 32_768
            EngineeringMode.ULTRA_MAX -> 1_048_576
            else -> 65_536
        }
        val outputPreset = when (selected) {
            EngineeringMode.QUICK -> 2_048
            EngineeringMode.STANDARD -> 4_096
            EngineeringMode.DEEP -> 8_192
            EngineeringMode.ULTRA_MAX -> 32_768
            else -> 16_384
        }
        val adaptiveRoute = route.takeIf { config.mode == EngineeringMode.ADAPTIVE }
        val context = EngineeringWorkingWindow.context(contextPreset, adaptiveRoute)
        val output = EngineeringWorkingWindow.output(outputPreset, contextPreset, context)
        val normalized = existing.normalized()
        return normalized.copy(
            contextTokens = minOf(normalized.contextTokens, config.contextTarget.coerceAtLeast(256), context),
            outputTokens = minOf(normalized.outputTokens.takeIf { it > 0 } ?: Int.MAX_VALUE, config.outputTarget.coerceAtLeast(256), output)
        )
    }
}
