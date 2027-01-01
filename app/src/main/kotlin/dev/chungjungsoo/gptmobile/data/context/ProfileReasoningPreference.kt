package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Provenance distinguishes an intentional preference from an older boolean default. */
@Serializable
enum class ReasoningPreferenceOrigin { DEFAULT, USER, LEGACY_PROFILE, LEGACY_LLAMA }

@Serializable
data class ProfileReasoningPreference(
    val mode: ReasoningMode = ReasoningMode.AUTO,
    val origin: ReasoningPreferenceOrigin = ReasoningPreferenceOrigin.DEFAULT,
    val llama: LlamaReasoningOptions? = null
) {
    val title: String
        get() = if (origin == ReasoningPreferenceOrigin.LEGACY_PROFILE && mode == ReasoningMode.OFF) {
            "Follow slider in new chats"
        } else {
            when (mode) {
                ReasoningMode.AUTO -> "Follow slider"
                ReasoningMode.ON -> "Always on"
                ReasoningMode.OFF -> "Always off"
            }
        }

    val explanation: String
        get() = when (mode) {
            ReasoningMode.AUTO -> "The slider requests a supported reasoning level from Instant through Ultra."
            ReasoningMode.ON -> "Keep reasoning enabled and let the slider choose a supported effort."
            ReasoningMode.OFF -> if (origin == ReasoningPreferenceOrigin.LEGACY_PROFILE) {
                "The older saved setting remains off for earlier turns. New messages follow the slider. Choose Always off to disable reasoning explicitly."
            } else {
                "Reasoning stays off at every effort level. Evidence gathering and checking can still increase."
            }
        }
}

/** Frozen with the accepted turn. Null fields leave the corresponding server settings alone. */
@Serializable
data class LlamaReasoningOptions(
    val effort: String? = null,
    val budgetTokens: Int? = null,
    val budgetMessage: String? = null,
    val preserve: Boolean? = null
) {
    fun isValid(): Boolean = (effort == null || effort == "slider" || effort in LEVELS) &&
        (budgetTokens == null || budgetTokens in -1..16_777_216) &&
        (budgetMessage == null || budgetMessage.isNotBlank() && budgetMessage.length <= 512 && budgetMessage.none(Char::isISOControl))

    /** Keep a fixed choice or follow the accepted slider. A template rejection must never cause a retry. */
    fun resolve(
        mode: ReasoningMode,
        slider: IntelligenceEffort?,
        levels: List<String> = emptyList(),
        rejected: List<String> = emptyList(),
        supportsPreserve: Boolean? = null
    ): LlamaReasoningOptions {
        require(isValid()) { "Check the llama.cpp reasoning controls for this profile." }
        if (slider == IntelligenceEffort.INSTANT) return LlamaReasoningOptions(budgetTokens = 0)
        val history = preserve?.takeIf { !it || mode != ReasoningMode.OFF && supportsPreserve != false }
        if (mode == ReasoningMode.OFF) return LlamaReasoningOptions(budgetTokens = budgetTokens?.takeIf { it == 0 }, preserve = history)
        val automatic = if (effort == "slider") {
            when (slider) {
                IntelligenceEffort.INSTANT -> null
                IntelligenceEffort.FAST -> "low" to 256
                IntelligenceEffort.MEDIUM -> "medium" to 768
                IntelligenceEffort.BALANCED -> "medium" to 1024
                IntelligenceEffort.DEEP -> "high" to 3072
                IntelligenceEffort.PRO -> "xhigh" to 8192
                // Ultra may use a distinct template effort without raising the local token cap.
                IntelligenceEffort.ULTRA -> (if ("max" in levels) "max" else "xhigh") to 8192
                null -> null
            }
        } else {
            null
        }
        val budget = budgetTokens ?: automatic?.second
        val requested = if (effort == "slider") automatic?.first else effort
        val selected = when {
            requested == null || budget == 0 -> null
            levels.isEmpty() -> requested.takeUnless { it in rejected }
            else -> LEVELS.take(LEVELS.indexOf(requested) + 1).lastOrNull { it in levels && it !in rejected }
        }
        return LlamaReasoningOptions(selected, budget, budgetMessage, history)
    }

    /** Call after the verified template toggle and before token measurement. */
    internal fun applyTo(root: JsonObject): JsonObject {
        require(isValid() && effort != "slider")
        val fields = root.toMutableMap()
        effort?.let { fields["reasoning_effort"] = JsonPrimitive(it) }
        budgetTokens?.let { fields["reasoning_budget_tokens"] = JsonPrimitive(it) }
        budgetMessage?.let { fields["reasoning_budget_message"] = JsonPrimitive(it) }
        preserve?.let {
            val kwargs = (fields["chat_template_kwargs"] as? JsonObject).orEmpty()
            fields["chat_template_kwargs"] = JsonObject(kwargs + ("preserve_reasoning" to JsonPrimitive(it)))
        }
        return JsonObject(fields)
    }

    override fun toString(): String = "LlamaReasoningOptions(effort=$effort, budgetTokens=$budgetTokens, hasMessage=${budgetMessage != null}, preserve=$preserve)"

    companion object {
        private val LEVELS = listOf("minimal", "low", "medium", "high", "xhigh", "max")
    }
}

data class ResolvedProfileReasoning(val mode: ReasoningMode, val source: String)

object ProfileReasoningPolicy {
    /** Never reinterpret an existing false value as consent to enable reasoning. */
    fun capture(
        legacyEnabled: Boolean,
        explicit: ProfileReasoningPreference?,
        legacyLlamaMode: ReasoningMode? = null
    ): ProfileReasoningPreference = explicit ?: legacyLlamaMode?.let {
        ProfileReasoningPreference(it, ReasoningPreferenceOrigin.LEGACY_LLAMA)
    } ?: ProfileReasoningPreference(
        if (legacyEnabled) ReasoningMode.AUTO else ReasoningMode.OFF,
        ReasoningPreferenceOrigin.LEGACY_PROFILE
    )

    /** Resolve only fresh slider turns. Frozen retries, explicit settings and
     * legacy local template permissions retain the original selection. */
    fun forSlider(preference: ProfileReasoningPreference, effort: dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort?): ProfileReasoningPreference =
        if (effort != null && preference.origin == ReasoningPreferenceOrigin.LEGACY_PROFILE && preference.mode == ReasoningMode.OFF) {
            preference.copy(mode = ReasoningMode.AUTO)
        } else {
            preference
        }

    /** Admission previews and capability checks use the same permission as final dispatch. */
    fun forRequest(
        legacyEnabled: Boolean,
        explicit: ProfileReasoningPreference?,
        legacyLlamaMode: ReasoningMode? = null,
        conversationOverride: Boolean? = null
    ): ReasoningMode = resolve(
        capture(legacyEnabled, explicit, legacyLlamaMode),
        when (conversationOverride) {
            true -> ReasoningMode.ON
            false -> ReasoningMode.OFF
            null -> null
        },
        allowed = true
    ).mode

    fun resolve(preference: ProfileReasoningPreference, conversation: ReasoningMode?, allowed: Boolean): ResolvedProfileReasoning = when {
        !allowed -> ResolvedProfileReasoning(ReasoningMode.OFF, "REQUEST_RESTRICTION")
        conversation == ReasoningMode.OFF -> ResolvedProfileReasoning(ReasoningMode.OFF, "CONVERSATION_OFF")
        conversation == ReasoningMode.ON -> ResolvedProfileReasoning(ReasoningMode.ON, "CONVERSATION_ON")
        else -> ResolvedProfileReasoning(preference.mode, "PROFILE_${preference.origin.name}")
    }
}
