package dev.chungjungsoo.gptmobile.data.chat.search

import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2

data class ConversationCollectionCursor(val createdAt: Long, val messageId: Int)

internal data class FavoriteConversationSelection(val query: String = "", val group: String = "", val messageIds: Set<Int>? = null)

data class FavoriteConversationPage(val messages: List<MessageV2> = emptyList(), val next: ConversationCollectionCursor? = null, val cursor: ConversationCollectionCursor? = null, val query: String = "")

internal fun favoritePageStatement(query: String, ids: Set<Int>?, cursor: ConversationCollectionCursor?): ConversationSearchStatement {
    val arguments = mutableListOf<Any>()
    val group = if (ids == null) {
        ""
    } else {
        arguments += ids.sorted().joinToString(",")
        " AND instr(',' || ? || ',', ',' || m.message_id || ',') > 0"
    }
    val terms = ConversationSearchText.terms(query)
    val search = if (terms.isEmpty()) {
        ""
    } else {
        val matching = ConversationSearchSql.sourceMatch(terms, arguments)
        " AND EXISTS(SELECT 1 FROM conversation_search_chunks x JOIN conversation_search_state s ON s.message_id=x.message_id AND s.indexed_revision=s.revision AND x.revision=s.revision WHERE x.message_id=m.message_id AND $matching)"
    }
    val after = if (cursor == null) {
        ""
    } else {
        arguments.addAll(listOf(cursor.createdAt, cursor.createdAt, cursor.messageId))
        " AND (m.created_at < ? OR (m.created_at = ? AND m.message_id < ?))"
    }
    return ConversationSearchStatement(
        """SELECT m.message_id,m.chat_id,m.platform_type,m.created_at,
            COALESCE((SELECT substr(x.text,1,240) FROM conversation_search_chunks x JOIN conversation_search_state s ON s.message_id=x.message_id AND s.indexed_revision=s.revision AND x.revision=s.revision WHERE x.message_id=m.message_id AND x.revision_index=m.active_revision_index AND x.kind IN ('reply','document','revision') ORDER BY x.id LIMIT 1),
               CASE WHEN m.active_revision_index>=0 OR m.content LIKE '@gpt-archive:%' OR m.combined_manifest IS NOT NULL THEN 'Saved reply · open to read' ELSE substr(m.content,1,240) END),
            m.active_revision_index,m.current_run_id
            FROM messages_v2 m JOIN chats_v2 c ON c.chat_id=m.chat_id
            WHERE m.is_favorite=1 AND m.platform_type IS NOT NULL AND c.is_temporary=0$group$search$after
            ORDER BY m.created_at DESC,m.message_id DESC LIMIT 41
        """.trimIndent(),
        arguments.toTypedArray()
    )
}
