package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2

/** Resolve the configured roster. Combined models were fixed by the same policy used at send admission. */
internal fun resolveComposerConfiguredProfiles(
    configuredProfiles: List<PlatformV2>,
    activeProfileUids: List<String>,
    pausedProfileUids: Set<String>,
    conversationModels: Map<String, String>,
    nextMessageProfileUid: String? = null,
    combinedProfileUids: List<String>? = null,
    combinedModels: Map<String, String> = emptyMap()
): List<PlatformV2> {
    if (nextMessageProfileUid != null && (nextMessageProfileUid !in activeProfileUids || nextMessageProfileUid in pausedProfileUids)) return emptyList()
    val selected = (combinedProfileUids ?: activeProfileUids.filterNot { it in pausedProfileUids })
        .filter { nextMessageProfileUid == null || it == nextMessageProfileUid }
    val available = configuredProfiles.filter { it.enabled }.associateBy(PlatformV2::uid)
    return selected.distinct().mapNotNull { uid ->
        available[uid]?.let { profile ->
            val resolved = resolvePlatformModel(profile, conversationModels)
            if (combinedProfileUids == null) resolved else combinedModels[uid]?.let { resolved.copy(model = it) } ?: resolved
        }
    }
}

/** Shared by configuration previews and send/retry paths; blank overrides preserve the saved model. */
internal fun resolvePlatformModel(
    platform: PlatformV2,
    chatPlatformModels: Map<String, String>
): PlatformV2 {
    val chatModel = chatPlatformModels[platform.uid]?.trim().orEmpty()
    if (chatModel.isBlank() || chatModel == platform.model) return platform

    return platform.copy(model = chatModel)
}
