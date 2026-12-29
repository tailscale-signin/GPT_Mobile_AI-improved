package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.WebSearchOptions
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Protected retry preferences. The live tool policy and search grants still govern each dispatch. */
@Serializable
data class AcceptedIntelligenceSettings(
    val schemaVersion: Int = 1,
    val recordKind: String = "ACCEPTED_INTELLIGENCE_SETTINGS",
    val effort: IntelligenceEffort? = null,
    val answerDetail: ResponseDetail? = null,
    val conversationReasoning: Boolean? = null,
    val profileReasoningPreferences: Map<String, ProfileReasoningPreference>? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val galleryOnly: Boolean = false,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val galleryOptions: WebSearchOptions? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val autoGallery: Boolean = false
) {
    val isPhotoTurn: Boolean get() = galleryOnly || autoGallery

    fun applyTo(current: ChatMcpToolConfig, galleryRetry: Boolean = false): ChatMcpToolConfig = current.copy(
        intelligenceEffort = effort,
        // Older accepted records omitted this field. Preserve their neutral length
        // instead of applying today's automatic defaults to a retry.
        answerDetail = answerDetail ?: ResponseDetail.NORMAL,
        reasoning = conversationReasoning,
        profileReasoningPreferences = profileReasoningPreferences?.toMap()
    ).let { restored ->
        // A gallery retry cannot become a model request or a new research/synthesis workflow.
        if (galleryOnly || galleryRetry && autoGallery) {
            restored.copy(galleryOnly = true, autoGallery = false, webSearch = galleryOptions, research = null, combined = null)
        } else if (autoGallery) {
            // A model fallback retry keeps the reviewed public query and never
            // reinterprets the original message as a fresh photo search.
            restored.copy(galleryOnly = false, autoGallery = false, webSearch = galleryOptions)
        } else {
            restored
        }
    }

    fun json(): JsonObject = codec.encodeToJsonElement(serializer(), this) as JsonObject

    /** A saved retry cannot borrow a missing profile preference from today's settings. */
    fun reasoningModeFor(profileUid: String): dev.chungjungsoo.gptmobile.data.context.ReasoningMode? {
        val preference = profileReasoningPreferences?.get(profileUid) ?: return null
        return dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPolicy.forRequest(
            legacyEnabled = false,
            explicit = preference,
            conversationOverride = conversationReasoning
        )
    }

    companion object {
        private val codec = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun capture(config: ChatMcpToolConfig): AcceptedIntelligenceSettings = AcceptedIntelligenceSettings(
            effort = config.intelligenceEffort,
            answerDetail = ResponseDetail.forNewMessage(config.intelligenceEffort, config.answerDetail, voiceResponse = config.voiceResponsePolicy != null),
            conversationReasoning = config.reasoning,
            profileReasoningPreferences = config.profileReasoningPreferences?.toMap(),
            galleryOnly = config.galleryOnly,
            galleryOptions = config.webSearch.takeIf { config.isPhotoTurn },
            autoGallery = config.autoGallery
        )

        fun decode(value: JsonObject?): AcceptedIntelligenceSettings? {
            if (value == null) return null
            require((value["recordKind"] as? JsonPrimitive)?.contentOrNull == "ACCEPTED_INTELLIGENCE_SETTINGS") { "The saved intelligence settings belong to a different record." }
            return codec.decodeFromJsonElement(serializer(), value).also { require(it.schemaVersion == 1) { "The saved intelligence settings require a newer app version." } }
        }
    }
}
