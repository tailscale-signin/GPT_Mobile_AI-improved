package dev.chungjungsoo.gptmobile.data.model

import kotlinx.serialization.Serializable

/** Optional capabilities are explicit for each profile, including restored legacy profiles. */
@Serializable
data class ProfileBehaviorSettings(
    val delegationEnabled: Boolean = false,
    val delegationCloudPermission: dev.chungjungsoo.gptmobile.data.delegation.ScopedPermission = dev.chungjungsoo.gptmobile.data.delegation.ScopedPermission.INHERIT,
    val crawlersEnabled: Boolean = false,
    val crawlerToolIds: Set<String> = emptySet(),
    /** Distinguishes first enablement from an intentionally empty saved reader selection. */
    @kotlinx.serialization.EncodeDefault
    val crawlerSelectionInitialized: Boolean = false,
    /** New profiles allow 100 pages; FeatureSettingsJson retains legacy omitted/default ceilings. */
    val maxCrawlPages: Int = 100,
    @kotlinx.serialization.EncodeDefault
    val crawlerSettingsVersion: Int = 1,
    /** Null inherits the service configuration; custom settings still share global limits. */
    val crawlerIntelligence: CrawlerIntelligenceSettings? = null,
    val toolPluginStates: Map<String, Boolean> = emptyMap(),
    val researchDepthOverride: Int? = null,
    val researchEnabledOverride: Boolean? = null,
    val academicSourcesAllowed: Boolean? = null
) {
    fun withCrawlersEnabled(enabled: Boolean, nativeReaderAllowed: Boolean): ProfileBehaviorSettings = copy(
        crawlersEnabled = enabled,
        crawlerToolIds = if (enabled && !crawlerSelectionInitialized && crawlerToolIds.isEmpty() && nativeReaderAllowed) setOf(":read_url") else crawlerToolIds,
        crawlerSelectionInitialized = crawlerSelectionInitialized || enabled
    )

    fun normalized() = copy(
        maxCrawlPages = maxCrawlPages.coerceIn(1, if (crawlerSettingsVersion == 1) 100 else 20),
        crawlerIntelligence = crawlerIntelligence?.normalized()
    )
}

fun AppFeatureSettings.delegationFor(profileUid: String): ModelDelegationSettings =
    delegation.copy(
        enabled = delegation.enabled && profileBehavior[profileUid]?.delegationEnabled == true,
        cloudPermission = if (profileBehavior[profileUid]?.delegationCloudPermission == dev.chungjungsoo.gptmobile.data.delegation.ScopedPermission.DENY) dev.chungjungsoo.gptmobile.data.delegation.ScopedPermission.DENY else delegation.cloudPermission,
        deepResearch = delegation.deepResearch.copy(
            enabled = profileBehavior[profileUid]?.researchEnabledOverride ?: delegation.deepResearch.enabled,
            academicSources = profileBehavior[profileUid]?.academicSourcesAllowed ?: delegation.deepResearch.academicSources
        )
    ).let { value -> profileBehavior[profileUid]?.researchDepthOverride?.let(value::withStrategy) ?: value }
