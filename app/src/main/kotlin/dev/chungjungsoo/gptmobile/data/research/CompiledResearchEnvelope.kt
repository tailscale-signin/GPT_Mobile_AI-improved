package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.agent.provider.ProviderRouteCapacity
import dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
internal enum class ResearchContextSource { VERIFIED_ROUTE, DECLARED, CONSERVATIVE_POLICY }

@Serializable
internal enum class ResearchTokenCountSource { EXACT_TOKENIZER, CONSERVATIVE_ESTIMATE }

/** Runtime observations are usable only for their exact model, route and capability revision. */
internal data class ResearchContextCapacity(
    val profileUid: String,
    val model: String,
    val routeKey: String,
    val capabilityRevision: String,
    val contextTokens: Int,
    val observedAtMillis: Long
) {
    fun matches(profile: PlatformV2): Boolean = profileUid == profile.uid && model == profile.model && routeKey == ProviderRouteCapacity.key(profile) && contextTokens > 0 && capabilityRevision.isNotBlank()
}

/** A no-tools stage is admitted and transmitted from the same complete logical envelope. */
@Serializable
internal data class CompiledResearchEnvelope(
    val profileUid: String,
    val profileRevision: String,
    val model: String,
    val routeKey: String,
    val capabilityRevision: String?,
    val stage: ResearchModelStage,
    val systemPrompt: String,
    val prompt: String,
    val outputTokens: Int,
    val effectiveContextTokens: Int,
    val observedContextTokens: Int?,
    val capacitySource: ResearchContextSource,
    val inputTokens: Int,
    val tokenCountSource: ResearchTokenCountSource,
    val tokenizerRevision: String?,
    val safetyTokens: Int,
    val wrapperTokens: Int = 16,
    val toolCatalogTokens: Int = 0,
    val toolResultReserveTokens: Int = 0,
    val schemaVersion: Int = 1
) {
    val totalReservedTokens: Long get() = inputTokens.toLong() + outputTokens + safetyTokens + wrapperTokens + toolCatalogTokens + toolResultReserveTokens
    val fits: Boolean get() = totalReservedTokens <= effectiveContextTokens
    val digest: String get() = researchHash(
        buildJsonObject {
            put("schema", schemaVersion)
            put("profile", profileUid)
            put("profileRevision", profileRevision)
            put("model", model)
            put("route", routeKey)
            put("capabilityRevision", capabilityRevision)
            put("stage", stage.name)
            put("system", systemPrompt)
            put("prompt", prompt)
            put("output", outputTokens)
            put("context", effectiveContextTokens)
            put("input", inputTokens)
            put("tokenizerRevision", tokenizerRevision)
            put("safety", safetyTokens)
            put("wrapper", wrapperTokens)
            put("toolCatalog", toolCatalogTokens)
            put("toolResultReserve", toolResultReserveTokens)
            put("capacitySource", capacitySource.name)
            put("observedContext", observedContextTokens)
            put("tokenCountSource", tokenCountSource.name)
        }.toString()
    )

    /** Telemetry records the admitted shape and provenance, never source text or route credentials. */
    fun diagnosticReceipt() = buildJsonObject {
        put("schemaVersion", schemaVersion)
        put("envelopeDigest", digest)
        put("profileRevision", profileRevision)
        put("routeHash", researchHash(routeKey))
        put("capabilityRevisionHash", capabilityRevision?.let(::researchHash))
        put("tokenizerRevisionHash", tokenizerRevision?.let(::researchHash))
        put("stage", stage.name)
        put("inputTokens", inputTokens)
        put("outputTokens", outputTokens)
        put("effectiveContextTokens", effectiveContextTokens)
        put("observedContextTokens", observedContextTokens)
        put("capacitySource", capacitySource.name)
        put("tokenCountSource", tokenCountSource.name)
        put("safetyTokens", safetyTokens)
        put("wrapperTokens", wrapperTokens)
        put("toolCatalogTokens", toolCatalogTokens)
        put("toolResultReserveTokens", toolResultReserveTokens)
        put("fits", fits)
    }

    fun validateDispatch(
        profile: PlatformV2,
        transmittedSystemPrompt: String,
        transmittedPrompt: String,
        transmittedOutputTokens: Int,
        currentCapabilityRevision: String? = capabilityRevision
    ) {
        check(schemaVersion == 1 && fits) { "RESEARCH_CONTEXT_ALLOWANCE: The complete stage does not fit the admitted context." }
        check(profile.uid == profileUid && profile.model == model && ProviderRouteCapacity.key(profile) == routeKey && ConfiguredDispatchAuthority.profileRevision(profile) == profileRevision) {
            "RESEARCH_ENVELOPE_ROUTE_CHANGED: Recompile this unfinished stage for the selected route."
        }
        check(currentCapabilityRevision == capabilityRevision) { "RESEARCH_ENVELOPE_CAPABILITY_CHANGED: Refresh capacity and recompile this stage." }
        check(transmittedSystemPrompt == systemPrompt && transmittedPrompt == prompt && transmittedOutputTokens == outputTokens) {
            "RESEARCH_ENVELOPE_CHANGED: Admission and transmission must use the same complete stage."
        }
    }
}

internal class ResearchEnvelopeScope(val envelope: CompiledResearchEnvelope) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ResearchEnvelopeScope>
}
