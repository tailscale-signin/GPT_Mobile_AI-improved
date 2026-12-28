package dev.chungjungsoo.gptmobile.data.research.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.room.withTransaction
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.research.feature.ArticleExaminationCoordinator
import dev.chungjungsoo.gptmobile.data.research.feature.AutoExamination
import dev.chungjungsoo.gptmobile.data.research.feature.ExaminationRequest
import dev.chungjungsoo.gptmobile.data.research.feature.ResearchArchiveRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class ScheduledExamination(val request: ExaminationRequest, val tools: ChatMcpToolConfig, val needed: Boolean, val waitingReason: String? = null, val waitingRevision: String? = null)

internal fun examinationWorkerOutcome(pending: Boolean, processedItems: Int, queuedAtStart: Int, remaining: Int): String = when {
    pending -> "WAITING"
    processedItems > 0 -> "WORKER_COMPLETED"
    queuedAtStart == 0 && remaining == 0 -> "EMPTY_QUEUE"
    else -> "PENDING_UNPROCESSED"
}

/** The durable outbox is authoritative. A unique worker never derives permissions from a card. */
@HiltWorker
class ResearchExaminationWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted parameters: WorkerParameters,
    private val archive: ResearchArchiveRepository,
    private val settings: SettingRepository,
    private val coordinator: ArticleExaminationCoordinator,
    private val sessions: dev.chungjungsoo.gptmobile.data.research.ResearchSessionStore
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = try {
        drainOutbox()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        // An unexpected read/configuration failure must not fail an appended
        // successor: its committed work is still in the same durable outbox.
        AppLogRecorder.record("ResearchExamine", "WORKER_RETRY · work=$id · attempt=$runAttemptCount · reason=${failure.javaClass.simpleName} · durableOutbox=true · queueObservation=NOT_RECOUNTED · backoff=WORK_MANAGER", "W")
        Result.retry()
    }

    private data class OutboxPass(
        val queuedAtStart: Int,
        var processedItems: Int = 0,
        var pending: Boolean = false,
        var policyBlock: String = "NONE",
        var admitted: Int = 0,
        val configurationWaits: MutableMap<String, Int> = mutableMapOf()
    ) {
        fun waitForConfiguration(reason: String) {
            configurationWaits[reason] = (configurationWaits[reason] ?: 0) + 1
        }
    }

    private suspend fun drainOutbox(): Result {
        val pass = OutboxPass(archive.dao.pendingExaminations("").size)
        AppLogRecorder.record("ResearchExamine", "WORKER_DEQUEUED · work=$id · attempt=$runAttemptCount · queuedAtStart=${pass.queuedAtStart} · queueObservation=BOUNDED_PAGE · durableOutbox=true")
        coordinator.recover()
        pass.pending = !sessions.retryPendingDiscovery()
        val features = settings.getFeatureSettings()
        if (features.researchFeature.enabled && automaticExecutionAllowed(features)) resumeWaitingJobs(pass)
        if (!features.researchFeature.enabled || features.researchFeature.autoExamination == AutoExamination.OFF) {
            pass.policyBlock = "AUTO_EXAMINATION_DISABLED"
            archive.dao.trimUnexamined(features.researchFeature.unexaminedStudyLimit, System.currentTimeMillis())
            return finishPass(pass)
        }
        if (!automaticExecutionAllowed(features)) {
            pass.policyBlock = "FOREGROUND_REQUIRED"
            pass.pending = true
            return finishPass(pass)
        }
        val profiles = settings.fetchPlatformV2s()
        resumeInterruptedJobs(pass, features, profiles)
        drainScheduledRows(pass, features, profiles)
        pass.configurationWaits.forEach { (reason, count) ->
            AppLogRecorder.record("ResearchExamine", "AUTO_WAITING_CONFIGURATION · reason=$reason · queuedStudies=$count · action=choose_examiner · dispatched=false")
        }
        archive.dao.trimUnexamined(settings.getFeatureSettings().researchFeature.unexaminedStudyLimit, System.currentTimeMillis())
        return finishPass(pass)
    }

    private suspend fun automaticExecutionAllowed(features: dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings): Boolean =
        features.researchFeature.backgroundExamination || withContext(Dispatchers.Main) { ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }

    private suspend fun finishPass(pass: OutboxPass): Result {
        val remaining = archive.dao.pendingExaminations("").size
        val waitingJobs = archive.dao.allJobs().count { it.stage in dev.chungjungsoo.gptmobile.data.research.feature.ExaminationLifecycle.waiting }
        val outcome = examinationWorkerOutcome(pass.pending, pass.processedItems, pass.queuedAtStart, remaining)
        val delivery = if (pass.processedItems == 0) "NOT_APPLICABLE" else "NOT_EVALUATED"
        val receipt = androidx.work.workDataOf("scope" to "app_wide_examination_outbox", "processedItems" to pass.processedItems, "outcome" to outcome, "reportDeliveryStatus" to delivery, "queuedAtStart" to pass.queuedAtStart, "queuedAfter" to remaining, "waitingJobs" to waitingJobs, "queueObservation" to "BOUNDED_PAGE", "policyBlock" to pass.policyBlock)
        setProgress(receipt)
        AppLogRecorder.record("ResearchExamine", "WORKER_OUTCOME · scope=app_wide_examination_outbox · processedItems=${pass.processedItems} · outcome=$outcome · queuedAtStart=${pass.queuedAtStart} · queuedAfter=$remaining · waitingJobs=$waitingJobs · queueObservation=BOUNDED_PAGE · policyBlock=${pass.policyBlock} · reportDeliveryStatus=$delivery · deliveryScope=individual_job_receipts · pendingWorkRetained=${remaining > 0 || waitingJobs > 0}")
        return if (pass.pending) Result.retry() else Result.success(receipt)
    }

    private suspend fun resumeWaitingJobs(pass: OutboxPass) {
        for (job in archive.dao.allJobs().filter { it.stage in dev.chungjungsoo.gptmobile.data.research.feature.ExaminationLifecycle.waiting }) {
            val checkpoint = runCatching { Json.decodeFromString<dev.chungjungsoo.gptmobile.data.research.feature.ExaminationCheckpoint>(job.checkpointJson) }.getOrNull() ?: continue
            if (checkpoint.failure?.retryable != true) continue
            if (!parentTurnAvailable(job, checkpoint)) continue
            if ((checkpoint.failure.retryAtMs ?: Long.MAX_VALUE) > System.currentTimeMillis()) {
                pass.pending = true
                continue
            }
            try {
                val resumed = coordinator.resumeWaiting(job.jobId) ?: continue
                pass.processedItems++
                AppLogRecorder.record("ResearchExamine", "EXAMINATION_RESUMED · jobId=$resumed · chatId=${job.chatId} · scope=examination_job")
                coordinator.awaitExecution(resumed)
                val after = archive.dao.job(resumed)?.checkpointJson?.let { Json.decodeFromString<dev.chungjungsoo.gptmobile.data.research.feature.ExaminationCheckpoint>(it) }
                if (after?.failure?.retryable == true) pass.pending = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                pass.pending = true
            }
        }
    }

    private suspend fun resumeInterruptedJobs(pass: OutboxPass, features: dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings, profiles: List<dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2>) {
        // Only process-loss/configuration recovery is automatic. User Pause/Stop is retained.
        for (job in archive.dao.allJobs().filter { it.origin != dev.chungjungsoo.gptmobile.data.research.feature.ExaminationOrigin.USER_EXAMINE && it.stage == dev.chungjungsoo.gptmobile.data.research.feature.ExaminationStage.PAUSED && (it.terminalReason == "Process interrupted; explicit resume required" || it.cancellationOrigin == "WAITING_FOR_CONFIGURATION") }) {
            val checkpoint = runCatching { Json.decodeFromString<dev.chungjungsoo.gptmobile.data.research.feature.ExaminationCheckpoint>(job.checkpointJson) }.getOrNull() ?: continue
            val tools = checkpoint.acceptedTools?.copy(combined = checkpoint.combined) ?: continue
            val request = ExaminationRequest(job.workId, job.profileUid, job.chatId, job.requestedVersionId, job.authority, job.origin, checkpoint.rootWorkId, checkpoint.parentRunId)
            val revision = examinationConfigurationRevision(features, profiles, job.chatId, job.profileUid, tools, coordinator.acceptedConfigurationPolicyJson(request))
            if (checkpoint.waitingConfigurationRevision == revision) continue
            if (!parentTurnAvailable(job, checkpoint)) continue
            if (System.currentTimeMillis() - job.updatedAt >= 24 * 60 * 60_000L) continue
            try {
                val resumed = coordinator.automaticExamine(request) { tools }
                pass.processedItems++
                if (coordinator.awaitExecution(resumed) !in terminalStages) pass.pending = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (examinationConfigurationBlocked(failure)) {
                    archive.database.withTransaction {
                        val live = archive.dao.job(job.jobId)
                        if (live?.lease == job.lease) archive.dao.job(live.copy(checkpointJson = Json.encodeToString(checkpoint.copy(waitingConfigurationRevision = revision)), cancellationOrigin = "WAITING_FOR_CONFIGURATION", terminalReason = "Examination is waiting for configuration. Review the selected examiner, reader and paper permissions."))
                    }
                } else {
                    pass.pending = true
                }
            }
        }
    }

    private suspend fun parentTurnAvailable(job: dev.chungjungsoo.gptmobile.data.research.feature.ExaminationJob, checkpoint: dev.chungjungsoo.gptmobile.data.research.feature.ExaminationCheckpoint): Boolean {
        val parent = checkpoint.rootWorkId?.let { sessions.execution(it) }
        if (parent != null && !parent.ownsLiveRun(checkpoint.parentRunId)) return false
        val combined = checkpoint.combined ?: return true
        val budget = dev.chungjungsoo.gptmobile.data.agent.CombinedTurnBudgetStore.installedOrNull()?.open(combined)?.snapshot()
        if (budget != null && !budget.cancelled && !budget.closed) return true
        archive.dao.interruptJob(job.jobId, job.lease, dev.chungjungsoo.gptmobile.data.research.feature.ExaminationStage.PAUSED, "The accepted Combined turn is closed or unavailable. Use Examine / Resume to authorize a new attempt; saved evidence is retained.", "PARENT_TURN_CLOSED", System.currentTimeMillis())
        return false
    }

    private suspend fun drainScheduledRows(pass: OutboxPass, features: dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings, profiles: List<dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2>) {
        var cursor = ""
        while (pass.admitted < 100) {
            val batch = archive.dao.pendingExaminations(cursor)
            if (batch.isEmpty()) return
            for (row in batch) {
                if (pass.admitted >= 100) {
                    pass.pending = true
                    return
                }
                processScheduledRow(pass, row, features, profiles)
                cursor = row.id
            }
        }
        pass.pending = true
    }

    private suspend fun processScheduledRow(pass: OutboxPass, row: dev.chungjungsoo.gptmobile.data.research.feature.ResearchOutbox, features: dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings, profiles: List<dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2>) {
        try {
            val scheduled = Json.decodeFromString<ScheduledExamination>(row.operation)
            val parent = scheduled.request.rootWorkId?.let { sessions.execution(it) }
            if (parent != null && !parent.ownsLiveRun(scheduled.request.parentRunId)) {
                // Only acknowledge the obsolete queue row. Captured evidence and user pauses survive.
                archive.dao.acknowledge(row.id, row.createdAt)
                return
            }
            val revision = examinationConfigurationRevision(features, profiles, scheduled.request.chatId, scheduled.request.profileUid, scheduled.tools, coordinator.acceptedConfigurationPolicyJson(scheduled.request))
            if (examinationOutboxDecision(scheduled.waitingReason, scheduled.waitingRevision, revision) != ExaminationOutboxDecision.RECONSIDER) return
            val policy = settings.getFeatureSettings().researchFeature
            if (!policy.enabled || policy.autoExamination == AutoExamination.OFF || policy.autoExamination == AutoExamination.WHEN_NEEDED && !scheduled.needed) return
            if (archive.dao.deleted("archive:${scheduled.request.workId}") != null || archive.dao.deleted("chat:${scheduled.request.chatId}") != null) {
                archive.dao.acknowledge(row.id, row.createdAt)
                return
            }
            AppLogRecorder.record("ResearchExamine", "OUTBOX_DEQUEUED · work=$id · row=${row.id} · pendingWorkRetained=true")
            val acceptedExaminer = coordinator.acceptedExaminerProfile(scheduled.request, profiles)
            val examiner = if (acceptedExaminer == null) dev.chungjungsoo.gptmobile.data.research.feature.ResearchProfileResolver.examinerSelection(features, profiles, scheduled.request.chatId, scheduled.tools, scheduled.request.profileUid) else null
            val examinerProfile = acceptedExaminer ?: examiner?.profile
            if (examinerProfile == null) {
                retainWaitingRow(row, scheduled, "WAITING_FOR_CONFIGURATION", revision)
                pass.waitForConfiguration("EXAMINER_${examiner?.status?.name ?: "ACCEPTED_ROUTE_UNAVAILABLE"}")
                return
            }
            if (existingExecutionBlocks(pass, row, scheduled, revision, examinerProfile.uid)) return
            val admittedJob = try {
                coordinator.automaticExamine(scheduled.request) { scheduled.tools }
            } catch (blocked: dev.chungjungsoo.gptmobile.data.research.feature.ExaminationPreflightRejected) {
                retainWaitingRow(row, scheduled, "DETERMINISTIC_FAILURE", revision)
                pass.waitForConfiguration(blocked.message.orEmpty())
                return
            }
            pass.admitted++
            pass.processedItems++
            AppLogRecorder.record("ResearchExamine", "AUTO_ADMITTED · actionId=${row.id} · jobId=$admittedJob · workId=${scheduled.request.workId} · chatId=${scheduled.request.chatId}")
            recordScheduledOutcome(pass, row, scheduled, revision, admittedJob, coordinator.awaitExecution(admittedJob))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (examinationConfigurationBlocked(failure)) {
                val scheduled = Json.decodeFromString<ScheduledExamination>(row.operation)
                retainWaitingRow(row, scheduled, "WAITING_FOR_CONFIGURATION", examinationConfigurationRevision(features, profiles, scheduled.request.chatId, scheduled.request.profileUid, scheduled.tools, coordinator.acceptedConfigurationPolicyJson(scheduled.request)))
                pass.waitForConfiguration("EXAMINATION_CONFIGURATION_REQUIRED")
            } else {
                pass.pending = true
                AppLogRecorder.record("ResearchExamine", "AUTO_BLOCKED · actionId=${row.id} · reason=${dev.chungjungsoo.gptmobile.data.security.DiagnosticRedactor.redact(failure.message.orEmpty()).take(300)}", "W")
            }
        }
    }

    private suspend fun existingExecutionBlocks(pass: OutboxPass, row: dev.chungjungsoo.gptmobile.data.research.feature.ResearchOutbox, scheduled: ScheduledExamination, revision: String, examinerUid: String): Boolean {
        val existing = archive.dao.jobsForWork(scheduled.request.workId).filter { job ->
            job.chatId == scheduled.request.chatId &&
                job.origin == scheduled.request.origin &&
                job.authority == scheduled.request.authority &&
                job.profileUid == examinerUid &&
                (scheduled.request.versionId == null || job.requestedVersionId == scheduled.request.versionId) &&
                runCatching { Json.decodeFromString<dev.chungjungsoo.gptmobile.data.research.feature.ExaminationCheckpoint>(job.checkpointJson).let { it.rootWorkId == scheduled.request.rootWorkId && it.parentRunId == scheduled.request.parentRunId } }.getOrDefault(false)
        }.sortedByDescending { it.updatedAt }
        val waitReason = existing.firstOrNull()?.takeIf { it.stage == dev.chungjungsoo.gptmobile.data.research.feature.ExaminationStage.PAUSED }?.let(::examinationAutomaticWaitReason)
        if (waitReason != null) {
            retainWaitingRow(row, scheduled, waitReason, revision)
            return true
        }
        val waiting = existing.firstOrNull { it.stage in dev.chungjungsoo.gptmobile.data.research.feature.ExaminationLifecycle.waiting } ?: return false
        val checkpoint = runCatching { Json.decodeFromString<dev.chungjungsoo.gptmobile.data.research.feature.ExaminationCheckpoint>(waiting.checkpointJson) }.getOrNull()
        if (checkpoint?.failure?.retryable == true) pass.pending = true
        return true
    }

    private suspend fun recordScheduledOutcome(pass: OutboxPass, row: dev.chungjungsoo.gptmobile.data.research.feature.ResearchOutbox, scheduled: ScheduledExamination, revision: String, jobId: String, stage: dev.chungjungsoo.gptmobile.data.research.feature.ExaminationStage?) {
        if (stage in terminalStages) {
            archive.dao.acknowledge(row.id, row.createdAt)
            return
        }
        val job = archive.dao.job(jobId)
        val checkpoint = job?.checkpointJson?.let { runCatching { Json.decodeFromString<dev.chungjungsoo.gptmobile.data.research.feature.ExaminationCheckpoint>(it) }.getOrNull() }
        when {
            stage == dev.chungjungsoo.gptmobile.data.research.feature.ExaminationStage.PAUSED -> {
                val reason = job?.let(::examinationAutomaticWaitReason)
                if (reason == null) pass.pending = true else retainWaitingRow(row, scheduled, reason, revision)
            }
            stage == dev.chungjungsoo.gptmobile.data.research.feature.ExaminationStage.FAILED && dev.chungjungsoo.gptmobile.data.research.feature.blocksUnchangedExaminationRetry(checkpoint?.failure) ->
                retainWaitingRow(row, scheduled, "DETERMINISTIC_FAILURE", revision)
            stage in dev.chungjungsoo.gptmobile.data.research.feature.ExaminationLifecycle.waiting -> {
                if (checkpoint?.failure?.retryable == true) {
                    pass.pending = true
                } else {
                    retainWaitingRow(row, scheduled, if (stage == dev.chungjungsoo.gptmobile.data.research.feature.ExaminationStage.BLOCKED_SOURCE) "SOURCE_BLOCKED" else "CAPACITY_EXHAUSTED", scheduled.waitingRevision)
                }
            }
            else -> pass.pending = true
        }
    }

    private suspend fun retainWaitingRow(row: dev.chungjungsoo.gptmobile.data.research.feature.ResearchOutbox, scheduled: ScheduledExamination, reason: String, revision: String?) {
        archive.dao.outbox(row.copy(operation = Json.encodeToString(scheduled.copy(waitingReason = reason, waitingRevision = revision))))
    }

    companion object {
        private val terminalStages = setOf(
            dev.chungjungsoo.gptmobile.data.research.feature.ExaminationStage.COMPLETE_FULL,
            dev.chungjungsoo.gptmobile.data.research.feature.ExaminationStage.COMPLETE_PARTIAL,
            dev.chungjungsoo.gptmobile.data.research.feature.ExaminationStage.ABSTRACT_ONLY,
            dev.chungjungsoo.gptmobile.data.research.feature.ExaminationStage.CANCELED
        )
        private val lastReconciliation = java.util.concurrent.atomic.AtomicLong(Long.MIN_VALUE)
        private const val WORK_NAME = "research-examination-outbox"
        private val schedulingScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val wakeups = ExaminationWakeupCoordinator()

        suspend fun reconcile(context: Context, archive: ResearchArchiveRepository, reconsider: Boolean = false) {
            val recoveryStages = dev.chungjungsoo.gptmobile.data.research.feature.ExaminationLifecycle.active + dev.chungjungsoo.gptmobile.data.research.feature.ExaminationLifecycle.waiting
            if (!archive.dao.hasExaminationRecoveryWork(recoveryStages.map { it.name })) return
            val now = android.os.SystemClock.elapsedRealtime()
            if (!reconsider) {
                while (true) {
                    val previous = lastReconciliation.get()
                    if (previous != Long.MIN_VALUE && now - previous in 0..60_000L) return
                    if (lastReconciliation.compareAndSet(previous, now)) break
                }
            }
            enqueue(context, reconsider)
        }

        fun enqueue(context: Context, reconsider: Boolean = false) {
            val appContext = context.applicationContext
            schedulingScope.launch {
                try {
                    val manager = WorkManager.getInstance(appContext)
                    val enqueued = wakeups.enqueue(
                        hasWaitingWork = {
                            // A retry also performs a fresh queue read. Preserve its
                            // bounded backoff rather than cancelling active attempts.
                            manager.getWorkInfosForUniqueWorkFlow(WORK_NAME).first().any {
                                it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED
                            }
                        },
                        append = {
                            val request = OneTimeWorkRequestBuilder<ResearchExaminationWorker>()
                                .setConstraints(androidx.work.Constraints.Builder().setRequiredNetworkType(androidx.work.NetworkType.CONNECTED).build())
                                .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, 30, java.util.concurrent.TimeUnit.SECONDS)
                                .build()
                            AppLogRecorder.record("ResearchExamine", "WORKER_ENQUEUE_REQUESTED · candidateWork=${request.id} · policy=APPEND_OR_REPLACE · reconsider=$reconsider · durableOutbox=true")
                            val operation = manager.enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
                            suspendCancellableCoroutine<Unit> { continuation ->
                                operation.result.addListener({
                                    val outcome = runCatching {
                                        operation.result.get()
                                        Unit
                                    }
                                    AppLogRecorder.record("ResearchExamine", "WORKER_ENQUEUE_RECEIPT · candidateWork=${request.id} · accepted=${outcome.isSuccess} · durableOutbox=true", if (outcome.isSuccess) "I" else "W")
                                    continuation.resumeWith(outcome)
                                }, java.util.concurrent.Executor { it.run() })
                            }
                        }
                    )
                    if (!enqueued) AppLogRecorder.record("ResearchExamine", "WORKER_ENQUEUE_COALESCED · reason=PENDING_WORK_WILL_READ_OUTBOX · reconsider=$reconsider · activeWorkCancelled=false · durableOutbox=true")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    AppLogRecorder.record("ResearchExamine", "WORKER_ENQUEUE_FAILED · reason=${failure.javaClass.simpleName} · durableOutbox=true · action=reconcile_on_next_wake", "W")
                }
            }
        }
    }
}
