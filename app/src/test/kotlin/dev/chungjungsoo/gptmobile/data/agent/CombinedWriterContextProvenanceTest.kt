package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.ConversationContextCoverage
import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CombinedWriterContextProvenanceTest {
    private val json = Json { encodeDefaults = true }

    @Test fun frozenWriterRetainsHistoryAndCurrentArtifactLinksAcrossSerialization() {
        val historical = ConversationTurn(MessageV2(id = 1, content = "Earlier attachment excerpt", platformType = null), null, false, setOf("a".repeat(64)))
        val current = ConversationTurn(MessageV2(id = 2, content = "Analyze this conversation", platformType = null), null, true, setOf("b".repeat(64)))
        val frozen = CombinedWriterContext.fromTurns(listOf(historical, current), attachmentScopeAccepted = true)
        val restored = json.decodeFromString<CombinedWriterContext>(json.encodeToString(frozen))
        assertEquals(listOf(historical, current), restored.turns(current.userMessage.content))
        assertTrue(ConversationContextCoverage.requireComplete(listOf(historical, current), restored.turns(current.userMessage.content), current.userMessage.content).complete)
    }

    @Test fun emptyNewFieldsDoNotChangeLegacyFrozenWireShape() {
        val current = MessageV2(id = 2, content = "Current request", platformType = null)
        val frozen = CombinedWriterContext(listOf(CombinedWriterHistoryTurn(MessageV2(id = 1, content = "History", platformType = null))), current)
        val encoded = json.encodeToString(frozen)
        assertFalse(encoded.contains("sourceArtifactDigests"))
        assertFalse(encoded.contains("currentSourceArtifactDigests"))
        assertFalse(encoded.contains("sourceArtifactTextDigest"))
        assertFalse(encoded.contains("currentSourceArtifactTextDigest"))
        assertEquals(frozen, json.decodeFromString<CombinedWriterContext>(encoded))
    }

    @Test fun artifactIdentityChangesTheFrozenEnvelopeDigest() {
        val current = ConversationTurn(MessageV2(id = 2, content = "Selected excerpt", platformType = null), null, true, setOf("a".repeat(64)))
        assertNotEquals(CombinedWriterContext.digest(listOf(current)), CombinedWriterContext.digest(listOf(current.copy(sourceArtifactDigests = setOf("b".repeat(64))))))
    }

    @Test fun rewrittenPromptRetainsLinksOnlyWhenAcceptedDocumentBytesArePresent() {
        val original = MessageV2(id = 2, chatId = 1, content = "Analyze this conversation", platformType = null)
        val source = "Attachment: conversation.txt\nActual source text"
        val prepared = original.copy(content = original.content + "\n\n" + source)
        val frozen = CombinedWriterContext.fromTurns(listOf(ConversationTurn(prepared, null, true, setOf("a".repeat(64)), combinedDigest(source))))
        val bound = frozen.bindPrompt("""{"task":"Analyze this conversation"}""", original)
        assertEquals(setOf("a".repeat(64)), frozen.turns(bound).single().sourceArtifactDigests)
        val missing = frozen.turns("""{"task":"Analyze this conversation","accepted_document_context":"invented source"}""")
        assertTrue(missing.single().sourceArtifactDigests.isEmpty())
        assertFalse(ConversationContextCoverage.inspect(missing, missing, original.content).complete)
    }

    @Test fun lastAttachmentSuffixCannotRetainAllFrozenSourceLinks() {
        val original = MessageV2(id = 2, chatId = 1, content = "Analyze this conversation", platformType = null)
        val last = "Attachment: second.txt\nSecond source"
        val complete = "Attachment: first.txt\nFirst source\n\n$last"
        val frozen = CombinedWriterContext.fromTurns(listOf(ConversationTurn(original.copy(content = original.content + "\n\n" + complete), null, true, setOf("a".repeat(64), "b".repeat(64)), combinedDigest(complete))))
        val partial = kotlinx.serialization.json.buildJsonObject {
            put("accepted_document_context", kotlinx.serialization.json.JsonPrimitive(last))
        }.toString()
        assertTrue(frozen.current.content.endsWith("\n\n" + last))
        assertTrue(frozen.turns(partial).single().sourceArtifactDigests.isEmpty())
        assertEquals(null, frozen.turns(partial).single().sourceArtifactTextDigest)
    }
}
