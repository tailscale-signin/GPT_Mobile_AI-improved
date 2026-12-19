package dev.chungjungsoo.gptmobile.data.database.entity

import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
data class MessageV2(val content: String, val platformType: String?, val attachments: List<ChatAttachment> = emptyList())
