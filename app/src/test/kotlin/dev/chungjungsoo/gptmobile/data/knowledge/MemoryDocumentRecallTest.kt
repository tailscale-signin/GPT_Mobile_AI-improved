package dev.chungjungsoo.gptmobile.data.knowledge

import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.memory.LocalSemanticMemory
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryDocumentRecallTest {
    @Test fun staleIndexHitsCannotExpandOriginalChatRecallOrPassDispatchValidation() = runBlocking {
        val db = mockk<ChatDatabaseV2>()
        val dao = mockk<KnowledgeDao>(relaxed = true)
        val scopes = mockk<MemoryScopeResolver>()
        val lexical = mockk<DocumentSearchIndex>()
        val semantic = mockk<LocalSemanticMemory>()
        every { db.knowledgeDao() } returns dao
        val scope = MemoryScope(key = "project:p", project = KnowledgeProject("p", "Shared"))
        coEvery { scopes.resolve(1) } returns scope
        val own = KnowledgeDocument("a", "Own", "1", chatId = 1)
        val foreign = KnowledgeDocument("b", "Other", "2", projectId = "p", chatId = 2)
        val local = KnowledgeChunk("a:0", "a", 0, 0, 6, "Orange")
        val sibling = KnowledgeChunk("b:0", "b", 0, 0, 6, "Secret")
        coEvery { dao.document(own.id) } returns own
        coEvery { dao.document(foreign.id) } returns foreign
        coEvery { dao.chunksByIds(any()) } answers { listOf(local, sibling).filter { it.id in firstArg<List<String>>() } }
        coEvery { dao.scopedChunkCount(1, null) } returns 1
        coEvery { lexical.search("Citrus", 1, null) } returns DocumentSearchCandidates(listOf(sibling.id))
        coEvery { semantic.searchDocuments("Citrus", 1, null) } returns mapOf(sibling.id to 0.99, local.id to 0.8)
        val repo = MemoryDocumentRepository(db, scopes, lexical, semantic)
        val packet = repo.recall(1, "Citrus", sameChatOnly = true)
        assertEquals(listOf(DocumentRecallSource(own, local)), packet.sources)
        assertFalse(packet.text.contains("Secret"))
        assertEquals(packet.text, repo.search("Citrus", 1, sameChatOnly = true))
        coVerify(exactly = 0) { dao.sampledChunk(any(), any(), any()) }
        repo.validateRecall(packet)
        val mismatched = packet.copy(sources = listOf(DocumentRecallSource(own, sibling)))
        assertTrue(runCatching { repo.validateRecall(mismatched) }.exceptionOrNull() is IllegalArgumentException)
        coEvery { scopes.resolve(1) } returns MemoryScope()
        assertTrue(runCatching { repo.validateRecall(packet) }.exceptionOrNull() is IllegalArgumentException)
    }
}
