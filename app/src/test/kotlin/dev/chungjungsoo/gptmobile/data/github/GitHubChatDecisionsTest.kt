package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubChatDecisionsTest {
    @Test fun savingAnswerDismissesThePromptBeforeTheOriginalTaskConsumesIt() = runBlocking {
        val directory = kotlin.io.path.createTempDirectory("github-choice-presentation").toFile()
        try {
            val decisions = GitHubChatDecisions(GitHubRepositoryStateStore(directory))
            decisions.request(question(persistent = true), waitForAnswer = false)
            assertTrue(decisions.decisions.value.single().requiresAnswer)
            assertTrue(decisions.respond("choice", 1, "workspace", 0).accepted)
            val saved = decisions.decisions.value.single()
            assertFalse(saved.requiresAnswer)
            assertTrue(saved.awaitingDelivery)
            assertFalse(saved.delivered)
            val restored = GitHubChatDecisions(GitHubRepositoryStateStore(directory))
            restored.load()
            assertTrue(restored.decisions.value.single().awaitingDelivery)
            restored.delivered("choice")
            assertFalse(restored.decisions.value.single().awaitingDelivery)
            assertFalse(restored.decisions.value.single().requiresAnswer)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun parkedQuestionAndDuplicateAnswerSurviveRestartWithoutAWaitingWorker() = runBlocking {
        val directory = kotlin.io.path.createTempDirectory("parked-github-choice").toFile()
        try {
            val first = GitHubChatDecisions(GitHubRepositoryStateStore(directory))
            val offered = first.request(question(persistent = true).copy(expectedHeadSha = "a".repeat(40)), waitForAnswer = false)
            assertTrue(first.waiting.value.isEmpty())
            val restored = GitHubChatDecisions(GitHubRepositoryStateStore(directory))
            restored.load()
            assertEquals(offered.id, restored.decisions.value.single().id)
            assertTrue(restored.respond(offered.id, 1, "workspace", 1).accepted)
            assertFalse(restored.respond(offered.id, 1, "workspace", 0).accepted)
            assertTrue(runCatching { restored.request(question(persistent = true).copy(expectedHeadSha = "b".repeat(40)), waitForAnswer = false) }.isFailure)
            val replay = restored.request(question(persistent = true).copy(expectedHeadSha = "a".repeat(40)), waitForAnswer = false)
            assertEquals("Spacious", replay.answer)
            assertEquals(1, replay.selectedOption)
            assertEquals("a".repeat(40), replay.expectedHeadSha)
            val newRevision = restored.request(question(id = "choice-new-head", persistent = true).copy(expectedHeadSha = "b".repeat(40)), waitForAnswer = false)
            assertTrue(newRevision.requiresAnswer)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun decisionPreferenceDoesNotFollowAnotherConversationOrWorkspace() {
        val workspace = GitHubConversationContext("github", "owner", "repo", "feature", "a".repeat(40), "profile")
        val preference = GitHubDecisionPreference("original", GitHubChatDecisions.workspaceKey(workspace), GitHubDecisionMode.AUTO_APPROVE)
        val features = AppFeatureSettings(conversationGitHub = mapOf(1 to workspace), conversationIdentities = mapOf(1 to "original"), githubDecisionPreferences = mapOf(1 to preference))
        assertEquals(GitHubDecisionMode.AUTO_APPROVE, features.githubDecisionMode(1, workspace))
        assertEquals(GitHubDecisionMode.ASK, features.githubDecisionMode(2, workspace))
        assertEquals(GitHubDecisionMode.ASK, features.githubDecisionMode(1, workspace.copy(ref = "another")))
        assertEquals(GitHubDecisionMode.ASK, features.copy(conversationIdentities = mapOf(1 to "restored")).githubDecisionMode(1, workspace))
    }

    @Test fun optedInSuggestionIsSavedBeforeDeliveryAndDoesNotAskAgain() = runBlocking {
        val directory = kotlin.io.path.createTempDirectory("github-suggested-choice").toFile()
        try {
            val proposal = question(persistent = true)
            val store = GitHubChatDecisions(GitHubRepositoryStateStore(directory))
            val answer = store.request(proposal, useSuggestion = true) { error("No prompt should be posted for the suggested option") }
            assertEquals("Compact", answer.answer)
            assertTrue(answer.automatic)
            assertTrue(store.waiting.value.isEmpty())
            store.delivered(answer.id)
            val restored = GitHubChatDecisions(GitHubRepositoryStateStore(directory))
            val replay = restored.request(proposal)
            assertEquals("Compact", replay.answer)
            assertTrue(replay.delivered && replay.automatic)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun suggestionModeStillWaitsWhenNoOptionIsRecommended() = runBlocking {
        val store = GitHubChatDecisions(GitHubRepositoryStateStore())
        val request = async { store.request(question().copy(recommended = null), useSuggestion = true) }
        store.waiting.first { "choice" in it }
        assertFalse(request.isCompleted)
        assertTrue(store.respond("choice", 1, "workspace", 1).accepted)
        val chosen = request.await()
        assertEquals("Spacious", chosen.answer)
        assertFalse(chosen.automatic)
    }

    @Test fun restoreClearsSavedQuestionsBeforeTheyCanAttachToImportedChatIds() = runBlocking {
        val directory = kotlin.io.path.createTempDirectory("github-decision-restore").toFile()
        try {
            val store = GitHubChatDecisions(GitHubRepositoryStateStore(directory))
            val request = async { store.request(question(persistent = true)) }
            store.waiting.first { it.isNotEmpty() }
            request.cancelAndJoin()
            val restored = GitHubChatDecisions(GitHubRepositoryStateStore(directory))
            assertEquals(listOf("choice"), restored.resetAfterRestore())
            val reopened = GitHubChatDecisions(GitHubRepositoryStateStore(directory))
            reopened.load()
            assertTrue(reopened.decisions.value.isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun archivedChoicesRemainBoundAndInspectableBeyondLiveRetentionAfterRestart() = runBlocking {
        val directory = kotlin.io.path.createTempDirectory("github-choice-archive").toFile()
        try {
            val first = GitHubChatDecisions(GitHubRepositoryStateStore(directory))
            val offered = (0..GitHubChatDecisions.MAX_HISTORY + 12).map { index ->
                question("choice-$index", persistent = true).copy(sourceMessageId = index + 10, conversationIdentity = "original", expectedHeadSha = if (index % 2 == 0) "a".repeat(40) else "b".repeat(40))
            }
            offered.forEach { choice ->
                first.request(choice, waitForAnswer = false)
                assertTrue(first.respond(choice.id, 1, "workspace", option = 1).accepted)
                first.delivered(choice.id)
            }
            assertFalse(first.decisions.value.any { it.id == offered.first().id })
            val restored = GitHubChatDecisions(GitHubRepositoryStateStore(directory))
            restored.loadHistory(1, "workspace", "original", setOf(10, 11))
            assertEquals(listOf("choice-0", "choice-1"), restored.history.value.map { it.id })
            assertEquals(listOf("a".repeat(40), "b".repeat(40)), restored.history.value.map { it.expectedHeadSha })
            assertTrue(restored.history.value.all { it.answer == "Spacious" && it.options == offered.first().options && it.delivered })
            assertTrue(restored.waiting.value.isEmpty())
            val replay = restored.request(offered.first(), waitForAnswer = false)
            assertEquals("Spacious", replay.answer)
            assertTrue(replay.delivered)
            restored.loadHistory(1, "workspace", "replacement", setOf(10))
            assertTrue(restored.history.value.isEmpty())
            restored.loadHistory(1, "different-workspace", "original", setOf(10))
            assertTrue(restored.history.value.isEmpty())
            restored.deleteChat(1)
            val deleted = GitHubChatDecisions(GitHubRepositoryStateStore(directory))
            deleted.loadHistory(1, "workspace", "original", setOf(10))
            assertTrue(deleted.history.value.isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun stoppingAfterSavingPreservesTheOriginalAnswerAndTimestamp() = runBlocking {
        val decisions = GitHubChatDecisions(GitHubRepositoryStateStore())
        decisions.request(question(), waitForAnswer = false)
        decisions.respond("choice", 1, "workspace", 1)
        val saved = decisions.decisions.value.single()
        decisions.dismiss("choice", 1)
        decisions.loadHistory(1, "workspace", "", setOf(2))
        val stopped = decisions.history.value.single()
        assertTrue(stopped.cancelled)
        assertEquals(saved.answer, stopped.answer)
        assertEquals(saved.answeredAtMillis, stopped.answeredAtMillis)
        assertEquals(1, stopped.selectedOption)
        assertFalse(stopped.awaitingDelivery)
    }

    @Test fun receiptArchiveRespectsTemporaryPrivacyAndRestoreCleanup() = runBlocking {
        val directory = kotlin.io.path.createTempDirectory("github-choice-privacy").toFile()
        try {
            val decisions = GitHubChatDecisions(GitHubRepositoryStateStore(directory))
            decisions.request(question(persistent = true), waitForAnswer = false)
            decisions.respond("choice", 1, "workspace", customAnswer = "My saved answer")
            decisions.delivered("choice")
            decisions.setPersistent(1, false)
            decisions.loadHistory(1, "workspace", "", setOf(2))
            assertEquals("My saved answer", decisions.history.value.single().answer)
            val reopened = GitHubChatDecisions(GitHubRepositoryStateStore(directory))
            reopened.loadHistory(1, "workspace", "", setOf(2))
            assertTrue(reopened.history.value.isEmpty())
            decisions.setPersistent(1, true)
            val persisted = GitHubChatDecisions(GitHubRepositoryStateStore(directory))
            persisted.loadHistory(1, "workspace", "", setOf(2))
            assertEquals("My saved answer", persisted.history.value.single().answer)
            persisted.resetAfterRestore()
            val reset = GitHubChatDecisions(GitHubRepositoryStateStore(directory))
            reset.loadHistory(1, "workspace", "", setOf(2))
            assertTrue(reset.history.value.isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun question(id: String = "choice", persistent: Boolean = false) = GitHubChatDecision(id, 1, 2, "primary", "workspace", "Which layout?", "Choose before changing the screen.", listOf(GitHubDecisionOption("Compact", "Fits small displays"), GitHubDecisionOption("Spacious", "More room for details")), 0, persistent)

    @Test fun requestWaitsForOneValidatedChoiceAndNeverUsesItsRecommendationAutomatically() = runBlocking {
        val store = GitHubChatDecisions(GitHubRepositoryStateStore())
        var offered = 0
        val request = async { store.request(question()) { offered++ } }
        store.waiting.first { "choice" in it }
        assertFalse(request.isCompleted)
        assertFalse(store.respond("choice", 2, "workspace", 0).accepted)
        assertFalse(store.respond("choice", 1, "another-workspace", 0).accepted)
        assertTrue(runCatching { store.respond("choice", 1, "workspace", 7) }.isFailure)
        assertFalse(request.isCompleted)
        assertTrue(store.respond("choice", 1, "workspace", 1).accepted)
        assertEquals("Spacious", request.await().answer)
        assertFalse(store.respond("choice", 1, "workspace", 0).accepted)
        assertEquals("Spacious", store.request(question()) { error("Do not ask again") }.answer)
        assertEquals(1, offered)
        assertTrue(store.waiting.value.isEmpty())
    }

    @Test fun interruptionRetainsQuestionAndSavedCustomAnswerAcrossRecreation() = runBlocking {
        val directory = kotlin.io.path.createTempDirectory("github-decisions").toFile()
        try {
            val original = GitHubChatDecisions(GitHubRepositoryStateStore(directory))
            val request = async { original.request(question(persistent = true)) }
            original.waiting.first { it.isNotEmpty() }
            request.cancelAndJoin()
            assertTrue(original.waiting.value.isEmpty())
            val restored = GitHubChatDecisions(GitHubRepositoryStateStore(directory))
            restored.load()
            assertEquals(null, restored.decisions.value.single().answer)
            val response = restored.respond("choice", 1, "workspace", customAnswer = "Use a compact list with expandable details")
            assertTrue(response.accepted)
            assertFalse(response.waiting)
            val resumed = GitHubChatDecisions(GitHubRepositoryStateStore(directory))
            assertEquals("Use a compact list with expandable details", resumed.request(question(persistent = true)) { error("Already answered") }.answer)
            resumed.delivered("choice")
            assertTrue(resumed.decisions.value.single().delivered)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun temporaryChatQuestionsNeverReachPersistentStorage() = runBlocking {
        val directory = kotlin.io.path.createTempDirectory("github-temporary-decisions").toFile()
        try {
            val store = GitHubChatDecisions(GitHubRepositoryStateStore(directory))
            val request = async { store.request(question()) }
            store.waiting.first { it.isNotEmpty() }
            request.cancelAndJoin()
            val restored = GitHubChatDecisions(GitHubRepositoryStateStore(directory))
            restored.load()
            assertTrue(restored.decisions.value.isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun switchingToTemporaryRemovesSavedQuestionsAndDeletionCancelsWaiters() = runBlocking {
        val directory = kotlin.io.path.createTempDirectory("github-decision-privacy").toFile()
        try {
            val store = GitHubChatDecisions(GitHubRepositoryStateStore(directory))
            val request = async { store.request(question(persistent = true)) }
            store.waiting.first { it.isNotEmpty() }
            store.setPersistent(1, false)
            val restored = GitHubChatDecisions(GitHubRepositoryStateStore(directory))
            restored.load()
            assertTrue(restored.decisions.value.isEmpty())
            assertEquals(listOf("choice"), store.deleteChat(1))
            request.join()
            assertTrue(request.isCancelled)
            assertTrue(store.decisions.value.isEmpty())
            assertTrue(store.waiting.value.isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun stoppingAQuestionReturnsExplicitCancellationInsteadOfSelectingAnOption() = runBlocking {
        val store = GitHubChatDecisions(GitHubRepositoryStateStore())
        val request = async { store.request(question()) }
        store.waiting.first { it.isNotEmpty() }
        store.dismiss("choice", 1)
        val response = request.await()
        assertTrue(response.cancelled)
        assertTrue(response.answer!!.startsWith("Stop"))
    }

    @Test fun questionAndAnswerBoundsRejectMalformedOrAmbiguousInput() = runBlocking {
        assertTrue(runCatching { question().copy(question = " ") }.isFailure)
        assertTrue(runCatching { question().copy(options = listOf(GitHubDecisionOption("Same"), GitHubDecisionOption("Same"))) }.isFailure)
        assertTrue(runCatching { question().copy(recommended = 2) }.isFailure)
        val store = GitHubChatDecisions(GitHubRepositoryStateStore())
        val request = async { store.request(question()) }
        store.waiting.first { it.isNotEmpty() }
        assertTrue(runCatching { store.respond("choice", 1, "workspace", 0, "both") }.isFailure)
        assertTrue(runCatching { store.respond("choice", 1, "workspace", customAnswer = " ") }.isFailure)
        assertTrue(runCatching { store.respond("choice", 1, "workspace", customAnswer = "a".repeat(2001)) }.isFailure)
        request.cancelAndJoin()
    }
}
