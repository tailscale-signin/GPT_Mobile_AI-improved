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
        revalidateReuse: suspend () -> Boolean = { true }
    ): BenchmarkReadinessReceipt {
        val scoped = scopedCapabilities && !local
        val schemas = plan.filter { it.responseSchemaJson != null }.groupBy { requireNotNull(it.responseSchemaJson) }
        val requiresTools = supportsTools && plan.any { it.category == "tools" }
        val startedAt = now()
        val initial = try {
            // Metadata can wait for local model inspection or a remote capability check
            // before the first probe obtains its separately bounded admission lease.
            benchmarkWithinDeadline("readiness_metadata", 60_000) { metadata(requiresTools, schemas.keys.firstOrNull()) }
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
            setupRefreshReason = setupRefreshReason
        )
        receipt = receipt.copy(checks = receipt.checks.filterNot { it.id == "json" }, requiredCheckIds = receipt.requiredCheckIds - "json" + schemas.keys.map { "json:${benchmarkHash(it)}" } + (if (requiresTools) setOf("tools") else emptySet()))

        suspend fun save() = withContext(NonCancellable) { persist(receipt) }
        fun check(id: String, status: BenchmarkReadinessStatus, detail: String? = null, sample: BenchmarkSample? = null) {
            receipt = receipt.copy(checks = receipt.checks.filterNot { it.id == id } + BenchmarkReadinessCheck(id, status, detail, sample?.durationMs, sample))
        }
        suspend fun probe(test: BenchmarkCase, mode: BenchmarkStructuredOutputMode): BenchmarkReadinessProbe {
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
            val context = BenchmarkRequestContext(policy, test.responseSchemaJson, PROBE_DEADLINE_MS, readinessProbe = true, structuredOutputMode = mode)
            suspend fun retain(sample: BenchmarkSample) {
                val key = sample.runtimeExecutions.takeIf { it.isNotEmpty() && it.all { execution -> !execution.configuration?.structuredOutputCompatibilityKey.isNullOrBlank() } }
                    ?.map { requireNotNull(it.configuration?.structuredOutputCompatibilityKey) }?.distinct()?.singleOrNull()
                val observedMode = if (local || schemaDigest == null) mode else benchmarkRemoteStructuredMode(sample, schemaDigest)
                val reuseStillCurrent = quickRetest == null || (now() in quickRetest.reuse.observedAt until quickRetest.reuse.expiresAt && revalidateReuse())
                val strict = reuseStillCurrent &&
                    observedMode != null &&
                    sample.outcome == BenchmarkOutcome.PASSED &&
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
            check("initialization", if (result.passed) BenchmarkReadinessStatus.PASSED else BenchmarkReadinessStatus.FAILED, sample = result.sample)
            receipt = receipt.copy(reuse = receipt.reuse?.copy(freshCanaryPassed = result.passed, status = if (result.passed) "SCHEMA_CANARIES_PENDING" else "INVALIDATED"))
            if (!result.passed) {
                receipt = receipt.terminalReadiness(now(), failureEventId)
                save()
                return receipt
            }
        }
        for ((schema, examples) in schemas) {
            val digest = benchmarkHash(schema)
            val checkId = "json:$digest"
            val retained = quickRetest?.schemas?.get(digest)
            if (quickRetest != null) {
                if (retained == null) {
                    receipt = receipt.copy(reuse = receipt.reuse?.copy(status = "INVALIDATED"))
                    check(checkId, BenchmarkReadinessStatus.FAILED, "The exact schema has no compatible retained setup observation.")
                    break
                }
                val example = examples.first()
                val expected = requireNotNull(example.expected)
                val test = BenchmarkCase("readiness-canary-${digest.take(12)}", "Fresh structured-output canary", "json", "Return exactly this JSON value, without Markdown, explanation, or a prefix: $expected", expected, validatorVersion = "benchmark-validator-v5", responseSchemaJson = schema)
                val canary = probe(test, retained.mode)
                if (!retained.matches(canary, local)) {
                    receipt = receipt.copy(reuse = receipt.reuse?.copy(status = "INVALIDATED"))
                    check(checkId, BenchmarkReadinessStatus.FAILED, "The fresh canary failed or its observed runtime/schema format changed. Retained setup is invalidated; run Full qualification.", canary.sample)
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
                    val example = examples[index % examples.size]
                    val expected = example.expected ?: "{\"status\":\"ready\",\"count\":3,\"items\":[\"red\",\"green\",\"blue\"]}"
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
        receipt = receipt.copy(
            structuredOutputMode = receipt.schemaModes.values.distinct().singleOrNull() ?: BenchmarkStructuredOutputMode.NATIVE_JSON_SAFE_V1,
            verifiedStructuredCompatibilityKey = receipt.verifiedStructuredCompatibilityKeys.values.distinct().singleOrNull(),
            reuse = receipt.reuse?.let { reuse ->
                reuse.copy(status = if (reuse.status != "INVALIDATED" && reuse.freshCanaryPassed && schemas.keys.all { "json:${benchmarkHash(it)}" in reuse.reusedCheckIds } && receipt.requiredCheckIds.all { id -> receipt.checks.singleOrNull { it.id == id }?.status == BenchmarkReadinessStatus.PASSED }) "CANARIES_CONFIRMED" else "INVALIDATED")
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
    if (checkId != "tools" && !checkId.startsWith("json:")) return false
    if (sample.cleanupReceipt != "not_required" || sample.runtimeCleanup != null || sample.runtimeExecutions.isNotEmpty() || sample.gatewayJobIdHash != null) return false
    if (checkId.startsWith("json:") && sample.confirmedSchemaRequestRejection()) {
        val digest = (sample.failure?.providerFailureDetails?.get("benchmark_response_schema_digest") as? kotlinx.serialization.json.JsonPrimitive)?.content
        return digest != null && checkId == "json:$digest"
    }
    if (sample.terminalReceived != true || sample.requestDispatched != true || !sample.knownExecuted()) return false
    if (checkId == "tools" && sample.fixtureRoundRetired != true) return false
    if (sample.recoveryAction() != BenchmarkRecoveryAction.CONTINUE_INDEPENDENT_CASES) return false
    return sample.outcome == BenchmarkOutcome.FAILED ||
        (checkId == "tools" && sample.failureCategory in setOf(BENCHMARK_TOOL_CALL_LIMIT, BENCHMARK_TOOL_NO_PROGRESS))
}

/** Capability gates apply to the exact fixture, not the entire profile. */
internal fun benchmarkReadinessDisposition(test: BenchmarkCase, readiness: BenchmarkReadinessReceipt?): BenchmarkSample? {
    if (readiness == null || !readiness.independentCasesReady) return null
    val checkId = when {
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
            if (checkId == "tools") "Offline tool readiness failed; this tool fixture was not dispatched." else "Exact-schema readiness failed; this structured fixture was not dispatched.",
            owner = "benchmark",
            scope = "dependency",
            failureScope = BenchmarkFailureScope.DEPENDENCY,
            eventId = cause
        )
    )
}
