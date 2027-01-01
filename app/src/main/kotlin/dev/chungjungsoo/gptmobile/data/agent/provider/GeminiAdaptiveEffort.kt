package dev.chungjungsoo.gptmobile.data.agent.provider

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import java.net.URI
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Native generateContent budgets and levels are distinct controls, never proxy controls. */
internal object GeminiAdaptiveEffort {
    private val budgetModels = setOf("gemini-2.5-flash-lite", "gemini-2.5-flash")

    private val minimalModels = setOf("gemini-3-flash-preview", "gemini-3.5-flash", "gemini-3.5-flash-lite", "gemini-3.6-flash")
    private val mediumModels = minimalModels + setOf("gemini-3.1-pro-preview", "gemini-3.7-flash", "gemini-3.8-flash")
    private val levelModels = mediumModels + "gemini-3-pro-preview"

    fun supportsDisable(apiUrl: String, model: String): Boolean = model in budgetModels && nativeEndpoint(apiUrl)

    private fun nativeEndpoint(apiUrl: String): Boolean = runCatching { URI(apiUrl) }.getOrNull()?.let {
        it.scheme.equals("https", true) &&
            it.host.equals("generativelanguage.googleapis.com", true) &&
            it.userInfo == null &&
            it.port in setOf(-1, 443) &&
            it.rawPath in setOf("", "/") &&
            it.query == null &&
            it.fragment == null
    } == true

    fun explicitOff(apiUrl: String, model: String, constraints: RequestConstraints): Boolean =
        supportsDisable(apiUrl, model) &&
            (!constraints.allowReasoning || constraints.reasoningModeOverride == ReasoningMode.OFF || constraints.intelligenceEffort == IntelligenceEffort.INSTANT)

    /**
     * Explicit On may enable a previously disabled profile only on an inspected
     * native model route with room for a visible answer. Never invent proxy controls.
     */
    fun explicitOnForDisabledProfile(apiUrl: String, model: String, cap: Int?, constraints: RequestConstraints): Boolean =
        nativeEndpoint(apiUrl) &&
            model in (budgetModels + levelModels) &&
            !explicitOff(apiUrl, model, constraints) &&
            (cap ?: 0) >= 1536 &&
            constraints.allowReasoning &&
            constraints.reasoningEnabled(false) &&
            !constraints.sourceTranslation &&
            constraints.requestRole in setOf(null, "primary", "synthesis", "benchmark", "benchmark-readiness", "intelligence-plan", "intelligence-review", "intelligence-repair")

    fun explicitOnBudget(apiUrl: String, model: String, cap: Int?, constraints: RequestConstraints): Int? =
        1024.takeIf { model in budgetModels && explicitOnForDisabledProfile(apiUrl, model, cap, constraints) }

    fun target(apiUrl: String, model: String, profileReasoning: Boolean, constraints: RequestConstraints): Int? {
        // Neutral native levels have no generic provider effort. Use a numeric budget
        // only on the known Flash routes and only for a full answer.
        val intermediate = constraints.intelligenceEffort in setOf(IntelligenceEffort.MEDIUM, IntelligenceEffort.BALANCED) &&
            constraints.requestRole in setOf(null, "primary", "synthesis", "benchmark", "benchmark-readiness")
        if (!supportsDisable(apiUrl, model) ||
            constraints.intelligenceEffort == IntelligenceEffort.INSTANT ||
            constraints.sourceTranslation ||
            !constraints.reasoningEnabled(profileReasoning) ||
            constraints.gitHubEffort != null ||
            constraints.maximizeReasoning ||
            constraints.reasoningModeOverride == ReasoningMode.OFF ||
            (!intermediate && constraints.preferredIntelligenceEffort() == null)
        ) {
            return null
        }
        if (constraints.intelligenceEffort != null && constraints.requestRole in setOf("intelligence-plan", "intelligence-review")) return 512
        return when (constraints.intelligenceEffort) {
            IntelligenceEffort.FAST -> 1024
            IntelligenceEffort.MEDIUM -> 2048
            IntelligenceEffort.BALANCED -> 3072
            IntelligenceEffort.DEEP -> 4096
            IntelligenceEffort.PRO, IntelligenceEffort.ULTRA -> 8192
            else -> null
        }
    }

    /** Levels are advisory; none of these models guarantees reasoning can be disabled. */
    fun level(apiUrl: String, model: String, profileReasoning: Boolean, constraints: RequestConstraints): String? {
        if (model !in levelModels ||
            !nativeEndpoint(apiUrl) ||
            !constraints.reasoningEnabled(profileReasoning) ||
            constraints.gitHubEffort != null ||
            constraints.maximizeReasoning ||
            constraints.reasoningModeOverride == ReasoningMode.OFF ||
            !constraints.allowReasoning ||
            constraints.sourceTranslation ||
            constraints.requestRole !in setOf(null, "primary", "synthesis", "benchmark", "benchmark-readiness", "intelligence-plan", "intelligence-review", "intelligence-repair")
        ) {
            return null
        }
        if (constraints.intelligenceEffort != null && constraints.requestRole in setOf("intelligence-plan", "intelligence-review")) return "LOW"
        return when (constraints.intelligenceEffort) {
            IntelligenceEffort.INSTANT -> if (model in minimalModels) "MINIMAL" else "LOW"
            IntelligenceEffort.FAST -> "LOW"
            IntelligenceEffort.MEDIUM, IntelligenceEffort.BALANCED -> if (model in mediumModels) "MEDIUM" else null
            IntelligenceEffort.DEEP, IntelligenceEffort.PRO, IntelligenceEffort.ULTRA -> "HIGH"
            else -> null
        }
    }

    /** Both budget models accept zero or a budget of at least 512. Leave visible output headroom at every cap. */
    fun bound(generation: JsonObject, target: Int, cap: Long, minimumVisibleTokens: Long): JsonObject {
        require(target in 512..8192 && cap > 0 && minimumVisibleTokens >= 0)
        val thinking = generation["thinkingConfig"] as? JsonObject
        require(thinking != null) { "GEMINI_ADAPTIVE_CONFIG_INVALID: no inference was sent." }
        // Thought disclosure is independent of reasoning consumption.
        val disclosure = thinking["includeThoughts"]
        require(disclosure == null || disclosure == JsonPrimitive(true) || disclosure == JsonPrimitive(false)) {
            "GEMINI_ADAPTIVE_CONFIG_INVALID: no inference was sent."
        }
        val existing = thinking["thinkingBudget"]
        val previous = (existing as? JsonPrimitive)
            ?.takeUnless { it.isString }
            ?.content?.toLongOrNull()
        require(existing == null || (previous != null && (previous == -1L || previous == 0L || previous >= 512L))) {
            "GEMINI_ADAPTIVE_BUDGET_INVALID: no inference was sent."
        }
        // A non-null adapter-owned budget is admitted only for budget models.
        // A level-only payload cannot prove the required visible-output reserve.
        require(!thinking.containsKey("thinkingLevel")) {
            "GEMINI_ADAPTIVE_CONTROLS_CONFLICT: no inference was sent."
        }
        if (previous == 0L) return generation
        require(existing != null || disclosure == JsonPrimitive(true)) {
            "GEMINI_ADAPTIVE_CONFIG_INVALID: no inference was sent."
        }
        val reserve = maxOf(1024L, minimumVisibleTokens).coerceAtMost(cap)
        // A later admission may shrink the available output again. It must not
        // restore optional reasoning already removed by a preceding admission.
        val previousBudget = previous?.takeIf { it > 0 }
        val budget = minOf(target.toLong(), previousBudget ?: Long.MAX_VALUE, cap / 2, cap - reserve)
            .takeIf { it >= 512 } ?: 0L
        return JsonObject(generation + ("thinkingConfig" to JsonObject(thinking + ("thinkingBudget" to JsonPrimitive(budget)))))
    }
}
