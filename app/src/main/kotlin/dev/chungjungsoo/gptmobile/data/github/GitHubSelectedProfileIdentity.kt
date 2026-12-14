package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2

/** Sampling and prompt preparation may change; selected inference identity may not. */
internal object GitHubSelectedProfileIdentity {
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
