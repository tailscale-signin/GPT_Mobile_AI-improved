package dev.chungjungsoo.gptmobile.data.localmodel

import android.content.Context
import dev.chungjungsoo.gptmobile.RuntimePlugin
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository

/** A disabled profile is never sufficient authorization. Only a wizard save may issue this receipt. */
internal object PendingLocalActivation {
    private val receipts
        get() = RuntimePlugin.companionContext?.getSharedPreferences("pending-local-activation", Context.MODE_PRIVATE)

    suspend fun save(repository: SettingRepository, profile: PlatformV2) {
        val local = profile.compatibleType == ClientType.LITERT_LM
        if (local) RuntimePlugin.LOCAL.requireInstalled()
        val pending = local && !profile.enabled && profile.model.isNotBlank()
        if (pending) receipts?.edit()?.putString(profile.uid, profile.model)?.apply()
        try {
            repository.addPlatformV2(profile)
        } catch (failure: Throwable) {
            if (pending) forget(profile.uid)
            throw failure
        }
    }

    fun requested(profile: PlatformV2) = receipts?.getString(profile.uid, null) == profile.model

    fun forget(uid: String) {
        receipts?.edit()?.remove(uid)?.apply()
    }
}
