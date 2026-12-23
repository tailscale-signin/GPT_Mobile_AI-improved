package dev.chungjungsoo.gptmobile.data.benchmark

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** Readiness attempts have their own durable ledger, outside the scored case population. */
internal class BenchmarkReadinessRunner(
    private val metadata: suspend (Boolean, String?) -> BenchmarkReadinessReceipt,
    private val execute: suspend (BenchmarkCase, BenchmarkRequestContext, suspend (BenchmarkSample) -> Unit) -> BenchmarkSample,
    private val persist: suspend (BenchmarkReadinessReceipt) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    private val failureEventId: String = "readiness:${java.util.UUID.randomUUID()}:failure"
) {
    suspend fun run(
        plan: List<BenchmarkCase>,
        policy: BenchmarkExecutionPolicy,
        local: Boolean,
        supportsTools: Boolean,
        scopedCapabilities: Boolean = false,
        quickRetest: BenchmarkQuickRetestSource? = null,
        setupRefreshReason: String? = null,
        revalidateReuse: suspend () -> Boolean = { true },
        outputBudgetPolicy: String = BENCHMARK_OUTPUT_FIXED_POLICY,
        initialOutputBudgets: Map<String, BenchmarkOutputBudgetDecision> = emptyMap()
    ): BenchmarkReadinessReceipt {
        val scoped = scopedCapabilities && !local
        val schemas = plan.mapNotNull { it.responseSchemaJson }.distinct()
        val requiresTools = supportsTools && plan.any { it.category == "tools" }
        val startedAt = now()
        val initial = try {
            // Metadata can wait for local model inspection or a remote capability check
            // before the first probe obtains its separately bounded admission lease.
            benchmarkWithinDeadline("readiness_metadata", 60_000) { metadata(requiresTools, schemas.firstOrNull()) }
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            if (failure is BenchmarkStorageFailure) throw failure
            val cause = benchmarkFailure(failure, "readiness").copy(eventId = failureEventId)
            BenchmarkReadinessReceipt(startedAt, null, listOf(BenchmarkReadinessCheck("configuration", BenchmarkReadinessStatus.FAILED, cause.message)), setOf("configuration"), executionPolicy = policy, rootFailure = cause)
        }
        var receipt = initial.copy(
            finishedAt = null,
            executionPolicy = policy,
            policy = if (quickRetest != null) {
                BENCHMARK_QUICK_READINESS_POLICY
            } else if (scoped) {
                "benchmark-readiness-scoped-v1"
            } else {
                initial.policy
            },
            scopedBlockedCheckIds = emptySet(),
            reuse = quickRetest?.reuse,
            setupRefreshReason = setupRefreshReason,
            outputBudgetPolicy = outputBudgetPolicy,
            outputBudgets = quickRetest?.outputBudgets?.ifEmpty { initialOutputBudgets } ?: initialOutputBudgets,
            workloadQualificationPolicy = BENCHMARK_WORKLOAD_READINESS_POLICY.takeIf { outputBudgetPolicy == BENCHMARK_VISIBLE_ANSWER_POLICY }
        )
        receipt = receipt.copy(checks = receipt.checks.filterNot { it.id == "json" }, requiredCheckIds = receipt.requiredCheckIds - "json" + schemas.map { "json:${benchmarkHash(it)}" } + (if (requiresTools) setOf("tools") else emptySet()))

        suspend fun save() = withContext(NonCancellable) { persist(receipt) }
        fun check(id: String, status: BenchmarkReadinessStatus, detail: String? = null, sample: BenchmarkSample? = null) {
            receipt = receipt.copy(checks = receipt.checks.filterNot { it.id == id } + BenchmarkReadinessCheck(id, status, detail, sample?.durationMs, sample))
        }
        suspend fun probe(readinessCase: BenchmarkCase, mode: BenchmarkStructuredOutputMode): BenchmarkReadinessProbe {
            val test = readinessCase.copy(fixtureExecutionPolicy = benchmarkFixtureExecutionPolicy(if (outputBudgetPolicy == BENCHMARK_VISIBLE_ANSWER_POLICY) 16 else 15))
            currentCoroutineContext().ensureActive()
            if (quickRetest != null && (now() !in quickRetest.reuse.observedAt until quickRetest.reuse.expiresAt || !revalidateReuse())) {
                receipt = receipt.copy(reuse = receipt.reuse?.copy(status = "INVALIDATED"))
                save()
                throw BenchmarkProviderFailureException("The retained setup expired or its current configuration changed. Run Full qualification.", "BENCHMARK_SETUP_IDENTITY_CHANGED")
            }
            val schemaDigest = test.responseSchemaJson?.let(::benchmarkHash)
            val pending = BenchmarkReadinessProbe(test.id, mode, null, null, false, schemaDigest, "RUNNING")
            receipt = receipt.copy(probes = receipt.probes + pending)
            save()
            val context = BenchmarkRequestContext(policy, test.responseSchemaJson, PROBE_DEADLINE_MS, readinessProbe = true, structuredOutputMode = mode, outputBudgetPolicy = outputBudgetPolicy, outputBudget = receipt.outputBudgets[test.category])
            suspend fun retain(sample: BenchmarkSample) {
                val key = sample.runtimeExecutions.takeIf { it.isNotEmpty() && it.all { execution -> !execution.configuration?.structuredOutputCompatibilityKey.isNullOrBlank() } }
                    ?.map { requireNotNull(it.configuration?.structuredOutputCompatibilityKey) }?.distinct()?.singleOrNull()
                val observedMode = if (local || schemaDigest == null) mode else benchmarkRemoteStructuredMode(sample, schemaDigest)
                val reuseStillCurrent = quickRetest == null || (now() in quickRetest.reuse.observedAt until quickRetest.reuse.expiresAt && revalidateReuse())
                val servingIdentityChanged = quickRetest != null &&
                    !local &&
                    benchmarkSetupIdentityChanged(
                        quickRetest.observedServingIdentity,
                        benchmarkObservedSetupIdentity(receipt.probes.mapNotNull { it.sample } + sample)
                    )
                // The same attempt/physical receipt cannot qualify a second probe, even
                // when the fixture labels differ. Replacing a pending probe is not a new execution.
                val executionConflict = benchmarkReadinessExecutionConflict(
                    receipt.probes.dropLast(1).mapNotNull { it.sample } + sample,
                    quickRetest?.retainedExecutionIdentities.orEmpty()
                )
                val strict = reuseStillCurrent &&
                    !servingIdentityChanged &&
                    !executionConflict &&
                    observedMode != null &&
                    sample.readinessPassConsistent() &&
                    (quickRetest == null || sample.setupExecutionRetired(local)) &&
                    !sample.answerTruncated &&
                    sample.terminalReceived == true &&
                    (test.category != "json" || runCatching { Json.parseToJsonElement(sample.canonicalAnswer.orEmpty()) == Json.parseToJsonElement(requireNotNull(test.expected)) }.getOrDefault(false)) &&
                    (!local || sample.runtimeCleanup?.safeForSuccessor == true)
                val finished = pending.copy(sample = sample, structuredOutputMode = observedMode ?: mode, compatibilityKey = key, passed = strict, state = if (sample.outcome == BenchmarkOutcome.CANCELED) "INTERRUPTED" else "TERMINAL")
                receipt = receipt.copy(probes = receipt.probes.dropLast(1) + finished, reuse = receipt.reuse?.let { if (strict) it else it.copy(status = "INVALIDATED") })
                if (strict && local && sample.runtimeExecutions.any { it.knownDispatched && it.hasNativeTerminal }) {
                    check("initialization", BenchmarkReadinessStatus.PASSED, "A matched native generation completed and cleanup was confirmed.")
                    check("memory", BenchmarkReadinessStatus.PASSED, "Actual measured request was admitted; larger requests still receive fresh admission.")
                    if (sample.runtimeExecutions.any { (it.promptTokens ?: it.configuration?.measuredPromptTokens ?: 0) > 0 }) check("tokenizer", BenchmarkReadinessStatus.PASSED, "The native request tokenized its prompt and generated a response; tokenizer identity may still be unknown.")
                }
                save()
            }
            val sample = execute(test, context, ::retain)
            if (receipt.probes.lastOrNull()?.state == "RUNNING") retain(sample)
            val finished = receipt.probes.last()
            currentCoroutineContext().ensureActive()
            return finished
        }

        save()
        val preparationBlocker = receipt.checks.firstOrNull { it.id in receipt.requiredCheckIds && it.id in setOf("configuration", "model_header") && it.status != BenchmarkReadinessStatus.PASSED }
        if (preparationBlocker != null) {
            receipt = receipt.terminalReadiness(now(), failureEventId)
            save()
            return receipt
        }
        if (schemas.isEmpty() || scoped || quickRetest != null) {
            receipt = receipt.copy(requiredCheckIds = receipt.requiredCheckIds + "initialization")
            val test = BenchmarkCase("readiness-text", "Initialization readiness", "task", "Reply with exactly READY and nothing else.", "READY", validatorVersion = "benchmark-validator-v5")
            val result = probe(test, BenchmarkStructuredOutputMode.NATIVE_JSON_SAFE_V1)
            check(
                "initialization",
                if (result.passed) BenchmarkReadinessStatus.PASSED else BenchmarkReadinessStatus.FAILED,
                if (quickRetest != null && !result.passed) "The fresh text canary failed or its observed serving identity changed. Run Full qualification." else null,
                result.sample
            )
            receipt = receipt.copy(reuse = receipt.reuse?.copy(freshCanaryPassed = result.passed, status = if (result.passed) "SCHEMA_CANARIES_PENDING" else "INVALIDATED"))
            if (!result.passed) {
                receipt = receipt.terminalReadiness(now(), failureEventId)
                save()
                return receipt
            }
        }
        for (schema in schemas) {
            val digest = benchmarkHash(schema)
            val checkId = "json:$digest"
            val retained = quickRetest?.schemas?.get(digest)
            if (quickRetest != null) {
                if (retained == null) {
                    receipt = receipt.copy(reuse = receipt.reuse?.copy(status = "INVALIDATED"))
                    check(checkId, BenchmarkReadinessStatus.FAILED, "The exact schema has no compatible retained setup observation.")
                    break
                }
                val expected = benchmarkSchemaCanary(schema, 0)
                val test = BenchmarkCase("readiness-canary-${digest.take(12)}", "Fresh structured-output canary", "json", "Return exactly this JSON value, without Markdown, explanation, or a prefix: $expected", expected, validatorVersion = "benchmark-validator-v5", responseSchemaJson = schema)
                val canary = probe(test, retained.mode)
                if (!retained.matches(canary, local)) {
                    receipt = receipt.copy(reuse = receipt.reuse?.copy(status = "INVALIDATED"))
                    check(checkId, BenchmarkReadinessStatus.FAILED, "The fresh canary failed or its observed serving identity or runtime/schema format changed. Retained setup is invalidated; run Full qualification.", canary.sample)
                    break
                }
                val acceptedKey = if (local) canary.compatibilityKey else benchmarkHash(listOf("remote-structured-v1", receipt.compatibilityKey, digest, retained.mode.name, retained.adapterFormat["responseFormatMode"], retained.adapterFormat["responseSchemaContract"], retained.adapterFormat["responseFormatDigest"] ?: "prompt-only").joinToString("\u0000"))
                receipt = receipt.copy(
                    schemaModes = receipt.schemaModes + (digest to retained.mode),
                    verifiedStructuredCompatibilityKeys = receipt.verifiedStructuredCompatibilityKeys + if (retained.mode in setOf(BenchmarkStructuredOutputMode.PROMPT_JSON_VERIFIED_V1, BenchmarkStructuredOutputMode.PROVIDER_JSON_OBJECT_V1, BenchmarkStructuredOutputMode.PROMPT_JSON_REMOTE_VERIFIED_V1) && acceptedKey != null) mapOf(digest to acceptedKey) else emptyMap(),
                    reuse = receipt.reuse?.let { it.copy(reusedCheckIds = it.reusedCheckIds + checkId) }
                )
                check(checkId, BenchmarkReadinessStatus.PASSED, if (local) "One fresh canary matched the retained native schema/configuration proof. Earlier repeated probes were reused; this is not fresh full qualification." else "One fresh canary matched the retained adapter/schema observation. Remote serving revision is unknown; reuse is provisional, not fresh full qualification.", canary.sample)
                save()
                continue
            }
            val modes = listOf(BenchmarkStructuredOutputMode.NATIVE_JSON_SAFE_V1, BenchmarkStructuredOutputMode.PROMPT_JSON_VERIFIED_V1)
            var primaryFailure: BenchmarkReadinessProbe? = null
            var accepted: BenchmarkStructuredOutputMode? = null
            var acceptedKey: String? = null
            for (mode in modes) {
                if (mode == BenchmarkStructuredOutputMode.PROMPT_JSON_VERIFIED_V1) {
                    val failure = primaryFailure?.sample
                    if (!local || failure == null || failure.runtimeCleanup?.safeForSuccessor != true || (failure.failure?.code ?: failure.failureCategory) !in PROMPT_FALLBACK_FAILURES) break
                }
                val completed = mutableListOf<BenchmarkReadinessProbe>()
                repeat(3) { index ->
                    if (completed.lastOrNull()?.passed == false) return@repeat
                    val expected = benchmarkSchemaCanary(schema, index)
                    val test = BenchmarkCase("readiness-json-${digest.take(12)}-${mode.name.lowercase()}-$index", "Strict JSON readiness ${index + 1}/3", "json", "Return exactly this JSON value, without Markdown, explanation, or a prefix: $expected", expected, validatorVersion = "benchmark-validator-v5", responseSchemaJson = schema)
                    completed += probe(test, mode)
                }
                val keys = completed.map { it.compatibilityKey }.distinct()
                val observedModes = completed.map { it.structuredOutputMode }.distinct()
                val wireModes = completed.map { it.sample?.adapterRequestSettings?.get("responseFormatMode") }.distinct()
                val contracts = completed.map { it.sample?.adapterRequestSettings?.get("responseSchemaContract") }.distinct()
                val formats = completed.map { it.sample?.adapterRequestSettings?.get("responseFormatDigest") }.distinct()
                val identityMatches = if (local) keys.size == 1 && keys.single() != null else observedModes.size == 1 && wireModes.size == 1 && wireModes.single() != null && contracts.size == 1 && contracts.single() != null && formats.size == 1 && (formats.single() != null || observedModes.single() == BenchmarkStructuredOutputMode.PROMPT_JSON_REMOTE_VERIFIED_V1)
                if (completed.size == 3 && completed.all { it.passed } && identityMatches) {
                    accepted = if (local) mode else observedModes.single()
                    acceptedKey = if (local) {
                        keys.singleOrNull()
                    } else {
                        benchmarkHash(listOf("remote-structured-v1", receipt.compatibilityKey, digest, requireNotNull(accepted).name, wireModes.single(), contracts.single(), formats.single() ?: "prompt-only").joinToString("\u0000"))
                    }
                    break
                }
                if (mode == BenchmarkStructuredOutputMode.NATIVE_JSON_SAFE_V1) {
                    primaryFailure = completed.firstOrNull { !it.passed } ?: completed.lastOrNull()
                    receipt = receipt.copy(nativePrimaryFailureRetained = true)
                }
            }
            if (accepted == null) {
                val failed = receipt.probes.lastOrNull()?.sample
                check(checkId, BenchmarkReadinessStatus.FAILED, if (local) "Three strict JSON probes with one matching loaded configuration were not established." else "Three JSON probes with the exact schema and matching observed adapter format were not established.", failed)
                if (scoped && failed != null && benchmarkCanScopeReadinessFailure(checkId, failed)) {
                    receipt = receipt.copy(scopedBlockedCheckIds = receipt.scopedBlockedCheckIds + checkId)
                    save()
                    continue
                }
                break
            }
            receipt = receipt.copy(
                schemaModes = receipt.schemaModes + (digest to accepted),
                verifiedStructuredCompatibilityKeys = receipt.verifiedStructuredCompatibilityKeys + if (accepted in setOf(BenchmarkStructuredOutputMode.PROMPT_JSON_VERIFIED_V1, BenchmarkStructuredOutputMode.PROVIDER_JSON_OBJECT_V1, BenchmarkStructuredOutputMode.PROMPT_JSON_REMOTE_VERIFIED_V1) && acceptedKey != null) mapOf(digest to acceptedKey) else emptyMap()
            )
            check(checkId, BenchmarkReadinessStatus.PASSED, if (local) "Three separate strict JSON probes passed for the exact schema and loaded configuration; mode=${accepted.name}." else "Three JSON probes passed with the same observed adapter format and schema; mode=${accepted.name}. Prompt-only and JSON-object modes do not establish provider schema enforcement.")
            save()
        }
        if (requiresTools &&
            receipt.requiredCheckIds.filter { it.startsWith("json:") }.all { id ->
                id in receipt.scopedBlockedCheckIds || receipt.checks.singleOrNull { it.id == id }?.status == BenchmarkReadinessStatus.PASSED
            }
        ) {
            val test = BenchmarkCase("readiness-tools", "Offline tool readiness", "tools", "Call benchmark_lookup exactly once with key=parcel and reply only with its returned code.", validatorVersion = "benchmark-validator-v5", outputPolicy = "TYPED_PROGRESS_V1")
            val result = probe(test, BenchmarkStructuredOutputMode.NATIVE_JSON_SAFE_V1)
            check("tools", if (result.passed) BenchmarkReadinessStatus.PASSED else BenchmarkReadinessStatus.FAILED, sample = result.sample)
            if (scoped && !result.passed && result.sample?.let { benchmarkCanScopeReadinessFailure("tools", it) } == true) {
                receipt = receipt.copy(scopedBlockedCheckIds = receipt.scopedBlockedCheckIds + "tools")
            }
        }
        if (!supportsTools && plan.any { it.category == "tools" }) check("tools", BenchmarkReadinessStatus.UNSUPPORTED, "Tool support is unavailable; the main manifest retains unsupported tool cases.")
        if (outputBudgetPolicy == BENCHMARK_VISIBLE_ANSWER_POLICY &&
            receipt.requiredCheckIds.all { id -> id in receipt.scopedBlockedCheckIds || receipt.checks.singleOrNull { it.id == id }?.status == BenchmarkReadinessStatus.PASSED }
        ) {
            if (plan.any { it.category == "speed" }) {
                receipt = receipt.copy(requiredCheckIds = receipt.requiredCheckIds + BENCHMARK_VISIBLE_READINESS)
                fun visibleCase(attempt: Int) = BenchmarkCase(
                    "readiness-visible-answer-$attempt",
                    "Visible-answer workload readiness",
                    "speed",
                    "For a new weather lesson, explain how fog develops over a lake in 180 to 220 plain English words. Include cooling air, water droplets and changing visibility. No heading.",
                    workload = "visible_answer_canary_v1",
                    seed = attempt,
                    validatorVersion = "benchmark-validator-v5"
                )
                var result = probe(visibleCase(0), BenchmarkStructuredOutputMode.NATIVE_JSON_SAFE_V1)
                // Qualification is a bounded sequence of new probes, never a replay of a
                // scored case. Retain each failure before admitting its successor.
                var adjustment = 0
                while (!local &&
                    quickRetest == null &&
                    policy != BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1 &&
                    adjustment < BENCHMARK_VISIBLE_READINESS_MAX_ADJUSTMENTS
                ) {
                    val current = receipt.outputBudgets["speed"] ?: break
                    val observed = result.sample ?: break
                    val priorSamples = receipt.probes.dropLast(1).mapNotNull { it.sample }
                    val priorProbeIds = priorSamples.map { it.attemptId ?: it.testId }.toSet()
                    val priorPhysicalIdentities = priorSamples.flatMap { it.readinessPhysicalIdentities() }.toSet()
                    val enlarged = if (result.passed) {
                        benchmarkSuccessfulReadinessOutputBudget(
                            current,
                            observed,
                            adjustment + 1,
                            priorProbeIds,
                            priorPhysicalIdentities
                        )
                    } else {
                        benchmarkObservedOutputBudget(
                            current,
                            observed,
                            adjustment + 1,
                            priorProbeIds,
                            priorPhysicalIdentities
                        )
                    } ?: break
                    adjustment++
                    receipt = receipt.copy(outputBudgets = receipt.outputBudgets + ("speed" to enlarged))
                    save()
                    result = probe(visibleCase(adjustment), BenchmarkStructuredOutputMode.NATIVE_JSON_SAFE_V1)
                }
                val budget = receipt.outputBudgets["speed"]
                val earlier = receipt.probes.dropLast(1).mapNotNull { it.sample }
                val priorProbeIds = earlier.map { it.attemptId ?: it.testId }.toSet()
                val priorPhysicalIdentities = earlier.flatMap { it.readinessPhysicalIdentities() }.toSet()
                // A partial final usage projection may disprove the reserve even when it
                // cannot authorize a budget increase. Keep calibration's stricter receipt gate.
                val insufficient = budget != null &&
                    budget.feasible &&
                    result.passed &&
                    !local &&
                    policy != BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1 &&
                    result.sample?.reportedVisibleReadinessDebtExceedsReserve(budget) == true
                // A failed calibration predicate alone does not veto readiness. Check
                // replay independently, including a passing canary with unknown or zero debt.
                val ambiguousTransport = budget != null &&
                    !local &&
                    policy != BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1 &&
                    result.sample?.let { sample ->
                        val probeId = sample.attemptId ?: sample.testId
                        sample.readinessTransportAmbiguous() ||
                            probeId == budget.sourceProbeId ||
                            probeId in priorProbeIds ||
                            sample.readinessPhysicalIdentities().any { it in priorPhysicalIdentities }
                    } == true
                // Calibration can decline contradictory settings while the answer validator
                // still passes. The final gate must not qualify a different envelope.
                val inconsistentBudget = budget != null &&
                    result.passed &&
                    !local &&
                    policy != BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1 &&
                    (
                        !budget.feasible ||
                            result.sample?.let { sample ->
                                sample.requestDispatched == false ||
                                    sample.requestAdmitted == false ||
                                    sample.contradictoryVisibleReadinessUsage(budget.outputTokens) ||
                                    sample.outputBudgetPolicy?.let { it != budget.policy } == true ||
                                    sample.effectiveRequestOutputTokens?.let { it != budget.outputTokens } == true ||
                                    (
                                        sample.effectiveRequestOutputTokens == null &&
                                            sample.requestedOutputTokens?.let { it != budget.outputTokens } == true
                                        )
                            } == true
                        )
                val qualified = result.passed && !insufficient && !ambiguousTransport && !inconsistentBudget
                check(
                    BENCHMARK_VISIBLE_READINESS,
                    if (qualified) BenchmarkReadinessStatus.PASSED else BenchmarkReadinessStatus.FAILED,
                    when {
                        ambiguousTransport -> "The canary transport evidence is ambiguous, truncated or reused. Fresh independent workload qualification is required."
                        inconsistentBudget -> "The canary settings or admission evidence contradict the current output envelope. Fresh workload qualification is required."
                        insufficient -> "The completed canary used more reasoning than the admitted allowance can reserve alongside the visible answer. Fresh workload qualification is required."
                        qualified -> "A fresh independent visible-answer workload completed under this model/route/output policy. Scored prompts and quality remain separate."
                        else -> "The visible-answer workload did not qualify under the current output bound. Independent supported workloads may continue."
                    },
                    result.sample
                )
                val retiredInsufficient = insufficient && result.sample?.let { it.setupExecutionRetired(false) && it.runtimeCleanup == null } == true
                if (scoped && !qualified && !ambiguousTransport && !inconsistentBudget && (retiredInsufficient || result.sample?.let { benchmarkCanScopeReadinessFailure(BENCHMARK_VISIBLE_READINESS, it) } == true)) {
                    receipt = receipt.copy(scopedBlockedCheckIds = receipt.scopedBlockedCheckIds + BENCHMARK_VISIBLE_READINESS)
                }
                save()
            }
            if (requiresTools &&
                plan.any { it.workload == GitHubEngineeringBenchmarkSuite.WORKLOAD } &&
                receipt.checks.singleOrNull { it.id == "tools" }?.status == BenchmarkReadinessStatus.PASSED &&
                receipt.requiredCheckIds.all { id -> id in receipt.scopedBlockedCheckIds || receipt.checks.singleOrNull { it.id == id }?.status == BenchmarkReadinessStatus.PASSED }
            ) {
                receipt = receipt.copy(requiredCheckIds = receipt.requiredCheckIds + BENCHMARK_ENGINEERING_READINESS)
                val test = BenchmarkCase(
                    "readiness-engineering-chain",
                    "Multi-step tool workload readiness",
                    "tools",
                    "Use the offline search tool with query=parcel, read the returned record with the offline read tool, and return only its current confirmation code. Do not guess or use prior codes.",
                    workload = "research_fixture",
                    seed = 31,
                    validatorVersion = "benchmark-validator-v5",
                    outputPolicy = "TYPED_PROGRESS_V1"
                )
                val result = probe(test, BenchmarkStructuredOutputMode.NATIVE_JSON_SAFE_V1)
                check(
                    BENCHMARK_ENGINEERING_READINESS,
                    if (result.passed) BenchmarkReadinessStatus.PASSED else BenchmarkReadinessStatus.FAILED,
                    if (result.passed) "A fresh two-step offline evidence chain completed. This proves prerequisite readiness only; engineering verification, authorization and live execution require their own results." else "The multi-step prerequisite chain did not qualify. No engineering workflow qualification is implied.",
                    result.sample
                )
                if (scoped && !result.passed && result.sample?.let { benchmarkCanScopeReadinessFailure(BENCHMARK_ENGINEERING_READINESS, it) } == true) {
                    receipt = receipt.copy(scopedBlockedCheckIds = receipt.scopedBlockedCheckIds + BENCHMARK_ENGINEERING_READINESS)
                }
                save()
            }
        }
        receipt = receipt.copy(
            structuredOutputMode = receipt.schemaModes.values.distinct().singleOrNull() ?: BenchmarkStructuredOutputMode.NATIVE_JSON_SAFE_V1,
            verifiedStructuredCompatibilityKey = receipt.verifiedStructuredCompatibilityKeys.values.distinct().singleOrNull(),
            reuse = receipt.reuse?.let { reuse ->
                reuse.copy(status = if (reuse.status != "INVALIDATED" && reuse.freshCanaryPassed && schemas.all { "json:${benchmarkHash(it)}" in reuse.reusedCheckIds } && receipt.requiredCheckIds.all { id -> receipt.checks.singleOrNull { it.id == id }?.status == BenchmarkReadinessStatus.PASSED }) "CANARIES_CONFIRMED" else "INVALIDATED")
            }
        ).terminalReadiness(now(), failureEventId)
        save()
        return receipt
    }

    companion object {
        const val PROBE_DEADLINE_MS = 90_000L
        val PROMPT_FALLBACK_FAILURES = setOf("CONSTRAINED_DECODING_FAILURE", "STRUCTURED_OUTPUT_MALFORMED", "STRUCTURED_OUTPUT_SCHEMA_MISMATCH", "STRUCTURED_OUTPUT_MODE_UNSUPPORTED")
    }
}

/** A retained pass flag cannot override contradictory terminal generation evidence. */
internal fun BenchmarkSample.readinessPassConsistent(): Boolean =
    outcome == BenchmarkOutcome.PASSED &&
        validation?.gradePassed != false &&
        failure == null &&
        failureCategory == null &&
        benchmarkAcceptanceSuccessfulTransport(this) &&
        benchmarkAcceptanceOutputCutoff(this) == false &&
        (
            benchmarkRepairFinishAllowed(finishReason) ||
                (
                    testId in setOf("readiness-tools", "readiness-engineering-chain") &&
                        finishReason?.trim()?.lowercase() in setOf("tool_calls", "function_call", "tool_use")
                    )
            )

/** Positive final usage in either projection can disprove a reserve, but cannot authorize an adjustment. */
private fun BenchmarkSample.reportedVisibleReadinessDebtExceedsReserve(budget: BenchmarkOutputBudgetDecision): Boolean {
    val reserve = budget.outputTokens.toLong() - budget.visibleAnswerReserveTokens
    val round = rounds.singleOrNull()
    return listOfNotNull(
        reasoningTokens.takeIf { reasoningTokenConfidence == "final_reported" },
        round?.takeIf { it.reasoningTokenConfidence == "final_reported" }?.reasoningTokens
    ).any { it.toLong() > reserve }
}

/** Missing or estimated usage is not provider confirmation; contradictory final usage cannot qualify a visible answer. */
private fun BenchmarkSample.contradictoryVisibleReadinessUsage(allowance: Int): Boolean {
    val round = rounds.singleOrNull()
    val reportedOutput = listOfNotNull(
        outputTokens.takeIf { outputTokenConfidence == "final_reported" },
        round?.takeIf { it.outputTokenConfidence == "final_reported" }?.outputTokens
    ).distinct()
    val reportedReasoning = listOfNotNull(
        reasoningTokens.takeIf { reasoningTokenConfidence == "final_reported" },
        round?.takeIf { it.reasoningTokenConfidence == "final_reported" }?.reasoningTokens
    ).distinct()
    if (reportedOutput.size > 1 || reportedReasoning.size > 1) return true
    val output = reportedOutput.singleOrNull()
    val reasoning = reportedReasoning.singleOrNull()
    return reportedOutput.any { it !in 1..allowance } ||
        reportedReasoning.any { it !in 0 until allowance } ||
        (output != null && reasoning != null && reasoning >= output)
}

/** Adapter configuration proves the sent format, never hidden provider enforcement. */
internal fun benchmarkRemoteStructuredMode(sample: BenchmarkSample, schemaDigest: String): BenchmarkStructuredOutputMode? {
    val fields = sample.adapterRequestSettings
    val validFormat = if (fields["responseFormatMode"] == "PROMPT_ONLY") fields["responseFormatDigest"] == null else fields["responseFormatDigest"]?.matches(Regex("[a-f0-9]{64}")) == true
    if (fields["responseSchemaDigest"] != schemaDigest ||
        fields["responseSchemaContract"] !in setOf("CHAT_COMPLETIONS", "OPENAI_RESPONSES", "ANTHROPIC_MESSAGES", "GOOGLE_CONTENT") ||
        !validFormat
    ) {
        return null
    }
    return when (fields["responseFormatMode"]) {
        "JSON_SCHEMA_STRICT", "JSON_SCHEMA" -> BenchmarkStructuredOutputMode.NATIVE_JSON_SAFE_V1
        "JSON_OBJECT" -> BenchmarkStructuredOutputMode.PROVIDER_JSON_OBJECT_V1
        "PROMPT_ONLY" -> BenchmarkStructuredOutputMode.PROMPT_JSON_REMOTE_VERIFIED_V1
        else -> null
    }
}

/** Only positively retired, host-managed capability failures are scoped. No provider outage is ignored. */
internal fun benchmarkCanScopeReadinessFailure(checkId: String, sample: BenchmarkSample): Boolean {
    if (checkId != "tools" && !checkId.startsWith("json:") && checkId !in setOf(BENCHMARK_VISIBLE_READINESS, BENCHMARK_ENGINEERING_READINESS)) return false
    if (sample.cleanupReceipt != "not_required" || sample.runtimeCleanup != null || sample.runtimeExecutions.isNotEmpty() || sample.gatewayJobIdHash != null) return false
    if (checkId.startsWith("json:") && sample.confirmedSchemaRequestRejection()) {
        val digest = (sample.failure?.providerFailureDetails?.get("benchmark_response_schema_digest") as? kotlinx.serialization.json.JsonPrimitive)?.content
        return digest != null && checkId == "json:$digest"
    }
    // An impossible workload envelope is decided locally before dispatch. It does
    // not imply that independent workloads or the configured endpoint are broken.
    if (checkId == BENCHMARK_VISIBLE_READINESS &&
        sample.failure?.code == "UNSUPPORTED_OUTPUT_CONTRACT" &&
        sample.outcome == BenchmarkOutcome.UNSUPPORTED &&
        sample.failure.stage == "admission" &&
        sample.requestDispatched == false &&
        sample.terminalReceived != true &&
        !sample.knownExecuted() &&
        sample.rounds.isEmpty() &&
        sample.toolCalls == 0 &&
        sample.settingsReceipt?.outputBudget?.let { it.policy == BENCHMARK_VISIBLE_ANSWER_POLICY && !it.feasible } == true
    ) {
        return true
    }
    if (sample.terminalReceived != true ||
        sample.requestDispatched != true ||
        !(sample.knownExecuted() || checkId == BENCHMARK_VISIBLE_READINESS && sample.remoteOutputBudgetRetired())
    ) {
        return false
    }
    if (checkId in setOf("tools", BENCHMARK_ENGINEERING_READINESS) && sample.fixtureRoundRetired != true) return false
    // A completed visible canary can prove that its reasoning leaves no room for the answer.
    // It ended cleanly, so only the visible-answer workload is blocked.
    if (checkId == BENCHMARK_VISIBLE_READINESS && sample.readinessPassConsistent()) return sample.setupExecutionRetired(false)
    if (sample.recoveryAction() != BenchmarkRecoveryAction.CONTINUE_INDEPENDENT_CASES) return false
    return sample.outcome == BenchmarkOutcome.FAILED ||
        (checkId == BENCHMARK_VISIBLE_READINESS && sample.remoteOutputBudgetRetired()) ||
        (checkId in setOf("tools", BENCHMARK_ENGINEERING_READINESS) && sample.fixtureRoundRetired == true)
}

/** Capability gates apply to the exact fixture, not the entire profile. */
internal fun benchmarkReadinessDisposition(test: BenchmarkCase, readiness: BenchmarkReadinessReceipt?): BenchmarkSample? {
    if (readiness == null || !readiness.independentCasesReady) return null
    val checkId = when {
        test.category == "speed" -> BENCHMARK_VISIBLE_READINESS
        test.workload == GitHubEngineeringBenchmarkSuite.WORKLOAD && BENCHMARK_ENGINEERING_READINESS in readiness.scopedBlockedCheckIds -> BENCHMARK_ENGINEERING_READINESS
        test.category == "tools" -> "tools"
        test.responseSchemaJson != null -> "json:${benchmarkHash(test.responseSchemaJson)}"
        else -> return null
    }
    if (checkId !in readiness.scopedBlockedCheckIds) return null
    val check = readiness.checks.singleOrNull { it.id == checkId } ?: return null
    val cause = check.sample?.failure?.eventId ?: check.sample?.attemptId?.let { "$it:failure" }
        ?: readiness.rootFailure?.eventId ?: "readiness:${readiness.startedAt}:$checkId:failure"
    return benchmarkUnattemptedDisposition(
        test,
        BenchmarkFailure(
            "SKIPPED_CAPABILITY_READINESS",
            "readiness",
            when (checkId) {
                "tools" -> "Offline tool readiness failed; this tool fixture was not dispatched."
                BENCHMARK_VISIBLE_READINESS -> "Visible-answer workload readiness failed; this dependent timing case was not dispatched."
                BENCHMARK_ENGINEERING_READINESS -> "Multi-step workload readiness failed; this dependent engineering case was not dispatched."
                else -> "Exact-schema readiness failed; this structured fixture was not dispatched."
            },
            owner = "benchmark",
            scope = "dependency",
            failureScope = BenchmarkFailureScope.DEPENDENCY,
            eventId = cause
        )
    )
}
