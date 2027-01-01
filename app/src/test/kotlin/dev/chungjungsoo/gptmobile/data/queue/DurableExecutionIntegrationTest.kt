package dev.chungjungsoo.gptmobile.data.queue

import android.app.Application
import androidx.room.Room
import dev.chungjungsoo.gptmobile.data.agent.CombinedExecutionContext
import dev.chungjungsoo.gptmobile.data.agent.CombinedPolicyResolver
import dev.chungjungsoo.gptmobile.data.agent.CombinedResearchRequirement
import dev.chungjungsoo.gptmobile.data.agent.CombinedSynthesisPreferences
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.chat.ReplyDisplayRole
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunDraft
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PersistAgentTurnRequest
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.github.GitHubApprovalBinding
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.github.GitHubNativeContinuation
import dev.chungjungsoo.gptmobile.data.knowledge.MemoryDocumentRepository
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettings
import dev.chungjungsoo.gptmobile.data.permissions.ToolApprovalManager
import dev.chungjungsoo.gptmobile.data.photos.PhotoGroup
import dev.chungjungsoo.gptmobile.data.photos.PhotoHit
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import dev.chungjungsoo.gptmobile.data.research.ResearchQuestion
import dev.chungjungsoo.gptmobile.data.research.ReviewedResearchPlan
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.spyk
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class DurableExecutionIntegrationTest {
    private lateinit var database: ChatDatabaseV2

    @Before fun setup() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()
        runBlocking { database.chatRoomDao().addChatRoom(ChatRoomV2(id = 1, title = "Queue", enabledPlatform = listOf("p"))) }
    }

    @After fun close() {
        database.close()
    }
    private fun prompt(text: String = "queued") = PendingPrompt("q", 1, text, Json.encodeToString(PendingPromptPayload(profileUids = listOf("p"))), 1)
    private fun addition(text: String) = prompt(text).copy(
        payload = Json.encodeToString(PendingPromptPayload(profileUids = listOf("p"), followUpRunId = "r"))
    )
    private fun request(text: String = "queued") = PersistAgentTurnRequest(
        chatRoom = ChatRoomV2(id = 1, title = "Queue", enabledPlatform = listOf("p")),
        userMessage = MessageV2(content = text, platformType = null),
        runs = listOf(AgentRunDraft("r", "p", "CUSTOM", "model")),
        chatPlatformModels = mapOf("p" to "model"),
        queuedPromptId = "q"
    )

    @Test fun `accepted queue input survives DAO reload and dispatches once atomically`() = runBlocking {
        database.pendingPromptDao().enqueue(prompt())
        assertEquals("queued", database.pendingPromptDao().observePending().first().single().text)
        val result = database.agentPersistenceDao().persistAgentTurn(request())
        assertNotNull(database.pendingPromptDao().get("q")!!.userMessageId)
        assertTrue(database.pendingPromptDao().observePending().first().isEmpty())
        assertTrue(runCatching { database.agentPersistenceDao().persistAgentTurn(request()) }.isFailure)
        assertEquals(2, database.messageDao().loadMessages(1).size)
        assertEquals(result.userMessage.id, database.agentRunDao().getById("r")!!.userMessageId)
    }

    @Test fun repeatedAcceptedRequestKeepsOnePromptBeforeAndAfterItsAtomicRunTransfer() = runBlocking {
        val queue = spyk(DurablePromptQueue(database, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), RuntimeEnvironment.getApplication(), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), dagger.Lazy { mockk(relaxed = true) }))
        // The physical dispatcher is a separate boundary here; Room and the
        // public accepted-input API remain real throughout this regression.
        justRun { queue.start() }
        val payload = PendingPromptPayload(profileUids = listOf("p"), models = mapOf("p" to "model"), requestId = "accepted-request")
        queue.enqueue(1, "queued", payload)
        queue.enqueue(1, "queued", payload)
        val accepted = database.pendingPromptDao().forChat(1).single()
        val result = database.agentPersistenceDao().persistAgentTurn(request().copy(queuedPromptId = accepted.id))
        queue.enqueue(1, "queued", payload)
        val retained = database.pendingPromptDao().forChat(1).single()
        assertEquals(accepted.id, retained.id)
        assertEquals(result.userMessage.id, retained.userMessageId)
        assertEquals("model", retained.details().models["p"])
        assertTrue(database.pendingPromptDao().observePending().first().isEmpty())
        assertEquals(2, database.messageDao().loadMessages(1).size)
    }

    @Test fun stoppingQueuedVoiceOnlyRemovesItsOwnPromptOrFindsItsCommittedRun() = runBlocking {
        val queue = DurablePromptQueue(database, mockk(), mockk(), mockk(), RuntimeEnvironment.getApplication(), mockk(), mockk(), mockk(), mockk(), dagger.Lazy { mockk() })
        val source = prompt()
        val payload = source.details().copy(
            requestId = "dictation",
            tools = dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig().withVoicePolicy(
                dev.chungjungsoo.gptmobile.data.voice.VoiceResponsePolicy.forLanguage("pt-BR", translate = true)
            )
        )
        val voice = source.copy(payload = Json.encodeToString(payload))
        val other = source.copy(id = "other", payload = Json.encodeToString(source.details().copy(requestId = "keyboard")))
        val dao = database.pendingPromptDao()
        dao.enqueue(voice)
        dao.enqueue(other)
        assertTrue(queue.stopVoiceRequest(1, "keyboard").isEmpty())
        assertTrue(queue.stopVoiceRequest(2, "dictation").isEmpty())
        assertTrue(queue.stopVoiceRequest(1, "dictation").isEmpty())
        assertEquals(listOf(other.id), dao.forChat(1).map { it.id })
        database.agentPersistenceDao().persistAgentTurn(request().copy(queuedPromptId = other.id, runs = listOf(AgentRunDraft("other-run", "p", "CUSTOM", "model"))))
        database.agentRunDao().updateStatus("other-run", "COMPLETED", 1, 2, null)
        dao.enqueue(voice)
        database.agentPersistenceDao().persistAgentTurn(request())
        assertEquals(setOf("r"), queue.stopVoiceRequest(1, "dictation"))
        assertNotNull(dao.get(other.id))
    }

    @Test fun nativeApprovalContinuationPersistsItsOriginalRootAcrossAnUnrelatedTurn() = runBlocking {
        val originalRequest = "Test all authorized GitHub tools. Do not merge. Budget: 10 minutes and 17 tool calls."
        val original = database.agentPersistenceDao().persistAgentTurn(request(originalRequest).copy(queuedPromptId = null, runs = listOf(AgentRunDraft("original", "p", "CUSTOM", "model"))))
        database.agentRunDao().updateStatus("original", "WAITING_FOR_APPROVAL", 1, 2, "WAITING_FOR_APPROVAL")
        database.agentPersistenceDao().persistAgentTurn(request("Inspect another pull request").copy(queuedPromptId = null, runs = listOf(AgentRunDraft("unrelated", "p", "CUSTOM", "model"))))
        database.agentRunDao().updateStatus("unrelated", "COMPLETED", 3, 4, null)
        val text = "GitHub workspace: owner/repo\nBranch: work\n\n" + GitHubNativeContinuation.cancellation("task-42", true)
        val source = GitHubApprovalBinding.Source(1, original.userMessage.id, "model", "contract")
        val descriptor = GitHubNativeContinuation.recovery("task-42", source, "p", database.agentPersistenceDao().getMessages(1))
        val tools = dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig(github = GitHubConversationContext("github", "owner", "repo", "work", "a".repeat(40), "p"))
        val payload = PendingPromptPayload(profileUids = listOf("p"), models = mapOf("p" to "model"), tools = tools, recovery = descriptor)
        database.pendingPromptDao().enqueue(PendingPrompt("q", 1, text, Json.encodeToString(payload), 1))

        val result = database.agentPersistenceDao().persistAgentTurn(request(text))
        val retained = database.agentPersistenceDao().getMessages(1).single { it.id == result.assistantMessages.single().id }
        val recovery = requireNotNull(retained.timeline.single().recovery)
        val users = database.agentPersistenceDao().getMessages(1).filter { it.platformType == null }
        val resumed = requireNotNull(dev.chungjungsoo.gptmobile.data.agent.resolveTaskRecovery(users, recovery))

        assertEquals("r", recovery.generationId)
        assertEquals("1:${original.userMessage.id}", recovery.rootWorkId)
        assertEquals(original.userMessage.id, resumed.sourceMessageId)
        assertEquals(originalRequest, resumed.originalRequest)
        assertFalse(resumed.renewsToolBudget)
        assertFalse(resumed.retryUndispatchedBudgetFailures)
        assertTrue(runCatching { database.agentPersistenceDao().persistAgentTurn(request(text)) }.isFailure)
    }

    @Test fun nativeContinuationCannotBeCoalescedIntoAnUnrelatedRunningTurn() = runBlocking {
        val original = database.agentPersistenceDao().persistAgentTurn(request("Original GitHub task").copy(queuedPromptId = null))
        database.agentRunDao().updateStatus("r", "RUNNING", 1, null, null)
        val tools = dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig(github = GitHubConversationContext("github", "owner", "repo", "work", "a".repeat(40), "p"))
        val descriptor = dev.chungjungsoo.gptmobile.data.agent.TaskResumeDescriptor("1:${original.userMessage.id}", original.userMessage.id, "native-task", dev.chungjungsoo.gptmobile.data.agent.TaskRecoveryAction.CONTINUE_RUN)
        val payload = PendingPromptPayload(profileUids = listOf("p"), models = mapOf("p" to "model"), tools = tools, recovery = descriptor)
        val text = GitHubNativeContinuation.publication("a".repeat(40), true)
        database.pendingPromptDao().enqueue(PendingPrompt("q", 1, text, Json.encodeToString(payload), 1))

        assertEquals(null, database.pendingPromptDao().consumeFollowUp(1, original.userMessage.id, "r", "p", "model", 8000, tools))
        assertEquals(null, database.pendingPromptDao().get("q")?.userMessageId)
        assertEquals("Original GitHub task", database.agentPersistenceDao().rawRecoveryMessage(original.userMessage.id)?.content)
    }

    @Test fun invalidNativeContinuationMetadataKeepsTheQueuedInputUnconsumed() = runBlocking {
        val original = database.agentPersistenceDao().persistAgentTurn(request("Original GitHub task").copy(queuedPromptId = null, runs = listOf(AgentRunDraft("original", "p", "CUSTOM", "model"))))
        database.agentRunDao().updateStatus("original", "COMPLETED", 1, 2, null)
        val descriptor = dev.chungjungsoo.gptmobile.data.agent.TaskResumeDescriptor("1:${original.userMessage.id}", original.userMessage.id, "native-task", dev.chungjungsoo.gptmobile.data.agent.TaskRecoveryAction.CONTINUE_RUN)
        val tools = dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig(github = GitHubConversationContext("github", "owner", "repo", "work", "a".repeat(40), "p"))
        val text = GitHubNativeContinuation.cancellation("task-42", false)
        val invalid = listOf(descriptor.copy(rootWorkId = "2:${original.userMessage.id}"), descriptor.copy(allowNewToolBudget = true), descriptor.copy(sourceMessageId = 999))
        for (recovery in invalid) {
            val payload = PendingPromptPayload(profileUids = listOf("p"), tools = tools, recovery = recovery)
            database.pendingPromptDao().enqueue(PendingPrompt("q", 1, text, Json.encodeToString(payload), 1))
            assertTrue(runCatching { database.agentPersistenceDao().persistAgentTurn(request(text)) }.isFailure)
            assertEquals(null, database.pendingPromptDao().get("q")?.userMessageId)
            assertEquals(2, database.messageDao().loadMessages(1).size)
            database.pendingPromptDao().delete("q")
        }
    }

    @Test fun `follow-up is atomically appended once and survives a restart`() = runBlocking {
        val first = database.agentPersistenceDao().persistAgentTurn(request("First question").copy(queuedPromptId = null))
        database.agentRunDao().updateStatus("r", "RUNNING", 1, null, null)
        database.pendingPromptDao().enqueue(addition("Focus on performance"))
        val transfers = (1..2).map {
            async { database.pendingPromptDao().consumeFollowUp(1, first.userMessage.id, "r", "p", "model", 8000) }
        }.map { it.await() }
        assertEquals(1, transfers.count { it != null })
        assertEquals(first.userMessage.id, database.pendingPromptDao().get("q")!!.userMessageId)
        assertEquals("First question\n\nFollow-up from user:\nFocus on performance", database.messageDao().loadMessages(1).first { it.id == first.userMessage.id }.content)
        assertTrue(database.pendingPromptDao().observePending().first().isEmpty())
    }

    @Test fun queuedQuestionsNeverMergeAndExplicitAdditionOnlyReachesItsChosenRun() = runBlocking {
        val first = database.agentPersistenceDao().persistAgentTurn(request("Original").copy(queuedPromptId = null))
        database.agentRunDao().updateStatus("r", "RUNNING", 1, null, null)
        val dao = database.pendingPromptDao()
        dao.enqueue(prompt("Question for later"))
        val stale = addition("For an older run").copy(
            id = "older",
            payload = Json.encodeToString(PendingPromptPayload(profileUids = listOf("p"), followUpRunId = "previous"))
        )
        dao.enqueue(stale)
        assertEquals(null, dao.consumeFollowUp(1, first.userMessage.id, "r", "p", "model", 8000))
        dao.enqueue(addition("Include examples").copy(id = "live"))
        val expected = requireNotNull(dao.get("live"))
        val tools = dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig()
        assertTrue(dao.acceptPreparedFollowUp(expected, first.userMessage.id, "r", "p", "model", 8000, tools))
        assertFalse(dao.acceptPreparedFollowUp(expected, first.userMessage.id, "r", "p", "model", 8000, tools))
        assertEquals(listOf("q", "older"), dao.observePending().first().map { it.id })
        assertEquals("Original\n\nFollow-up from user:\nInclude examples", database.messageDao().loadMessages(1).first { it.id == first.userMessage.id }.content)
    }

    @Test fun followUpStaysQueuedIfGatewayTakesOwnershipDuringCountdown() = runBlocking {
        val turn = database.agentPersistenceDao().persistAgentTurn(request("Original").copy(queuedPromptId = null))
        val runs = database.agentRunDao()
        runs.updateStatus("r", "RUNNING", 1, null, null)
        val dao = database.pendingPromptDao()
        dao.enqueue(addition("Add examples"))
        val pending = dao.pendingForChat(1).single()
        val tools = ChatMcpToolConfig()
        assertTrue(dao.canAcceptFollowUp(pending, turn.userMessage.id, "r", "p", "model", 8000, tools))
        assertEquals(1, runs.bindGatewayJob("r", "job", "https://gateway.example"))
        assertFalse(dao.acceptPreparedFollowUp(pending, turn.userMessage.id, "r", "p", "model", 8000, tools))
        assertEquals(pending, dao.pendingForChat(1).single())
        assertEquals("Original", database.agentPersistenceDao().rawRecoveryMessage(turn.userMessage.id)?.content)
    }

    @Test fun followUpRechecksTheSavedRoomAndModelAtTransfer() = runBlocking {
        val turn = database.agentPersistenceDao().persistAgentTurn(request("Original").copy(queuedPromptId = null))
        database.agentRunDao().updateStatus("r", "RUNNING", 1, null, null)
        val dao = database.pendingPromptDao()
        dao.enqueue(addition("Add examples"))
        val pending = dao.pendingForChat(1).single()
        suspend fun transfer(model: String = "model") =
            dao.acceptPreparedFollowUp(pending, turn.userMessage.id, "r", "p", model, 8000, ChatMcpToolConfig())
        assertFalse(transfer("replacement"))
        for (mode in listOf("GATEWAY", "COMBINED")) {
            database.chatRoomDao().editChatRoom(turn.chatRoom.copy(conversationMode = mode))
            assertFalse(transfer())
        }
        database.chatRoomDao().editChatRoom(turn.chatRoom.copy(privacyModeEnabled = true, privacyModeLocked = true))
        assertFalse(transfer())
        assertEquals(pending, dao.pendingForChat(1).single())
        assertEquals("Original", database.agentPersistenceDao().rawRecoveryMessage(turn.userMessage.id)?.content)
    }

    @Test fun waitingSiblingCannotBeMistakenForASingleActiveAnswer() = runBlocking {
        val profiles = listOf("p", "other")
        val room = request().chatRoom.copy(enabledPlatform = profiles, activePlatform = profiles)
        val turn = database.agentPersistenceDao().persistAgentTurn(
            request("Original").copy(
                queuedPromptId = null,
                chatRoom = room,
                runs = request().runs + AgentRunDraft("sibling", "other", "CUSTOM", "other-model")
            )
        )
        val runs = database.agentRunDao()
        runs.updateStatus("r", "RUNNING", 1, null, null)
        val dao = database.pendingPromptDao()
        dao.enqueue(addition("Add examples"))
        for (status in listOf("WAITING_PROVIDER_LIMIT", "WAITING_MEMORY", "WAITING_REMOTE_JOB")) {
            runs.updateStatus("sibling", status, 1, null, null)
            assertEquals(null, dao.consumeFollowUp(1, turn.userMessage.id, "r", "p", "model", 8000))
            assertEquals("Add examples", dao.pendingForChat(1).single().text)
        }
    }

    @Test fun followUpCannotAppendAfterTheReplyChangesOwner() = runBlocking {
        val persistence = database.agentPersistenceDao()
        val turn = persistence.persistAgentTurn(request("Original").copy(queuedPromptId = null))
        database.agentRunDao().updateStatus("r", "RUNNING", 1, null, null)
        val dao = database.pendingPromptDao()
        dao.enqueue(addition("Add examples"))
        val reply = turn.assistantMessages.single()
        persistence.rawUpdateMessage(reply.copy(ownershipFence = reply.ownershipFence + 1))
        assertEquals(null, dao.consumeFollowUp(1, turn.userMessage.id, "r", "p", "model", 8000))
        assertEquals("Add examples", dao.pendingForChat(1).single().text)
        assertEquals("Original", persistence.rawRecoveryMessage(turn.userMessage.id)?.content)
    }

    @Test fun `deadline locks edits stop and pause before atomic append`() = runBlocking {
        val first = database.agentPersistenceDao().persistAgentTurn(request("Original question").copy(queuedPromptId = null))
        database.agentRunDao().updateStatus("r", "RUNNING", 1, null, null)
        val dao = database.pendingPromptDao()
        val queued = addition("Added requirement")
        dao.enqueue(queued)
        try {
            FollowUpProgressStore.update(queued, FollowUpPhase.COUNTDOWN, Long.MAX_VALUE)
            dao.edit("q", "Saved edit")
            val edited = requireNotNull(dao.get("q"))
            FollowUpProgressStore.update(edited, FollowUpPhase.COUNTDOWN, 0L)
            dao.edit("q", "Too late")
            dao.pause("q", true)
            dao.delete("q")
            assertEquals(edited, dao.get("q"))
            assertTrue(dao.acceptPreparedFollowUp(edited, first.userMessage.id, "r", "p", "model", 8000, dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig()))
            assertEquals("Original question\n\nFollow-up from user:\nSaved edit", database.messageDao().loadMessages(1).first { it.id == first.userMessage.id }.content)
        } finally {
            FollowUpProgressStore.finish("q")
        }
    }

    @Test fun `paused oversized or differently configured follow-ups stay queued`() = runBlocking {
        val first = database.agentPersistenceDao().persistAgentTurn(request("First question").copy(queuedPromptId = null))
        database.agentRunDao().updateStatus("r", "RUNNING", 1, null, null)
        database.pendingPromptDao().enqueue(addition("More detail").copy(paused = true))
        val dao = database.pendingPromptDao()
        assertEquals(null, dao.consumeFollowUp(1, first.userMessage.id, "r", "p", "model", 8000))
        dao.pause("q", false)
        assertEquals(null, dao.consumeFollowUp(1, first.userMessage.id, "r", "p", "model", 2))
        assertEquals(null, dao.consumeFollowUp(1, first.userMessage.id, "r", "p", "model", 8000, dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig(allToolsDisabled = true)))
        assertEquals(1, dao.observePending().first().size)
        assertEquals("First question", database.messageDao().loadMessages(1).first { it.id == first.userMessage.id }.content)
    }

    @Test fun queuedResearchEditRequiresReviewAndKeepsTheOriginalPayload() = runBlocking {
        val queue = DurablePromptQueue(database, mockk(), mockk(), mockk(), RuntimeEnvironment.getApplication(), mockk(), mockk(), mockk(), mockk(), dagger.Lazy { mockk() })
        val dao = database.pendingPromptDao()
        val question = prompt("Compare battery lifetimes")
        val plan = ReviewedResearchPlan.approve(question.text, listOf(ResearchQuestion("Q1", question.text)), "Full report")
        val payload = question.details().copy(tools = ChatMcpToolConfig(reviewedResearchPlan = plan))
        dao.enqueue(question.copy(payload = Json.encodeToString(payload)))
        val original = requireNotNull(dao.get(question.id))
        val failure = runCatching { queue.edit(original, "Compare prices") }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException && failure.message.orEmpty().contains("review"))
        dao.edit(original.id, "Compare prices")
        assertEquals(original, dao.get(question.id))
    }

    @Test fun editingACombinedQuestionKeepsItsResearchScopeAndMatchingQueueProfiles() = runBlocking {
        val queue = DurablePromptQueue(database, mockk(), mockk(), mockk(), RuntimeEnvironment.getApplication(), mockk(), mockk(), mockk(), mockk(), dagger.Lazy { mockk() })
        val dao = database.pendingPromptDao()
        val profiles = listOf("p", "other", "third", "fourth")
        val models = profiles.associateWith { "model-$it" }
        val original = "Compare all four models in a detailed report"
        val research = CombinedResearchRequirement(75, 30, "PAPERS_ONLY")
        for (effort in IntelligenceEffort.entries.take(6)) {
            for (scope in listOf(null, research)) {
                val requested = CombinedPolicyResolver.accept(
                    settings = CombinedSynthesisPreferences(sourceDiversity = 50).applyTo(ConversationCombinedSettings(effort = effort.combinedStop, continueLongAnswers = false)),
                    singlePass = true,
                    participantUids = profiles,
                    requestedModels = models,
                    userPrompt = original,
                    acceptedResearch = scope
                )
                val tools = ChatMcpToolConfig(combined = CombinedExecutionContext(requested, rootBudgetId = "old"), intelligenceEffort = effort)
                val payload = PendingPromptPayload(profileUids = profiles, models = models, tools = tools)
                dao.enqueue(prompt(original).copy(payload = Json.encodeToString(payload)))
                queue.edit(requireNotNull(dao.get("q")), "What is a peninsula?")
                val edited = requireNotNull(dao.get("q")).details()
                val accepted = requireNotNull(edited.tools.combined).requested
                assertEquals(scope, accepted.acceptedResearch)
                assertEquals(effort, edited.tools.intelligenceEffort)
                assertEquals(accepted.participantUids, edited.profileUids)
                assertEquals(accepted.requestedModels, edited.models)
                assertEquals(models.filterKeys { it in edited.profileUids }, edited.models)
                if (scope != null) assertEquals(profiles, edited.profileUids) else assertTrue(edited.profileUids.size < profiles.size)
                queue.remove("q")
            }
        }
    }

    @Test fun editingAndMovingDuringDispatchKeepsOnlyTheReviewedQuestionAndItsSavedPayload() = runBlocking {
        val queue = DurablePromptQueue(database, mockk(), mockk(), mockk(), RuntimeEnvironment.getApplication(), mockk(), mockk(), mockk(), mockk(), dagger.Lazy { mockk() })
        val dao = database.pendingPromptDao()
        dao.enqueue(prompt())
        val attachment = dev.chungjungsoo.gptmobile.data.model.ChatAttachment("file", "prepared", "brief", "text/plain", 5)
        val payload = Json.encodeToString(PendingPromptPayload(attachments = listOf(attachment), profileUids = listOf("p"), requestId = "doc"))
        dao.enqueue(prompt("Summarize").copy(id = "next", payload = payload))
        val original = requireNotNull(dao.get("q"))
        val next = requireNotNull(dao.get("next"))
        assertTrue(runCatching { queue.edit(original, "") }.isFailure)
        queue.move("q", "next")
        assertTrue(runCatching { database.agentPersistenceDao().persistAgentTurn(request()) }.isFailure)
        assertFalse(dao.pauseIfCurrentHead(original))
        queue.edit(next, "")
        assertTrue(runCatching { queue.edit(next, "Stale draft") }.isFailure)
        assertEquals(next.copy(text = "", position = original.position), dao.firstPending(1))
        queue.remove("next")
        val remaining = requireNotNull(dao.firstPending(1))
        assertEquals(original.copy(position = next.position), remaining)
        val result = database.agentPersistenceDao().persistAgentTurn(request())
        queue.remove("q")
        assertTrue(runCatching { queue.edit(remaining, "Late draft") }.isFailure)
        assertEquals(result.userMessage.id, dao.get("q")?.userMessageId)
        assertTrue(dao.pendingForChat(1).isEmpty())
    }

    @Test fun `editing or pausing a queued prompt prevents stale dispatch`() = runBlocking {
        database.pendingPromptDao().enqueue(prompt())
        database.pendingPromptDao().edit("q", "changed")
        assertTrue(runCatching { database.agentPersistenceDao().persistAgentTurn(request()) }.isFailure)
        database.pendingPromptDao().pause("q", true)
        assertTrue(runCatching { database.agentPersistenceDao().persistAgentTurn(request("changed")) }.isFailure)
        assertTrue(database.messageDao().loadMessages(1).isEmpty())
    }

    @Test fun completedDirectGalleryReleasesCombinedQueueWithOneUnpausedProfile() = runBlocking {
        val room = request().chatRoom.copy(enabledPlatform = listOf("p", "other"), activePlatform = listOf("p", "other"), conversationMode = "COMBINED")
        val paused = setOf("other")
        val owner = database.agentPersistenceDao()
        val turn = owner.persistAgentTurn(
            request("Pictures of Paris").copy(
                chatRoom = room,
                queuedPromptId = null,
                runs = listOf(AgentRunDraft("gallery", "p", "CUSTOM", "model", displayRole = ReplyDisplayRole.DIRECT))
            )
        )
        val hit = PhotoHit("Paris", page = "https://example.org/paris", creator = "Lou", license = "CC0", licenseUrl = "", provider = "Openverse")
        val report = AssistantTimelineItem(
            AssistantTimelineItemType.TEXT,
            content = "Photo results",
            outputLineage = OutputLineage(OutputOrigin.APPLICATION_REPORT),
            photoGroups = listOf(PhotoGroup("Paris", listOf(hit)))
        )
        val reply = turn.assistantMessages.single().copy(content = report.content, timeline = listOf(report))
        owner.updateMessage(reply)
        database.pendingPromptDao().enqueue(prompt())
        assertFalse(owner.queuedTurnReady(1, paused))

        val completed = turn.runs.single().copy(status = "COMPLETED", startedAt = 1, completedAt = 2)
        database.agentRunDao().upsert(completed.copy(displayRole = ReplyDisplayRole.CONTRIBUTOR))
        assertFalse(owner.queuedTurnReady(1, paused))
        database.agentRunDao().upsert(completed)
        owner.updateMessage(reply.copy(timeline = listOf(report.copy(outputLineage = OutputLineage(OutputOrigin.MODEL_TEXT)))))
        assertFalse(owner.queuedTurnReady(1, paused))

        owner.updateMessage(reply)
        assertTrue(owner.queuedTurnReady(1, paused))
        val next = owner.persistAgentTurn(request().copy(chatRoom = room, queuedPausedProfiles = paused))
        assertEquals(next.userMessage.id, database.pendingPromptDao().get("q")!!.userMessageId)
    }

    @Test fun `queued turn cannot overtake pending combined synthesis`() = runBlocking {
        val room = request().chatRoom.copy(enabledPlatform = listOf("p", "other"), activePlatform = listOf("p", "other"), conversationMode = "COMBINED")
        val owner = database.agentPersistenceDao()
        val first = owner.persistAgentTurn(
            request("first").copy(
                chatRoom = room,
                queuedPromptId = null,
                runs = listOf(AgentRunDraft("first-p", "p", "CUSTOM", "model"), AgentRunDraft("first-other", "other", "CUSTOM", "model"))
            )
        )
        first.assistantMessages.forEach { owner.updateMessage(it.copy(content = "Candidate answer")) }
        first.runs.forEach { database.agentRunDao().updateStatus(it.runId, "COMPLETED", 1, 2, null) }
        database.pendingPromptDao().enqueue(prompt())
        assertFalse(owner.queuedTurnReady(1))
        // One healthy contributor still owns a pending merge, even if its peer is paused.
        assertFalse(owner.queuedTurnReady(1, setOf("other")))
        assertFalse(owner.queuedTurnReady(1, setOf("p")))
        // This legacy fixture has no frozen accepted roster; pausing all profiles releases it.
        assertTrue(owner.queuedTurnReady(1, setOf("p", "other")))
        assertTrue(runCatching { owner.persistAgentTurn(request().copy(chatRoom = room)) }.isFailure)
        assertEquals(null, database.pendingPromptDao().get("q")!!.userMessageId)

        val combinedId = "combined-synthesis:test"
        val lead = first.assistantMessages.first().copy(currentRunId = combinedId, content = "Combined answer")
        owner.updateMessage(lead)
        database.agentRunDao().upsert(first.runs.first().copy(runId = combinedId, status = "RUNNING"))
        assertFalse(owner.queuedTurnReady(1))
        database.agentRunDao().updateStatus(combinedId, "COMPLETED", 2, 3, null)
        assertTrue(owner.queuedTurnReady(1))
        owner.persistAgentTurn(request().copy(chatRoom = room))
        assertNotNull(database.pendingPromptDao().get("q")!!.userMessageId)
    }

    @Test fun `interrupted gateway answer restores only its current revision`() = runBlocking {
        database.pendingPromptDao().enqueue(prompt())
        val result = database.agentPersistenceDao().persistAgentTurn(request())
        database.agentRunDao().bindGatewayJob("r", "job-1", "http://192.168.1.2")
        database.agentRunDao().updateStatus("r", "INTERRUPTED", 1, 2, null)
        assertFalse(database.agentPersistenceDao().restoreGatewayAnswer("r", "stale-job", "stale", 3))
        assertTrue(database.agentPersistenceDao().restoreGatewayAnswer("r", "job-1", "recovered", 3))
        assertEquals("recovered", database.messageDao().loadMessages(1).first { it.id == result.assistantMessages.single().id }.content)
        assertEquals("COMPLETED", database.agentRunDao().getById("r")!!.status)
        assertFalse(database.agentPersistenceDao().restoreGatewayAnswer("r", "job-1", "duplicate", 4))
    }

    @Test fun recoveredPartialGatewayTextKeepsConfirmedToolHistoryAndCannotPublishFinalCompletion() = runBlocking {
        database.pendingPromptDao().enqueue(prompt())
        val owner = database.agentPersistenceDao()
        val result = owner.persistAgentTurn(request())
        val tool = dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.TOOL, toolSequence = 7)
        owner.updateMessage(result.assistantMessages.single().copy(content = "Earlier partial", thoughts = "Retained reasoning", timeline = listOf(tool)))
        database.agentRunDao().bindGatewayJob("r", "job-1", "http://192.168.1.2")
        database.agentRunDao().updateStatus("r", "INTERRUPTED", 1, 2, null)
        assertTrue(owner.restoreGatewayAnswer("r", "job-1", "Saved partial", 3, "EVIDENCE_MISSING", "GATEWAY_RECOVERED_RESULT_UNVERIFIED"))
        val restored = database.messageDao().loadMessages(1).first { it.id == result.assistantMessages.single().id }
        assertEquals("Saved partial", restored.content)
        assertEquals("Retained reasoning", restored.thoughts)
        assertEquals("Earlier partial", restored.revisions.first().content)
        assertTrue(restored.revisions.first().timeline.contains(tool))
        assertTrue(restored.timeline.contains(tool))
        assertEquals("GATEWAY_RECOVERED_RESULT_UNVERIFIED", restored.timeline.last().runError)
        assertEquals("EVIDENCE_MISSING", database.agentRunDao().getById("r")!!.status)
        assertFalse(owner.restoreGatewayAnswer("r", "job-1", "Repeated", 4))
    }

    @Test fun recoveredAnswerPublishesOnceClearsStaleFailureControlsAndReleasesTheQueue() = runBlocking {
        database.pendingPromptDao().enqueue(prompt())
        val owner = database.agentPersistenceDao()
        val result = owner.persistAgentTurn(request())
        val oldFailure = dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(
            dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE,
            runError = "GATEWAY_OUTCOME_UNKNOWN: disconnected"
        )
        val tool = dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.TOOL, toolSequence = 7)
        val progress = dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE, content = "Waiting", progressCheckpoint = true)
        owner.updateMessage(result.assistantMessages.single().copy(content = "Saved", timeline = listOf(tool, oldFailure, progress)))
        database.agentRunDao().bindGatewayJob("r", "job-1", "http://192.168.1.2")
        database.agentRunDao().updateStatus("r", "INTERRUPTED", 1, 2, oldFailure.runError)
        assertTrue(owner.restoreGatewayAnswer("r", "job-1", "Saved answer", 3))
        val restored = requireNotNull(owner.recoveryMessage(result.assistantMessages.single().id))
        assertTrue(restored.timeline.contains(tool))
        assertFalse(restored.timeline.any { it.runError != null || it.profileFailure != null || it.progressCheckpoint })
        assertTrue(restored.revisions.single().timeline.contains(oldFailure))
        assertEquals("gateway_saved_result", restored.timeline.last().generation?.finishReason)
        val provenance = restored.timeline.single { it.type == dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.TEXT }.responseSource
        assertEquals(true, provenance?.gatewayVerified)
        assertEquals("model", provenance?.modelId)
        val key = "1:${result.userMessage.id}:p"
        val publication = requireNotNull(owner.publication(key))
        assertEquals("FINAL", publication.deliveryKind)
        assertTrue(owner.queuedTurnReady(1))
        assertFalse(owner.restoreGatewayAnswer("r", "job-1", "Saved answer", 4))
        assertEquals(publication, owner.publication(key))
        assertEquals(1, requireNotNull(owner.recoveryMessage(restored.id)).revisions.size)
    }

    @Test fun parkedGatewayResultRemainsReadableButCancellationAndTerminalStateFenceAdoption() = runBlocking {
        database.pendingPromptDao().enqueue(prompt())
        val owner = database.agentPersistenceDao()
        owner.persistAgentTurn(request())
        val runs = database.agentRunDao()
        runs.bindGatewayJob("r", "job-1", "http://192.168.1.2")
        runs.updateStatus("r", "FAILED", 1, 2, "GATEWAY_OUTCOME_UNKNOWN: disconnected")
        assertEquals(listOf("r"), runs.getRecoverableGatewayRuns().map { it.runId })
        runs.updateStatus("r", "INTERRUPTED", 1, 2, null)
        val parked = dev.chungjungsoo.gptmobile.data.agent.GatewayOutcomeRecovery.PARKED_RESULT_PREFIX
        assertEquals(1, runs.finishGatewayRecovery("r", "BLOCKED", 3, parked))
        assertEquals(listOf("r"), runs.getRecoverableGatewayRuns().map { it.runId })
        assertTrue(owner.restoreGatewayAnswer("r", "job-1", "Recovered after outage", 4))
        assertTrue(runs.getRecoverableGatewayRuns().isEmpty())
        assertEquals(0, runs.finishGatewayRecovery("r", "FAILED", 5, "stale reader"))
        runs.updateStatus("r", "CANCELED", 1, 6, parked)
        assertTrue(runs.getRecoverableGatewayRuns().isEmpty())
        assertFalse(owner.restoreGatewayAnswer("r", "job-1", "Cancelled work", 7))
        assertEquals(0, runs.finishGatewayRecovery("r", "COMPLETED", 7, null))
    }

    @Test fun savedGithubRecoveryScopeUsesOnlyMatchingHostMetadataWithoutReadingProtectedPayloads() = runBlocking {
        database.chatRoomDao().addChatRoom(ChatRoomV2(id = 2, title = "Other", enabledPlatform = listOf("p")))
        database.agentPersistenceDao().persistAgentTurn(request().copy(queuedPromptId = null))
        val records = database.workspaceDao()
        fun row(id: String, kind: String, chatId: Int = 1, runId: String = "r") =
            dev.chungjungsoo.gptmobile.data.workspace.WorkspaceRecord(id, kind, "Saved task", "Protected payload unavailable", chatId, runId)
        val unrelated = listOf(
            row("github-evidence:binding:verification_foreign_run", "github_evidence", runId = "other"),
            row("github-evidence:binding:verification_foreign_chat", "github_evidence", chatId = 2),
            row("github-evidence:binding:verification_context", "context"),
            row("arbitrary-report", "github_evidence"),
            row("github-active-task:binding", "github_engineering_memory"),
            row("ordinary-checkpoint", "synthesis_checkpoint")
        )
        unrelated.forEach { records.save(it) }
        assertFalse(records.hasGitHubTaskForRun(1, "r"))
        val retained = listOf(
            row("github-evidence:binding:verification_saved", "github_evidence"),
            row("github-evidence:binding:verification_legacy", "synthesis_checkpoint"),
            row("github-active-task:saved-binding", "synthesis_checkpoint"),
            row("github-review:binding:draft", "synthesis_checkpoint"),
            row("github-output:binding", "synthesis_checkpoint")
        )
        for (record in retained) {
            records.save(record)
            assertTrue(record.id, records.hasGitHubTaskForRun(1, "r"))
            records.delete(record.id)
            assertFalse(records.hasGitHubTaskForRun(1, "r"))
        }
    }

    @Test fun `deleted knowledge does not reappear when original attachment is seen again`() = runBlocking {
        val repository = MemoryDocumentRepository(database)
        val id = repository.index("Manual", "The camera uses a blue lens.", chatId = 1)
        assertTrue(repository.context(1, "camera lens").contains("blue lens"))
        repository.dao.deleteDocument(id)
        repository.index("Manual", "The camera uses a blue lens.", chatId = 1)
        assertTrue(repository.dao.chunks(id).isEmpty())
        assertFalse(repository.context(1, "camera").contains("blue lens"))
    }

    @Test fun `approved mutation is claimed once and read only policy blocks unknown tools`() = runBlocking {
        val connection = ToolConnection("c", "Server", "server", "MCP", "https://example.com/mcp", "NONE", null, null)
        database.toolConnectionDao().upsertConnection(connection)
        val repository = ToolConnectionRepository(database.toolConnectionDao(), mockk<SecretVault>(relaxed = true))
        val manager = ToolApprovalManager(database, repository)
        val request = async { manager.authorize("c", "run", "call", "write_file", buildJsonObject { put("path", "notes.txt") }) }
        val pending = kotlinx.coroutines.withTimeout(10000) { manager.pending.first { it.isNotEmpty() }.single() }
        manager.decide(pending.id, true)
        assertTrue(request.await())
        assertFalse(manager.authorize("c", "run", "call", "write_file", buildJsonObject {}))
        database.toolConnectionDao().upsertConnection(connection.copy(toolPolicy = "READ_ONLY", approvedReadTools = "read_file"))
        assertFalse(manager.authorize("c", "run", "write2", "write_file", buildJsonObject {}))
        assertTrue(manager.authorize("c", "run", "read", "read_file", buildJsonObject {}))
    }

    @Test
    fun `full text search follows edits and deletion while window keeps complete turns`() = runBlocking {
        val dao = database.messageDao()
        (1..60).forEach { turn ->
            dao.addMessages(
                MessageV2(id = turn * 2, chatId = 1, content = "Question $turn café", platformType = null, createdAt = turn.toLong()),
                MessageV2(id = turn * 2 + 1, chatId = 1, content = "Answer $turn", platformType = "p", linkedMessageId = turn * 2, createdAt = turn.toLong())
            )
        }
        assertEquals(80, dao.observeWindow(1, 39).first().size)
        assertEquals(60, dao.observeTurnCount(1).first())
        assertEquals(listOf(1), dao.searchMessagesByContent("café"))
        val original = dao.loadMessages(1).first()
        dao.editMessages(original.copy(content = "unique replacement"))
        assertEquals(listOf(1), dao.searchMessagesByContent("unique"))
        dao.deleteMessages(original)
        assertTrue(dao.searchMessagesByContent("unique").isEmpty())
        assertTrue(dao.searchMessagesByContent("\" OR *").isEmpty())
    }

    @Test
    fun `delegates and primary models reserve the same turn budget atomically`() = runBlocking {
        val ledger = database.invocationDao()
        fun record(id: String) = dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation(id, "run", "turn", "CUSTOM", "model", "delegate", 50, 50)
        val results = (1..3).map { id -> async { runCatching { ledger.reserve(record("$id"), 200) }.isSuccess } }.map { it.await() }
        assertEquals(2, results.count { it })
        assertEquals(200L, ledger.committedTokens("turn"))
        ledger.recover()
        assertTrue(ledger.recent().first().all { it.status == "INTERRUPTED" })
    }

    @Test
    fun `trusted retry rejects an already dispatched write without prompting again`() = runBlocking {
        database.pendingPromptDao().enqueue(prompt())
        val turn = database.agentPersistenceDao().persistAgentTurn(request())
        val run = turn.runs.single()
        database.agentRunDao().upsert(run.copy(runId = "retry"))
        val connection = ToolConnection("c", "Server", "server", "MCP", "https://example.com/mcp", "NONE", null, null, toolPolicy = "TRUSTED")
        database.toolConnectionDao().upsertConnection(connection)
        val manager = ToolApprovalManager(database, ToolConnectionRepository(database.toolConnectionDao(), mockk<SecretVault>(relaxed = true)))
        val args = buildJsonObject { put("path", "notes.txt") }
        assertTrue(manager.authorize("c", run.runId, "first", "write_file", args))
        manager.finish(run.runId, "first", false)
        assertFalse(manager.authorize("c", "retry", "second", "write_file", args))
        assertTrue(manager.pending.first().isEmpty())
    }

    @Test
    fun `native read retry crosses run recovery but never reclaims an invocation`() = runBlocking {
        database.pendingPromptDao().enqueue(prompt())
        val run = database.agentPersistenceDao().persistAgentTurn(request()).runs.single()
        database.agentRunDao().upsert(run.copy(runId = "read-retry"))
        val connection = ToolConnection("github", "GitHub", "github", "GITHUB", null, "BEARER", null, null, toolPolicy = "TRUSTED")
        database.toolConnectionDao().upsertConnection(connection)
        val manager = ToolApprovalManager(database, ToolConnectionRepository(database.toolConnectionDao(), mockk<SecretVault>(relaxed = true)))
        val args = buildJsonObject { put("query", "findSymbol") }
        assertTrue(manager.authorize("github", run.runId, "first", "github_search__github_api", args))
        manager.finish(run.runId, "first", false)
        assertEquals("READ_FAILED", database.toolApprovalDao().observe("${run.runId}:first").first()?.state)
        assertFalse(manager.authorize("github", run.runId, "first", "github_search__github_api", args))
        assertTrue(manager.authorize("github", "read-retry", "fresh", "github_search__github_api", args))
        manager.finish("read-retry", "fresh", true)
        assertTrue(database.toolApprovalDao().attention().first().isEmpty())
        assertTrue(manager.authorize("github", "read-retry", "next", "github_search__github_api", args))
        manager.finish("read-retry", "next", true)
    }

    @Test
    fun `permanent tool grant releases parallel model requests and can be revoked`() = runBlocking {
        database.pendingPromptDao().enqueue(prompt())
        val run = database.agentPersistenceDao().persistAgentTurn(request()).runs.single()
        database.agentRunDao().upsert(run.copy(runId = "other-model"))
        val connection = ToolConnection("c", "Server", "server", "MCP", "https://example.com/mcp", "NONE", null, null)
        database.toolConnectionDao().upsertConnection(connection)
        val trust = dev.chungjungsoo.gptmobile.data.permissions.ToolTrustStore(RuntimeEnvironment.getApplication())
        trust.revoke("c")
        val manager = ToolApprovalManager(database, ToolConnectionRepository(database.toolConnectionDao(), mockk<SecretVault>(relaxed = true)), trust)
        val first = async { manager.authorize("c", run.runId, "one", "write_file", buildJsonObject { put("path", "one.txt") }) }
        val second = async { manager.authorize("c", "other-model", "two", "write_file", buildJsonObject { put("path", "two.txt") }) }
        val waiting = kotlinx.coroutines.withTimeout(10000) { manager.pending.first { it.size == 2 } }
        manager.alwaysAllow(waiting.first().id)
        assertTrue(first.await())
        assertTrue(second.await())
        assertTrue(manager.pending.first().isEmpty())
        assertTrue(manager.authorize("c", "other-model", "three", "write_file", buildJsonObject { put("path", "three.txt") }))
        trust.revoke("c")
        val afterRevoke = async { manager.authorize("c", "other-model", "four", "write_file", buildJsonObject { put("path", "four.txt") }) }
        val pending = kotlinx.coroutines.withTimeout(10000) { manager.pending.first { it.isNotEmpty() }.single() }
        manager.decide(pending.id, false)
        assertFalse(afterRevoke.await())
    }
}
