package dev.chungjungsoo.gptmobile.data.retrieval

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileMode
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileSelection

internal data class RetrievalProfileResolution(val profile: PlatformV2?, val reason: String) {
    val available get() = profile != null
}

/** Resolve identities, never names or list positions. No implicit primary/cloud fallback. */
internal object RetrievalProfileResolver {
    /** A different selector is not a different fallback when it resolves to the same profile. */
    fun routes(primary: RetrievalProfileSelection, fallback: RetrievalProfileSelection?, activeUid: String, profiles: List<PlatformV2>, verifiedGateways: Set<String>): List<RetrievalProfileResolution> {
        val identities = hashSetOf<String>()
        return listOfNotNull(primary, fallback).distinct()
            .map { resolve(it, activeUid, profiles, verifiedGateways) }
            .filter { it.profile?.uid?.let(identities::add) != false }
    }

    fun resolve(selection: RetrievalProfileSelection, activeUid: String, profiles: List<PlatformV2>, verifiedGateways: Set<String>): RetrievalProfileResolution {
        val selected = when (selection.mode) {
            RetrievalProfileMode.ACTIVE_CHAT -> profiles.filter { activeUid.isNotBlank() && it.uid == activeUid }
            RetrievalProfileMode.SAVED_PROFILE -> profiles.filter { !selection.profileUid.isNullOrBlank() && it.uid == selection.profileUid }
            RetrievalProfileMode.DEVICE_LOCAL -> profiles.filter { it.enabled && it.uid.isNotBlank() && it.compatibleType == ClientType.LITERT_LM }
            RetrievalProfileMode.GATEWAY -> profiles.filter { it.enabled && it.uid.isNotBlank() && it.uid in verifiedGateways }
        }
        // An active, already selected local route disambiguates automatic local selection.
        val target = if (selection.mode in setOf(RetrievalProfileMode.GATEWAY, RetrievalProfileMode.DEVICE_LOCAL)) {
            val active = selected.filter { it.uid == activeUid }
            if (active.isNotEmpty()) active.singleOrNull() else selected.singleOrNull()
        } else {
            selected.singleOrNull()
        }
        return when {
            target == null -> RetrievalProfileResolution(null, if (selected.isEmpty()) "PROFILE_UNAVAILABLE" else "PROFILE_AMBIGUOUS")
            profiles.count { it.uid == target.uid } != 1 -> RetrievalProfileResolution(null, "PROFILE_AMBIGUOUS")
            !target.enabled -> RetrievalProfileResolution(null, "PROFILE_DISABLED")
            target.model.isBlank() -> RetrievalProfileResolution(null, "MODEL_UNSELECTED")
            else -> RetrievalProfileResolution(target, "AVAILABLE")
        }
    }
}
