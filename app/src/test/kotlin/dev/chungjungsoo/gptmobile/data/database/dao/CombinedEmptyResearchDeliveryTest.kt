package dev.chungjungsoo.gptmobile.data.database.dao

import android.app.Application
import androidx.room.Room
import dev.chungjungsoo.gptmobile.data.agent.CombinedAcceptedTurn
import dev.chungjungsoo.gptmobile.data.agent.CombinedExecutionContext
import dev.chungjungsoo.gptmobile.data.agent.CombinedPolicyResolver
import dev.chungjungsoo.gptmobile.data.agent.CombinedResearchRequirement
import dev.chungjungsoo.gptmobile.data.context.CombinedTurnHistory
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettings
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CombinedEmptyResearchDeliveryTest {
    @Test fun sixEmptyFailuresPublishExactlyOnePartialStatusWithoutOverwritingContributors() = runBlocking {
        fixture()
    }

    @Test fun aCanceledContributorCannotTriggerAutomaticStatusPublication() = runBlocking {
        fixture(firstStatus = "CANCELED", publish = false)
    }

    @Test fun currentOrWaitingWorkCannotBeMarkedUnavailable() = runBlocking {
        for (status in listOf("QUEUED", "RUNNING", "WAITING_PROVIDER_LIMIT", "WAITING_MEMORY", "WAITING_REMOTE_JOB", "WAITING_FOR_APPROVAL")) fixture(firstStatus = status, publish = false)
    }

    @Test fun staleOwnershipFenceCannotPublishOrMutateContributorMarkers() = runBlocking {
        fixture(staleFence = true, publish = false)
    }

    @Test fun missingAcceptedParticipantCannotBeInventedAsAnEmptyFailure() = runBlocking {
        fixture(missingParticipant = true, publish = false)
    }

    @Test fun anUnownedCanonicalSlotIsReusedAndConcurrentCallbacksPublishOnlyOnce() = runBlocking {
        fixture(existingSlot = true, concurrent = true)
    }

    @Test fun anOwnedEmptyCanonicalSlotCannotMutateContributorsOrBeClaimedByRepeatedCallbacks() = runBlocking {
        fixture(ownedSlot = true, concurrent = true, publish = false)
    }

    private suspend fun fixture(firstStatus: String = "FAILED", staleFence: Boolean = false, missingParticipant: Boolean = false, existingSlot: Boolean = false, ownedSlot: Boolean = false, concurrent: Boolean = false, publish: Boolean = true) {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()
        try {
            val uids = (1..6).map { "profile-$it" }
            val user = MessageV2(id = 2, chatId = 1, content = "Research the evidence", platformType = null)
            val policy = CombinedPolicyResolver.accept(
                ConversationCombinedSettings(),
                uids,
                uids.associateWith { "model" },
                user.content,
                preferredOwnerUid = uids.first(),
                acceptedResearch = CombinedResearchRequirement(20, 100, "WEB_AND_PAPERS")
            )
            val context = CombinedExecutionContext(policy, rootBudgetId = "root", chatId = 1)
            val accepted = CombinedAcceptedTurn(context = context, tools = ChatMcpToolConfig(combined = context)).encode()
            val replies = (if (missingParticipant) uids.dropLast(1) else uids).mapIndexed { index, uid ->
                MessageV2(
                    id = 3 + index,
                    chatId = 1,
                    linkedMessageId = 2,
                    platformType = uid,
                    content = "",
                    currentRunId = "run-$uid",
                    ownershipFence = if (staleFence && index == 0) 1L else 0L,
                    timeline = listOf(AssistantTimelineItem(AssistantTimelineItemType.NOTICE, content = "Research failed", combinedTurn = CombinedTurnHistory.accepted(context)))
                )
            }
            db.chatRoomDao().addChatRoom(ChatRoomV2(id = 1, title = "Research", enabledPlatform = uids, activePlatform = uids))
            db.messageDao().addMessages(user, *replies.toTypedArray())
            replies.forEachIndexed { index, row ->
                db.agentRunDao().upsert(
                    AgentRun(
                        requireNotNull(row.currentRunId), 1, 2, row.id, requireNotNull(row.platformType), "CUSTOM", "model",
                        if (index == 0) firstStatus else "FAILED", synthesisSnapshot = accepted, displayRole = "COMBINED_CONTRIBUTOR"
                    )
                )
            }
            val dao = db.agentPersistenceDao()
            if (existingSlot || ownedSlot) {
                db.messageDao().addMessages(MessageV2(id = 20, chatId = 1, linkedMessageId = 2, platformType = uids.first(), content = "", currentRunId = "existing-final".takeIf { ownedSlot }))
                dao.insertCombinedFinalMessage(dev.chungjungsoo.gptmobile.data.database.entity.CombinedFinalMessage(1, 2, 20))
                if (ownedSlot) db.agentRunDao().upsert(AgentRun("existing-final", 1, 2, 20, uids.first(), "CUSTOM", "model", "FAILED", displayRole = "COMBINED_FINAL"))
            }
            val callbacks = if (concurrent) coroutineScope { (1..8).map { async { dao.markCombinedMergeUnavailable(1, 2, "root") } }.awaitAll() } else listOf(dao.markCombinedMergeUnavailable(1, 2, "root"))
            assertEquals(if (publish) 1 else 0, callbacks.count { it })
            assertFalse(dao.markCombinedMergeUnavailable(1, 2, "root"))
            val outputs = dao.rawGetMessages(1).filter { it.linkedMessageId == 2 && it.content.isNotBlank() }
            assertEquals(if (publish) 1 else 0, outputs.size)
            assertTrue(replies.all { original -> dao.recoveryMessage(original.id)?.let { it.content == "" && it.currentRunId == original.currentRunId && it.ownershipFence == original.ownershipFence } == true })
            if (!publish) assertTrue(replies.all { dao.recoveryMessage(it.id)?.timeline == it.timeline })
            if (ownedSlot) {
                assertEquals(20, dao.combinedFinalMessage(1, 2)?.finalMessageId)
                assertEquals("existing-final", dao.recoveryMessage(20)?.currentRunId)
                assertEquals(0L, dao.recoveryMessage(20)?.ownershipFence)
                assertEquals("FAILED", dao.recoveryRun("existing-final")?.status)
            }
            if (publish) {
                val status = outputs.single()
                assertEquals(status.id, dao.combinedFinalMessage(1, 2)?.finalMessageId)
                if (existingSlot) assertEquals(20, status.id)
                assertTrue(status.content.contains("No usable findings"))
                val receipt = requireNotNull(status.timeline.firstNotNullOfOrNull { it.researchDeliveryReceipt })
                assertFalse(receipt.accepted)
                assertFalse(receipt.evidenceAvailable)
                assertEquals(dev.chungjungsoo.gptmobile.data.research.delivery.ResearchReportValidity.INCOMPLETE, receipt.reportValidity)
                assertFalse(status.timeline.any { it.content.contains("Evidence remains saved") })
                assertTrue(receipt.matchesRevision(status.content))
                assertEquals("FAILED", dao.recoveryRun(requireNotNull(status.currentRunId))?.status)
                assertEquals("PARTIAL", dao.publication("1:2:combined")?.deliveryKind)
                db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM model_invocations").use { rows ->
                    assertTrue(rows.moveToFirst())
                    assertEquals(0, rows.getInt(0))
                }
            }
        } finally {
            db.close()
        }
    }
}
