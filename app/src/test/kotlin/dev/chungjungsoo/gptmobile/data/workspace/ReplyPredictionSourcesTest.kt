package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.chat.ReplyDisplayRole
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedWriterIdentity
import dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.knowledge.MemoryScope
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyPredictionSourcesTest {
    private val room = ChatRoomV2(1, "Testing", enabledPlatform = listOf("first", "writer"))
    private val facts = FactVaultSnapshot(enabled = true)
    private val answer = MessageV2(id = 3, chatId = 1, content = "Here is the design.", linkedMessageId = 2, platformType = "first", currentRunId = "run")
    private val run = AgentRun("run", 1, 2, 3, "first", "test", "model", AgentRunStatus.COMPLETED, displayRole = ReplyDisplayRole.DIRECT)

    @Test
    fun memoryAndAssistantPermissionsNeverImplicitlyGrantEachOther() {
        assertTrue(facts.allowsReplyPatterns())
        assertFalse(facts.copy(enabled = false).allowsReplyPatterns())
        val settings = facts.settings
        listOf(
            settings.copy(useInAssistant = false),
            settings.copy(learningEnabled = false),
            settings.copy(learnPreferences = false),
            settings.copy(recallEnabled = false),
            settings.copy(learnRecurringTopics = false)
        ).forEach { assertFalse(facts.copy(settings = it).allowsReplyPatterns()) }
    }

    @Test
    fun eachLinkInTheOriginalTurnMustStillBeAllowed() {
        val scope = MemoryScope()
        assertTrue(facts.allowsReplySource(room, scope, 2, 3, 4))
        for (id in 2..4) {
            assertFalse(facts.copy(suppressedMessages = setOf("personal:1:$id")).allowsReplySource(room, scope, 2, 3, 4))
            assertFalse(facts.allowsReplySource(room, scope.copy(excludedSources = setOf("1:$id")), 2, 3, 4))
        }
        assertFalse(facts.copy(suppressedChats = setOf(1)).allowsReplySource(room, scope, 2))
        assertFalse(facts.allowsReplySource(room.copy(isTemporary = true), scope, 2))
        assertFalse(facts.allowsReplySource(room.copy(privacyModeLocked = true), scope, 2))
        assertFalse(facts.allowsReplySource(room.copy(privacyModeEnabled = true), scope, 2))
        assertFalse(facts.allowsReplySource(room, scope.copy(privateChatIds = setOf(1)), 2))
    }

    @Test
    fun onlyCompletedVisibleRunsWithMatchingOwnershipCanTeach() {
        assertEquals("first", answer.replyWriter(run, room))
        assertNull(answer.replyWriter(null, room))
        assertNull(answer.replyWriter(run.copy(terminalError = "Interrupted"), room))
        assertNull(answer.replyWriter(run.copy(runId = "previous"), room))
        assertNull(answer.replyWriter(run.copy(ownershipFence = 1), room))
        assertNull(answer.replyWriter(run.copy(userMessageId = 12), room))
        assertNull(answer.replyWriter(run.copy(profileUid = "writer"), room))
        assertNull(answer.replyWriter(run.copy(displayRole = ReplyDisplayRole.CONTRIBUTOR), room))
        assertNull(answer.replyWriter(run.copy(displayRole = ReplyDisplayRole.INTERNAL), room))
        assertNull(answer.replyWriter(run, room.copy(activePlatform = listOf("writer"))))
        listOf("QUEUED", "RUNNING", "WAITING_REMOTE_JOB", "WAITING_FOR_APPROVAL", "CANCELED", "PARTIAL", "FAILED").forEach {
            assertNull(answer.replyWriter(run.copy(status = it), room))
        }
    }

    @Test
    fun missingLegacyLinkRequiresAValidOwningRun() {
        val legacy = answer.copy(linkedMessageId = 0)
        assertEquals("first", legacy.replyWriter(run, room))
        assertNull(legacy.replyWriter(null, room))
        assertNull(legacy.replyWriter(run.copy(userMessageId = 0), room))
        assertNull(legacy.replyWriter(run.copy(ownershipFence = 1), room))
        assertNull(answer.copy(linkedMessageId = -1).replyWriter(run, room))
    }

    @Test
    fun neitherCurrentOverrideNorHistoricalRunCanBypassModelExclusions() {
        val profile = PlatformV2(name = "Profile", model = "paid")
        assertTrue(profile.permitsReplyLearning("another-paid", run))
        assertFalse(profile.permitsReplyLearning("example:free", run))
        assertFalse(profile.permitsReplyLearning(null, run.copy(modelSnapshot = "openrouter/free")))
        assertFalse(profile.permitsReplyLearning(null, run.copy(providerSnapshot = "FREE")))
        assertFalse(profile.copy(disableAllTools = true).permitsReplyLearning(null, run))
        assertFalse(profile.copy(disableLocalTools = true).permitsReplyLearning(null, run))
        assertFalse(profile.copy(enabled = false).permitsReplyLearning(null, run))
    }

    @Test
    fun combinedFinalUsesVerifiedWriterInsteadOfFormerSlotOwner() {
        val combined = room.copy(conversationMode = ConversationMode.COMBINED, activePlatform = listOf("writer"))
        val writer = run.copy(profileUid = "writer", displayRole = ReplyDisplayRole.COMBINED)
        val identity = CombinedWriterIdentity("first", "writer", "model", listOf("first", "writer"))
        val item = AssistantTimelineItem(AssistantTimelineItemType.NOTICE, writerIdentity = identity)
        assertEquals("writer", answer.copy(timeline = listOf(item)).replyWriter(writer, combined))
        assertNull(answer.replyWriter(writer, combined))
        assertNull(answer.copy(timeline = listOf(item.copy(writerIdentity = identity.copy(answerSlotProfileUid = "other")))).replyWriter(writer, combined))
        assertNull(answer.copy(currentRunId = null).replyWriter(null, combined))
    }
}
