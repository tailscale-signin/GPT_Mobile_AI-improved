package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.retrieval.RetrievalAttemptStatus
import dev.chungjungsoo.gptmobile.data.retrieval.RetrievalBudget
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Recovery authority travels with accepted tasks. Import is never a fresh acceptance. */
@Serializable
data class ResearchTaskRecoverySnapshot(
    val schemaVersion: Int = 1,
    val executions: List<ResearchExecutionRecord> = emptyList(),
    val rootRecords: List<String> = emptyList(),
    val publications: List<ResearchReportPublication> = emptyList(),
    val missingRootLedgers: Set<String> = emptySet()
) {
    internal fun validated(tasks: List<AcceptedResearchTask>): ResearchTaskRecoverySnapshot = apply {
        require(schemaVersion == 1 && tasks.size <= 50_000)
        val accepted = tasks.associateBy { it.rootWorkId }
        require(accepted.size == tasks.size) { "RESEARCH_BACKUP_DUPLICATE_TASK" }
        tasks.forEach {
            ResearchSchemaCompatibility.requireSupported("accepted-task", it.schemaVersion)
            require(it.chatId > 0 && it.taskId == researchHash("task:${it.rootWorkId}") && it.taskText.isNotBlank() && it.participantUids.isNotEmpty())
        }
        require(executions.size <= tasks.size && publications.size <= tasks.size && rootRecords.size <= tasks.size)
        require(executions.map { it.accepted.rootWorkId }.distinct().size == executions.size)
        executions.forEach { require(it.validated().accepted == accepted[it.accepted.rootWorkId]) { "RESEARCH_BACKUP_EXECUTION_CHANGED" } }
        val records = decodedRoots()
        require(records.map { it.rootWorkId }.distinct().size == records.size) { "RESEARCH_BACKUP_DUPLICATE_LEDGER" }
        val ledgerRoots = records.map { it.rootWorkId }.toSet()
        val requiredRoots = tasks.filter { it.researchIntelligencePolicyJson?.let(ResearchIntelligencePolicy::decode)?.enabled == true }.map { it.rootWorkId }.toSet()
        require(missingRootLedgers.all { it in requiredRoots } && missingRootLedgers.none { it in ledgerRoots })
        require(ledgerRoots + missingRootLedgers == requiredRoots) { "RESEARCH_ROOT_LEDGER_MISSING: Restore cannot reset prior charges." }
        records.forEach { record -> validateResearchRootRecord(record, requireNotNull(accepted[record.rootWorkId])) }
        require(publications.map { it.rootWorkId }.distinct().size == publications.size)
        publications.forEach { publication ->
            val task = requireNotNull(accepted[publication.rootWorkId])
            require(publication.chatId == task.chatId && publication.policyDigest == researchHash(task.researchIntelligencePolicyJson.orEmpty())) { "RESEARCH_BACKUP_REPORT_SCOPE_CHANGED" }
            val execution = executions.singleOrNull { it.accepted.rootWorkId == task.rootWorkId }
            require(execution != null && (listOf(execution.attempt) + execution.previousAttempts).any { it.attemptId == publication.attemptId && it.generation == publication.attemptGeneration }) { "RESEARCH_BACKUP_REPORT_ATTEMPT_MISSING" }
        }
    }

    internal fun decodedRoots(): List<ResearchRootRecord> = rootRecords.map { body ->
        require(body.toByteArray().size <= 4 * 1024 * 1024) { "RESEARCH_ROOT_RECORD_TOO_LARGE" }
        codec.decodeFromString<ResearchRootRecord>(body)
    }

    fun forTasks(tasks: List<AcceptedResearchTask>): ResearchTaskRecoverySnapshot {
        val roots = tasks.map { it.rootWorkId }.toSet()
        return copy(
            executions = executions.filter { it.accepted.rootWorkId in roots },
            rootRecords = rootRecords.filter { codec.decodeFromString<ResearchRootRecord>(it).rootWorkId in roots },
            publications = publications.filter { it.rootWorkId in roots },
            missingRootLedgers = missingRootLedgers.intersect(roots)
        )
    }

    internal companion object {
        val codec = Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
        }
    }
}

internal fun validateResearchRootRecord(record: ResearchRootRecord, task: AcceptedResearchTask) {
    val policy = requireNotNull(task.researchIntelligencePolicyJson?.let(ResearchIntelligencePolicy::decode))
    require(policy.enabled && record.schemaVersion == 1 && record.chatId == task.chatId && record.rootWorkId == task.rootWorkId && record.revision >= 0) { "RESEARCH_ROOT_IDENTITY_CHANGED" }
    require(record.policyDigest == policy.digest() && record.acceptedAtMillis == policy.acceptedAtMillis && record.deadlineAtMillis == policy.deadlineAtMillis) { "RESEARCH_ROOT_POLICY_CHANGED" }
    record.completionFeasibility?.validate(record.policyDigest)
    require(record.budget.cloudLimitMicros <= policy.cloudBudgetMicros && record.budget.pageLimit <= policy.pageAttemptLimit && record.budget.queryLimit <= 256 && record.budget.inferenceLimit <= 512) { "RESEARCH_ROOT_ALLOWANCE_CHANGED" }
    // Reuse the production ledger's overflow, price and status validation, without reserving.
    RetrievalBudget(initial = record.budget)
}

/** A backup may preserve a later local settlement; it can never replace it with an older debt. */
internal fun researchRootRestorePreservesExisting(existing: ResearchRootRecord, incoming: ResearchRootRecord): Boolean {
    if (existing == incoming) return true
    if (existing.copy(control = incoming.control, revision = incoming.revision, budget = incoming.budget, lastControlId = incoming.lastControlId) != incoming || existing.revision <= incoming.revision) return false
    val local = existing.budget
    val saved = incoming.budget
    if (local.cloudLimitMicros > saved.cloudLimitMicros || local.pageLimit > saved.pageLimit || local.queryLimit > saved.queryLimit || local.inferenceLimit > saved.inferenceLimit || local.pagesReserved < saved.pagesReserved || local.queriesReserved < saved.queriesReserved) return false
    val attempts = local.attempts.associateBy { it.attemptId }
    return saved.attempts.all { prior ->
        val current = attempts[prior.attemptId] ?: return@all false
        current == prior ||
            prior.status in setOf(RetrievalAttemptStatus.RESERVED, RetrievalAttemptStatus.UNKNOWN) &&
            current.copy(status = prior.status, measuredInputTokens = prior.measuredInputTokens, measuredOutputTokens = prior.measuredOutputTokens, measuredCostMicros = prior.measuredCostMicros, usageSource = prior.usageSource) == prior
    }
}

internal fun researchPublicationRestorePreservesExisting(existing: ResearchReportPublication, incoming: ResearchReportPublication): Boolean {
    if (existing == incoming) return true
    if (existing.chatId != incoming.chatId || existing.rootWorkId != incoming.rootWorkId || existing.policyDigest != incoming.policyDigest) return false
    if (existing.revision > incoming.revision) return existing.attemptGeneration >= incoming.attemptGeneration
    if (existing.revision != incoming.revision || existing.state.ordinal < incoming.state.ordinal) return false
    if (incoming.messageId != null && incoming.messageId != existing.messageId) return false
    return existing.copy(state = incoming.state, messageId = incoming.messageId, attachedAtMillis = incoming.attachedAtMillis, drawnAtMillis = incoming.drawnAtMillis) == incoming
}

internal fun restoredResearchExecution(saved: ResearchExecutionRecord, now: Long): ResearchExecutionRecord =
    if (saved.attempt.state.terminal) saved.validated() else saved.transition(saved.attempt.attemptId, saved.attempt.generation, ResearchAttemptState.INTERRUPTED, now, reason = "BACKUP_RESTORE_REQUIRES_REVIEW")

/** An archive's former frame is historical evidence, not a draw observed in this process. */
internal fun ResearchReportPublication.savedForImport(): ResearchReportPublication = copy(
    state = ResearchPublicationState.SAVED,
    messageId = null,
    attachedAtMillis = null,
    drawnAtMillis = null
)
