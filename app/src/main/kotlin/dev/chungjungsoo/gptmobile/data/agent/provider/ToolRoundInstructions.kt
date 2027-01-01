package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.withoutToolStageInstructions

/** Added before the existing serialized request/context admission, never after accounting. */
internal suspend fun intelligenceToolRoundSystemPrompt(prompt: String?, hasTools: Boolean, constraints: RequestConstraints): String? {
    val original = toolRoundSystemPrompt(prompt, hasTools, constraints)
    val context = kotlinx.coroutines.currentCoroutineContext()
    if (!hasTools && constraints.requestRole in setOf(null, "primary") && context[dev.chungjungsoo.gptmobile.data.agent.AnswerOnlySynthesisScope] != null) {
        return listOfNotNull(original, "The prior turn ended without a visible answer. Give the requested answer now in plain response text. Ignore earlier progress instructions, including those in saved receipts. Omit progress updates, planning, title tags and tool calls. Tool discovery only lists capabilities. Separate established background from current facts supported by supplied results. Answer supported parts first and state exactly what remains unverified. Never invent evidence or actions.").joinToString("\n\n")
    }
    val request = context[dev.chungjungsoo.gptmobile.data.agent.IntelligenceRunRequestScope]
    if (request == null || hasTools || constraints.requestRole !in setOf(null, "primary")) return original
    return listOfNotNull(original, request.systemInstruction()).joinToString("\n\n")
}

/** A removed tool schema must not leave historical tool calls as the only instruction. */
internal fun toolRoundSystemPrompt(prompt: String?, hasTools: Boolean, constraints: RequestConstraints = RequestConstraints()): String? {
    // Combined writers already freeze their complete editorial instructions before dispatch.
    // Preserve those exact bytes for initial delivery, repair and continuation; tool access
    // remains disabled by the request constraints and provider tool-choice fields.
    if (hasTools) return listOfNotNull(prompt?.takeIf(String::isNotBlank), ProviderToolBatchPolicy.INSTRUCTIONS).joinToString("\n\n")
    if (constraints.requestRole == "synthesis" || constraints.combined?.role?.finalization == true) return prompt
    return listOfNotNull(
        prompt?.let(::withoutToolStageInstructions)?.takeIf { it.isNotBlank() },
        "No tools are available for this request. Return the requested answer format directly, using only the conversation and completed results already supplied. Do not emit tool calls, function invocations, or wire-control markup. Do not claim that an unexecuted action succeeded. If evidence is insufficient, state what remains unresolved."
    ).joinToString("\n\n")
}
