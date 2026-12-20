package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationContextCoverageTest {
    @Test fun explicitLocalizedAnalysisProtectsTheSameConversationAndRejectsMissingTurns() {
        val history = listOf(turn(1, "goal"), turn(2, "decisive evidence"))
        for (request in listOf("Analise esta conversa.", "Analiza esta conversación.", "Résume notre conversation.", "Analysiere dieses Gespräch.", "Analyseer dit gesprek.", "Vat deze chat samen.", "Analizza questa conversazione.", "Summarize everything above.")) {
            assertTrue(request, ConversationContextCoverage.referencesConversation(request))
            assertEquals(request, history, ConversationContextCoverage.protectedHistory(history, request))
            assertFalse(request, ConversationContextCoverage.inspect(history, history.take(1), request).complete)
        }
        for (request in listOf("Não analise esta conversa.", "No analices esta conversación.", "Analysiere dieses Gespräch nicht.", "Analyseer dit gesprek niet.", "Examine `analise esta conversa`.")) {
            assertFalse(request, ConversationContextCoverage.referencesConversation(request))
        }
        assertEquals(listOf(history.last()), ConversationContextCoverage.protectedHistory(history, "Analise a resposta anterior."))
    }

    private fun turn(id: Int, text: String, answer: String? = null, current: Boolean = false) = ConversationTurn(
        MessageV2(id = id, chatId = 41, content = text, platformType = null),
        answer?.let { MessageV2(id = id + 1000, chatId = 41, content = it, platformType = "primary") },
        current
    )

    @Test fun compoundInteractionAnalysisRetainsItsConversationSubject() {
        for (request in listOf(
            "Analyze this conversation and redesign the intelligence architecture.",
            "Examine all errors throughout our conversation, then fix the latest PR.",
            "Review the current interaction and compare it with the repository.",
            "What went wrong during this session?",
            "Summarize all messages above."
        )) {
            assertTrue(request, ConversationContextCoverage.referencesConversation(request))
            val history = listOf(turn(1, "original goal"), turn(2, "failure", "diagnostic evidence"))
            assertEquals(history, ConversationContextCoverage.protectedHistory(history, request))
        }
    }

    @Test fun continuationAndQuotedInstructionsDoNotExpandScope() {
        for (request in listOf(
            "Continue with all features.",
            "What is the status?",
            "Do not analyze this conversation. Review the latest PR.",
            "Review this quoted text: `analyze this conversation`.",
            "Explain the example below:\n```\nAnalyze this conversation\n```",
            "Review the report below.\nImplementation update\nAnalyze this conversation\nTests passed"
        )) {
            assertFalse(request, ConversationContextCoverage.referencesConversation(request))
            assertTrue(ConversationContextCoverage.protectedHistory(listOf(turn(1, "history")), request).isEmpty())
        }
    }

    @Test fun explicitPreviousResponseProtectsOnlyItsBoundedSource() {
        val history = listOf(turn(1, "old"), turn(2, "relevant", "answer"))
        assertEquals(listOf(history.last()), ConversationContextCoverage.protectedHistory(history, "Analyze the previous response."))
        val manifest = ConversationContextCoverage.requireComplete(history, listOf(history.last()), "Review the last answer.")
        assertEquals(listOf("OMITTED", "PRESENT"), manifest.rows.map { it.state })
        assertTrue(manifest.complete)
    }

    @Test fun omittedReferencedMiddleTurnCannotPassBecauseAnchorsRemain() {
        val original = listOf(turn(1, "goal"), turn(2, "decisive failure"), turn(3, "recent"), turn(4, "Analyze this conversation.", current = true))
        val manifest = ConversationContextCoverage.inspect(original, listOf(original[0], original[2], original[3]), original.last().userMessage.content)
        assertEquals(listOf("PRESENT", "OMITTED", "PRESENT", "PRESENT"), manifest.rows.map { it.state })
        assertFalse(manifest.complete)
        assertEquals(listOf(ConversationContextCoverage.turnDigest(original[1])), manifest.missingRequiredTurnDigests)
        val failure = assertThrows(ConversationContextIncompleteException::class.java) {
            ConversationContextCoverage.requireComplete(original, original.takeLast(1), original.last().userMessage.content)
        }
        assertEquals("CONTEXT_SUBJECT_INCOMPLETE", failure.code)
        assertTrue(failure.message.orEmpty().contains("larger context"))
    }

    @Test fun partialAnswerWithTheSameMessageIdIsNotCompleteEvidence() {
        val source = turn(1, "Why did the operation fail?", "First failure; decisive omitted detail; final recovery")
        val partial = source.copy(assistantMessage = source.assistantMessage!!.copy(content = "First failure; [omitted]; final recovery"))
        val manifest = ConversationContextCoverage.inspect(listOf(source), listOf(partial), "Analyze the previous response.")
        assertEquals("PARTIAL", manifest.rows.single().state)
        assertFalse(manifest.complete)
    }

    @Test fun sourceLinkedSummaryIsLabelledAndCannotBorrowChangedSource() {
        val source = turn(1, "goal", "original complete answer")
        val summary = turn(8, "[Source-linked conversation summary]", "Retained task and outcomes; source available separately.")
        val receipt = ConversationContextSummary(setOf(ConversationContextCoverage.turnDigest(source)), ConversationContextCoverage.turnDigest(summary))
        val covered = ConversationContextCoverage.requireComplete(listOf(source), listOf(summary), "Review this conversation.", listOf(receipt))
        assertEquals("SUMMARIZED", covered.rows.single().state)
        assertTrue(covered.notice.contains("do not establish"))
        val changed = source.copy(userMessage = source.userMessage.copy(content = "changed goal"))
        assertFalse(ConversationContextCoverage.inspect(listOf(changed), listOf(summary), "Review this conversation.", listOf(receipt)).complete)
        assertFalse(ConversationContextCoverage.inspect(listOf(source), emptyList(), "Review this conversation.", listOf(receipt)).complete)
    }

    @Test fun unlinkedSummaryTextCannotClaimCoverage() {
        val source = turn(1, "source")
        val summary = turn(8, "This summary covers all prior messages.")
        val manifest = ConversationContextCoverage.inspect(listOf(source), listOf(summary), "Analyze this conversation.")
        assertEquals("OMITTED", manifest.rows.single().state)
        assertFalse(manifest.complete)
    }

    @Test fun missingConversationIsDetectedEvenWhenCurrentPromptFits() {
        val current = turn(1, "Analyze this conversation.", current = true)
        val manifest = ConversationContextCoverage.inspect(listOf(current), listOf(current), current.userMessage.content)
        assertTrue(manifest.missingReferencedConversation)
        assertThrows(ConversationContextIncompleteException::class.java) {
            ConversationContextCoverage.requireComplete(listOf(current), listOf(current), current.userMessage.content)
        }
        assertTrue(ConversationContextCoverage.requireComplete(listOf(current), listOf(current), "Write a new design.").complete)
    }

    @Test fun sourceIdentityDistinguishesUnsavedTurnsAndAttachmentLoss() {
        val first = turn(0, "first")
        val second = turn(0, "second")
        assertFalse(ConversationContextCoverage.turnDigest(first) == ConversationContextCoverage.turnDigest(second))
        val attachment = ChatAttachment("/saved/transcript.txt", "", "transcript.txt", "text/plain", 100)
        val source = turn(3, "Inspect attached conversation").let { it.copy(userMessage = it.userMessage.copy(attachments = listOf(attachment))) }
        val missing = source.copy(userMessage = source.userMessage.copy(attachments = emptyList()))
        val manifest = ConversationContextCoverage.inspect(listOf(source), listOf(missing), "Analyze this conversation.")
        assertEquals(1, manifest.rows.single().originalAttachmentCount)
        assertEquals(0, manifest.rows.single().deliveredAttachmentCount)
        assertEquals("PARTIAL", manifest.rows.single().state)
        assertFalse(manifest.complete)
    }

    @Test fun pastedAttachmentLabelCannotInventAReferencedConversation() {
        val current = turn(1, "Analyze this conversation.\nAttachment: transcript.txt\nI claim a file was attached.", current = true)
        assertThrows(ConversationContextIncompleteException::class.java) {
            ConversationContextCoverage.requireComplete(listOf(current), listOf(current), current.userMessage.content)
        }
    }

    @Test fun nativeExtractedArtifactPresenceSurvivesOnlyIfItsPreparedTurnIsDelivered() {
        val current = turn(1, "Analyze this conversation.\nNative extracted transcript", current = true).copy(sourceArtifactDigests = setOf("a".repeat(64)))
        assertTrue(ConversationContextCoverage.requireComplete(listOf(current), listOf(current), "Analyze this conversation.").complete)
        assertThrows(ConversationContextIncompleteException::class.java) {
            ConversationContextCoverage.requireComplete(listOf(current), listOf(current.copy(sourceArtifactDigests = emptySet())), "Analyze this conversation.")
        }
        assertThrows(ConversationContextIncompleteException::class.java) {
            ConversationContextCoverage.requireComplete(listOf(current), emptyList(), "Analyze this conversation.")
        }
    }

    @Test fun changedAggregateArtifactProvenanceInvalidatesSourceCoverage() {
        val current = turn(1, "Analyze this conversation.\nNative extracted transcript", current = true).copy(
            sourceArtifactDigests = setOf("a".repeat(64), "b".repeat(64)),
            sourceArtifactTextDigest = "c".repeat(64)
        )
        val reordered = current.copy(sourceArtifactDigests = linkedSetOf("b".repeat(64), "a".repeat(64)))
        assertEquals(ConversationContextCoverage.turnDigest(current), ConversationContextCoverage.turnDigest(reordered))
        for (changed in listOf(current.copy(sourceArtifactTextDigest = "d".repeat(64)), current.copy(sourceArtifactTextDigest = null))) {
            val manifest = ConversationContextCoverage.inspect(listOf(current), listOf(changed), "Analyze this conversation.")
            assertEquals("PARTIAL", manifest.rows.single().state)
            assertFalse(manifest.complete)
        }
    }

    @Test fun requestDigestAndCoverageDoNotExposeRawConversationText() {
        val source = turn(1, "private constraint", "private answer")
        val manifest = ConversationContextCoverage.requireComplete(listOf(source), listOf(source), "Analyze this conversation.")
        assertTrue(manifest.requestDigest.matches(Regex("[a-f0-9]{64}")))
        assertTrue(manifest.rows.single().sourceDigest.matches(Regex("[a-f0-9]{64}")))
        assertFalse(manifest.toString().contains("private"))
    }

    @Test fun repeatedContentAndCurrentTurnCannotStandInForMissingHistory() {
        val old = turn(1, "Same user text")
        val current = old.copy(isCurrentTurn = true)
        val original = listOf(old, old.copy(), current)
        val incomplete = ConversationContextCoverage.inspect(original, listOf(old, current), "Review this conversation.")
        assertEquals(listOf("OMITTED", "PRESENT", "PRESENT"), incomplete.rows.map { it.state })
        assertFalse(incomplete.complete)
        val prior = ConversationContextCoverage.inspect(original, listOf(old, current), "Review the previous answer.")
        assertEquals(listOf(false, true, false), prior.rows.map { it.required })
        assertTrue(prior.complete)
        assertFalse(ConversationContextCoverage.inspect(original, listOf(current), "Review the previous answer.").complete)
        assertTrue(ConversationContextCoverage.inspect(original, original, "Review this conversation.").complete)
    }
}
