package dev.chungjungsoo.gptmobile.data.database.entity

/** Persisted-turn values only. Room, attachments and database restoration are not exercised. */
data class MessageV2(val id: Int, val chatId: Int, val content: String, val platformType: String?, val attachments: List<String> = emptyList())
