package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2

/** Sampling and prompt preparation may change; selected inference identity may not. */
internal object GitHubSelectedProfileIdentity {
    /** Only an explicit UI choice may replace the chat override. Previously accepted runs stay bound. */
    fun conflictingChatModel(profile: PlatformV2?, models: Map<String, String>): String? {
        if (profile == null || !profile.enabled) return null
        return models[profile.uid]?.trim()?.takeIf { it.isNotEmpty() && it != profile.model }
    }

    /** Freeze the displayed model for a new message only. Never rebind an explicit choice or queued work. */
    fun newMessageModels(profile: PlatformV2, models: Map<String, String>): Map<String, String>? {
        if (!profile.enabled || conflictingChatModel(profile, models) != null) return null
        return if (models[profile.uid] == profile.model) models else models + (profile.uid to profile.model)
    }

    fun requireSelected(selected: PlatformV2, prepared: PlatformV2, mainProfileUid: String) {
        check(
            mainProfileUid == selected.uid &&
                prepared.uid == selected.uid &&
                prepared.model == selected.model &&
                prepared.compatibleType == selected.compatibleType &&
                prepared.apiUrl == selected.apiUrl &&
                prepared.providerConnectionUid == selected.providerConnectionUid
        ) { "GITHUB_PROFILE_LOCKED: The request no longer matches the selected AI profile. Saved work remains available; no substitute profile was dispatched." }
    }
}
