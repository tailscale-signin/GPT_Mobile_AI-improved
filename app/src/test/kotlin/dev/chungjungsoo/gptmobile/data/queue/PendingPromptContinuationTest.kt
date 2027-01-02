package dev.chungjungsoo.gptmobile.data.queue

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.MultiSearchResearchSelection
import dev.chungjungsoo.gptmobile.data.model.ResearchContinuation
import dev.chungjungsoo.gptmobile.data.model.WebSearchMode
import dev.chungjungsoo.gptmobile.data.model.WebSearchOptions
import dev.chungjungsoo.gptmobile.data.research.ResearchQuestion
import dev.chungjungsoo.gptmobile.data.research.ReviewedResearchPlan
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingPromptContinuationTest {
    @Test fun gatewayRecoveryMovesAheadOfDependentInstructionsWithoutReopeningConsumedWork() = runBlocking {
        val rows = linkedMapOf<String, PendingPrompt>()
        val dao = MemoryDao(rows)
        val handoff = dev.chungjungsoo.gptmobile.data.agent.GatewayHandoffQueueBinding(7, "profile", "https://gateway.invalid/v1", "model", "gateway", "owner", "conversation", 2, "job", "run", 1, 2)
        val payload = PendingPromptPayload(gatewayHandoff = handoff, recovery = handoff.recovery())
        val recovery = PendingPrompt("recovery", 7, dev.chungjungsoo.gptmobile.data.agent.GatewayHandoffQueueBinding.CONTINUATION_TEXT, Json.encodeToString(payload), 0)
        dao.enqueue(PendingPrompt("new-instruction", 7, "Implement the next task", "{}", 0))
        assertTrue(dao.enqueueHandoffRecovery(recovery))
        assertEquals(recovery.id, dao.firstPending(7)?.id)
        rows[recovery.id] = rows.getValue(recovery.id).copy(position = 99, paused = true)
        assertFalse(dao.enqueueHandoffRecovery(recovery, resumePaused = true))
        assertEquals(recovery.id, dao.firstPending(7)?.id)
        assertFalse(rows.getValue(recovery.id).paused)
        rows[recovery.id] = rows.getValue(recovery.id).copy(userMessageId = 10)
        assertFalse(MemoryDao(rows).enqueueHandoffRecovery(recovery, resumePaused = true))
        assertEquals("new-instruction", dao.firstPending(7)?.id)
        assertEquals(10, rows.getValue(recovery.id).userMessageId)
    }

    @Test fun approvedContinuationIsEnqueuedOnceAndItsConsumedFenceSurvivesRecreation() = runBlocking {
        val saved = linkedMapOf<String, PendingPrompt>()
        val prompt = PendingPrompt("approved-commit", 7, "Continue saved work", "original profile and model", 0)
        val first = MemoryDao(saved)
        assertTrue(first.enqueueOnce(prompt))
        assertFalse(first.enqueueOnce(prompt))
        saved[prompt.id] = saved.getValue(prompt.id).copy(userMessageId = 99)
        val restored = MemoryDao(saved)
        assertFalse(restored.enqueueOnce(prompt))
        assertEquals(1, saved.size)
        assertEquals(99, saved.getValue(prompt.id).userMessageId)
    }

    @Test fun repeatedCallbackPreservesTheFirstAcceptedContextAndRejectsAnotherIntent() = runBlocking {
        val saved = linkedMapOf<String, PendingPrompt>()
        val dao = MemoryDao(saved)
        val original = PendingPrompt("approved-commit", 7, "Continue saved work", "original profile and model", 0)
        assertTrue(dao.enqueueOnce(original))
        assertFalse(dao.enqueueOnce(original.copy(payload = "new UI observation")))
        assertEquals(original.payload, saved.getValue(original.id).payload)
        assertTrue(runCatching { dao.enqueueOnce(original.copy(text = "Another task")) }.isFailure)
        assertTrue(runCatching { dao.enqueueOnce(original.copy(chatId = 8)) }.isFailure)
    }

    @Test fun historicalWorkspaceRequiresOneAcceptedPayloadForTheExactMessage() = runBlocking {
        val rows = linkedMapOf<String, PendingPrompt>()
        val dao = MemoryDao(rows)
        val scope = GitHubConversationContext("c", "owner", "repo", "feature", "a".repeat(40), "profile")
        val message = MessageV2(id = 99, chatId = 7, content = "Show PR #41", platformType = null)
        val payload = PendingPromptPayload(profileUids = listOf("profile"), tools = ChatMcpToolConfig(github = scope))
        val row = PendingPrompt("read", 7, message.content, Json.encodeToString(payload), 1, userMessageId = 99)
        rows[row.id] = row
        assertEquals(scope, dao.savedGitHubWorkspace(message))
        assertEquals(null, dao.savedGitHubWorkspace(message.copy(content = "Show PR #42")))
        assertEquals(null, dao.savedGitHubWorkspace(message.copy(chatId = 8)))
        rows["steering"] = row.copy(id = "steering")
        assertEquals(null, dao.savedGitHubWorkspace(message))
        rows.remove("steering")
        rows[row.id] = row.copy(payload = Json.encodeToString(payload.copy(profileUids = listOf("other"))))
        assertEquals(null, dao.savedGitHubWorkspace(message))
    }

    @Test fun queueManagementDeletesOnlyReviewedPendingRowsInTheSameChat() = runBlocking {
        val rows = linkedMapOf<String, PendingPrompt>()
        val dao = MemoryDao(rows)
        dao.enqueue(PendingPrompt("first", 7, "First", "{}", 0))
        dao.enqueue(PendingPrompt("second", 7, "Second", "{}", 0))
        dao.enqueue(PendingPrompt("other", 8, "Other chat", "{}", 0))
        rows["consumed"] = PendingPrompt("consumed", 7, "Sent", "{}", 20, userMessageId = 42)
        val removed = dao.clearSelected(7, listOf("first", "other", "consumed", "missing"))
        assertEquals(listOf("first"), removed.map { it.id })
        assertEquals(setOf("second", "other", "consumed"), rows.keys)
        assertEquals(42, rows.getValue("consumed").userMessageId)
    }

    @Test fun queueReorderingRequiresAdjacentUnconsumedMessagesInTheSameChat() = runBlocking {
        val rows = linkedMapOf<String, PendingPrompt>()
        val dao = MemoryDao(rows)
        for (id in listOf("first", "second", "third")) dao.enqueue(PendingPrompt(id, 7, id, "{}", 0))
        dao.enqueue(PendingPrompt("other", 8, "Other", "{}", 0))
        rows["sent"] = PendingPrompt("sent", 7, "Sent", "{}", 50, userMessageId = 42)
        dao.swap("first", "third")
        dao.swap("first", "other")
        dao.swap("first", "sent")
        assertEquals("first", dao.firstPending(7)?.id)
        dao.swap("first", "second")
        assertEquals("second", dao.firstPending(7)?.id)
        dao.swap("first", "second")
        assertEquals("second", dao.firstPending(7)?.id)
        dao.swap("second", "first")
        assertEquals("first", dao.firstPending(7)?.id)
        assertEquals(42, rows.getValue("sent").userMessageId)
    }

    @Test fun bulkPauseOnlyChangesSelectedPendingRowsInTheSameChat() = runBlocking {
        val rows = linkedMapOf<String, PendingPrompt>()
        val dao = MemoryDao(rows)
        dao.enqueue(PendingPrompt("first", 7, "First", "{}", 0))
        dao.enqueue(PendingPrompt("second", 7, "Second", "{}", 0))
        dao.enqueue(PendingPrompt("other", 8, "Other", "{}", 0))
        rows["sent"] = PendingPrompt("sent", 7, "Sent", "{}", 20, userMessageId = 42)
        assertEquals(listOf("first"), dao.setSelectedPaused(7, listOf("first", "first", "other", "sent"), true).map { it.id })
        assertTrue(rows.getValue("first").paused)
        assertFalse(rows.getValue("second").paused)
        assertFalse(rows.getValue("other").paused)
        assertEquals(listOf("first"), dao.setSelectedPaused(7, listOf("first"), false).map { it.id })
        assertFalse(rows.getValue("first").paused)
    }

    @Test fun movingToEdgePreservesOtherChatsAndStopsAtRecoveryBarriers() = runBlocking {
        val rows = linkedMapOf<String, PendingPrompt>()
        val dao = MemoryDao(rows)
        dao.enqueue(PendingPrompt("first", 7, "First", "{}", 0))
        dao.enqueue(PendingPrompt("other", 8, "Other", "{}", 0))
        dao.enqueue(PendingPrompt("barrier", 7, "Recovery", "invalid", 0))
        dao.enqueue(PendingPrompt("second", 7, "Second", "{}", 0))
        dao.enqueue(PendingPrompt("third", 7, "Third", "{}", 0))
        dao.moveToEdge("third", true)
        assertEquals(listOf("first", "barrier", "third", "second"), dao.forChat(7).map { it.id })
        assertEquals(2L, rows.getValue("other").position)
        dao.moveToEdge("third", false)
        assertEquals(listOf("first", "barrier", "second", "third"), dao.forChat(7).map { it.id })
        dao.moveToEdge("barrier", true)
        assertEquals(listOf("first", "barrier", "second", "third"), dao.forChat(7).map { it.id })
    }

    @Test fun queueReorderingProtectsRecoveryAndMalformedPayloads() {
        val prompt = PendingPrompt("a", 7, "Message", "{}", 1)
        assertTrue(QueueManagementPolicy.canMove(prompt))
        assertFalse(QueueManagementPolicy.canMove(prompt.copy(userMessageId = 1)))
        assertFalse(QueueManagementPolicy.canMove(prompt.copy(payload = "invalid")))
        val handoff = dev.chungjungsoo.gptmobile.data.agent.GatewayHandoffQueueBinding(7, "profile", "https://gateway.invalid/v1", "model", "gateway", "owner", "conversation", 2, "job", "run", 1, 2)
        val recovery = PendingPromptPayload(gatewayHandoff = handoff, recovery = handoff.recovery())
        assertFalse(QueueManagementPolicy.canMove(prompt.copy(payload = Json.encodeToString(recovery))))
        assertFalse(QueueManagementPolicy.canEdit(prompt.copy(payload = Json.encodeToString(recovery))))
        assertFalse(QueueManagementPolicy.canEdit(prompt.copy(payload = "invalid")))
        assertFalse(QueueManagementPolicy.adjacent(listOf(prompt), "a", "missing"))
    }

    @Test fun reviewedOrLinkedResearchCanMovePauseAndCancelButCannotChangeItsBrief() = runBlocking {
        val brief = "Compare battery lifetimes"
        val plan = ReviewedResearchPlan.approve(brief, listOf(ResearchQuestion("Q1", brief)), "Full report")
        val link = ResearchContinuation("report", 8, "8:42", plan.questionDigest)
        for (effort in IntelligenceEffort.entries.take(6)) {
            val selection = MultiSearchResearchSelection().withEffortPreset(effort)
            val plain = ChatMcpToolConfig(research = selection)
            val linked = plain.copy(research = selection.copy(continuation = link))
            val dao = MemoryDao(linkedMapOf())
            fun row(id: String, tools: ChatMcpToolConfig) =
                PendingPrompt(id, 7, brief, Json.encodeToString(PendingPromptPayload(tools = tools)), 0)

            dao.enqueue(row("plain", plain))
            val editable = requireNotNull(dao.get("plain"))
            assertTrue(QueueManagementPolicy.canEdit(editable))
            dao.edit("plain", "Revised")
            assertEquals(editable.copy(text = "Revised"), dao.get("plain"))

            for (tools in listOf(plain.copy(reviewedResearchPlan = plan), linked, linked.copy(reviewedResearchPlan = plan))) {
                dao.enqueue(row("bound", tools))
                val original = requireNotNull(dao.get("bound"))
                assertFalse(QueueManagementPolicy.canEdit(original))
                assertTrue(QueueManagementPolicy.canMove(original))
                assertFalse(dao.saveEdit(original, "Changed", editable.payload))
                dao.edit(original.id, "Changed")
                assertEquals(original, dao.get(original.id))
                dao.moveToEdge(original.id, first = true)
                assertEquals(original.id, dao.firstPending(7)?.id)
                dao.pause(original.id, true)
                assertTrue(requireNotNull(dao.get(original.id)).paused)
                dao.pause(original.id, false)
                val removed = requireNotNull(dao.delete(original.id))
                assertEquals(original.copy(position = removed.position), removed)
                assertEquals("plain", dao.firstPending(7)?.id)
            }
        }
    }

    @Test fun failedDispatchCannotPauseAnEditedReorderedOrRemovedQuestion() = runBlocking {
        val rows = linkedMapOf<String, PendingPrompt>()
        val dao = MemoryDao(rows)
        dao.enqueue(PendingPrompt("a", 7, "First", "{}", 0))
        dao.enqueue(PendingPrompt("b", 7, "Second", "{}", 0))
        val first = requireNotNull(dao.firstPending(7))
        assertTrue(dao.saveEdit(first, "Revised", first.payload))
        assertFalse(dao.pauseIfCurrentHead(first))
        val revised = requireNotNull(dao.firstPending(7))
        dao.swap("a", "b")
        assertFalse(dao.pauseIfCurrentHead(revised))
        val second = requireNotNull(dao.firstPending(7))
        assertEquals(second, dao.delete(second.id))
        assertFalse(dao.pauseIfCurrentHead(second))
        val remaining = requireNotNull(dao.firstPending(7))
        assertEquals(revised.copy(position = 2), remaining)
        assertTrue(dao.pauseIfCurrentHead(remaining))
        assertTrue(rows.getValue("a").paused)
    }

    @Test fun editorPreservesMovesAndPausesButCannotOverwriteAnotherEditOrStartedTurn() = runBlocking {
        val rows = linkedMapOf<String, PendingPrompt>()
        val dao = MemoryDao(rows)
        dao.enqueue(PendingPrompt("a", 7, "First", "{}", 0))
        dao.enqueue(PendingPrompt("b", 7, "Second", "{}", 0))
        val original = rows.getValue("b")
        dao.moveToEdge("b", true)
        dao.pause("b", true)
        assertFalse(dao.saveEdit(original.copy(chatId = 8), "Wrong chat", original.payload))
        assertTrue(dao.saveEdit(original, "New first", original.payload))
        assertFalse(dao.saveEdit(original, "Stale", original.payload))
        val edited = original.copy(text = "New first", position = 1, paused = true)
        assertEquals(edited, dao.firstPending(7))
        rows["b"] = edited.copy(paused = false, userMessageId = 42)
        assertFalse(dao.saveEdit(edited, "Too late", edited.payload))
        assertEquals(null, dao.delete("b"))
        assertEquals(42, rows.getValue("b").userMessageId)
        assertEquals("a", dao.firstPending(7)?.id)
    }

    @Test fun deadlinePreventsLateEditRemovalAndMovement() = runBlocking {
        val rows = linkedMapOf<String, PendingPrompt>()
        val dao = MemoryDao(rows)
        dao.enqueue(PendingPrompt("locked", 7, "Original", "{}", 0))
        dao.enqueue(PendingPrompt("other", 7, "Second", "{}", 0))
        val locked = rows.getValue("locked")
        try {
            FollowUpProgressStore.update(locked, FollowUpPhase.COUNTDOWN, 0L)
            assertFalse(dao.saveEdit(locked, "Too late", locked.payload))
            assertEquals(null, dao.delete(locked.id))
            dao.swap(locked.id, "other")
            dao.moveToEdge("other", true)
            assertEquals(locked, dao.firstPending(7))
        } finally {
            FollowUpProgressStore.finish(locked.id)
        }
    }

    @Test fun aFollowUpBehindQueuedQuestionsIsBoundToItsOwnRunAndTransfersExactlyOnce() = runBlocking {
        val rows = linkedMapOf<String, PendingPrompt>()
        val dao = MemoryDao(rows)
        val payload = PendingPromptPayload(profileUids = listOf("profile"), models = mapOf("profile" to "model"))
        val question = PendingPrompt("first", 7, "Ask later", Json.encodeToString(payload), 0)
        dao.enqueue(question)
        dao.enqueue(question.copy(id = "previous", payload = Json.encodeToString(payload.copy(followUpRunId = "old"))))
        assertEquals(null, dao.firstFollowUp(7, "live"))
        assertEquals(null, dao.consumeFollowUp(7, 22, "live", "profile", "model", 200))
        val addition = question.copy(id = "extra", text = "Add a table", payload = Json.encodeToString(payload.copy(followUpRunId = "live")))
        dao.enqueue(addition)
        val current = requireNotNull(dao.firstFollowUp(7, "live"))
        assertEquals("extra", current.id)
        assertFalse(dao.canAcceptFollowUp(current, 22, "other", "profile", "model", 200, ChatMcpToolConfig()))
        assertFalse(dao.canAcceptFollowUp(current, 22, "live", "profile", "different", 200, ChatMcpToolConfig()))
        assertFalse(dao.canAcceptFollowUp(current, 22, "live", "profile", "model", 1, ChatMcpToolConfig()))
        assertFalse(dao.acceptPreparedFollowUp(current.copy(text = "Stale"), 22, "live", "profile", "model", 200, ChatMcpToolConfig()))
        assertTrue(dao.acceptPreparedFollowUp(current, 22, "live", "profile", "model", 200, ChatMcpToolConfig()))
        assertFalse(dao.acceptPreparedFollowUp(current, 22, "live", "profile", "model", 200, ChatMcpToolConfig()))
        assertEquals(22, rows.getValue("extra").userMessageId)
        assertEquals(listOf("first", "previous"), dao.pendingForChat(7).map { it.id })
        assertEquals(listOf("\n\nFollow-up from user:\nAdd a table"), dao.additions)
    }

    @Test fun pauseResumeAndRedeliveryPreserveSeparateQuestionsAndFollowUpOrderAtEveryEffort() = runBlocking {
        val github = GitHubConversationContext("c", "owner", "repo", "feature", "a".repeat(40), "profile")
        for (effort in IntelligenceEffort.entries.take(6)) {
            val plain = ChatMcpToolConfig(intelligenceEffort = effort)
            val configurations = listOf(
                plain,
                plain.copy(github = github),
                plain.copy(webSearch = WebSearchOptions(mode = WebSearchMode.SEARCH, query = "store hours")),
                plain.copy(research = MultiSearchResearchSelection().withEffortPreset(effort))
            )
            for (tools in configurations) {
                val dao = MemoryDao(linkedMapOf())
                val payload = PendingPromptPayload(profileUids = listOf("profile"), models = mapOf("profile" to "model"), tools = tools)
                fun row(id: String, target: String? = null) =
                    PendingPrompt(id, 7, id, Json.encodeToString(payload.copy(followUpRunId = target)), 0)
                dao.enqueue(row("later"))
                dao.enqueue(row("first", "live").copy(paused = true))
                dao.enqueue(row("older", "retired"))
                dao.enqueue(row("second", "live"))
                val second = requireNotNull(dao.get("second"))
                suspend fun transfer(prompt: PendingPrompt) = dao.acceptPreparedFollowUp(prompt, 22, "live", "profile", "model", 200, tools)
                assertFalse(transfer(second))
                assertFalse(transfer(requireNotNull(dao.get("first"))))
                dao.pause("first", false)
                val first = requireNotNull(dao.get("first"))
                assertTrue(transfer(first))
                assertFalse(transfer(first))
                assertTrue(transfer(second))
                assertFalse(transfer(second))
                assertEquals(listOf("first", "second"), dao.additions.map { it.substringAfterLast('\n') })
                assertEquals(listOf("later", "older"), dao.pendingForChat(7).map { it.id })
                assertTrue(dao.forChat(7).all { it.details().tools.intelligenceEffort == effort })
            }
        }
    }

    @Test fun aSavedReportContinuationRequiresItsOwnTurnEvenWhenTheSettingsMatch() = runBlocking {
        val link = ResearchContinuation("report", 8, "8:42", "a".repeat(64))
        val tools = ChatMcpToolConfig(research = MultiSearchResearchSelection().copy(continuation = link))
        val payload = PendingPromptPayload(profileUids = listOf("profile"), tools = tools, followUpRunId = "live")
        val dao = MemoryDao(linkedMapOf())
        dao.enqueue(PendingPrompt("report", 7, "Continue the report", Json.encodeToString(payload), 1))
        assertEquals(null, dao.consumeFollowUp(7, 22, "live", "profile", "model", 200, tools))
        assertEquals("report", dao.pendingForChat(7).single().id)
    }

    @Test fun plainAdditionKeepsActiveSearchRestrictionsButCannotChangeThem() = runBlocking {
        val dao = MemoryDao(linkedMapOf())
        val active = ChatMcpToolConfig(webSearch = WebSearchOptions(mode = WebSearchMode.SEARCH, query = "library hours"))
        val payload = PendingPromptPayload(profileUids = listOf("profile"), followUpRunId = "live")
        fun addition(tools: ChatMcpToolConfig) =
            PendingPrompt("extra", 7, "Include weekends", Json.encodeToString(payload.copy(tools = tools)), 1)
        suspend fun allowed(tools: ChatMcpToolConfig) =
            dao.canAcceptFollowUp(addition(tools), 22, "live", "profile", "model", 200, active)
        assertTrue(allowed(ChatMcpToolConfig()))
        assertTrue(allowed(active))
        assertFalse(allowed(ChatMcpToolConfig(webSearch = WebSearchOptions(mode = WebSearchMode.OFF))))
        assertFalse(allowed(ChatMcpToolConfig(webLinks = listOf("https://example.org"))))
        assertFalse(allowed(ChatMcpToolConfig(allToolsDisabled = true)))
        assertFalse(allowed(ChatMcpToolConfig(maxToolCalls = 100)))
    }

    @Test fun reviewedAdditionPreservesQuestionsWithoutReplacingTheActiveResearchScope() = runBlocking {
        val original = ReviewedResearchPlan.approve("Compare prices", listOf(ResearchQuestion("Q1", "Which stores have public prices?")), "Full report")
        val addition = "Include Canadian prices"
        val question = "Which stores list prices in Canadian dollars?"
        val plan = ReviewedResearchPlan.approve(addition, listOf(ResearchQuestion("Q1", question)), "Comparison table")
        for (effort in IntelligenceEffort.entries.take(6)) {
            val dao = MemoryDao(linkedMapOf())
            val selection = MultiSearchResearchSelection().withEffortPreset(effort)
            val tools = ChatMcpToolConfig(research = selection, intelligenceEffort = effort, reviewedResearchPlan = original)
            val payload = PendingPromptPayload(profileUids = listOf("profile"), followUpRunId = "live", tools = tools.copy(reviewedResearchPlan = plan))
            dao.enqueue(PendingPrompt("extra", 7, addition, Json.encodeToString(payload), 1))
            val pending = requireNotNull(dao.firstFollowUp(7, "live"))
            suspend fun allowed(row: PendingPrompt, config: ChatMcpToolConfig = tools, limit: Int = 3000) =
                dao.canAcceptFollowUp(row, 22, "live", "profile", "model", limit, config)
            assertFalse(allowed(pending.copy(text = "Different goal")))
            assertFalse(allowed(pending, limit = addition.length))
            assertFalse(allowed(pending, tools.copy(research = selection.copy(depth = selection.depth + 1))))
            assertTrue(dao.acceptPreparedFollowUp(pending, 22, "live", "profile", "model", 3000, tools))
            val saved = dao.additions.single()
            assertTrue(saved.contains(addition) && saved.contains(question) && saved.contains("Comparison table"))
            assertTrue(saved.endsWith(pending.followUpText()))
        }
    }

    @Test fun queueDoesNotJoinAnAnswerAfterRestorationOrWhenThePayloadCannotBeRead() {
        val row = PendingPrompt("id", 7, "Next", "{}", 1)
        assertFalse(row.targetsRun("live"))
        assertFalse(row.copy(payload = "malformed").targetsRun("live"))
        val targeted = row.copy(payload = Json.encodeToString(PendingPromptPayload(followUpRunId = "live")))
        assertTrue(targeted.targetsRun("live"))
        assertFalse(targeted.targetsRun("other"))
        assertFalse(targeted.copy(userMessageId = 88).targetsRun("live"))
    }

    private class MemoryDao(private val rows: MutableMap<String, PendingPrompt>) : PendingPromptDao {
        override suspend fun insert(prompt: PendingPrompt) {
            check(rows.putIfAbsent(prompt.id, prompt) == null)
        }
        override suspend fun get(id: String) = rows[id]
        override suspend fun nextPosition() = (rows.values.maxOfOrNull { it.position } ?: 0L) + 1
        override suspend fun firstPendingPosition(chatId: Int) = rows.values.filter { it.chatId == chatId && it.userMessageId == null }.minOfOrNull { it.position } ?: 0L
        override suspend fun acceptedForMessage(chatId: Int, messageId: Int) = rows.values.filter { it.chatId == chatId && it.userMessageId == messageId }.take(2)
        override suspend fun forChat(chatId: Int) = rows.values.filter { it.chatId == chatId }
            .sortedWith(compareBy<PendingPrompt> { it.position }.thenBy { it.id })
        override suspend fun pendingForChat(chatId: Int) = forChat(chatId).filter { it.userMessageId == null }
        override fun observePending(): Flow<List<PendingPrompt>> = flowOf(rows.values.filter { it.userMessageId == null })
        override suspend fun deleteUnconsumed(id: String) {
            if (rows[id]?.userMessageId == null) rows.remove(id)
        }
        override suspend fun deleteRecipePrompts(prefix: String) {
            error("Not used")
        }
        override suspend fun replaceUnconsumed(id: String, expectedText: String, expectedPayload: String, text: String, payload: String): Int {
            val row = rows[id] ?: return 0
            if (row.userMessageId != null || row.text != expectedText || row.payload != expectedPayload) return 0
            rows[id] = row.copy(text = text, payload = payload)
            return 1
        }
        override suspend fun pauseUnconsumed(id: String, paused: Boolean) {
            rows[id]?.takeIf { it.userMessageId == null }?.let { rows[id] = it.copy(paused = paused) }
        }
        override suspend fun reposition(id: String, position: Long) {
            rows[id]?.takeIf { it.userMessageId == null }?.let { rows[id] = it.copy(position = position) }
        }
        override suspend fun firstPending(chatId: Int): PendingPrompt? = rows.values.filter { it.chatId == chatId && it.userMessageId == null }.minWithOrNull(compareBy<PendingPrompt> { it.position }.thenBy { it.id })
        val additions = mutableListOf<String>()
        override suspend fun activeRunCount(chatId: Int): Int = if (chatId == 7) 1 else 0
        override suspend fun isRunningTurn(runId: String, chatId: Int, messageId: Int, profileUid: String, model: String): Int =
            if (runId == "live" && chatId == 7 && messageId == 22 && profileUid == "profile" && model == "model") 1 else 0
        override suspend fun appendFollowUp(messageId: Int, chatId: Int, suffix: String): Int {
            additions += suffix
            return 1
        }
        override suspend fun markFollowUpConsumed(id: String, messageId: Int): Int {
            val row = rows.getValue(id)
            if (row.userMessageId != null) return 0
            rows[id] = row.copy(userMessageId = messageId)
            return 1
        }
    }
}
