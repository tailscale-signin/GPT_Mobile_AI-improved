package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryReceipt
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchReportValidity
import dev.chungjungsoo.gptmobile.data.retrieval.RetrievalAttemptReservation
import dev.chungjungsoo.gptmobile.data.retrieval.RetrievalAttemptStatus
import dev.chungjungsoo.gptmobile.data.retrieval.RetrievalBudgetSnapshot
import dev.chungjungsoo.gptmobile.data.retrieval.RetrievalUsageSource
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchTaskRecoverySnapshotTest {
    private val profile = PlatformV2(uid = "fixture", name = "Fixture", model = "fixture", apiUrl = "https://example.org/v1")
    private val policy = ResearchIntelligencePolicy.freeze(ResearchIntelligenceSettings(), profile, listOf(profile), emptySet(), 1000, "permission", 300)
    private val task = AcceptedResearchTask(taskId = researchHash("task:7:10"), rootWorkId = "7:10", chatId = 7, originatingUserMessageId = 10, taskText = "Research the retained question", intent = "REQUIRED", participantUids = listOf("fixture"), primaryUid = "fixture", settingsRevision = "settings", sourceAuthorityRevision = "permission", acceptedAt = 1000, researchIntelligencePolicyJson = policy.serializedJson())
    private val attempt = RetrievalAttemptReservation("physical-1", false, 10, 20, 30, 1_000_000, 1_000_000, RetrievalAttemptStatus.UNKNOWN)
    private val root = ResearchRootRecord(chatId = 7, rootWorkId = task.rootWorkId, policyDigest = policy.digest(), acceptedAtMillis = policy.acceptedAtMillis, deadlineAtMillis = policy.deadlineAtMillis, control = ResearchRootControl.PAUSED, revision = 3, budget = RetrievalBudgetSnapshot(cloudLimitMicros = policy.cloudBudgetMicros, pageLimit = policy.pageAttemptLimit, queryLimit = 256, inferenceLimit = 512, pagesReserved = 2, queriesReserved = 1, attempts = listOf(attempt)), lastControlId = "user-pause")
    private fun recovery(record: ResearchRootRecord = root) = ResearchTaskRecoverySnapshot(executions = listOf(ResearchExecutionRecord.accept(task)), rootRecords = listOf(Json.encodeToString(record)))

    @Test fun portableRoundTripRetainsUnknownDebtOriginalDeadlineAndUserPause() {
        val original = recovery().validated(listOf(task))
        val restored = Json.decodeFromString<ResearchTaskRecoverySnapshot>(Json.encodeToString(original)).validated(listOf(task))
        assertEquals(original, restored)
        val ledger = restored.decodedRoots().single()
        assertEquals(30L, ledger.budget.chargedCloudMicros)
        assertEquals(null, ledger.budget.measuredCloudMicros)
        assertEquals(policy.deadlineAtMillis, ledger.deadlineAtMillis)
        assertEquals(ResearchRootControl.PAUSED, ledger.control)
        assertEquals(2, ledger.budget.pagesReserved)
        assertEquals("user-pause", ledger.lastControlId)
    }

    @Test fun missingLedgerNeedsExplicitBlockedMarkerAndNeverCreatesZeroDebt() {
        assertTrue(runCatching { ResearchTaskRecoverySnapshot().validated(listOf(task)) }.isFailure)
        val blocked = ResearchTaskRecoverySnapshot(missingRootLedgers = setOf(task.rootWorkId)).validated(listOf(task))
        assertTrue(blocked.decodedRoots().isEmpty())
        assertTrue(runCatching { recovery().copy(missingRootLedgers = setOf(task.rootWorkId)).validated(listOf(task)) }.isFailure)
        assertTrue(runCatching { blocked.copy(missingRootLedgers = setOf("foreign-root")).validated(listOf(task)) }.isFailure)
    }

    @Test fun foreignScopeExpiredDeadlineRewriteDuplicateAndForgedPriceAreRejected() {
        assertTrue(runCatching { recovery(root.copy(chatId = 8)).validated(listOf(task)) }.isFailure)
        assertTrue(runCatching { recovery(root.copy(deadlineAtMillis = root.deadlineAtMillis + 900_000)).validated(listOf(task)) }.isFailure)
        assertTrue(runCatching { recovery().copy(rootRecords = listOf(Json.encodeToString(root), Json.encodeToString(root))).validated(listOf(task)) }.isFailure)
        assertTrue(runCatching { recovery(root.copy(budget = root.budget.copy(attempts = listOf(attempt.copy(reservedCostMicros = 0))))).validated(listOf(task)) }.isFailure)
    }

    @Test fun olderBackupPreservesLaterLocalSettlementAndAdditionalUnknownDebt() {
        val measured = attempt.copy(status = RetrievalAttemptStatus.MEASURED, measuredInputTokens = 10, measuredOutputTokens = 5, measuredCostMicros = 15, usageSource = RetrievalUsageSource.PROVIDER_REPORTED)
        val current = root.copy(revision = 6, control = ResearchRootControl.STOPPED, lastControlId = "user-stop", budget = root.budget.copy(attempts = listOf(measured, attempt.copy(attemptId = "physical-2"))))
        assertTrue(researchRootRestorePreservesExisting(current, root))
        assertFalse(researchRootRestorePreservesExisting(root, current))
        assertFalse(researchRootRestorePreservesExisting(root.copy(revision = 8, budget = root.budget.copy(attempts = emptyList())), root))
        assertFalse(researchRootRestorePreservesExisting(current.copy(deadlineAtMillis = current.deadlineAtMillis + 1), root))
        assertFalse(researchRootRestorePreservesExisting(current.copy(budget = current.budget.copy(cloudLimitMicros = current.budget.cloudLimitMicros + 1)), root))
    }

    @Test fun reportOutboxCannotBorrowAnotherAttemptAndLaterDrawReceiptCannotRegress() {
        val execution = ResearchExecutionRecord.accept(task)
        val text = "Retained partial report with missing evidence stated."
        val receipt = ResearchDeliveryReceipt(ResearchReportValidity.INCOMPLETE, false, "packet", researchHash(text))
        val saved = ResearchReportPublication(rootWorkId = task.rootWorkId, chatId = task.chatId, attemptId = execution.attempt.attemptId, attemptGeneration = execution.attempt.generation, runId = "run", revision = 1, previousDigest = null, policyDigest = researchHash(task.researchIntelligencePolicyJson.orEmpty()), text = text, receipt = receipt, savedAtMillis = 2000)
        val snapshot = recovery().copy(publications = listOf(saved)).validated(listOf(task))
        assertEquals(saved, Json.decodeFromString<ResearchTaskRecoverySnapshot>(Json.encodeToString(snapshot)).publications.single())
        assertTrue(runCatching { snapshot.copy(publications = listOf(saved.copy(attemptId = "foreign-attempt"))).validated(listOf(task)) }.isFailure)
        assertTrue(runCatching { saved.copy(text = "$text Different bytes") }.isFailure)
        val drawn = saved.acknowledge(20, receipt.revisionId, true, 3000)
        assertTrue(researchPublicationRestorePreservesExisting(drawn, saved))
        assertFalse(researchPublicationRestorePreservesExisting(saved, drawn))
        assertEquals(saved, drawn.savedForImport())
    }

    @Test fun restoringActiveAttemptsRequiresReviewAndRetainsUnknownDispatchHistory() {
        val accepted = ResearchExecutionRecord.accept(task)
        val pending = restoredResearchExecution(accepted, 2000)
        assertEquals(ResearchAttemptState.INTERRUPTED, pending.attempt.state)
        assertEquals(ResearchNextAction.EXPLICIT_RESUME, pending.attempt.nextAction)
        val active = accepted.transition(accepted.attempt.attemptId, 0, ResearchAttemptState.ANALYZING, 1500, runId = "physical-run", dispatched = true)
        val restored = restoredResearchExecution(active, 2000)
        assertEquals(setOf("physical-run"), restored.attempt.dispatchedRunIds)
        assertEquals(ResearchNextAction.RECONCILE_REQUESTS, restored.attempt.nextAction)
        assertEquals(restored, restoredResearchExecution(restored, 3000))
        assertEquals(task, restored.accepted)
    }
}
