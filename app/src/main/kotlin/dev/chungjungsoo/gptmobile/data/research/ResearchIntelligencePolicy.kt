package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.context.ConfiguredDispatchAuthority
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.delegation.CanonicalModelIdentity
import dev.chungjungsoo.gptmobile.data.delegation.ModelIndependence
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.ResearchPolicyProvenance
import dev.chungjungsoo.gptmobile.data.model.ResearchReviewRequirement
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileMode
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileSelection
import dev.chungjungsoo.gptmobile.data.model.RetrievalStrategy
import dev.chungjungsoo.gptmobile.data.model.isPrivateDestination
import dev.chungjungsoo.gptmobile.data.retrieval.RetrievalProfileResolver
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
enum class ResearchModelRole { WORKER, EXAMINER, REVIEWER, WRITER }

/** No credentials or mutable display names are persisted in the accepted route. */
@Serializable
data class ResearchAcceptedRoute(
    val selection: RetrievalProfileSelection,
    val profileUid: String? = null,
    val profileRevision: String? = null,
    val modelKey: String? = null,
    val model: String? = null,
    val localOnlyRequired: Boolean = false,
    val capabilityRevision: String? = null,
    val unavailableReason: String? = null
) {
    val available: Boolean get() = profileUid != null && profileRevision != null && unavailableReason == null

    fun currentProfile(profiles: List<PlatformV2>): PlatformV2? {
        if (!available) return null
        return profiles.filter { it.uid == profileUid }.singleOrNull()?.takeIf {
            it.enabled && ConfiguredDispatchAuthority.profileRevision(it) == profileRevision
        }
    }
}

/** Frozen once at acceptance. A restart must load this record, never recompute it from preferences. */
@Serializable
data class ResearchIntelligencePolicy(
    val schemaVersion: Int = 1,
    val enabled: Boolean,
    val provenance: ResearchPolicyProvenance,
    val acceptedAtMillis: Long,
    val deadlineAtMillis: Long,
    val permissionRevision: String = "",
    val sourceGoal: Int = 0,
    val strategy: RetrievalStrategy = RetrievalStrategy.ADAPTIVE,
    val acquisitionWorkers: Int = 8,
    val inferenceSlots: Int = 2,
    val pageAttemptLimit: Int = 100,
    val cloudBudgetMicros: Long = 500_000L,
    val caching: Boolean = true,
    val verification: Boolean = true,
    val completionReservePercent: Int = 20,
    val reviewRequirement: ResearchReviewRequirement = ResearchReviewRequirement.PREFERRED_INDEPENDENT,
    val worker: ResearchAcceptedRoute,
    val fallback: ResearchAcceptedRoute? = null,
    val examiner: ResearchAcceptedRoute,
    val reviewer: ResearchAcceptedRoute? = null,
    val writer: ResearchAcceptedRoute,
    val privateSourcesOnly: Boolean = false,
    val cloudProcessingAllowed: Boolean = false,
    val settingsOrigin: String = "VERSIONED_DEFAULT",
    val unsupportedSettingsDigest: String? = null,
    // Omit the new default so old accepted policy digests remain unchanged.
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val automaticEffort: IntelligenceEffort? = null
) {
    fun serializedJson(): String = codec.encodeToString(this)
    fun digest(): String = researchHash(serializedJson())

    internal fun automaticEffortFor(task: String): IntelligenceEffort? =
        automaticEffort?.takeUnless { hasExplicitResearchSourceGoal(task) }
    fun routeForRole(role: ResearchModelRole): ResearchAcceptedRoute? = when (role) {
        ResearchModelRole.WORKER -> worker
        ResearchModelRole.EXAMINER -> examiner
        ResearchModelRole.REVIEWER -> reviewer
        ResearchModelRole.WRITER -> writer
    }

    // Using the accepted chat participant for its own work is not delegation.
    // Callers must also revalidate the registered profile, permissions and price.
    internal fun permitsCloudRoute(route: ResearchAcceptedRoute, primaryUid: String?, helpersAllowed: Boolean): Boolean {
        if (!enabled || privateSourcesOnly || !route.available || route.localOnlyRequired) return false
        val direct = !primaryUid.isNullOrBlank() && route.profileUid == primaryUid && (route == worker || route == writer)
        return direct || cloudProcessingAllowed && helpersAllowed
    }

    val independentReviewAvailable: Boolean get() = reviewer?.available == true && reviewer.modelKey != null && reviewer.modelKey != worker.modelKey

    companion object {
        private val codec = Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
        }

        fun decode(raw: String): ResearchIntelligencePolicy = codec.decodeFromString<ResearchIntelligencePolicy>(raw).also {
            require(it.schemaVersion == 1) { "RESEARCH_POLICY_UNSUPPORTED: Accepted policy requires a newer application." }
            require(it.acquisitionWorkers in 1..8 && it.inferenceSlots in 1..2 && it.pageAttemptLimit in 1..200 && it.cloudBudgetMicros >= 0)
            require(it.deadlineAtMillis >= it.acceptedAtMillis && it.completionReservePercent in 1..90)
        }

        fun freeze(
            settings: ResearchIntelligenceSettings?,
            active: PlatformV2,
            profiles: List<PlatformV2>,
            verifiedGateways: Set<String>,
            acceptedAtMillis: Long,
            permissionRevision: String = "",
            sourceGoal: Int = 0,
            privateSourcesOnly: Boolean = false,
            gatewayCapabilityRevisions: Map<String, String> = emptyMap(),
            cloudProcessingAllowed: Boolean = false,
            settingsOrigin: String = if (settings == null) "LEGACY" else "VERSIONED_DEFAULT"
        ): ResearchIntelligencePolicy {
            val unsupported = settings != null && !settings.supported
            val selected = settings?.takeUnless { unsupported }?.validated()
            val legacy = settings == null
            val preferences = selected ?: if (unsupported) {
                ResearchIntelligenceSettings(enabled = false, provenance = ResearchPolicyProvenance.UNSUPPORTED_FUTURE, cloudBudgetMicros = 0)
            } else {
                ResearchIntelligenceSettings(
                    enabled = false,
                    provenance = ResearchPolicyProvenance.LEGACY_UNKNOWN,
                    defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.ACTIVE_CHAT)
                )
            }
            fun bind(selection: RetrievalProfileSelection): ResearchAcceptedRoute {
                val resolved = RetrievalProfileResolver.resolve(selection, active.uid, profiles, verifiedGateways)
                val target = resolved.profile
                val gatewayLocal = target?.uid in verifiedGateways
                val localOnly = selection.mode == RetrievalProfileMode.GATEWAY || gatewayLocal
                val privateAllowed = target != null && (target.compatibleType == ClientType.LITERT_LM || gatewayLocal && target.isPrivateDestination())
                val reason = when {
                    unsupported -> "RESEARCH_POLICY_UNSUPPORTED"
                    target == null -> resolved.reason
                    localOnly && !gatewayLocal -> "GATEWAY_LOCAL_CAPABILITY_UNAVAILABLE"
                    privateSourcesOnly && !privateAllowed -> "PRIVATE_SOURCE_ROUTE_UNAVAILABLE"
                    else -> null
                }
                return ResearchAcceptedRoute(
                    selection = selection,
                    profileUid = target?.uid,
                    profileRevision = target?.let(ConfiguredDispatchAuthority::profileRevision),
                    modelKey = target?.let { CanonicalModelIdentity.resolve(it).canonical },
                    model = target?.model,
                    localOnlyRequired = localOnly,
                    capabilityRevision = target?.uid?.let(gatewayCapabilityRevisions::get),
                    unavailableReason = reason
                )
            }
            val worker = bind(preferences.defaultProfile)
            val examiner = preferences.examinerProfile?.let(::bind) ?: worker
            val writer = preferences.writerProfile?.let(::bind) ?: worker
            val fallback = preferences.fallbackProfile?.let(::bind)?.let { candidate ->
                if (candidate.profileUid != null && candidate.profileUid == worker.profileUid) candidate.copy(unavailableReason = "FALLBACK_SAME_ROUTE") else candidate
            }
            val reviewer = preferences.reviewerProfile?.let(::bind)?.let { candidate ->
                val producer = worker.currentProfile(profiles)
                val judge = candidate.currentProfile(profiles)
                val independent = producer != null && judge != null && CanonicalModelIdentity.independence(producer, judge) == ModelIndependence.DIFFERENT
                if (preferences.reviewRequirement == ResearchReviewRequirement.REQUIRED_INDEPENDENT && !independent) {
                    candidate.copy(unavailableReason = "INDEPENDENT_REVIEWER_UNAVAILABLE")
                } else {
                    candidate
                }
            }
            val duration = preferences.wallDeadlineSeconds * 1000L
            val deadline = if (acceptedAtMillis > Long.MAX_VALUE - duration) Long.MAX_VALUE else acceptedAtMillis + duration
            return ResearchIntelligencePolicy(
                enabled = !legacy && preferences.enabled,
                provenance = preferences.provenance,
                acceptedAtMillis = acceptedAtMillis,
                deadlineAtMillis = deadline,
                permissionRevision = permissionRevision,
                sourceGoal = sourceGoal,
                strategy = preferences.strategy,
                acquisitionWorkers = preferences.acquisitionWorkers,
                inferenceSlots = preferences.inferenceSlots,
                pageAttemptLimit = preferences.pageAttemptLimit,
                cloudBudgetMicros = preferences.cloudBudgetMicros,
                caching = preferences.caching,
                verification = preferences.verification,
                completionReservePercent = preferences.completionReservePercent,
                reviewRequirement = preferences.reviewRequirement,
                worker = worker,
                fallback = fallback,
                examiner = examiner,
                reviewer = reviewer,
                writer = writer,
                privateSourcesOnly = privateSourcesOnly,
                cloudProcessingAllowed = cloudProcessingAllowed,
                settingsOrigin = settingsOrigin,
                unsupportedSettingsDigest = settings?.takeIf { unsupported }?.let { researchHash(codec.encodeToString(it)) }
            )
        }
    }
}

/** Explicit source counts remain binding when the intelligence slider is selected. */
internal fun hasExplicitResearchSourceGoal(task: String): Boolean {
    val count = "(?:[0-9]+|one|two|three|four|five|six|seven|eight|nine|ten|twenty|thirty|fifty|hundred)"
    val noun = "(?:sources?|papers?|studies|references?|citations?|publications?)"
    return Regex("(?i)\\b$count(?:\\s*\\+)?\\s+(?:[\\w-]+\\s+){0,2}$noun\\b|\\b$noun\\s*[:=]\\s*[0-9]+\\b").containsMatchIn(task)
}
