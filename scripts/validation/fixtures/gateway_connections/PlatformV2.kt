package dev.chungjungsoo.gptmobile.data.database.entity

data class PlatformV2(
    val uid: String,
    val name: String,
    val compatibleType: dev.chungjungsoo.gptmobile.data.model.ClientType,
    val apiUrl: String,
    val enabled: Boolean = true
)
