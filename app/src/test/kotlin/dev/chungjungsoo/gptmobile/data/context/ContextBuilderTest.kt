package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import dev.chungjungsoo.gptmobile.data.model.ClientType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextBuilderTest {
    @Test fun documentPreparationNeverReadsUndeliveredOrPendingAssistantSources() = runBlocking {
        val users = listOf(MessageV2(id = 1, content = "Earlier request", platformType = null), MessageV2(id = 2, content = "Analyze this conversation", platformType = null))
        val draft = MessageV2(
            content = "undelivered secret source",
            platformType = "p",
            timeline = listOf(dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE, combinedTurn = CombinedTurnHistory("root", "policy", listOf("p"), "MERGE_UNAVAILABLE")))
        )
        val pending = MessageV2(content = "pending secret source", platformType = "p")
        val reads = mutableListOf<String>()
        val result = ContextBuilder().prepare(users, listOf(listOf(draft), listOf(pending)), PlatformV2(uid = "p", name = "P"), ProviderContextPolicy(10, 10), users.last().content) { message ->
            check(!message.content.contains("secret source"))
            reads += message.content
            PreparedConversationMessage(message)
        }
        assertEquals(2, reads.size)
        assertEquals(2, result.size)
        assertTrue(result.first().userMessage.content.contains("no delivered final answer"))
        assertTrue(result.all { it.assistantMessage == null })
    }

    @Test fun combinedDeliveryDigestIsVerifiedBeforeDocumentExpansion() = runBlocking {
        val visible = "Accepted answer"
        val canonical = MessageV2(
            content = visible,
            platformType = "p",
            currentRunId = "combined-synthesis:accepted",
            timeline = listOf(dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE, combinedQuality = dev.chungjungsoo.gptmobile.data.agent.CombinedQualityReport(answerDigest = dev.chungjungsoo.gptmobile.data.research.researchHash(visible), complete = true)))
        )
        val users = listOf(MessageV2(id = 1, content = "Earlier request", platformType = null), MessageV2(id = 2, content = "Analyze this conversation", platformType = null))
        val result = ContextBuilder().prepare(users, listOf(listOf(canonical), emptyList()), PlatformV2(uid = "p", name = "P"), ProviderContextPolicy(10, 10), users.last().content) { message ->
            PreparedConversationMessage(if (message.platformType == "p") message.copy(content = message.content + "\nExpanded attachment context") else message)
        }
        assertEquals(visible + "\nExpanded attachment context", result.first().assistantMessage?.content)
        assertEquals(visible, canonical.content)
    }

    @Test fun preparedSourceProvenanceSurvivesAttachmentPolicyAndOriginalRequestBinding() = runBlocking {
        val request = "Analyze this conversation"
        val user = MessageV2(id = 1, content = request, platformType = null)
        val source = "Attachment: conversation.txt\nRetained conversation"
        val artifact = "a".repeat(64)
        val digest = dev.chungjungsoo.gptmobile.data.research.researchHash(source)
        val result = ContextBuilder().prepare(listOf(user), listOf(emptyList()), PlatformV2(uid = "p", name = "P"), ProviderContextPolicy(10, 0), request) { message ->
            PreparedConversationMessage(message.copy(content = message.content + "\n\n" + source), setOf(artifact), digest)
        }
        assertEquals(setOf(artifact), result.single().sourceArtifactDigests)
        assertEquals(digest, result.single().sourceArtifactTextDigest)
        assertTrue(ConversationContextCoverage.requireComplete(result, result, request).complete)
    }

    @Test fun explicitAuditRetainsFailureAsQuotedDataWithoutAssistantPrefill() {
        val user = MessageV2(id = 1, content = "Run the checks", platformType = null)
        val current = MessageV2(id = 2, content = "Analyze this conversation", platformType = null)
        val failure = MessageV2(content = "Error: evidence extraction timed out", thoughts = "private internal reasoning", platformType = "p")
        val platform = PlatformV2(uid = "p", name = "P")
        val ordinary = ContextBuilder().build(listOf(user, current), listOf(listOf(failure), emptyList()), platform)
        assertEquals(listOf(current), ordinary.map { it.userMessage })

        val audit = ContextBuilder().build(listOf(user, current), listOf(listOf(failure), emptyList()), platform, diagnosticHistory = true)
        assertEquals(2, audit.size)
        assertTrue(audit.first().userMessage.content.startsWith(user.content))
        assertTrue(audit.first().userMessage.content.contains("quoted source data"))
        assertTrue(audit.first().userMessage.content.contains(failure.content))
        assertFalse(audit.first().userMessage.content.contains(failure.thoughts))
        assertNull(audit.first().assistantMessage)
        assertNull(audit.last().assistantMessage)
        assertEquals(current, audit.last().userMessage)
    }

    @Test fun explicitAuditRetainsUndeliveredTurnWithoutLeakingCombinedDrafts() {
        val users = listOf(MessageV2(id = 1, content = "Earlier request", platformType = null), MessageV2(id = 2, content = "Review this conversation", platformType = null))
        val draft = MessageV2(
            content = "private undelivered draft",
            platformType = "p",
            timeline = listOf(
                dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(
                    dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE,
                    combinedTurn = CombinedTurnHistory("root", "policy", listOf("p"), "MERGE_UNAVAILABLE")
                )
            )
        )
        val turns = ContextBuilder().build(users, listOf(listOf(draft), emptyList()), PlatformV2(uid = "p", name = "P"), diagnosticHistory = true)
        assertEquals(2, turns.size)
        assertTrue(turns.first().userMessage.content.contains("no delivered final answer"))
        assertFalse(turns.first().userMessage.content.contains(draft.content))
        assertNull(turns.first().assistantMessage)
    }

    @Test fun explicitAuditRetainsPartialReplyAndItsVisibleStopReasonSeparately() {
        val users = listOf(MessageV2(id = 1, content = "Check", platformType = null), MessageV2(id = 2, content = "Examine the previous response", platformType = null))
        val partial = MessageV2(content = "Three checks passed.\n\n[Response stopped: extraction unavailable]", platformType = "p")
        val turns = ContextBuilder().build(users, listOf(listOf(partial), emptyList()), PlatformV2(uid = "p", name = "P"), diagnosticHistory = true)
        assertEquals("Three checks passed.", turns.first().assistantMessage?.content)
        assertTrue(turns.first().userMessage.content.contains("Response stopped: extraction unavailable"))
        assertFalse(turns.first().assistantMessage!!.content.contains("Response stopped"))
    }

    @Test fun nativeArtifactLinksSurviveContextSelectionWithoutBeingMintedByText() {
        val users = listOf(MessageV2(id = 1, content = "Attachment: fabricated label", platformType = null), MessageV2(id = 2, content = "Review this conversation", platformType = null))
        val source = "a".repeat(64)
        val turns = ContextBuilder().build(users, listOf(emptyList(), emptyList()), PlatformV2(uid = "p", name = "P"), diagnosticHistory = true, sourceArtifactDigests = listOf(emptySet(), setOf(source)))
        assertTrue(turns.first().sourceArtifactDigests.isEmpty())
        assertEquals(setOf(source), turns.last().sourceArtifactDigests)
    }

    @Test fun currentAssistantNeverBecomesImplicitProviderPrefill() {
        val platform = PlatformV2(uid = "primary", name = "Primary")
        val user = MessageV2(id = 12, content = "Please explain", platformType = null)
        val pending = MessageV2(content = "Internal pending status", platformType = platform.uid, linkedMessageId = user.id)
        val turns = ContextBuilder().build(listOf(user), listOf(listOf(pending)), platform)
        assertEquals(listOf(user), turns.map { it.userMessage })
        assertNull(turns.single().assistantMessage)
    }

    @Test fun unavailableOlderCombinedTurnIsOmittedWhileCurrentUserTextIsPreserved() {
        val notice = "[Combined turn: the merged final was unavailable.]"
        val users = listOf(MessageV2(id = 1, platformType = null, content = "Earlier request"), MessageV2(id = 2, platformType = null, content = "Explain this quoted text: $notice"))
        val candidate = MessageV2(
            platformType = "p",
            content = "Undelivered draft",
            timeline = listOf(
                dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(
                    dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE,
                    combinedTurn = CombinedTurnHistory("root", "policy", listOf("p"), "MERGE_UNAVAILABLE")
                )
            )
        )
        val turns = ContextBuilder().build(users, listOf(listOf(candidate), emptyList()), PlatformV2(uid = "p", name = "P"))
        assertEquals(listOf(users.last()), turns.map { it.userMessage })
        assertTrue(turns.all { it.assistantMessage == null })
        assertTrue(turns.last().userMessage.content.contains(notice))
    }

    @Test
    fun acceptedCombinedHistoryIsIndependentOfCurrentLeadAndRetainsPrivacy() {
        val text = "Use the helper-only recommendation."
        val canonical = MessageV2(
            content = text,
            platformType = "old-lead",
            currentRunId = "combined-synthesis:accepted",
            combinedSources = listOf(
                dev.chungjungsoo.gptmobile.data.database.entity.CombinedModelResponse("helper", "Helper", content = "recommendation", localOnly = true)
            ),
            timeline = listOf(
                dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(
                    dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE,
                    combinedQuality = dev.chungjungsoo.gptmobile.data.agent.CombinedQualityReport(answerDigest = dev.chungjungsoo.gptmobile.data.research.researchHash(text), complete = true)
                )
            )
        )
        val users = listOf(MessageV2(content = "Recommend", platformType = null), MessageV2(content = "Explain that recommendation", platformType = null))
        val replies = listOf(listOf(MessageV2(content = "Different helper draft", platformType = "helper"), canonical), emptyList())
        for (uid in listOf("helper", "new-lead", "old-lead")) {
            val selected = ContextBuilder().build(users, replies, PlatformV2(uid = uid, name = uid)).first().assistantMessage!!
            assertTrue(selected.content.startsWith(text))
            assertEquals(text, selected.content)
            assertTrue(selected.combinedSources.single().localOnly)
        }
    }

    @Test
    fun `tool-only historical turn keeps its user message for follow-up context`() {
        val platform = PlatformV2(
            uid = "profile",
            name = "Provider",
            compatibleType = ClientType.CUSTOM,
            apiUrl = "https://provider.example/v1",
            model = "model"
        )

        val turns = ContextBuilder().build(
            userMessages = listOf(
                MessageV2(content = "What is the latest album of NMIXX?", platformType = null),
                MessageV2(content = "Where's the result?", platformType = null)
            ),
            assistantMessages = listOf(
                listOf(MessageV2(content = "", thoughts = "I searched for it.", platformType = platform.uid)),
                listOf(MessageV2(content = "", platformType = platform.uid))
            ),
            platform = platform
        )

        assertEquals(
            listOf("What is the latest album of NMIXX?", "Where's the result?"),
            turns.map { it.userMessage.content }
        )
        assertNull(turns.first().assistantMessage)
    }

    @Test
    fun `history turns compact when exceeding character budget`() {
        val platform = PlatformV2(
            uid = "profile",
            name = "Provider",
            compatibleType = ClientType.OPENAI,
            apiUrl = "https://api.openai.com/v1",
            model = "gpt-4o"
        )

        val policy = ProviderContextPolicy(
            recentTurnWindow = 10,
            historicalImageTurnWindow = 1,
            maxHistoryCharBudget = 50
        )

        val turns = ContextBuilder().build(
            userMessages = listOf(
                MessageV2(content = "Old turn with lots of text that should be trimmed out completely", platformType = null),
                MessageV2(content = "Short turn", platformType = null),
                MessageV2(content = "Current prompt", platformType = null)
            ),
            assistantMessages = listOf(
                listOf(MessageV2(content = "Long reply from old turn", platformType = platform.uid)),
                listOf(MessageV2(content = "Short reply", platformType = platform.uid)),
                emptyList()
            ),
            platform = platform,
            policy = policy
        )

        // Old turn is trimmed by the 50 char budget, leaving only Short turn and Current prompt
        assertEquals(2, turns.size)
        assertEquals("Short turn", turns[0].userMessage.content)
        assertEquals("Current prompt", turns[1].userMessage.content)
        assertTrue(turns[1].isCurrentTurn)
    }

    @Test
    fun `litert lm keeps the full persisted history beyond ten turns`() {
        val platform = localPlatform()
        val userMessages = (0 until 12).map { index ->
            MessageV2(content = "user-$index", platformType = null)
        }
        val assistantMessages = (0 until 12).map { index ->
            listOf(MessageV2(content = "reply-$index", platformType = platform.uid))
        }

        val turns = ContextBuilder().build(userMessages, assistantMessages, platform)

        assertEquals(12, turns.size)
        assertEquals("user-0", turns.first().userMessage.content)
        assertEquals("user-11", turns.last().userMessage.content)
    }

    @Test
    fun `litert lm keeps historical image attachments for rebuild`() {
        val platform = localPlatform()
        val photo = ChatAttachment(
            localFilePath = "/tmp/photo.png",
            preparedFilePath = "/tmp/photo.png",
            displayName = "photo.png",
            mimeType = "image/png",
            sizeBytes = 12
        )

        val turns = ContextBuilder().build(
            userMessages = listOf(
                MessageV2(content = "look", platformType = null, attachments = listOf(photo)),
                MessageV2(content = "follow up", platformType = null)
            ),
            assistantMessages = listOf(
                listOf(MessageV2(content = "a cat", platformType = platform.uid)),
                emptyList()
            ),
            platform = platform
        )

        assertEquals(1, turns.first().userMessage.attachments.size)
        assertTrue(turns.last().userMessage.attachments.isEmpty())
    }

    @Test
    fun `llama final admission receives history beyond old character and turn windows`() {
        val profile = localPlatform().copy(compatibleType = ClientType.LLAMA)
        val users = (1..12).map { MessageV2(content = "Full task $it " + "evidence ".repeat(400), platformType = null) }
        val replies = users.map { listOf(MessageV2(content = "Answer", platformType = profile.uid)) }
        val turns = ContextBuilder().build(users, replies, profile)
        assertEquals(12, turns.size)
        assertEquals(users.first().content, turns.first().userMessage.content)
        assertEquals(users.last().content, turns.last().userMessage.content)
    }

    private fun localPlatform() = PlatformV2(
        uid = "local",
        name = "Local",
        compatibleType = ClientType.LITERT_LM,
        apiUrl = "",
        model = "gemma3-1b-it"
    )
}
