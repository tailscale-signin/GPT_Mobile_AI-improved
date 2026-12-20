package dev.chungjungsoo.gptmobile.data.privacy

object PrivacyModeStore {
    data class Snapshot(val enabled: Boolean)
    fun active() = false
    fun auditPolicySnapshot(): Snapshot? = Snapshot(false)
}
