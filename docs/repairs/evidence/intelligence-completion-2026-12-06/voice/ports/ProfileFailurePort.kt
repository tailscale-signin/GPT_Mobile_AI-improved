package dev.chungjungsoo.gptmobile.data.agent
@kotlinx.serialization.Serializable
enum class RemoteRequestAcceptance { YES, NO, UNKNOWN }
@kotlinx.serialization.Serializable
data class ProfileFailureRecord(val category: String, val retryAllowed: Boolean, val dispatched: Boolean? = null, val remoteAcceptance: RemoteRequestAcceptance = RemoteRequestAcceptance.UNKNOWN, val phase: String = "", val invocationId: String? = null, val requestReplayAllowed: Boolean? = null)
