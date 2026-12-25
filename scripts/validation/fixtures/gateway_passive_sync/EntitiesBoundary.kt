package dev.chungjungsoo.gptmobile.data.database.entity

data class PlatformV2(val uid: String = "profile", val enabled: Boolean = true, val apiUrl: String = "http://gateway/v1", val disableAllTools: Boolean = false, val disableRemoteTools: Boolean = false)
data class AgentRun(val runId: String = "saved-run", val profileUid: String = "profile", val gatewayJobId: String? = "saved-job", val gatewayBaseUrl: String? = "http://gateway/v1")
data class ChatRoomV2(val id: Int = 1, val updatedAt: Long = 0, val isTemporary: Boolean = false, val privacyModeEnabled: Boolean = false, val privacyModeLocked: Boolean = false)
