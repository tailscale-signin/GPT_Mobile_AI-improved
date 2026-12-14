package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.backup.CompleteBackupResearchFiles
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ResearchIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryReceipt
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchReportValidity
import dev.chungjungsoo.gptmobile.data.retrieval.RetrievalAttemptReservation
import dev.chungjungsoo.gptmobile.data.retrieval.RetrievalAttemptStatus
import dev.chungjungsoo.gptmobile.data.retrieval.RetrievalBudgetSnapshot
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Host filesystem proof using the runner's explicit Java AtomicFile API adapter. */
class ResearchTaskRecoveryPersistenceHostTest {
    private val profile = PlatformV2(uid = "fixture", name = "Fixture", model = "fixture", apiUrl = "https://example.org/v1")
    private val policy = ResearchIntelligencePolicy.freeze(ResearchIntelligenceSettings(), profile, listOf(profile), emptySet(), 1000, "permission", 300)
    private val task = AcceptedResearchTask(taskId = researchHash("task:7:10"), rootWorkId = "7:10", chatId = 7, originatingUserMessageId = 10, taskText = "Research the retained question", intent = "REQUIRED", participantUids = listOf("fixture"), primaryUid = "fixture", settingsRevision = "settings", sourceAuthorityRevision = "permission", acceptedAt = 1000, researchIntelligencePolicyJson = policy.serializedJson())
    private val root = ResearchRootRecord(chatId = 7, rootWorkId = task.rootWorkId, policyDigest = policy.digest(), acceptedAtMillis = policy.acceptedAtMillis, deadlineAtMillis = policy.deadlineAtMillis, control = ResearchRootControl.PAUSED, revision = 3, budget = RetrievalBudgetSnapshot(cloudLimitMicros = policy.cloudBudgetMicros, pageLimit = policy.pageAttemptLimit, queryLimit = 256, inferenceLimit = 512, pagesReserved = 2, attempts = listOf(RetrievalAttemptReservation("physical-1", false, 10, 20, 30, 1_000_000, 1_000_000, RetrievalAttemptStatus.UNKNOWN))))

    @Test fun completeRawSnapshotRestoresPhysicalDebtExecutionFenceAndReportExactlyOnce() = runBlocking {
        val base = kotlin.io.path.createTempDirectory("research-backup-host").toFile()
        try {
            val source = File(base, "source")
            val tasks = ResearchTaskStore(source)
            tasks.accept(task, true)
            val execution = requireNotNull(tasks.execution(task.rootWorkId, true))
            val text = "A retained partial report with unresolved criteria."
            val saved = tasks.savePublication(task.rootWorkId, "run", execution.attempt, null, text, ResearchDeliveryReceipt(ResearchReportValidity.INCOMPLETE, false, "packet", researchHash(text)), true)
            assertTrue(tasks.acknowledgePublication(task.rootWorkId, "run", execution.attempt, 42, saved.receipt.revisionId, true, true))
            val report = requireNotNull(tasks.publication(task.rootWorkId, true))
            assertEquals(ResearchPublicationState.DRAWN, report.state)
            ResearchRootRuntimeStore(source).restoreRecords(listOf(task), ResearchTaskRecoverySnapshot(executions = listOf(execution), rootRecords = listOf(Json.encodeToString(root))))
            val snapshotFiles = CompleteBackupResearchFiles.snapshot(source, File(base, "export"))
            assertTrue(snapshotFiles.keys.any { it.endsWith(".execution") })
            assertTrue(snapshotFiles.keys.any { it.endsWith(".research-root") })
            assertTrue(snapshotFiles.keys.any { it.endsWith(".report-publication") })
            val staging = File(base, "staging")
            snapshotFiles.forEach { (relative, sourceFile) ->
                File(staging, relative).apply {
                    parentFile!!.mkdirs()
                    sourceFile.copyTo(this)
                }
            }
            val recovered = CompleteBackupResearchFiles.recovery(staging, snapshotFiles.keys)
            assertEquals(report, recovered.recovery.publications.single())
            val destination = File(base, "destination")
            val targetTasks = ResearchTaskStore(destination)
            val targetRoots = ResearchRootRuntimeStore(destination)
            repeat(2) {
                targetRoots.restoreRecords(recovered.tasks, recovered.recovery)
                targetTasks.restoreRecovery(recovered.tasks, recovered.recovery)
            }
            assertEquals(saved, targetTasks.publication(task.rootWorkId, true))
            assertEquals(ResearchPublicationState.SAVED, targetTasks.publication(task.rootWorkId, true)?.state)
            assertEquals(ResearchAttemptState.INTERRUPTED, targetTasks.execution(task.rootWorkId, true)?.attempt?.state)
            val runtime = requireNotNull(targetRoots.open(task, true))
            assertEquals(30L, runtime.snapshot().budget.chargedCloudMicros)
            assertEquals(root.deadlineAtMillis, runtime.snapshot().deadlineAtMillis)
            assertEquals(ResearchRootControl.PAUSED, runtime.control)
            assertEquals(1, targetTasks.exportTasks(setOf(task.chatId)).size)
        } finally {
            base.deleteRecursively()
        }
    }

    @Test fun missingRootLedgerStaysBlockedAndConflictNeverOverwritesDurableDebt() = runBlocking {
        val directory = kotlin.io.path.createTempDirectory("research-backup-blocked").toFile()
        try {
            val roots = ResearchRootRuntimeStore(directory)
            val blocked = ResearchTaskRecoverySnapshot(missingRootLedgers = setOf(task.rootWorkId))
            roots.restoreRecords(listOf(task), blocked)
            assertTrue(runCatching { roots.open(task, true) }.exceptionOrNull()?.message.orEmpty().contains("RESEARCH_ROOT_LEDGER_MISSING"))
            val snapshot = ResearchTaskRecoverySnapshot(rootRecords = listOf(Json.encodeToString(root)))
            roots.restoreRecords(listOf(task), snapshot)
            val runtime = requireNotNull(roots.open(task, true))
            val moreDebt = root.copy(revision = root.revision + 1, budget = root.budget.copy(attempts = root.budget.attempts + root.budget.attempts.single().copy(attemptId = "physical-2")))
            assertTrue(runCatching { roots.restoreRecords(listOf(task), snapshot.copy(rootRecords = listOf(Json.encodeToString(moreDebt)))) }.isFailure)
            assertEquals(root, runtime.snapshot())
            assertEquals(root, roots.exportRecords(listOf(task)).first.map { Json.decodeFromString<ResearchRootRecord>(it) }.single())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun deletionCoversBackupOnlyPhysicalLedgersAndTaskPublications() = runBlocking {
        val directory = kotlin.io.path.createTempDirectory("research-backup-delete").toFile()
        try {
            val rootFile = File(directory, researchHash("root-runtime:${task.chatId}:${task.rootWorkId}") + ".research-root.bak")
            rootFile.writeText(Json.encodeToString(root))
            ResearchRootRuntimeStore(directory).deleteChat(task.chatId)
            assertFalse(rootFile.exists())
            val tasks = ResearchTaskStore(directory)
            tasks.accept(task, true)
            val attempt = requireNotNull(tasks.execution(task.rootWorkId, true)).attempt
            val text = "Saved report"
            tasks.savePublication(task.rootWorkId, "run", attempt, null, text, ResearchDeliveryReceipt(ResearchReportValidity.INCOMPLETE, false, "packet", researchHash(text)), true)
            tasks.clearChat(task.chatId)
            assertTrue(directory.listFiles().orEmpty().none { it.name.endsWith(".report-publication") || it.name.endsWith(".report-publication.bak") })
        } finally {
            directory.deleteRecursively()
        }
    }
}
