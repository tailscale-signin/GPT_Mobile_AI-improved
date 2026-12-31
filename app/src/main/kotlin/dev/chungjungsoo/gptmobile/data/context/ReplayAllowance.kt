package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort

/** Allocate reply and actionable evidence within the resolved route ceiling. */
internal object ReplayAllowance {
    const val MINIMUM_TOOL_REPLAY = ToolResultReservation.MINIMUM_TOKENS
    const val MINIMUM_GITHUB_CYCLE_REPLAY = 640
    const val MINIMUM_GITHUB_FINAL_REPLY = 256
    private const val MAX_TARGET_TOOL_REPLAY = 1024
    const val MINIMUM_TOOL_REPLY = 128

    /** Tool results kept beside the prompt. Enough for one step, and small enough for a 32,768-token window. */
    private const val MAXIMUM_REPLAY = 24_000
    private const val WIDE_WINDOW = 65_536

    /** A wide window keeps the pages of one source together, so the task need not read them again. */
    private fun replayCeiling(ceiling: Int, wide: Boolean): Int =
        if (wide && ceiling in WIDE_WINDOW + 1 until Int.MAX_VALUE) maxOf(MAXIMUM_REPLAY, minOf(ceiling, EngineeringWorkingWindow.MAXIMUM_CONTEXT) / 3) else MAXIMUM_REPLAY

    /** One retained result. Larger windows keep a whole saved page instead of an extract. */
    fun githubResultTokens(contextTokens: Int): Int = (contextTokens / 16).coerceIn(64, 8_192)

    /** The page size of every saved GitHub cursor. */
    const val GITHUB_PAGE_BYTES = 8 * 1024

    /**
     * How much of one GitHub result the model sees at once. A fixed 8 KB showed 8 of 58 KB of the source that a
     * review had read, and 8 of 47 KB of a failed job's log, in a window of 461,000 tokens. The rest needed
     * further model rounds or was never read. A result still leaves room for three others beside it.
     */
    fun githubFirstPageBytes(contextTokens: Int, effort: IntelligenceEffort?): Int {
        // Int.MAX_VALUE denotes an unknown window, not a large one.
        if (contextTokens !in 1 until Int.MAX_VALUE) return GITHUB_PAGE_BYTES
        val wanted = when (effort) {
            IntelligenceEffort.PRO, IntelligenceEffort.ULTRA -> 32 * 1024
            IntelligenceEffort.DEEP -> 24 * 1024
            IntelligenceEffort.MEDIUM, IntelligenceEffort.BALANCED -> 16 * 1024
            else -> GITHUB_PAGE_BYTES
        }
        return minOf(wanted, minOf(contextTokens, EngineeringWorkingWindow.MAXIMUM_CONTEXT) / 4).coerceAtLeast(GITHUB_PAGE_BYTES)
    }

    /** Everything that stays in memory between two rounds. It must not be smaller than what a wide window can send. */
    fun githubRetainedTokens(contextTokens: Int): Int =
        if (contextTokens < WIDE_WINDOW) minOf(contextTokens / 3, 16_384) else minOf(contextTokens, EngineeringWorkingWindow.MAXIMUM_CONTEXT) / 3

    /** The smallest window tool work is planned for when nothing is known about the route. */
    const val UNKNOWN_TOOL_CONTEXT = 4096
    data class Allocation(val output: Int, val replay: Int, val ceiling: Int, val input: Int, val safety: Int)

    /** A saved tool configuration alone is not evidence that a request exposes executable tools. */
    fun needsConservativeToolReserve(githubMode: Boolean, requireExecution: Boolean, availableTools: Int): Boolean =
        githubMode || (requireExecution && availableTools > 0)

    /** Unknown provider context is not a verified unlimited capacity. Plan tool work before history/schema selection. */
    fun conservativeToolPlanningBudget(settings: TokenBudgetSettings, toolEvidenceRequired: Boolean, unknownToolWindow: Int = UNKNOWN_TOOL_CONTEXT): TokenBudgetSettings {
        if (!toolEvidenceRequired || settings.contextTokens != Int.MAX_VALUE) return settings
        // A larger window has room for the requested reply, as a route of known size does.
        if (unknownToolWindow > UNKNOWN_TOOL_CONTEXT) return settings.copy(contextTokens = unknownToolWindow)
        val output = settings.outputTokens.takeIf { it > 0 } ?: 768
        return settings.copy(contextTokens = UNKNOWN_TOOL_CONTEXT, outputTokens = minOf(output, 768))
    }
    fun inlineRecoveryCharacters(contextTokens: Int): Int =
        (contextTokens / 8).coerceIn(64, 2000) * 3

    fun allocate(context: Int, input: Int, output: Int, fallback: Int, wide: Boolean = false): Allocation {
        // Int.MAX_VALUE denotes unknown/unlimited, not a verified route capacity.
        val ceiling = if (context in 1 until Int.MAX_VALUE) context else fallback.coerceIn(0, 4096)
        val prompt = input.coerceAtLeast(0)
        val remaining = (RequestAdmission.maximumEstimatedPrompt(ceiling.toLong()) - prompt).coerceAtLeast(0).toInt()
        val evidence = minOf(4096, (remaining - 512).coerceAtLeast(0) / 2)
        val reply = minOf(output.coerceAtLeast(0), (remaining - evidence).coerceAtLeast(0))
        val replay = (RequestAdmission.maximumEstimatedPrompt(ceiling.toLong() - reply) - prompt).coerceIn(0, replayCeiling(ceiling, wide).toLong()).toInt()
        return Allocation(reply, replay, ceiling, prompt, RequestAdmission.estimateSafety(prompt.toLong() + replay).toInt())
    }

    /** Reserve tool receipts only for contracts that can actually be called in this plan. */
    fun forAdmittedTools(plan: ContextPlan, context: Int, output: Int, fallback: Int, githubTask: Boolean = false): Allocation? {
        if (plan.tools.none { it.modelVisible }) return null
        val github = githubTask || plan.tools.any { it.modelVisible && dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(it.name) != null }
        return forToolTurn(
            context,
            plan.promptTokens,
            output,
            fallback,
            minimumReplayTokens = if (github) MINIMUM_GITHUB_CYCLE_REPLAY else MINIMUM_TOOL_REPLAY,
            minimumOutputTokens = if (github) MINIMUM_GITHUB_FINAL_REPLY else MINIMUM_TOOL_REPLY,
            wide = github
        )
    }

    /** Keep an ordinary exact call/result envelope usable before any operation is dispatched. */
    fun forToolTurn(context: Int, input: Int, output: Int, fallback: Int, minimumReplayTokens: Int = MINIMUM_TOOL_REPLAY, minimumOutputTokens: Int = MINIMUM_TOOL_REPLY, wide: Boolean = false): Allocation {
        require(minimumReplayTokens > 0 && minimumOutputTokens > 0)
        val original = allocate(context, input, output, fallback, wide)
        val minimumReply = minOf(output.coerceAtLeast(0), minimumOutputTokens)
        val available = RequestAdmission.maximumEstimatedPrompt(original.ceiling.toLong() - minimumReply) - original.input
        // Reserve a larger exact replay only from existing context headroom.
        val target = minOf(MAX_TARGET_TOOL_REPLAY.toLong(), available)
        if (target < minimumReplayTokens || original.replay >= target && original.output >= minimumReply) return original
        val requiredPrompt = original.input.toLong() + target
        val replyHeadroom = original.ceiling.toLong() - requiredPrompt - RequestAdmission.estimateSafety(requiredPrompt)
        val reply = minOf(output.toLong().coerceAtLeast(0), replyHeadroom.coerceAtLeast(0)).toInt()
        if (reply < minimumReply) return original
        val replay = (RequestAdmission.maximumEstimatedPrompt(original.ceiling.toLong() - reply) - original.input).coerceIn(0, replayCeiling(original.ceiling, wide).toLong()).toInt()
        return original.copy(output = reply, replay = replay, safety = RequestAdmission.estimateSafety(original.input.toLong() + replay).toInt())
    }

    fun tokens(context: Int, input: Int, output: Int, fallback: Int): Int = allocate(context, input, output, fallback).replay
}
