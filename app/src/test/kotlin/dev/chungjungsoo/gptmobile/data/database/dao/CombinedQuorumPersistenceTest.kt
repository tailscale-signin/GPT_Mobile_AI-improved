package dev.chungjungsoo.gptmobile.data.database.dao

import android.app.Application
import androidx.room.Room
import dev.chungjungsoo.gptmobile.data.agent.CombinedAcceptedTurn
import dev.chungjungsoo.gptmobile.data.agent.CombinedCollectionQuorum
import dev.chungjungsoo.gptmobile.data.agent.CombinedExecutionContext
import dev.chungjungsoo.gptmobile.data.agent.CombinedInputSnapshot
import dev.chungjungsoo.gptmobile.data.agent.CombinedPolicyResolver
import dev.chungjungsoo.gptmobile.data.agent.CombinedRunRole
import dev.chungjungsoo.gptmobile.data.agent.CombinedSynthesisPreferences
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunDraft
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.CombinedModelResponse
import dev.chungjungsoo.gptmobile.data.database.entity.ContributionDisposition
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentRetryRequest
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettings
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CombinedQuorumPersistenceTest {
    @Test fun transactionRejectsAChangedDeferredAttemptAndPreservesTheAcceptedPendingOwner() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()
        try {
            val uids = listOf("a", "b", "c")
            val user = MessageV2(id = 2, chatId = 1, content = "Explain river transport", platformType = null)
            val replies = uids.mapIndexed { index, uid -> MessageV2(id = index + 3, chatId = 1, linkedMessageId = 2, platformType = uid, content = if (uid == "c") "Pending" else "The river carries sediment.", currentRunId = "$uid-1") }
            db.chatRoomDao().addChatRoom(ChatRoomV2(id = 1, title = "Combined", enabledPlatform = uids, activePlatform = uids))
            db.messageDao().addMessages(user, *replies.toTypedArray())
            val prefs = CombinedSynthesisPreferences(sourceDiversity = 75, quorumSynthesis = true).applyTo(ConversationCombinedSettings())
            val requested = CombinedPolicyResolver.accept(prefs, uids, uids.associateWith { "model" }, user.content, singlePass = true, preferredOwnerUid = "a")
            val execution = CombinedExecutionContext(requested, CombinedPolicyResolver.resolve(requested), "root", chatId = 1)
            val tools = ChatMcpToolConfig(allToolsDisabled = true, combined = execution)
            val accepted = CombinedAcceptedTurn(context = execution, tools = tools).encode()
            val runs = replies.map { AgentRun(requireNotNull(it.currentRunId), 1, 2, it.id, requireNotNull(it.platformType), "CUSTOM", "model", if (it.platformType == "c") "RUNNING" else "COMPLETED", synthesisSnapshot = accepted) }
            runs.forEach { db.agentRunDao().upsert(it) }
            val sources = replies.take(2).map { CombinedModelResponse(requireNotNull(it.platformType), it.platformType.orEmpty(), content = it.content, completionStatus = "COMPLETED", disposition = ContributionDisposition.ACCEPTED_REPORT, attemptId = it.currentRunId, rawContentDigest = researchHash(it.content)) }
            val receipt = requireNotNull(CombinedCollectionQuorum.capture(requested, true, uids.toSet(), setOf("a", "b"), mapOf("c" to "c-1")))
            val snapshot = CombinedInputSnapshot(version = 6, snapshotId = "quorum-snapshot", localAssemblyReason = "WRITER_CONTEXT_CAPACITY_LOCAL_ASSEMBLY", userMessage = user, history = emptyList(), replies = emptyList(), sources = sources, prompt = "Frozen input", profileUid = "a", model = "model", systemPrompt = receipt.instruction(), configKey = "config", combined = execution.forRole(CombinedRunRole.SYNTHESIS, "a"), acceptedTools = tools, dispatchIdentity = "quorum-identity", collectionQuorum = receipt).seal()
            fun request(input: CombinedInputSnapshot): PersistAgentRetryRequest {
                val raw = input.encode()
                return PersistAgentRetryRequest(user, replies.first().copy(combinedSources = sources), AgentRunDraft("combined-synthesis:quorum", "a", "CUSTOM", "model", synthesisKey = researchHash(raw), synthesisSnapshot = raw), freezeCombinedSources = true)
            }
            val dao = db.agentPersistenceDao()
            val oldAttempt = snapshot.copy(collectionQuorum = receipt.copy(deferredAttempts = mapOf("c" to "c-old")), inputDigest = "").seal()
            assertTrue(runCatching { dao.persistAgentRetry(request(oldAttempt)) }.exceptionOrNull()?.message.orEmpty().contains("COMBINED_QUORUM_CHANGED"))
            db.agentRunDao().upsert(runs.last().copy(status = "COMPLETED"))
            assertTrue(runCatching { dao.persistAgentRetry(request(snapshot)) }.exceptionOrNull()?.message.orEmpty().contains("COMBINED_QUORUM_CHANGED"))
            db.agentRunDao().upsert(runs.last().copy(synthesisSnapshot = CombinedAcceptedTurn(context = execution, tools = tools.copy(allToolsDisabled = false)).encode()))
            assertTrue(runCatching { dao.persistAgentRetry(request(snapshot)) }.exceptionOrNull()?.message.orEmpty().contains("COMBINED_QUORUM_CHANGED"))
            db.agentRunDao().upsert(runs.last())
            val result = dao.persistAgentRetry(request(snapshot))
            assertEquals(listOf("a", "b"), result.assistantMessage.combinedSources.map { it.platformUid })
            assertEquals("RUNNING", dao.recoveryRun("c-1")?.status)
            assertEquals("c-1", dao.recoveryMessage(5)?.currentRunId)
            assertEquals("Pending", dao.recoveryMessage(5)?.content)
            assertEquals(uids, dao.getChatRoom(1)?.activePlatform)
        } finally {
            db.close()
        }
    }
}
