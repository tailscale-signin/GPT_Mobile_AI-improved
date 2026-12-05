package dev.chungjungsoo.gptmobile.data.database.entity
import kotlinx.serialization.Serializable
@Serializable data class MessageV2(val id: Int = 0, val chatId: Int, val content: String, val platformType: String?, val activeRevisionIndex: Int = -1)
