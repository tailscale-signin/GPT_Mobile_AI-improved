package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.dto.openai.response.GatewayProgress
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayResponseMetadata
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

enum class ProviderUsagePhase { INITIAL, INTERIM, FINAL }

sealed interface ProviderEvent {
    data class ThinkingDelta(val text: String) : ProviderEvent
    data class TextDelta(val text: String, val lineage: dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage = dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage()) : ProviderEvent
    data class CombinedQuality(val report: CombinedQualityReport) : ProviderEvent

    /** The body and its attribution are one publication; neither may be checkpointed alone. */
    data class CombinedAnswer(val text: String, val report: CombinedQualityReport, val formatVersion: Int = 1) : ProviderEvent
    data class ToolCall(
        val callId: String,
        val name: String,
        val arguments: JsonObject,
        /** Runner-owned identity before authorized routing; never part of the model's arguments. */
        val originalInvocationFingerprint: String? = null,
        /** Original provider envelope; execution may resolve a trusted alias or default separately. */
        val originalInvocation: ProviderToolInvocation? = null,
        /** Present only when this provider response supplied a model identifier. */
        val reportedModelId: String? = null,
        val wireEvidence: ProviderWireEvidence? = null,
        /** Closed native recovery decision; never accepted from model arguments or used as authority. */
        val localReadReason: String? = null
    ) : ProviderEvent
    data class ToolResult(val call: ToolCall, val result: AgentToolResult) : ProviderEvent
    data class Failed(val message: String, val progressDeadline: ProgressDeadlineOutcome? = null, val errorCode: String? = null, val transportComplete: Boolean = false, val providerLimit: dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision? = null, val taskOutcome: String? = null, val failureDetails: JsonObject? = null, val invocationId: String? = null) : ProviderEvent
    data class Notice(val message: String, val persistent: Boolean = false, val researchDelivery: dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryReceipt? = null, val executionRequest: dev.chungjungsoo.gptmobile.data.context.ExecutionRequestDetails? = null) : ProviderEvent
    data class PhaseChanged(val phase: dev.chungjungsoo.gptmobile.data.localruntime.LocalInferencePhase, val nativeProgress: dev.chungjungsoo.gptmobile.data.localruntime.GgufNativeProgress? = null) : ProviderEvent
    data class LocalMetrics(val metrics: dev.chungjungsoo.gptmobile.data.localruntime.LocalInferenceMetrics) : ProviderEvent
    data class Usage(
        val inputTokens: Int? = null,
        val outputTokens: Int? = null,
        val totalTokens: Int? = null,
        val cumulative: Boolean = true,
        val decodeTokensPerSecond: Double? = null,
        val finishReason: String? = null,
        val effectiveSettingsConfirmed: Boolean = false,
        val retryDurationMs: Long? = null,
        val retryAttempts: Int? = null,
        val inputSource: String = "provider_reported",
        val outputSource: String = "provider_reported",
        val actualRuntime: String? = null,
        val reasoningTokens: Int? = null,
        val phase: ProviderUsagePhase = ProviderUsagePhase.FINAL,
        val writerObservationKey: String? = null,
        val gatewayTiming: dev.chungjungsoo.gptmobile.data.dto.openai.response.GatewayGenerationTiming? = null,
        val reasoningControlReceipt: dev.chungjungsoo.gptmobile.data.network.ReasoningControlReceipt? = null,
        val gatewayProvenance: JsonObject? = null,
        val gatewayDeliveryTiming: dev.chungjungsoo.gptmobile.data.dto.openai.response.GatewayDeliveryTiming? = null,
        val providerResponseTiming: dev.chungjungsoo.gptmobile.data.network.ProviderResponseTiming? = null,
        /** The physical invocation that owns this observation, independent of the delivery wrapper. */
        val invocationId: String? = null,
        /** Bounded backend attempt observations; their presence does not supply token usage. */
        val gatewayRecovery: JsonObject? = null,
        val cachedPromptTokens: Int? = null,
        /** A private advisory invocation is metered independently of the public reply. */
        val advisoryRole: String? = null,
        /** Exact money from a supported observed response; never a token-price estimate or invoice. */
        val reportedCharge: dev.chungjungsoo.gptmobile.data.network.ProviderReportedCharge? = null
    ) : ProviderEvent

    /** Effective provider request settings after profile preferences and hard request constraints are resolved. */
    data class RequestConfigured(
        val configuredProfileOutputTokens: Int? = null,
        val requestedOutputTokens: Int? = null,
        val effectiveOutputTokens: Int? = null,
        val reasoningEffort: String? = null,
        val configuredProfileType: String? = null,
        val actualRuntime: String? = null,
        val actualAccelerator: String? = null,
        val artifactRuntime: String? = null,
        val inputImageCount: Int? = null,
        val inputModalities: Set<String> = emptySet(),
        val languageBackend: String? = null,
        val visionBackend: String? = null,
        val finalResponseFormat: String? = null,
        val localAdmissionReceipt: dev.chungjungsoo.gptmobile.data.localruntime.LocalAdmissionReceipt? = null,
        val providerOutputCeiling: Int? = null,
        val serializedOutputTokens: Int? = null,
        /** Observed at the selected streamRound catalog; absent is not an empty catalog. */
        val advertisedToolCount: Int? = null,
        /** Adapter-configured contract; this receipt alone does not prove provider enforcement. */
        val responseFormatMode: String? = null,
        /** Identity of the requested schema, including when only a prompt carries it. */
        val responseSchemaDigest: String? = null,
        val responseSchemaContract: String? = null,
        /** Digest of the actual serialized format selector, absent for prompt-only requests. */
        val responseFormatDigest: String? = null,
        /** Exact admitted generation controls; independent of usage and provider acceptance. */
        val reasoningControlReceipt: dev.chungjungsoo.gptmobile.data.network.ReasoningControlReceipt? = null,
        /** Invocation owner of this settings observation, including physical retries. */
        val invocationId: String? = null,
        /** Actual adapter tool protocol for this round; null means it was not observed. */
        val toolExecutionMode: dev.chungjungsoo.gptmobile.data.context.ToolExecutionMode? = null
    ) : ProviderEvent

    // GatewayProgressUpdate is observational only. AgentRunner must never
    // execute it as a client-owned tool call.
    data class GatewayProgressUpdate(val progress: GatewayProgress) : ProviderEvent

    // GatewayMetadataCaptured informs repository and coordinator of Gateway headers (jobId, etc.)
    data class GatewayMetadataCaptured(val metadata: GatewayResponseMetadata) : ProviderEvent

    data object Completed : ProviderEvent
}

/** An optional, action-specific evidence relationship; it never authorizes a call. */
data class AgentToolWorkflowLink(
    val action: String,
    val sourceTool: String,
    val sourceAction: String,
    val purpose: String
) {
    init {
        require(action.isNotBlank() && action.length <= 80 && sourceTool.isNotBlank() && sourceTool.length <= 160 && sourceAction.isNotBlank() && sourceAction.length <= 80 && purpose.isNotBlank() && purpose.length <= 200) {
            "Workflow links require bounded, non-empty action, tool, source action, and purpose."
        }
    }
}

/** Local invocation metadata can extend the wire schema without changing the underlying API. */
data class AgentToolSchemaProjection(val contract: JsonObject, val wire: JsonObject)

data class AgentToolDefinition(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val capabilities: Set<AgentToolCapability> = emptySet(),
    val modelVisible: Boolean = true,
    /** Declared tool-name dependencies are informational and never expand authorization. */
    val dependsOn: Set<String> = emptySet(),
    val workflowLinks: List<AgentToolWorkflowLink> = emptyList(),
    val contractVersion: AgentContractVersion = AgentContractVersion(),
    val schemaProjection: AgentToolSchemaProjection? = null,
    /** App-assigned discovery metadata from the installed preset or native producer. */
    val discoveryPresetId: String? = null,
    /** Native executor selection, not a live access or revision receipt. Never supplied by model output. */
    val githubSelectedRepository: String? = null,
    val githubSelectedRef: String? = null,
    val normalizeMcpScalars: Boolean = false,
    /** App-owned scheduling policy for nested AgentRunner batches. Never parsed from provider schemas. */
    val schedulesChildBatches: Boolean = false,
    /** App-owned filter policy. Never decoded from a provider's JSON schema. */
    val searchSafeSearchPolicy: String? = null,
    /** Non-null only for an app-owned native search transport. */
    val nativeSearchSafeSearchModes: Set<String>? = null
) {
    /** A later schema replacement invalidates the projection instead of hiding a real contract change. */
    val contractSchema: JsonObject get() = schemaProjection?.takeIf { it.wire == inputSchema }?.contract ?: inputSchema

    /** Every field is immutable and a copy is a new instance, so one definition has one digest. */
    internal val contractFingerprint: String by lazy(LazyThreadSafetyMode.PUBLICATION) { ToolContractFingerprint.schema(contractSchema) }

    init {
        require(dependsOn.size <= 32 && dependsOn.all { it.isNotBlank() && it.length <= 160 && it != name }) {
            "Tool dependencies must contain at most 32 non-empty, distinct other tool names of at most 160 characters."
        }
        require(workflowLinks.size <= 32 && workflowLinks.distinct().size == workflowLinks.size) { "Workflow links must be distinct and limited to 32 per tool." }
    }
}

enum class AgentToolCapability { WEB_SEARCH, PAGE_READER, USER_DECISION, GITHUB }

data class AgentToolResult(
    val callId: String,
    val content: ToolResultContent,
    val isError: Boolean,
    val traceContent: ToolResultContent? = null,
    val measurement: ToolPayloadMetrics? = null,
    val sharedResult: Boolean = false,
    val statisticsProducerId: String? = null,
    val outputBudgetExhausted: Boolean = false,
    val toolCallBudgetExhausted: Boolean = false,
    val toolCallBudgetUsed: Int? = null,
    val toolCallBudgetLimit: Int? = null,
    val toolCallBudgetConfigured: Int? = null,
    val toolCallBudgetReserved: Int? = null,
    val toolResultBudgetUsedBytes: Int? = null,
    val toolResultBudgetLimitBytes: Int? = null,
    val retainedContent: ToolResultContent? = null,
    val errorCode: String? = null,
    val dispatched: Boolean = true,
    val assistMetadata: List<JsonObject> = emptyList(),
    val media: List<AgentToolMedia> = emptyList(),
    /** Display only. Never serialized into a provider request, checkpoint or tool trace. */
    val photos: List<dev.chungjungsoo.gptmobile.data.photos.PhotoGroup> = emptyList(),
    val optionalAssistKey: String? = null,
    val personalData: List<dev.chungjungsoo.gptmobile.data.permissions.PersonalDataProvenance> = emptyList(),
    val executionReceipt: JsonObject? = null,
    val combinedWorkBudgetExhausted: Boolean = false,
    val repeatAdmissionEvidence: ToolRepeatAdmissionEvidence? = null,
    val inventoryPaginationEvidence: ToolInventoryPaginationEvidence? = null,
    val searchValidationEvidence: GitHubSearchValidationEvidence? = null,
    val savedPageReading: JsonObject? = null,
    val admissionValidator: ValidatorObservation? = null,
    /** Native accounting only; legacy or untyped refusals conservatively stop the run. */
    val outputBudgetScope: ToolOutputBudgetScope = ToolOutputBudgetScope.RUN
)

enum class ToolOutputBudgetScope { RUN, ORDINARY_RESULTS }

internal fun AgentToolResult.exhaustsRunOutputBudget(independentSourceAvailable: Boolean): Boolean =
    outputBudgetExhausted && (outputBudgetScope != ToolOutputBudgetScope.ORDINARY_RESULTS || !independentSourceAvailable)

/** Aggregation must preserve every exhausted child's stop; successful siblings grant no scope. */
internal fun Iterable<AgentToolResult>.combinedOutputBudgetScope(): ToolOutputBudgetScope {
    var ordinaryExhausted = false
    for (result in this) {
        if (!result.outputBudgetExhausted) continue
        if (result.outputBudgetScope != ToolOutputBudgetScope.ORDINARY_RESULTS) return ToolOutputBudgetScope.RUN
        ordinaryExhausted = true
    }
    return if (ordinaryExhausted) ToolOutputBudgetScope.ORDINARY_RESULTS else ToolOutputBudgetScope.RUN
}

/** Schema evaluation completed inside the local tool budget. */
data class ValidatorObservation(val callId: String, val toolName: String, val schemaHash: String, val sourceHash: String)

/** Managed content reference, never an arbitrary local path or remote download instruction. */
data class AgentToolMedia(val uri: String, val mimeType: String, val sizeBytes: Long, val sha256: String)

sealed interface ToolResultContent {
    data class Text(val text: String) : ToolResultContent
    data class Json(val value: JsonElement) : ToolResultContent
    data class ResourceLinks(val links: List<AgentResourceLink>) : ToolResultContent
}

data class AgentResourceLink(
    val uri: String,
    val name: String? = null,
    val mimeType: String? = null
)

enum class AgentRunStatus {
    QUEUED,
    RUNNING,
    COMPLETED,
    FAILED,
    CANCELED,
    INTERRUPTED
}

interface AgentTool {
    fun withChildBudget(bind: (AgentTool) -> AgentTool): AgentTool = this
    val definition: AgentToolDefinition

    /** Local diagnostic ownership only; this never grants execution or changes the tool contract. */
    val searchValidationOwner: GitHubSearchValidationEvidence.Owner? get() = null

    /** Current native result capacity only; execution still validates permissions and all other limits. */
    val hasIndependentSourceAllowance: Boolean get() = false

    /** Only a native, cumulative result owner can withdraw its spent tools from later rounds. */
    val ordinaryResultAllowanceSpent: Boolean get() = false

    /** The shared budget times execution only; waiting for a user decision must not time out. */
    val managesExecutionBudget: Boolean get() = false

    /** This operation has no external work of its own; its authorized children are charged. */
    val coordinatesChildWork: Boolean get() = false
    suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult
}

/** Resolve consent serially before a search wave starts its provider deadlines. */
interface PreparableAgentTool : AgentTool {
    suspend fun prepareExecution(callId: String, arguments: JsonObject): suspend () -> AgentToolResult
}

enum class AgentToolExecutionOwner {
    CLIENT,
    GATEWAY
}

interface OwnedAgentTool : AgentTool {
    val executionOwner: AgentToolExecutionOwner
}

data class AgentToolExchange(
    val calls: List<ProviderEvent.ToolCall>,
    val results: List<AgentToolResult>
)

interface AgentProviderSession {
    val allowsControlJsonText: Boolean get() = false
    val hasPreparedSearchEvidence: Boolean get() = false

    /** Explicit adapter support; opaque/native and specialized sessions remain unavailable. */
    val supportsIntelligenceRunControl: Boolean get() = false

    /** The selected dispatcher can serialize the same accepted route with all tool channels disabled. */
    val supportsAnswerOnlySynthesis: Boolean get() = false

    /** Set only by the isolated translation route: model text reproduces source data, never tool instructions. */
    val isSourceTranslation: Boolean get() = false

    /** The session chooses recovery reads from durable evidence, including its own cleanup and verification reserve. */
    val handlesToolResultRecovery: Boolean get() = false
    val handlesToolsInternally: Boolean
        get() = false

    fun streamRound(
        tools: List<AgentToolDefinition>,
        exchanges: List<AgentToolExchange>
    ): Flow<ProviderEvent>

    /**
     * A receipt-only terminal response, checked before replay or another provider request.
     * Implementations must revalidate authority and use retained source proofs. They must
     * not dispatch tools or acknowledge source delivery to a model. An explicitly
     * selected final-explanation policy may invoke an independently admitted,
     * no-tools model stage after the receipt verdict is frozen; that interpretation
     * must never replace or extend the authoritative verdict.
     */
    suspend fun completeFromReceipts(exchanges: List<AgentToolExchange>): Flow<ProviderEvent>? = null

    /** Native receipt proof for terminal reporting only. Never grants another tool dispatch. */
    suspend fun hasReconciledOperations(operations: List<JsonObject>): Boolean = false

    /** Persist a typed, known-read wait after useful replanning is exhausted; never dispatch here. */
    suspend fun deferTransportRecovery(exchanges: List<AgentToolExchange>): Flow<ProviderEvent>? = null

    /** Compact receipt-based scheduling hints for the bounded replay envelope. */
    suspend fun issueReplayProgress(): JsonObject? = null

    /** Read the current authorized catalog only when retained evidence requires an exact prerequisite. */
    suspend fun requiredToolAction(authorized: () -> List<AgentToolDefinition>): ProviderEvent.ToolCall? = null

    /** A native recovery owner may prove that an independent, currently authorized read remains.
     * This is planning only; the runner still applies admission, circuit and budget guards. */
    suspend fun independentRecoveryAction(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): ProviderEvent.ToolCall? = null

    /** A transport wake continues the accepted loop allowance without a new tranche. */
    fun restoredLoopRounds(): Int = 0

    /** Observe only the runner's monotonic count after it admits a round. */
    fun observeLoopRound(rounds: Int) = Unit

    /** A bounded logical continuation gate; never dispatches a model request or replays a tool. */
    suspend fun awaitRecoveryReady(maxWaitMillis: Long): Boolean = true

    /** A client guard refused this exact proposal before dispatch; this is not a provider failure or tool execution. */
    suspend fun observeRefusedProposal(call: ProviderEvent.ToolCall, failure: ProviderEvent.Failed) = Unit

    /** Called only after runner recovery ends, with no pending calls. Must not dispatch operations. */
    fun retainedFailureResponse(failure: ProviderEvent.Failed): Flow<ProviderEvent> = kotlinx.coroutines.flow.flowOf(failure)
}

sealed interface AgentRunEvent {
    data class BatchProgress(val progress: ToolBatchProgress) : AgentRunEvent
    data class Provider(val event: ProviderEvent) : AgentRunEvent

    /** Flush only the completed provider round's public-progress parser; the task remains active. */
    data object RoundOutputBoundary : AgentRunEvent
    data class ToolStarted(val call: ProviderEvent.ToolCall) : AgentRunEvent
    data class ToolFinished(val call: ProviderEvent.ToolCall, val result: AgentToolResult) : AgentRunEvent

    /** Historical hydration is not a new dispatch, completion, or progress milestone. */
    data class ToolResultsRestored(val count: Int) : AgentRunEvent
    data class Notice(val message: String, val persistent: Boolean = false, val researchDelivery: dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryReceipt? = null, val executionRequest: dev.chungjungsoo.gptmobile.data.context.ExecutionRequestDetails? = null) : AgentRunEvent
}

class ToolDefinitionsRejectedException(message: String, cause: Throwable? = null) : Exception(message, cause)
