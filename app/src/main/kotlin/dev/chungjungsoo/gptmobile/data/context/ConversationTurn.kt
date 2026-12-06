package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2

data class ConversationTurn(
    val userMessage: MessageV2,
    val assistantMessage: MessageV2?,
    val isCurrentTurn: Boolean,
    /** Native links to attached user sources actually materialized in this turn's text. */
    val sourceArtifactDigests: Set<String> = emptySet(),
    /** Digest of the complete native text expansion, before any writer envelope. */
    val sourceArtifactTextDigest: String? = null
)
