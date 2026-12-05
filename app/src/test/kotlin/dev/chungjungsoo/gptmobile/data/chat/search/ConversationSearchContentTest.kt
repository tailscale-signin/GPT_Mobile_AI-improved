package dev.chungjungsoo.gptmobile.data.chat.search

import dev.chungjungsoo.gptmobile.data.agent.CombinedPayload
import dev.chungjungsoo.gptmobile.data.chat.ArchivedTextCodec
import dev.chungjungsoo.gptmobile.data.database.dao.CombinedDocumentDao
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantRevision
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedDurableBlock
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedFinalManifest
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedModelResponse
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedSourceReference
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationSearchContentTest {
    private class Storage {
        val blocks = linkedMapOf<String, CombinedDurableBlock>()
        var manifest: CombinedFinalManifest? = null
        val reads = mutableListOf<Int>()
        val dao = Proxy.newProxyInstance(CombinedDocumentDao::class.java.classLoader, arrayOf(CombinedDocumentDao::class.java)) { _, method, arguments ->
            when (method.name) {
                "insertCombinedDurableBlocks" -> {
                    (arguments[0] as List<*>).filterIsInstance<CombinedDurableBlock>().forEach { blocks[it.payloadId] = it }
                    Unit
                }
                "combinedSharedBlocks" -> {
                    val ids = (arguments[1] as List<*>).filterIsInstance<String>()
                    reads += ids.size
                    ids.mapNotNull(blocks::get)
                }
                "combinedFinalManifest" -> manifest?.takeIf { it.id == arguments[0] }
                else -> error("Unexpected database read ${method.name}")
            }
        } as CombinedDocumentDao
    }

    @Test fun archivesRevisionsContributorsAndAttachmentTextHaveSourceSpecificAnchors() = runBlocking {
        val storage = Storage()
        val prior = AssistantRevision(ArchivedTextCodec.encode("Earlier evidence 😀 ".repeat(1000)), createdAt = 42, runId = "prior", combinedSources = listOf(CombinedModelResponse("source", "Source", content = "earlier contribution")))
        val message = MessageV2(
            id = 7,
            content = ArchivedTextCodec.encode("Current evidence ".repeat(1000)),
            platformType = "one",
            revisions = listOf(prior),
            combinedSources = listOf(CombinedModelResponse("source", "Source", content = "current contribution")),
            attachments = listOf(ChatAttachment("/private/never-index-this-path", "", "report.pdf", "application/pdf", 20, extractedText = "attachment evidence"))
        )
        val chunks = mutableListOf<ConversationSearchChunk>()
        ConversationSearchContent.read(storage.dao, message) { chunks += it }
        assertTrue(chunks.all { it.text.length <= 4096 })
        assertTrue(chunks.any { it.kind == "reply" && it.text.contains("Current evidence") })
        assertTrue(chunks.any { it.kind == "revision" && it.revisionKey == conversationRevisionKey(prior) && it.text.contains("Earlier evidence") })
        assertTrue(chunks.any { it.kind == "contribution" && it.revisionKey == conversationRevisionKey(prior) && it.sourceUid == "source" })
        assertTrue(chunks.any { it.kind == "attachment" && it.text == "report.pdf" })
        assertTrue(chunks.any { it.kind == "attachment" && it.text == "attachment evidence" })
        assertFalse(chunks.any { "never-index-this-path" in it.text || ArchivedTextCodec.PREFIX in it.text })
        assertTrue(storage.reads.isEmpty())
    }

    @Test fun durableDocumentAndOriginalSourcesReadBoundedVerifiedBlocksAndRetainExactBlockAnchors() = runBlocking {
        val storage = Storage()
        val text = (0..12000).joinToString("\n") { "Observation $it 😀 unique evidence" }
        val body = CombinedPayload.write(storage.dao, "run", text)
        storage.manifest = CombinedFinalManifest("document", "run", 7, "revision", "turn", 1, body.encode(), "", "", body.length, body.count, body.digest, "", "", "COMPLETE", 1)
        val message = MessageV2(id = 7, platformType = "one", content = "preview", combinedManifest = storage.manifest!!.reference(), combinedSources = listOf(CombinedModelResponse("source", "Source", content = "", originalDocument = CombinedSourceReference("run", body.id, body.count, body.length, body.digest, body.storageVersion, body.blocks))))
        storage.reads.clear()
        val chunks = mutableListOf<ConversationSearchChunk>()
        ConversationSearchContent.read(storage.dao, message) { chunks += it }
        assertTrue(storage.reads.isNotEmpty() && storage.reads.all { it <= 4 })
        assertTrue(chunks.all { it.text.length <= 4096 })
        assertEquals((0 until body.count).toSet(), chunks.filter { it.kind == "document" }.map { it.block }.toSet())
        assertTrue(chunks.any { it.documentId == "document" && it.text.contains("Observation 12000") })
        assertTrue(chunks.any { it.documentId == body.id && it.sourceUid == "source" && it.text.contains("Observation 12000") })
    }

    @Test fun missingOrMismatchedDocumentOwnershipFailsBeforePublication() = runBlocking {
        val storage = Storage()
        val body = CombinedPayload.write(storage.dao, "run", "Evidence ".repeat(4000))
        val manifest = CombinedFinalManifest("document", "run", 7, "revision", "turn", 1, body.encode(), "", "", body.length, body.count, body.digest, "", "", "COMPLETE", 1)
        storage.manifest = manifest
        val message = MessageV2(id = 8, platformType = "one", content = "preview", combinedManifest = manifest.reference())
        assertThrows(IllegalArgumentException::class.java) { runBlocking { ConversationSearchContent.read(storage.dao, message) {} } }
        storage.blocks.clear()
        assertThrows(IllegalArgumentException::class.java) { runBlocking { ConversationSearchContent.read(storage.dao, message.copy(id = 7)) {} } }
        Unit
    }
}
