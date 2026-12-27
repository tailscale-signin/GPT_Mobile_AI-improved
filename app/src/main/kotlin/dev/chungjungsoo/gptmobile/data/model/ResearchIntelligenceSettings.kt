package dev.chungjungsoo.gptmobile.data.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
enum class ResearchPolicyProvenance { VERSIONED_DEFAULT, EXPLICIT, LEGACY_UNKNOWN, UNSUPPORTED_FUTURE }

@Serializable
enum class ResearchReviewRequirement { REQUIRED_INDEPENDENT, PREFERRED_INDEPENDENT, PASSAGE_CHECK_ONLY }

/** Preferences for new tasks. Accepted tasks keep their own immutable policy and physical debts. */
@Serializable(with = ResearchIntelligenceSettingsSerializer::class)
data class ResearchIntelligenceSettings(
    val schemaVersion: Int = CURRENT_SCHEMA,
    val enabled: Boolean = true,
    val provenance: ResearchPolicyProvenance = ResearchPolicyProvenance.VERSIONED_DEFAULT,
    val defaultProfile: RetrievalProfileSelection = RetrievalProfileSelection(),
    val fallbackProfile: RetrievalProfileSelection? = null,
    val examinerProfile: RetrievalProfileSelection? = null,
    val reviewerProfile: RetrievalProfileSelection? = null,
    val writerProfile: RetrievalProfileSelection? = null,
    val reviewRequirement: ResearchReviewRequirement = ResearchReviewRequirement.PREFERRED_INDEPENDENT,
    val strategy: RetrievalStrategy = RetrievalStrategy.ADAPTIVE,
    val acquisitionWorkers: Int = 8,
    val inferenceSlots: Int = 2,
    val pageAttemptLimit: Int = 100,
    val cloudBudgetMicros: Long = 500_000L,
    val caching: Boolean = true,
    val verification: Boolean = true,
    val wallDeadlineSeconds: Int = 900,
    val completionReservePercent: Int = 20,
    val preservedFields: JsonObject = JsonObject(emptyMap())
) {
    val supported: Boolean get() = schemaVersion == CURRENT_SCHEMA && provenance != ResearchPolicyProvenance.UNSUPPORTED_FUTURE

    fun validated(): ResearchIntelligenceSettings = apply {
        require(supported) { "RESEARCH_POLICY_UNSUPPORTED: These settings require a newer application." }
        require(provenance != ResearchPolicyProvenance.LEGACY_UNKNOWN) { "Legacy routing is represented by an absent settings policy." }
        require(acquisitionWorkers in 1..8 && inferenceSlots in 1..2)
        require(pageAttemptLimit in 1..200)
        require(cloudBudgetMicros in 0..RetrievalIntelligenceSettings.MAX_CLOUD_BUDGET_MICROS)
        require(wallDeadlineSeconds in 60..86400 && completionReservePercent in 1..90)
        require(fallbackProfile == null || fallbackProfile != defaultProfile) { "Choose a different fallback profile." }
        listOfNotNull(defaultProfile, fallbackProfile, examinerProfile, reviewerProfile, writerProfile).forEach {
            require(it.mode != RetrievalProfileMode.SAVED_PROFILE || !it.profileUid.isNullOrBlank()) { "A saved Research route requires its profile identity." }
        }
    }

    fun explicit(): ResearchIntelligenceSettings = copy(provenance = ResearchPolicyProvenance.EXPLICIT)

    fun cloudBudgetUsd(): String = RetrievalIntelligenceSettings(cloudBudgetMicros = cloudBudgetMicros).cloudBudgetUsd()

    /** Only registered Gateway candidates used by an accepted role need a capability probe. */
    internal fun needsGatewayProbe(candidateUid: String, activeUid: String): Boolean =
        listOfNotNull(defaultProfile, fallbackProfile, examinerProfile, reviewerProfile, writerProfile).any {
            when (it.mode) {
                RetrievalProfileMode.ACTIVE_CHAT -> candidateUid == activeUid
                RetrievalProfileMode.SAVED_PROFILE -> candidateUid == it.profileUid
                RetrievalProfileMode.GATEWAY -> true
                RetrievalProfileMode.DEVICE_LOCAL -> false
            }
        }

    companion object {
        const val CURRENT_SCHEMA = 1

        /** Fresh launches follow New Chat. Keep explicit choices and old serialized routes intact. */
        fun forNewResearch(defaults: ResearchIntelligenceSettings? = null): ResearchIntelligenceSettings {
            val settings = defaults ?: ResearchIntelligenceSettings()
            if (!settings.supported ||
                settings.provenance != ResearchPolicyProvenance.VERSIONED_DEFAULT ||
                settings.defaultProfile != RetrievalProfileSelection() ||
                settings.fallbackProfile != null
            ) {
                return settings
            }
            return settings.copy(defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.ACTIVE_CHAT))
        }
    }
}
