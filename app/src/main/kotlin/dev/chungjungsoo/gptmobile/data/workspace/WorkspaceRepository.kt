package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.context.ContextPlan
import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.diagnostics.withMeasuredCheckpointTransaction
import dev.chungjungsoo.gptmobile.data.github.gitHubWorkTiming
import dev.chungjungsoo.gptmobile.data.privacy.allowsRequestHistory
import dev.chungjungsoo.gptmobile.data.rag.FactRecall
import dev.chungjungsoo.gptmobile.data.security.DiagnosticRedactor
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Singleton
class WorkspaceRepository @Inject constructor(val database: ChatDatabaseV2, private val vault: dev.chungjungsoo.gptmobile.data.security.SecretVault) {
    val dao = database.workspaceDao()
    val records = dao.observe()
    private val protectedBodyLeases = synchronized(protectedWriteLocks) { protectedWriteLocks.getOrPut(database) { ProtectedCheckpointBodyStore.Leases() } }
    private val protectedBodies = ProtectedCheckpointBodyStore(protectedBodyLeases, vault::read, vault::put, vault::delete) { chat, reference ->
        dao.protectedReferenceInUse(chat, kotlinx.serialization.json.JsonPrimitive(reference).toString())
    }
    private val protectedReadCache = ProtectedCheckpointReadCache()
    private val protectedReadMemoryOwner = dev.chungjungsoo.gptmobile.data.diagnostics.IntelligenceMemoryOwner(protectedReadCache::releaseOptionalMemory).also {
        dev.chungjungsoo.gptmobile.data.diagnostics.IntelligenceMemoryPressure.register(it)
    }
    private val protectedReader = ProtectedCheckpointReader(protectedReadCache, vault::read, vault::recordRevision)
    private val protectedPhases = dev.chungjungsoo.gptmobile.data.github.GitHubEvidencePhase(
        trace = { kind ->
            dev.chungjungsoo.gptmobile.data.diagnostics.CombinedOperationTrace.begin(
                "protected_checkpoint_${kind.name.lowercase(java.util.Locale.ROOT)}",
                dev.chungjungsoo.gptmobile.data.diagnostics.CombinedOperationOwner(screen = "Workspace")
            )?.let { token -> { dev.chungjungsoo.gptmobile.data.diagnostics.CombinedOperationTrace.end(token) } }
        },
        observe = { span -> dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("ProtectedCheckpointPhase", span.toString()) }
    )
    private data class SearchOutcome(val category: String, val messageId: Int?)
    private val outcomeCache = object : LinkedHashMap<OutcomeRecordKey, SearchOutcome>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<OutcomeRecordKey, SearchOutcome>?) = size > 4096
    }

    /** Search protected evidence on demand, newest saved observation first. No source or chat text is indexed outside the vault. */
    internal suspend fun chatsByOutcome(kind: String, candidates: Set<Int>): Map<Int, Int?> {
        val matches = linkedMapOf<Int, Int?>()
        var beforeRow = Long.MAX_VALUE
        while (matches.size < candidates.size) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val keys = dao.outcomeEvidenceKeys(beforeRow)
            if (keys.isEmpty()) break
            for (key in keys) {
                if (key.chatId !in candidates || key.chatId in matches) continue
                val match = synchronized(outcomeCache) { outcomeCache[key] } ?: protectedSynthesisCheckpoint(key.id)?.let {
                    val value = SearchOutcome(dev.chungjungsoo.gptmobile.data.github.GitHubSavedOutcome.category(it).orEmpty(), key.messageId ?: dev.chungjungsoo.gptmobile.data.github.GitHubSavedOutcome.messageId(it, key.chatId))
                    synchronized(outcomeCache) { outcomeCache[key] = value }
                    value
                }
                if (match?.category == kind) matches[key.chatId] = match.messageId
            }
            beforeRow = keys.last().storedRow
        }
        return matches
    }

    /** Decrypt bounded, current task snapshots only when the conversation's receipts are opened. */
    internal suspend fun conversationWork(chatId: Int, decisions: List<dev.chungjungsoo.gptmobile.data.github.GitHubChatDecision> = emptyList(), observedAtMillis: Long = System.currentTimeMillis()): dev.chungjungsoo.gptmobile.data.github.GitHubConversationWork = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val keys = dao.recentTaskContracts(chatId)
        val tasks = keys.take(24).map { key ->
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val binding = key.removePrefix("github-evidence:").removeSuffix(":task_contract")
            if (binding.matches(Regex("[a-f0-9]{64}"))) {
                val suffix = dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest(binding).take(24)
                val snapshot = "github-evidence:$binding:verification_current_$suffix"
                val verdict = protectedSynthesisCheckpoint(snapshot)?.takeIf { it["binding"] == kotlinx.serialization.json.JsonPrimitive(binding) }
                val contract = protectedSynthesisCheckpoint(key)?.takeIf { it["binding"] == kotlinx.serialization.json.JsonPrimitive(binding) }
                val runState = dao.taskSnapshotRunState(chatId, snapshot, key)
                val measurement = dev.chungjungsoo.gptmobile.data.github.GitHubWorkMeasurement.from(verdict, runState)
                val snapshotRecord = dao.get(snapshot)
                val incidentAvailable = if (runState in setOf("BLOCKED", "PARTIAL", "FAILED", "INTERRUPTED", "EVIDENCE_MISSING")) {
                    val run = snapshotRecord?.runId ?: dao.get(key)?.runId
                    val incident = run?.let { protectedSynthesisCheckpoint("github-evidence:$binding:" + dev.chungjungsoo.gptmobile.data.github.GitHubRunIncident.key(it)) }
                    run != null &&
                        incident?.get("schema") == kotlinx.serialization.json.JsonPrimitive("github.run-incident.v1") &&
                        incident["run_id"] == kotlinx.serialization.json.JsonPrimitive(run) &&
                        (incident["stop_reason"] != null || incident["error_code"] != null)
                } else {
                    null
                }
                measurement.copy(timing = gitHubWorkTiming(chatId, binding, contract, decisions, measurement, snapshotRecord?.updatedAt, observedAtMillis), terminalIncidentAvailable = incidentAvailable)
            } else {
                dev.chungjungsoo.gptmobile.data.github.GitHubWorkMeasurement.from(null)
            }
        }
        dev.chungjungsoo.gptmobile.data.github.GitHubConversationWork(tasks, keys.size > 24)
    }

    val json = Json { ignoreUnknownKeys = true }

    @kotlinx.serialization.Serializable
    private data class PendingMemorySkip(val afterId: Int, val facts: Set<String>)

    private suspend fun persistentExclusions(chatId: Int): ContextExclusions =
        dao.get("exclusions:$chatId")?.let { json.decodeFromString<ContextExclusions>(it.payload) } ?: ContextExclusions()

    private suspend fun pendingSkip(chatId: Int): PendingMemorySkip? =
        dao.get("skip-memory:$chatId")?.let { json.decodeFromString<PendingMemorySkip>(it.payload) }

    // Bind to the first new user message, even if a different destination or a later turn prepares first.
    // This runs inside the calling transaction. Bound skips remain immutable for retries and restarts.
    private suspend fun bindPendingSkip(chatId: Int): PendingMemorySkip? {
        val pending = pendingSkip(chatId) ?: return null
        val first = database.messageDao().userAfter(chatId, pending.afterId, 0) ?: return pending
        dao.save(WorkspaceRecord("skip-memory:$chatId:$first", "exclusions", "Skipped for this message", json.encodeToString(pending), chatId))
        dao.delete("skip-memory:$chatId")
        return null
    }

    suspend fun exclusions(chatId: Int, messageId: Int = 0): ContextExclusions {
        if (chatId <= 0) return ContextExclusions()
        if (messageId <= 0) return persistentExclusions(chatId)
        if (pendingSkip(chatId) != null) database.withMeasuredCheckpointTransaction { bindPendingSkip(chatId) }
        val muted = persistentExclusions(chatId)
        val skipped = dao.get("skip-memory:$chatId:$messageId") ?: return muted
        return muted.copy(facts = muted.facts + json.decodeFromString<PendingMemorySkip>(skipped.payload).facts)
    }

    suspend fun skipMemoryOnce(chatId: Int, fact: String) = database.withMeasuredCheckpointTransaction {
        require(chatId > 0 && fact.isNotBlank())
        val pending = bindPendingSkip(chatId) ?: PendingMemorySkip(database.messageDao().latestUserId(chatId), emptySet())
        val next = pending.copy(facts = pending.facts + fact)
        dao.save(WorkspaceRecord("skip-memory:$chatId", "exclusions", "Skip on next message", json.encodeToString(next), chatId))
    }

    internal suspend fun pendingMemorySkips(chatId: Int): Set<String> = database.withMeasuredCheckpointTransaction {
        bindPendingSkip(chatId)?.facts.orEmpty()
    }

    private suspend fun saveExclusions(chatId: Int, value: ContextExclusions) =
        dao.save(WorkspaceRecord("exclusions:$chatId", "exclusions", "Conversation exclusions", json.encodeToString(value), chatId))

    suspend fun muteMemory(chatId: Int, fact: String, muted: Boolean = true) = database.withMeasuredCheckpointTransaction {
        require(chatId > 0 && fact.isNotBlank())
        val old = persistentExclusions(chatId)
        saveExclusions(chatId, old.copy(facts = if (muted) old.facts + fact else old.facts - fact))
    }

    internal suspend fun excludeSources(chatId: Int, attachment: String?, documents: Boolean) = database.withMeasuredCheckpointTransaction {
        val old = persistentExclusions(chatId)
        saveExclusions(chatId, old.copy(attachments = old.attachments + listOfNotNull(attachment), documents = old.documents || documents))
    }

    suspend fun exclude(chatId: Int, value: ContextExclusions) = database.withMeasuredCheckpointTransaction {
        if (value == ContextExclusions()) {
            bindPendingSkip(chatId)
            dao.delete("skip-memory:$chatId")
        }
        saveExclusions(chatId, value)
    }

    private suspend fun requestHistoryAllowed(chatId: Int): Boolean =
        chatId > 0 &&
            !dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active() &&
            database.chatRoomDao().getChatRoom(chatId).allowsRequestHistory()

    /** A privacy change during preparation must win over the pending snapshot. */
    private suspend fun saveRequestHistory(chatId: Int, record: WorkspaceRecord): Boolean = database.withMeasuredCheckpointTransaction {
        if (!requestHistoryAllowed(chatId)) return@withMeasuredCheckpointTransaction false
        dao.save(record)
        true
    }

    suspend fun recordContext(chatId: Int, runId: String, platform: PlatformV2, plan: ContextPlan, turns: List<ConversationTurn>, facts: FactRecall, documents: String, reasoning: Boolean?, delegation: Boolean) {
        if (!requestHistoryAllowed(chatId)) return
        val receipt = ContextReceipt(platform.uid, platform.model, turns.flatMap { listOfNotNull(it.userMessage.id, it.assistantMessage?.id) }, facts.facts.associate { it.id to listOf(it.fact.entity.name, it.fact.relation.relationType, it.fact.target.name).joinToString(" ").take(1000) }, DiagnosticRedactor.redact(documents).take(16000), plan.tools.map { it.name }, turns.flatMap { it.userMessage.attachments + it.assistantMessage?.attachments.orEmpty() }.map { it.filePathForDisplay }.distinct(), digest(platform.systemPrompt.orEmpty()), plan.notice, plan.outputTokens, reasoning, delegation, digest(platform.systemPrompt.orEmpty() + turns.joinToString { it.userMessage.toString() + it.assistantMessage.toString() } + plan.tools.joinToString()))
        val id = UUID.randomUUID().toString()
        val reference = "workspace-memory-$chatId-$id"
        val hasPrivateContext = receipt.facts.isNotEmpty() || receipt.documents.isNotBlank()
        if (hasPrivateContext) {
            val bytes = json.encodeToString(receipt).encodeToByteArray()
            try {
                vault.put(reference, bytes)
            } finally {
                bytes.fill(0)
            }
        }
        val metadata = if (hasPrivateContext) receipt.copy(facts = receipt.facts.mapValues { "Encrypted memory · ${it.key}" }, documents = "Protected document context. Restore the Memory section to recover source excerpts.", protectedReference = reference) else receipt
        val saved = saveRequestHistory(chatId, WorkspaceRecord(id, "context", "${platform.name} · assembled request", json.encodeToString(metadata), chatId, runId))
        if (!saved && hasPrivateContext) vault.delete(reference)
    }

    /** Debug request snapshots require an ordinary saved conversation. */
    suspend fun recordDebugRequest(
        chatId: Int,
        runId: String,
        kind: String,
        platform: PlatformV2,
        turns: List<ConversationTurn>,
        tools: List<dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition>,
        constraints: dev.chungjungsoo.gptmobile.data.agent.provider.RequestConstraints
    ) {
        if (chatId <= 0 || !dev.chungjungsoo.gptmobile.data.diagnostics.LocalDiagnosticsPolicy.enabled) return
        if (!requestHistoryAllowed(chatId)) return
        val body = kotlinx.serialization.json.buildJsonObject {
            put("runId", kotlinx.serialization.json.JsonPrimitive(runId))
            put("requestKind", kotlinx.serialization.json.JsonPrimitive(kind))
            put("profileUid", kotlinx.serialization.json.JsonPrimitive(platform.uid))
            put("model", kotlinx.serialization.json.JsonPrimitive(platform.model))
            put("system", kotlinx.serialization.json.JsonPrimitive(platform.systemPrompt.orEmpty()))
            put("outputCap", constraints.outputLimit(platform.maxTokens)?.let { kotlinx.serialization.json.JsonPrimitive(it) } ?: kotlinx.serialization.json.JsonNull)
            put("allowTools", kotlinx.serialization.json.JsonPrimitive(constraints.allowTools))
            put("allowReasoning", kotlinx.serialization.json.JsonPrimitive(constraints.allowReasoning))
            constraints.githubSampling?.let { sampling ->
                put("githubSampling", json.encodeToJsonElement(dev.chungjungsoo.gptmobile.data.github.GitHubSamplingSettings.serializer(), sampling))
                put("samplingStage", kotlinx.serialization.json.JsonPrimitive(dev.chungjungsoo.gptmobile.data.github.GitHubSamplingPolicy.stage(kind).name))
                put("requestedTemperature", platform.temperature?.let { kotlinx.serialization.json.JsonPrimitive(it) } ?: kotlinx.serialization.json.JsonNull)
                put("samplingObservation", kotlinx.serialization.json.JsonPrimitive("REQUESTED_NOT_CONFIRMED"))
            }
            put(
                "turns",
                kotlinx.serialization.json.JsonArray(
                    turns.map { turn ->
                        kotlinx.serialization.json.buildJsonObject {
                            put("user", json.encodeToJsonElement(MessageV2.serializer(), turn.userMessage))
                            put("assistant", turn.assistantMessage?.let { json.encodeToJsonElement(MessageV2.serializer(), it) } ?: kotlinx.serialization.json.JsonNull)
                            put("current", kotlinx.serialization.json.JsonPrimitive(turn.isCurrentTurn))
                        }
                    }
                )
            )
            put(
                "tools",
                kotlinx.serialization.json.JsonArray(
                    tools.map { tool ->
                        kotlinx.serialization.json.buildJsonObject {
                            put("name", kotlinx.serialization.json.JsonPrimitive(tool.name))
                            put("description", kotlinx.serialization.json.JsonPrimitive(tool.description))
                            put("schema", tool.inputSchema)
                        }
                    }
                )
            )
        }
        val safe = dev.chungjungsoo.gptmobile.data.diagnostics.redactChatDebugData(body, listOfNotNull(platform.token))
        saveRequestHistory(chatId, WorkspaceRecord(UUID.randomUUID().toString(), "debug_request", "Assembled request · $kind", safe.toString(), chatId, runId))
    }

    suspend fun synthesisCheckpoint(id: String): kotlinx.serialization.json.JsonObject? =
        dao.get(id)?.payload?.takeIf { it.length <= 1_500_000 }?.let { runCatching { Json.parseToJsonElement(it) as? kotlinx.serialization.json.JsonObject }.getOrNull() }

    suspend fun saveSynthesisCheckpoint(id: String, chatId: Int, runId: String, payload: kotlinx.serialization.json.JsonObject) {
        if (chatId <= 0 || database.chatRoomDao().getChatRoomsByIds(listOf(chatId)).singleOrNull()?.isTemporary != false) return
        val serialized = payload.toString()
        require(serialized.length <= 1_500_000) { "Synthesis checkpoint exceeds retention limit" }
        dao.save(WorkspaceRecord(id, "synthesis_checkpoint", "Combined writing progress", serialized, chatId, runId))
    }

    /** A signed-in task and a single explicit grant share one execution owner across workers. */
    internal suspend fun claimGitHubWindow(binding: String, grant: Int, request: Int, chatId: Int, runId: String): Boolean =
        database.withMeasuredCheckpointTransaction {
            require(binding.matches(Regex("[a-f0-9]{64}")) && grant > 0 && request >= grant)
            val runs = database.agentPersistenceDao()
            val run = runs.rawRecoveryRun(runId) ?: return@withMeasuredCheckpointTransaction false
            val message = runs.rawRecoveryMessage(run.assistantMessageId) ?: return@withMeasuredCheckpointTransaction false
            if (run.status in dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus.terminal || run.chatId != chatId || message.chatId != chatId || message.currentRunId != runId || message.ownershipFence != run.ownershipFence) return@withMeasuredCheckpointTransaction false
            val id = "github-window:$binding:$grant"
            val previous = dao.get(id)
            if (previous != null) {
                if (previous.chatId != chatId || previous.kind != "github_window_owner") return@withMeasuredCheckpointTransaction false
                if (previous.runId == runId) return@withMeasuredCheckpointTransaction true
                val prior = previous.runId?.let { runs.rawRecoveryRun(it) } ?: return@withMeasuredCheckpointTransaction false
                val priorRequest = previous.payload.toIntOrNull() ?: return@withMeasuredCheckpointTransaction false
                if (prior.status == dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus.WAITING_FOR_APPROVAL ||
                    prior.status !in dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus.terminal ||
                    request < priorRequest ||
                    request == priorRequest &&
                    prior.status != dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus.INTERRUPTED
                ) {
                    return@withMeasuredCheckpointTransaction false
                }
            }
            dao.save(WorkspaceRecord(id, "github_window_owner", "GitHub time allowance", request.toString(), chatId, runId))
            true
        }

    /** Each encrypted chunk fits the vault limit. Publish metadata only after all chunks exist. */
    suspend fun saveProtectedSynthesisCheckpoint(id: String, chatId: Int, runId: String, payload: kotlinx.serialization.json.JsonObject, appendOnly: Boolean = false, engineeringMemory: Boolean = false, expectedDigest: String? = null, expectedRunFence: Long? = null): Boolean =
        saveProtectedCheckpointResult(id, chatId, runId, payload, appendOnly, engineeringMemory, expectedDigest, expectedRunFence).requireSaved()

    /** Active controls retain accepted intent without replacing the task's work checkpoint. */
    suspend fun saveIntelligenceRunRevision(revision: dev.chungjungsoo.gptmobile.data.agent.IntelligenceRunRevision, expectedRevision: Int): Boolean {
        val owner = revision.owner
        if (expectedRevision !in 0..1 || revision.revision != expectedRevision + 1) return false
        val id = "intelligence-control:${owner.runId}"
        val prior = protectedSynthesisCheckpoint(id)
        if (expectedRevision == 0 &&
            prior != null ||
            expectedRevision != 0 &&
            prior?.get("revision") != kotlinx.serialization.json.JsonPrimitive(expectedRevision)
        ) {
            return false
        }
        val previous = prior?.let {
            if (revision.action == dev.chungjungsoo.gptmobile.data.agent.IntelligenceRunAction.FINISH_NOW && "outcome" !in it) {
                kotlinx.serialization.json.JsonObject(it + ("outcome" to kotlinx.serialization.json.JsonPrimitive("SUPERSEDED_BY_FINISH")))
            } else {
                it
            }
        }
        return writeProtectedSynthesisCheckpoint(
            id,
            owner.chatId,
            owner.runId,
            revision.receipt(previous),
            expectedDigest = prior?.let { digest(it.toString()) },
            expectedFence = owner.ownershipFence,
            activeIntelligenceOwner = owner,
            expectedAbsent = expectedRevision == 0
        ).requireSaved()
    }

    suspend fun resolveIntelligenceRunRevision(owner: dev.chungjungsoo.gptmobile.data.agent.IntelligenceRunIdentity, revision: Int, outcome: dev.chungjungsoo.gptmobile.data.agent.IntelligenceRunOutcome): Boolean {
        val id = "intelligence-control:${owner.runId}"
        val prior = protectedSynthesisCheckpoint(id) ?: return false
        if (prior["revision"] != kotlinx.serialization.json.JsonPrimitive(revision) ||
            prior["ownership_fence"] != kotlinx.serialization.json.JsonPrimitive(owner.ownershipFence) ||
            "outcome" in prior
        ) {
            return false
        }
        val expectedAction = if (outcome == dev.chungjungsoo.gptmobile.data.agent.IntelligenceRunOutcome.FINISHED_PARTIAL) "FINISH_NOW" else "THINK_DEEPER"
        if (prior["action"] != kotlinx.serialization.json.JsonPrimitive(expectedAction)) return false
        val resolved = kotlinx.serialization.json.JsonObject(prior + ("outcome" to kotlinx.serialization.json.JsonPrimitive(outcome.name)))
        return writeProtectedSynthesisCheckpoint(id, owner.chatId, owner.runId, resolved, expectedDigest = digest(prior.toString()), expectedFence = owner.ownershipFence, activeIntelligenceOwner = owner).requireSaved()
    }

    internal suspend fun saveProtectedCheckpointResult(id: String, chatId: Int, runId: String, payload: kotlinx.serialization.json.JsonObject, appendOnly: Boolean = false, engineeringMemory: Boolean = false, expectedDigest: String? = null, expectedRunFence: Long? = null): ProtectedCheckpointWriteResult =
        writeProtectedSynthesisCheckpoint(id, chatId, runId, payload, appendOnly, engineeringMemory, expectedDigest, expectedRunFence)

    /** Terminal reconciliation is a compare-and-set of the exact saved bytes and their current owner. */
    internal suspend fun finishProviderCheckpoint(
        id: String,
        chatId: Int,
        runId: String,
        fence: Long,
        expectedDigest: String,
        expectedStatus: String,
        payload: kotlinx.serialization.json.JsonObject
    ): Boolean {
        require(expectedDigest.matches(Regex("[a-f0-9]{64}")))
        require(expectedStatus in dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus.terminal)
        return writeProtectedSynthesisCheckpoint(id, chatId, runId, payload, expectedDigest = expectedDigest, expectedFence = fence, expectedStatus = expectedStatus).requireSaved()
    }

    private suspend fun writeProtectedSynthesisCheckpoint(
        id: String,
        chatId: Int,
        runId: String,
        payload: kotlinx.serialization.json.JsonObject,
        appendOnly: Boolean = false,
        engineeringMemory: Boolean = false,
        expectedDigest: String? = null,
        expectedFence: Long? = null,
        expectedStatus: String? = null,
        activeIntelligenceOwner: dev.chungjungsoo.gptmobile.data.agent.IntelligenceRunIdentity? = null,
        expectedAbsent: Boolean = false
    ): ProtectedCheckpointWriteResult {
        if (chatId <= 0 || database.chatRoomDao().getChatRoomsByIds(listOf(chatId)).singleOrNull()?.isTemporary != false) return ProtectedCheckpointWriteResult.Rejected
        val bytes = protectedPhases.measure(dev.chungjungsoo.gptmobile.data.github.GitHubEvidencePhase.Kind.CHECKPOINT_SERIALIZATION) { payload.toString().encodeToByteArray() }
        require(bytes.size <= ProtectedCheckpointBodies.MAXIMUM_BYTES) { "Synthesis checkpoint exceeds retention limit" }
        val payloadDigest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val references = mutableListOf<String>()
        var committed = false
        val recordKind = if (engineeringMemory) {
            "github_engineering_memory"
        } else if (appendOnly) {
            "github_evidence"
        } else {
            "synthesis_checkpoint"
        }
        val writerPhase = if (expectedStatus != null) {
            "TERMINAL_RECONCILIATION"
        } else if (appendOnly) {
            "IMMUTABLE_APPEND"
        } else {
            "CHECKPOINT_REPLACE"
        }
        try {
            protectedPhases.measure(dev.chungjungsoo.gptmobile.data.github.GitHubEvidencePhase.Kind.CHECKPOINT_VAULT_WRITE) {
                val chunks = ProtectedCheckpointBodies.split(payload, bytes)
                val occurrences = mutableMapOf<String, Int>()
                try {
                    for (chunk in chunks) {
                        val hash = ProtectedCheckpointBodies.hash(chunk)
                        val occurrence = occurrences.getOrDefault(hash, 0)
                        occurrences[hash] = occurrence + 1
                        val reference = protectedBodies.acquire(chatId, id, chunk, occurrence)
                        references += reference
                    }
                } finally {
                    chunks.forEach { it.fill(0) }
                }
            }
            val metadata = kotlinx.serialization.json.buildJsonObject {
                put("protectedBodyChunks", kotlinx.serialization.json.JsonArray(references.map { kotlinx.serialization.json.JsonPrimitive(it) }))
                put("digest", kotlinx.serialization.json.JsonPrimitive(payloadDigest))
                put("bodyFormat", kotlinx.serialization.json.JsonPrimitive("CONTENT_ADDRESSED_SCOPED_V1"))
            }
            var previous: kotlinx.serialization.json.JsonObject? = null
            val outcome = protectedPhases.measure(dev.chungjungsoo.gptmobile.data.github.GitHubEvidencePhase.Kind.CHECKPOINT_PUBLICATION) {
                database.withMeasuredCheckpointTransaction {
                    if (database.chatRoomDao().getChatRoomsByIds(listOf(chatId)).singleOrNull()?.isTemporary != false) return@withMeasuredCheckpointTransaction ProtectedCheckpointWriteResult.Rejected
                    val existing = dao.get(id)
                    if (expectedAbsent && existing != null) return@withMeasuredCheckpointTransaction ProtectedCheckpointWriteResult.Rejected
                    previous = existing?.payload?.let { runCatching { Json.parseToJsonElement(it) as? kotlinx.serialization.json.JsonObject }.getOrNull() }
                    // Even an identical payload must not cross conversations or bypass a stale fence.
                    if (existing != null && existing.chatId != chatId) return@withMeasuredCheckpointTransaction ProtectedCheckpointWriteResult.Rejected
                    if (existing != null && existing.kind !in setOf("github_evidence", "github_engineering_memory", "synthesis_checkpoint")) return@withMeasuredCheckpointTransaction ProtectedCheckpointWriteResult.Rejected
                    if (expectedDigest != null && (existing?.runId != runId || existing.chatId != chatId || previous?.get("digest") != kotlinx.serialization.json.JsonPrimitive(expectedDigest))) return@withMeasuredCheckpointTransaction ProtectedCheckpointWriteResult.Rejected
                    if (expectedFence != null || expectedStatus != null) {
                        val run = database.agentPersistenceDao().rawRecoveryRun(runId) ?: return@withMeasuredCheckpointTransaction ProtectedCheckpointWriteResult.Rejected
                        val owner = database.agentPersistenceDao().rawRecoveryMessage(run.assistantMessageId) ?: return@withMeasuredCheckpointTransaction ProtectedCheckpointWriteResult.Rejected
                        if (run.chatId != chatId ||
                            owner.chatId != chatId ||
                            owner.currentRunId != runId ||
                            owner.ownershipFence != run.ownershipFence ||
                            expectedFence != null &&
                            run.ownershipFence != expectedFence ||
                            expectedStatus != null &&
                            run.status != expectedStatus
                        ) {
                            return@withMeasuredCheckpointTransaction ProtectedCheckpointWriteResult.Rejected
                        }
                        if (activeIntelligenceOwner != null &&
                            (
                                run.status != dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus.RUNNING ||
                                    run.assistantMessageId != activeIntelligenceOwner.assistantMessageId ||
                                    run.userMessageId != activeIntelligenceOwner.userMessageId ||
                                    run.profileUid != activeIntelligenceOwner.profileUid ||
                                    database.chatRoomDao().getChatRoomsByIds(listOf(chatId)).singleOrNull()?.privacyModeLocked != false
                                )
                        ) {
                            return@withMeasuredCheckpointTransaction ProtectedCheckpointWriteResult.Rejected
                        }
                    }
                    if (existing != null && (appendOnly || existing.kind == "github_evidence")) {
                        val retained = protectedSynthesisCheckpoint(id)
                        val retainedDigest = retained?.let { digest(it.toString()) }
                        // Compare the actual retained bytes, not just metadata that could outlive its chunks.
                        if (retained == payload && existing.kind == recordKind) return@withMeasuredCheckpointTransaction ProtectedCheckpointWriteResult.AlreadySaved
                        if (engineeringMemory) return@withMeasuredCheckpointTransaction ProtectedCheckpointWriteResult.Rejected
                        return@withMeasuredCheckpointTransaction ProtectedCheckpointWriteResult.Conflict(
                            WorkspaceEvidenceConflict(
                                id,
                                payloadDigest,
                                retainedDigest,
                                if (retained == null) "RETAINED_PAYLOAD_UNAVAILABLE" else "IMMUTABLE_PAYLOAD_CHANGED",
                                recordKind = existing.kind,
                                writerPhase = writerPhase,
                                ownershipFence = expectedFence
                            )
                        )
                    }
                    dao.save(
                        WorkspaceRecord(
                            id,
                            recordKind,
                            if (engineeringMemory) {
                                "Engineering memory"
                            } else if (appendOnly) {
                                "GitHub evidence receipt"
                            } else {
                                "Combined inspection progress"
                            },
                            metadata.toString(),
                            chatId,
                            runId
                        )
                    )
                    ProtectedCheckpointWriteResult.Stored
                }
            }
            committed = outcome == ProtectedCheckpointWriteResult.Stored
            if (!committed) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    references.forEach { reference -> protectedBodies.prune(chatId, reference) }
                }
                return outcome
            }
            // The owner reads a replaced projection back before its next save. Immutable receipts stay cold.
            if (recordKind == "synthesis_checkpoint") retainWrittenProjection(chatId, id, metadata, payload, bytes.size)
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                ((previous?.get("protectedBodyChunks") ?: previous?.get("protectedChunks")) as? kotlinx.serialization.json.JsonArray).orEmpty().forEach {
                    (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.let { reference ->
                        if (reference.startsWith("workspace-memory-$chatId-")) protectedBodies.prune(chatId, reference)
                    }
                }
            }
            return outcome
        } catch (error: Exception) {
            // Unpublished chunks are safe to remove; a published record must remain readable.
            if (!committed) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    // Cancellation can arrive after Room committed but before it returned.
                    // Keep chunks if publication cannot be ruled out from the retained row.
                    val published = runCatching {
                        val retained = dao.get(id)?.payload ?: return@runCatching false
                        val manifest = Json.parseToJsonElement(retained) as? kotlinx.serialization.json.JsonObject
                        val chunks = (manifest?.get("protectedBodyChunks") ?: manifest?.get("protectedChunks")) as? kotlinx.serialization.json.JsonArray
                        chunks?.any { (it as? kotlinx.serialization.json.JsonPrimitive)?.content in references } ?: true
                    }.getOrDefault(true)
                    if (!published) references.forEach { reference -> protectedBodies.prune(chatId, reference) }
                }
            }
            throw error
        } finally {
            bytes.fill(0)
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                for (reference in references) protectedBodies.release(chatId, reference)
            }
        }
    }

    /** The row is already committed, so a failed optional copy only costs the next read a decryption. */
    private suspend fun retainWrittenProjection(chatId: Int, id: String, metadata: kotlinx.serialization.json.JsonObject, value: kotlinx.serialization.json.JsonObject, size: Int) {
        try {
            protectedReader.retainWritten(chatId, id, metadata, value, size)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            protectedReadCache.clear()
        }
    }

    suspend fun protectedSynthesisCheckpoint(id: String): kotlinx.serialization.json.JsonObject? {
        val record = dao.get(id) ?: return null
        val chatId = record.chatId ?: return null
        val metadata = runCatching { Json.parseToJsonElement(record.payload) as? kotlinx.serialization.json.JsonObject }.getOrNull() ?: return null
        var cacheHit = false
        return protectedPhases.measure(dev.chungjungsoo.gptmobile.data.github.GitHubEvidencePhase.Kind.PROTECTED_LOAD, observedCacheHit = { cacheHit }) {
            protectedReader.read(chatId, id, metadata, cacheHit = { cacheHit = true }) {
                dao.get(id) == record && database.chatRoomDao().getChatRoomsByIds(listOf(chatId)).singleOrNull()?.isTemporary == false
            }
        }
    }

    /** Reconstruct an exported continuation only from the exact still-authorized protected row. */
    internal suspend fun diagnosticContinuation(
        chatId: Int,
        recordId: String,
        reference: kotlinx.serialization.json.JsonObject,
        credentials: List<String>,
        offset: Int = 0,
        beforeRead: suspend () -> Unit = {}
    ): kotlinx.serialization.json.JsonObject? {
        beforeRead()
        if (reference["parent_record_id_sha256"] != kotlinx.serialization.json.JsonPrimitive(digest(recordId))) return null
        val record = dao.get(recordId) ?: return null
        if (record.chatId != chatId || chatId <= 0 || record.kind !in setOf("github_evidence", "synthesis_checkpoint")) return null
        val metadata = runCatching { Json.parseToJsonElement(record.payload) as? kotlinx.serialization.json.JsonObject }.getOrNull() ?: return null
        val expected = (metadata["digest"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return null
        if (reference["parent_source_sha256"] != kotlinx.serialization.json.JsonPrimitive(expected)) return null
        suspend fun current() = dao.get(recordId) == record && database.chatRoomDao().getChatRoomsByIds(listOf(chatId)).singleOrNull()?.isTemporary == false
        if (!current()) return null
        val source = protectedSynthesisCheckpoint(recordId) ?: return null
        beforeRead()
        if (!current()) return null
        val previousValue = (reference["expected_value_sha256"] as? kotlinx.serialization.json.JsonPrimitive)?.content
        val resolved = WorkspaceDiagnosticReferences.resolvePage(source, expected, reference, offset, previousValue) { dev.chungjungsoo.gptmobile.data.diagnostics.redactChatDebugData(it, credentials) } ?: return null
        beforeRead()
        return resolved.takeIf { current() }
    }

    /** Diagnostic review entry point: select the exact exported row inside the chosen chat. */
    internal suspend fun diagnosticContinuation(chatId: Int, reference: kotlinx.serialization.json.JsonObject, credentials: List<String>, offset: Int = 0): kotlinx.serialization.json.JsonObject? {
        val rowId = (reference["parent_row_id"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        val recordId = database.openHelper.readableDatabase.query(
            androidx.sqlite.db.SimpleSQLiteQuery("SELECT id FROM workspace_records WHERE rowid = ? AND chatId = ?", arrayOf<Any>(rowId, chatId))
        ).use { if (it.moveToFirst()) it.getString(0) else null } ?: return null
        return diagnosticContinuation(chatId, recordId, reference, credentials, offset)
    }

    /** Diagnostic-only bounded hydration; the caller has already measured this row in SQLite. */
    internal suspend fun diagnosticPayload(
        chatId: Int,
        recordId: String,
        kind: String,
        storedPayload: String,
        maximumBytes: Int,
        beforeRead: suspend () -> Unit,
        omitted: (String) -> Unit,
        projector: dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticValueProjector? = null,
        timings: dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticCaptureTimings? = null,
        reuse: WorkspaceDiagnosticReuse? = null,
        allowOversizeProjection: Boolean = true
    ): WorkspaceDiagnosticPayload {
        if (kind !in setOf("context", "github_evidence", "synthesis_checkpoint", "github_engineering_memory")) {
            return WorkspaceDiagnosticPayload(false)
        }
        if (storedPayload.length > maximumBytes || dev.chungjungsoo.gptmobile.data.diagnostics.diagnosticJsonShapeFailure(storedPayload) != null) {
            return WorkspaceDiagnosticPayload(true, omissionReason = "PROTECTED_METADATA_LIMIT")
        }
        val metadata = try {
            Json.parseToJsonElement(storedPayload) as? kotlinx.serialization.json.JsonObject
        } catch (_: IllegalArgumentException) {
            null
        } ?: return WorkspaceDiagnosticPayload(false)
        return readWorkspaceDiagnosticPayload(
            chatId,
            metadata,
            maximumBytes,
            beforeRead,
            authorized = {
                database.openHelper.readableDatabase.query(
                    androidx.sqlite.db.SimpleSQLiteQuery(
                        "SELECT EXISTS(SELECT 1 FROM workspace_records w JOIN chats_v2 c ON c.chat_id = w.chatId " +
                            "WHERE w.id = ? AND w.chatId = ? AND w.kind = ? AND w.payload = ? AND c.is_temporary = 0)",
                        arrayOf<Any?>(recordId, chatId, kind, storedPayload)
                    )
                ).use { it.moveToFirst() && it.getInt(0) == 1 }
            },
            storedSize = vault::storedSize,
            read = vault::read,
            omitted = omitted,
            projector = projector,
            timings = timings,
            compactOnOversize = allowOversizeProjection &&
                recordId.startsWith("github-evidence:") &&
                listOf(":verification_current_", ":checklist_current_", ":answer_current_").any(recordId::contains),
            reuse = reuse,
            sourceIdentity = "$recordId:$kind:${digest(storedPayload)}",
            revision = vault::recordRevision
        )
    }

    suspend fun readReceipt(entry: WorkspaceRecord): ContextReceipt {
        val metadata = json.decodeFromString<ContextReceipt>(entry.payload)
        val bytes = metadata.protectedReference?.let { vault.read(it) } ?: return metadata
        return try {
            json.decodeFromString(bytes.decodeToString())
        } finally {
            bytes.fill(0)
        }
    }
    suspend fun pin(chatId: Int, pin: ResearchPin) {
        require(pin.url.startsWith("https://") || pin.url.startsWith("http://"))
        require(pin.excerpt.length <= 16000 && pin.claim.length <= 2000)
        dao.save(WorkspaceRecord(UUID.randomUUID().toString(), "evidence", java.net.URI(pin.url).host.orEmpty(), json.encodeToString(pin), chatId))
    }
    companion object {
        private val protectedWriteLocks = java.util.WeakHashMap<ChatDatabaseV2, ProtectedCheckpointBodyStore.Leases>()
        fun digest(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray()).joinToString("") { "%02x".format(it) }
    }
}
