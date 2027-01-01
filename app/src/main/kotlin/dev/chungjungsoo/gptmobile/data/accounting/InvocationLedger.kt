package dev.chungjungsoo.gptmobile.data.accounting

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.withInvocationLineage
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.diagnostics.LocalDiagnosticsPolicy
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString

@Entity(tableName = "model_invocations", indices = [Index("turnKey"), Index("startedAt")])
@kotlinx.serialization.Serializable
data class ModelInvocation(
    @PrimaryKey val id: String,
    val parentRunId: String,
    val turnKey: String,
    val provider: String,
    val model: String,
    val kind: String,
    val inputTokens: Int,
    val outputTokens: Int,
    val estimated: Boolean = true,
    val status: String = "RUNNING",
    val startedAt: Long = System.currentTimeMillis(),
    val durationMs: Long = 0,
    val firstTokenMs: Long? = null,
    val profileUid: String? = null,
    val costMicros: Long? = null,
    val currency: String? = null,
    val priceSource: String? = null,
    @androidx.room.ColumnInfo(defaultValue = "'estimated'") val inputTokenSource: String = "estimated",
    @androidx.room.ColumnInfo(defaultValue = "'estimated'") val outputTokenSource: String = "estimated",
    val finishReason: String? = null,
    val actualRuntime: String? = null,
    val executionPolicyJson: String? = null,
    val consumedAssistInvocationIds: String? = null,
    val requestAdmissionReceipts: String? = null,
    @androidx.room.ColumnInfo(defaultValue = "0") val assistInclusionVerified: Boolean = false,
    val observedInputTokens: Long? = null,
    val observedOutputTokens: Long? = null,
    val usageEvidenceJson: String? = null
)

class TokenAllowanceReached : IllegalStateException("The conversation turn reached its total token allowance.")

@Dao
interface InvocationDao {
    @Upsert suspend fun save(invocation: ModelInvocation)

    @Query("SELECT * FROM model_invocations WHERE id = :id")
    suspend fun byId(id: String): ModelInvocation?

    @Query("SELECT i.* FROM model_invocations i LEFT JOIN agent_runs r ON r.run_id = i.parentRunId WHERE r.chat_id = :chatId OR i.turnKey LIKE CAST(:chatId AS TEXT) || ':%' ORDER BY i.startedAt, i.id")
    suspend fun forChat(chatId: Int): List<ModelInvocation>

    @Query("SELECT i.* FROM model_invocations i LEFT JOIN agent_runs r ON r.run_id = i.parentRunId WHERE r.chat_id = :chatId OR i.turnKey LIKE CAST(:chatId AS TEXT) || ':%' ORDER BY i.startedAt, i.id")
    fun observeForChat(chatId: Int): Flow<List<ModelInvocation>>

    @Query("SELECT * FROM model_invocations WHERE id IN (:ids)")
    suspend fun byIds(ids: List<String>): List<ModelInvocation>

    @Query("SELECT * FROM model_invocations ORDER BY startedAt DESC LIMIT 100")
    fun recent(): Flow<List<ModelInvocation>>

    @Query("SELECT * FROM model_invocations ORDER BY startedAt DESC LIMIT 10000")
    fun statistics(): Flow<List<ModelInvocation>>

    @Query("SELECT COALESCE(SUM(inputTokens + outputTokens), 0) FROM model_invocations WHERE turnKey = :turnKey")
    suspend fun committedTokens(turnKey: String): Long

    @Query("UPDATE model_invocations SET status = 'INTERRUPTED' WHERE status = 'RUNNING'")
    suspend fun recover()

    @Query("DELETE FROM model_invocations")
    suspend fun clear()

    @Query("SELECT COALESCE(SUM(costMicros), 0) FROM model_invocations WHERE turnKey = :turnKey AND currency = :currency")
    suspend fun turnCost(turnKey: String, currency: String): Long

    @Query("SELECT COALESCE(SUM(costMicros), 0) FROM model_invocations WHERE startedAt >= :start AND currency = :currency")
    suspend fun dailyCost(start: Long, currency: String): Long

    @Query("SELECT * FROM model_invocations WHERE turnKey = :turnKey ORDER BY startedAt, id")
    suspend fun forRootBudget(turnKey: String): List<ModelInvocation>

    @Query("SELECT * FROM model_invocations WHERE turnKey = :turnKey AND parentRunId = :runId ORDER BY startedAt, id")
    suspend fun forRun(turnKey: String, runId: String): List<ModelInvocation>

    @Query(
        """SELECT usageEvidenceJson FROM model_invocations
        WHERE turnKey = :turnKey AND parentRunId = :runId AND usageEvidenceJson IS NOT NULL
        AND instr(usageEvidenceJson, '"github_source_delivery":') > 0 ORDER BY startedAt DESC, id DESC LIMIT :limit"""
    )
    suspend fun sourceDeliveryForRun(turnKey: String, runId: String, limit: Int): List<String>

    @Query("SELECT executionPolicyJson FROM model_invocations WHERE turnKey = :turnKey AND executionPolicyJson IS NOT NULL ORDER BY startedAt LIMIT 1")
    suspend fun rootExecutionPolicy(turnKey: String): String?

    @Transaction suspend fun reserve(invocation: ModelInvocation, limit: Int, spend: SpendBudgetSettings = SpendBudgetSettings()) {
        val previous = byId(invocation.id)
        val previousTokens = previous?.takeIf { it.turnKey == invocation.turnKey }?.let { it.inputTokens.toLong() + it.outputTokens } ?: 0
        if (limit != Int.MAX_VALUE && committedTokens(invocation.turnKey) - previousTokens + invocation.inputTokens + invocation.outputTokens > limit) throw TokenAllowanceReached()
        if (spend.enforced && invocation.costMicros == null) throw SpendAllowanceReached("Add a current model price and a finite output cap before using a monetary budget.")
        val cost = invocation.costMicros ?: 0
        val start = java.time.LocalDate.now(java.time.ZoneOffset.UTC).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        val previousTurnCost = previous?.takeIf { it.turnKey == invocation.turnKey && it.currency == spend.currency }?.costMicros ?: 0
        val previousDailyCost = previous?.takeIf { it.startedAt >= start && it.currency == spend.currency }?.costMicros ?: 0
        if (spend.perTurnMicros > 0 && cost > spend.perTurnMicros - turnCost(invocation.turnKey, spend.currency) + previousTurnCost) throw SpendAllowanceReached("The per-turn spending allowance is reserved or exhausted.")
        if (spend.perDayMicros > 0 && cost > spend.perDayMicros - dailyCost(start, spend.currency) + previousDailyCost) throw SpendAllowanceReached("The UTC daily spending allowance is reserved or exhausted.")
        save(invocation)
    }
}

@Singleton
class InvocationLedger @Inject constructor(
    database: ChatDatabaseV2,
    private val settings: dev.chungjungsoo.gptmobile.data.repository.SettingRepository? = null,
    private val combinedBudgets: dev.chungjungsoo.gptmobile.data.agent.CombinedTurnBudgetStore? = null
) {
    val dao = database.invocationDao()
    val recent = dao.recent()
    private val liveRequests = MutableStateFlow<Map<String, ModelInvocation>>(emptyMap())
    val active = liveRequests.asStateFlow()

    // Live observations never replace the database reservations used by the token allowance.
    val diagnostics = combine(recent, active, LocalDiagnosticsPolicy.state) { saved, live, enabled ->
        if (enabled) (live.values + saved.filterNot { it.id in live || it.status == "RUNNING" }).distinctBy { it.id }.sortedByDescending { it.startedAt }.take(100) else emptyList()
    }

    /** Only IDs already linked by this chat's retained stage/job receipts are requested. */
    suspend fun linkedStatistics(ids: Set<String>): List<ModelInvocation> {
        if (ids.isEmpty()) return emptyList()
        val saved = ids.toList().chunked(500).flatMap { dao.byIds(it) }
        return (saved.associateBy { it.id } + active.value.filterKeys { it in ids }).values.toList()
    }

    internal suspend fun sourceDeliveryForRun(turnKey: String, runId: String): List<String> {
        if (!LocalDiagnosticsPolicy.enabled ||
            kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.privacy.PrivateTurn.Key] != null
        ) {
            return emptyList()
        }
        val limit = dev.chungjungsoo.gptmobile.data.github.GitHubClaimSourceDelivery.INVOCATIONS + 1
        val live = active.value.values.asSequence().filter { it.turnKey == turnKey && it.parentRunId == runId }
            .mapNotNull { it.usageEvidenceJson }.filter { "\"github_source_delivery\":" in it }.take(limit).toList()
        return live + dao.sourceDeliveryForRun(turnKey, runId, limit)
    }

    internal suspend fun measuredRunUsage(turnKey: String, runId: String): RunTokenUsage? {
        val records = dao.forRun(turnKey, runId)
        return records.takeIf { it.isNotEmpty() }?.let { RunTokenUsage.from(it) }
    }

    /** Product statistics are available independently of diagnostic logging. */
    fun usageForChat(chatId: Int): Flow<List<ModelInvocation>> = combine(dao.observeForChat(chatId), active) { saved, live ->
        val byId = saved.associateBy { it.id }
        val scoped = live.filterValues { it.turnKey.substringBefore(':') == chatId.toString() || it.id in byId }
        (byId + scoped).values.toList()
    }

    fun diagnosticsForChat(chatId: Int): Flow<List<ModelInvocation>> = combine(dao.observeForChat(chatId), active, LocalDiagnosticsPolicy.state) { saved, live, enabled ->
        if (!enabled) {
            emptyList()
        } else {
            val byId = saved.associateBy { it.id }
            val scoped = live.filterValues { it.turnKey.substringBefore(':') == chatId.toString() || it.id in byId }
            (byId + scoped).values.sortedByDescending { it.startedAt }
        }
    }

    suspend fun recover() {
        // Statistics are user data. Recovery ends abandoned requests without deleting history.
        dao.recover()
    }
    internal fun wrap(
        session: AgentProviderSession,
        parentRunId: String,
        turnKey: String,
        provider: String,
        model: String,
        kind: String,
        inputEstimate: Int,
        outputLimit: Int,
        totalLimit: Int,
        profileUid: String? = null,
        forceAccounting: Boolean = false,
        preparedAssistEvidence: Set<kotlinx.serialization.json.JsonObject> = emptySet(),
        combined: dev.chungjungsoo.gptmobile.data.agent.CombinedExecutionContext? = null,
        taskObjective: dev.chungjungsoo.gptmobile.data.agent.TaskObjectiveLineage? = null,
        preparedSearchEvidence: dev.chungjungsoo.gptmobile.data.network.SearchEvidenceDispatch? = null,
        requiredInstantFixtureEvidence: dev.chungjungsoo.gptmobile.data.network.SearchEvidenceDispatch? = null,
        writerReserve: WriterReserve? = null,
        onInvocation: (String) -> Unit = {}
    ): AgentProviderSession = object : AgentProviderSession by session {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
            val researchTrace = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.research.ResearchStageTrace]
            val researchRoot = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.research.ResearchRootContext]
            val objective = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.TaskObjectiveScope]?.lineage ?: taskObjective
            val features = settings?.getFeatureSettings()
            val spend = features?.spendBudget ?: SpendBudgetSettings()
            val intelligenceRequest = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.IntelligenceRunRequestScope]?.takeIf { session.supportsIntelligenceRunControl }
            val retainAccounting = researchRoot != null || intelligenceRequest != null || researchTrace != null || combined != null || forceAccounting || preparedAssistEvidence.isNotEmpty() || totalLimit != Int.MAX_VALUE || spend.enforced || LocalDiagnosticsPolicy.enabled
            if (!retainAccounting && !LocalDiagnosticsPolicy.enabled) {
                // Response details are product observations, independent of debug
                // history and usage accounting. This context has no run journal owner.
                val observationId = "execution-observation:" + java.util.UUID.randomUUID()
                val dispatch = dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext(emptySet(), invocationId = observationId, taskObjective = objective)
                emitAll(
                    session.streamRound(tools, exchanges).flowOn(dispatch)
                        .withExecutionRequestObservations(observationId, provider, kind, { dispatch.receipts.toList() }, { listOfNotNull(dispatch.latestRejectedRequestReceipt) }, objective)
                )
                return@flow
            }
            val replay = InvocationReplayBudget.estimate(exchanges)
            spend.validate()
            val configured = spend.prices[profileUid]?.takeIf { it.model == model && System.currentTimeMillis() - it.checkedAt in 0..30L * 86400000 }
            val price = if (provider == "LITERT_LM") ModelPrice(model, 0, 0, "On-device inference", System.currentTimeMillis()) else configured
            val controlTokens = intelligenceRequest?.systemInstruction()?.let(dev.chungjungsoo.gptmobile.data.context.ContextBudgetService::estimate) ?: 0
            val estimatedInput = (inputEstimate.toLong() + replay + controlTokens).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val reservedCost = price?.takeIf { provider == "LITERT_LM" || outputLimit > 0 }?.cost(estimatedInput, outputLimit)
            val record = ModelInvocation(
                java.util.UUID.randomUUID().toString(),
                parentRunId,
                combined?.rootBudgetId ?: turnKey,
                provider,
                model,
                kind,
                estimatedInput,
                outputLimit,
                profileUid = profileUid,
                durationMs = 0,
                costMicros = reservedCost, currency = spend.currency, priceSource = price?.let { "${it.source} · ${it.checkedAt}" },
                executionPolicyJson = combined?.takeIf { it.persistBudget }?.let { kotlinx.serialization.json.Json.encodeToString(it) }
            )
            try {
                if (retainAccounting) {
                    val allowedTokens = writerReserve?.helperTokens(totalLimit) ?: totalLimit
                    val allowedSpend = writerReserve?.helperSpend(spend, price) ?: spend
                    dao.reserve(record, allowedTokens, allowedSpend)
                }
            } catch (error: SpendAllowanceReached) {
                if (writerReserve != null || intelligenceRequest != null || kind in setOf("benchmark", "github-progress-summary", "github-read-replan", dev.chungjungsoo.gptmobile.data.github.GitHubRecoveryConsult.ROLE, dev.chungjungsoo.gptmobile.data.github.GitHubRecoveryReadSession.ROLE)) {
                    emit(ProviderEvent.Failed("${error.message} No model request was sent.", errorCode = "POLICY_BLOCKED"))
                } else {
                    emit(ProviderEvent.TextDelta("\n\n${error.message} No model request was sent.", dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.SYSTEM_ERROR)))
                    emit(ProviderEvent.Completed)
                }
                return@flow
            } catch (_: TokenAllowanceReached) {
                if (writerReserve != null || intelligenceRequest != null || kind in setOf("benchmark", "github-progress-summary", "github-read-replan", dev.chungjungsoo.gptmobile.data.github.GitHubRecoveryConsult.ROLE, dev.chungjungsoo.gptmobile.data.github.GitHubRecoveryReadSession.ROLE)) {
                    emit(ProviderEvent.Failed("The request reached its configured token allowance before dispatch. No model request was sent.", errorCode = "POLICY_BLOCKED"))
                } else if (combined != null) {
                    emit(ProviderEvent.Failed("The accepted Combined turn reached its configured total token ceiling before dispatch. Completed evidence is retained."))
                } else {
                    emit(ProviderEvent.TextDelta("\n\nThe response reached its total token allowance. I have paused further model and tool work. Would you like to continue in a new response?", dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage(dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin.SYSTEM_ERROR)))
                    emit(ProviderEvent.Completed)
                }
                return@flow
            }
            val invocationContext = kotlinx.coroutines.currentCoroutineContext()
            val allowSourceTrace = LocalDiagnosticsPolicy.enabled &&
                invocationContext[dev.chungjungsoo.gptmobile.data.privacy.PrivateTurn.Key] == null &&
                invocationContext[dev.chungjungsoo.gptmobile.data.privacy.PrivateDispatchContext] == null
            val sourceTrace = if (allowSourceTrace) {
                dev.chungjungsoo.gptmobile.data.network.GitHubSourceDispatchTrace.capture(exchanges)
            } else {
                null
            }
            // Direct definitions share the opportunistic transport, but have no source packet.
            val sourcedInstant = kind == dev.chungjungsoo.gptmobile.data.agent.InstantParallelReader.ROLE
            val qualifyInstantEvidence = sourcedInstant || requiredInstantFixtureEvidence != null
            val requiredInstantEvidence = if (qualifyInstantEvidence) {
                (requiredInstantFixtureEvidence ?: preparedSearchEvidence)?.sources.orEmpty().filter { it.spanIdentityComplete && it.kind != "DISCOVERY_ONLY" }
                    .takeIf { it.isNotEmpty() }?.let { dev.chungjungsoo.gptmobile.data.network.SearchEvidenceDispatch(it) }
            } else {
                null
            }
            val dispatch = dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext(
                exchanges.flatMap { it.results }.flatMap { it.assistMetadata }.toSet(), parentRunId, record.id, preparedAssistEvidence, researchTrace, sourceTrace, objective,
                researchEnvelope = invocationContext[dev.chungjungsoo.gptmobile.data.research.ResearchEnvelopeScope]?.envelope,
                searchTrace = preparedSearchEvidence?.takeIf { allowSourceTrace },
                requiredSearchTrace = requiredInstantEvidence
            )
            // On-device inference has no HTTP serializer. Bind its configured identity
            // without claiming a network request or generation before the provider runs.
            if (provider == "LITERT_LM" && profileUid != null) dispatch.observeOnDeviceProfile(profileUid, model, kind)
            val combinedAccounting = combined?.let {
                CombinedInvocationAccounting(it, requireNotNull(combinedBudgets ?: dev.chungjungsoo.gptmobile.data.agent.CombinedTurnBudgetStore.installedOrNull()) { "Combined budget store is unavailable; no dispatch is allowed." }, price, dao, record, totalLimit, spend)
            }
            researchTrace?.invocation(record.id)
            onInvocation(record.id)
            dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnostics.journal?.record(parentRunId, dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.INVOCATION_STARTED, dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticRole.from(kind), invocationId = record.id)
            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("Model", "Request ${record.id} · profileType=$provider · model=$model · runtime=not_resolved_at_dispatch · $kind · input estimate=${record.inputTokens} · parentRunId=$parentRunId · turnKey=$turnKey · requestKind=$kind · profileUid=${profileUid.orEmpty()} · requestedOutputCap=$outputLimit")
            val round = InvocationRoundAccounting(record, price, dispatch, combinedAccounting, dao, retainAccounting, liveRequests, researchTrace, turnKey)
            val researchDispatch = researchRoot?.invocation(profileUid, kind)
            try {
                val observedStream = session.streamRound(tools, exchanges)
                    .flowOn(dispatch + (combinedAccounting ?: kotlin.coroutines.EmptyCoroutineContext) + (researchDispatch ?: kotlin.coroutines.EmptyCoroutineContext))
                    .withExecutionRequestObservations(record.id, provider, kind, { dispatch.receipts.toList() }, { listOfNotNull(dispatch.latestRejectedRequestReceipt) }, objective)
                val benchmarkStream = if (kind in setOf("benchmark", "benchmark-readiness")) {
                    observedStream.withSerializedReasoningObservations(record.id) { dispatch.serializedReasoningControls }
                } else {
                    observedStream
                }
                benchmarkStream.collect { event ->
                    val observed = round.preservePreflightFailure(event).withInvocationLineage(record.id)
                    round.observe(observed)
                    if (observed is ProviderEvent.Failed) round.recoveredUsageEvent()?.let { emit(it) }
                    if (qualifyInstantEvidence &&
                        observed == ProviderEvent.Completed &&
                        !dispatch.requiredSearchEvidenceSerialized
                    ) {
                        // Account for the actual physical request, but do not
                        // qualify its output when the final serializer omitted evidence.
                        emit(ProviderEvent.Failed("Required Instant evidence was not retained in the final request.", errorCode = "POLICY_BLOCKED"))
                    } else {
                        emit(observed)
                    }
                }
            } catch (cancelled: CancellationException) {
                round.cancelled()
                throw cancelled
            } catch (error: Exception) {
                round.failed(error)
                throw error
            } finally {
                withContext(NonCancellable) {
                    try {
                        round.finish()
                        val observation = dao.byId(record.id)
                        val source = observation?.takeIf { !it.estimated && it.inputTokenSource == it.outputTokenSource }?.inputTokenSource?.let {
                            when (it) {
                                "provider_reported" -> dev.chungjungsoo.gptmobile.data.retrieval.RetrievalUsageSource.PROVIDER_REPORTED
                                "runtime_reported" -> dev.chungjungsoo.gptmobile.data.retrieval.RetrievalUsageSource.RUNTIME_REPORTED
                                "gateway_reported" -> dev.chungjungsoo.gptmobile.data.retrieval.RetrievalUsageSource.GATEWAY_REPORTED
                                else -> null
                            }
                        }
                        researchDispatch?.finish(observation?.observedInputTokens, observation?.observedOutputTokens, source)
                    } finally {
                        researchDispatch?.finish()
                    }
                }
            }
        }
    }
}
