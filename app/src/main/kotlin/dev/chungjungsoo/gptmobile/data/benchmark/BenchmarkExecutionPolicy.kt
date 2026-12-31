package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.Serializable

@Serializable
enum class BenchmarkExecutionPolicy(val label: String) {
    DETERMINISTIC_CAPABILITY_V1("Deterministic capability"),
    PROFILE_SETTINGS_V1("Saved profile settings"),
    INTELLIGENT_EXECUTION_V1("Intelligent execution")
}

/** Keep assistance in a distinct request cohort; do not alter the accepted fixture manifest. */
internal fun BenchmarkCase.requestCategoryFor(policy: BenchmarkExecutionPolicy): String =
    if (policy == BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1 &&
        workload == GitHubEngineeringBenchmarkSuite.WORKLOAD &&
        engineeringBudget == null
    ) {
        "engineering_tools_output_4096"
    } else {
        requestCategory
    }

internal fun benchmarkReasoningRequested(policy: BenchmarkExecutionPolicy, category: String?): Boolean =
    policy == BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1 ||
        category?.startsWith(IntelligenceBenchmark.CATEGORY) == true ||
        (policy == BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1 && category?.let(::benchmarkEngineeringOutputBudget) != null)

/** Workload effort belongs to the assisted policy. Record it even when explicit Off vetoes its wire control. */
internal fun benchmarkIntelligenceEffort(policy: BenchmarkExecutionPolicy, category: String): IntelligenceEffort? {
    if (policy != BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1) return null
    return when {
        category == "speed" || category.startsWith("performance_") -> IntelligenceEffort.INSTANT
        benchmarkEngineeringOutputBudget(category) != null -> IntelligenceEffort.DEEP
        category.startsWith(IntelligenceBenchmark.CATEGORY) -> IntelligenceEffort.BALANCED
        else -> IntelligenceEffort.FAST
    }
}

/** Saved-profile fidelity is default; strict mode is an explicit benchmark opt-in. */
internal fun githubAuditExecutionPolicy(strictDeterministic: Boolean): BenchmarkExecutionPolicy =
    if (strictDeterministic) BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1 else BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1

@Serializable
enum class BenchmarkStructuredOutputMode { NATIVE_JSON_SAFE_V1, PROMPT_JSON_VERIFIED_V1, PROVIDER_JSON_OBJECT_V1, PROMPT_JSON_REMOTE_VERIFIED_V1 }

/** Request-scoped benchmark intent; never mutates the saved chat profile. */
class BenchmarkRequestContext(
    val executionPolicy: BenchmarkExecutionPolicy = BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1,
    val responseSchemaJson: String? = null,
    val requestDeadlineMs: Long? = null,
    val readinessProbe: Boolean = false,
    val structuredOutputMode: BenchmarkStructuredOutputMode = BenchmarkStructuredOutputMode.NATIVE_JSON_SAFE_V1,
    val verifiedStructuredCompatibilityKey: String? = null,
    val plannedRequestCategories: Set<String> = emptySet(),
    val outputBudgetPolicy: String = BENCHMARK_OUTPUT_FIXED_POLICY,
    val outputBudget: BenchmarkOutputBudgetDecision? = null,
    val intelligenceEffort: IntelligenceEffort? = null,
    val profileReasoningPreference: dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference? = null,
    val instantRaceControl: BenchmarkInstantRaceControl? = null
) : AbstractCoroutineContextElement(Key) {
    init {
        require(requestDeadlineMs == null || requestDeadlineMs > 0)
    }
    companion object Key : CoroutineContext.Key<BenchmarkRequestContext>
}

@Serializable
data class BenchmarkProfileSettings(
    val model: String,
    val temperature: Float?,
    val topP: Float?,
    val topK: Int?,
    val outputTokens: Int?,
    val reasoning: Boolean,
    val streaming: Boolean,
    val systemPromptDigest: String,
    val toolsDisabled: Boolean,
    val requestedAccelerator: String?,
    val providerOptionsDigest: String,
    val batchMode: Boolean? = null
)

@Serializable
data class BenchmarkSettingsEvidence(
    val source: String,
    val fields: Map<String, String>,
    val scope: String
)

@Serializable
data class BenchmarkSettingsReceipt(
    val executionPolicy: BenchmarkExecutionPolicy,
    val profile: BenchmarkProfileSettings,
    /** Legacy field: app-applied profile projection, not the pre-safety policy or wire observation. */
    val requested: BenchmarkProfileSettings,
    val overriddenFields: Set<String>,
    val responseSchemaDigest: String?,
    val structuredOutputMode: BenchmarkStructuredOutputMode? = null,
    val verifiedStructuredCompatibilityKey: String? = null,
    val appAppliedSafetyOverrides: Map<String, String> = emptyMap(),
    val appAppliedInstrumentationOverrides: Map<String, String> = emptyMap(),
    val acknowledgedGenerationIds: Set<String> = emptySet(),
    val acknowledgedFields: Set<String> = emptySet(),
    val acknowledgementScope: String = "per-generation native receipts; requested settings alone are not confirmation",
    val sent: BenchmarkSettingsEvidence? = null,
    val acknowledged: BenchmarkSettingsEvidence? = null,
    val observed: BenchmarkSettingsEvidence? = null,
    val configuredProviderOverrides: Map<String, String> = emptyMap(),
    val budgetOverrides: Map<String, String> = emptyMap(),
    val outputBudget: BenchmarkOutputBudgetDecision? = null,
    /** Pre-safety policy request. Older receipts lack this observation and must remain unknown. */
    val policyRequested: BenchmarkProfileSettings? = null
)

internal fun benchmarkProfileSettings(profile: PlatformV2) = BenchmarkProfileSettings(
    profile.model, profile.temperature, profile.topP, profile.topK, profile.maxTokens, profile.reasoning, profile.stream,
    benchmarkHash(profile.systemPrompt.orEmpty()), profile.disableAllTools, profile.accelerator,
    benchmarkHash(listOf(profile.openRouterRouting, profile.ollamaOptions).joinToString("\u0000")),
    batchMode = profile.batchMode
)

internal fun benchmarkAdapterSettings(request: dev.chungjungsoo.gptmobile.data.agent.ProviderEvent.RequestConfigured): Map<String, String> = buildMap {
    request.configuredProfileOutputTokens?.let { put("configuredProfileOutputTokens", it.toString()) }
    request.requestedOutputTokens?.let { put("requestedOutputTokens", it.toString()) }
    request.effectiveOutputTokens?.let { put("effectiveOutputTokens", it.toString()) }
    request.serializedOutputTokens?.let { put("serializedOutputTokens", it.toString()) }
    request.providerOutputCeiling?.let { put("providerOutputCeiling", it.toString()) }
    request.reasoningEffort?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,40}")) }?.let { put("reasoningEffort", it) }
    request.advertisedToolCount?.let { put("advertisedToolCount", it.toString()) }
    request.toolExecutionMode?.let { put("toolExecutionMode", it.name) }
    request.finalResponseFormat?.takeIf { it in setOf("unconstrained", "NATIVE_JSON_SAFE_V1", "PROMPT_JSON_VERIFIED_V1") }?.let { put("finalResponseFormat", it) }
    request.responseFormatMode?.takeIf { it in setOf("JSON_SCHEMA_STRICT", "JSON_SCHEMA", "JSON_OBJECT", "PROMPT_ONLY", "TEXT") }?.let { put("responseFormatMode", it) }
    request.responseSchemaDigest?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }?.let { put("responseSchemaDigest", it) }
    request.responseSchemaContract?.takeIf { it in setOf("CHAT_COMPLETIONS", "OPENAI_RESPONSES", "ANTHROPIC_MESSAGES", "GOOGLE_CONTENT") }?.let { put("responseSchemaContract", it) }
    request.responseFormatDigest?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }?.let { put("responseFormatDigest", it) }
}

/** Budget and format observations can arrive separately within one physical request. */
internal fun benchmarkMergeAdapterSettings(previous: Map<String, String>, request: dev.chungjungsoo.gptmobile.data.agent.ProviderEvent.RequestConfigured): Map<String, String> = buildMap {
    putAll(previous)
    val fields = benchmarkAdapterSettings(request)
    if ("responseFormatMode" in fields) keys.removeAll(setOf("responseFormatMode", "responseSchemaDigest", "responseSchemaContract", "responseFormatDigest"))
    putAll(fields)
}

internal fun benchmarkSettingsReceipt(profile: PlatformV2, test: BenchmarkCase, policy: BenchmarkExecutionPolicy, sample: BenchmarkSample, context: BenchmarkRequestContext? = null): BenchmarkSettingsReceipt {
    val original = benchmarkProfileSettings(profile)
    val local = profile.compatibleType == dev.chungjungsoo.gptmobile.data.model.ClientType.LITERT_LM
    val schemaSafety = local && test.responseSchemaJson != null
    val budget = if (policy == BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1) {
        null
    } else {
        context?.outputBudget ?: benchmarkOutputBudget(profile, test.requestCategoryFor(policy), context?.outputBudgetPolicy ?: BENCHMARK_OUTPUT_FIXED_POLICY)
    }
    val requested = benchmarkProfile(profile, test.category == "tools", test.requestCategoryFor(policy), policy, budget)
    val sent = benchmarkProfileSettings(if (schemaSafety) requested.copy(reasoning = false) else requested)
    val changed = buildSet {
        if (original.model != sent.model) add("model")
        if (original.temperature != sent.temperature) add("temperature")
        if (original.topP != sent.topP) add("topP")
        if (original.topK != sent.topK) add("topK")
        if (original.outputTokens != sent.outputTokens) add("outputTokens")
        if (original.reasoning != sent.reasoning) add("reasoning")
        if (original.streaming != sent.streaming) add("streaming")
        if (original.batchMode != sent.batchMode) add("batchMode")
        if (original.systemPromptDigest != sent.systemPromptDigest) add("systemPrompt")
        if (original.toolsDisabled != sent.toolsDisabled) add("toolsDisabled")
        if (original.providerOptionsDigest != sent.providerOptionsDigest) add("providerOptions")
    }
    val configurations = sample.runtimeExecutions.mapNotNull { it.configuration }
    return BenchmarkSettingsReceipt(
        policy, original, sent, changed, test.responseSchemaJson?.let(::benchmarkHash),
        structuredOutputMode = context?.structuredOutputMode?.takeIf { test.responseSchemaJson != null },
        verifiedStructuredCompatibilityKey = context?.verifiedStructuredCompatibilityKey,
        appAppliedSafetyOverrides = if (schemaSafety) mapOf("thinking" to "false", "speculativeDecoding" to "false") else emptyMap(),
        appAppliedInstrumentationOverrides = buildMap {
            if (local) put("nativeMetricsEnabled", "true")
            if (original.batchMode != sent.batchMode) put("batchMode", sent.batchMode.toString())
        },
        acknowledgedGenerationIds = configurations.map { it.generationId }.toSet(), acknowledgedFields = configurations.flatMap { it.nativeAcknowledgedFields }.toSet(),
        sent = sample.adapterRequestSettings.takeIf { it.isNotEmpty() }?.let {
            BenchmarkSettingsEvidence("ADAPTER_REQUEST_CONFIGURED", it, "Merged adapter observations for the last model round; per-round settings preserve earlier reports. Neither establishes provider acceptance.")
        },
        acknowledged = configurations.takeIf { it.isNotEmpty() }?.let {
            BenchmarkSettingsEvidence("NATIVE_CONFIGURATION_RECEIPTS", mapOf("generationReceiptCount" to it.size.toString()), "Acknowledged field names and exact values remain in per-generation native configuration receipts.")
        },
        observed = BenchmarkSettingsEvidence(
            "MEASURED_RESPONSE",
            buildMap {
                put("deliveryMode", sample.deliveryMode)
                put("chunks", sample.chunks.toString())
                put("settingsConfirmed", sample.effectiveSettingsConfirmed.toString())
                put("cacheRegime", sample.cacheRegime)
                put("roundsWithAdapterSettings", sample.rounds.count { it.requestSettings.isNotEmpty() }.toString())
                put("roundsWithPositiveSettingsConfirmation", sample.rounds.count { it.settingsConfirmedByProvider == true }.toString())
                put("roundsWithBoundSettingsConfirmation", sample.rounds.count { it.settingsConfirmationOwner != null }.toString())
                putAll(benchmarkServingRouteFields(sample))
                sample.reportedCachedPromptTokens?.let { put("lastReportedCachedPromptTokens", it.toString()) }
                sample.providerHttpStatus?.let { put("httpStatus", it.toString()) }
                sample.reasoningTokens?.let { put("reportedReasoningTokens", it.toString()) }
                val observedDisableRounds = sample.rounds.mapNotNull { it.reportedReasoningDespiteDisable() }
                if (observedDisableRounds.isNotEmpty()) {
                    put("reasoningDisableObservedRounds", observedDisableRounds.size.toString())
                    put("reasoningDisablePositiveUsageRounds", observedDisableRounds.count { it }.toString())
                }
            },
            "Serving identity comes only from bound response metadata. Missing or conflicting routes remain unknown. Delivery, usage and a serving-provider name do not establish hidden sampling settings or a model revision."
        ),
        configuredProviderOverrides = benchmarkProviderSettingOverrides(requested),
        budgetOverrides = test.engineeringBudget?.let { mapOf("outputTokensPerGeneration" to it.outputTokensPerGeneration.toString(), "maxModelRounds" to it.maxModelRounds.toString(), "maxToolCalls" to it.maxToolCalls.toString(), "taskDeadlineMs" to it.taskDeadlineMs.toString(), "maxRepairAttempts" to it.maxRepairAttempts.toString()) }.orEmpty(),
        outputBudget = budget,
        policyRequested = benchmarkProfileSettings(requested)
    )
}

@Serializable
enum class BenchmarkReadinessStatus { PASSED, FAILED, UNSUPPORTED, UNKNOWN, NOT_REQUIRED, NOT_STARTED }

@Serializable
data class BenchmarkReadinessCheck(
    val id: String,
    val status: BenchmarkReadinessStatus,
    val detail: String? = null,
    val durationMs: Long? = null,
    val sample: BenchmarkSample? = null,
    /** Unstarted readiness work refers to the original failure, never a new provider incident. */
    val causedByEventId: String? = null
)

@Serializable
data class BenchmarkReadinessProbe(
    val id: String,
    val structuredOutputMode: BenchmarkStructuredOutputMode,
    val sample: BenchmarkSample?,
    val compatibilityKey: String?,
    val passed: Boolean,
    val schemaDigest: String? = null,
    val state: String = "TERMINAL"
)

@Serializable
data class BenchmarkReadinessReceipt(
    val startedAt: Long,
    val finishedAt: Long?,
    val checks: List<BenchmarkReadinessCheck>,
    val requiredCheckIds: Set<String>,
    val executionPolicy: BenchmarkExecutionPolicy? = null,
    val compatibilityKey: String? = null,
    val probes: List<BenchmarkReadinessProbe> = emptyList(),
    val structuredOutputMode: BenchmarkStructuredOutputMode = BenchmarkStructuredOutputMode.NATIVE_JSON_SAFE_V1,
    val verifiedStructuredCompatibilityKey: String? = null,
    val nativePrimaryFailureRetained: Boolean = false,
    val schemaModes: Map<String, BenchmarkStructuredOutputMode> = emptyMap(),
    val verifiedStructuredCompatibilityKeys: Map<String, String> = emptyMap(),
    val policy: String = "benchmark-readiness-v1",
    val scopedBlockedCheckIds: Set<String> = emptySet(),
    val rootFailure: BenchmarkFailure? = null,
    val reuse: BenchmarkSetupReuse? = null,
    val setupRefreshReason: String? = null,
    val outputBudgetPolicy: String = BENCHMARK_OUTPUT_FIXED_POLICY,
    val outputBudgets: Map<String, BenchmarkOutputBudgetDecision> = emptyMap(),
    /** Capability canaries are unscored observations, not proof of full engineering qualification. */
    val workloadQualificationPolicy: String? = null
) {
    private val checksPassed: Boolean get() = finishedAt != null && requiredCheckIds.isNotEmpty() && requiredCheckIds.all { id -> checks.singleOrNull { it.id == id }?.status == BenchmarkReadinessStatus.PASSED }
    val ready: Boolean get() = policy != BENCHMARK_QUICK_READINESS_POLICY && reuse == null && checksPassed

    /** A failed capability probe is not a successful overall readiness check. */
    val independentCasesReady: Boolean get() = ready ||
        (policy == BENCHMARK_QUICK_READINESS_POLICY && checksPassed && reuse?.status == "CANARIES_CONFIRMED" && reuse.freshCanaryPassed && reuse.reusedCheckIds.isNotEmpty()) ||
        (
            finishedAt != null &&
                policy == "benchmark-readiness-scoped-v1" &&
                scopedBlockedCheckIds.isNotEmpty() &&
                "initialization" in requiredCheckIds &&
                scopedBlockedCheckIds.all { id ->
                    id in requiredCheckIds &&
                        (id == "tools" || id.startsWith("json:") || id in setOf(BENCHMARK_VISIBLE_READINESS, BENCHMARK_ENGINEERING_READINESS)) &&
                        checks.singleOrNull { it.id == id }?.let { check ->
                            check.status == BenchmarkReadinessStatus.FAILED && check.sample?.let { benchmarkCanScopeReadinessFailure(id, it) } == true
                        } == true
                } &&
                requiredCheckIds.all { id -> id in scopedBlockedCheckIds || checks.singleOrNull { it.id == id }?.status == BenchmarkReadinessStatus.PASSED }
            )
}

/** Legacy enrollment keys remain readable; each explicit policy owns a separate revision. */
internal fun benchmarkEnrollmentKey(profileUid: String, policy: BenchmarkExecutionPolicy?): String =
    policy?.let { "benchmark-policy:${it.name}:$profileUid" } ?: profileUid

internal fun benchmarkEnrolledRevision(enrollment: Map<String, String>, run: BenchmarkRun): String? =
    enrollment[benchmarkEnrollmentKey(run.profileUid, run.executionPolicy)]
        ?: enrollment[run.profileUid].takeIf { run.executionPolicy == BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1 }

internal fun benchmarkEnrollment(profiles: List<PlatformV2>, localEnvironment: String): Map<String, String> = buildMap {
    profiles.forEach { profile ->
        put(profile.uid, benchmarkConfigKey(profile, localEnvironment, BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1))
        BenchmarkExecutionPolicy.entries.forEach { policy -> put(benchmarkEnrollmentKey(profile.uid, policy), benchmarkConfigKey(profile, localEnvironment, policy)) }
    }
}

internal fun benchmarkReadinessExclusion(run: BenchmarkRun): String? = when {
    run.targetedRetestOfRunId != null -> "TARGETED_WORKLOAD_RETEST_NOT_RANKED"
    run.setupMode == BenchmarkSetupMode.QUICK_RETEST || run.readiness?.reuse != null -> "QUICK_RETEST_REQUIRES_FULL_QUALIFICATION"
    run.readiness?.nativePrimaryFailureRetained == true -> "PRIMARY_STRUCTURED_FAILURE_RETAINED"
    run.suiteVersion >= 10 && run.mode !in setOf(BenchmarkMode.QUICK, BenchmarkMode.DELEGATION) && run.readiness?.ready != true -> "FINISHED_POSITIVE_READINESS_NOT_RECORDED"
    else -> null
}

/** Bounded public generation fields only; endpoints, account options and credentials are not exported. */
internal fun benchmarkProviderSettingOverrides(profile: PlatformV2): Map<String, String> {
    val raw = when (profile.compatibleType) {
        dev.chungjungsoo.gptmobile.data.model.ClientType.OPENROUTER -> profile.openRouterRouting
        dev.chungjungsoo.gptmobile.data.model.ClientType.OLLAMA -> profile.ollamaOptions
        else -> null
    } ?: return emptyMap()
    val values = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(raw) as? kotlinx.serialization.json.JsonObject }.getOrNull() ?: return emptyMap()
    return values.filterKeys { it in setOf("stream", "temperature", "top_p", "top_k", "max_tokens", "num_predict", "seed") }
        .mapNotNull { (key, value) -> (value as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf { it.length <= 64 }?.let { key to it } }.toMap()
}
