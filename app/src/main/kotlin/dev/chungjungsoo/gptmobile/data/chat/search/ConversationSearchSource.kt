package dev.chungjungsoo.gptmobile.data.chat.search

import kotlinx.coroutines.flow.Flow

interface ConversationSearchSource {
    fun observe(request: ConversationSearchRequest, cursor: ConversationSearchCursor? = null, chatIds: Set<Int>? = null): Flow<ConversationSearchPage>
    suspend fun retry()
}
