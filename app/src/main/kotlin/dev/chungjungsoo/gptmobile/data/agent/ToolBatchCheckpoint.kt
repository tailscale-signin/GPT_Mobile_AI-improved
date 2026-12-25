package dev.chungjungsoo.gptmobile.data.agent

import android.util.AtomicFile
import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Accepted job context, distinct from the optional checkpoint-load latency objective. */
@Serializable
data class ToolBatchJobContext(
    val objective: String,
    val stage: String,
    val repository: String,
    val branch: String,
    val commitSha: String,
    val pullRequest: Int? = null,
    val retryPolicy: String = "TRANSIENT_READ_BACKOFF_ONLY;MUTATIONS_REQUIRE_RECONCILIATION;PRECHECK_REJECTIONS_NEVER_RETRY",
    val lastVerifiedReceipt: JsonObject? = null
)

/** An objective for loading a checkpoint, not for reconciling remote writes. */
data class CheckpointRestoreObjective(val maximumMillis: Long) {
    init {
        require(maximumMillis > 0)
    }
    fun assess(elapsedMillis: Long): String = if (elapsedMillis.coerceAtLeast(0) <= maximumMillis) "MET" else "EXCEEDED"
}

data class ToolBatchRecoverySnapshot(
    val pending: List<ProviderEvent.ToolCall>,
    val dispatchedCount: Int,
    val pendingDispatchedIds: Set<String>,
    val pendingRetainedIds: Set<String>,
    val loadMillis: Long,
    val objectiveMillis: Long?,
    val objectiveStatus: String,
    val completedCount: Int = 0,
    val unsettledCalls: List<ProviderEvent.ToolCall> = emptyList(),
    val queuedCount: Int = 0,
    val rejectedCount: Int = 0,
    val failedCount: Int = 0,
    val jobContext: ToolBatchJobContext? = null,
    val completedExchanges: List<AgentToolExchange> = emptyList(),
    val consumedCallIds: Set<String> = emptySet(),
    val pendingCompletedExchange: AgentToolExchange? = null,
    val deliveredResultDigests: Map<String, String> = emptyMap(),
    val savedPageReading: JsonObject? = null,
    val savedPageReadingRecovery: SavedPageReadingRecoveryNotice? = null
) {
    val unknownCount: Int get() = unsettledCalls.size
}

/** Durable dispatch receipts. A crash after dispatch is unknown, never permission to repeat a side effect. */
class ToolBatchCheckpoint(private val file: File?, private val binding: String, private val initialJob: ToolBatchJobContext? = null, private val expectedProviderEvidenceDigest: String? = null, private val expectedProviderJournalDigest: String? = null) {
    internal val taskBinding: String get() = binding
    internal val retryStorageFile: File? get() = file?.let { File(it.path + ".retry") }

    /** Freeze storage bytes under the existing journal owner without hydrating receipt bodies. */
    internal suspend fun memoryWaitCheckpoint(): MemoryToolCheckpoint? = locked { memoryWaitCheckpointUnlocked() }

    /** Capability admission cannot race a prior tool claim in the same accepted task. */
    internal suspend fun capabilityWaitCheckpointIfUnstarted(): MemoryToolCheckpoint? = locked {
        val state = read()
        if (state.entries.isNotEmpty() || state.pending.isNotEmpty() || state.answerSynthesisOwners.isNotEmpty()) null else memoryWaitCheckpointUnlocked()
    }

    private fun memoryWaitCheckpointUnlocked(): MemoryToolCheckpoint? {
        val source = file ?: return null
        check(source.absolutePath !in deleted) { "MEMORY_WAIT_CHECKPOINT_DELETED" }
        val suffixes = listOf("", ".journal", ".journal.head", ".retry")
        val digests = suffixes.associateWith { suffix ->
            val target = File(source.path + suffix)
            if (!target.exists() && !File(target.path + ".bak").exists()) {
                null
            } else {
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                AtomicFile(target).openRead().use { input ->
                    val buffer = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        require(total <= MAX_STATE_BYTES.toLong() * 4) { "MEMORY_WAIT_CHECKPOINT_OVERSIZED" }
                        digest.update(buffer, 0, read)
                    }
                }
                digest.digest().joinToString("") { "%02x".format(it) }
            }
        }
        return MemoryToolCheckpoint(binding, digests, expectedProviderEvidenceDigest, expectedProviderJournalDigest)
    }

    internal suspend fun matchesMemoryWait(expected: MemoryToolCheckpoint): Boolean =
        binding == expected.binding && memoryWaitCheckpoint() == expected

    @Serializable private data class Call(val id: String, val name: String, val arguments: JsonObject, val originalInvocationFingerprint: String? = null, val originalInvocation: ProviderToolInvocation? = null, val originalProviderName: String? = null, val originalProviderArguments: JsonObject? = null, val reportedModelId: String? = null, val wireEvidence: ProviderWireEvidence? = null, val localReadReason: String? = null) {
        fun event(): ProviderEvent.ToolCall {
            require((originalProviderName == null) == (originalProviderArguments == null)) { "Tool recovery journal has an incomplete provider call." }
            val legacy = originalProviderName?.let { ProviderToolInvocation(it, requireNotNull(originalProviderArguments)) }
            require(originalInvocation == null || legacy == null || originalInvocation == legacy) { "Tool recovery journal has conflicting provider calls." }
            return ProviderEvent.ToolCall(id, name, arguments, originalInvocationFingerprint, originalInvocation ?: legacy, reportedModelId, wireEvidence, localReadReason)
        }
    }

    @Serializable private data class Result(val body: String, val json: Boolean, val error: Boolean, val dispatched: Boolean, val code: String?, val callLimit: Boolean, val outputLimit: Boolean, val execution: JsonObject? = null, val sourceResultSha256: String? = null, val projectionSha256: String? = null, val outputBudgetScope: ToolOutputBudgetScope = ToolOutputBudgetScope.RUN) {
        private val measuredBodyDigest by lazy { dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest(body) }
        fun bodyDigest(): String = measuredBodyDigest
        fun requiresReconciliation(): Boolean = ToolReconciliationEvidence.requiresRetainedReconciliation(code, execution, error)

        fun canProveDelivery(): Boolean = !error && !requiresReconciliation()

        fun hasValidProjection(): Boolean = projectionSha256 == null || projectionSha256 == bodyDigest()

        fun semanticsDigest(): String = ToolHandoffReceipt.semanticsDigest(json, error, callLimit, outputLimit, execution, outputBudgetScope)

        fun restore(id: String): AgentToolResult {
            // The body is an evictable replay projection. Its original identity was
            // captured before compaction and must survive a process restart.
            val identity = sourceResultSha256?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }?.let { source ->
                JsonObject(execution.orEmpty() + mapOf("source_result_sha256" to JsonPrimitive(source), "source_hash_scope" to JsonPrimitive("ORIGINAL_TOOL_RESULT_PAYLOAD_UTF8")))
            } ?: execution
            val journalIdentity = JsonObject(
                identity.orEmpty() + mapOf(
                    "journal_projection_sha256" to JsonPrimitive(projectionSha256 ?: bodyDigest()),
                    "journal_projection_scope" to JsonPrimitive("PERSISTED_JOURNAL_PROJECTION_UTF8"),
                    "journal_semantics_sha256" to JsonPrimitive(semanticsDigest()),
                    "journal_semantics_scope" to JsonPrimitive(ToolHandoffReceipt.PERSISTED_SEMANTICS)
                )
            )
            return AgentContractValidation.receipt(id, AgentToolResult(id, if (json) ToolResultContent.Json(Json.parseToJsonElement(body)) else ToolResultContent.Text(body), error, sharedResult = true, dispatched = dispatched, errorCode = code, toolCallBudgetExhausted = callLimit, outputBudgetExhausted = outputLimit, executionReceipt = journalIdentity, outputBudgetScope = outputBudgetScope))
        }
    }

    @Serializable private data class RetryOperation(val key: String, val argumentsSha256: String)

    @Serializable private data class Entry(val call: Call, val started: Boolean = false, val result: Result? = null, val priorBudgetRejection: Result? = null, val retryOperation: RetryOperation? = null, val interruptedDispatchClaim: Boolean = false, val dispatchFence: Long = 0, val originalAttemptHash: String? = null, val admission: JsonObject? = null)

    @Serializable private data class QuarantinedReading(val original: JsonObject, val notice: SavedPageReadingRecoveryNotice)

    @Serializable private data class State(val binding: String, val schemaVersion: Int = 2, val pending: List<String> = emptyList(), val entries: Map<String, Entry> = emptyMap(), val jobContext: ToolBatchJobContext? = null, val consumedCallIds: Set<String> = emptySet(), val batches: List<List<String>> = emptyList(), val deliveredResultDigests: Map<String, String> = emptyMap(), val savedPageReading: JsonObject? = null, val journalSequence: Long = 0, val journalDigest: String = "", val loopOwner: String? = null, val loopRoundsUsed: Int = 0, val answerSynthesisOwners: Set<String> = emptySet(), val quarantinedReading: QuarantinedReading? = null)

    @Serializable private data class Transition(
        val binding: String,
        val version: Int = 1,
        val entries: Map<String, Entry> = emptyMap(),
        val pending: List<String>? = null,
        val batches: List<List<String>>? = null,
        val jobChanged: Boolean = false,
        val jobContext: ToolBatchJobContext? = null,
        val consumed: Set<String>? = null,
        val delivered: Map<String, String>? = null,
        val readingChanged: Boolean = false,
        val reading: JsonObject? = null,
        val quarantineChanged: Boolean = false,
        val quarantinedReading: QuarantinedReading? = null,
        val loopChanged: Boolean = false,
        val loopOwner: String? = null,
        val loopRoundsUsed: Int = 0,
        val answerSynthesisOwners: Set<String>? = null
    ) {
        fun apply(old: State): State {
            require(version == 1 && binding == old.binding && entries.all { (id, entry) -> id == entry.call.id }) { "Tool transition changed its authority or identity." }
            return old.copy(
                entries = old.entries + entries,
                pending = pending ?: old.pending,
                batches = batches ?: old.batches,
                jobContext = if (jobChanged) jobContext else old.jobContext,
                consumedCallIds = consumed ?: old.consumedCallIds,
                deliveredResultDigests = delivered ?: old.deliveredResultDigests,
                savedPageReading = if (readingChanged) reading else old.savedPageReading,
                quarantinedReading = if (quarantineChanged) quarantinedReading else old.quarantinedReading,
                loopOwner = if (loopChanged) loopOwner else old.loopOwner,
                loopRoundsUsed = if (loopChanged) loopRoundsUsed else old.loopRoundsUsed,
                answerSynthesisOwners = answerSynthesisOwners ?: old.answerSynthesisOwners
            )
        }
    }
    private class Coordination {
        val mutex = Mutex()
        var generation = 0L
        val activeClaims = mutableMapOf<String, Long>()
    }
    private class DispatchClaim(val owner: ToolBatchCheckpoint, val call: ProviderEvent.ToolCall, val fresh: Boolean, val fence: Long) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<DispatchClaim>
    }
    private val coordination = file?.let { coordinations.computeIfAbsent(it.absolutePath) { Coordination() } } ?: Coordination()
    private val mutex = coordination.mutex
    private val journalFile = file?.let { File(it.path + ".journal") }
    private val journal = journalFile?.let(::DurableTransitionJournal)
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }
    private var memory = State(binding, jobContext = initialJob)
    private var readGeneration = -1L
    private var readStamp: List<Any?>? = null
    private var needsValidation = true
    private var journalRecords = 0
    private val entrySizes = java.util.IdentityHashMap<Entry, Int>()
    private var diskReads = 0L
    private var snapshotWrites = 0L
    private var transitionWrites = 0L
    private var implicitJobContext = false

    private fun storageStamp(): List<Any?>? = file?.let {
        DurableTransitionJournal.stamp(it) + DurableTransitionJournal.stamp(requireNotNull(journalFile)) + DurableTransitionJournal.stamp(File(journalFile.path + ".head"))
    }

    @Volatile private var providerRecoveryValidated = false

    init {
        require(expectedProviderEvidenceDigest == null || expectedProviderEvidenceDigest.matches(Regex("[a-f0-9]{64}")))
        require(expectedProviderJournalDigest == null || expectedProviderJournalDigest.matches(Regex("[a-f0-9]{64}")))
    }

    private fun read(): State {
        check(file == null || file.absolutePath !in deleted) { "Conversation was deleted; tool checkpoint rejected." }
        val stamp = storageStamp()
        if (readGeneration != coordination.generation || readStamp != stamp) {
            if (file != null && !file.isFile && !File(file.path + ".bak").isFile) {
                // Rotation empties the journal after the snapshot is durable. Its
                // files and committed head still prohibit a fresh execution grant.
                require(memory.schemaVersion < 3 && journal?.hasRetainedState() != true) { "Tool checkpoint snapshot is missing; reconcile retained operations." }
            }
            var saved = file?.takeIf { it.isFile || File(it.path + ".bak").isFile }?.let {
                require(maxOf(it.length(), File(it.path + ".bak").length()) <= MAX_STATE_BYTES) { "Tool recovery journal exceeds capacity." }
                diskReads++
                json.decodeFromString<State>(AtomicFile(it).openRead().bufferedReader().use { stream -> stream.readText() })
            } ?: memory
            if (saved.schemaVersion in setOf(3, 4)) {
                require(saved.journalSequence >= 0 && ToolResultDeliveryProof.valid(saved.journalDigest)) { "Tool recovery snapshot has an invalid transition identity." }
                journal?.replay(DurableTransitionJournal.Position(saved.journalSequence, saved.journalDigest)) { body ->
                    saved = json.decodeFromString<Transition>(body).apply(saved)
                }?.let { replay ->
                    saved = saved.copy(journalSequence = replay.position.sequence, journalDigest = replay.position.digest)
                    journalRecords = replay.records
                }
            } else {
                require(journal?.bytes() in setOf(null, 0L)) { "A legacy tool checkpoint cannot discard retained transitions." }
            }
            val checked = validated(saved)
            implicitJobContext = saved.jobContext != checked.jobContext
            memory = saved
            if (checked.quarantinedReading != saved.quarantinedReading) write(checked) else memory = checked
            require(logicalBytes(memory) <= MAX_STATE_BYTES) { "Tool recovery journal exceeds capacity." }
            needsValidation = false
            readGeneration = coordination.generation
            readStamp = storageStamp()
        } else if (needsValidation) {
            val checked = validated(memory)
            if (checked.quarantinedReading != memory.quarantinedReading) write(checked) else memory = checked
            needsValidation = false
        }
        return memory
    }

    private fun validated(saved: State): State {
        require(saved.schemaVersion in setOf(1, 2, 3, 4)) { "Unsupported tool recovery checkpoint version." }
        require(saved.binding == binding) { "Tool recovery authorization changed." }
        require(saved.entries.values.all { entry -> entry.retryOperation?.let { ToolResultDeliveryProof.valid(it.key) && ToolResultDeliveryProof.valid(it.argumentsSha256) } != false }) { "Tool recovery journal has an invalid retry operation binding." }
        require(saved.entries.values.none { it.interruptedDispatchClaim && !it.started }) { "Tool recovery journal lost an interrupted dispatch claim." }
        require(saved.entries.values.all { it.dispatchFence >= 0 && (it.originalAttemptHash == null || ToolResultDeliveryProof.valid(it.originalAttemptHash)) }) { "Tool recovery journal has an invalid dispatch ownership fence." }
        require(saved.answerSynthesisOwners.size <= 1024 && saved.answerSynthesisOwners.all { it.isNotBlank() && it.length <= 256 }) { "Tool recovery journal has an invalid synthesis reservation." }
        require(saved.loopRoundsUsed >= 0 && (saved.loopOwner?.isNotBlank() ?: (saved.loopRoundsUsed == 0))) { "Tool recovery journal has an invalid loop allowance." }
        require(saved.entries.size <= 1024 && saved.pending.distinct().size == saved.pending.size && saved.pending.all(saved.entries::containsKey)) { "Tool recovery journal has invalid call identities." }
        require(saved.entries.all { (id, entry) -> id.isNotBlank() && id == entry.call.id }) { "Tool recovery journal has inconsistent receipts." }
        // A protected receipt binds persisted bytes only if its saved projection
        // still describes those bytes. Check before restoring or deriving receipts;
        // legacy results without a saved hash derive their identity from the body.
        if (saved.entries.values.any { it.result?.hasValidProjection() == false || it.priorBudgetRejection?.hasValidProjection() == false }) {
            throw ProviderRecoveryFailure(
                "PROVIDER_WAIT_CHECKPOINT_CHANGED",
                correlation = providerRecoveryCorrelation(saved, null, "TOOL_JOURNAL_CHANGED")
            )
        }
        saved.entries.values.forEach { entry ->
            val call = entry.call.event()
            if (call.originalInvocation != null) call.providerInvocation()
        }
        require(saved.batches.size <= 1024 && saved.batches.sumOf { it.size } <= 8192 && saved.batches.all { batch -> batch.isNotEmpty() && batch.distinct().size == batch.size && batch.all(saved.entries::containsKey) }) { "Tool recovery journal has invalid batch identities." }
        require(saved.batches.isEmpty() || saved.pending.isEmpty() || saved.batches.last() == saved.pending) { "Tool recovery pending batch no longer matches its original grouping." }
        require(saved.consumedCallIds.size <= 1024 && saved.consumedCallIds.all { saved.entries[it]?.result != null }) { "Tool recovery ledger has invalid consumed identities." }
        require(
            saved.deliveredResultDigests.size <= ToolResultDeliveryProof.MAX_RESULTS &&
                saved.deliveredResultDigests.all { (id, digest) ->
                    val result = saved.entries[id]?.result
                    id in saved.consumedCallIds &&
                        result != null &&
                        result.canProveDelivery() &&
                        ToolResultDeliveryProof.valid(digest) &&
                        result.bodyDigest() == digest
                }
        ) { "Tool recovery ledger has invalid delivered-result proof." }
        if (!providerRecoveryValidated && (expectedProviderEvidenceDigest != null || expectedProviderJournalDigest != null)) {
            val receipts = saved.journalReceipts()
            ProviderRecoveryFailure.require(
                saved.entries.values.none { it.started && it.result == null } && receipts.none { it.requiresReconciliation },
                "PROVIDER_WAIT_OUTCOME_UNKNOWN",
                providerRecoveryCorrelation(saved, receipts, "TOOL_OUTCOME_UNKNOWN")
            )
            val settled = saved.entries.values.all { it.result != null }
            val matches = if (expectedProviderJournalDigest != null) {
                GitHubProviderReplayEvidence.journalDigest(receipts) == expectedProviderJournalDigest
            } else {
                GitHubProviderReplayEvidence.digest(receipts) == expectedProviderEvidenceDigest
            }
            ProviderRecoveryFailure.require(
                settled && matches,
                "PROVIDER_WAIT_CHECKPOINT_CHANGED",
                providerRecoveryCorrelation(
                    saved,
                    receipts,
                    if (!settled) {
                        "TOOL_RESULTS_PENDING"
                    } else if (expectedProviderJournalDigest != null) {
                        "TOOL_JOURNAL_CHANGED"
                    } else {
                        "TOOL_RECEIPTS_CHANGED"
                    }
                )
            )
            if (expectedProviderJournalDigest == null) {
                ProviderRecoveryFailure.require(
                    saved.provesInvocationIdentities() && GitHubProviderReplayEvidence.legacyEvidenceMatches(receipts, requireNotNull(expectedProviderEvidenceDigest)),
                    "PROVIDER_WAIT_EVIDENCE_UNAVAILABLE",
                    providerRecoveryCorrelation(saved, receipts, "TOOL_RESULT_SEMANTICS_UNPROVEN")
                )
            }
        }
        if (initialJob != null && saved.jobContext != null) {
            require(initialJob.objective == saved.jobContext.objective && initialJob.repository == saved.jobContext.repository) { "Saved engineering objective or repository changed; reconcile the previous job before starting another." }
            // Branch creation/selection can legitimately update the conversation during a run.
            // Derive that transition from durable successful receipts, including older journals.
            val destinationVerified = initialJob.branch == saved.jobContext.branch ||
                saved.entries.values.any { entry ->
                    val operation = entry.call.name.githubOperationFamily()
                    val action = (entry.call.arguments["action"] as? JsonPrimitive)?.content
                    if (!(operation == "github_commit" && action == "branch" || operation == "github_context" && action == "resolve")) return@any false
                    val result = entry.result ?: return@any false
                    dev.chungjungsoo.gptmobile.data.github.GitHubBranchTransition.verified(
                        initialJob.repository,
                        entry.call.name,
                        entry.call.arguments,
                        runCatching { Json.parseToJsonElement(result.body) }.getOrNull(),
                        !result.error && result.code == null && !result.requiresReconciliation()
                    )?.branch == initialJob.branch
                }
            require(destinationVerified) {
                "Saved engineering destination changed without a verified branch-selection receipt; reconcile the previous job before starting another."
            }
        }
        val authorized = if (saved.jobContext == null && initialJob != null) saved.copy(jobContext = initialJob) else saved
        val reading = authorized.savedPageReading ?: return authorized
        val fingerprints = authorized.entries.mapValues { (_, entry) -> ToolHandoffReceipt.fingerprint(entry.call.event()) }
        return try {
            SavedPageReading.validate(reading, fingerprints, authorized.deliveredResultDigests)
            authorized
        } catch (_: SavedPageReadingIntegrityFailure) {
            // All authority, raw result, delivery, provider-retry and job checks above
            // remain mandatory. Preserve independently valid rows when another
            // derived row is damaged; the original stays in private quarantine.
            val recovery = SavedPageReading.recoverAuthorizedSources(reading, fingerprints, authorized.deliveredResultDigests)
            val notice = SavedPageReadingRecoveryNotice(recovery.failures.map { it.reason.name }.distinct(), recovery.authorizedSourceIds, boundedReadingDigest(reading))
            authorized.copy(
                savedPageReading = SavedPageReading.recoverValidReading(reading, fingerprints, authorized.deliveredResultDigests),
                quarantinedReading = QuarantinedReading(reading, notice)
            )
        }
    }

    private fun providerRecoveryCorrelation(state: State, receipts: List<ToolHandoffReceipt>?, reason: String): JsonObject = buildJsonObject {
        put("checkpoint_validation_stage", "TOOL_JOURNAL")
        put("checkpoint_mismatch_reason", reason)
        put("tool_checkpoint_binding_sha256", dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest(binding))
        expectedProviderEvidenceDigest?.let { put("expected_tool_evidence_digest", it) }
        expectedProviderJournalDigest?.let { put("expected_tool_journal_digest", it) }
        if (receipts != null) {
            put("observed_tool_evidence_digest", GitHubProviderReplayEvidence.digest(receipts))
            GitHubProviderReplayEvidence.journalDigest(receipts)?.let { put("observed_tool_journal_digest", it) }
        }
        put("queued_tool_count", state.entries.values.count { !it.started && it.result == null })
        if (receipts != null) {
            put("unsettled_tool_count", state.entries.values.count { it.started && it.result == null } + receipts.count { it.requiresReconciliation })
            put("settled_tool_count", receipts.size)
        }
    }

    /** Exact serialized capacity without repeatedly encoding unchanged result bodies. */
    private fun logicalBytes(state: State): Long {
        var bytes = json.encodeToString(state.copy(entries = emptyMap())).toByteArray().size.toLong()
        if (entrySizes.size > 2048) entrySizes.clear()
        state.entries.forEach { (id, entry) ->
            val size = entrySizes[entry] ?: json.encodeToString(entry).toByteArray().size.also { entrySizes[entry] = it }
            bytes += json.encodeToString(id).toByteArray().size + 1L + size
        }
        return bytes + (state.entries.size - 1).coerceAtLeast(0)
    }

    private fun writeSnapshot(state: State) {
        val bytes = json.encodeToString(state).toByteArray()
        require(bytes.size <= MAX_STATE_BYTES) { "Tool recovery capacity reached before dispatch." }
        file?.let {
            check(it.absolutePath !in deleted) { "Conversation was deleted; tool checkpoint rejected." }
            check(it.parentFile?.let { parent -> parent.isDirectory || parent.mkdirs() } == true)
            val atomic = AtomicFile(it)
            val output = atomic.startWrite()
            try {
                output.write(bytes)
                atomic.finishWrite(output)
            } catch (error: Throwable) {
                atomic.failWrite(output)
                throw error
            }
        }
        snapshotWrites++
    }

    private fun write(state: State) {
        if (file == null) {
            require(logicalBytes(state) <= MAX_STATE_BYTES) { "Tool recovery capacity reached before dispatch." }
            memory = state
            needsValidation = true
            return
        }
        check(file.absolutePath !in deleted) { "Conversation was deleted; tool checkpoint rejected." }
        val previous = memory
        require(state.entries.keys.containsAll(previous.entries.keys)) { "Tool transitions cannot remove execution receipts." }
        val upgraded = state.copy(schemaVersion = 4, journalSequence = previous.journalSequence, journalDigest = previous.journalDigest.ifBlank { combinedDigest("tool-journal:$binding") })
        val existingSnapshot = file.isFile || File(file.path + ".bak").isFile
        val nextSequence = if (existingSnapshot) Math.addExact(previous.journalSequence, 1L) else previous.journalSequence
        require(logicalBytes(upgraded.copy(journalSequence = nextSequence)) <= MAX_STATE_BYTES) { "Tool recovery capacity reached before dispatch." }
        try {
            if (!existingSnapshot) {
                require(previous.schemaVersion < 3 && journal?.hasRetainedState() != true) { "Tool checkpoint snapshot is missing; retained transitions require reconciliation." }
                check(file.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
                requireNotNull(journal).initialize(DurableTransitionJournal.Position(upgraded.journalSequence, upgraded.journalDigest))
                writeSnapshot(upgraded)
                memory = upgraded
            } else {
                val base = previous.copy(schemaVersion = 4, journalDigest = upgraded.journalDigest)
                if (previous.schemaVersion < 3) {
                    requireNotNull(journal).initialize(DurableTransitionJournal.Position(base.journalSequence, base.journalDigest))
                    writeSnapshot(base)
                } else if (previous.schemaVersion < 4) {
                    writeSnapshot(base)
                }
                val transition = Transition(
                    binding = binding,
                    entries = upgraded.entries.filter { (id, entry) -> previous.entries[id] !== entry },
                    pending = upgraded.pending.takeIf { it != previous.pending },
                    batches = upgraded.batches.takeIf { it != previous.batches },
                    jobChanged = implicitJobContext || upgraded.jobContext != previous.jobContext,
                    jobContext = upgraded.jobContext.takeIf { implicitJobContext || it != previous.jobContext },
                    consumed = upgraded.consumedCallIds.takeIf { it != previous.consumedCallIds },
                    delivered = upgraded.deliveredResultDigests.takeIf { it != previous.deliveredResultDigests },
                    readingChanged = upgraded.savedPageReading != previous.savedPageReading,
                    reading = upgraded.savedPageReading.takeIf { it != previous.savedPageReading },
                    quarantineChanged = upgraded.quarantinedReading != previous.quarantinedReading,
                    quarantinedReading = upgraded.quarantinedReading.takeIf { it != previous.quarantinedReading },
                    loopChanged = upgraded.loopOwner != previous.loopOwner || upgraded.loopRoundsUsed != previous.loopRoundsUsed,
                    loopOwner = upgraded.loopOwner,
                    loopRoundsUsed = upgraded.loopRoundsUsed,
                    answerSynthesisOwners = upgraded.answerSynthesisOwners.takeIf { it != previous.answerSynthesisOwners }
                )
                val position = requireNotNull(journal).append(DurableTransitionJournal.Position(base.journalSequence, base.journalDigest), json.encodeToString(transition))
                transitionWrites++
                journalRecords++
                memory = upgraded.copy(journalSequence = position.sequence, journalDigest = position.digest)
                if (journalRecords >= 128 || journal.bytes() >= 2L * 1024 * 1024) {
                    // The appended transition is already durable. If optional
                    // compaction fails, do not pretend the claim was never saved.
                    try {
                        compactUnlocked()
                    } catch (_: java.io.IOException) {
                        // The bounded journal remains authoritative until the next attempt.
                    }
                }
            }
            coordination.generation++
            implicitJobContext = false
            readGeneration = coordination.generation
            readStamp = storageStamp()
            needsValidation = true
        } catch (failure: Throwable) {
            readGeneration = -1
            throw failure
        }
    }

    private fun compactUnlocked() {
        writeSnapshot(memory)
        requireNotNull(journal).reset()
        journalRecords = 0
    }

    /** Publish the current snapshot before journal rotation; never grants dispatch. */
    internal suspend fun compact() = locked {
        read()
        if (file != null && memory.schemaVersion >= 3) {
            compactUnlocked()
            coordination.generation++
            readGeneration = -1
        }
    }

    internal suspend fun storageWork(): Map<String, Long> = locked { mapOf("disk_reads" to diskReads, "snapshot_writes" to snapshotWrites, "transition_writes" to transitionWrites, "journal_bytes" to (journal?.bytes() ?: 0)) }
    private suspend fun <T> locked(action: () -> T): T = withContext(Dispatchers.IO) { mutex.withLock { action() } }

    /** Charge before a round so a crash after its read cannot replenish the same accepted run. */
    suspend fun recordLoopRound(owner: String, count: Int) = locked {
        require(owner.isNotBlank() && count >= 0) { "A loop allowance needs its accepted run and a nonnegative count." }
        val state = read()
        val used = if (state.loopOwner == owner) maxOf(state.loopRoundsUsed, count) else count
        if (state.loopOwner != owner || state.loopRoundsUsed != used) write(state.copy(loopOwner = owner, loopRoundsUsed = used))
    }

    /** A new explicit run shares settled tool receipts, but not another run's loop allowance. */
    suspend fun loopRounds(owner: String): Int = locked {
        require(owner.isNotBlank()) { "A loop allowance needs its accepted run." }
        val state = read()
        if (state.loopOwner == owner) state.loopRoundsUsed else 0
    }

    /** Settled, retained tool evidence only; an unresolved or queued call blocks synthesis. */
    suspend fun hasSettledAnswerEvidence(): Boolean = locked { read().hasSettledAnswerEvidence() }

    private fun State.hasSettledAnswerEvidence(): Boolean = entries.isNotEmpty() &&
        entries.values.all { it.result != null && !it.result.requiresReconciliation() } &&
        entries.values.any { it.result?.canProveDelivery() == true }

    /** Charge the one answer-only attempt before sending it; crash or resume never restores it. */
    suspend fun tryReserveAnswerSynthesis(owner: String): Boolean = reserveAnswer(owner, directReply = false)

    /** A direct reply may only repair an empty first answer in a journal with no tool work. */
    internal suspend fun tryReserveDirectReply(owner: String): Boolean = reserveAnswer(owner, directReply = true)

    private suspend fun reserveAnswer(owner: String, directReply: Boolean): Boolean = locked {
        require(owner.isNotBlank() && owner.length <= 256) { "Answer synthesis needs its accepted run owner." }
        val state = read()
        if (owner in state.answerSynthesisOwners) return@locked false
        if (directReply) {
            if (state.entries.isNotEmpty() || state.pending.isNotEmpty() || state.jobContext != null || state.savedPageReading != null || state.quarantinedReading != null) return@locked false
        } else if (!state.hasSettledAnswerEvidence()) {
            return@locked false
        }
        require(state.answerSynthesisOwners.size < 1024) { "Answer synthesis reservation capacity reached." }
        write(state.copy(answerSynthesisOwners = state.answerSynthesisOwners + owner))
        true
    }

    /** A transport wake may use canonical arguments; it still owns the source read's retry debt. */
    internal suspend fun retainedRetryOperation(call: ProviderEvent.ToolCall, transportBinding: String? = null): String? {
        val claim = currentCoroutineContext()[DispatchClaim]
        return locked {
            if (!call.callId.startsWith("transport-wake-") && !call.callId.startsWith("transport-read-")) {
                val entry = read().entries[call.callId] ?: return@locked null
                val retained = entry.retryOperation ?: run {
                    if (entry.started && (claim?.owner !== this || !claim.fresh || claim.call != entry.call.event())) {
                        throw dev.chungjungsoo.gptmobile.data.github.GitHubRetryAllowanceExhausted("The interrupted read has no retained retry identity; no request was sent.")
                    }
                    return@locked null
                }
                if (entry.call.event().copy(arguments = call.arguments) != call || retained.argumentsSha256 != dev.chungjungsoo.gptmobile.data.permissions.ScopedToolGrant.canonicalHash(call.arguments)) {
                    throw dev.chungjungsoo.gptmobile.data.github.GitHubRetryAllowanceExhausted("The retained read retry operation changed; no request was sent.")
                }
                return@locked retained.key
            }
            if (call.callId.startsWith("transport-wake-") && transportBinding?.matches(Regex("[a-f0-9]{64}")) != true) {
                throw dev.chungjungsoo.gptmobile.data.github.GitHubRetryAllowanceExhausted("The retained read transport binding is unavailable; no request was sent.")
            }
            val roots = read().entries.values.mapNotNull { entry ->
                if (call.callId.startsWith("transport-wake-")) {
                    val receiptId = "ev_" + dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest(transportBinding + "|" + entry.call.id).take(24)
                    val prefix = "transport-wake-" + dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest(transportBinding + "|" + receiptId).take(24) + "-"
                    val attempt = call.callId.removePrefix(prefix).toIntOrNull()
                    if (attempt == null || attempt <= 0 || call.callId != prefix + attempt) return@mapNotNull null
                }
                val result = entry.result?.takeIf { it.error } ?: return@mapNotNull null
                val execution = result.execution ?: return@mapNotNull null
                val arguments = ((execution["corrected_arguments"] ?: execution["canonical_arguments"]) as? JsonObject) ?: entry.call.arguments
                val recovery = execution["recovery_call"] as? JsonObject
                val pinnedArguments = recovery?.get("arguments") as? JsonObject
                // A graph read freezes its observed route when the submitted call
                // omitted map_source. Only its exact protected recovery recipe may
                // reuse that source operation; no new selector or route is inferred.
                val pinnedGraphRead = entry.call.name.substringBefore("__") == "repository_graph" &&
                    execution["schema"] == JsonPrimitive("gptmobile.repository-graph.v1") &&
                    execution["call_id"] == JsonPrimitive(entry.call.id) &&
                    execution["source_call_id"] == JsonPrimitive(entry.call.id) &&
                    execution["replay_safe"] == JsonPrimitive(true) &&
                    execution["request_replay_allowed"] == JsonPrimitive(true) &&
                    execution["mutation_state"] == JsonPrimitive("NOT_APPLICABLE_READ_ONLY") &&
                    listOf("requires_reconciliation", "index_outcome_unknown", "current_index_outcome_unknown").all { execution[it] == JsonPrimitive(false) } &&
                    recovery?.get("source_call_id") == JsonPrimitive(entry.call.id) &&
                    recovery["tool"] == JsonPrimitive(entry.call.name) &&
                    pinnedArguments != null &&
                    pinnedArguments["map_source"] in setOf(JsonPrimitive("phone"), JsonPrimitive("gateway")) &&
                    pinnedArguments["map_source"] == execution["map_source"] &&
                    JsonObject(pinnedArguments - "map_source") == JsonObject(arguments - "map_source") &&
                    pinnedArguments == call.arguments
                if (entry.call.name != call.name || arguments != call.arguments && !pinnedGraphRead) return@mapNotNull null
                val allowance = execution["retry_allowance"] as? JsonObject ?: return@mapNotNull null
                val root = (allowance["root_operation"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (allowance["schema"] != JsonPrimitive("github.retry-allowance.v1") || root?.matches(Regex("[a-f0-9]{64}")) != true) {
                    throw dev.chungjungsoo.gptmobile.data.github.GitHubRetryAllowanceExhausted("The retained read retry identity is invalid; no request was sent.")
                }
                root
            }.distinct()
            if (roots.size > 1) throw dev.chungjungsoo.gptmobile.data.github.GitHubRetryAllowanceExhausted("The retained read has conflicting retry identities; no request was sent.")
            roots.singleOrNull() ?: throw dev.chungjungsoo.gptmobile.data.github.GitHubRetryAllowanceExhausted("The retained read retry identity is unavailable; no request was sent.")
        }
    }

    /** Persist before physical work so a lost retry sidecar cannot renew an interrupted original call. */
    internal suspend fun retainRetryOperation(call: ProviderEvent.ToolCall, canonicalArguments: JsonObject, operationKey: String) {
        val claim = currentCoroutineContext()[DispatchClaim]
        locked {
            require(ToolResultDeliveryProof.valid(operationKey)) { "The retry operation identity is invalid." }
            val state = read()
            val entry = requireNotNull(state.entries[call.callId]) { "The retry operation has no owned tool call." }
            require(entry.call.event() == call && entry.started && entry.result == null) { "The retry operation does not own an unfinished dispatch claim." }
            if (entry.retryOperation == null && (claim?.owner !== this || !claim.fresh || claim.call != call)) {
                throw dev.chungjungsoo.gptmobile.data.github.GitHubRetryAllowanceExhausted("The interrupted read cannot create a new retry binding; no request was sent.")
            }
            val retained = RetryOperation(operationKey, dev.chungjungsoo.gptmobile.data.permissions.ScopedToolGrant.canonicalHash(canonicalArguments))
            require(entry.retryOperation == null || entry.retryOperation == retained) { "The tool call cannot replace its retained retry operation." }
            if (entry.retryOperation == null) write(state.copy(entries = state.entries + (call.callId to entry.copy(retryOperation = retained))))
        }
    }

    /** Isolation must not restore arguments/results derived from the removed history. */
    suspend fun requireFreshPersonalContext() = locked {
        check(read().entries.isEmpty()) {
            "This saved attempt may contain personal context. Send a new repository request. Earlier operations remain recorded and must be reconciled before repeating writes."
        }
    }

    suspend fun pending(): List<ProviderEvent.ToolCall> = locked {
        val state = read()
        state.pending.map { state.entries.getValue(it).call.event() }
    }

    /** Older journals prove only their current pending batch; unrelated history stays separate. */
    private fun State.orderedBatches(): List<List<String>> {
        val recorded = batches.ifEmpty { listOfNotNull(pending.takeIf { it.isNotEmpty() }) }
        val grouped = recorded.flatten().toSet()
        return entries.keys.filterNot { it in grouped }.map { listOf(it) } + recorded
    }

    private fun State.settledExchanges(excluded: Set<String> = emptySet()): List<AgentToolExchange> = orderedBatches().mapNotNull { batch ->
        val settled = batch.filter { it !in excluded }.map { entries.getValue(it) }.filter { it.result != null }
        if (settled.isEmpty()) null else AgentToolExchange(settled.map { it.call.event() }, settled.map { requireNotNull(it.result).restore(it.call.id) })
    }

    /** Resolve exact handoff identities without parsing or replaying retained payload bodies. */
    internal suspend fun handoffReceipts(fingerprints: Set<String>): List<ToolHandoffReceipt> = locked {
        read().journalReceipts().filter { it.invocationFingerprint in fingerprints }
    }

    /** Capture every settled call, including automatic reads omitted from provider replay. */
    internal suspend fun providerWaitReceipts(): List<ToolHandoffReceipt> = locked {
        val state = read()
        val receipts = state.journalReceipts()
        ProviderRecoveryFailure.require(
            state.entries.values.none { it.started && it.result == null } && receipts.none { it.requiresReconciliation },
            "PROVIDER_WAIT_OUTCOME_UNKNOWN",
            providerRecoveryCorrelation(state, receipts, "TOOL_OUTCOME_UNKNOWN")
        )
        ProviderRecoveryFailure.require(
            state.entries.values.all { it.result != null } && GitHubProviderReplayEvidence.journalDigest(receipts) != null,
            "PROVIDER_WAIT_CHECKPOINT_CHANGED",
            providerRecoveryCorrelation(state, receipts, "TOOL_RESULTS_PENDING")
        )
        receipts
    }

    /** Derive a v2 fence only from bytes independently witnessed by the protected legacy checkpoint. */
    internal suspend fun reconciledProviderJournalDigest(checkpoint: JsonObject): String? = locked {
        val state = read()
        val receipts = state.journalReceipts()
        ProviderRecoveryFailure.require(
            state.entries.values.none { it.started && it.result == null } && receipts.none { it.requiresReconciliation },
            "PROVIDER_WAIT_OUTCOME_UNKNOWN",
            providerRecoveryCorrelation(state, receipts, "TOOL_OUTCOME_UNKNOWN")
        )
        if (state.entries.values.any { it.result == null }) return@locked null
        if ("completed_results" !in checkpoint && !state.provesInvocationIdentities()) return@locked null
        GitHubProviderReplayEvidence.reconciledJournalDigest(checkpoint, receipts)
    }

    private fun State.provesInvocationIdentities(): Boolean = entries.values.all { entry ->
        runCatching { entry.call.event().providerInvocation() }.isSuccess
    }

    private fun State.journalReceipts(): List<ToolHandoffReceipt> = entries.values.mapNotNull { entry ->
        val fingerprint = ToolHandoffReceipt.fingerprint(entry.call.event())
        val result = entry.result ?: return@mapNotNull null
        ToolHandoffReceipt(
            entry.call.id,
            fingerprint,
            result.sourceResultSha256,
            result.projectionSha256 ?: dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest(result.body),
            result.dispatched,
            result.code,
            result.requiresReconciliation(),
            "TOOL_BATCH_CHECKPOINT",
            result.projectionSha256 ?: dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest(result.body),
            result.semanticsDigest(),
            ToolHandoffReceipt.PERSISTED_SEMANTICS
        )
    }

    /** Only a complete journal matching the protected handoff may follow a turn to its new guard. */
    internal suspend fun settledHandoffDigest(checkpoint: JsonObject): String? = locked {
        val state = read()
        if (state.entries.isEmpty() || state.entries.values.any { it.result == null }) return@locked null
        val receipts = state.journalReceipts()
        GitHubProviderReplayEvidence.settledHandoffDigest(checkpoint, receipts)
    }

    /** A private reading round can append notes only for the exact invocation and bytes in this journal. */
    internal suspend fun readingSourceBodies(calls: Map<String, ProviderEvent.ToolCall>, bodies: Map<String, String?>): Map<String, ToolResultContent> = locked {
        val state = read()
        val acknowledged = SavedPageReading.fingerprints(state.savedPageReading)
        buildMap {
            for ((id, digest) in bodies) {
                val entry = state.entries[id] ?: continue
                val result = entry.result ?: continue
                if (id in acknowledged || calls[id] != entry.call.event() || !result.canProveDelivery()) continue
                val savedDigest = result.projectionSha256 ?: dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest(result.body)
                if (digest == savedDigest) put(id, result.restore(id).content)
            }
        }
    }

    /** Preserve legacy consumption while qualifying only the exact delivered checkpoint projection. */
    suspend fun markConsumed(ids: Set<String>, deliveredResultDigests: Map<String, String> = emptyMap(), savedPageReading: JsonObject? = null) = locked {
        require(deliveredResultDigests.size <= ToolResultDeliveryProof.MAX_RESULTS && deliveredResultDigests.all { (id, digest) -> id in ids && ToolResultDeliveryProof.valid(digest) }) { "Delivered-result proof is malformed or exceeds capacity." }
        val state = read()
        val consumed = state.consumedCallIds + ids.filter { state.entries[it]?.result != null }
        val matched = deliveredResultDigests.filter { (id, digest) ->
            val result = state.entries[id]?.result
            result != null && result.canProveDelivery() && dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest(result.body) == digest
        }
        // A summary can be consumed without proving its original source was read.
        // Later summaries also cannot erase a previously witnessed full projection.
        val delivered = state.deliveredResultDigests + matched
        if (savedPageReading != null) {
            if (matched.size != deliveredResultDigests.size) return@locked false
            try {
                SavedPageReading.requireAppend(state.savedPageReading, savedPageReading, deliveredResultDigests.keys)
                SavedPageReading.validate(savedPageReading, state.entries.mapValues { (_, entry) -> ToolHandoffReceipt.fingerprint(entry.call.event()) }, delivered)
            } catch (_: IllegalArgumentException) {
                // Another runner can advance the journal between preparation and acknowledgement.
                return@locked false
            }
        }
        val reading = savedPageReading ?: state.savedPageReading
        if (consumed != state.consumedCallIds || delivered != state.deliveredResultDigests || reading != state.savedPageReading) {
            // The note and its full-body delivery proof are one AtomicFile transaction.
            write(state.copy(consumedCallIds = consumed, deliveredResultDigests = delivered, savedPageReading = reading))
        }
        true
    }

    // An interrupted claim may already have executed. A later attempt's local
    // refusal cannot refund that logical charge or prove the original never ran.
    // A fresh, completed pre-dispatch rejection still costs no executable call.
    private fun Entry.countsAsDispatched(): Boolean = interruptedDispatchClaim || (result?.dispatched ?: started)
    suspend fun dispatchedCount(): Int = locked { read().entries.values.count { it.countsAsDispatched() } }
    suspend fun pendingDispatchedIds(): Set<String> = locked {
        val state = read()
        state.pending.filterTo(mutableSetOf()) { state.entries.getValue(it).countsAsDispatched() }
    }

    /** Only an explicit user retry may reopen a proven pre-dispatch budget rejection. */
    suspend fun prepareExplicitBudgetRetry() = locked {
        val state = read()
        val entries = state.entries.toMutableMap()
        state.pending.forEach { id ->
            val entry = entries.getValue(id)
            val result = entry.result ?: return@forEach
            entries[id] = if (!entry.interruptedDispatchClaim && result.error && !result.dispatched && !result.requiresReconciliation() && result.code in setOf("BUDGET_EXHAUSTED", "DEPENDENCY_DEFERRED")) {
                // Keep the old refusal for audit, but let ordinary admission decide
                // whether this still-unexecuted call fits the current allowance.
                entry.copy(started = false, result = null, priorBudgetRejection = result, admission = null)
            } else {
                // These are attempt-local signals, not execution authority. The
                // new budget is enforced on new work; the receipt stays retained.
                entry.copy(result = result.copy(callLimit = false, outputLimit = false))
            }
        }
        if (entries != state.entries) {
            write(
                state.copy(
                    entries = entries,
                    consumedCallIds = state.consumedCallIds.filterTo(mutableSetOf()) { entries[it]?.result != null },
                    deliveredResultDigests = state.deliveredResultDigests.filterKeys { entries[it]?.result != null }
                )
            )
        }
    }

    suspend fun recoverySnapshot(objective: CheckpointRestoreObjective? = null): ToolBatchRecoverySnapshot =
        dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkGate.run("tool_checkpoint_restore", estimatedAllocationBytes = 1024L * 1024 + minOf(MAX_STATE_BYTES.toLong(), (file?.length() ?: 0L) + (journal?.bytes() ?: 0L)) * 4) {
            loadRecoverySnapshot(objective)
        }

    private suspend fun loadRecoverySnapshot(objective: CheckpointRestoreObjective?): ToolBatchRecoverySnapshot {
        val started = System.nanoTime()
        // State and its entries are immutable. Restore/parse retained result bodies
        // after releasing the file lock so another completed tool can checkpoint.
        val state = locked { read() }
        val snapshot = withContext(Dispatchers.Default) {
            // Resume a partially settled batch as one original assistant batch.
            // execute() returns its completed members from receipts without dispatch.
            val pendingIds = state.pending.takeIf { ids -> ids.any { state.entries.getValue(it).result == null } }.orEmpty()
            val pending = pendingIds.map { state.entries.getValue(it).call.event() }
            val dispatchedCount = state.entries.values.count { it.countsAsDispatched() }
            val pendingDispatchedIds = pendingIds.filterTo(mutableSetOf()) { state.entries.getValue(it).countsAsDispatched() }
            val pendingRetainedIds = pendingIds.filterTo(mutableSetOf()) { state.entries.getValue(it).let { entry -> entry.started || entry.result != null } }
            val pendingCompleted = pendingIds.map { state.entries.getValue(it) }.filter { it.result != null }
            val elapsed = ((System.nanoTime() - started) / 1_000_000).coerceAtLeast(0)
            ToolBatchRecoverySnapshot(
                pending = pending,
                dispatchedCount = dispatchedCount,
                pendingDispatchedIds = pendingDispatchedIds,
                pendingRetainedIds = pendingRetainedIds,
                loadMillis = elapsed,
                objectiveMillis = objective?.maximumMillis,
                objectiveStatus = objective?.assess(elapsed) ?: "NOT_CONFIGURED",
                completedCount = state.entries.values.count { it.result?.canProveDelivery() == true },
                unsettledCalls = state.entries.values.filter { it.started && it.result == null || it.result?.requiresReconciliation() == true }.map { it.call.event() },
                queuedCount = state.entries.values.count { !it.started && it.result == null },
                rejectedCount = state.entries.values.count { it.result?.let { result -> result.error && !result.dispatched && !result.requiresReconciliation() } == true },
                failedCount = state.entries.values.count { it.result?.let { result -> result.error && result.dispatched && !result.requiresReconciliation() } == true },
                jobContext = state.jobContext,
                completedExchanges = state.settledExchanges(pendingIds.toSet()),
                consumedCallIds = state.consumedCallIds,
                deliveredResultDigests = state.deliveredResultDigests,
                savedPageReading = state.savedPageReading,
                savedPageReadingRecovery = state.quarantinedReading?.notice,
                // Observe these receipts once, but replay the assistant batch only
                // after its unsettled members also have terminal results.
                pendingCompletedExchange = pendingCompleted.takeIf { it.isNotEmpty() }?.let { settled ->
                    AgentToolExchange(settled.map { it.call.event() }, settled.map { requireNotNull(it.result).restore(it.call.id) })
                }
            )
        }
        if (expectedProviderEvidenceDigest != null || expectedProviderJournalDigest != null) {
            val current = locked {
                val observed = read()
                if (!providerRecoveryValidated) {
                    // Consumption/display metadata may change while payloads are
                    // hydrated. Only the bound execution journal fences this retry.
                    ProviderRecoveryFailure.require(
                        observed.entries == state.entries && observed.pending == state.pending && observed.batches == state.batches,
                        "PROVIDER_WAIT_CHECKPOINT_CHANGED",
                        providerRecoveryCorrelation(observed, observed.journalReceipts(), "TOOL_JOURNAL_CHANGED_DURING_RESTORE")
                    )
                }
                observed
            }
            // Both dispatcher handoffs must complete before releasing the guard.
            // A cancelled snapshot must leave the next restoration fenced.
            providerRecoveryValidated = true
            return snapshot.copy(consumedCallIds = current.consumedCallIds, deliveredResultDigests = current.deliveredResultDigests, savedPageReading = current.savedPageReading, savedPageReadingRecovery = current.quarantinedReading?.notice, jobContext = current.jobContext)
        }
        return snapshot
    }
    suspend fun enqueue(calls: List<ProviderEvent.ToolCall>) = locked {
        val state = read()
        require(calls.map { it.callId }.distinct().size == calls.size) { "Duplicate tool call IDs cannot be checkpointed." }
        val incoming = calls.map { it.callId }
        val restoring = state.pending.isNotEmpty() && (state.pending == incoming || state.pending.filter { state.entries.getValue(it).result == null } == incoming)
        require(
            state.pending == incoming ||
                state.pending.filter { state.entries.getValue(it).result == null } == incoming ||
                state.pending.none { id ->
                    state.entries.getValue(id).let { !it.started && it.result == null }
                }
        ) { "An earlier batch still has queued calls; restore it before starting another batch." }
        val entries = state.entries.toMutableMap()
        calls.forEach { call ->
            if (call.originalInvocation != null) call.providerInvocation()
            val row = Call(call.callId, call.name, call.arguments, call.originalInvocationFingerprint, call.originalInvocation, reportedModelId = call.reportedModelId, wireEvidence = call.wireEvidence, localReadReason = call.localReadReason)
            require(entries[call.callId]?.call?.let { it.event() == call } != false) { "Tool call ID changed its operation; dispatch rejected." }
            entries.putIfAbsent(call.callId, Entry(row))
        }
        require(entries.size <= 1024) { "Tool recovery call capacity reached before dispatch." }
        val batches = state.orderedBatches().let { if (restoring || incoming.isEmpty()) it else it + listOf(incoming) }
        require(batches.size <= 1024 && batches.sumOf { it.size } <= 8192) { "Tool recovery batch capacity reached before dispatch." }
        write(state.copy(pending = if (restoring) state.pending else incoming, entries = entries, batches = batches))
    }
    suspend fun execute(call: ProviderEvent.ToolCall, replayableRead: Boolean = false, dispatch: suspend () -> AgentToolResult): AgentToolResult =
        executeAdmitted(call, replayableRead, null, null, dispatch)

    /**
     * Keep the accepted effect and executor beside the dispatch intent in the same transition.
     * A changed catalog cannot turn an interrupted write into a read, even after process death.
     * Legacy records without an admission can still be inspected. Their unfinished operations
     * require reconciliation before a newly bound executor may take over.
     */
    internal suspend fun executeAdmitted(
        call: ProviderEvent.ToolCall,
        replayableRead: Boolean,
        objectiveDigest: String?,
        executorDigest: String?,
        dispatch: suspend () -> AgentToolResult
    ): AgentToolResult {
        val intent = buildJsonObject {
            put("schema", "engine21.admission.v1")
            put("scope", combinedDigest(binding))
            put("operation", operationHash(call))
            put("read", replayableRead)
            objectiveDigest?.let { put("objective", it) }
            executorDigest?.let { put("executor", it) }
        }
        var freshClaim = false
        var fence = 0L
        var originalAttempt: String? = null
        val restored = locked {
            val state = read()
            val entry = requireNotNull(state.entries[call.callId])
            require(entry.call.event() == call) { "Tool checkpoint call identity changed before dispatch." }
            when {
                entry.result != null -> entry.result.restore(call.callId)
                coordination.activeClaims.containsKey(call.callId) -> ToolResultEnvelope.error(call.callId, "TOOL_EXECUTION_IN_PROGRESS", "This operation already has an active execution owner. Its result will be retained; no concurrent attempt was dispatched.")
                entry.started && (!replayableRead || entry.admission != intent) -> {
                    val operation = operationHash(call)
                    val refusal = AgentToolResult(
                        call.callId,
                        ToolResultContent.Text("Execution was interrupted after the operation was reserved. Its outcome is unknown. Check the original operation before continuing. This call was not dispatched again."),
                        true,
                        sharedResult = true,
                        errorCode = "TOOL_OUTCOME_UNKNOWN",
                        dispatched = false,
                        executionReceipt = buildJsonObject {
                            put("dispatched", false)
                            put("requires_reconciliation", true)
                            put("reconciliation_original_code", "TOOL_OUTCOME_UNKNOWN")
                            put("failed_stage", "tool_recovery_precheck")
                        }
                    )
                    ObservedExecutionOutcome.withLineage(
                        refusal,
                        operation,
                        combinedDigest("$operation:refusal:${entry.dispatchFence}"),
                        originalAttemptHash = entry.originalAttemptHash,
                        parentAttemptHash = if (entry.dispatchFence > 0) combinedDigest("$operation:${entry.dispatchFence}") else null
                    )
                }
                else -> {
                    freshClaim = !entry.started
                    // Preserve the earlier unknown claim before retrying a read.
                    // Its charge is independent of this attempt's dispatch receipt
                    // and survives a second interruption or a retained local refusal.
                    check(entry.dispatchFence in 0 until Long.MAX_VALUE) { "Tool dispatch ownership fence exhausted." }
                    fence = entry.dispatchFence + 1
                    originalAttempt = if (freshClaim) combinedDigest("${operationHash(call)}:$fence") else entry.originalAttemptHash
                    write(state.copy(entries = state.entries + (call.callId to entry.copy(started = true, interruptedDispatchClaim = entry.interruptedDispatchClaim || entry.started, dispatchFence = fence, originalAttemptHash = originalAttempt, admission = intent))))
                    coordination.activeClaims[call.callId] = fence
                    null
                }
            }
        }
        if (restored != null) return restored
        return try {
            withContext(DispatchClaim(this, call, freshClaim, fence)) {
                val observed = dispatch()
                val operation = operationHash(call)
                val lineage = ObservedExecutionOutcome.withLineage(
                    observed,
                    operation,
                    combinedDigest("$operation:$fence"),
                    originalAttemptHash = originalAttempt,
                    parentAttemptHash = if (!freshClaim && fence > 1) combinedDigest("$operation:${fence - 1}") else null
                )
                val result = lineage.copy(
                    executionReceipt = JsonObject(
                        lineage.executionReceipt.orEmpty() + buildJsonObject {
                            put("admission_digest", ToolContractFingerprint.exact(intent))
                            put("attempt_sequence", fence)
                            put("ownership_fence", fence)
                        }
                    )
                )
                withContext(NonCancellable) { saveResult(call, result, claimed = true) }
                result
            }
        } finally {
            withContext(NonCancellable) {
                locked { if (coordination.activeClaims[call.callId] == fence) coordination.activeClaims.remove(call.callId) }
            }
        }
    }

    private fun operationHash(call: ProviderEvent.ToolCall): String = combinedDigest(binding + ":" + call.callId + ":" + call.name + ":" + dev.chungjungsoo.gptmobile.data.permissions.ScopedToolGrant.canonicalHash(call.arguments))

    suspend fun complete(call: ProviderEvent.ToolCall, result: AgentToolResult) {
        // The question is already durable in GitHubChatDecisions. Keep the
        // original invocation queued so the saved answer is delivered on resume.
        // A pending choice is neither a completed operation nor an uncertain write.
        if (call.name == dev.chungjungsoo.gptmobile.data.agent.tool.GitHubDecisionTool.NAME &&
            result.errorCode == dev.chungjungsoo.gptmobile.data.agent.tool.GitHubDecisionTool.PENDING
        ) {
            return
        }
        saveResult(call, result, claimed = false)
    }

    private suspend fun saveResult(call: ProviderEvent.ToolCall, result: AgentToolResult, claimed: Boolean) {
        val claim = currentCoroutineContext()[DispatchClaim]
        // Replay is bounded separately from the authoritative Research/ToolEvent evidence stores.
        // Compaction and JSON encoding depend only on this immutable result. They
        // must not hold the dispatch/checkpoint mutex while other tools finish.
        val saved = withContext(Dispatchers.Default) {
            val content = GitHubReplayRecovery.checkpointPage(call, result) ?: ToolExchangeCompactor.compact(
                listOf(AgentToolExchange(listOf(call), listOf(result.copy(traceContent = null, retainedContent = null)))),
                4096,
                4096
            ).single().results.single().content
            val body = when (content) {
                is ToolResultContent.Json -> content.value.toString()
                is ToolResultContent.Text -> content.text
                is ToolResultContent.ResourceLinks -> content.links.joinToString("\n") { it.uri }
            }
            Result(
                body, content is ToolResultContent.Json, result.isError, result.dispatched, result.errorCode,
                result.toolCallBudgetExhausted, result.outputBudgetExhausted, result.executionReceipt,
                ToolHandoffReceipt.sourceHash(result),
                dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest(body),
                result.outputBudgetScope
            )
        }
        locked {
            val state = read()
            val entry = requireNotNull(state.entries[call.callId])
            require(entry.call.event() == call && result.callId == call.callId) { "Tool receipt does not match the checkpointed call." }
            // Revalidate ownership after preparation. A concurrent receipt, deletion
            // or unclaimed completion must never replace the first durable result.
            if (entry.result != null || (entry.started && !claimed)) return@locked
            if (claimed) {
                require(claim != null && claim.owner === this && claim.call == call && claim.fence == entry.dispatchFence && coordination.activeClaims[call.callId] == claim.fence) { "Tool result lost its original dispatch owner; reconcile the retained operation." }
            }
            val observed = if (saved.canProveDelivery() && saved.dispatched) result.executionReceipt else null
            val operation = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(call.name)
            val action = (call.arguments["action"] as? JsonPrimitive)?.content
            val prSource = operation == "github_pr" || call.name == "github" && action in setOf("create_pull_request", "get_pull_request", "update_pull_request")
            val payload = if (prSource) ToolResultEnvelope.element(result.content) as? JsonObject else null
            val pr = (payload?.get("pull_request_number") as? JsonPrimitive)?.intOrNull
                ?: ((payload?.get("pull_request") as? JsonObject)?.get("number") as? JsonPrimitive)?.intOrNull
                ?: if (operation == "github_pr") (payload?.get("number") as? JsonPrimitive)?.intOrNull else null
            val job = state.jobContext?.let { context ->
                if (observed == null) {
                    context
                } else {
                    context.copy(
                        pullRequest = pr?.takeIf { it > 0 } ?: context.pullRequest,
                        lastVerifiedReceipt = buildJsonObject {
                            put("callId", call.callId)
                            put("tool", call.name)
                            put("execution", observed)
                        }
                    )
                }
            }
            write(state.copy(entries = state.entries + (call.callId to entry.copy(result = saved)), jobContext = job))
        }
    }
    suspend fun finish() = locked {
        val state = read()
        require(state.pending.none { id -> state.entries.getValue(id).let { !it.started && it.result == null } }) {
            "Cannot finish while checkpointed calls remain queued."
        }
        if (state.pending.isNotEmpty()) write(state.copy(pending = emptyList()))
    }
    companion object {
        private const val MAX_STATE_BYTES = 32 * 1024 * 1024
        private val coordinations = ConcurrentHashMap<String, Coordination>()
        private val deleted = ConcurrentHashMap.newKeySet<String>()
        fun forTurn(directory: File, chatId: Int, binding: String, persistent: Boolean, jobContext: ToolBatchJobContext? = null, expectedProviderEvidenceDigest: String? = null, expectedProviderJournalDigest: String? = null): ToolBatchCheckpoint = ToolBatchCheckpoint(if (persistent) File(directory, "tool-batches/$chatId/${combinedDigest(binding)}.json") else null, binding, jobContext, expectedProviderEvidenceDigest, expectedProviderJournalDigest)

        /**
         * Older output checkpoints did not retain their receipt-journal key. Recover
         * only a unique, settled journal with the exact protected provider evidence.
         * The caller still validates current dispatch and saved-evidence authority.
         */
        internal suspend fun legacyProviderBinding(
            directory: File,
            chatId: Int,
            scope: String,
            expected: dev.chungjungsoo.gptmobile.data.network.GitHubProviderCheckpoint,
            checkpoint: JsonObject
        ): String? = withContext(Dispatchers.IO) {
            if (!scope.startsWith("$chatId:") || scope.length > 1024 || !expected.matches(checkpoint)) return@withContext null
            val context = checkpoint["context"] as? JsonObject ?: return@withContext null
            if (context["task_binding"] != JsonPrimitive(expected.binding) || "tool_checkpoint_binding" in context) return@withContext null
            (checkpoint["provider_evidence_digest"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?.takeIf { it.matches(Regex("[a-f0-9]{64}")) } ?: return@withContext null
            val folder = File(directory, "tool-batches/$chatId")
            val entries = folder.listFiles()?.filter { it.name.matches(Regex("[a-f0-9]{64}\\.json(?:\\.bak)?")) } ?: return@withContext null
            // An incomplete scan cannot establish uniqueness. Large or malformed
            // legacy inventories require explicit recovery instead of a guessed key.
            if (entries.size > 256 || entries.sumOf { it.length() } > 32L * 1024 * 1024) return@withContext null
            if (entries.any { !it.isFile || it.canonicalFile.parentFile != folder.canonicalFile }) return@withContext null
            val files = entries.map { File(folder, it.name.removeSuffix(".bak")) }.distinctBy { it.name }
            var inspectedBytes = 0L
            var matched: String? = null
            for (file in files) {
                if (file.canonicalFile.parentFile != folder.canonicalFile) return@withContext null
                val stored = coordinations.computeIfAbsent(file.absolutePath) { Coordination() }.mutex.withLock {
                    if (file.absolutePath in deleted) return@withLock null
                    inspectedBytes += maxOf(file.length(), File(file.path + ".bak").length()) + maxOf(File(file.path + ".journal").length(), File(file.path + ".journal.bak").length())
                    if (inspectedBytes > 32L * 1024 * 1024) return@withLock null
                    runCatching {
                        val reader = ToolBatchCheckpoint(file, "")
                        AtomicFile(file).openRead().bufferedReader().use { reader.json.decodeFromString<State>(it.readText()) }
                    }.getOrNull()
                } ?: return@withContext null
                val retained = stored.binding
                if (!retained.startsWith("$scope:") || retained.length > 4096) continue
                if (file.name != "${combinedDigest(retained)}.json") return@withContext null
                val candidate = ToolBatchCheckpoint(file, retained)
                val settled = try {
                    candidate.locked { candidate.read() }
                } catch (_: Exception) {
                    return@withContext null
                }
                if (settled.entries.values.any { it.result == null }) continue
                val receipts = candidate.run { settled.journalReceipts() }
                if (receipts.isEmpty() || receipts.any { it.requiresReconciliation }) continue
                if ("completed_results" !in checkpoint && !candidate.run { settled.provesInvocationIdentities() }) continue
                if (GitHubProviderReplayEvidence.reconciledJournalDigest(checkpoint, receipts) == null) continue
                if (matched != null) return@withContext null
                matched = retained
            }
            matched
        }

        suspend fun deleteChat(directory: File, chatId: Int) = withContext(Dispatchers.IO) {
            val folder = File(directory, "tool-batches/$chatId")
            val files = (folder.listFiles().orEmpty().toList() + coordinations.keys.filter { it.startsWith(folder.absolutePath + File.separator) }.map(::File))
                .map { File(it.path.substringBefore(".json") + ".json") }.distinctBy { it.absolutePath }
            files.forEach { file ->
                val shared = coordinations.computeIfAbsent(file.absolutePath) { Coordination() }
                shared.mutex.withLock {
                    deleted += file.absolutePath
                    AtomicFile(file).delete()
                    AtomicFile(File(file.path + ".journal")).delete()
                    AtomicFile(File(file.path + ".journal.head")).delete()
                    dev.chungjungsoo.gptmobile.data.github.GitHubRetryAllowance.delete(File(file.path + ".retry"))
                    shared.generation++
                }
            }
        }
    }
}
