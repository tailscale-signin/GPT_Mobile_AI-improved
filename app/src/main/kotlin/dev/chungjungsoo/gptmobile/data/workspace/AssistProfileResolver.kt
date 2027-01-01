package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.context.CapturedProviderAuthority
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.excludesMemory
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayExclusiveConnectionKey

internal enum class AssistDestination(val title: String) {
    PHONE("On this phone"),
    GATEWAY("Windows Gateway"),
    REMOTE("Remote profile")
}

/** Resolve by identity and configured model, never a display label or list position. */
internal object AssistProfileResolver {
    fun destination(profile: PlatformV2, settings: AppFeatureSettings): AssistDestination {
        if (profile.compatibleType == ClientType.LITERT_LM) return AssistDestination.PHONE
        val key = gatewayExclusiveConnectionKey(profile.uid, profile.apiUrl)
        return if (GatewayChatProfilePolicy.configured(profile) &&
            (key in settings.gatewayVerifiedConnections || key in settings.gatewayExclusiveConnections)
        ) {
            AssistDestination.GATEWAY
        } else {
            AssistDestination.REMOTE
        }
    }

    /** A direct model endpoint need not serve the Gateway dashboard. A changed route
     * or model must also drop the previous observation while its own check starts. */
    fun gatewayProbeKey(profile: PlatformV2, profiles: List<PlatformV2>, settings: AppFeatureSettings): String? {
        if (issue(profile, profiles) != null || destination(profile, settings) != AssistDestination.GATEWAY) return null
        return "${profile.uid}:${CapturedProviderAuthority.routeRevision(profile)}"
    }

    fun canSearch(profile: PlatformV2, settings: AppFeatureSettings): Boolean =
        profile.enabled &&
            !profile.disableAllTools &&
            !profile.disableRemoteTools &&
            settings.backgroundGeneration &&
            settings.isToolPluginEnabledForProfile(profile.uid, ToolPluginId.WEB_SEARCH)

    fun checkBlocker(profiles: List<PlatformV2>, p: AssistPreferences, settings: AppFeatureSettings): String? {
        if (!p.publicChecks) return "Public checks are off"
        if (!settings.backgroundGeneration) return "Background generation is off"
        if (p.searchConnection.isNotEmpty() && settings.spendBudget.enforced) return "Spending limits block connected search"
        if (resolve(profiles, p, settings, search = true) != null) return null
        val profile = resolve(profiles, p, settings) ?: return "Choose an available reply profile and model"
        if (profile.disableAllTools || profile.disableRemoteTools) return "The reply profile blocks remote tools"
        return "Enable Web Search for the reply profile"
    }

    fun issue(profile: PlatformV2, profiles: List<PlatformV2>): String? = when {
        profile.uid.isBlank() || profiles.count { it.uid == profile.uid } != 1 -> "Ambiguous profile"
        !profile.enabled -> "Disabled"
        profile.model.isBlank() -> "Choose a model"
        profile.batchMode -> "Batch only"
        else -> null
    }

    fun resolve(profiles: List<PlatformV2>, preferences: AssistPreferences, settings: AppFeatureSettings, search: Boolean = false): PlatformV2? {
        if (search && !preferences.publicChecks) return null
        return profiles.firstOrNull {
            matches(it, preferences) && issue(it, profiles) == null && (!search || canSearch(it, settings))
        }
    }

    fun matches(profile: PlatformV2, preferences: AssistPreferences): Boolean =
        (preferences.profile.isBlank() || profile.uid == preferences.profile) &&
            (preferences.profileModel.isBlank() || profile.model == preferences.profileModel) &&
            (preferences.profileRevision.isEmpty() || preferences.profileRevision == CapturedProviderAuthority.routeRevision(profile))

    /** Calendar cards follow the current selection. Delivered cards retain their original route
     * across profile changes. Older cards only have a UID, so keep any matching saved pin. */
    fun replySelection(item: AssistHighlight, current: AssistPreferences): AssistPreferences = when {
        item.replyProfile.isBlank() -> current
        item.replyRevision.isEmpty() && item.replyProfile == current.profile -> current
        else -> AssistPreferences(profile = item.replyProfile, profileRevision = item.replyRevision)
    }

    /** Legacy tasks acquire a route pin on their next successful delivery. */
    fun taskProfile(profiles: List<PlatformV2>, uid: String, revision: String): PlatformV2? =
        profiles.singleOrNull { it.uid == uid }?.takeIf {
            issue(it, profiles) == null && (revision.isEmpty() || revision == CapturedProviderAuthority.routeRevision(it))
        }

    /** An open confirmation belongs to the displayed route, including the implicit first profile. */
    fun reviewStillCurrent(
        reviewed: PlatformV2,
        shown: AssistPreferences,
        current: AssistPreferences,
        profiles: List<PlatformV2>,
        settings: AppFeatureSettings,
        destination: AssistDestination,
        briefing: Boolean
    ): Boolean {
        if (shown.profile != current.profile || shown.profileModel != current.profileModel || shown.profileRevision != current.profileRevision) return false
        if (briefing && (shown.aiBriefingRoute != current.aiBriefingRoute || !shown.publicChecks || !current.publicChecks)) return false
        if (!briefing && (shown.cloudMemory != current.cloudMemory || shown.gatewayMemory != current.gatewayMemory)) return false
        val resolved = resolve(profiles, current, settings, search = briefing) ?: return false
        return resolved == reviewed && this.destination(resolved, settings) == destination
    }

    fun select(previous: AssistPreferences, profile: PlatformV2): AssistPreferences {
        val revision = CapturedProviderAuthority.routeRevision(profile)
        val same = previous.profile == profile.uid && previous.profileModel == profile.model && previous.profileRevision == revision
        return previous.copy(
            profile = profile.uid,
            profileModel = profile.model,
            profileRevision = revision,
            searchConnection = if (same) previous.searchConnection else "",
            aiBriefingProfile = if (same) previous.aiBriefingProfile else "",
            aiBriefingModel = if (same) previous.aiBriefingModel else "",
            aiBriefingRoute = if (same) previous.aiBriefingRoute else "",
            cloudMemory = same && previous.cloudMemory,
            gatewayMemory = same && previous.gatewayMemory
        )
    }

    fun permitsMemory(profile: PlatformV2, preferences: AssistPreferences, settings: AppFeatureSettings): Boolean {
        if (!profile.enabled ||
            profile.batchMode ||
            profile.model.isBlank() ||
            profile.uid.isBlank() ||
            profile.disableAllTools ||
            profile.disableLocalTools ||
            profile.excludesMemory() ||
            !settings.isToolPluginEnabledForProfile(profile.uid, ToolPluginId.LOCAL_MEMORY)
        ) {
            return false
        }
        if (profile.compatibleType == ClientType.LITERT_LM) return matches(profile, preferences)
        if (preferences.profile != profile.uid ||
            preferences.profileModel != profile.model ||
            preferences.profileRevision != CapturedProviderAuthority.routeRevision(profile)
        ) {
            return false
        }
        return when (destination(profile, settings)) {
            AssistDestination.PHONE -> true
            AssistDestination.GATEWAY -> preferences.gatewayMemory
            AssistDestination.REMOTE -> preferences.cloudMemory
        }
    }
}
