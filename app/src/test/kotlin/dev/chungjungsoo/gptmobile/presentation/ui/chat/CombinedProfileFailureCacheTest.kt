package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.ProviderWaitDeadline
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CombinedProfileFailureCacheTest {
    private val partial = MessageV2(id = 2, chatId = 1, linkedMessageId = 1, platformType = "p", currentRunId = "p-run", content = "Portugal became an independent kingdom during the twelfth century.")
    private val failed = AgentRun("p-run", 1, 1, 2, "p", "FREE", "model", "FAILED", terminalError = "The response is incomplete")
    private val sibling = MessageV2(id = 3, chatId = 1, linkedMessageId = 1, platformType = "q", currentRunId = "q-run", content = "Still writing")
    private val streaming = AgentRun("q-run", 1, 1, 3, "q", "FREE", "model", "RUNNING")

    @Test fun baselineQuestionKeepsItsTaskActionWithoutOfferingProviderRemoval() {
        val classified = dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord(
            "REVIEW_INPUT_REQUIRED",
            false,
            dispatched = false,
            phase = "review_comparison",
            recoveryActions = listOf("SELECT_REVIEW_BASELINE")
        )
        val notice = dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(
            dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE,
            profileFailure = classified
        )
        val message = partial.copy(content = "Choose a baseline commit or tag to review main.", timeline = listOf(notice))
        val run = failed.copy(status = AgentRunStatus.BLOCKED, terminalError = message.content)
        assertTrue(combinedProfileFailures(1, "Review main", listOf(message), mapOf(run.runId to run), emptyMap(), emptyMap()).isEmpty())
        assertEquals("Choose a baseline commit or tag to review main.", message.content)
        assertEquals(listOf("SELECT_REVIEW_BASELINE"), classified.recoveryActions)
    }

    @Test fun taskAcceptanceGapsDoNotOfferProviderRetriesOrRemoval() {
        for (code in listOf("GITHUB_TASK_INCOMPLETE", "GITHUB_EVIDENCE_REQUIRED")) {
            val taskRun = failed.copy(status = AgentRunStatus.PARTIAL, terminalError = "$code: Required receipt missing")
            val classified = dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord.classify(taskRun.terminalError.orEmpty())
            for (legacy in listOf(false, true)) {
                val notice = dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(
                    dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE,
                    profileFailure = classified.takeIf { legacy },
                    taskVerificationFailure = dev.chungjungsoo.gptmobile.data.agent.TaskVerificationFailure.from(classified).takeUnless { legacy }
                )
                val failures = combinedProfileFailures(1, "Check the repository", listOf(partial.copy(timeline = listOf(notice))), mapOf(taskRun.runId to taskRun), emptyMap(), emptyMap())
                assertTrue(failures.isEmpty())
            }
        }
    }

    @Test fun streamingSiblingDoesNotReassessTheUnchangedLongAnswer() {
        val cache = CombinedProfileFailureCache()
        val runs = mapOf("p-run" to failed, "q-run" to streaming)
        val first = cache.failures(1, "The history of Portugal in 5000 words", listOf(partial, sibling), runs, emptyMap(), emptyMap()).single()
        val again = cache.failures(1, "The history of Portugal in 5000 words", listOf(partial, sibling.copy(content = "A much longer response is now streaming.")), runs, emptyMap(), emptyMap()).single()
        assertSame(first, again)
        val renamed = cache.failures(1, "The history of Portugal in 5000 words", listOf(partial), runs, mapOf("p" to "Renamed profile"), emptyMap()).single()
        assertNotSame(first, renamed)
        assertEquals("Renamed profile", renamed.profileName)
    }

    @Test fun newRunOrEditedAnswerCannotReuseAStaleFailure() {
        val cache = CombinedProfileFailureCache()
        val request = "Explain Portugal's history"
        assertEquals(1, cache.failures(1, request, listOf(partial), mapOf("p-run" to failed), emptyMap(), emptyMap()).size)
        val retry = partial.copy(currentRunId = "retry", content = "")
        val retryRun = failed.copy(runId = "retry", status = "RUNNING", terminalError = null)
        assertTrue(cache.failures(1, request, listOf(retry), mapOf("retry" to retryRun), emptyMap(), emptyMap()).isEmpty())
        val completed = retry.copy(content = "Portugal developed from a medieval kingdom into a maritime empire and later a democratic republic.")
        assertTrue(cache.failures(1, request, listOf(completed), mapOf("retry" to retryRun.copy(status = "COMPLETED")), emptyMap(), emptyMap()).isEmpty())
        assertEquals(1, cache.failures(1, "The history of Portugal in 5000 words", listOf(completed), mapOf("retry" to retryRun.copy(status = "COMPLETED")), emptyMap(), emptyMap()).size)
    }

    @Test fun initialProviderWaitGetsItsDeadlineWithoutARecordedFailureAndRefreshesTheCache() {
        val cache = CombinedProfileFailureCache()
        val message = partial.copy(content = "")
        val waiting = failed.copy(status = AgentRunStatus.WAITING_PROVIDER_LIMIT, terminalError = null)
        val runs = mapOf(waiting.runId to waiting)
        val pending = cache.failures(1, "Question", listOf(message), runs, emptyMap(), emptyMap()).single()
        assertNull(pending.retryAfterMillis)
        assertFalse(pending.retryAllowed)
        assertEquals("Paused by provider limit", pending.shortStatus(1_000))

        val saved = ProviderWaitDeadline(waiting.runId, waiting.ownershipFence, 91_000)
        val first = cache.failures(1, "Question", listOf(message), runs, emptyMap(), emptyMap(), mapOf(saved.runId to saved)).single()
        assertNotSame(pending, first)
        assertEquals(saved.retryAt, first.retryAfterMillis)
        assertTrue(first.retryAllowed)
        assertEquals("RATE_LIMIT", first.category)
        assertEquals("Rate limited · 2m left", first.shortStatus(1_000))

        val changed = saved.copy(retryAt = 181_000)
        val updated = cache.failures(1, "Question", listOf(message), runs, emptyMap(), emptyMap(), mapOf(changed.runId to changed)).single()
        assertNotSame(first, updated)
        assertEquals(changed.retryAt, updated.retryAfterMillis)
        assertEquals("Rate limited · 3m left", updated.shortStatus(1_000))
        assertEquals("Retry available", updated.shortStatus(changed.retryAt))
        assertSame(updated, cache.failures(1, "Question", listOf(message), runs, emptyMap(), emptyMap(), mapOf(changed.runId to changed)).single())
    }

    @Test fun aSharedScheduleExtensionKeepsTheOriginalReceiptAndRefreshesTheVisibleCountdown() {
        val cache = CombinedProfileFailureCache()
        val message = partial.copy(content = "")
        val waiting = failed.copy(status = AgentRunStatus.WAITING_PROVIDER_LIMIT, terminalError = null)
        val runs = mapOf(waiting.runId to waiting)
        val original = ProviderWaitDeadline(waiting.runId, waiting.ownershipFence, 30_156)
        val first = cache.failures(1, "Question", listOf(message), runs, emptyMap(), emptyMap(), mapOf(original.runId to original)).single()
        assertEquals("Retry available", first.shortStatus(40_000))
        val extended = original.withSchedule(120_000)
        val updated = cache.failures(1, "Question", listOf(message), runs, emptyMap(), emptyMap(), mapOf(extended.runId to extended)).single()
        assertNotSame(first, updated)
        assertEquals(original.retryAt, extended.retryAt)
        assertEquals(120_000L, updated.retryAfterMillis)
        assertEquals("Rate limited · 2m left", updated.shortStatus(40_000))
        assertSame(updated, cache.failures(1, "Question", listOf(message), runs, emptyMap(), emptyMap(), mapOf(extended.runId to extended.withSchedule(120_000))).single())
        val expired = extended.withSchedule(null)
        val ready = cache.failures(1, "Question", listOf(message), runs, emptyMap(), emptyMap(), mapOf(expired.runId to expired)).single()
        assertEquals("Retry available", ready.shortStatus(120_000))
    }

    @Test fun staleWaitDeadlineCannotAttachToAnotherMessageOwnerOrFence() {
        val message = partial.copy(content = "")
        val waiting = failed.copy(status = AgentRunStatus.WAITING_PROVIDER_LIMIT, terminalError = null)
        val saved = ProviderWaitDeadline(waiting.runId, waiting.ownershipFence, 91_000).withSchedule(181_000)
        val invalid = listOf(
            message to saved.copy(runId = "older-attempt"),
            message to saved.copy(fence = saved.fence + 1),
            message.copy(ownershipFence = saved.fence + 1) to saved,
            message.copy(id = message.id + 1) to saved,
            message.copy(chatId = message.chatId + 1) to saved,
            message to saved.copy(retryAt = 0)
        )
        invalid.forEach { (owner, deadline) ->
            val failure = combinedProfileFailures(1, "Question", listOf(owner), mapOf(waiting.runId to waiting), emptyMap(), emptyMap(), mapOf(waiting.runId to deadline)).single()
            assertNull(failure.retryAfterMillis)
            assertFalse(failure.retryAllowed)
            assertEquals("Paused by provider limit", failure.shortStatus(1_000))
        }
    }

    @Test fun savedBudgetSubtypeDistinguishesCreditsFromOtherLimits() {
        val cache = CombinedProfileFailureCache()
        val run = failed.copy(terminalError = null)
        for ((kind, label) in listOf("ACCOUNT_CREDITS" to "Provider credits unavailable", "PROVIDER_QUOTA" to "Provider allowance unavailable", "KEY_LIMIT" to "Provider allowance unavailable")) {
            val receipt = dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord(
                "BILLING_UNAVAILABLE",
                false,
                providerFailure = kotlinx.serialization.json.JsonObject(mapOf("provider_budget_kind" to kotlinx.serialization.json.JsonPrimitive(kind)))
            )
            val item = dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE, profileFailure = receipt)
            val failure = cache.failures(1, "Compare foods", listOf(partial.copy(timeline = listOf(item))), mapOf(run.runId to run), emptyMap(), emptyMap()).single()
            assertEquals(label, failure.shortStatus(0))
            if (kind == "PROVIDER_QUOTA") {
                assertTrue(failure.reason.contains("insufficient API quota"))
                val terminal = run.copy(terminalError = "BILLING_UNAVAILABLE: insufficient API quota")
                val restored = cache.failures(1, "Compare foods", listOf(partial.copy(timeline = listOf(item))), mapOf(run.runId to terminal), emptyMap(), emptyMap()).single()
                assertEquals(failure.reason, restored.reason)
                assertFalse(restored.retryAllowed)
            }
            assertFalse(failure.retryAllowed)
        }
    }

    @Test fun unspecifiedQuotaAndHttpPaymentErrorsKeepTheGenericAllowanceLabel() {
        val cache = CombinedProfileFailureCache()
        for (error in listOf("BILLING_UNAVAILABLE: insufficient API quota", "HTTP 402 payment required", "BILLING_UNAVAILABLE: Check the credit balance")) {
            val run = failed.copy(terminalError = error)
            val failure = cache.failures(1, "Compare foods", listOf(partial), mapOf(run.runId to run), emptyMap(), emptyMap()).single()
            assertEquals("BILLING_UNAVAILABLE", failure.category)
            assertEquals("Provider allowance unavailable", failure.shortStatus(0L))
            assertFalse(failure.retryAllowed)
        }
    }

    @Test fun permanentBillingFailureOverridesSavedIncompleteReceiptAndRetryDeadline() {
        val cache = CombinedProfileFailureCache()
        val message = partial.copy(
            timeline = listOf(
                dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem(
                    dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType.NOTICE,
                    profileFailure = dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord("INCOMPLETE", true)
                )
            )
        )
        for (status in listOf("FAILED", "WAITING_PROVIDER_LIMIT")) {
            val run = failed.copy(status = status, terminalError = "Your credit balance is too low to access the Anthropic API")
            val deadline = ProviderWaitDeadline(run.runId, run.ownershipFence, 1000)
            val failure = cache.failures(1, "Compare foods", listOf(message), mapOf(run.runId to run), emptyMap(), emptyMap(), mapOf(run.runId to deadline)).single()
            assertFalse(failure.retryAllowed)
            assertEquals("BILLING_UNAVAILABLE", failure.category)
            assertEquals("Provider credits unavailable", failure.shortStatus(2000))
        }
    }
}
