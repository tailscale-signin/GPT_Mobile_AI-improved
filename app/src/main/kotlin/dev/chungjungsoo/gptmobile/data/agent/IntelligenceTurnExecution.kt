package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject

/** Bind retries to the original policy and reservations instead of granting a fresh optional budget. */
internal object IntelligenceTurnExecution {
    /** Bind after runner construction while keeping final validation outside private work. */
    fun deferred(delegate: AgentProviderSession, prepare: suspend (AgentProviderSession) -> AgentProviderSession): AgentProviderSession = object : AgentProviderSession by delegate {
        private val mutex = Mutex()
        private var accepted: AgentProviderSession? = null
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
            mutex.withLock {
                if (currentCoroutineContext()[IntelligenceRunRequestScope] != null) {
                    emitAll(delegate.streamRound(tools, exchanges))
                    return@withLock
                }
                val session = accepted ?: prepare(delegate).also { accepted = it }
                emitAll(session.streamRound(tools, exchanges))
            }
        }
    }

    suspend fun prepare(
        delegate: AgentProviderSession,
        task: String,
        effort: IntelligenceEffort?,
        owner: IntelligenceExecutionOwner,
        /** Stable accepted turn and profile owner; exclude mutable model/route/settings. */
        turnKey: String,
        routeKey: String,
        actualToolLimit: Int,
        outputTokens: Int,
        maxAdvisoryCalls: Int,
        reasoningPreference: String,
        load: suspend (String) -> JsonObject?,
        save: suspend (String, JsonObject) -> Unit,
        open: suspend (String, String, Int, String?) -> AgentProviderSession,
        continueWith: suspend (String) -> AgentProviderSession,
        admit: suspend (String, Int, Int) -> Boolean,
        evidence: () -> String,
        observePolicy: suspend (IntelligenceExecutionPolicy) -> Unit,
        observeWork: suspend (IntelligenceWorkflowReceipt) -> Unit,
        unavailable: suspend () -> Unit,
        now: Long = System.currentTimeMillis(),
        clock: () -> Long = System::currentTimeMillis,
        evidenceGaps: () -> List<String> = { emptyList() },
        recoverEvidence: suspend () -> Boolean = { false },
        parallelUltra: Boolean = false,
        revision: ReviewedAnswerRevision? = null
    ): AgentProviderSession {
        if (effort == null) return delegate
        val binding = IntelligenceExecutionPolicy.digest(turnKey)
        val policyKey = "intelligence-policy:$binding"
        val workflowKey = "intelligence-work:$binding"
        val policy = try {
            val retained = load(policyKey)
            if (retained == null) {
                IntelligenceExecutionPolicy.accept(
                    task, effort, owner, routeKey, actualToolLimit.coerceAtLeast(0), outputTokens.coerceAtLeast(1), maxAdvisoryCalls, now,
                    effectiveToolCalls = actualToolLimit.coerceAtLeast(0), reasoningPreference = reasoningPreference, parallelUltra = parallelUltra, replaceableDraft = revision != null
                ).also { accepted ->
                    save(policyKey, accepted.receipt())
                    check(load(policyKey) == accepted.receipt()) { "The accepted intelligence policy was not retained." }
                }
            } else {
                IntelligenceExecutionPolicy.restore(retained).also { accepted ->
                    check(accepted.taskDigest == IntelligenceExecutionPolicy.digest(task) && accepted.routeDigest == IntelligenceExecutionPolicy.digest(routeKey))
                    check(accepted.effort == effort && accepted.owner == owner && accepted.reasoningPreference == reasoningPreference)
                    check(("ULTRA_PARALLEL" in accepted.limitReasons) == parallelUltra)
                    // Changed bounds require the original task owner to re-admit, not refresh this policy.
                    check(accepted.effectiveToolCalls == actualToolLimit && accepted.outputTokens == outputTokens)
                    check(maxAdvisoryCalls >= 0 && accepted.maxAdvisoryCalls == maxAdvisoryCalls.coerceAtMost(4))
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            unavailable()
            return delegate
        }
        observePolicy(policy)
        if (!policy.active) return delegate
        return IntelligenceWorkflowSession(
            delegate, policy, task, open, continueWith,
            load = { load(workflowKey) },
            save = { value -> save(workflowKey, value) },
            admit = admit,
            evidence = evidence,
            observe = observeWork,
            clock = clock,
            evidenceGaps = evidenceGaps,
            recoverEvidence = recoverEvidence,
            revision = revision
        )
    }
}
