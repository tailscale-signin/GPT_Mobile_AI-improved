package dev.chungjungsoo.gptmobile.data.research

import android.util.AtomicFile
import java.io.File
import kotlin.concurrent.withLock
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class AcceptedResearchTask(
    val schemaVersion: Int = 1,
    val taskId: String,
    val rootWorkId: String,
    val chatId: Int,
    val originatingUserMessageId: Int,
    val taskText: String,
    val intent: String,
    val participantUids: List<String>,
    val primaryUid: String?,
    val settingsRevision: String,
    val sourceAuthorityRevision: String,
    val acceptedAt: Long,
    val acceptedPolicyJson: String = "",
    val sourceScope: String = "",
    val targetSources: Int = 0,
    val requestedModels: Map<String, String> = emptyMap(),
    val researchIntelligencePolicyJson: String? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val effortPreset: dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val reviewedPlan: ReviewedResearchPlan? = null
)

@Serializable
data class ResearchResumeRequest(val actionId: String, val taskId: String, val rootWorkId: String, val checkpointId: String, val requestedStage: String, val destinationProfileUid: String, val evidenceRevision: String, val policyRevision: String, val requestedAt: Long)

@Serializable
data class ResearchEvidenceDependency(val sourceId: String, val versionId: String, val bodyHash: String, val authority: String, val publicCapture: Boolean, val originatingProviders: List<String>, val receiptIds: List<String>, val acquiredPolicyRevision: String)

@Serializable
data class ResearchTaskCheckpoint(val taskId: String, val runId: String, val authority: String, val generation: Long, val phase: String, val evidenceRevision: String, val dependencies: List<ResearchEvidenceDependency>, val updatedAt: Long)

/** An immutable accepted envelope plus append-by-identity recovery/checkpoint records, never a grant. */
internal class ResearchTaskStore(private val directory: File) {
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }
    private val temporary = java.util.concurrent.ConcurrentHashMap<String, String>()
    private class Coordination {
        val tasks = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.sync.Mutex>()
        val gate = ResearchStorageGate()
        val indexGate = java.util.concurrent.locks.ReentrantLock()
        val problems = kotlinx.coroutines.flow.MutableStateFlow<Map<String, ResearchStorageProblem>>(emptyMap())
        var problemsLoaded = false
    }
    private companion object {
        val coordination = java.util.concurrent.ConcurrentHashMap<String, Coordination>()
    }
    private val shared = coordination.computeIfAbsent(directory.absolutePath) { Coordination() }
    private val taskLocks = shared.tasks
    private val taskIndex = ResearchTaskIndex(directory)
    private val decodedTaskRecords = java.util.concurrent.atomic.AtomicLong()
    private val evidencePagesWritten = java.util.concurrent.atomic.AtomicLong()
    private val evidenceBytesWritten = java.util.concurrent.atomic.AtomicLong()
    val recoveryProblems: kotlinx.coroutines.flow.StateFlow<Map<String, ResearchStorageProblem>> get() = shared.problems
    private val deletedChats = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
    private fun isDeleted(chatId: Int): Boolean = chatId in deletedChats || read("deleted-chat", chatId.toString(), true) != null
    private suspend fun <T> task(root: String, action: () -> T): T = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        shared.gate.withReadLock { taskLocks.computeIfAbsent(root) { kotlinx.coroutines.sync.Mutex() }.withLock { action() } }
    }

    private val executionState = kotlinx.coroutines.flow.MutableStateFlow<Map<String, ResearchExecutionRecord>>(emptyMap())
    val executions: kotlinx.coroutines.flow.StateFlow<Map<String, ResearchExecutionRecord>> get() = executionState

    suspend fun execution(root: String, persistent: Boolean) = task(root) { executionUnlocked(root, persistent) }
    suspend fun transition(root: String, attemptId: String, generation: Long, state: ResearchAttemptState, persistent: Boolean, reason: String? = null, runId: String? = null, profileUid: String? = null, dispatched: Boolean = false, checkpointId: String? = null, evidenceRevision: String? = null, readableSources: Int? = null, queueMillis: Long? = null): ResearchExecutionRecord? = task(root) {
        val old = executionUnlocked(root, persistent) ?: return@task null
        check(!isDeleted(old.accepted.chatId)) { "Conversation was deleted" }
        val next = old.transition(attemptId, generation, state, System.currentTimeMillis(), reason, runId, profileUid, dispatched, checkpointId ?: old.attempt.checkpointId, evidenceRevision ?: old.attempt.evidenceRevision, readableSources ?: old.attempt.readableSources, queueMillis ?: old.attempt.queueMillis)
        if (next != old) writeExecution(next, persistent)
        next
    }
    suspend fun resumeAttempt(root: String, actionId: String, persistent: Boolean, reconciled: Boolean = false, expectedAttempt: ResearchAttempt? = null): ResearchExecutionRecord? = task(root) {
        val old = executionUnlocked(root, persistent) ?: return@task null
        check(!isDeleted(old.accepted.chatId)) { "Conversation was deleted" }
        if (old.attempt.recoveryActionId == actionId || old.previousAttempts.any { it.recoveryActionId == actionId }) return@task old
        if (expectedAttempt != null) {
            check(old.attempt.attemptId == expectedAttempt.attemptId && old.attempt.generation == expectedAttempt.generation) { "RESEARCH_REVIEW_STALE: The attempt changed after this review." }
        }
        old.resume(actionId, System.currentTimeMillis(), reconciled).also { if (it != old) writeExecution(it, persistent) }
    }

    /** Recover projections only. Existing AgentRunCoordinator remains the sole dispatcher. */
    suspend fun reconcile(chatIds: Set<Int>? = null): List<ResearchExecutionRecord> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        indexedTasks(chatIds).mapNotNull { entry ->
            try {
                task(entry.rootWorkId) {
                    if (isDeleted(entry.chatId)) return@task null
                    val live = executionUnlocked(entry.rootWorkId, true)
                    require(live != null && live.accepted.chatId == entry.chatId && live.accepted.taskId == entry.taskId) { "Indexed research task requires reconciliation." }
                    // An atomic execution survives a crash before the legacy projection.
                    val projection = file("task", live.accepted.rootWorkId)
                    if (!projection.isFile && !File(projection.path + ".bak").isFile) write("task", live.accepted.rootWorkId, json.encodeToString(live.accepted), true)
                    live
                }
            } catch (failure: Exception) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                if (failure is ResearchSchemaIncompatible) {
                    val path = file("execution", entry.rootWorkId).takeIf { it.isFile || File(it.path + ".bak").isFile } ?: file("task", entry.rootWorkId)
                    parkIncompatible(path, failure, entry.chatId, entry.taskId)
                } else {
                    quarantine(file("execution", entry.rootWorkId), entry.chatId, entry.taskId)
                }
                null
            }
        }
    }
    suspend fun exportExecutions(chatIds: Set<Int>): List<ResearchExecutionRecord> = reconcile(chatIds)

    suspend fun exportRecovery(tasks: List<AcceptedResearchTask>): ResearchTaskRecoverySnapshot {
        val executions = mutableListOf<ResearchExecutionRecord>()
        val publications = mutableListOf<ResearchReportPublication>()
        tasks.forEach { accepted ->
            task(accepted.rootWorkId) {
                val execution = requireNotNull(executionUnlocked(accepted.rootWorkId, true))
                require(execution.accepted == accepted) { "RESEARCH_BACKUP_ACCEPTANCE_CHANGED" }
                executions += execution
                read("report-publication", accepted.rootWorkId, true)?.let { publications += json.decodeFromString<ResearchReportPublication>(it) }
            }
        }
        return ResearchTaskRecoverySnapshot(executions = executions, publications = publications)
    }

    suspend fun restoreRecovery(tasks: List<AcceptedResearchTask>, snapshot: ResearchTaskRecoverySnapshot, validateOnly: Boolean = false) {
        snapshot.validated(tasks)
        tasks.forEach { incoming ->
            task(incoming.rootWorkId) {
                check(!isDeleted(incoming.chatId)) { "Conversation was deleted" }
                val existing = executionUnlocked(incoming.rootWorkId, true)
                require(existing == null || existing.accepted == incoming) { "RESEARCH_BACKUP_ACCEPTANCE_CHANGED" }
                val publication = snapshot.publications.singleOrNull { it.rootWorkId == incoming.rootWorkId }
                val currentPublication = read("report-publication", incoming.rootWorkId, true)?.let { json.decodeFromString<ResearchReportPublication>(it) }
                if (publication != null && currentPublication != null) {
                    require(researchPublicationRestorePreservesExisting(currentPublication, publication.savedForImport())) { "RESEARCH_REPORT_RESTORE_CONFLICT: Existing publication was preserved." }
                }
                if (!validateOnly) {
                    if (existing == null) {
                        val saved = snapshot.executions.singleOrNull { it.accepted.rootWorkId == incoming.rootWorkId } ?: ResearchExecutionRecord.accept(incoming, legacy = true)
                        val restored = restoredResearchExecution(saved, System.currentTimeMillis())
                        writeExecution(restored, true)
                        write("task", incoming.rootWorkId, json.encodeToString(incoming), true)
                    }
                    if (publication != null && currentPublication == null) write("report-publication", incoming.rootWorkId, json.encodeToString(publication.savedForImport()), true)
                }
            }
        }
    }

    suspend fun accepted(root: String, persistent: Boolean) = task(root) { acceptedUnlocked(root, persistent) }
    suspend fun accept(value: AcceptedResearchTask, persistent: Boolean) = task(value.rootWorkId) {
        check(!isDeleted(value.chatId)) { "Conversation was deleted" }
        acceptUnlocked(value, persistent)
    }
    suspend fun resume(value: ResearchResumeRequest, persistent: Boolean, currentLegacyPolicyRevision: String? = null) = task(value.rootWorkId) { resumeUnlocked(value, persistent, currentLegacyPolicyRevision) }
    suspend fun checkpoint(task: AcceptedResearchTask, runId: String, authority: String, generation: Long, snapshot: ResearchSnapshot, persistent: Boolean, expectedAttemptId: String? = null, expectedAttemptGeneration: Long? = null, committedSourceCount: (() -> Int)? = null) = task(task.rootWorkId) {
        check(!isDeleted(task.chatId)) { "Conversation was deleted" }
        val current = executionUnlocked(task.rootWorkId, persistent)?.attempt
        if (expectedAttemptId != null && (current?.attemptId != expectedAttemptId || current.generation != expectedAttemptGeneration || current.state.terminal)) return@task
        checkpointUnlocked(task, runId, authority, generation, snapshot, persistent, committedSourceCount)
    }
    suspend fun manifest(root: String, persistent: Boolean) = task(root) { manifestUnlocked(root, persistent) }
    suspend fun retainedEvidence(root: String, authorities: Set<String>, persistent: Boolean) = task(root) { retainedEvidenceUnlocked(root, authorities, persistent) }
    suspend fun retainPartial(root: String, checkpointId: String, persistent: Boolean) = task(root) { retainPartialUnlocked(root, checkpointId, persistent) }
    suspend fun partial(root: String, checkpointId: String, persistent: Boolean, chatId: Int, authority: String, stage: String, profileUid: String, expectedRunId: String): String? = task(root) {
        if (!persistent || !checkpointId.matches(Regex("[a-f0-9]{64}\\.partial"))) return@task null
        if (isDeleted(chatId)) return@task null
        val accepted = acceptedUnlocked(root, persistent)
        if (accepted != null && accepted.chatId != chatId) return@task null
        val manifest = manifestUnlocked(root, persistent)
        if (accepted != null && (manifest == null || manifest.taskId != accepted.taskId || manifest.rootWorkId != root || manifest.chatId != chatId || checkpointId !in manifest.partialCheckpointIds)) return@task null
        if (accepted == null && manifest != null && (manifest.rootWorkId != root || manifest.chatId != chatId || checkpointId !in manifest.partialCheckpointIds)) return@task null
        val path = File(directory, checkpointId)
        val body = readFile(path) ?: return@task null
        val value = runCatching { json.parseToJsonElement(body) as? kotlinx.serialization.json.JsonObject }.getOrNull() ?: return@task null
        val generation = (value["generationFence"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull() ?: return@task null
        val expectedName = researchHash("$chatId:$root:$authority:$expectedRunId:$generation:$stage:$profileUid") + ".partial"
        val matchesScope = listOf(
            value.number("schemaVersion") == 1,
            value.number("chatId") == chatId,
            value.text("turnId") == root,
            value.text("authority") == authority,
            value.text("runId") == expectedRunId,
            checkpointId == expectedName,
            value.text("stage") == stage,
            value.text("profileUid") == profileUid,
            value["accepted"] == kotlinx.serialization.json.JsonPrimitive(false),
            value.text("text").isNotBlank()
        ).all { it }
        if (!matchesScope) {
            return@task null
        }
        value.text("text")
    }
    suspend fun retainDelivery(root: String, runId: String, authority: String, generation: Long, receipt: dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryReceipt, persistent: Boolean) = task(root) { retainDeliveryUnlocked(root, runId, authority, generation, receipt, persistent) }
    suspend fun publication(root: String, persistent: Boolean): ResearchReportPublication? = task(root) {
        val accepted = acceptedUnlocked(root, persistent) ?: return@task null
        if (isDeleted(accepted.chatId)) return@task null
        read("report-publication", root, persistent)?.let { json.decodeFromString<ResearchReportPublication>(it) }?.also {
            require(it.rootWorkId == root && it.chatId == accepted.chatId && it.policyDigest == researchHash(accepted.researchIntelligencePolicyJson.orEmpty())) { "RESEARCH_REPORT_SCOPE_CHANGED" }
        }
    }

    suspend fun savePublication(root: String, runId: String, expected: ResearchAttempt, previousDigest: String?, text: String, receipt: dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryReceipt, persistent: Boolean): ResearchReportPublication = task(root) {
        val execution = requireNotNull(executionUnlocked(root, persistent)) { "RESEARCH_ACCEPTANCE_UNAVAILABLE" }
        check(!isDeleted(execution.accepted.chatId)) { "Conversation was deleted" }
        check(execution.attempt.attemptId == expected.attemptId && execution.attempt.generation == expected.generation && !execution.attempt.state.terminal) { "RESEARCH_REPORT_ATTEMPT_SUPERSEDED" }
        val previous = read("report-publication", root, persistent)?.let { json.decodeFromString<ResearchReportPublication>(it) }
        if (previous?.attemptId == expected.attemptId && previous.attemptGeneration == expected.generation && previous.runId == runId && previous.receipt == receipt && previous.text == text) return@task previous
        check(previous?.receipt?.revisionId == previousDigest) { "RESEARCH_REPORT_REVISION_CHANGED" }
        check(previous == null || previous.attemptGeneration < expected.generation || previous.runId == runId) { "RESEARCH_REPORT_FINALIZER_ALREADY_OWNED" }
        ResearchReportPublication(
            rootWorkId = root, chatId = execution.accepted.chatId, attemptId = expected.attemptId, attemptGeneration = expected.generation,
            runId = runId, revision = Math.addExact(previous?.revision ?: 0L, 1L), previousDigest = previousDigest,
            policyDigest = researchHash(execution.accepted.researchIntelligencePolicyJson.orEmpty()), text = text, receipt = receipt,
            savedAtMillis = System.currentTimeMillis()
        ).also { write("report-publication", root, json.encodeToString(it), persistent) }
    }

    suspend fun acknowledgePublication(root: String, runId: String, attempt: ResearchAttempt, messageId: Int, digest: String, drawn: Boolean, persistent: Boolean): Boolean = task(root) {
        val execution = executionUnlocked(root, persistent) ?: return@task false
        if (isDeleted(execution.accepted.chatId) || execution.attempt.attemptId != attempt.attemptId || execution.attempt.generation != attempt.generation) return@task false
        val current = read("report-publication", root, persistent)?.let { json.decodeFromString<ResearchReportPublication>(it) } ?: return@task false
        if (current.runId != runId || current.attemptId != attempt.attemptId || current.attemptGeneration != attempt.generation || current.receipt.revisionId != digest) return@task false
        write("report-publication", root, json.encodeToString(current.acknowledge(messageId, digest, drawn, System.currentTimeMillis())), persistent)
        true
    }
    suspend fun plan(root: String, value: String? = null, persistent: Boolean) = task(root) { planUnlocked(root, value, persistent) }
    suspend fun questionPlanReview(root: String, persistent: Boolean) = task(root) { questionPlanReviewUnlocked(root, persistent) }

    suspend fun deliveryProjection(root: String, chatId: Int, snapshot: ResearchSnapshot, persistent: Boolean): ResearchSnapshot = task(root) {
        val review = questionPlanReviewUnlocked(root, persistent) ?: return@task snapshot
        require(review.chatId == chatId) { "RESEARCH_CHECKPOINT_CHAT_MISMATCH" }
        review.deliveryProjection(snapshot)
    }

    /** A frozen writer may retry an unchanged scope, never a later question selection. */
    suspend fun requireFrozenDeliveryScope(root: String, chatId: Int, runId: String, persistent: Boolean) = task(root) {
        val record = executionUnlocked(root, persistent) ?: return@task
        require(record.accepted.chatId == chatId) { "RESEARCH_CHECKPOINT_CHAT_MISMATCH" }
        val selection = selectionUnlocked(root, persistent) ?: return@task
        require(selection.taskId == record.accepted.taskId) { "RESEARCH_CHECKPOINT_TASK_MISMATCH" }
        val owner = record.receipts.firstOrNull { it.runId == runId }?.let { it.attemptId to it.generation }
            ?: (record.previousAttempts + record.attempt).firstOrNull { runId in it.dispatchedRunIds }?.let { it.attemptId to it.generation }
        check(owner != null) { "The saved writer's research scope cannot be verified. Send a new research request; its saved evidence and answer are retained." }
        check(selection.revisions.none { it.attemptGeneration > owner.second || it.attemptGeneration == owner.second && it.attemptId == owner.first }) { FROZEN_RESEARCH_SCOPE_MESSAGE }
    }

    /** Narrowing changes no accepted authority, source target, evidence bytes, budget or attempt. */
    suspend fun narrowQuestionPlan(review: ResearchPlanReview, retainedQuestionIds: Set<String>, persistent: Boolean): ResearchPlanReview = task(review.rootWorkId) {
        val current = requireNotNull(questionPlanReviewUnlocked(review.rootWorkId, persistent)) { "The saved research plan is unavailable" }
        check(!isDeleted(current.chatId)) { "Conversation was deleted" }
        check(current == review) { "RESEARCH_PLAN_REVIEW_STALE: Review the current research questions before saving." }
        check(current.attempt.state.terminal || current.attempt.state == ResearchAttemptState.BLOCKED_CONFIGURATION) { "Stop research before narrowing its questions" }
        check(current.attempt.nextAction != ResearchNextAction.RECONCILE_REQUESTS) { "Review interrupted requests before narrowing research" }
        val execution = requireNotNull(executionUnlocked(review.rootWorkId, persistent))
        val ownedRuns = current.attempt.dispatchedRunIds + execution.receipts.filter { it.attemptId == current.attempt.attemptId && it.generation == current.attempt.generation }.mapNotNull { it.runId }
        check(ownedRuns.none { it.startsWith("combined-synthesis:") }) { FROZEN_RESEARCH_SCOPE_MESSAGE }
        val latest = manifestUnlocked(review.rootWorkId, persistent)?.revisions.orEmpty().groupBy { it.authority }.values.map { it.last() }
        check(
            latest.none { revision ->
                val retained = requireNotNull(read("evidence", revision.id, persistent)) { "Saved research evidence is unavailable" }
                require(researchHash(retained) == revision.id) { "RESEARCH_MANIFEST_INTEGRITY_FAILED" }
                requireNotNull(ResearchSnapshot.parse(decodeEvidence(retained, persistent).snapshot)).deferredStage != null
            }
        ) { "A saved model request must finish before narrowing its questions" }
        val narrowed = current.plan.retainQuestions(retainedQuestionIds)
        require(narrowed.questions.size < current.plan.questions.size) { "Select a smaller nonempty set of research questions" }
        val original = requireNotNull(originalPlanUnlocked(review.rootWorkId, null, persistent))
        val previous = selectionUnlocked(review.rootWorkId, persistent)
        val next = ResearchPlanSelectionRevision(
            current.revision + 1,
            current.planDigest,
            narrowed.questions.map { it.id },
            current.attempt.attemptId,
            current.attempt.generation,
            current.attempt.evidenceRevision,
            System.currentTimeMillis()
        )
        val selection = ResearchPlanSelection(taskId = current.taskId, originalPlanDigest = researchHash(original), revisions = previous?.revisions.orEmpty() + next)
        write("plan-selection", review.rootWorkId, json.encodeToString(selection), persistent)
        requireNotNull(questionPlanReviewUnlocked(review.rootWorkId, persistent))
    }

    private fun file(kind: String, key: String) = File(directory, researchHash("$kind:$key") + ".$kind")

    private fun problemFile(path: File) = File(File(directory, "storage-problems"), researchHash(path.name) + ".json")

    /** Keep original bytes in place: removing a damaged execution must never reveal its legacy task as undispatched. */
    private fun quarantine(path: File, chatId: Int? = null, taskId: String? = null) = recordProblem(path, chatId, taskId)

    private fun parkIncompatible(path: File, failure: ResearchSchemaIncompatible, chatId: Int? = null, taskId: String? = null) = recordProblem(path, chatId, taskId, failure)

    private fun recordProblem(path: File, chatId: Int? = null, taskId: String? = null, incompatible: ResearchSchemaIncompatible? = null) {
        val previous = shared.problems.value[researchHash(path.name)]
        val problem = ResearchStorageProblem(researchHash(path.name), path.extension, code = if (incompatible != null) "RESEARCH_SCHEMA_UPGRADE_REQUIRED" else "RESEARCH_STORAGE_RECONCILIATION_REQUIRED", chatId = chatId ?: previous?.chatId, taskId = taskId ?: previous?.taskId, bytes = maxOf(path.length(), File(path.path + ".bak").length()), observedSchemaVersion = incompatible?.observedVersion, supportedSchemaVersion = incompatible?.supportedVersion)
        shared.problems.update { (it + (problem.recordId to problem)).entries.toList().takeLast(1024).associate { entry -> entry.key to entry.value } }
        if (problem.taskId != null) executionState.update { state -> state.filterValues { it.accepted.taskId != problem.taskId } }
        val marker = problemFile(path)
        if (previous == problem && marker.isFile) return
        try {
            check(marker.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
            ResearchAtomicFiles.locked(marker) {
                val atomic = AtomicFile(marker)
                val output = atomic.startWrite()
                try {
                    output.write(json.encodeToString(problem).toByteArray())
                    atomic.finishWrite(output)
                } catch (failure: Throwable) {
                    atomic.failWrite(output)
                    throw failure
                }
            }
        } catch (failure: Exception) {
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            // The in-process diagnostic survives; the source remains unchanged and fenced.
        }
    }

    private fun clearProblem(path: File) {
        val marker = problemFile(path)
        if (!marker.isFile && !File(marker.path + ".bak").isFile && researchHash(path.name) !in shared.problems.value) return
        ResearchAtomicFiles.locked(marker) { AtomicFile(marker).delete() }
        shared.problems.update { it - researchHash(path.name) }
    }

    private fun indexedTasks(chatIds: Set<Int>?): List<ResearchTaskIndex.Entry> = shared.indexGate.withLock {
        if (!shared.problemsLoaded) {
            File(directory, "storage-problems").listFiles().orEmpty().filter { it.extension == "json" && it.length() in 1..16 * 1024 }.take(1024).forEach { path ->
                runCatching { json.decodeFromString<ResearchStorageProblem>(AtomicFile(path).openRead().bufferedReader().use { it.readText() }) }.getOrNull()?.let { problem ->
                    if (problem.recordId.matches(Regex("[a-f0-9]{64}")) && path.name == problem.recordId + ".json") shared.problems.update { it + (problem.recordId to problem) }
                }
            }
            shared.problemsLoaded = true
        }
        val indexReady = taskIndex.ready()
        if (!indexReady && !File(directory, "task-index").exists() && files("execution").isEmpty() && files("task").isEmpty()) return@withLock emptyList()
        fun rebuild() {
            val authoritativeRoots = mutableSetOf<String>()
            for (kind in listOf("execution", "task")) {
                files(kind).forEach { path ->
                    try {
                        val body = readFile(path) ?: return@forEach
                        decodedTaskRecords.incrementAndGet()
                        ResearchSchemaCompatibility.requireSupportedEnvelope(body, kind)
                        val accepted = if (kind == "execution") json.decodeFromString<ResearchExecutionRecord>(body).validated().accepted else json.decodeFromString<AcceptedResearchTask>(body)
                        require(path.name == file(kind, accepted.rootWorkId).name && accepted.taskId == researchHash("task:${accepted.rootWorkId}"))
                        if (kind == "execution") authoritativeRoots += accepted.rootWorkId
                        if ((kind == "execution" || accepted.rootWorkId !in authoritativeRoots) && !isDeleted(accepted.chatId)) clearProblem(taskIndex.record(accepted))
                    } catch (failure: Exception) {
                        if (failure is kotlinx.coroutines.CancellationException) throw failure
                        if (failure is ResearchSchemaIncompatible) parkIncompatible(path, failure) else quarantine(path)
                    }
                }
            }
            taskIndex.complete()
        }
        if (!indexReady) rebuild()
        var damagedIndex = false
        var result = taskIndex.entries(chatIds) { path, _ ->
            damagedIndex = true
            quarantine(path)
        }
        if (damagedIndex) {
            rebuild()
            result = taskIndex.entries(chatIds) { path, _ -> quarantine(path) }
        }
        result.filterNot { isDeleted(it.chatId) }
    }

    internal fun storageWork(): Map<String, Long> = mapOf(
        "decoded_task_records" to decodedTaskRecords.get(),
        "evidence_pages_written" to evidencePagesWritten.get(),
        "evidence_bytes_written" to evidenceBytesWritten.get()
    )

    private fun read(kind: String, key: String, persistent: Boolean): String? {
        if (!persistent) return temporary["$kind:$key"]
        val path = file(kind, key)
        val body = readFile(path)
        val problem = problemFile(path)
        require(body != null || !problem.isFile && !File(problem.path + ".bak").isFile) { "RESEARCH_STORAGE_RECONCILIATION_REQUIRED: a quarantined record is unavailable." }
        return body
    }

    private fun files(kind: String): List<File> = directory.listFiles().orEmpty().map { path ->
        if (path.name.endsWith(".$kind.bak")) File(directory, path.name.removeSuffix(".bak")) else path
    }.filter { it.extension == kind }.distinctBy { it.absolutePath }

    private fun readFile(path: File): String? = ResearchAtomicFiles.locked(path) {
        val backup = File(path.path + ".bak")
        require((!path.exists() || path.isFile) && (!backup.exists() || backup.isFile)) { "RESEARCH_STORAGE_RECONCILIATION_REQUIRED: record is not a regular file." }
        if (path.isFile || backup.isFile) {
            require(maxOf(path.length(), backup.length()) <= 32L * 1024 * 1024) { "RESEARCH_STORAGE_RECONCILIATION_REQUIRED: record exceeds capacity." }
            AtomicFile(path).openRead().bufferedReader().use { it.readText() }
        } else {
            null
        }
    }

    private fun write(kind: String, key: String, body: String, persistent: Boolean) {
        if (!persistent) {
            temporary["$kind:$key"] = body
            return
        }
        writeFile(file(kind, key), body)
    }

    private fun writeFile(path: File, body: String, immutable: Boolean = false) {
        check(directory.mkdirs() || directory.isDirectory)
        ResearchAtomicFiles.locked(path) {
            if (immutable) {
                readFile(path)?.let { existing ->
                    require(existing == body) { "RESEARCH_EVIDENCE_PAGE_INTEGRITY_FAILED" }
                    return@locked
                }
            }
            val atomic = AtomicFile(path)
            val output = atomic.startWrite()
            try {
                output.write(body.toByteArray())
                atomic.finishWrite(output)
                if (immutable) {
                    evidencePagesWritten.incrementAndGet()
                    evidenceBytesWritten.addAndGet(body.toByteArray().size.toLong())
                }
            } catch (failure: Throwable) {
                atomic.failWrite(output)
                throw failure
            }
        }
    }

    private fun evidencePages(persistent: Boolean) = ResearchEvidencePages(
        read = { name, maximumBytes ->
            require(name.matches(Regex("[a-f0-9]{64}\\.((evidence-)?source|(evidence-)?claim|(evidence-)?index)"))) { "RESEARCH_EVIDENCE_REFERENCE_INVALID" }
            if (persistent) {
                val path = File(directory, name)
                ResearchAtomicFiles.locked(path) {
                    require(maxOf(path.length(), File(path.path + ".bak").length()) <= maximumBytes) { "RESEARCH_EVIDENCE_PAGE_TOO_LARGE" }
                    readFile(path)
                }
            } else {
                temporary["page:$name"]
            }
        },
        write = { name, body ->
            require(name.matches(Regex("[a-f0-9]{64}\\.((evidence-)?source|(evidence-)?claim|(evidence-)?index)")) && name.substringBefore('.') == researchHash(body)) { "RESEARCH_EVIDENCE_REFERENCE_INVALID" }
            if (persistent) {
                writeFile(File(directory, name), body, immutable = true)
            } else {
                val old = temporary.putIfAbsent("page:$name", body)
                require(old == null || old == body) { "RESEARCH_EVIDENCE_PAGE_INTEGRITY_FAILED" }
            }
        },
        protectedStorage = true
    )

    private fun decodeEvidence(encoded: String, persistent: Boolean, validateScope: (RetainedResearchEvidence) -> Unit = {}): RetainedResearchEvidence {
        val retained = json.decodeFromString<RetainedResearchEvidence>(encoded)
        validateScope(retained)
        if (retained.storageVersion > 2) throw ResearchSchemaIncompatible("retained-evidence", retained.storageVersion, 2)
        require(retained.storageVersion in 1..2) { "RESEARCH_EVIDENCE_PAGE_SCHEMA_CHANGED" }
        return if (retained.storageVersion == 1) {
            require(retained.pages == null) { "RESEARCH_EVIDENCE_PAGE_SCHEMA_CHANGED" }
            retained
        } else {
            require(encoded.toByteArray().size <= 512 * 1024) { "RESEARCH_EVIDENCE_METADATA_TOO_LARGE" }
            retained.copy(snapshot = evidencePages(persistent).materialize(retained.snapshot, requireNotNull(retained.pages)))
        }
    }

    private fun writeExecution(value: ResearchExecutionRecord, persistent: Boolean) {
        value.validated()
        // Navigation is durable before the authority record. An interrupted
        // creation leaves a visible unresolved pointer, never invisible active work.
        if (persistent) clearProblem(taskIndex.record(value.accepted))
        write("execution", value.accepted.rootWorkId, json.encodeToString(value), persistent)
        if (persistent) clearProblem(file("execution", value.accepted.rootWorkId))
        executionState.update { it + (value.accepted.rootWorkId to value) }
    }

    private fun executionUnlocked(root: String, persistent: Boolean): ResearchExecutionRecord? {
        val body = read("execution", root, persistent)
        if (body != null) {
            val record = try {
                decodedTaskRecords.incrementAndGet()
                ResearchSchemaCompatibility.requireSupportedEnvelope(body, "execution")
                json.decodeFromString<ResearchExecutionRecord>(body).validated().also { require(it.accepted.rootWorkId == root) }
            } catch (failure: Exception) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                executionState.update { it - root }
                if (persistent) {
                    if (failure is ResearchSchemaIncompatible) parkIncompatible(file("execution", root), failure, taskId = researchHash("task:$root")) else quarantine(file("execution", root), taskId = researchHash("task:$root"))
                }
                throw failure
            }
            if (isDeleted(record.accepted.chatId)) return null
            if (persistent) clearProblem(file("execution", root))
            executionState.update { it + (root to record) }
            return record
        }
        val legacyBody = read("task", root, persistent) ?: return null
        val legacy = try {
            ResearchSchemaCompatibility.requireSupportedEnvelope(legacyBody, "accepted-task")
            json.decodeFromString<AcceptedResearchTask>(legacyBody)
        } catch (failure: Exception) {
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            executionState.update { it - root }
            if (persistent) {
                if (failure is ResearchSchemaIncompatible) parkIncompatible(file("task", root), failure, taskId = researchHash("task:$root")) else quarantine(file("task", root), taskId = researchHash("task:$root"))
            }
            throw failure
        }
        if (isDeleted(legacy.chatId)) return null
        // Historical files cannot establish whether dispatch/stop already happened. Import
        // them once as interrupted rather than silently enqueueing old research again.
        return ResearchExecutionRecord.accept(legacy, legacy = true).also { writeExecution(it, persistent) }
    }

    private fun acceptedUnlocked(root: String, persistent: Boolean): AcceptedResearchTask? = executionUnlocked(root, persistent)?.accepted

    private fun acceptUnlocked(value: AcceptedResearchTask, persistent: Boolean): AcceptedResearchTask {
        ResearchSchemaCompatibility.requireSupported("accepted-task", value.schemaVersion)
        require(value.taskId == researchHash("task:${value.rootWorkId}") && value.taskText.isNotBlank() && value.participantUids.isNotEmpty())
        val old = acceptedUnlocked(value.rootWorkId, persistent)
        if (old != null) {
            check(old.chatId == value.chatId && old.originatingUserMessageId == value.originatingUserMessageId && old.taskText == value.taskText) { "RESEARCH_TASK_IDENTITY_CHANGED" }
            return old
        }
        value.reviewedPlan?.let { approved ->
            require(value.intent == "REQUIRED" && value.targetSources > 0)
            approved.contract(value.taskText)
        }
        // One atomic authority includes the complete payload, attempt and pending action.
        // The compatibility task file is an idempotent projection, never the dispatcher.
        writeExecution(ResearchExecutionRecord.accept(value), persistent)
        write("task", value.rootWorkId, json.encodeToString(value), persistent)
        return value
    }

    private fun resumeUnlocked(value: ResearchResumeRequest, persistent: Boolean, currentLegacyPolicyRevision: String?): ResearchResumeRequest {
        val task = requireNotNull(acceptedUnlocked(value.rootWorkId, persistent)) { "Accepted research task is unavailable" }
        require(task.taskId == value.taskId && value.destinationProfileUid in task.participantUids)
        val key = "${value.rootWorkId}:${value.actionId}:${value.destinationProfileUid}"
        val old = read("resume", key, persistent)?.let { json.decodeFromString<ResearchResumeRequest>(it) }
        if (old != null) {
            val migrate = ResearchResumePolicy.mayMigrate(old.policyRevision, value.policyRevision, currentLegacyPolicyRevision)
            if (!(old.taskId == value.taskId && old.rootWorkId == value.rootWorkId && old.actionId == value.actionId && old.requestedStage == value.requestedStage && old.destinationProfileUid == value.destinationProfileUid && (old.policyRevision == value.policyRevision || migrate))) {
                throw dev.chungjungsoo.gptmobile.data.agent.ProviderRecoveryFailure(
                    "RESEARCH_RECOVERY_ACTION_CHANGED",
                    correlation = ResearchRecoveryEvidence.changed(old, value, migrate)
                )
            }
            if (migrate) {
                // Only the digest representation changes. Evidence, action identity and
                // original request time remain those accepted before the upgrade.
                return old.copy(policyRevision = value.policyRevision).also { write("resume", key, json.encodeToString(it), persistent) }
            }
            return old
        }
        write("resume", key, json.encodeToString(value), persistent)
        return value
    }

    private fun checkpointUnlocked(task: AcceptedResearchTask, runId: String, authority: String, generation: Long, snapshot: ResearchSnapshot, persistent: Boolean, committedSourceCount: (() -> Int)?) {
        require(snapshot.task == task.taskText) { "RESEARCH_CHECKPOINT_TASK_MISMATCH" }
        val dependencies = snapshot.sources.map { source -> ResearchEvidenceDependency(source.id, source.versionId, researchHash(source.passage), authority, source.publicCapture && source.retrievalReceipt.isNotBlank(), source.engines, (source.providerReceipts + source.retrievalReceipt).filter(String::isNotBlank).distinct(), task.sourceAuthorityRevision) }
        val revision = researchHash(snapshot.sources.joinToString { "${it.id}:${it.versionId}:${researchHash(it.passage)}" } + snapshot.claims.joinToString { "${it.sourceId}:${it.quote}:${it.verdict}" })
        write("checkpoint", "$runId:$authority", json.encodeToString(ResearchTaskCheckpoint(task.taskId, runId, authority, generation, snapshot.phase, revision, dependencies, snapshot.updatedAt)), persistent)
        val readable = snapshot.sources.readableWorkCount()
        retainEvidence(task, runId, authority, generation, snapshot, readable, persistent)
        executionUnlocked(task.rootWorkId, persistent)?.let { record ->
            val phase = when {
                snapshot.phase.contains("search", true) -> ResearchAttemptState.SEARCHING
                snapshot.phase.contains("read", true) || snapshot.phase.contains("fetch", true) -> ResearchAttemptState.FETCHING
                snapshot.phase.contains("review", true) || snapshot.phase.contains("extract", true) || snapshot.phase.contains("analy", true) -> ResearchAttemptState.ANALYZING
                else -> record.attempt.state
            }
            // Session generation is independently checked by its journal; attempt identity
            // is frozen at dispatch, so old attempts cannot update this projection.
            val next = record.transition(record.attempt.attemptId, record.attempt.generation, phase, snapshot.updatedAt, checkpointId = runId, evidenceRevision = revision, readableSources = committedSourceCount?.invoke() ?: readable)
            if (next != record) writeExecution(next, persistent)
        }
    }

    private fun manifestUnlocked(root: String, persistent: Boolean): ResearchEvidenceManifest? = read("manifest", root, persistent)?.let { json.decodeFromString(it) }

    private fun retainEvidence(task: AcceptedResearchTask, runId: String, authority: String, generation: Long, snapshot: ResearchSnapshot, readable: Int, persistent: Boolean) {
        // Keep the journal's bounded page format in a protected filename namespace.
        // Older binaries collect unreferenced .source/.claim/.index/.chunk files;
        // those collectors must not erase a newer task's durable evidence graph.
        if (persistent) {
            snapshot.sources.flatMap { it.bodyChunks }.distinct().forEach { name ->
                val body = requireNotNull(ResearchEvidenceBodyFiles.read(directory, name, 128 * 1024)) { "RESEARCH_EVIDENCE_BODY_MISSING" }
                writeFile(File(directory, ResearchEvidenceBodyFiles.protectedName(name)), body, immutable = true)
            }
        }
        val retainedSnapshot = snapshot.copy(updatedAt = 0).json()
        val (metadata, pages) = evidencePages(persistent).retain(retainedSnapshot)
        val captured = RetainedResearchEvidence(task.taskId, task.rootWorkId, task.chatId, researchHash(task.taskText), runId, authority, generation, metadata, ResearchReplayManifest.capture(task, authority, retainedSnapshot), storageVersion = 2, pages = pages)
        val encoded = json.encodeToString(captured)
        require(encoded.toByteArray().size <= 512 * 1024) { "RESEARCH_EVIDENCE_METADATA_TOO_LARGE" }
        val id = researchHash(encoded)
        val old = manifestUnlocked(task.rootWorkId, persistent) ?: ResearchEvidenceManifest(taskId = task.taskId, rootWorkId = task.rootWorkId, chatId = task.chatId, originatingUserMessageId = task.originatingUserMessageId, originalRequestDigest = researchHash(task.taskText))
        require(old.taskId == task.taskId && old.originalRequestDigest == researchHash(task.taskText)) { "RESEARCH_MANIFEST_TASK_CHANGED" }
        if (old.revisions.any { it.id == id }) return
        // The immutable page is durable before its manifest pointer can be observed.
        write("evidence", id, encoded, persistent)
        val entry = ResearchEvidenceRevision(id, runId, authority, generation, snapshot.evidenceRevisionDigest(), snapshot.phase, readable, snapshot.claims.count { it.exactQuoteVerified && it.verdict != "Unreviewed" }, snapshot.sources.size, snapshot.updatedAt)
        write("manifest", task.rootWorkId, json.encodeToString(old.copy(revisions = old.revisions + entry)), persistent)
    }

    private fun retainedEvidenceUnlocked(root: String, authorities: Set<String>, persistent: Boolean): List<ResearchSession> {
        val task = acceptedUnlocked(root, persistent) ?: return emptyList()
        val index = manifestUnlocked(root, persistent) ?: return emptyList()
        require(index.taskId == task.taskId && index.chatId == task.chatId && index.originalRequestDigest == researchHash(task.taskText)) { "RESEARCH_MANIFEST_TASK_CHANGED" }
        return index.revisions.filter { it.authority in authorities }.groupBy { it.authority }.values.mapNotNull { entries ->
            var retainedSession: ResearchSession? = null
            entries.sortedWith(compareByDescending<ResearchEvidenceRevision> { it.readableSources }.thenByDescending { it.reviewedClaims }.thenByDescending { it.totalSources }.thenByDescending { it.updatedAt }).forEach { entry ->
                val encoded = read("evidence", entry.id, persistent) ?: return@forEach
                require(researchHash(encoded) == entry.id) { "RESEARCH_MANIFEST_INTEGRITY_FAILED" }
                val retained = decodeEvidence(encoded, persistent) {
                    require(it.taskId == task.taskId && it.rootWorkId == root && it.chatId == task.chatId && it.authority == entry.authority && it.runId == entry.runId && it.generation == entry.generation && it.originalRequestDigest == researchHash(task.taskText)) { "RESEARCH_MANIFEST_SCOPE_CHANGED" }
                }
                val snapshot = ResearchSnapshot.parse(retained.snapshot)?.copy(updatedAt = entry.updatedAt) ?: return@forEach
                require(snapshot.task == task.taskText) { "RESEARCH_MANIFEST_EVIDENCE_CHANGED" }
                retained.replay?.let { replay -> require(replay == ResearchReplayManifest.capture(task, entry.authority, retained.snapshot)) { "RESEARCH_REPLAY_INPUTS_CHANGED" } }
                val strongest = richestResearchSnapshot(listOfNotNull(retainedSession?.snapshot, snapshot)) ?: return@forEach
                retainedSession = ResearchSession(if (strongest === snapshot) retained.runId else retainedSession?.runId ?: retained.runId, retained.chatId, strongest, root, retained.authority)
            }
            retainedSession
        }
    }

    suspend fun retainedBodyChunks(): Set<String> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val retained = linkedSetOf<String>()
        files("evidence").forEach { path ->
            val page = json.decodeFromString<RetainedResearchEvidence>(readFile(path) ?: return@forEach)
            val sources = if (page.storageVersion == 1 && page.pages == null) {
                page.snapshot.rows("sources")
            } else {
                require(page.storageVersion == 2) { "RESEARCH_EVIDENCE_PAGE_SCHEMA_CHANGED" }
                evidencePages(true).sourceRows(requireNotNull(page.pages))
            }
            sources.forEach { retained += it.strings("bodyChunks") }
        }
        retained
    }

    /** Includes prior revisions even when a live session now exposes only a newer sparse projection. */
    suspend fun retainedPageNames(): Set<String> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val pages = evidencePages(true)
        files("evidence").flatMapTo(linkedSetOf()) { path ->
            val body = readFile(path) ?: return@flatMapTo emptySet()
            require(path == file("evidence", researchHash(body))) { "RESEARCH_MANIFEST_INTEGRITY_FAILED" }
            val value = json.decodeFromString<RetainedResearchEvidence>(body)
            if (value.storageVersion == 1 && value.pages == null) {
                emptySet()
            } else {
                require(value.storageVersion == 2) { "RESEARCH_EVIDENCE_PAGE_SCHEMA_CHANGED" }
                pages.reachable(requireNotNull(value.pages))
            }
        }
    }

    private fun retainPartialUnlocked(root: String, checkpointId: String, persistent: Boolean) {
        val task = acceptedUnlocked(root, persistent) ?: return
        val index = manifestUnlocked(root, persistent) ?: ResearchEvidenceManifest(taskId = task.taskId, rootWorkId = root, chatId = task.chatId, originatingUserMessageId = task.originatingUserMessageId, originalRequestDigest = researchHash(task.taskText))
        write("manifest", root, json.encodeToString(index.copy(partialCheckpointIds = index.partialCheckpointIds + checkpointId)), persistent)
    }

    private fun retainDeliveryUnlocked(root: String, runId: String, authority: String, generation: Long, receipt: dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryReceipt, persistent: Boolean): Boolean {
        val task = acceptedUnlocked(root, persistent) ?: return false
        val index = manifestUnlocked(root, persistent) ?: ResearchEvidenceManifest(taskId = task.taskId, rootWorkId = root, chatId = task.chatId, originatingUserMessageId = task.originatingUserMessageId, originalRequestDigest = researchHash(task.taskText))
        val body = kotlinx.serialization.json.buildJsonObject {
            put("taskId", kotlinx.serialization.json.JsonPrimitive(task.taskId))
            put("rootWorkId", kotlinx.serialization.json.JsonPrimitive(root))
            put("runId", kotlinx.serialization.json.JsonPrimitive(runId))
            put("authority", kotlinx.serialization.json.JsonPrimitive(authority))
            put("generation", kotlinx.serialization.json.JsonPrimitive(generation))
            put("receipt", json.encodeToJsonElement(dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryReceipt.serializer(), receipt))
        }.toString()
        val id = researchHash(body)
        write("delivery", id, body, persistent)
        write("manifest", root, json.encodeToString(index.copy(deliveryReceiptIds = index.deliveryReceiptIds + id)), persistent)
        return true
    }

    private fun originalPlanUnlocked(root: String, value: String? = null, persistent: Boolean): String? {
        val task = acceptedUnlocked(root, persistent) ?: return null
        // The reviewed plan is part of the accepted execution record itself. Replaying a
        // queued request or losing power before the first checkpoint cannot replace it.
        task.reviewedPlan?.let { return it.contract(task.taskText).json().toString() }
        val existing = read("plan", root, persistent)
        check(existing == null || existing.substringBefore('\n') == task.taskId) { "RESEARCH_PLAN_TASK_MISMATCH" }
        if (existing != null || value == null) return existing?.substringAfter('\n')
        write("plan", root, task.taskId + "\n" + value, persistent)
        return value
    }

    private fun selectionUnlocked(root: String, persistent: Boolean): ResearchPlanSelection? = read("plan-selection", root, persistent)?.let { json.decodeFromString(it) }

    private fun planUnlocked(root: String, value: String? = null, persistent: Boolean): String? {
        val original = originalPlanUnlocked(root, value, persistent) ?: return null
        val selection = selectionUnlocked(root, persistent) ?: return original
        val accepted = requireNotNull(acceptedUnlocked(root, persistent))
        require(selection.schemaVersion == 1 && selection.taskId == accepted.taskId && selection.originalPlanDigest == researchHash(original)) { "RESEARCH_PLAN_SELECTION_MISMATCH" }
        require(selection.revisions.isNotEmpty() && selection.revisions.size < 64) { "Invalid research plan selection history" }
        var plan = ResearchPlanContract.parse(json.parseToJsonElement(original) as kotlinx.serialization.json.JsonObject, accepted.intent == "REQUIRED")
        selection.revisions.forEachIndexed { index, revision ->
            require(revision.revision == index + 1 && revision.previousPlanDigest == researchHash(plan.json().toString())) { "RESEARCH_PLAN_SELECTION_MISMATCH" }
            val narrowed = plan.retainQuestions(revision.retainedQuestionIds.toSet())
            require(narrowed.questions.size < plan.questions.size && revision.retainedQuestionIds.size == narrowed.questions.size) { "Research scope can only narrow" }
            plan = narrowed
        }
        return plan.json().toString()
    }

    private fun questionPlanReviewUnlocked(root: String, persistent: Boolean): ResearchPlanReview? {
        val record = executionUnlocked(root, persistent) ?: return null
        if (isDeleted(record.accepted.chatId)) return null
        val active = planUnlocked(root, persistent = persistent) ?: return null
        val plan = ResearchPlanContract.parse(json.parseToJsonElement(active) as kotlinx.serialization.json.JsonObject, record.accepted.intent == "REQUIRED")
        return ResearchPlanReview(record.accepted.taskId, root, record.accepted.chatId, record.attempt, selectionUnlocked(root, persistent)?.revisions?.size ?: 0, researchHash(plan.json().toString()), plan, record.accepted.reviewedPlan?.format)
    }

    suspend fun exportTasks(chatIds: Set<Int>): List<AcceptedResearchTask> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        indexedTasks(chatIds).mapNotNull { entry ->
            try {
                task(entry.rootWorkId) { executionUnlocked(entry.rootWorkId, true)?.accepted?.also { require(it.chatId == entry.chatId && it.taskId == entry.taskId) } }
            } catch (failure: Exception) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                if (failure is ResearchSchemaIncompatible) {
                    val path = file("execution", entry.rootWorkId).takeIf { it.isFile || File(it.path + ".bak").isFile } ?: file("task", entry.rootWorkId)
                    parkIncompatible(path, failure, entry.chatId, entry.taskId)
                } else {
                    quarantine(file("execution", entry.rootWorkId), entry.chatId, entry.taskId)
                }
                null
            }
        }
    }

    suspend fun clearChat(chatId: Int) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        shared.gate.withLock {
            val indexed = indexedTasks(setOf(chatId))
            val temporaryTasks = temporary.filterKeys { it.startsWith("task:") }.values.map { json.decodeFromString<AcceptedResearchTask>(it) }.filter { it.chatId == chatId }
            if (indexed.isNotEmpty()) write("deleted-chat", chatId.toString(), "deleted", true)
            deletedChats += chatId
            executionState.update { state -> state.filterValues { it.accepted.chatId != chatId } }
            val owned = indexed.map { it.rootWorkId to it.taskId } + temporaryTasks.map { it.rootWorkId to it.taskId }
            owned.distinct().forEach { (root, taskId) ->
                taskLocks.computeIfAbsent(root) { kotlinx.coroutines.sync.Mutex() }.withLock {
                    temporary.entries.removeAll { (key, body) -> body.contains(taskId) || key == "report-publication:$root" }
                    setOf("task", "execution", "resume", "checkpoint", "manifest", "evidence", "plan", "plan-selection", "delivery", "report-publication").flatMap(::files).forEach { path ->
                        ResearchAtomicFiles.locked(path) {
                            val directlyOwned = path == file("task", root) || path == file("execution", root) || path == file("manifest", root) || path == file("plan", root) || path == file("plan-selection", root) || path == file("report-publication", root)
                            if (directlyOwned || runCatching { readFile(path)?.contains(taskId) == true }.getOrDefault(false)) {
                                AtomicFile(path).delete()
                                clearProblem(path)
                            }
                        }
                    }
                }
            }
            val retainedTemporaryPages = temporary.filterKeys { it.startsWith("evidence:") }.values.flatMapTo(hashSetOf()) { body ->
                val retained = json.decodeFromString<RetainedResearchEvidence>(body)
                retained.pages?.let { evidencePages(false).reachable(it) }.orEmpty()
            }
            temporary.keys.removeAll { it.startsWith("page:") && it.removePrefix("page:") !in retainedTemporaryPages }
            taskIndex.removeChat(chatId)
        }
    }
}
