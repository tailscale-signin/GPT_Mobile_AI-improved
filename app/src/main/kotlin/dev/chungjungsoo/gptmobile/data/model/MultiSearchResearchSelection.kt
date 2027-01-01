package dev.chungjungsoo.gptmobile.data.model

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

@Serializable
enum class ResearchContentScope { WEB_AND_PAPERS, PAPERS_ONLY, WEB_ONLY }

/** A pointer to one selected report. No trust, provider grants or source text travel with it. */
@Serializable
data class ResearchContinuation(
    val reportId: String,
    val chatId: Int,
    val rootWorkId: String,
    val questionDigest: String
)

/** Leave acquisition time above the protected 90-second window per mandatory completion stage. */
val ResearchIntelligenceSettings.minimumResearchMinutes: Int
    get() = if (reviewRequirement == ResearchReviewRequirement.REQUIRED_INDEPENDENT) 4 else 2

private fun ResearchIntelligenceSettings.durationIssue(): String? =
    if (wallDeadlineSeconds in minimumResearchMinutes * 60..7200) null else "Choose a duration of $minimumResearchMinutes to 120 minutes"

/** Older chats keep their profile strategy until a new Research preset is selected. */
@Serializable
data class MultiSearchResearchSelection(
    val researchToggle: Boolean = false,
    val depth: Int = 0,
    val scope: ResearchContentScope = ResearchContentScope.WEB_AND_PAPERS,
    val gatewayConnectionUid: String? = null,
    val allowNativeFallback: Boolean = false,
    val crawlerProfileUid: String? = null,
    val enabledProviders: Set<String> = emptySet(),
    val intelligence: ResearchIntelligenceSettings? = null,
    // Absent on historical turns. Their accepted depth, limits and serialized identities stay intact.
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val effortPreset: IntelligenceEffort? = null,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val continuation: ResearchContinuation? = null
) {
    // The legacy depth of zero still means "off". Instant is the first active setting.
    fun withEffortPreset(effort: IntelligenceEffort) = copy(
        researchToggle = true,
        depth = effort.combinedStop.coerceAtLeast(1),
        effortPreset = effort
    )

    val presetSourceTarget: Int?
        get() = when (effortPreset) {
            IntelligenceEffort.INSTANT -> 2
            IntelligenceEffort.FAST -> 5
            IntelligenceEffort.MEDIUM -> 8
            IntelligenceEffort.BALANCED -> 10
            IntelligenceEffort.DEEP -> 30
            IntelligenceEffort.PRO, IntelligenceEffort.ULTRA -> 100
            null -> null
        }

    /** Bind the reviewed processing profile and clock to the turn, including time spent waiting in the queue. */
    internal fun withReviewedDefaults(defaults: ResearchIntelligenceSettings?): MultiSearchResearchSelection =
        if (!researchToggle || depth <= 0 || effortPreset == null || intelligence != null) {
            this
        } else {
            copy(intelligence = ResearchIntelligenceSettings.forNewResearch(defaults))
        }

    /** A frozen default matches only while the live choice still resolves to exactly that default. */
    internal fun matchesResearchTurn(accepted: MultiSearchResearchSelection, defaults: ResearchIntelligenceSettings?): Boolean {
        val current = copy(continuation = null)
        val turn = accepted.copy(continuation = null)
        return current == turn || current.withReviewedDefaults(defaults) == turn
    }

    val academicEligibleByUi: Boolean get() = researchToggle && depth > 0 && scope != ResearchContentScope.WEB_ONLY
    fun normalized() = copy(depth = depth.coerceIn(0, 100), enabledProviders = enabledProviders.filter { it.matches(Regex("[a-z0-9_-]{1,80}")) }.toSet())
    fun intensity(): ResearchIntensity? = when {
        !researchToggle || depth <= 0 -> null
        depth <= 34 -> ResearchIntensity.QUICK
        depth <= 74 -> ResearchIntensity.RESEARCH
        else -> ResearchIntensity.EXHAUSTIVE
    }
    fun applyTo(defaults: ModelDelegationSettings): ModelDelegationSettings {
        if (intensity() == null) return defaults
        val effort = effortPreset?.combinedStop?.coerceAtLeast(1) ?: depth
        val scaled = defaults.withStrategy(effort)
        // Bind one required goal before deriving the collection policy, ledger key and reader options.
        // No per-profile goal may add to the root total. A shortfall remains visible as partial coverage.
        val acquisition = presetSourceTarget?.let { target ->
            defaults.deepResearch.copy(customSourceTarget = target, reviewEvidence = true)
        } ?: defaults.deepResearch
        return scaled.copy(
            deepResearch = acquisition.forEffort(effort).copy(contentScope = scope),
            preparationTimeoutSeconds = when {
                effortPreset != null -> intelligence?.wallDeadlineSeconds?.coerceIn(60, 7200) ?: 900
                depth == 100 -> defaults.deepResearch.activeRunSeconds
                else -> scaled.preparationTimeoutSeconds
            }
        )
    }
}

internal fun MultiSearchResearchSelection.isPresetBlockedByIntelligenceSettings(settings: AppFeatureSettings): Boolean =
    effortPreset != null && settings.researchFeature.intelligence?.enabled == false

fun researchStartBlockReason(selection: MultiSearchResearchSelection, settings: AppFeatureSettings, profileUid: String, networkAllowed: Boolean): String? = when {
    !selection.researchToggle -> "Research is off"
    selection.depth <= 0 -> "Increase Research Depth to unlock"
    !settings.researchFeature.enabled -> "Research is disabled in settings"
    selection.effortPreset != null && (selection.intelligence ?: settings.researchFeature.intelligence)?.supported == false -> "Update the app to use these Research settings"
    selection.isPresetBlockedByIntelligenceSettings(settings) -> "Enable Research intelligence in settings"
    !settings.delegationFor(profileUid).deepResearch.enabled -> "Deep Research is disabled for this AI profile"
    !settings.isToolPluginEnabled(ToolPluginId.DEEP_RESEARCH) -> "Enable Deep Research in Plugins & Tools"
    !settings.isToolPluginSelected(profileUid, ToolPluginId.DEEP_RESEARCH) -> "Enable Deep Research for this AI profile"
    !networkAllowed -> "Network tools are disabled for this profile"
    else -> null
}

fun researchReadinessReason(selection: MultiSearchResearchSelection, settings: AppFeatureSettings, profileUid: String, networkAllowed: Boolean): String? =
    researchStartBlockReason(selection, settings, profileUid, networkAllowed)
        ?: (selection.intelligence ?: settings.researchFeature.intelligence)?.takeIf { selection.effortPreset != null }?.durationIssue()
        ?: when {
            selection.scope != ResearchContentScope.WEB_ONLY && !settings.delegationFor(profileUid).deepResearch.academicSources -> "Enable Papers and studies consent"
            selection.needsNativePaperRoute() && selection.scope == ResearchContentScope.PAPERS_ONLY -> "Select the built-in paper reader or enable native fallback. The connected reader cannot report per-request costs."
            else -> null
        }

internal fun MultiSearchResearchSelection.needsNativePaperRoute() =
    researchToggle && effortPreset != null && scope != ResearchContentScope.WEB_ONLY && gatewayConnectionUid != null && !allowNativeFallback

/** Academic execution remains blocked in Web only, even when web research is ready. */
fun academicUnlockReason(selection: MultiSearchResearchSelection, settings: AppFeatureSettings, profileUid: String, networkAllowed: Boolean): String? =
    if (selection.scope == ResearchContentScope.WEB_ONLY) "Web-only scope selected" else researchReadinessReason(selection, settings, profileUid, networkAllowed)
