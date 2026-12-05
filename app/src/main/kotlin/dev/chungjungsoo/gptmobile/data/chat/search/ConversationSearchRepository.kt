package dev.chungjungsoo.gptmobile.data.chat.search

import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.repository.ChatSearchMatch
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** Owns search maintenance and readback independently of generation/provider orchestration. */
@Singleton
class ConversationSearchRepository @Inject constructor(private val database: ChatDatabaseV2, private val index: ConversationSearchIndex) : ConversationSearchSource {
    private val retry = kotlinx.coroutines.flow.MutableStateFlow(0)
    fun changes(): Flow<Unit> = conversationSearchInvalidations(database.invalidationTracker.createFlow("messages_v2", "chats_v2", "agent_runs").map { Unit }, index.changed)

    suspend fun maintain() = withContext(Dispatchers.IO) {
        combine(database.invalidationTracker.createFlow("messages_v2", "chats_v2", "agent_runs"), retry) { _, attempt -> attempt }.conflate().collect {
            while (index.indexBatch() > 0) delay(20)
        }
    }

    override suspend fun retry() {
        index.retryFailed()
        retry.value++
    }

    override fun observe(request: ConversationSearchRequest, cursor: ConversationSearchCursor?): Flow<ConversationSearchPage> =
        changes().combine(kotlinx.coroutines.flow.flowOf(request)) { _, selected -> page(selected, cursor) }.distinctUntilChanged().flowOn(Dispatchers.IO)

    fun favorites(query: String, ids: Set<Int>?, cursor: ConversationCollectionCursor?): Flow<FavoriteConversationPage> =
        changes().combine(kotlinx.coroutines.flow.flowOf(query)) { _, text -> index.favorites(text, ids, cursor) }.distinctUntilChanged().flowOn(Dispatchers.IO)

    suspend fun page(request: ConversationSearchRequest, cursor: ConversationSearchCursor? = null): ConversationSearchPage = withContext(Dispatchers.IO) {
        if (request.text.isBlank()) return@withContext ConversationSearchPage(progress = index.pending())
        val rows = index.query(request, cursor, ConversationSearchText.PAGE_SIZE + 1)
        val selected = rows.take(ConversationSearchText.PAGE_SIZE)
        val rooms = database.chatRoomDao().getChatRoomsByIds(selected.map { it.chatId }).associateBy { it.id }
        val matches = selected.mapNotNull { row ->
            rooms[row.chatId]?.takeUnless { it.isTemporary }?.let { room ->
                ChatSearchMatch(room, row.messageId, row.snippet, row.kind, row.revisionIndex, row.block, row.revisionKey, row.documentId, row.sourceUid)
            }
        }
        ConversationSearchPage(matches, selected.lastOrNull()?.takeIf { rows.size > selected.size }?.let { ConversationSearchCursor(it.updatedAt, it.chatId) }, index.pending())
    }
}
