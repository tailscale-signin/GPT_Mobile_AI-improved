package dev.chungjungsoo.gptmobile.data.chat.search

internal data class ConversationSearchStatement(val sql: String, val arguments: Array<Any>)

/** Each term may occur in a different block of the same saved reply. */
internal object ConversationSearchSql {
    fun page(request: ConversationSearchRequest, cursor: ConversationSearchCursor?, limit: Int, chatIds: Set<Int>? = null): ConversationSearchStatement {
        val terms = ConversationSearchText.terms(request.text)
        val arguments = mutableListOf<Any>()
        val chunks = if (request.scope == ConversationSearchScope.ATTACHMENTS) " AND x.kind='attachment'" else ""
        val matching = sourceMatch(terms, arguments)
        val favorite = if (request.scope == ConversationSearchScope.FAVORITES) " AND m.is_favorite=1 AND m.platform_type IS NOT NULL" else ""
        val archived = if (request.scope == ConversationSearchScope.ARCHIVED) " AND c.is_archived=1" else ""
        val titles = if (request.scope in setOf(ConversationSearchScope.ALL, ConversationSearchScope.ARCHIVED)) {
            arguments += ConversationSearchText.literal(request.text.trim())
            "c.title LIKE ? ESCAPE '\\'"
        } else {
            "0"
        }
        val candidates = if (chatIds == null) {
            ""
        } else {
            arguments += chatIds.sorted().joinToString(",")
            " AND instr(',' || ? || ',', ',' || c.chat_id || ',') > 0"
        }
        // Empty filtered views use canonical ownership metadata even before body backfill.
        val owners = if (request.text.isBlank() && request.scope in setOf(ConversationSearchScope.FAVORITES, ConversationSearchScope.ATTACHMENTS)) {
            val scope = if (request.scope == ConversationSearchScope.FAVORITES) "m.is_favorite=1 AND m.platform_type IS NOT NULL" else "m.attachments IS NOT NULL AND m.attachments NOT IN ('[]','null','')"
            "SELECT m.chat_id,MAX(m.message_id) AS message_id FROM messages_v2 m WHERE $scope GROUP BY m.chat_id"
        } else {
            "SELECT m.chat_id,MAX(m.message_id) AS message_id FROM matching h JOIN messages_v2 m ON m.message_id=h.message_id GROUP BY m.chat_id"
        }
        val after = if (cursor == null) {
            ""
        } else {
            arguments.addAll(listOf(cursor.updatedAt, cursor.updatedAt, cursor.chatId))
            " AND (c.updated_at < ? OR (c.updated_at = ? AND c.chat_id < ?))"
        }
        arguments += limit.coerceIn(1, ConversationSearchText.PAGE_SIZE + 1)
        return ConversationSearchStatement(
            """WITH matching AS (
                SELECT x.message_id,MIN(x.id) AS chunk_id FROM conversation_search_chunks x
                JOIN conversation_search_state s ON s.message_id=x.message_id AND s.indexed_revision=s.revision AND x.revision=s.revision
                JOIN messages_v2 m ON m.message_id=x.message_id
                WHERE $matching$chunks$favorite GROUP BY x.message_id
            ), owners AS (
                $owners
            )
            SELECT c.chat_id,o.message_id,x.text,x.kind,x.revision_index,x.block,c.updated_at,x.revision_key,x.document_id,x.source_uid
            FROM chats_v2 c LEFT JOIN owners o ON o.chat_id=c.chat_id
            LEFT JOIN matching h ON h.message_id=o.message_id LEFT JOIN conversation_search_chunks x ON x.id=h.chunk_id
            WHERE c.is_temporary=0$archived AND ($titles OR o.message_id IS NOT NULL)$candidates$after
            ORDER BY c.updated_at DESC,c.chat_id DESC LIMIT ?
            """.trimIndent(),
            arguments.toTypedArray()
        )
    }

    /** All terms belong to one answer revision/document/contributor, not a mix of sources. */
    fun sourceMatch(terms: List<String>, arguments: MutableList<Any>): String {
        if (terms.isEmpty()) return "0"
        arguments += terms.joinToString(" OR ", transform = ConversationSearchText::fts)
        return buildString {
            append("x.id IN (SELECT docid FROM conversation_search_fts WHERE conversation_search_fts MATCH ?)")
            terms.forEach { term ->
                append(" AND EXISTS(SELECT 1 FROM conversation_search_chunks t WHERE t.message_id=x.message_id AND t.revision=x.revision AND t.revision_index=x.revision_index AND t.document_id=x.document_id AND t.source_uid=x.source_uid AND t.kind=x.kind AND t.id IN (SELECT docid FROM conversation_search_fts WHERE conversation_search_fts MATCH ?))")
                arguments += ConversationSearchText.fts(term)
            }
        }
    }
}
