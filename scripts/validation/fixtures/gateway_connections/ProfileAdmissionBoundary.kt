package dev.chungjungsoo.gptmobile.data.github

/** These host tests select an enabled private fixture profile. Full profile admission remains unqualified. */
internal object GitHubAutonomousEngineeringPolicy {
    fun supportsSavedJobs(profile: dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2) = profile.enabled
}

internal data class GatewayAdmissionSetting(val enabled: Boolean, val revision: Long, val gatewayId: String, val principalId: String, val connectedSettings: Boolean = false)
