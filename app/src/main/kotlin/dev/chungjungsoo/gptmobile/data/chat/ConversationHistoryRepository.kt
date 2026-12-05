package dev.chungjungsoo.gptmobile.data.chat

import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchRepository
import dev.chungjungsoo.gptmobile.data.chat.search.ConversationSearchRequest
import dev.chungjungsoo.gptmobile.data.database.dao.AgentRunDao
import dev.chungjungsoo.gptmobile.data.database.dao.ChatRoomV2Dao
import dev.chungjungsoo.gptmobile.data.database.dao.MessageV2Dao
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.repository.ChatSearchMatch
import dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/** Read-only conversation navigation has no provider, tool, voice or generation dependency. */
internal class ConversationHistoryRepository(
    private val rooms: ChatRoomV2Dao,
    private val messages: MessageV2Dao,
    private val runs: AgentRunDao,
    private val workspace: WorkspaceRepository?,
    private val search: ConversationSearchRepository?
) {
    fun observeWindow(chatId: Int, turns: Int) = messages.observeWindow(chatId, (turns - 1).coerceAtLeast(0))
    fun observeWindowThrough(chatId: Int, end: Int, turns: Int) = messages.observeWindowThrough(chatId, end, turns)
    suspend fun centeredWindowEnd(chatId: Int, messageId: Int, turns: Int) = messages.centeredWindowEnd(chatId, messageId, turns)
    suspend fun newerWindowEnd(chatId: Int, end: Int, turns: Int) = messages.newerWindowEnd(chatId, end, turns)
    suspend fun olderWindowEnd(chatId: Int, first: Int, overlap: Int) = messages.olderWindowEnd(chatId, first, overlap)

    suspend fun matches(query: String): List<ChatSearchMatch> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext rooms.getChatRooms().map { ChatSearchMatch(it) }
        val (outcome, terms) = dev.chungjungsoo.gptmobile.data.github.GitHubSavedOutcome.query(query) ?: return@withContext literal(query)
        val candidates = if (terms.isBlank()) rooms.getChatRooms() + rooms.getArchivedChatRooms() else literal(terms, allPages = true).map { it.room }
        val byId = candidates.filterNot { it.isTemporary }.associateBy { it.id }
        val anchors = if (outcome in setOf("completed", "interrupted", "blocked")) {
            runs.chatsWithRecordedOutcome(outcome.uppercase(java.util.Locale.ROOT)).associate { it.chatId to it.messageId }
        } else {
            workspace?.chatsByOutcome(outcome, byId.keys).orEmpty()
        }
        anchors.mapNotNull { (id, message) -> byId[id]?.let { ChatSearchMatch(it, message) } }
    }

    private suspend fun literal(query: String, allPages: Boolean = false): List<ChatSearchMatch> {
        search?.let { indexed ->
            var page = indexed.page(ConversationSearchRequest(query))
            if (!allPages) return page.matches
            return buildList {
                addAll(page.matches)
                while (page.next != null) {
                    page = indexed.page(ConversationSearchRequest(query), page.next)
                    addAll(page.matches)
                }
            }
        }
        // Legacy consumers without the production index retain title/content union semantics.
        return coroutineScope {
            val titles = async { rooms.searchChatRoomsByTitle(query) }
            val ids = messages.searchMessagesByContent(query)
            val content = if (ids.isEmpty()) emptyList() else rooms.getChatRoomsByIds(ids)
            mergeConversationSearch(titles.await(), content).map { ChatSearchMatch(it) }
        }
    }
}

internal fun mergeConversationSearch(titles: List<ChatRoomV2>, content: List<ChatRoomV2>): List<ChatRoomV2> =
    (titles + content).distinctBy { it.id }.sortedWith(compareByDescending<ChatRoomV2> { it.updatedAt }.thenByDescending { it.id })
