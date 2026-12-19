package dev.chungjungsoo.gptmobile.data.chat.search

import dev.chungjungsoo.gptmobile.data.chat.ArchivedTextCodec
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantRevision
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationSearchTextTest {
    @Test fun compressedAndInlineUnicodeArchivesProduceCompleteBoundedSearchChunks() {
        val source = (0..15000).joinToString("\n") { "Evidence $it: Ελληνικά 😀 日本語" }
        for (value in listOf(source, ArchivedTextCodec.encode(source))) {
            val chunks = mutableListOf<String>()
            runBlocking { ArchivedTextCodec.readSearchChunks(value, 4096) { chunks += it } }
            assertEquals(ArchivedTextCodec.searchContentDigest(source), ArchivedTextCodec.searchContentDigest(value))
            assertTrue(chunks.size > 50)
            assertTrue(chunks.all { it.length <= 4096 && !Character.isLowSurrogate(it.first()) && !Character.isHighSurrogate(it.last()) })
            val rebuilt = StringBuilder(chunks.first())
            for (chunk in chunks.drop(1)) {
                val previous = rebuilt.toString()
                val overlap = (1..96).filter { previous.takeLast(it) == chunk.take(it) }.maxOrNull()!!
                rebuilt.append(chunk.drop(overlap))
            }
            assertEquals(source, rebuilt.toString())
        }
    }

    @Test fun fallbackSearchKeepsTitleOnlyContentOnlyAndBothExactlyOnce() {
        val title = dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2(id = 1, title = "Needle", updatedAt = 1)
        val body = title.copy(id = 2, updatedAt = 2)
        assertEquals(listOf(2, 1), dev.chungjungsoo.gptmobile.data.chat.mergeConversationSearch(listOf(title), listOf(body, title)).map { it.id })
    }

    @Test fun corruptArchiveFailsWithoutPublishingAnApparentlyCompleteIndex() {
        val source = "evidence ".repeat(4000)
        val archived = ArchivedTextCodec.encode(source)
        assertTrue(archived.startsWith(ArchivedTextCodec.PREFIX))
        val brokenLength = archived.replace("${source.length}:", "10:")
        assertThrows(IllegalArgumentException::class.java) { runBlocking { ArchivedTextCodec.readSearchChunks(brokenLength) {} } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { ArchivedTextCodec.readSearchChunks(ArchivedTextCodec.PREFIX + "bad:data") {} } }
    }

    @Test fun queryTokensAreLiteralAndSnippetsAreBoundedAroundTheMatch() {
        assertEquals(listOf("alpha", "OR", "beta", "日本語"), ConversationSearchText.terms("alpha\" OR beta* 日本語"))
        assertEquals("%a\\%b\\_c\\\\d%", ConversationSearchText.literal("a%b_c\\d"))
        val snippet = ConversationSearchText.snippet("😀".repeat(200) + "needle" + "x".repeat(300), listOf("needle"))
        assertTrue(snippet.contains("needle"))
        assertTrue(snippet.length <= 202)
        assertFalse(snippet.contains('\uFFFD'))
    }

    @Test fun searchRevisionUsesStableIdentityWhenNewerRevisionsArePrepended() {
        val saved = AssistantRevision("Old", createdAt = 42, runId = "run")
        val target = ConversationSearchTarget(12, conversationRevisionKey(saved))
        val message = MessageV2(id = 12, content = "Current", platformType = "one", revisions = listOf(AssistantRevision("Newer", createdAt = 50), saved))
        assertEquals(1, target.revision(message))
        assertNull(target.revision(message.copy(id = 13)))
        assertNull(target.revision(message.copy(revisions = emptyList())))
    }

    @Test fun legacyRevisionsWithEqualTimestampsUseContentIdentityAndAmbiguousCopiesAreRejected() {
        val alpha = AssistantRevision("alpha", createdAt = 1)
        val beta = AssistantRevision("beta", createdAt = 1)
        val target = ConversationSearchTarget(12, conversationRevisionKey(beta))
        val message = MessageV2(id = 12, content = "current", platformType = "one", revisions = listOf(alpha, beta))
        assertEquals(1, target.revision(message))
        assertNull(target.revision(message.copy(revisions = listOf(beta, beta))))
        assertNull(target.revision(message.copy(content = "beta", revisions = listOf(beta))))
        assertNull(target.revision(message.copy(revisions = listOf(alpha))))
    }

    @Test fun currentHitResetsStoredRevisionSelectionAndFollowsTheAnswerWhenItMovesIntoHistory() {
        val message = MessageV2(id = 12, content = "latest-only needle", platformType = "one", currentRunId = "old-run", activeRevisionIndex = 0, revisions = listOf(AssistantRevision("earlier", createdAt = 1)))
        val target = ConversationSearchTarget(12, conversationMessageKey(message))
        assertTrue(target.revisionKey.isNotBlank())
        assertEquals(dev.chungjungsoo.gptmobile.data.database.entity.ACTIVE_REVISION_LATEST, target.revision(message))
        val replacement = message.copy(content = "replacement", currentRunId = "new-run", revisions = listOf(AssistantRevision(message.content, createdAt = 2, runId = "old-run")) + message.revisions)
        assertEquals(0, target.revision(replacement))
        assertNull(target.revision(replacement.copy(revisions = emptyList())))
        assertNull(ConversationSearchTarget(12).revision(message))
    }

    @Test fun archiveRepresentationAndDocumentPreviewDoNotChangeAnswerIdentity() {
        val text = "Body 😀 ".repeat(4000)
        val message = MessageV2(id = 12, content = text, platformType = "one", currentRunId = "run")
        val key = conversationMessageKey(message)
        assertEquals(key, conversationMessageKey(message.copy(content = ArchivedTextCodec.encode(text))))
        val reference = dev.chungjungsoo.gptmobile.data.database.entity.CombinedManifestReference("document", "run", "revision", text.length, 10, ArchivedTextCodec.searchContentDigest(text))
        assertEquals(key, conversationMessageKey(message.copy(content = "preview", combinedManifest = reference)))
        val historical = AssistantRevision("preview", createdAt = 3, runId = "run", combinedManifest = reference)
        assertEquals(key, conversationRevisionKey(historical))
    }
}
