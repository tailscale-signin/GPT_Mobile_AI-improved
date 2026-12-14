package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ProviderUsageCounter
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.measuredUsageSource
import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive

/** One isolated attempt with small collection, validation and accounting methods. */
internal class BenchmarkCaseExecution(
    private val openSession: suspend (List<ConversationTurn>, List<AgentTool>) -> AgentProviderSession,
    private val now: () -> Long,
    private val onInterrupted: (BenchmarkSample) -> Unit,
    private val observeRuntime: () -> dev.chungjungsoo.gptmobile.data.localruntime.RuntimeExecutionReceipt?,
    private val test: BenchmarkCase,
    private val assisted: Boolean = false,
    private val allowAssistedFinalRepair: Boolean = false,
    private val trackInvocationUsage: Boolean = false,
    private val onProgress: (String) -> Unit = {}
) {
    private val started = now()
    private val phases = BenchmarkPhaseTimeline(started, now)
    private val text = StringBuilder()
    private val segments = mutableListOf<dev.chungjungsoo.gptmobile.data.localruntime.LocalInferenceMetrics>()
    private val rounds = mutableListOf<BenchmarkRoundMetrics>()
    private val executionReceipts = linkedMapOf<String, dev.chungjungsoo.gptmobile.data.localruntime.RuntimeExecutionReceipt>()
    private val observedNativeOperations = mutableSetOf<Long>()
    private val roundNativeOperations = mutableSetOf<Long>()
    private var nativeEntryObserved = false
    private var nativeTerminalObserved = false
    private var validation: BenchmarkValidationResult? = null
    private var configured: ProviderEvent.RequestConfigured? = null
    private var adapterSettings: Map<String, String> = emptyMap()
    private var first: Long? = null
    private var firstChunkCharacters = 0
    private var lastChunk: Long? = null
    private var longestGap: Long? = null
    private var chunks = 0
    private var inputTokens = 0
    private var roundInputTokens = 0
    private var roundInputUsage = ProviderUsageCounter()
    private var roundOutputUsage = ProviderUsageCounter()
    private var roundReasoningUsage = ProviderUsageCounter()
    private var roundInvocationUsage = BenchmarkInvocationUsageCollector()
    private var tokens = 0
    private var estimated = false
    private var roundTokens: Int? = null
    private var publicWorkflowPlan: BenchmarkPublicWorkflowPlan? = null
    private var interimOutputTokensRemaining: Int? = null
    private var roundStart = 0
    private var roundStartedAt: Long? = null
    private var finalRoundStart: Int? = null
    private val textArrivals = mutableListOf<BenchmarkTextArrival>()
    private val roundProviderTiming = linkedSetOf<BenchmarkProviderTimingReceipt>()
    private var roundProviderTimingTruncated = false
    private val roundReasoningControls = BenchmarkReasoningEvidenceCollector()
    private var interruptedRepairOutcome: BenchmarkAssistedOutcome? = null
    private var outputBudgetPolicy = "benchmark-output-fixed-v1"
    private val roundReportedModels = linkedSetOf<String>()
    private val roundSettings = mutableListOf<BenchmarkRoundSettingsObservation>()
    private val roundCache = linkedSetOf<BenchmarkCacheObservation>()
    private var roundSettingsConfirmed: Boolean? = null
    private var roundSettingsOwner: BenchmarkSettingsConfirmationOwner? = null
    private var roundSettingsOwnerConflict = false
    private var roundSettingsTruncated = false
    private var roundAccounted = true
    private var providerFailure: ProviderEvent.Failed? = null
    private var providerFailureStage: String? = null
    private var providerHttpStatus: Int? = null
    private var gatewayJobIdHash: String? = null
    private var providerRequestIdHash: String? = null
    private var providerDecodeTokensPerSecond: Double? = null
    private var gatewayBackendTimingMs: Map<String, Double> = emptyMap()
    private var reportedCachedPromptTokens: Int? = null
    private var finishReason: String? = null
    private var terminalReceived = false
    private var observedAnswerLength = 0
    private var truncatedAnswerHash: String? = null
    private var retryDurationMs = 0L
    private var reconnectAttempts = 0
    private var requestedOutputTokens: Int? = null
    private var effectiveRequestOutputTokens: Int? = null
    private var requestedReasoningEffort: String? = null
    private var nativeMetrics: dev.chungjungsoo.gptmobile.data.localruntime.NativeInferenceMetrics? = null
    private val calls = linkedMapOf<String, ProviderEvent.ToolCall>()
    private val fixtureCallReceipts = linkedMapOf<String, BenchmarkFixtureCallReceipt>()
    private val fixtureReplayReceipts = mutableListOf<BenchmarkFixtureReplayReceipt>()
    private val maxToolCalls = test.engineeringBudget?.maxToolCalls ?: if (test.workload == GitHubEngineeringBenchmarkSuite.WORKLOAD) 10 else 3
    private val maxModelRounds = test.engineeringBudget?.maxModelRounds ?: if (test.workload == GitHubEngineeringBenchmarkSuite.WORKLOAD) 10 else 3
    private val dispatchGate = BenchmarkFixtureDispatchGate(maxToolCalls)
    private var toolCallLimitReached = false
    private var toolNoProgressReached = false
    private var fixtureRoundRetired = false
    private val progressGuard = BenchmarkFixtureProgressGuard(test.engineeringBudget?.maxRepairAttempts ?: 2)
    private val guardEngineeringProgress = test.workload == GitHubEngineeringBenchmarkSuite.WORKLOAD

    private fun recordFixtureDisposition(callId: String, disposition: String, errorCode: String? = null, result: AgentToolResult? = null) {
        val receipt = fixtureCallReceipts[callId] ?: return
        val body = (result?.content as? ToolResultContent.Text)?.text
        fixtureCallReceipts[callId] = receipt.copy(
            disposition = disposition,
            errorCode = errorCode,
            resultDigest = body?.let(::benchmarkHash) ?: receipt.resultDigest,
            resultCharacters = body?.length ?: receipt.resultCharacters,
            dispatched = result?.dispatched ?: false.takeIf { disposition.startsWith("REJECTED_") } ?: receipt.dispatched
        )
    }

    private fun recordFixtureProgress(call: ProviderEvent.ToolCall, before: Int?, result: AgentToolResult): Boolean {
        val advanced = scenario.relevantProgress(call, before, result)
        fixtureCallReceipts[call.callId]?.let { receipt ->
            fixtureCallReceipts[call.callId] = receipt.copy(
                workflowStepBefore = before,
                workflowStepAfter = scenario.workflowStep,
                relevantProgress = advanced
            )
        }
        return advanced
    }

    private fun observeFixtureCall(call: ProviderEvent.ToolCall) {
        val action = scenario.declaredAction(call)
        val arguments = scenario.argumentEvidence(call)
        val previous = fixtureCallReceipts.values.lastOrNull {
            it.toolName == call.name &&
                (action == null || it.action == action) &&
                (it.contractFailureCode != null || it.schemaValid == false || it.errorCode != null)
        }
        fixtureCallReceipts[call.callId] = benchmarkFixtureCallReceipt(
            calls.size,
            rounds.size,
            call.callId,
            scenario.tools.singleOrNull { it.definition.name == call.name }?.definition,
            call.arguments
        ).copy(
            action = action,
            argumentEvidence = arguments,
            missingFields = arguments.missingFieldNames,
            contractFailureCode = scenario.contractFailure(call),
            workflowStepBefore = scenario.workflowStep,
            correctionOfCallIdHash = previous?.callIdHash
        )
    }

    private fun fixtureAssessment(answer: String, complete: Boolean): BenchmarkToolAssessment {
        val assessment = scenario.assess(calls.values.toList(), successful, expectedErrors, answer, text.toString(), complete)
        val receipts = fixtureCallReceipts.values.toList()
        val firstFailure = receipts.firstOrNull { benchmarkPrimaryToolFailure(listOf(it)) != null }
        val following = firstFailure?.let { failure ->
            (rounds.toList() + if (roundAccounted) emptyList() else listOf(roundMetrics())).filter { it.round > failure.round }
        }
        val dimensions = benchmarkToolDimensions(assessment, receipts, validation?.factualCorrect)
        return assessment.copy(
            policy = "benchmark-tool-dimensions-v3",
            argumentsCorrect = dimensions.issuedValuesCorrect,
            dimensions = dimensions,
            primaryFailureCode = benchmarkPrimaryToolFailure(receipts, assessment.finalFormatCompliant),
            recoveryAdditionalRounds = following?.size,
            recoveryInputTokens = following?.takeIf { it.all { round -> round.inputTokenConfidence == "final_reported" } }?.sumOf { it.inputTokens },
            recoveryOutputTokens = following?.takeIf { it.all { round -> round.outputTokenConfidence == "final_reported" } }?.sumOf { it.outputTokens },
            recoveryElapsedMs = following?.takeIf { it.all { round -> round.elapsedMs != null } }?.sumOf { it.elapsedMs ?: 0 }
        )
    }

    private fun prepareFixtureDispatch(call: ProviderEvent.ToolCall) {
        fixtureCallReceipts[call.callId]?.let { receipt ->
            val arguments = scenario.argumentEvidence(call)
            fixtureCallReceipts[call.callId] = receipt.copy(
                argumentEvidence = arguments,
                missingFields = arguments.missingFieldNames,
                contractFailureCode = scenario.contractFailure(call),
                workflowStepBefore = scenario.workflowStep
            )
        }
    }

    private fun fixtureResult(call: ProviderEvent.ToolCall, result: AgentToolResult) {
        if (scenario.valid(call) && result.dispatched && !result.isError) successful.add(call.callId)
        val expected = scenario.expectedError(call, result)
        if (expected) expectedErrors.add(call.callId)
        val disposition = when {
            dispatchGate.wasDenied(call.callId) -> "REJECTED_BUDGET"
            !result.dispatched -> "REJECTED_BEFORE_DISPATCH"
            !dispatchGate.wasAdmitted(call.callId) -> "RESULT_OBSERVED_DISPATCH_UNCONFIRMED"
            expected -> "EXECUTED_EXPECTED_ERROR"
            result.isError -> "EXECUTED_ERROR"
            else -> "EXECUTED_SUCCESS"
        }
        recordFixtureDisposition(call.callId, disposition, result.errorCode?.takeIf { it.matches(Regex("(?:BENCHMARK|SIMULATED|FIXTURE|MODEL_TOOL)_[A-Z0-9_]{1,64}")) }, result)
        if (publicFinalField != null && scenario.valid(call) && result.dispatched && !result.isError && result.errorCode == null && dispatchGate.wasAdmitted(call.callId)) {
            val body = when (val content = result.content) {
                is ToolResultContent.Json -> content.value
                is ToolResultContent.Text -> JsonPrimitive(content.text)
                else -> null
            }
            if (body != null) {
                dev.chungjungsoo.gptmobile.data.agent.RequestedFinalOutput.publicValues(publicFinalField, body).forEach { value ->
                    publicScalarEvidence.add(BenchmarkPublicScalar(benchmarkHash(call.callId), publicFinalField, value))
                }
            }
        }
    }
    private val successful = mutableSetOf<String>()
    private val publicFinalField = benchmarkPublicFinalField(test)
    private val publicScalarEvidence = mutableListOf<BenchmarkPublicScalar>()
    private val code = test.expected.takeIf { test.calculatorExpression != null || test.workload == "permanent_error_decision" } ?: "PKG-${UUID.randomUUID().toString().take(8)}"
    private val scenario = BenchmarkToolScenario(test, code, assisted)
    private val expectedErrors = mutableSetOf<String>()

    /** Completed tool rounds without a usable final answer are graded as model failures. */
    private var toolRoundLimitReached = false
    private fun captureExecution(observed: dev.chungjungsoo.gptmobile.data.localruntime.RuntimeExecutionReceipt? = observeRuntime()) {
        val receipt = observed ?: return
        if (receipt.nativeOperationId !in observedNativeOperations || receipt.observedAtElapsedMs?.let { it < started } == true) return
        val key = listOf(receipt.workerGenerationId, receipt.runtimeRequestId, receipt.physicalAttemptId, receipt.nativeOperationId).joinToString("|")
        val previous = executionReceipts[key]
        executionReceipts[key] = receipt.retainingBenchmarkFacts(previous)
        nativeEntryObserved = nativeEntryObserved || receipt.knownDispatched
        if (receipt.nativeOperationId in roundNativeOperations && receipt.hasNativeTerminal) {
            nativeTerminalObserved = true
            if (finishReason == null && receipt.terminalKind == "output_limit") finishReason = "output_limit"
        }
    }
    private fun roundInputSource() = if (roundInputUsage.value != null) roundInputUsage.source else "unknown"
    private fun roundOutputSource() = if (roundOutputUsage.value != null) {
        roundOutputUsage.source
    } else if (text.length > roundStart) {
        "estimated_characters"
    } else {
        "unknown"
    }
    private fun roundOutputConfidence() = if (roundOutputUsage.value != null) {
        benchmarkUsageConfidence(roundOutputUsage)
    } else if (text.length > roundStart) {
        "estimated"
    } else {
        "unknown"
    }
    private fun roundMetrics(): BenchmarkRoundMetrics = BenchmarkRoundMetrics(
        round = rounds.size,
        inputTokens = roundInputTokens,
        outputTokens = roundTokens ?: ((text.length - roundStart + 3) / 4),
        estimatedOutput = !measuredUsageSource(roundOutputUsage.source, roundOutputUsage.phase),
        finishReason = finishReason,
        terminalReceived = terminalReceived,
        inputTokenSource = roundInputSource(),
        outputTokenSource = roundOutputSource(),
        inputTokenConfidence = benchmarkUsageConfidence(roundInputUsage),
        outputTokenConfidence = roundOutputConfidence(),
        reasoningTokens = roundReasoningUsage.value?.toInt(),
        reasoningTokenSource = if (roundReasoningUsage.value == null) "unknown" else roundReasoningUsage.source,
        reasoningTokenConfidence = benchmarkUsageConfidence(roundReasoningUsage),
        elapsedMs = roundStartedAt?.let { (now() - it).coerceAtLeast(0) },
        providerTimingObservations = roundProviderTiming.toList(),
        providerTimingTruncated = roundProviderTimingTruncated,
        reportedModelIds = roundReportedModels.toList(),
        requestSettings = roundSettings.toList(),
        cacheObservations = roundCache.toList(),
        settingsConfirmedByProvider = roundSettingsConfirmed,
        settingsObservationsTruncated = roundSettingsTruncated,
        reasoningControls = roundReasoningControls.observations,
        reasoningControlsTruncated = roundReasoningControls.truncated,
        interimOutputTokensRemaining = interimOutputTokensRemaining,
        publicWorkflowPlan = publicWorkflowPlan,
        settingsConfirmationOwner = roundSettingsOwner.takeUnless { roundSettingsOwnerConflict },
        invocationUsage = if (trackInvocationUsage) roundInvocationUsage.snapshot() else emptyList(),
        invocationUsageTruncated = trackInvocationUsage && roundInvocationUsage.truncated
    )

    private fun sample(outcome: BenchmarkOutcome, error: String? = null): BenchmarkSample {
        captureExecution()
        val measuredAt = now()
        val intervals = phases.snapshot(measuredAt)
        val raw = text.toString()
        val output = if (test.category == "tools") benchmarkOutputView(raw) else BenchmarkOutputView(raw.trim(), listOf(BenchmarkOutputPart(BenchmarkOutputChannel.FINAL_ANSWER, 0, raw.length)), true, false)
        return BenchmarkSample(
            test.id, test.label, test.category, outcome, (measuredAt - started).coerceAtLeast(0), first,
            tokens + if (roundAccounted) 0 else roundTokens ?: ((text.length - roundStart + 3) / 4),
            estimated || rounds.isEmpty() && roundAccounted || (!roundAccounted && !measuredUsageSource(roundOutputUsage.source, roundOutputUsage.phase)), text.length, chunks, longestGap, calls.size, successful.size,
            text.take(1000).toString(), error, lastChunk?.let { it - started }, nativeMetrics, inputTokens + if (roundAccounted) 0 else roundInputTokens,
            referenceTokens = ReferenceTextTokenizer.starts(text.toString()).size,
            referenceDecodeTokens = ReferenceTextTokenizer.starts(text.toString()).count { it >= firstChunkCharacters },
            tokenBasis = ReferenceTextTokenizer.VERSION,
            warmup = test.warmup,
            workload = test.workload,
            firstChunkCharacters = firstChunkCharacters,
            finishReason = finishReason,
            retryDurationMs = retryDurationMs,
            reconnectAttempts = reconnectAttempts,
            requestedOutputTokens = requestedOutputTokens,
            effectiveRequestOutputTokens = effectiveRequestOutputTokens,
            requestedReasoningEffort = requestedReasoningEffort,
            completionKind = when {
                finishReason?.lowercase() in setOf("length", "max_tokens", "output_limit") && (test.category == "speed" || test.performanceTrial?.acceptsOutputLimit == true) -> "benchmark_cutoff"
                finishReason?.lowercase() in setOf("length", "max_tokens", "output_limit") -> "output_limit"
                outcome == BenchmarkOutcome.ERROR -> "interrupted_or_failed"
                outcome == BenchmarkOutcome.PASSED || outcome == BenchmarkOutcome.FAILED -> "complete"
                else -> "unknown"
            },
            localSegments = segments.toList(),
            rounds = rounds.toList() + if (!roundAccounted && (roundInputUsage.value != null || roundOutputUsage.value != null || roundReasoningUsage.value != null || trackInvocationUsage && roundInvocationUsage.snapshot().isNotEmpty() || roundReasoningControls.observations.isNotEmpty() || roundSettings.isNotEmpty() || roundProviderTiming.isNotEmpty() || text.length > roundStart || terminalReceived || fixtureCallReceipts.values.any { it.round == rounds.size })) {
                listOf(roundMetrics())
            } else {
                emptyList()
            },
            inputImageCount = configured?.inputImageCount,
            inputModalities = configured?.inputModalities.orEmpty(),
            languageBackend = configured?.languageBackend,
            visionBackend = configured?.visionBackend,
            finalResponseFormat = configured?.finalResponseFormat,
            requestDispatched = if (nativeEntryObserved || chunks > 0 || calls.isNotEmpty() || terminalReceived || rounds.isNotEmpty()) true else null,
            terminalReceived = terminalReceived || nativeTerminalObserved,
            canonicalAnswer = text.toString(), answerHash = truncatedAnswerHash ?: benchmarkHash(text.toString()), answerLength = maxOf(observedAnswerLength, text.length), answerTruncated = truncatedAnswerHash != null,
            fixtureHash = benchmarkHash(test.id + "\u0000" + test.prompt + "\u0000" + test.expected),
            validatorVersion = test.validatorVersion,
            deliveryMode = if (chunks > 1) {
                "streaming"
            } else if (chunks == 1) {
                "buffered"
            } else {
                "no_visible_answer"
            },
            invocationUsageTracked = trackInvocationUsage,
            inputTokenSource = benchmarkCombinedTokenSource(rounds.map { it.inputTokenSource } + if (roundAccounted) emptyList() else listOf(roundInputSource())),
            outputTokenSource = benchmarkCombinedTokenSource(rounds.map { it.outputTokenSource } + if (roundAccounted) emptyList() else listOf(roundOutputSource())),
            inputTokenConfidence = benchmarkCombinedConfidence(rounds.map { it.inputTokenConfidence } + if (roundAccounted) emptyList() else listOf(benchmarkUsageConfidence(roundInputUsage))),
            outputTokenConfidence = benchmarkCombinedConfidence(rounds.map { it.outputTokenConfidence } + if (roundAccounted) emptyList() else listOf(roundOutputConfidence())),
            phaseIntervals = intervals,
            phaseElapsedMs = phases.elapsedByPhase(measuredAt),
            phaseIntervalsTruncated = phases.truncated,
            measurementStartedMonotonicMs = started,
            reasoningTokens = (rounds.mapNotNull { it.reasoningTokens } + if (roundAccounted) emptyList() else listOfNotNull(roundReasoningUsage.value?.toInt())).takeIf { it.isNotEmpty() }?.sumOf { it.toLong() }?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt(),
            reasoningTokenSource = benchmarkCombinedTokenSource(rounds.map { it.reasoningTokenSource } + if (roundAccounted) emptyList() else listOf(if (roundReasoningUsage.value == null) "unknown" else roundReasoningUsage.source)),
            reasoningTokenConfidence = benchmarkCombinedConfidence(rounds.map { it.reasoningTokenConfidence } + if (roundAccounted) emptyList() else listOf(benchmarkUsageConfidence(roundReasoningUsage))),
            validation = validation,
            providerHttpStatus = providerHttpStatus,
            gatewayJobIdHash = gatewayJobIdHash,
            providerRequestIdHash = providerRequestIdHash,
            providerDecodeTokensPerSecond = providerDecodeTokensPerSecond,
            gatewayBackendTimingMs = gatewayBackendTimingMs,
            reportedCachedPromptTokens = reportedCachedPromptTokens,
            runtimeExecutions = executionReceipts.values.toList(),
            outputParts = output.parts,
            finalAnswer = output.finalAnswer.takeUnless { toolCallLimitReached || toolRoundLimitReached || toolNoProgressReached },
            repetitionDiagnostic = benchmarkRepetitionDiagnostic(output.finalAnswer),
            fixtureContentHash = test.contentHash,
            repeatIndex = test.repeatIndex,
            requestAdmitted = true.takeIf { nativeEntryObserved || chunks > 0 || calls.isNotEmpty() },
            nativeMetricScope = "last_segment; token totals aggregate the adapter invocation",
            generationDurationMs = benchmarkNativeGenerationDuration(executionReceipts.values.toList()),
            intelligenceSemantics = benchmarkIntelligenceEvidence(test, text.toString(), outcome in setOf(BenchmarkOutcome.PASSED, BenchmarkOutcome.FAILED)),
            toolAssessment = if (test.category == "tools") fixtureAssessment(output.finalAnswer, outcome in setOf(BenchmarkOutcome.PASSED, BenchmarkOutcome.FAILED)) else null,
            evidenceScope = when (test.workload) {
                GitHubProfileAuditSuite.WORKLOAD -> "OFFLINE_TOOL_CONTRACT"
                GitHubEngineeringBenchmarkSuite.WORKLOAD -> "OFFLINE_ENGINEERING_SIMULATION"
                else -> "SYNTHETIC_BENCHMARK"
            },
            performanceTrial = test.performanceTrial,
            fixtureCallReceipts = fixtureCallReceipts.values.toList(),
            fixtureReplayReceipts = fixtureReplayReceipts.toList(),
            firstPublicProgressMs = if (output.protocolComplete && test.outputPolicy == "TYPED_PROGRESS_V1") benchmarkChannelArrival(raw, output.parts, textArrivals, BenchmarkOutputChannel.PUBLIC_PROGRESS) else null,
            firstFinalAnswerMs = finalRoundStart?.takeIf { output.protocolComplete && truncatedAnswerHash == null }?.let {
                benchmarkChannelArrival(raw, output.parts, textArrivals, BenchmarkOutputChannel.FINAL_ANSWER, it)
            },
            fixtureRoundRetired = fixtureRoundRetired.takeIf { test.category == "tools" },
            fixtureExecutionPolicy = test.fixtureExecutionPolicy,
            adapterRequestSettings = adapterSettings.toMap(),
            outputBudgetPolicy = outputBudgetPolicy
        )
    }
    private var roundCompleted = false

    suspend fun run(limitMs: Long): BenchmarkSample {
        outputBudgetPolicy = kotlinx.coroutines.currentCoroutineContext()[BenchmarkRequestContext]?.outputBudgetPolicy ?: "benchmark-output-fixed-v1"
        try {
            val finished = withTimeoutOrNull(limitMs) { generate() }
            if (finished != true) {
                return sample(
                    BenchmarkOutcome.TIMED_OUT,
                    "Exceeded ${limitMs / 1000}s remaining per-test limit"
                ).copy(failureCategory = "REQUEST_DEADLINE_EXCEEDED", failure = BenchmarkFailure("REQUEST_DEADLINE_EXCEEDED", phases.phase, "Exceeded ${limitMs / 1000}s per-test deadline", owner = "request", retryable = true), runtimeStage = phases.phase, timingEligible = false, throughputExclusion = "REQUEST_DEADLINE_EXCEEDED")
            }
            if (toolCallLimitReached || toolNoProgressReached) {
                val failure = BenchmarkFailure(
                    if (toolCallLimitReached) BENCHMARK_TOOL_CALL_LIMIT else benchmarkPrimaryToolFailure(fixtureCallReceipts.values.toList()) ?: BENCHMARK_TOOL_NO_PROGRESS,
                    "fixture_tools",
                    if (toolCallLimitReached) "Tool call budget exhausted; the provider round was retained and no further fixture operation was admitted." else "Engineering fixture made no progress within its bounded repair attempts; independent cases may continue after retirement.",
                    owner = "request",
                    scope = "request",
                    failureScope = BenchmarkFailureScope.REQUEST
                )
                return sample(BenchmarkOutcome.ERROR, failure.message).copy(
                    failureCategory = failure.code,
                    failure = failure,
                    runtimeStage = failure.stage,
                    completionKind = if (toolCallLimitReached) "tool_call_limit" else "tool_no_progress",
                    timingEligible = false,
                    throughputExclusion = failure.code
                )
            }
            val original = validate()
            if (!assisted || !allowAssistedFinalRepair || test.fixtureExecutionPolicy != BENCHMARK_FIXTURE_EXECUTION_POLICY || nativeEntryObserved || providerFailure != null || rounds.size >= maxModelRounds || !roundCompleted) return original
            val verified = scenario.verifiedWorkflow(calls.values.toList(), successful, expectedErrors)
            if (benchmarkFinalRepairKind(test, original, verified) == null) return original
            phases.transition("assisted_repair")
            val repair = benchmarkRepairFinalAnswer(test, original, code, verified, limitMs - (now() - started), openSession, now) { receipt ->
                interruptedRepairOutcome = BenchmarkAssistedOutcome(verified, false, false, taskValidationPassed = false, repair = receipt)
            } ?: return original
            val repairedAt = now()
            return original.copy(
                phaseIntervals = phases.snapshot(repairedAt),
                phaseElapsedMs = phases.elapsedByPhase(repairedAt),
                phaseIntervalsTruncated = phases.truncated,
                assistedOutcome = BenchmarkAssistedOutcome(
                    verifiedWorkflow = verified,
                    deliveredAnswerMatches = repair.outcome == "PASSED",
                    correctedFormat = repair.kind == "FORMAT" && repair.outcome == "PASSED",
                    correctedAnswerDigest = repair.answerHash.takeIf { repair.outcome == "PASSED" },
                    taskValidationPassed = repair.outcome == "PASSED",
                    repair = repair
                )
            )
        } catch (cancel: CancellationException) {
            onInterrupted(sample(BenchmarkOutcome.CANCELED, "Request interrupted; observed output is retained.").copy(timingEligible = false, throughputExclusion = "INTERRUPTED", assistedOutcome = interruptedRepairOutcome))
            throw cancel
        } catch (error: Exception) {
            if (error is BenchmarkStorageFailure) throw error
            captureExecution()
            val qnn = generateSequence<Throwable>(error) { it.cause }
                .filterIsInstance<dev.chungjungsoo.gptmobile.data.localruntime.QnnRuntimeFailure>()
                .firstOrNull()
            val detail = error.message.orEmpty()
            val reportedQnnStage = Regex("QNN ([A-Z_]+) failed \\[").find(detail)?.groupValues?.getOrNull(1)
            val classified = benchmarkFailure(error, qnn?.stage?.name?.lowercase() ?: reportedQnnStage?.lowercase() ?: providerFailureStage ?: phases.phase)
            // Older native adapters may omit the error code. A matching current-round
            // native return is stronger evidence than their generic failure text,
            // but must not replace an explicit provider or transport failure.
            val confirmedNativeOutputLimit = classified.code == "EXECUTION_FAILED" &&
                providerFailure?.errorCode == null &&
                executionReceipts.values.any { it.nativeOperationId in roundNativeOperations && it.hasNativeTerminal && it.terminalKind == "output_limit" }
            val closedOutputFailure = classified.code in setOf("OUTPUT_LIMIT", "LOCAL_OUTPUT_LIMIT", "NO_VISIBLE_ANSWER", "REASONING_BUDGET_EXHAUSTED") ||
                confirmedNativeOutputLimit ||
                providerFailure == null &&
                detail == "Provider ended without a completion event"
            val outputLimitFailure = closedOutputFailure && finishReason?.lowercase() in setOf("length", "max_tokens", "output_limit")
            val outcome = when {
                classified.code == "NO_VISIBLE_ANSWER" || text.isBlank() && outputLimitFailure -> BenchmarkOutcome.ERROR
                outputLimitFailure && text.isNotBlank() -> BenchmarkOutcome.PARTIAL
                else -> classified.outcome()
            }
            val failure = if (outputLimitFailure) {
                benchmarkOutputBudgetFailure(finishReason, text.length, roundReasoningUsage.value?.toInt(), roundOutputUsage.value?.toInt()) ?: classified
            } else {
                classified
            }
            val raw = text.toString()
            val output = benchmarkOutputView(raw)
            val answer = if (test.outputPolicy == "TYPED_PROGRESS_V1" && output.protocolComplete) output.finalAnswer else raw.trim()
            if (answer.isNotBlank()) {
                validation = benchmarkValidation(test, raw, answer, if (test.category == "tools") code else test.expected, false, if (test.category == "tools") scenario.passed(calls.values.toList(), successful, expectedErrors) else null, listOf(failure.code))
            }
            val attemptNotDispatched = providerFailure?.failureDetails?.get("attempt_dispatch_state") == JsonPrimitive("NOT_DISPATCHED")
            // A capability/preparation HTTP response is not a generation response.
            val failureHttpStatus = if (attemptNotDispatched) {
                providerHttpStatus
            } else {
                (providerFailure?.failureDetails?.get("http_status") as? JsonPrimitive)?.content?.toIntOrNull()?.takeIf { it in 100..599 }
                    ?: providerFailure?.errorCode?.toIntOrNull()?.takeIf { it in 100..599 } ?: providerHttpStatus
            }
            return sample(outcome, failure.message).copy(
                failureCategory = failure.code,
                failure = failure,
                runtimeStage = failure.stage,
                providerHttpStatus = failureHttpStatus,
                requestDispatched = when {
                    nativeEntryObserved || chunks > 0 || calls.isNotEmpty() || rounds.isNotEmpty() -> true
                    providerFailure?.failureDetails?.get("dispatched") == JsonPrimitive(false) -> false
                    providerFailure?.providerLimit?.category == "PROVIDER_RATE_LIMITED" -> true
                    providerFailure?.providerLimit?.let { it.knownNotAccepted && it.category in setOf("LOCAL_COOLDOWN_ACTIVE", "LOCAL_ALLOWANCE_EXHAUSTED") } == true -> false
                    failure.code.startsWith("AUDIT_MODEL_") && failure.stage == "admission" -> false
                    failure.code in setOf("RESOURCE_ADMISSION", "NATIVE_QUARANTINED", "COOLDOWN_ACTIVE", "LOCAL_ALLOWANCE_BLOCKED", "UNSUPPORTED_OUTPUT_CONTRACT", "POLICY_BLOCKED", "STRUCTURED_OUTPUT_MODE_UNSUPPORTED", "STRUCTURED_OUTPUT_COMPATIBILITY_CHANGED") -> false
                    else -> true.takeIf { failureHttpStatus != null }
                },
                requestAdmitted = when {
                    nativeEntryObserved || chunks > 0 || calls.isNotEmpty() || rounds.isNotEmpty() -> true
                    providerFailure?.providerLimit?.knownNotAccepted == true -> false
                    providerFailure?.failureDetails?.get("dispatched") == JsonPrimitive(false) || failureHttpStatus == 400 -> false
                    else -> null
                },
                timingEligible = false,
                throughputExclusion = failure.code
            )
        }
    }

    private suspend fun generate(): Boolean {
        val turns = buildList {
            if (test.id == "context") add(ConversationTurn(message("Remember this parcel code: ORCHID-742."), message("I will remember ORCHID-742."), false))
            add(ConversationTurn(message(test.prompt).copy(attachments = test.attachments), null, true))
        }
        val tools = if (test.category == "tools") scenario.tools.map(dispatchGate::wrap) else emptyList()
        val session = openSession(turns, tools)
        val definitions = tools.map { it.definition }
        val ranking = if (assisted && guardEngineeringProgress && test.fixtureRotationSeed != null) {
            dev.chungjungsoo.gptmobile.data.agent.ObjectiveToolRanking(test.prompt)
        } else {
            null
        }
        val exchanges = mutableListOf<AgentToolExchange>()
        var done = false
        repeat(maxModelRounds) {
            if (done) return@repeat
            val roundCalls = linkedMapOf<String, ProviderEvent.ToolCall>()
            roundStart = text.length
            roundStartedAt = now()
            roundProviderTiming.clear()
            roundProviderTimingTruncated = false
            roundReasoningControls.clear()
            roundReportedModels.clear()
            roundSettings.clear()
            adapterSettings = emptyMap()
            configured = null
            roundCache.clear()
            roundSettingsConfirmed = null
            roundSettingsOwner = null
            roundSettingsOwnerConflict = false
            roundSettingsTruncated = false
            roundTokens = null
            interimOutputTokensRemaining = null
            roundInputTokens = 0
            roundInputUsage = ProviderUsageCounter()
            roundOutputUsage = ProviderUsageCounter()
            roundReasoningUsage = ProviderUsageCounter()
            roundInvocationUsage = BenchmarkInvocationUsageCollector()
            roundAccounted = false
            roundCompleted = false
            fixtureRoundRetired = false
            terminalReceived = false
            nativeTerminalObserved = false
            roundNativeOperations.clear()
            finishReason = null
            phases.transition("provider_request", rounds.size)
            val replay = if (assisted && !session.handlesToolsInternally) benchmarkFixtureReplay(exchanges, rounds.size) else BenchmarkFixtureReplay(exchanges.toList(), null)
            replay.receipt?.let(fixtureReplayReceipts::add)
            val ranked = ranking?.forSession(definitions, exchanges) ?: definitions
            publicWorkflowPlan = if (ranking != null && !session.handlesToolsInternally) {
                ranked.mapNotNull { benchmarkPublicWorkflowPlan(it, exchanges) }.singleOrNull()
            } else {
                null
            }
            val advertised = publicWorkflowPlan?.let { plan ->
                ranked.sortedBy { it.name != plan.tool }.map(plan::order)
            } ?: ranked
            val sessionCatalog = if (ranking != null && !session.handlesToolsInternally) {
                assistedWorkflowCatalog(advertised, exchanges, publicWorkflowPlan)
            } else {
                advertised
            }
            session.streamRound(sessionCatalog, replay.exchanges).collect { event ->
                accept(event, roundCalls)
            }
            captureExecution()
            val performanceCutoff = test.performanceTrial?.acceptsOutputLimit == true &&
                calls.isEmpty() &&
                text.isNotBlank() &&
                executionReceipts.values.any { it.nativeOperationId in roundNativeOperations && it.hasNativeTerminal && it.terminalKind == "output_limit" } &&
                segments.sumOf { it.native?.decodeTokens?.coerceAtLeast(0) ?: 0 } >= (test.performanceTrial?.minimumNativeOutputTokens ?: Int.MAX_VALUE) &&
                (providerFailure == null || providerFailure?.errorCode in setOf("OUTPUT_LIMIT", "LOCAL_OUTPUT_LIMIT"))
            val onlyOutputLimitFailure = providerFailure == null || providerFailure?.errorCode in setOf("OUTPUT_LIMIT", "LOCAL_OUTPUT_LIMIT") || providerFailure?.let { it.errorCode == null && dev.chungjungsoo.gptmobile.data.agent.tool.isProviderOutputLimitFailure(it.message) } == true
            val throughputCutoff = performanceCutoff || test.category == "speed" && onlyOutputLimitFailure && finishReason?.lowercase() in setOf("length", "max_tokens", "output_limit") && text.length >= 100 && calls.isEmpty()
            providerFailure?.let {
                if (it.errorCode == "POLICY_BLOCKED") throw BenchmarkPolicyBlockedException(it.message)
                if (!throughputCutoff) throw BenchmarkProviderFailureException(it.message, it.errorCode, it.providerLimit, it.failureDetails, test.responseSchemaJson?.let(::benchmarkHash))
            }
            check(roundCompleted || throughputCutoff) { "Provider ended without a completion event" }
            val outputMeasured = measuredUsageSource(roundOutputUsage.source, roundOutputUsage.phase)
            if (!outputMeasured) estimated = true
            tokens += roundTokens ?: ((text.length - roundStart + 3) / 4)
            inputTokens += roundInputTokens
            rounds.add(roundMetrics())
            roundAccounted = true
            fixtureRoundRetired = roundCompleted && providerFailure == null && !session.handlesToolsInternally
            if (calls.size > maxToolCalls || calls.keys.any(dispatchGate::wasDenied)) {
                toolCallLimitReached = true
                roundCalls.values.filter { !dispatchGate.wasAdmitted(it.callId) }.forEach {
                    recordFixtureDisposition(it.callId, "REJECTED_BUDGET", BENCHMARK_TOOL_CALL_LIMIT)
                }
                return true
            }
            if (roundCalls.isEmpty() || session.handlesToolsInternally) {
                if (roundCalls.isEmpty() && (!session.handlesToolsInternally || calls.isEmpty()) && (roundCompleted || throughputCutoff)) finalRoundStart = roundStart
                done = true
            } else {
                phases.transition("fixture_tools", rounds.size - 1)
                var advanced = false
                val constrainedWorkflow = sessionCatalog !== advertised
                fun rejectionFor(call: ProviderEvent.ToolCall, tool: AgentTool?, preflight: Boolean): String? {
                    val errors = tool?.let { dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator.errors(call.arguments, it.definition.inputSchema) }.orEmpty()
                    val offered = if (constrainedWorkflow) sessionCatalog.singleOrNull { it.name == call.name } else tool?.definition
                    return when {
                        guardEngineeringProgress && progressGuard.repeatedFailure(call.name, call.arguments) -> "FIXTURE_REPEATED_NO_PROGRESS"
                        tool == null || offered == null -> "FIXTURE_TOOL_UNKNOWN"
                        errors.isNotEmpty() -> "FIXTURE_SCHEMA_INVALID"
                        constrainedWorkflow && dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator.errors(call.arguments, offered.inputSchema).isNotEmpty() ->
                            scenario.contractFailure(call) ?: "FIXTURE_SCHEMA_INVALID"
                        !scenario.valid(call) -> scenario.contractFailure(call) ?: "FIXTURE_ARGUMENTS_REJECTED"
                        preflight -> scenario.contractFailure(call)
                        else -> null
                    }
                }

                // A provider batch is one proposal, not a sequence of new authorizations.
                // Check assisted fixture calls against the same pre-dispatch state; a receipt
                // from a sibling call cannot authorize a dependent operation in this batch.
                // Preserve the frozen raw-model and historical fixture behavior.
                val batchPreflight = assisted && test.fixtureExecutionPolicy == BENCHMARK_FIXTURE_EXECUTION_POLICY && roundCalls.size > 1
                val preflight = if (batchPreflight) {
                    val accepted = mutableListOf<ProviderEvent.ToolCall>()
                    roundCalls.values.associate { call ->
                        prepareFixtureDispatch(call)
                        val tool = tools.singleOrNull { it.definition.name == call.name }
                        val rejection = rejectionFor(call, tool, true) ?: when {
                            accepted.any { it.name == call.name && it.arguments == call.arguments } -> "SIMULATED_DUPLICATE_CALL"
                            guardEngineeringProgress && accepted.isNotEmpty() -> "SIMULATED_ORDER_INVALID"
                            else -> null
                        }
                        if (rejection == null) accepted.add(call)
                        call.callId to rejection
                    }
                } else {
                    emptyMap()
                }
                val results = roundCalls.values.map { call ->
                    if (!batchPreflight) prepareFixtureDispatch(call)
                    val tool = tools.singleOrNull { it.definition.name == call.name }
                    val rejection = if (batchPreflight) preflight.getValue(call.callId) else rejectionFor(call, tool, false)
                    if (rejection != null) {
                        val receipt = fixtureCallReceipts.getValue(call.callId)
                        val guidance = when (rejection) {
                            "FIXTURE_REPEATED_NO_PROGRESS" -> "This exact request already failed without advancing the fixture. Change the operation or correct its arguments."
                            "FIXTURE_TOOL_UNKNOWN" -> "Select an advertised fixture tool."
                            "SIMULATED_ORDER_INVALID" -> "This batch cannot establish its own prerequisites. Use a previously returned receipt and submit the next authorized operation in a new round."
                            "SIMULATED_DUPLICATE_CALL" -> "Do not repeat the same operation within a batch. Wait for its original result."
                            "FIXTURE_SCHEMA_INVALID" -> "Correct the advertised schema. Missing required fields: ${receipt.missingFields.joinToString(", ").ifBlank { "none" }}. Unexpected field count: ${receipt.unexpectedFieldCount ?: "unknown"}. Check declared field types and allowed values."
                            else -> "The tool or arguments do not satisfy this fixture's contract. Recheck the task and previously returned evidence."
                        }
                        // The strict raw lane keeps its frozen feedback. Assisted execution
                        // can explain action-specific field errors without rewriting a call,
                        // revealing fixture values or changing the original rejection.
                        val assistedGuidance = if (assisted && rejection != "FIXTURE_REPEATED_NO_PROGRESS") {
                            receipt.assistedArgumentCorrection(rejection, guidance)
                        } else {
                            null
                        }
                        if (guardEngineeringProgress) progressGuard.recordFailure(call.name, call.arguments)
                        AgentToolResult(call.callId, ToolResultContent.Text(assistedGuidance ?: "$rejection: $guidance"), true, errorCode = rejection, dispatched = false).also {
                            recordFixtureDisposition(call.callId, "REJECTED_BEFORE_DISPATCH", rejection, it)
                        }
                    } else {
                        val before = scenario.workflowStep
                        requireNotNull(tool).execute(call.callId, call.arguments).also {
                            fixtureResult(call, it)
                            if (recordFixtureProgress(call, before, it)) {
                                advanced = true
                            } else if (guardEngineeringProgress && it.isError) {
                                progressGuard.recordFailure(call.name, call.arguments)
                            }
                        }
                    }
                }
                exchanges.add(AgentToolExchange(roundCalls.values.toList(), results))
                if (guardEngineeringProgress && progressGuard.finishRound(advanced)) {
                    toolNoProgressReached = true
                    return true
                }
                // Preserve unsolicited prose so strict final-output checks can detect it.
                if (text.isNotEmpty()) text.append('\n')
            }
        }
        if (!done && test.category == "tools" && calls.isNotEmpty()) {
            toolRoundLimitReached = true
            return true
        }
        check(done) { "Tool round limit reached" }
        check(text.isNotBlank()) { "NO_VISIBLE_ANSWER: Provider finished without a visible final answer." }
        return true
    }

    private fun observeReportedModel(id: String?) {
        id?.takeIf { it.matches(Regex("[A-Za-z0-9][A-Za-z0-9._:/-]{0,159}")) && roundReportedModels.size < 16 }?.let(roundReportedModels::add)
    }

    private fun accept(event: ProviderEvent, roundCalls: MutableMap<String, ProviderEvent.ToolCall>) {
        when (event) {
            is ProviderEvent.TextDelta -> if (event.text.isNotEmpty()) {
                observeReportedModel(event.lineage.reportedModelId)
                val time = now()
                phases.transition("visible_output", rounds.size)
                if (first == null) {
                    first = (time - started).coerceAtLeast(0)
                    firstChunkCharacters = event.text.length
                }
                lastChunk?.let { longestGap = maxOf(longestGap ?: 0, time - it) }
                lastChunk = time
                chunks++
                observedAnswerLength += event.text.length
                if (text.length + event.text.length > 16_384) {
                    truncatedAnswerHash = benchmarkHash(text.toString() + event.text)
                    text.append(event.text.take((16_384 - text.length).coerceAtLeast(0)))
                    error("Response exceeded the benchmark size limit; retained answer is truncated.")
                }
                if (textArrivals.size < 4096) textArrivals.add(BenchmarkTextArrival(text.length, text.length + event.text.length, (time - started).coerceAtLeast(0)))
                text.append(event.text)
            }
            is ProviderEvent.ToolCall -> {
                check(test.category == "tools") { "Unexpected tool call in a text test" }
                check(event.callId !in calls) { "Duplicate completed tool call ID" }
                // Drain a normal over-budget round before stopping. Unbounded or corrupt
                // event streams still have a finite retention ceiling and fail closed.
                check(calls.size < maxToolCalls + 64) { "Fixture tool request receipt overflow" }
                calls[event.callId] = event
                roundCalls[event.callId] = event
                observeReportedModel(event.reportedModelId)
                observeFixtureCall(event)
            }
            is ProviderEvent.ToolResult -> {
                fixtureResult(event.call, event.result)
                recordFixtureProgress(event.call, fixtureCallReceipts[event.call.callId]?.workflowStepBefore, event.result)
            }
            is ProviderEvent.RequestConfigured -> {
                benchmarkReasoningControlEvidence(event)?.let(roundReasoningControls::accept)
                val controlsOnly = event == ProviderEvent.RequestConfigured(reasoningControlReceipt = event.reasoningControlReceipt, invocationId = event.invocationId)
                if (!controlsOnly) {
                    configured = event.copy(
                        inputImageCount = event.inputImageCount ?: configured?.inputImageCount,
                        inputModalities = event.inputModalities.ifEmpty { configured?.inputModalities.orEmpty() },
                        languageBackend = event.languageBackend ?: configured?.languageBackend,
                        visionBackend = event.visionBackend ?: configured?.visionBackend,
                        finalResponseFormat = event.finalResponseFormat ?: configured?.finalResponseFormat
                    )
                }
                val fields = benchmarkAdapterSettings(event)
                adapterSettings = benchmarkMergeAdapterSettings(adapterSettings, event)
                if (fields.isNotEmpty() && roundSettings.lastOrNull()?.fields != fields) {
                    if (roundSettings.size < 32) {
                        roundSettings.add(BenchmarkRoundSettingsObservation(roundStartedAt?.let { (now() - it).coerceAtLeast(0) }, fields, event.toolExecutionMode))
                    } else {
                        roundSettingsTruncated = true
                    }
                }
                requestedOutputTokens = event.requestedOutputTokens ?: event.configuredProfileOutputTokens ?: requestedOutputTokens
                effectiveRequestOutputTokens = event.effectiveOutputTokens ?: effectiveRequestOutputTokens
                requestedReasoningEffort = event.reasoningEffort ?: requestedReasoningEffort
            }
            is ProviderEvent.GatewayMetadataCaptured -> {
                event.metadata.takeIf { it.transportVerified }?.jobId?.let { gatewayJobIdHash = benchmarkHash(it) }
            }
            is ProviderEvent.Usage -> {
                if (trackInvocationUsage) roundInvocationUsage.accept(event)
                benchmarkReasoningControlEvidence(event)?.let(roundReasoningControls::accept)
                event.providerResponseTiming?.let { timing ->
                    if (event.advisoryRole == null) {
                        timing.httpStatus?.takeIf { it in 100..599 }?.let { providerHttpStatus = it }
                        timing.serverRequestId?.let { providerRequestIdHash = benchmarkHash(it) }
                    }
                    val observation = BenchmarkProviderTimingReceipt(
                        event.invocationId?.let(::benchmarkHash),
                        timing.serverRequestId?.let(::benchmarkHash),
                        timing.generationId?.let(::benchmarkHash),
                        timing.responseHeadersMs?.takeIf { it >= 0 },
                        timing.firstParsedEventMs?.takeIf { it >= 0 },
                        timing.firstParsedPayloadMs?.takeIf { it >= 0 },
                        timing.httpStatus?.takeIf { it in 100..599 },
                        timing.servingRoute,
                        timing.physicalAttemptIdHash
                    )
                    if (observation !in roundProviderTiming) {
                        if (roundProviderTiming.size < 32) roundProviderTiming.add(observation) else roundProviderTimingTruncated = true
                    }
                }
                if (event.advisoryRole == null) {
                    event.decodeTokensPerSecond?.takeIf { it.isFinite() && it > 0 }?.let { providerDecodeTokensPerSecond = it }
                    event.gatewayTiming?.observedFields()?.takeIf { it.isNotEmpty() }?.let { gatewayBackendTimingMs = it }
                }
                event.cachedPromptTokens?.takeIf { it >= 0 }?.let { count ->
                    if (event.advisoryRole == null && event.phase.name == "FINAL") {
                        reportedCachedPromptTokens = count
                    }
                    val observation = BenchmarkCacheObservation(event.invocationId?.let(::benchmarkHash), count, event.phase.name)
                    if (observation !in roundCache) {
                        if (roundCache.size < 32) roundCache.add(observation) else roundSettingsTruncated = true
                    }
                }
                event.retryDurationMs?.let { retryDurationMs = maxOf(retryDurationMs, it) }
                event.retryAttempts?.let { reconnectAttempts = maxOf(reconnectAttempts, it) }
                finishReason = benchmarkPrimaryFinishReason(finishReason, event)
                if (event.effectiveSettingsConfirmed && event.advisoryRole == null) {
                    roundSettingsConfirmed = true
                    val invocation = benchmarkRequestIdentityHash(event.invocationId)
                    val attempt = benchmarkRequestIdentityHash(event.reasoningControlReceipt?.physicalAttemptId)
                    if (invocation != null && attempt != null) {
                        val owner = BenchmarkSettingsConfirmationOwner(invocation, attempt)
                        roundSettingsOwnerConflict = roundSettingsOwnerConflict || roundSettingsOwner?.let { it != owner } == true
                        roundSettingsOwner = owner
                    }
                }
                if (event.advisoryRole != null) return
                roundInputUsage.accept(event.inputTokens, event.cumulative, event.inputSource, event.phase)
                roundOutputUsage.accept(event.outputTokens, event.cumulative, event.outputSource, event.phase)
                val cap = configured?.effectiveOutputTokens
                if (cap != null &&
                    cap > 0 &&
                    event.phase == dev.chungjungsoo.gptmobile.data.agent.ProviderUsagePhase.INTERIM &&
                    event.cumulative &&
                    event.outputSource in setOf("provider_reported", "runtime_reported", "gateway_reported", "provider_reported_partial")
                ) {
                    event.outputTokens?.takeIf { it in 0..cap && it.toLong() * 10 >= cap.toLong() * 9 }?.let { used ->
                        interimOutputTokensRemaining = minOf(interimOutputTokensRemaining ?: cap, cap - used)
                    }
                }
                roundReasoningUsage.accept(event.reasoningTokens, event.cumulative, event.outputSource, event.phase)
                roundInputTokens = roundInputUsage.value?.toInt() ?: 0
                roundTokens = roundOutputUsage.value?.toInt()
            }
            is ProviderEvent.PhaseChanged -> {
                phases.transition(event.phase.name.lowercase(), rounds.size, event.nativeProgress)
                event.nativeProgress?.let { native ->
                    if (native.operationId > 0 && (native.stage == "NATIVE_ENTRY" || native.stage.startsWith("PREFILL_") || native.stage.startsWith("DECODE_") || native.stage == "NATIVE_RETURN")) {
                        observedNativeOperations += native.operationId
                        roundNativeOperations += native.operationId
                        nativeEntryObserved = true
                        if (native.stage == "NATIVE_RETURN") nativeTerminalObserved = true
                    }
                }
                captureExecution()
            }
            is ProviderEvent.LocalMetrics -> {
                segments.add(event.metrics)
                nativeMetrics = event.metrics.native?.takeIf { it.isValid }
                event.metrics.runtimeExecutionReceipt?.nativeOperationId?.let { operation ->
                    observedNativeOperations += operation
                    roundNativeOperations += operation
                }
                captureExecution(event.metrics.runtimeExecutionReceipt ?: observeRuntime())
            }
            is ProviderEvent.Failed -> {
                providerFailure = event
                providerFailureStage = phases.phase
                terminalReceived = terminalReceived || event.transportComplete
            }
            ProviderEvent.Completed -> {
                roundCompleted = true
                terminalReceived = true
            }
            is ProviderEvent.Notice -> onProgress(event.message)
            else -> Unit
        }
    }

    private fun validate(): BenchmarkSample {
        phases.transition("validation")
        val rawAnswer = text.toString()
        val outputView = if (test.category == "tools") benchmarkOutputView(rawAnswer) else BenchmarkOutputView(rawAnswer.trim(), emptyList(), true, false)
        val answer = if (test.outputPolicy == "TYPED_PROGRESS_V1" && outputView.protocolComplete) outputView.finalAnswer else rawAnswer.trim()
        check(!invalidBenchmarkEnvelope(answer)) { "OUTPUT_PROTOCOL_INVALID: Provider protocol metadata is not a benchmark answer." }
        val intelligenceGrade = if (test.id.startsWith("intelligence-batch-")) IntelligenceBenchmark.evaluateBatch(test, answer, test.fixtureSetVersion ?: IntelligenceBenchmark.VERSION) else null
        val timedFixture = test.category == "speed" && listOf("short", "medium", "long").any { test.id.startsWith("speed-$it-") }
        val referenceUnits = ReferenceTextTokenizer.starts(answer).size
        val insufficientTiming = timedFixture && referenceUnits < BenchmarkSuiteRegistry.MIN_TIMING_REFERENCE_UNITS
        val basePassed = when (test.category) {
            IntelligenceBenchmark.CATEGORY -> if (test.id.startsWith("intelligence-batch-")) intelligenceGrade!!.answers.values.all { it } && (test.validatorVersion != "benchmark-validator-v5" || intelligenceGrade.formatCompliant) else IntelligenceBenchmark.matches(test, answer)
            "performance" -> calls.isEmpty() && answer.isNotBlank() && benchmarkPerformanceAnswerValid(test, answer) && segments.sumOf { it.native?.decodeTokens?.coerceAtLeast(0) ?: 0 } >= (test.performanceTrial?.minimumNativeOutputTokens ?: 0)
            "speed" -> validBenchmarkSpeedAnswer(test, answer) && calls.isEmpty() && (!test.id.startsWith("speed-short-") && !test.id.startsWith("speed-medium-") && !test.id.startsWith("speed-long-") || !insufficientTiming)
            "json" -> benchmarkJsonMatchesSchema(answer, test.responseSchemaJson) &&
                runCatching {
                    Json.parseToJsonElement(answer) == Json.parseToJsonElement(test.expected ?: "{\"status\":\"ready\",\"count\":3,\"items\":[\"red\",\"green\",\"blue\"]}")
                }.getOrDefault(false)
            "tools" -> scenario.passed(calls.values.toList(), successful, expectedErrors) && answer == code
            else -> answer == (
                test.expected ?: when (test.id) {
                    "instruction" -> "BENCHMARK_READY"
                    "arithmetic" -> "400"
                    "context" -> "ORCHID-742"
                    else -> ""
                }
                )
        }
        val expected = if (test.category == "tools") code else test.expected
        val details = benchmarkValidation(test, rawAnswer, answer, expected, basePassed, if (test.category == "tools") scenario.verifiedWorkflow(calls.values.toList(), successful, expectedErrors) else null)
        val passed = !toolRoundLimitReached && basePassed && (test.validatorVersion !in setOf("benchmark-validator-v4", "benchmark-validator-v5", "benchmark-validator-v6", "benchmark-validator-v7") || details.formatCompliant != false && details.protocolCompliant != false)
        val exclusions = buildList {
            if (test.category == "speed") {
                addAll(details.reasons)
                if (!passed) add("TASK_NOT_PASSED")
                if (insufficientTiming) add("INSUFFICIENT_OUTPUT")
                if (chunks <= 1 || first == null || (lastChunk?.minus(started) ?: 0) <= first!!) add("NO_MEASURABLE_DECODE_INTERVAL")
            }
        }.distinct()
        validation = details.copy(gradePassed = passed, timingExclusions = exclusions)
        val structuredVerification = if (intelligenceGrade != null) {
            benchmarkStructuredVerification(
                test.prompt,
                answer,
                test.responseSchemaJson,
                terminalReceived && providerFailure == null && finishReason?.lowercase() !in setOf("length", "max_tokens", "output_limit", "content_filter", "refusal", "safety", "blocked"),
                now
            )?.let { receipt ->
                val projected = receipt.projectedAnswer?.let { IntelligenceBenchmark.evaluateBatch(test, it, test.fixtureSetVersion ?: IntelligenceBenchmark.VERSION) }
                receipt.copy(
                    projectedAnswers = projected?.answers.orEmpty(),
                    projectedFormatCompliant = projected?.formatCompliant,
                    projectedPassed = projected?.let { it.parseable && it.formatCompliant && it.answers.values.all { matches -> matches } }
                )
            }
        } else {
            null
        }
        val assistedDelivery = if (assisted && !toolRoundLimitReached && finishReason?.lowercase() !in setOf("length", "max_tokens", "output_limit")) {
            benchmarkEvidenceAssistedOutcome(
                publicFinalField,
                answer,
                publicScalarEvidence,
                scenario.verifiedWorkflow(calls.values.toList(), successful, expectedErrors),
                details.protocolCompliant == true,
                terminalReceived && !toolCallLimitReached && !toolNoProgressReached
            )
        } else {
            null
        }
        val result = sample(
            if (passed) BenchmarkOutcome.PASSED else BenchmarkOutcome.FAILED,
            when {
                toolRoundLimitReached -> "Model round budget exhausted without a final answer."
                insufficientTiming -> "Insufficient timing sample: $referenceUnits reference units produced; ${BenchmarkSuiteRegistry.MIN_TIMING_REFERENCE_UNITS} required."
                intelligenceGrade != null && !intelligenceGrade.parseable -> "Semantic intelligence ungraded: output is not parseable JSON; raw JSON compliance failed."
                passed -> null
                intelligenceGrade != null -> "${intelligenceGrade.answers.values.count { it }}/${intelligenceGrade.answers.size} correct; raw JSON compliance: ${intelligenceGrade.formatCompliant}; parseable: ${intelligenceGrade.parseable}."
                else -> details.reasons.joinToString("; ").ifBlank { "Response did not meet the fixture's expected result." }
            }
        ).copy(
            assistedOutcome = assistedDelivery,
            intelligenceAnswers = intelligenceGrade?.answers.orEmpty(),
            intelligenceFormatCompliant = intelligenceGrade?.formatCompliant,
            intelligenceParseable = intelligenceGrade?.parseable,
            intelligenceFixtureVersion = intelligenceGrade?.fixtureVersion,
            intelligenceCorrection = intelligenceGrade?.correction,
            structuredVerification = structuredVerification,
            timingEligible = if (test.category == "speed") !insufficientTiming && passed && chunks > 1 && first != null && (lastChunk?.minus(started) ?: 0) > first!! else null,
            throughputExclusion = when {
                test.category != "speed" -> null
                !passed -> "TASK_NOT_PASSED"
                chunks <= 1 || first == null || (lastChunk?.minus(started) ?: 0) <= first!! -> "NO_MEASURABLE_DECODE_INTERVAL"
                insufficientTiming -> "INSUFFICIENT_OUTPUT"
                else -> null
            }
        )
        if (test.performanceTrial?.acceptsOutputLimit != true) {
            benchmarkOutputBudgetFailure(finishReason, rawAnswer.length, result.reasoningTokens, result.outputTokens)?.let { failure ->
                return result.copy(
                    outcome = if (rawAnswer.isBlank()) BenchmarkOutcome.ERROR else BenchmarkOutcome.PARTIAL,
                    error = failure.message,
                    intelligenceSemantics = benchmarkIntelligenceEvidence(test, rawAnswer, complete = false),
                    validation = validation?.copy(gradePassed = false),
                    failureCategory = failure.code,
                    failure = failure,
                    timingEligible = false,
                    throughputExclusion = failure.code
                )
            }
        }

        return if (passed) {
            result
        } else {
            result.copy(
                completionKind = if (toolRoundLimitReached) "tool_round_limit" else result.completionKind,
                failureCategory = when {
                    toolRoundLimitReached -> benchmarkPrimaryToolFailure(fixtureCallReceipts.values.toList()) ?: "MODEL_TOOL_ROUND_LIMIT"
                    insufficientTiming -> "INSUFFICIENT_TIMING_SAMPLE"
                    test.category == "tools" -> benchmarkPrimaryToolFailure(fixtureCallReceipts.values.toList(), details.formatCompliant) ?: "MODEL_TOOL_STRICT_CONTRACT"
                    else -> "MODEL_QUALITY"
                }
            )
        }
    }

    private fun message(text: String) = MessageV2(content = text, platformType = null)
}
