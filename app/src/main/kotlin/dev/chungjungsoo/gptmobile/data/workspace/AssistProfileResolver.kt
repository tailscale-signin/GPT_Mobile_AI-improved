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

    fun canSearch(profile: PlatformV2, settings: AppFeatureSettings): Boolean =
        profile.enabled &&
            !profile.disableAllTools &&
            !profile.disableRemoteTools &&
            settings.backgroundGeneration &&
            settings.isToolPluginEnabledForProfile(profile.uid, ToolPluginId.WEB_SEARCH)

    fun issue(profile: PlatformV2, profiles: List<PlatformV2>): String? = when {
        profile.uid.isBlank() || profiles.count { it.uid == profile.uid } != 1 -> "Ambiguous profile"
        !profile.enabled -> "Disabled"
        profile.model.isBlank() -> "Choose a model"
        profile.batchMode -> "Batch only"
        else -> null
    }

    fun resolve(profiles: List<PlatformV2>, preferences: AssistPreferences, settings: AppFeatureSettings, search: Boolean = false): PlatformV2? {
        if (search && !preferences.publicChecks) return null
        return profiles.firstOrNull { profile ->
            (preferences.profile.isBlank() || profile.uid == preferences.profile) &&
                (preferences.profileModel.isBlank() || profile.model == preferences.profileModel) &&
                (preferences.profileRevision.isBlank() || preferences.profileRevision == CapturedProviderAuthority.routeRevision(profile)) &&
                issue(profile, profiles) == null
        }?.takeIf { !search || canSearch(it, settings) }
    }

    fun select(previous: AssistPreferences, profile: PlatformV2): AssistPreferences {
        val revision = CapturedProviderAuthority.routeRevision(profile)
        val same = previous.profile == profile.uid && previous.profileModel == profile.model && previous.profileRevision == revision
        return previous.copy(
            profile = profile.uid,
            profileModel = profile.model,
            profileRevision = revision,
            aiBriefingProfile = if (same) previous.aiBriefingProfile else "",
            aiBriefingModel = if (same) previous.aiBriefingModel else "",
            aiBriefingRoute = if (same) previous.aiBriefingRoute else "",
            cloudMemory = same && previous.cloudMemory,
            gatewayMemory = same && previous.gatewayMemory
        )
    }

    fun permitsMemory(profile: PlatformV2, preferences: AssistPreferences, settings: AppFeatureSettings): Boolean {
        if (!profile.enabled ||
            profile.disableAllTools ||
            profile.disableLocalTools ||
            profile.excludesMemory() ||
            !settings.isToolPluginEnabledForProfile(profile.uid, ToolPluginId.LOCAL_MEMORY)
        ) {
            return false
        }
        if (profile.compatibleType == ClientType.LITERT_LM) return true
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
