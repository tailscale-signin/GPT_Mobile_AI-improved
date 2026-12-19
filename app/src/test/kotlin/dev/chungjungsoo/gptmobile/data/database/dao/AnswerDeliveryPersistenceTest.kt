package dev.chungjungsoo.gptmobile.data.database.dao

import android.app.Application
import androidx.room.Room
import dev.chungjungsoo.gptmobile.data.agent.AnswerSegmentChain
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class AnswerDeliveryPersistenceTest {
    @Test fun ordinaryAnswersPersistCompleteBlocksAndFlushOnCompletion() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()
        try {
            val message = seed(db)
            val dao = db.agentPersistenceDao()
            val first = message.copy(content = "First finding.\n\nSecond")
            assertTrue(dao.checkpointRunningMessage(first))
            val segments = dao.rawAnswerSegments("run")
            assertEquals("First finding.\n\n", AnswerSegmentChain.text(segments, "run", 7))
            val complete = first.copy(content = "First finding.\n\nSecond finding.")
            assertTrue(dao.finishRunningWithMessage(complete, "run", AgentRunStatus.COMPLETED, 10, null))
            val finished = dao.rawAnswerSegments("run")
            assertEquals(segments, finished.take(segments.size))
            assertEquals(complete.content, AnswerSegmentChain.text(finished, "run", 7))
        } finally {
            db.close()
        }
    }

    @Test fun replacementStartsANewFencedSegmentChain() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()
        try {
            val message = seed(db)
            val dao = db.agentPersistenceDao()
            val first = message.copy(content = "Original finding.\n\nMore")
            assertTrue(dao.checkpointRunningMessage(first))
            val replacement = requireNotNull(dao.replaceResearchDraft("run", 7, dev.chungjungsoo.gptmobile.data.research.researchHash(first.content), "Corrected finding."))
            assertEquals(8L, replacement.ownershipFence)
            assertFalse(dao.checkpointRunningMessage(first))
            assertTrue(dao.finishRunningWithMessage(replacement, "run", AgentRunStatus.COMPLETED, 10, null))
            assertEquals(replacement.content, AnswerSegmentChain.text(dao.rawAnswerSegments("run"), "run", 8))
        } finally {
            db.close()
        }
    }

    @Test fun terminalPublicationBindsExactlyOneDurableRevisionWithoutRenderingOrReplaying() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()
        try {
            val message = seed(db)
            val dao = db.agentPersistenceDao()
            val answer = message.copy(content = "The saved answer")
            assertTrue(dao.finishRunningWithMessage(answer, "run", AgentRunStatus.COMPLETED, 10, null))
            val saved = requireNotNull(dao.recoveryMessage(message.id))
            val receipt = requireNotNull(saved.timeline.single { it.answerDelivery != null }.answerDelivery)
            assertTrue(receipt.matchesPersisted(answer, "run", AgentRunStatus.COMPLETED))
            assertNull(receipt.renderAcknowledged)
            assertFalse(dao.finishRunningWithMessage(answer, "run", AgentRunStatus.COMPLETED, 11, null))
            assertFalse(dao.finishRunningWithMessage(answer.copy(content = "stale replacement"), "run", AgentRunStatus.COMPLETED, 12, null))
            assertEquals(saved, dao.recoveryMessage(message.id))
            assertEquals(AgentRunStatus.COMPLETED, db.agentRunDao().getById("run")?.status)
        } finally {
            db.close()
        }
    }

    @Test fun emptyCompletionCannotCommitSuccessAndTheOriginalOwnerCanPersistItsFailureStatus() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()
        try {
            val message = seed(db)
            val dao = db.agentPersistenceDao()
            assertTrue(runCatching { dao.finishRunningWithMessage(message, "run", AgentRunStatus.COMPLETED, 10, null) }.isFailure)
            assertEquals(AgentRunStatus.RUNNING, db.agentRunDao().getById("run")?.status)
            assertTrue(dao.finishRunningWithMessage(message, "run", AgentRunStatus.FAILED, 11, "NO_VISIBLE_ANSWER"))
            val saved = requireNotNull(dao.recoveryMessage(message.id))
            assertEquals("", saved.content)
            assertEquals(AgentRunStatus.FAILED, saved.timeline.single { it.answerDelivery != null }.answerDelivery?.persistedOutcome)
            assertEquals("NO_VISIBLE_ANSWER", db.agentRunDao().getById("run")?.terminalError)
        } finally {
            db.close()
        }
    }

    private suspend fun seed(db: ChatDatabaseV2): MessageV2 {
        db.chatRoomDao().addChatRoom(ChatRoomV2(id = 1, title = "Delivery"))
        val user = MessageV2(id = 1, chatId = 1, content = "Accepted task", platformType = null)
        val answer = MessageV2(id = 2, chatId = 1, content = "", platformType = "p", linkedMessageId = 1, currentRunId = "run", ownershipFence = 7)
        db.messageDao().addMessages(user, answer)
        db.agentRunDao().upsert(AgentRun("run", 1, 1, 2, "p", "CUSTOM", "model", AgentRunStatus.RUNNING, ownershipFence = 7))
        return answer
    }
}
