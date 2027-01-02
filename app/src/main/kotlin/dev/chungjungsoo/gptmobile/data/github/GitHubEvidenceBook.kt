package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ReplayUtf8
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.captureProviderInvocation
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputContinuationDiagnosis
import java.security.MessageDigest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Receipts survive replay compaction. Persistence uses the encrypted, append-only workspace journal. */
internal class GitHubEvidenceBook(
    private val binding: String,
    private val repository: String,
    private val branch: String,
    private val trustedTools: Set<String>,
    private val now: () -> Long = System::currentTimeMillis,
    private val load: suspend (String) -> JsonObject? = { null },
    private val save: suspend (String, JsonObject) -> Unit = { _, _ -> },
    private val retainedIds: suspend () -> List<String> = { emptyList() },
    private val latestVerdict: suspend () -> JsonObject? = { null },
    private val currentToolContracts: Map<String, JsonObject> = emptyMap(),
    private val retentionLimitRecords: Int = 4096,
    private val retentionLimitBytes: Int = 16 * 1024 * 1024,
    private val runtimeIdentity: () -> JsonObject = GitHubRuntimeIdentity::current,
    private val readSources: Set<String> = emptySet(),
    authorizationRevision: String? = null,
    internal val fixtureDecisionMode: GitHubDecisionMode? = null,
    private val approvalResolution: suspend (JsonObject) -> List<JsonObject> = { emptyList() },
    private val fixtureApprovalRequest: suspend (JsonObject, Boolean) -> JsonObject? = { _, _ -> null },
    private val sourceRunId: String? = null,
    private val inferenceProfile: dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2? = null,
    private val latestDeadlineGrant: suspend () -> JsonObject? = { null },
    private val authorizeTaskContinuation: suspend () -> Boolean = { true },
    private val requireAcceptedContract: Boolean = false,
    internal val nextActionMode: GitHubNextActionMode = GitHubNextActionMode.ACTIVE,
    private val chooseNextAction: ((JsonObject) -> dev.chungjungsoo.gptmobile.data.agent.GitHubNextActionPolicy.Decision)? = null,
    private val toolWebOrigins: Map<String, String> = emptyMap(),
    private val retainedRecordExists: suspend (String) -> Boolean = { false },
    private val observeCriterion: (dev.chungjungsoo.gptmobile.data.diagnostics.TaskProgressObservation) -> Unit = { observation ->
        sourceRunId?.let { dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnostics.journal?.record(it, dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind.CRITERION_PROGRESS, taskProgress = observation) }
    },
    private val claimDeadlineWindow: suspend (Int, Int) -> Boolean = { _, _ -> true },
    gitHubAuthorizationIdentity: String? = null
) {
    init {
        require(retentionLimitRecords in 1..4096)
        require(retentionLimitBytes in 1..16 * 1024 * 1024)
    }
    private data class AttemptKey(val tool: String, val arguments: JsonObject, val identity: String? = null)
    private data class AttemptHistory(val count: Int, val latest: kotlinx.serialization.json.JsonElement?, val allExcluded: Boolean)
    private val attempts = mutableMapOf<AttemptKey, AttemptHistory>()
    private val mutex = Mutex()
    private val records = GitHubReceiptLedger()
    private val evidencePhases = GitHubEvidencePhase(
        trace = { kind ->
            dev.chungjungsoo.gptmobile.data.diagnostics.CombinedOperationTrace.begin(
                "github_evidence_${kind.name.lowercase(java.util.Locale.ROOT)}",
                dev.chungjungsoo.gptmobile.data.diagnostics.CombinedOperationOwner(runId = sourceRunId)
            )?.let { token -> { dev.chungjungsoo.gptmobile.data.diagnostics.CombinedOperationTrace.end(token) } }
        },
        observe = { span ->
            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("GitHubEvidencePhase", JsonObject(span + ("binding_sha256" to JsonPrimitive(digest(binding)))).toString())
        }
    )

    // A full suite checkpoint is about one million characters. A smaller limit never retains it, so
    // every save evaluates the whole matrix again. Memory pressure still releases this copy first.
    private val checklistCache = GitHubEvidenceEpochCache(maximumCharacters = 3 * 1024 * 1024)
    private val checklistMemoryOwner = dev.chungjungsoo.gptmobile.data.diagnostics.IntelligenceMemoryOwner(checklistCache::releaseOptionalMemory).also {
        dev.chungjungsoo.gptmobile.data.diagnostics.IntelligenceMemoryPressure.register(it)
    }
    private val attemptedRetainedProof = mutableSetOf<String>()
    private val trustObservations = mutableMapOf<String, GitHubAcceptancePublicationEvidence.TrustFailure>()
    private var bytes = 0L
    private var epoch = 0L
    private var observedHead: String? = null
    private var overflow = false
    private val authorizationDigest = authorizationRevision?.takeIf(String::isNotBlank)?.let(::digest)

    // Null is the legacy caller contract; an explicitly missing current identity stays unknown.
    private val gitHubAuthorizationDigest = gitHubAuthorizationIdentity?.let { identity ->
        identity.takeIf(String::isNotBlank)?.let { JsonPrimitive(digest(it)) } ?: JsonNull
    }

    private val taskJournal = GitHubTaskContractJournal(binding, repository, load, save, exists = retainedRecordExists, validate = ::validateTaskRefinement)
    internal val readProofMode by lazy {
        val bucket = digest("github-read-proof-cohort-v1\u0000$binding").take(8).toLong(16) % 100
        if (nextActionMode == GitHubNextActionMode.ACTIVE && bucket >= dev.chungjungsoo.gptmobile.BuildConfig.GITHUB_READ_PROOF_COHORT_PERCENT) {
            GitHubNextActionMode.SHADOW
        } else {
            nextActionMode
        }
    }

    internal suspend fun recordStatusProofChoice(candidate: ProviderEvent.ToolCall, selected: ProviderEvent.ToolCall?, selectedEpoch: Long, remaining: Int?) = mutex.withLock {
        if (epoch != selectedEpoch || readProofMode == GitHubNextActionMode.LEGACY) return@withLock
        val record = buildJsonObject {
            put("schema", "github.status-proof-choice.v1")
            put("mode", readProofMode.name)
            put("epoch", epoch)
            candidate.arguments["commit_sha"]?.let { put("commit_sha", it) }
            remaining?.let { put("remaining_calls", it) }
            put("candidate_read_hash", digest(candidate.name + "\u0000" + candidate.arguments))
            selected?.let { put("selected_read_hash", digest(it.name + "\u0000" + it.arguments)) }
            put("selected_candidate", selected != null && selected.name == candidate.name && selected.arguments == candidate.arguments)
            put("dispatch_observed", false)
        }
        try {
            saveCurrent("status_proof_choice", record)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Shadow telemetry cannot stop an otherwise authorized read. A missing record supplies no qualification evidence.
            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("GitHub", "STATUS_PROOF_CHOICE_NOT_RETAINED", "W")
        }
    }

    private val fixturePreflightId = "fixture_preflight_" + digest(binding).take(24)
    private val fixtureKnownPreflightId = "fixture_preflight_known_" + digest(binding).take(24)
    private val fixtureClassificationId = "fixture_classification_current_" + digest(binding).take(24)
    private val integrationContext = GitHubIntegrationContextJournal(binding, repository, load, save, retainedRecordExists)
    private var exactFixtureConsent: JsonObject? = null

    /** Freeze the effective approval mode before an integration recipe may create a fixture. */
    suspend fun fixtureApprovalPreflight(): JsonObject = mutex.withLock {
        JsonObject(fixtureApprovalPreflightLocked() + exactFixtureConsent?.let { mapOf("exact_fixture_consent" to it) }.orEmpty())
    }

    /** The input queue owns consent; the immutable policy snapshot is never rewritten. */
    suspend fun refreshFixtureConsent(task: String, tools: List<AgentToolDefinition>, receipts: Map<String, JsonObject>, request: Boolean = false): JsonObject {
        val original = fixtureApprovalPreflight()
        if (original["state"] == JsonPrimitive("READY") && GitHubIntegrationTestMode.automaticFixturePolicyAllowed(task)) return original
        val plan = GitHubIntegrationPreflight.approvalPlan(task, receipts, tools, original) ?: return original
        val consent = fixtureApprovalRequest(plan, request) ?: return original
        check(GitHubFixtureApproval.retainedPlanMatches(plan, consent)) { "The saved fixture choice belongs to another plan." }
        mutex.withLock { exactFixtureConsent = consent }
        return fixtureApprovalPreflight()
    }

    private fun fixtureScopeMatches(value: JsonObject): Boolean =
        value["binding"] == JsonPrimitive(binding) &&
            value["repository"] == JsonPrimitive(repository) &&
            value["selected_branch"] == JsonPrimitive(branch)

    /** Approval bytes never change. Classification is a separately versioned, non-authorizing view. */
    private suspend fun fixtureApprovalPreflightLocked(): JsonObject {
        val saved = load(fixturePreflightId)
        val original = if (saved != null && fixtureScopeMatches(saved)) {
            saved
        } else {
            GitHubTestChecklist.fixtureApprovalPreflight(fixtureDecisionMode, binding, repository, branch, runtimeIdentity()).also {
                save(fixturePreflightId, it)
            }
        }
        val approval = if (original["decision_mode"] == JsonPrimitive("UNKNOWN")) {
            val originalDigest = digest(original.toString())
            val known = load(fixtureKnownPreflightId)?.takeIf {
                fixtureScopeMatches(it) &&
                    it["original_preflight_sha256"] == JsonPrimitive(originalDigest) &&
                    it["decision_mode"] != JsonPrimitive("UNKNOWN")
            }
            when {
                known != null -> known
                fixtureDecisionMode != null && authorizationDigest != null -> JsonObject(
                    GitHubTestChecklist.fixtureApprovalPreflight(fixtureDecisionMode, binding, repository, branch, runtimeIdentity()) + buildJsonObject {
                        put("recheck_source", "TASK_BOUND_AUTHORIZATION_REVISION")
                        put("authorization_revision_sha256", authorizationDigest)
                        put("original_preflight_sha256", originalDigest)
                    }
                ).also { save(fixtureKnownPreflightId, it) }
                // Legacy CONDITIONAL/UNKNOWN did not contain a user decision.
                original["state"] != JsonPrimitive("UNKNOWN") -> GitHubTestChecklist.fixtureApprovalPreflight(null, binding, repository, branch, original["runtime_identity"] as? JsonObject ?: runtimeIdentity())
                else -> original
            }
        } else {
            original
        }
        val approvalDigest = digest(JsonObject(approval.filterKeys { it != "capability_classification" }).toString())
        val current = load(fixtureClassificationId)?.takeIf { it["approval_sha256"] == JsonPrimitive(approvalDigest) && it["binding"] == JsonPrimitive(binding) }
        val version = (current?.get("classification_id") as? JsonPrimitive)?.contentOrNull
            ?.takeIf { it.matches(Regex("fixture_classification_[a-f0-9]{24}")) }
            ?.let { load(it) }
            ?.takeIf { it["approval_sha256"] == JsonPrimitive(approvalDigest) && it["binding"] == JsonPrimitive(binding) }
        val classification = version?.get("capability_classification") as? JsonObject ?: return approval
        return JsonObject(approval + ("capability_classification" to classification))
    }

    suspend fun classifyBeforeAcquisition(task: String, tools: List<AgentToolDefinition>, receipts: Map<String, JsonObject>, preflight: JsonObject): JsonObject {
        if ("capability_classification" in preflight || tools.isEmpty() || receipts.values.any { it["tool"] != JsonPrimitive(GitHubAuthorizedCatalog.TOOL) }) return preflight
        val catalog = GitHubAuthorizedCatalog.snapshot(receipts, tools)
        if (catalog["complete"] != JsonPrimitive(true)) return preflight
        val capabilities = GitHubTestChecklist.rows(receipts, tools, task, preflight)
        val dependencies = GitHubIntegrationPreflight.snapshot(task, capabilities, GitHubIntegrationRunContext.snapshot(receipts), acquisitionAllowed = true, fixtureCall = null)
        val states = buildJsonObject {
            (dependencies["nodes"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().filter { it["required"] == JsonPrimitive(true) }.forEach { row ->
                val state = when ((row["readiness"] as? JsonPrimitive)?.content) {
                    "READY_NOW" -> "READY"
                    "REQUIRES_APPROVAL" -> "APPROVAL_BLOCKED"
                    "REQUIRES_DISPOSABLE_FIXTURE" -> "FIXTURE_BLOCKED"
                    else -> if ((row["blocker_code"] as? JsonPrimitive)?.content in setOf("WORKFLOW_RUN_OR_JOB_REQUIRED", "CHECK_SUBSCRIPTION_REQUIRED")) "WORKFLOW_INPUT_REQUIRED" else "LIVE_EVIDENCE_REQUIRED"
                }
                put((row.getValue("capability") as JsonPrimitive).content, state)
            }
        }
        if (states.isEmpty()) return preflight
        val plan = buildJsonObject {
            put("request_digest", digest(task))
            put("inventory_version", catalog.getValue("inventory_version"))
            put("receipt_ids", catalog.getValue("receipt_ids"))
            put("states", states)
            put("dependency_plan", dependencies)
        }
        return mutex.withLock {
            val approval = fixtureApprovalPreflightLocked()
            if ("capability_classification" in approval) return@withLock approval
            val approvalDigest = digest(approval.toString())
            val version = buildJsonObject {
                put("schema", "github.fixture-classification.v1")
                put("binding", binding)
                put("approval_sha256", approvalDigest)
                put("capability_classification", plan)
            }
            val versionId = "fixture_classification_" + digest(version.toString()).take(24)
            save(versionId, version)
            save(
                fixtureClassificationId,
                buildJsonObject {
                    put("binding", binding)
                    put("approval_sha256", approvalDigest)
                    put("classification_id", versionId)
                }
            )
            JsonObject(approval + ("capability_classification" to plan))
        }
    }

    private fun attemptKey(tool: String, arguments: JsonObject): AttemptKey =
        GitHubActionIdentity.digest(binding, repository, tool, arguments)?.let { AttemptKey(tool, JsonObject(emptyMap()), it) }
            ?: AttemptKey(tool, arguments)

    @Volatile private var taskContract: JsonObject? = null

    @Volatile private var deadlineGrant: JsonObject? = null

    @Volatile private var renewalFailure: ProviderEvent.Failed? = null

    suspend fun recoveryReadHead(captured: String): String = mutex.withLock { observedHead ?: captured }

    /** Stable task identity already includes account, conversation, repository and branch scope. */
    fun checkpointBinding(): String = binding

    /** Explicit restoration never refreshes historical observations or borrows another task's proof. */
    suspend fun restore() = mutex.withLock {
        integrationContext.restore()
        val ids = retainedIds().distinct()
        if (ids.size > retentionLimitRecords) overflow = true
        for (id in ids.take(retentionLimitRecords)) {
            if (id in records) continue
            val saved = requireNotNull(load(id)) { "Retained task evidence is unavailable" }
            val callId = (saved["call_id"] as? JsonPrimitive)?.contentOrNull
            val terminalDecision = saved["tool"] == JsonPrimitive("github_decide") &&
                saved["shared_result"] == JsonPrimitive(true) &&
                saved["dispatched"] == JsonPrimitive(false) &&
                saved["error_code"] != JsonPrimitive("GITHUB_CHOICE_PENDING")
            val originalId = "ev_" + digest("$binding|$callId").take(24)
            val decisionId = "ev_" + digest("$binding|$callId|decision-terminal").take(24)
            val validId = id == originalId || (terminalDecision && id == decisionId)
            check(saved["binding"] == JsonPrimitive(binding) && callId != null && validId) { "Evidence recovery binding changed" }
            val savedEpoch = (saved["epoch"] as? JsonPrimitive)?.longOrNull ?: 0
            if (savedEpoch >= epoch && saved["head_observation"] == JsonPrimitive(true)) {
                (saved["source_head_sha"] as? JsonPrimitive)?.contentOrNull?.let { observedHead = it }
            }
            epoch = maxOf(epoch, savedEpoch)
            val original = restoredProjection(id, saved)
            if (original == null) overflow = true
            retain(id, revalidate(original ?: saved, originalAvailable = original != null))
        }
    }

    private fun revalidate(saved: JsonObject, originalAvailable: Boolean = true): JsonObject {
        val name = (saved["tool"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val arguments = saved["arguments"] as? JsonObject
        val contract = currentToolContracts[name]
        val exclusion = when {
            // Preserve incident and attempted-write metadata, never proof of a missing original.
            !originalAvailable -> "ORIGINAL_RECEIPT_UNAVAILABLE"
            name !in trustedTools -> "TOOL_NOT_AUTHORIZED_IN_CURRENT_CATALOG"
            saved["repository_role"] == JsonPrimitive("READ_SOURCE") &&
                (saved["repository"] as? JsonPrimitive)?.contentOrNull?.lowercase(java.util.Locale.ROOT) !in readSources -> "READ_SOURCE_NOT_IN_CURRENT_TASK"
            contract != null && (arguments == null || dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator.errors(arguments, contract).isNotEmpty()) -> "TOOL_ARGUMENT_CONTRACT_CHANGED"
            else -> null
        }
        // Originals remain immutable. The current proof decision is a separate projection.
        val current = JsonObject(
            saved.filterKeys { it !in setOf("verification_eligible", "exclusion_reason", GitHubPolicyReadRecovery.REVALIDATED) } + buildJsonObject {
                put("verification_eligible", exclusion == null && saved["trusted"] == JsonPrimitive(true))
                if (name.githubOperationFamily() == "github_search") put("immutable", GitHubEvidencePolicy.immutable(saved, records))
                exclusion?.let { put("exclusion_reason", it) }
            }
        )
        val revalidated = GitHubPolicyReadRecovery.revalidated(current, authorizationDigest)
        val migrated = if (current["inventory_observation"] == null) {
            GitHubInventoryObservation.of(current)?.let { JsonObject(current + ("inventory_observation" to it)) } ?: current
        } else {
            current
        }
        return if (revalidated == null) migrated else JsonObject(migrated + (GitHubPolicyReadRecovery.REVALIDATED to JsonPrimitive(revalidated)))
    }

    suspend fun observe(call: ProviderEvent.ToolCall, result: AgentToolResult) = mutex.withLock {
        // A local decision can return PENDING and later an answer for the
        // same invocation. Keep both immutable receipts without letting the
        // pending receipt consume the terminal answer's identity. Remote calls
        // retain their original idempotency key.
        val terminalDecision = call.name == "github_decide" &&
            result.sharedResult &&
            !result.dispatched &&
            result.errorCode != dev.chungjungsoo.gptmobile.data.agent.tool.GitHubDecisionTool.PENDING
        val receiptKey = if (terminalDecision) "$binding|${call.callId}|decision-terminal" else "$binding|${call.callId}"
        val id = "ev_" + digest(receiptKey).take(24)
        if (id in records) return@withLock
        val existing = load(id)
        if (existing != null) {
            check(existing["binding"] == JsonPrimitive(binding) && existing["call_id"] == JsonPrimitive(call.callId)) { "Evidence binding changed" }
            val savedEpoch = (existing["epoch"] as? JsonPrimitive)?.longOrNull ?: 0
            if (savedEpoch >= epoch && existing["head_observation"] == JsonPrimitive(true)) {
                (existing["source_head_sha"] as? JsonPrimitive)?.contentOrNull?.let { observedHead = it }
            }
            epoch = maxOf(epoch, savedEpoch)
            val original = restoredProjection(id, existing)
            if (original == null) overflow = true
            retain(id, revalidate(original ?: existing, originalAvailable = original != null))
            return@withLock
        }
        val content = when (val body = result.retainedContent ?: result.content) {
            is ToolResultContent.Json -> body.value
            is ToolResultContent.Text -> runCatching { Json.parseToJsonElement(body.text) }.getOrElse { JsonPrimitive(body.text) }
            is ToolResultContent.ResourceLinks -> JsonNull
        }
        val operation = GitHubOperationTool.operationName(call.name) ?: "github".takeIf { call.name.substringBefore("__") == it }
        val authorizedTool = call.name in trustedTools
        // Local choices guide continuation and cannot establish repository facts.
        val trusted = authorizedTool && (operation != null || call.name == "discover_available_tools" || call.name.isGatewayRepositoryTool())
        val effectiveArguments = ((result.executionReceipt?.get("corrected_arguments") ?: result.executionReceipt?.get("canonical_arguments")) as? JsonObject) ?: call.arguments
        val savedSource = savedViewSource(call, result)
        val owner = (effectiveArguments["owner"] as? JsonPrimitive)?.contentOrNull
        val repo = (effectiveArguments["repo"] as? JsonPrimitive)?.contentOrNull
        val selected = owner == null && repo == null || "$owner/$repo".equals(repository, true)
        val targetBranch = (effectiveArguments["ref"] as? JsonPrimitive)?.contentOrNull ?: (effectiveArguments["branch"] as? JsonPrimitive)?.contentOrNull ?: branch
        val immutable = if (savedSource == null) {
            GitHubOperationTool.immutableRead(call.name, effectiveArguments)
        } else {
            // A restored pre-classification comparison still has its original
            // pinned arguments; saved fragments inherit that source's identity.
            GitHubEvidencePolicy.immutable(savedSource, records)
        }
        val native = if (operation == "github") effectiveArguments else GitHubOperationTool.nativeArguments(call.name, effectiveArguments)
        val action = (native?.get("action") as? JsonPrimitive)?.contentOrNull.orEmpty()
        val mutation = action in GitHubWorkspaceClient.writeActions - "stage_patch" ||
            action == "stage_patch" &&
            native?.get("commit_immediately") == JsonPrimitive(true) ||
            action in setOf("create_branch", "update_file", "create_pull_request", "create_issue_comment", "dispatch_workflow", "rerun_workflow", "rerun_failed_jobs", "cancel_workflow")
        val sourceRead = !selected &&
            !mutation &&
            GitHubTargetPolicy.isReadAction(action) &&
            "$owner/$repo".lowercase(java.util.Locale.ROOT) in readSources
        val lifecycle = action in GitHubRepositoryLifecycle.actions && action != "repository_lifecycle_capabilities"
        val root = (content as? JsonObject)?.let { (it["data"] as? JsonObject) ?: it }
        val lifecycleTarget = if (action == "clone_repository" || action == "repository_lifecycle_status" && native?.get("operation") == JsonPrimitive("clone_repository")) "source" else "destination"
        val lifecycleRepository = listOf("${lifecycleTarget}_owner", "${lifecycleTarget}_repo").map { (effectiveArguments[it] as? JsonPrimitive)?.contentOrNull.orEmpty() }
            .takeIf { lifecycle && it.all(String::isNotBlank) }?.joinToString("/")
            ?: (root?.get("${lifecycleTarget}_repository") as? JsonPrimitive)?.contentOrNull?.takeIf { lifecycle && action == "repository_lifecycle_status" && it.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) }
        val evidenceRepository = lifecycleRepository ?: if (selected) repository else "$owner/$repo"
        val head = (
            listOf("head_sha", "commit_sha").firstNotNullOfOrNull { (root?.get(it) as? JsonPrimitive)?.contentOrNull }
                ?: GitHubIssueRemediation.publishedHead(action, native, root)?.takeIf { !result.isError && result.errorCode == null }
                ?: ((root?.get("head") as? JsonObject)?.get("sha") as? JsonPrimitive)?.contentOrNull
                ?: (((root?.get("repository") as? JsonObject)?.get("head") as? JsonObject)?.get("sha") as? JsonPrimitive)?.contentOrNull
                ?: (savedSource?.get("source_head_sha") as? JsonPrimitive)?.contentOrNull
            )
            ?.takeIf { it.matches(Regex("[a-fA-F0-9]{40}")) }
        val remoteChange = ((result.executionReceipt?.get("accepted_mutations") as? JsonPrimitive)?.longOrNull ?: 0) > 0 ||
            ((result.executionReceipt?.get("unknown_mutations") as? JsonPrimitive)?.longOrNull ?: 0) > 0 ||
            mutation &&
            result.dispatched &&
            !result.isError
        val origin = GitHubEvidenceOrigin.classify(result.dispatched, result.sharedResult, result.executionReceipt)
        val headObservation = !immutable &&
            action in setOf("repo_status", "get_branch_head", "resolve_context", "branch_context") &&
            effectiveArguments["commit_sha"] == null
        if (trusted && selected && !lifecycle && targetBranch == branch && !result.sharedResult) {
            if (remoteChange || !result.isError && headObservation && head != null && observedHead != null && head != observedHead) epoch++
            if (!result.isError && head != null && (headObservation || remoteChange)) observedHead = head
        }
        val sourceSerialization = content.toString()
        val sourceDigest = digest(sourceSerialization)
        val trustedTarget = trusted && (selected || sourceRead || lifecycleRepository != null)
        val trustFailure = when {
            !authorizedTool -> GitHubAcceptancePublicationEvidence.TrustFailure.TOOL_NOT_IN_AUTHORIZED_CATALOG
            !trusted -> GitHubAcceptancePublicationEvidence.TrustFailure.UNRECOGNIZED_EVIDENCE_OPERATION
            !trustedTarget -> GitHubAcceptancePublicationEvidence.TrustFailure.TARGET_OUTSIDE_ACCEPTED_SCOPE
            else -> null
        }
        val receipt = buildJsonObject {
            put("schema", "github.evidence.v1")
            put("receipt_id", id)
            put("binding", binding)
            put("call_id", call.callId)
            put("original_invocation_fingerprint", call.originalInvocationFingerprint ?: digest("${call.callId}:${call.name}:${call.arguments}"))
            put("tool", call.name)
            put("api_version", GitHubWorkspaceClient.API_VERSION)
            inferenceProfile?.let { put("provider_route_sha256", dev.chungjungsoo.gptmobile.data.context.CapturedProviderAuthority.routeRevision(it)) }
            currentToolContracts[call.name]?.let { put("tool_schema_sha256", digest(it.toString())) }
            sourceRunId?.let { put("source_run_id", it) }
            put("repository", evidenceRepository)
            if (trustedTarget) toolWebOrigins[call.name]?.let { put("web_origin", it) }
            put(
                "repository_role",
                if (lifecycleRepository != null) {
                    "LIFECYCLE_DESTINATION"
                } else if (sourceRead) {
                    "READ_SOURCE"
                } else if (selected) {
                    "WRITE_DESTINATION"
                } else {
                    "UNAUTHORIZED_TARGET"
                }
            )
            put("runtime_identity", runtimeIdentity())
            if (trustedTarget && call.name.githubOperationFamily() == "repository_workspace" && !result.isError && !result.sharedResult) {
                workspaceCheckObservation(inferenceProfile, call, root, repository, branch, sourceRunId)?.let { put("profile_workspace_check", it) }
            }
            if (selected &&
                trustedTarget &&
                origin == "LIVE" &&
                !result.isError &&
                !result.sharedResult &&
                call.name.startsWith("github_") &&
                inferenceProfile != null &&
                sourceRunId != null
            ) {
                directCodingObservation(inferenceProfile, call, action, root, result.executionReceipt, head, sourceRunId)?.let { put("direct_coding_observation", it) }
            }
            authorizationDigest?.let { put(GitHubPolicyReadRecovery.AUTHORITY, it) }
            gitHubAuthorizationDigest?.let { put(GitHubIntegrationRunContext.AUTHORIZATION_IDENTITY, it) }
            put("branch", targetBranch)
            put("workspace_branch", branch)
            val resourceBranch = (root?.get("head_branch") as? JsonPrimitive)?.contentOrNull
                ?: (root?.get("head_ref") as? JsonPrimitive)?.contentOrNull
                ?: ((root?.get("head") as? JsonObject)?.get("ref") as? JsonPrimitive)?.contentOrNull
            resourceBranch?.let { put("resource_branch", it) }
            head?.let { put("resource_sha", it) }
            put("arguments", effectiveArguments)
            GitHubActionIdentity.digest(binding, evidenceRepository, call.name, effectiveArguments)?.let { put("action_identity_sha256", it) }
            val priorAttempts = attempts[attemptKey(call.name, effectiveArguments)]
            if (priorAttempts != null) {
                put(
                    "repeat_reason",
                    if (priorAttempts.allExcluded) {
                        "CATALOG_REVALIDATION"
                    } else if (!immutable) {
                        "MUTABLE_OBSERVATION_REFRESH"
                    } else {
                        "EXPLICIT_RETRY_REQUIRES_REVIEW"
                    }
                )
                // Link to the predecessor; its receipt links to earlier attempts. Copying
                // every prior ID into every receipt grows the journal quadratically.
                put("previous_attempt_ids", kotlinx.serialization.json.JsonArray(listOfNotNull(priorAttempts.latest)))
                put("previous_attempt_count", priorAttempts.count)
                put("previous_attempt_reference_mode", "LINKED_PREDECESSOR")
            }
            val sourceTime = (savedSource?.get("observed_at_ms") as? JsonPrimitive)?.longOrNull
                ?: (result.executionReceipt?.get("source_observed_at_ms") as? JsonPrimitive)?.longOrNull
            val observedAt = sourceTime?.takeIf { it > 0 } ?: now().takeIf { sourceTime == null && origin == "LIVE" && !result.sharedResult }
            put("observed_at_ms", observedAt?.let(::JsonPrimitive) ?: JsonNull)
            put("epoch", savedSource?.get("epoch") ?: JsonPrimitive(epoch))
            savedSource?.get("receipt_id")?.let { put("source_observation_receipt_id", it) }
            put("source_head_sha", head?.let(::JsonPrimitive) ?: JsonNull)
            put("head_observation", selected && !lifecycle && (headObservation || remoteChange))
            put("immutable", immutable)
            put("trusted", trustedTarget)
            put("verification_eligible", trustedTarget)
            put("success", !result.isError && result.errorCode == null)
            put("dispatched", result.dispatched)
            put("shared_result", result.sharedResult)
            put("evidence_origin", origin)
            put("remote_mutation", mutation)
            put("remote_mutation_scope", "OPERATION_CLASSIFICATION_NOT_PROOF_OF_DISPATCH")
            if (result.retainedContent != null && result.executionReceipt?.get("retained_original_complete") == JsonPrimitive(true)) {
                put("retained_result_complete", true)
                put("retained_remote_continuations", result.executionReceipt?.get("retained_remote_continuations") ?: kotlinx.serialization.json.JsonArray(emptyList()))
            }
            put(
                "tool_budget",
                buildJsonObject {
                    result.toolCallBudgetUsed?.let { put("used", it) }
                    result.toolCallBudgetLimit?.let { put("limit", it) }
                    result.toolCallBudgetConfigured?.let { put("configured", it) }
                    result.toolCallBudgetReserved?.let { put("final_response_reserved", it) }
                }
            )
            result.executionReceipt?.let { put("execution", it) }
            result.executionReceipt?.get("semantic_summary")?.let { put("semantic_summary", it) }
            put("error_code", result.errorCode?.let(::JsonPrimitive) ?: JsonNull)
            put("result", content)
            val visible = when (val body = result.content) {
                is ToolResultContent.Json -> body.value
                is ToolResultContent.Text -> runCatching { Json.parseToJsonElement(body.text) }.getOrNull()
                else -> null
            }
            if (visible is JsonObject && visible != content) put("view", visible)
            if (!result.isError && operation != null && effectiveArguments["view_cursor"] == null) {
                GitHubInventoryObservation.capture(content, visible)?.let { put("inventory_observation", it) }
            }
            put("result_sha256", sourceDigest)
            put("source_result_sha256", sourceDigest)
            put("hash_scope", "IMMUTABLE_SOURCE_RESULT")
            visible?.let {
                put("projection_sha256", digest(it.toString()))
                put("projection_hash_scope", "MODEL_VISIBLE_RESULT")
            }
            put("result_bytes", sourceSerialization.encodeToByteArray().size)
        }
        // The bounded review projection must not discard the durable receipt of an
        // already executed mutation. Persist first; capacity only blocks verification.
        val contextual = try {
            integrationContext.contextualize(receipt, GitHubWorkspaceClient.API_VERSION, currentToolContracts[call.name])
        } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            overflow = true
            // The operation already ran. A context-journal fault must not discard its mutation or cleanup receipt.
            JsonObject(receipt + ("execution_context_error" to JsonPrimitive("IMMUTABLE_CONTEXT_UNAVAILABLE")))
        }
        val classified = JsonObject(contextual + ("operation_outcome" to GitHubOperationOutcome.snapshot(contextual)))
        val observed = trustFailure?.let { withTrustObservation(classified, it) } ?: classified
        try {
            saveReceipt(id, observed)
        } catch (failure: Exception) {
            overflow = true // A transient storage error must not turn an unpersisted receipt into proof.
            throw failure
        }
        retain(id, observed)
        if (result.isError && sourceRunId != null && selected && trustedTarget) {
            save(GitHubRunIncident.key(sourceRunId), GitHubRunIncident.project(sourceRunId, now(), records.values, null))
        }
    }

    private fun savedViewSource(call: ProviderEvent.ToolCall, result: AgentToolResult): JsonObject? {
        if (!result.sharedResult || result.dispatched || result.isError || "view_cursor" !in call.arguments) return null
        val execution = result.executionReceipt ?: return null
        val hash = (execution["saved_view_source_sha256"] as? JsonPrimitive)?.contentOrNull
            ?.takeIf { it.matches(Regex("[a-f0-9]{64}")) } ?: return null
        val page = (result.content as? ToolResultContent.Json)?.value as? JsonObject ?: return null
        if (page["schema"] != JsonPrimitive("github.operation.v1") || page["source_sha256"] != JsonPrimitive(hash)) return null
        val callId = (execution["saved_view_source_call_id"] as? JsonPrimitive)?.contentOrNull
        val viewId = (call.arguments["view_cursor"] as? JsonPrimitive)?.contentOrNull?.substringBefore(':') ?: return null
        val candidates = if (callId != null) {
            listOfNotNull(records["ev_" + digest("$binding|$callId").take(24)])
        } else {
            // Older views can link through their executor-owned view identity.
            // The hash alone cannot distinguish a later identical network read.
            records.values.toList()
        }
        return candidates.filter { source ->
            source["binding"] == JsonPrimitive(binding) &&
                source["tool"] == JsonPrimitive(call.name) &&
                source["repository"] == JsonPrimitive(repository) &&
                source["shared_result"] != JsonPrimitive(true) &&
                source["trusted"] == JsonPrimitive(true) &&
                source["verification_eligible"] != JsonPrimitive(false) &&
                source["success"] == JsonPrimitive(true) &&
                (callId != null || (source["execution"] as? JsonObject)?.get("saved_view_id") == JsonPrimitive(viewId)) &&
                (
                    source["source_result_sha256"] == JsonPrimitive(hash) ||
                        (source["execution"] as? JsonObject)?.get("saved_view_source_sha256") == JsonPrimitive(hash)
                    )
        }.singleOrNull()
    }

    private fun withTrustObservation(receipt: JsonObject, failure: GitHubAcceptancePublicationEvidence.TrustFailure): JsonObject {
        val observed = JsonObject(receipt + (GitHubAcceptancePublicationEvidence.TRUST_KEY to GitHubAcceptancePublicationEvidence.trustObservation(failure)))
        val originalBytes = receipt.toString().encodeToByteArray().size
        val observedBytes = observed.toString().encodeToByteArray().size
        // Optional diagnostics cannot reject an otherwise retainable original or
        // switch its existing single-record write into a chunked write.
        return if (observedBytes > ORIGINAL_RECEIPT_MAX_BYTES || originalBytes <= SIMPLE_RECEIPT_MAX_BYTES && observedBytes > SIMPLE_RECEIPT_MAX_BYTES) receipt else observed
    }

    private fun retain(id: String, value: JsonObject) {
        // Diagnostic provenance belongs to the durable original, not the proof
        // working set. Its bytes cannot change catalog admission or projection.
        val proof = if (GitHubAcceptancePublicationEvidence.TRUST_KEY in value) JsonObject(value - GitHubAcceptancePublicationEvidence.TRUST_KEY) else value
        // Large source text belongs to the durable tier. Keep exact structural
        // facts and already bounded source excerpts in the review working set.
        val projected = if (proof.toString().encodeToByteArray().size > 64 * 1024) GitHubEvidenceProjection.receipt(proof) else proof
        val size = projected.toString().encodeToByteArray().size
        if (bytes + size > retentionLimitBytes || records.size >= retentionLimitRecords) {
            overflow = true
            return
        }
        records[id] = projected
        bytes += size
        if (value["binding"] == JsonPrimitive(binding) && value["receipt_id"] == JsonPrimitive(id)) {
            GitHubAcceptancePublicationEvidence.recordedTrustFailure(value)?.let { trustObservations[id] = it }
        }
        val tool = (value["tool"] as? JsonPrimitive)?.contentOrNull
        val arguments = value["arguments"] as? JsonObject
        if (tool != null && arguments != null) {
            val key = attemptKey(tool, arguments)
            val previous = attempts[key]
            attempts[key] = AttemptHistory((previous?.count ?: 0) + 1, value["receipt_id"], (previous?.allExcluded != false) && value["verification_eligible"] == JsonPrimitive(false))
        }
    }

    /** Same-verdict unresolved claims only; an older missing observation stays unknown. */
    suspend fun claimTrustFailures(verdict: JsonObject, publicationReceipts: Map<String, JsonObject>): List<GitHubAcceptancePublicationEvidence.TrustFailure> = mutex.withLock {
        (verdict["unresolved_claims"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .filter { it["reason"] == JsonPrimitive("UNTRUSTED_RECEIPT") && it["status"] == JsonPrimitive("NOT_MEASURED") }
            .mapNotNull { claim ->
                val id = (claim["receipt_id"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return@mapNotNull null
                val receipt = publicationReceipts[id] ?: return@mapNotNull null
                if (receipt["trusted"] != JsonPrimitive(false) || receipt["receipt_id"] != JsonPrimitive(id) || receipt["binding"] != JsonPrimitive(binding)) return@mapNotNull null
                trustObservations[id]
            }.distinct()
    }

    /** The existing encrypted workspace store has a per-record bound, not a total-result bound. */
    private suspend fun saveReceipt(id: String, receipt: JsonObject) {
        val text = receipt.toString()
        val encodedBytes = ReplayUtf8.byteCount(text)
        if (encodedBytes <= SIMPLE_RECEIPT_MAX_BYTES) {
            save(id, receipt)
            return
        }
        // A provider response is bounded at 4 MiB. This also admits its argument
        // and receipt envelope without ever publishing an unbounded manifest.
        require(encodedBytes <= ORIGINAL_RECEIPT_MAX_BYTES) { "GitHub original receipt exceeds its bounded source allowance" }
        val originalHash = digest(text)
        val chunks = mutableListOf<JsonObject>()
        var start = 0
        while (start < text.length) {
            var end = minOf(start + ORIGINAL_CHUNK_MAX_CHARACTERS, text.length)
            if (end < text.length && text[end].isLowSurrogate()) end--
            val chunk = text.substring(start, end)
            val key = "original_${id}_${originalHash.take(24)}_${chunks.size}"
            val hash = digest(chunk)
            save(
                key,
                buildJsonObject {
                    put("schema", "github.evidence-chunk.v1")
                    put("binding", binding)
                    put("receipt_id", id)
                    put("index", chunks.size)
                    put("offset_utf16", start)
                    put("sha256", hash)
                    put("text", chunk)
                }
            )
            chunks += buildJsonObject {
                put("id", key)
                put("offset_utf16", start)
                put("characters", chunk.length)
                put("sha256", hash)
            }
            start = end
        }
        // Publish only after every immutable chunk is durable. A restart never
        // observes an apparently complete manifest for an unfinished write.
        save(
            id,
            JsonObject(
                GitHubEvidenceProjection.receipt(receipt) + buildJsonObject {
                    put("original_chunks", JsonArray(chunks))
                    put("original_receipt_sha256", originalHash)
                    put("original_receipt_characters", text.length)
                }
            )
        )
    }

    private data class OriginalManifest(val chunks: JsonArray, val hash: String, val characters: Long)

    /** Validate every descriptor before reading even one chunk. A terminal page
     * alone cannot prove that the declared original has no gaps or overlap. */
    private fun originalManifest(id: String, manifest: JsonObject): OriginalManifest? {
        val chunks = manifest["original_chunks"] as? JsonArray ?: return null
        if (chunks.size !in 1..64) return null
        val hash = (manifest["original_receipt_sha256"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
        if (!hash.matches(Regex("[a-f0-9]{64}"))) return null
        val characters = (manifest["original_receipt_characters"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: return null
        if (characters !in 1..ORIGINAL_RECEIPT_MAX_BYTES.toLong()) return null
        var offset = 0L
        for ((index, value) in chunks.withIndex()) {
            val ref = value as? JsonObject ?: return null
            val length = (ref["characters"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: return null
            val sha = (ref["sha256"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
            if (ref["id"] != JsonPrimitive("original_${id}_${hash.take(24)}_$index") ||
                ref["offset_utf16"] != JsonPrimitive(offset) ||
                length !in 1..ORIGINAL_CHUNK_MAX_CHARACTERS.toLong() ||
                !sha.matches(Regex("[a-f0-9]{64}"))
            ) {
                return null
            }
            offset += length
            if (offset > characters) return null
        }
        if (offset != characters) return null
        return OriginalManifest(chunks, hash, characters)
    }

    private suspend fun originalChunk(id: String, manifest: OriginalManifest, index: Int): JsonObject? {
        val ref = manifest.chunks.getOrNull(index) as? JsonObject ?: return null
        val key = (ref["id"] as? JsonPrimitive)?.contentOrNull ?: return null
        val chunk = load(key) ?: return null
        val text = (chunk["text"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
        // Older saved chunks may have no schema field. An explicit foreign
        // schema, identity, length, offset or digest is never accepted.
        if (chunk["schema"]?.let { it != JsonPrimitive("github.evidence-chunk.v1") } == true ||
            chunk["binding"] != JsonPrimitive(binding) ||
            chunk["receipt_id"] != JsonPrimitive(id) ||
            chunk["index"] != JsonPrimitive(index) ||
            chunk["offset_utf16"] != ref["offset_utf16"] ||
            ref["characters"] != JsonPrimitive(text.length) ||
            chunk["sha256"] != ref["sha256"] ||
            ref["sha256"] != JsonPrimitive(digest(text))
        ) {
            return null
        }
        return chunk
    }

    /** Page exact originals by a stable receipt ID; this never dispatches the operation again. */
    suspend fun originalPage(id: String, page: Int): JsonObject? = mutex.withLock {
        if (page < 0 || !id.matches(Regex("ev_[a-f0-9]{24}"))) return@withLock null
        val saved = load(id)?.takeIf { it["binding"] == JsonPrimitive(binding) && it["receipt_id"] == JsonPrimitive(id) } ?: return@withLock null
        if ("original_chunks" !in saved) {
            if (page != 0) return@withLock null
            val text = saved.toString()
            return@withLock buildJsonObject {
                put("receipt_id", id)
                put("index", 0)
                put("offset_utf16", 0)
                put("sha256", digest(text))
                put("text", text)
                put("complete", true)
            }
        }
        val manifest = originalManifest(id, saved) ?: return@withLock null
        val chunk = originalChunk(id, manifest, page) ?: return@withLock null
        JsonObject(
            chunk + buildJsonObject {
                put("complete", page == manifest.chunks.lastIndex)
                put("total_pages", manifest.chunks.size)
                put("original_receipt_sha256", manifest.hash)
                // A lazy page verifies its own hash and the manifest layout,
                // not the bodies of all other pages or their combined digest.
                put("original_digest_verified", false)
            }
        )
    }

    private suspend fun restoredOriginal(id: String, manifest: JsonObject): JsonObject? {
        if ("original_chunks" !in manifest) return manifest
        val originalManifest = originalManifest(id, manifest) ?: return null
        if (originalManifest.characters > 64 * 1024 && manifest["review_projection"] == JsonPrimitive("EXACT_VALUES_WITH_DURABLE_ORIGINAL")) {
            val original = GitHubOriginalReceiptReader.hydrate(manifest, originalManifest.hash, originalManifest.characters, ORIGINAL_RECEIPT_MAX_BYTES, originalManifest.chunks.size) { index ->
                (originalChunk(id, originalManifest, index)?.get("text") as? JsonPrimitive)?.content
            }
            return original?.takeIf { load(id) == manifest }
        }
        val hasher = MessageDigest.getInstance("SHA-256")
        val original = StringBuilder()
        var encodedBytes = 0L
        for (index in originalManifest.chunks.indices) {
            val chunk = originalChunk(id, originalManifest, index) ?: return null
            val text = (chunk["text"] as JsonPrimitive).content
            // The writer never splits a valid surrogate pair. Do not let
            // independently hashed replacement bytes certify a joined pair.
            if (original.lastOrNull()?.isHighSurrogate() == true && text.firstOrNull()?.isLowSurrogate() == true) return null
            ReplayUtf8.forEachEncodedChunk(text) { bytes ->
                encodedBytes += bytes.size
                hasher.update(bytes)
            }
            if (encodedBytes > ORIGINAL_RECEIPT_MAX_BYTES) return null
            original.append(text)
        }
        if (original.length.toLong() != originalManifest.characters || hasher.digest().joinToString("") { "%02x".format(it) } != originalManifest.hash) return null
        val restored = runCatching { Json.parseToJsonElement(original.toString()) as? JsonObject }.getOrNull() ?: return null
        if (listOf("binding", "receipt_id", "call_id", "tool", "repository", "arguments", "result_sha256").any { restored[it] != manifest[it] }) return null
        // Restore exact data before constructing today's projection and inventory metadata.
        // The immutable saved manifest and chunks are never rewritten during migration.
        return restored
    }

    /** Validate large originals in bounded chunks; decode their full result only for selected proof. */
    private suspend fun restoredProjection(id: String, manifest: JsonObject): JsonObject? {
        if ("original_chunks" !in manifest) return manifest
        val original = originalManifest(id, manifest) ?: return null
        // Legacy/small fixtures keep their exact migration behavior. Large manifests already
        // contain exact-value review material and must not recreate a second full result tree.
        if (original.characters <= 64 * 1024 || manifest["review_projection"] != JsonPrimitive("EXACT_VALUES_WITH_DURABLE_ORIGINAL")) {
            return restoredOriginal(id, manifest)
        }
        val valid = GitHubOriginalReceiptReader.validate(manifest, original.hash, original.characters, ORIGINAL_RECEIPT_MAX_BYTES, original.chunks.size) { index ->
            (originalChunk(id, original, index)?.get("text") as? JsonPrimitive)?.content
        }
        // The protected owner may revoke access or replace a manifest during a suspended read.
        // An old projected header must never certify a different generation after restoration.
        return manifest.takeIf { valid && load(id) == manifest }
    }

    suspend fun snapshot(): Pair<Map<String, JsonObject>, Long> {
        val (saved, currentEpoch) = evidencePhases.measure(GitHubEvidencePhase.Kind.RECEIPT_SNAPSHOT) { mutex.withLock { records.snapshot() to epoch } }
        val resolutions = evidencePhases.measure(GitHubEvidencePhase.Kind.APPROVAL_RESOLUTION) {
            saved.values.flatMap { receipt ->
                if (GitHubPendingApproval.taskId(receipt) == null) emptyList() else approvalResolution(receipt)
            }
        }
        if (resolutions.isEmpty()) return saved to currentEpoch
        return saved.withAdditional(resolutions) to currentEpoch
    }

    suspend fun nextPinnedSearchRead(
        ids: Collection<String>,
        tools: List<dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition>,
        authorized: List<dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition>
    ): ProviderEvent.ToolCall? = mutex.withLock {
        for (id in ids) {
            val record = records[id] ?: continue
            if (record["success"] != JsonPrimitive(true) || (record["tool"] as? JsonPrimitive)?.content?.substringBefore("__") != "github_search") continue
            if (record["epoch"] != JsonPrimitive(epoch) || observedHead?.let { record["source_head_sha"] != JsonPrimitive(it) } == true) continue
            val saved = if ("review_projection" in record) load(id)?.let { restoredOriginal(id, it) } ?: continue else record
            val next = GitHubSearchSourceRead.next(id, revalidate(saved), binding, tools, authorized, records.values) ?: continue
            if (next.name in trustedTools || next.name == GitHubAuthorizedCatalog.TOOL) return@withLock next
        }
        null
    }

    /** Resolve a typed search receipt before the runner's ordinary read admission and authorization. */
    suspend fun repairSourceRead(call: ProviderEvent.ToolCall): ProviderEvent.ToolCall {
        if (call.name !in trustedTools || call.name.githubOperationFamily() != "github_read") return call
        if ("evidence_id" in call.arguments) return repairExplicitSourceRead(call)
        if (call.arguments.keys != setOf("owner", "repo", "ranges")) return call
        val ranges = call.arguments["ranges"] as? JsonArray ?: return call
        if (ranges.size !in 1..8) return call
        val contract = currentToolContracts[call.name] ?: return call
        val head = acceptedHeadSha() ?: return call
        val reader = AgentToolDefinition(call.name, "Read the selected source", contract)
        return mutex.withLock {
            if (overflow || (observedHead != null && observedHead != head)) return@withLock call
            // A provider can echo the issued ranges without the commit. Only restore the
            // missing pin for an exact recipe from this connection and verification epoch.
            val issuer = JsonPrimitive(call.name.replaceFirst("github_read", "github_search"))
            val readers = listOf(reader)
            val candidates = records.entries.filter { it.value["tool"] == issuer }.takeLast(16)
            for ((id, row) in candidates.asReversed()) {
                if (row["epoch"] != JsonPrimitive(epoch) ||
                    row["source_head_sha"] != JsonPrimitive(head) ||
                    row["repository"] != JsonPrimitive(repository) ||
                    row["repository_role"] != JsonPrimitive("WRITE_DESTINATION") ||
                    row["dispatched"] != JsonPrimitive(true) ||
                    row["shared_result"] != JsonPrimitive(false) ||
                    row["source_observation_receipt_id"] != null ||
                    row["verification_eligible"] != JsonPrimitive(true) ||
                    "review_projection" in row
                ) {
                    continue
                }
                val issued = GitHubSearchSourceRead.next(id, revalidate(row), binding, readers, readers, records.values) ?: continue
                if (issued.name != call.name || issued.arguments - "commit_sha" != call.arguments) continue
                val original = runCatching { call.captureProviderInvocation() }.getOrNull() ?: return@withLock call
                return@withLock original.copy(arguments = issued.arguments)
            }
            call
        }
    }

    private suspend fun repairExplicitSourceRead(call: ProviderEvent.ToolCall): ProviderEvent.ToolCall = mutex.withLock {
        val id = (call.arguments["evidence_id"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@withLock call
        if (!id.matches(Regex("ev_[a-f0-9]{24}"))) return@withLock call
        val saved = load(id) ?: records[id] ?: return@withLock call
        if (saved["binding"] != JsonPrimitive(binding) || saved["receipt_id"] != JsonPrimitive(id)) return@withLock call
        val original = restoredOriginal(id, saved) ?: return@withLock call
        val corrected = GitHubSearchSourceRead.repair(call, revalidate(original), binding) ?: return@withLock call
        val contract = currentToolContracts[call.name] ?: return@withLock call
        if (dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator.errors(corrected.arguments, contract).isNotEmpty() ||
            dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationArguments.errors("github_read", corrected.arguments).isNotEmpty()
        ) {
            return@withLock call
        }
        corrected
    }

    fun trustsTool(name: String): Boolean = name in trustedTools

    suspend fun complete(): Boolean = mutex.withLock { !overflow }

    /** Page persistence can recover independently without invalidating an accepted mutation. */
    suspend fun retentionStatus(): JsonObject = mutex.withLock { retentionStatusLocked() }

    private fun retentionStatusLocked(): JsonObject {
        val views = records.values.mapNotNull { receipt ->
            val execution = receipt["execution"] as? JsonObject ?: return@mapNotNull null
            val status = (execution["saved_view_persistence"] as? JsonPrimitive)?.contentOrNull
            if (status !in setOf("RETAINED", "UNAVAILABLE")) return@mapNotNull null
            val id = (execution["saved_view_id"] as? JsonPrimitive)?.contentOrNull ?: receipt["receipt_id"].toString()
            Triple(id, receipt, execution)
        }.groupBy { it.first }
        val unavailable = views.filterValues { observations ->
            val retained = observations.filter { it.third["saved_view_persistence"] == JsonPrimitive("RETAINED") }
                .flatMap { (it.third["saved_view_cursor_ids"] as? JsonArray).orEmpty() }.toSet()
            observations.filter { it.third["saved_view_persistence"] == JsonPrimitive("UNAVAILABLE") }.any {
                val failed = (it.third["saved_view_cursor_ids"] as? JsonArray).orEmpty()
                // The same number of handles can describe a different pagination
                // branch after restart. Only exact persisted handles repair proof.
                failed.isEmpty() || failed.any { cursor -> cursor !in retained }
            }
        }
        val limitations = buildList {
            if (overflow) {
                add(
                    buildJsonObject {
                        put("code", "PRIMARY_EVIDENCE_INCOMPLETE")
                        put("reason", "The complete primary evidence set could not be retained or reviewed within its storage allowance.")
                    }
                )
            }
            unavailable.forEach { (id, observations) ->
                add(
                    buildJsonObject {
                        put("code", "SAVED_VIEW_PERSISTENCE_UNAVAILABLE")
                        put("saved_view_id", id)
                        put("receipt_ids", JsonArray(observations.mapNotNull { it.second["receipt_id"] }.distinct()))
                        put("reason", "A captured result has saved pages that were not durably retained. The operation receipt remains recorded; restore and persist the same saved result without repeating its mutation.")
                    }
                )
            }
        }
        return buildJsonObject {
            put("review_projection_bytes", bytes)
            put("review_projection_limit_bytes", retentionLimitBytes)
            put("review_receipt_count", records.size)
            put("projected_receipt_count", records.values.count { it["review_projection"] != null })
            put("original_result_bytes", records.values.sumOf { (it["result_bytes"] as? JsonPrimitive)?.longOrNull ?: 0 })
            put("primary_evidence_complete", !overflow)
            put("saved_view_retention_complete", unavailable.isEmpty())
            put("evidence_retention_complete", !overflow && unavailable.isEmpty())
            put("evidence_retention_limitations", JsonArray(limitations))
        }
    }

    suspend fun diagnostic(): JsonObject? = evidencePhases.measure(GitHubEvidencePhase.Kind.PROTECTED_LOAD) { latestVerdict() }?.takeIf { it["binding"] == JsonPrimitive(binding) }?.let { report ->
        // A restored task may now use another mode or authorized catalog.
        if ("next_action_decision" in report) withNextAction(report) else report
    }

    suspend fun replayCallIds(report: JsonObject?): Set<String> = mutex.withLock {
        if (report?.get("binding") != JsonPrimitive(binding)) return@withLock emptySet()
        GitHubAcceptanceWork.replayReceiptIds(report).mapNotNullTo(mutableSetOf()) { id ->
            val receipt = records[id] ?: return@mapNotNullTo null
            if (receipt["binding"] != JsonPrimitive(binding) ||
                receipt["trusted"] != JsonPrimitive(true) ||
                receipt["verification_eligible"] != JsonPrimitive(true) ||
                receipt["success"] != JsonPrimitive(true)
            ) {
                return@mapNotNullTo null
            }
            (receipt["call_id"] as? JsonPrimitive)?.contentOrNull
        }
    }

    /** Saved interpretations must still be derivable from the original accepted request. */
    private fun validateTaskRefinement(original: JsonObject, updated: JsonObject) {
        val interpretationFields = setOf("acceptance_criteria", "acceptance_contract", "semantic_criteria")
        val semantic = updated["semantic_criteria"] as? JsonObject
        val valid = if (semantic == null) {
            // Older accepted records may not yet have a compiled view. Both the
            // unchanged record and its deterministic legacy compilation remain valid.
            listOf(original, GitHubAcceptanceContract.refineRetained(original))
        } else {
            val request = (original["requested_actions"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val steps = (semantic["parts"] as? JsonObject).orEmpty().values
                .filterIsInstance<JsonArray>().flatten().map { criterion -> buildJsonObject { put("criterion", criterion) } }
            check(GitHubAcceptanceContract.semanticSteps(request, buildJsonObject { put("steps", JsonArray(steps)) }) == semantic) {
                "GITHUB_TASK_IDENTITY_CHANGED: Saved criteria do not partition the accepted request."
            }
            val requirements = GitHubRequestCompletion.requirements(request, null, semantic)
            listOf(
                JsonObject(
                    original + mapOf(
                        "semantic_criteria" to semantic,
                        "acceptance_criteria" to JsonArray(requirements.map(::JsonPrimitive)),
                        "acceptance_contract" to GitHubAcceptanceContract.json(request, requirements)
                    )
                )
            )
        }
        check(valid.any { expected -> updated.filterKeys { it in interpretationFields } == expected.filterKeys { it in interpretationFields } }) {
            "GITHUB_TASK_IDENTITY_CHANGED: Saved acceptance criteria differ from the accepted request."
        }
    }

    /** Freeze task identity and ceilings before the first provider round, in either chat surface. */
    suspend fun retainTaskContract(task: String, sourceMessageId: Int, tools: List<dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition>, callLimit: Int, executionCallLimit: Int = callLimit, acceptedHeadSha: String? = null, intelligenceEffort: dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort? = null) = mutex.withLock {
        val key = "task_contract"
        val previous = taskContract ?: taskJournal.read()
        if (previous != null) {
            check(previous["binding"] == JsonPrimitive(binding) && previous["repository"] == JsonPrimitive(repository) && previous["source_message_id"] == JsonPrimitive(sourceMessageId)) {
                "GITHUB_TASK_IDENTITY_CHANGED: The retained task belongs to a different accepted request. No operation was dispatched."
            }
            val refined = GitHubAcceptanceContract.refineRetained(previous)
            taskContract = if (refined != previous) taskJournal.retain(refined) else previous
            deadlineGrant = latestDeadlineGrant()?.takeIf { validDeadlineGrant(it, previous) } ?: deadlineGrant?.takeIf { validDeadlineGrant(it, previous) }
            return@withLock
        }
        val acceptedAt = now()
        val duration = GitHubExecutionLimits.requestedDurationMillis(task)
        val accepted = buildJsonObject {
            put("schema", "github.task-contract.v1")
            put("binding", binding)
            put("source_message_id", sourceMessageId)
            put("repository", repository)
            put("accepted_branch", branch)
            acceptedHeadSha?.takeIf { it.matches(Regex("[a-fA-F0-9]{40}")) }?.let { put("accepted_head_sha", it.lowercase(java.util.Locale.ROOT)) }
            put("request_digest", digest(task))
            put("requested_actions", task)
            put("final_output_contract", dev.chungjungsoo.gptmobile.data.agent.RequestedFinalOutput.fromRequest(task).json())
            GitHubIntegrationTestMode.newlyAccepted(task)?.let { put("integration_test_mode", it.name) }
            GitHubChecklistScope.newlyAcceptedPagination(task)?.let { put("integration_pagination_mode", it) }
            GitHubRepresentativeScope.accepted(task, executionCallLimit.coerceIn(0, callLimit.coerceAtLeast(0)))?.let { put("integration_sample_scope", it) }
            val criteria = GitHubRequestCompletion.requirements(task)
            put("acceptance_criteria", JsonArray(criteria.map(::JsonPrimitive)))
            val compiled = GitHubAcceptanceContract.json(task, criteria)
            put("acceptance_contract", compiled)
            GitHubVerificationExecution.accepted(intelligenceEffort, executionCallLimit.coerceIn(0, callLimit.coerceAtLeast(0)), compiled.getValue("criteria") as JsonArray)
                ?.let { put(GitHubVerificationExecution.POLICY, it) }
            put("required_tool_names", JsonArray(tools.filter { it.modelVisible }.map { JsonPrimitive(it.name) }.distinct()))
            put("accepted_at_ms", acceptedAt)
            put("tool_call_limit", callLimit.coerceAtLeast(0))
            put("effective_tool_call_limit", executionCallLimit.coerceIn(0, callLimit.coerceAtLeast(0)))
            put("tool_call_limit_source", "AUTHORIZED_RUN_CONTRACT")
            put("tool_call_limit_rule", "Minimum of the profile/chat allowance, workflow/task policy and explicit request ceiling.")
            GitHubWorkflowPreset.fromRequest(task)?.let { put("workflow_preset_call_limit", it.toolCalls) }
            duration?.let {
                put("deadline_at_ms", acceptedAt + it.coerceAtMost(Long.MAX_VALUE - acceptedAt))
                put("deadline_source", "EXPLICIT_USER_REQUEST")
                put("deadline_clock", "WALL_CLOCK")
            }
            put("receipt_store", "github-evidence:$binding")
            put("remaining_work_store", "verification_current_" + digest(binding).take(24))
            put("cleanup_policy", "Owned fixtures remain obligations until their deletion is verified; unknown writes require reconciliation before retry.")
            put("completion_policy", "Invocation, response delivery and task acceptance are independent. Only verified criteria complete the task.")
        }
        save(key, accepted)
        taskJournal.rememberAccepted(accepted)
        // Temporary chats intentionally omit persistent workspace rows. They still
        // obey this invocation's accepted deadline and cannot silently renew it.
        taskContract = accepted
    }

    /** A time grant never grants mutation, approval, ownership or verification-only execution authority. */
    suspend fun authorizeTimeWindow(instruction: String, messageId: Int, messageCreatedSeconds: Long, executionAllowed: Boolean = true) = mutex.withLock {
        val duration = GitHubExecutionLimits.renewedDuration(instruction) ?: return@withLock
        if (!executionAllowed) return@withLock
        val contract = taskContract ?: return@withLock
        val source = (contract["source_message_id"] as? JsonPrimitive)?.intOrNull ?: return@withLock
        val previous = deadlineGrant ?: contract
        val end = (previous["deadline_at_ms"] as? JsonPrimitive)?.longOrNull ?: return@withLock
        val nowMs = now()
        if (messageId <= source || messageCreatedSeconds !in 1..(nowMs / 1000)) return@withLock
        val sent = messageCreatedSeconds * 1000
        if (sent + 999 < end || messageId <= ((previous["grant_message_id"] as? JsonPrimitive)?.intOrNull ?: source)) return@withLock
        if (!authorizeTaskContinuation()) {
            renewalFailure = GitHubExecutionLimits.admissionFailure("GITHUB_TASK_IDENTITY_CHANGED", "The saved task no longer belongs to this authorized run. Its time allowance and receipts remain unchanged.", "RESTORE_ACCEPTED_TASK_CONTRACT")
            return@withLock
        }
        val receipts = LinkedHashMap(records)
        records.values.forEach { receipt ->
            if (GitHubPendingApproval.taskId(receipt) != null) {
                approvalResolution(receipt).forEach { resolution ->
                    (resolution["receipt_id"] as? JsonPrimitive)?.contentOrNull?.let { receipts.putIfAbsent(it, resolution) }
                }
            }
        }
        val ledger = GitHubExecutionLedger.attach(JsonObject(emptyMap()), receipts)["execution_ledger"] as? JsonObject
        val unresolved = (ledger?.get("unresolved_remote_outcomes") as? JsonPrimitive)?.intOrNull ?: 0
        if (unresolved > 0) {
            renewalFailure = GitHubExecutionLimits.admissionFailure("TOOL_OUTCOME_UNKNOWN", "Reconcile the saved operation's unknown outcome before continuing this task with a new time allowance.", "RECONCILE_TOOL_RECEIPTS")
            return@withLock
        }
        if (GitHubPendingApproval.snapshot(receipts).isNotEmpty()) {
            renewalFailure = GitHubExecutionLimits.admissionFailure("WAITING_FOR_APPROVAL", "Resolve the task's existing approval card before continuing with a new time allowance.", "REVIEW_EXISTING_APPROVAL_CARD")
            return@withLock
        }
        val grant = buildJsonObject {
            put("schema", "github.deadline-grant.v1")
            put("binding", binding)
            put("repository", repository)
            put("source_message_id", source)
            put("grant_message_id", messageId)
            put("accepted_at_ms", sent)
            put("deadline_at_ms", sent + duration)
            put("previous_deadline_at_ms", end)
            put("authorized_duration_ms", duration)
            put("authorization_source", "EXPLICIT_USER_MESSAGE")
            put("deadline_source", "EXPLICIT_USER_CONTINUATION")
            put("deadline_clock", "WALL_CLOCK")
        }
        save("deadline_grant_$messageId", grant)
        deadlineGrant = grant
        renewalFailure = null
    }

    suspend fun admitGrantedExecution(requestMessageId: Int) = mutex.withLock {
        val grant = (deadlineGrant?.get("grant_message_id") as? JsonPrimitive)?.intOrNull ?: return@withLock
        if (renewalFailure != null) return@withLock
        if (!claimDeadlineWindow(grant, maxOf(grant, requestMessageId))) {
            renewalFailure = GitHubExecutionLimits.admissionFailure("GITHUB_GRANT_ALREADY_CLAIMED", "Another run owns this time allowance. Open its saved progress to continue.", "RESTORE_ACCEPTED_TASK_CONTRACT")
        }
    }

    private fun validDeadlineGrant(grant: JsonObject, contract: JsonObject): Boolean = GitHubExecutionLimits.validDeadlineGrant(grant, contract, now())

    /** Retain local decision timing with its original task; this cannot grant a new allowance. */
    suspend fun retainDecisionWaits(decisions: List<GitHubChatDecision>, chatId: Int, context: GitHubConversationContext) = mutex.withLock {
        val contract = taskContract ?: taskJournal.read() ?: return@withLock
        val source = (contract["source_message_id"] as? JsonPrimitive)?.intOrNull ?: return@withLock
        val expectedWorkspace = GitHubChatDecisions.workspaceKey(context)
        val retained = (contract["decision_waits"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
        decisions.filter {
            it.chatId == chatId &&
                it.sourceMessageId == source &&
                it.workspace == expectedWorkspace &&
                it.profileUid == context.mainProfileUid &&
                it.offeredAtMillis != null
        }.forEach { decision ->
            val offered = requireNotNull(decision.offeredAtMillis)
            val previous = retained[decision.id] as? JsonObject
            // The original start is immutable even when a new run rebinds the question.
            if (previous != null && previous["offered_at_ms"] != JsonPrimitive(offered)) return@forEach
            // Temporary conversations have no durable journal to restore a closed wait.
            if (previous?.get("answered_at_ms") != null) return@forEach
            retained[decision.id] = buildJsonObject {
                put("offered_at_ms", offered)
                decision.answeredAtMillis?.let { put("answered_at_ms", it) }
            }
        }
        if (retained.isNotEmpty()) {
            val updated = JsonObject(contract + ("decision_waits" to JsonObject(retained)))
            // A callback may repeat the cached open state after another writer has
            // closed it. Adopt the journal's merged view even when this cache is unchanged.
            taskContract = taskJournal.retain(updated)
        }
    }

    suspend fun executionAdmission(): GitHubExecutionLimits.Admission {
        val contract = (taskContract ?: taskJournal.read())?.takeIf { it["binding"] == JsonPrimitive(binding) && it["repository"] == JsonPrimitive(repository) }
        val grant = deadlineGrant?.takeIf { contract != null && validDeadlineGrant(it, contract) }
        return GitHubExecutionLimits.withDecisionWaits(contract, grant, now(), requireAcceptedContract)
    }

    suspend fun taskAdmissionFailure(): ProviderEvent.Failed? = renewalFailure ?: executionAdmission().failure()

    suspend fun deadlineTiming(): JsonObject = executionAdmission().timing

    suspend fun remainingTaskMillis(): Long? = executionAdmission().remainingMillis

    @Volatile private var issueCohort: JsonObject? = null

    @Volatile private var remainingWorkInventory: JsonObject? = null

    /** Freeze only an authorized whole-turn continuation of this original task. */
    suspend fun retainRemainingWork(instruction: String, instructionMessageId: Int, tools: List<AgentToolDefinition>, executionAllowed: Boolean = true) {
        if (!GitHubTaskContinuity.fixRemaining(instruction) || !executionAllowed) return
        check(authorizeTaskContinuation()) { "GITHUB_REMAINING_WORK_AUTHORITY_CHANGED" }
        val accepted = acceptedTaskRequest() ?: error("GITHUB_REMAINING_WORK_CONTRACT_UNAVAILABLE")
        // Reuse the normal native progress/qualification chain. Its final save is
        // fenced by the current receipt epoch and digest; no operation is sent.
        retainProgress(accepted, tools)
        mutex.withLock {
            check(authorizeTaskContinuation()) { "GITHUB_REMAINING_WORK_AUTHORITY_CHANGED" }
            val contract = taskContract ?: taskJournal.read() ?: error("GITHUB_REMAINING_WORK_CONTRACT_UNAVAILABLE")
            val receipts = records.toMap()
            val report = load("verification_current_" + digest(binding).take(24))
            val inventory = retainedRemainingWorkLocked(contract) ?: GitHubRemainingWork.freeze(
                contract, report, receipts, criterionContinuityContext(receipts), now(), epoch, instruction, instructionMessageId,
                if (GitHubReviewComparison.latestPullRequested(accepted)) GitHubReviewComparison.taskSourceBinding(accepted, receipts, repository = repository, binding = binding) else null
            ).also { save(GitHubRemainingWork.key(binding), it) }
            remainingWorkInventory = inventory
            // A restart reuses the immutable membership and requalifies current
            // progress; it never replaces the cohort with a model's next report.
            if (report != null) saveCurrent("verification", withRemainingWorkLocked(report, receipts))
        }
    }

    private suspend fun retainedRemainingWorkLocked(contract: JsonObject): JsonObject? {
        val key = GitHubRemainingWork.key(binding)
        val retained = remainingWorkInventory ?: load(key)
        check(retained != null || !retainedRecordExists(key)) { "GITHUB_REMAINING_WORK_INVENTORY_UNREADABLE" }
        retained?.let { GitHubRemainingWork.validate(it, contract) }
        return retained
    }

    private suspend fun withRemainingWorkLocked(report: JsonObject, receipts: Map<String, JsonObject>): JsonObject {
        val contract = taskContract ?: taskJournal.read() ?: return report
        val inventory = retainedRemainingWorkLocked(contract) ?: return report
        val execution = GitHubExecutionLedger.attach(report, receipts)["execution_ledger"] as? JsonObject ?: JsonObject(emptyMap())
        val progress = GitHubRemainingWork.project(inventory, contract, report, receipts, criterionContinuityContext(receipts), now(), epoch, execution)
        return JsonObject(report + (GitHubRemainingWork.KEY to progress))
    }

    suspend fun remainingWorkProgress(): JsonObject? = mutex.withLock {
        val report = load("verification_current_" + digest(binding).take(24)) ?: JsonObject(emptyMap())
        withRemainingWorkLocked(report, records.toMap())[GitHubRemainingWork.KEY] as? JsonObject
    }

    /** The first complete intake survives refreshed inventories and process restart. */
    suspend fun issueRemediation(task: String): GitHubIssueRemediation.Context? = mutex.withLock {
        val accepted = ((taskContract ?: taskJournal.read())?.get("requested_actions") as? JsonPrimitive)?.contentOrNull ?: task
        if (!GitHubIssueRemediation.requested(accepted)) return@withLock null
        val key = "issue_cohort_" + digest(binding).take(24)
        val saved = issueCohort ?: load(key)
        val cohort = if (saved != null) {
            check(GitHubIssueRemediation.valid(saved, accepted, binding, repository)) { "GITHUB_ISSUE_COHORT_CHANGED: Retained intake does not match the accepted task." }
            saved
        } else {
            GitHubIssueRemediation.freeze(accepted, binding, repository, records.toMap())?.also { save(key, it) } ?: return@withLock null
        }
        issueCohort = cohort
        val previous = load("verification_current_" + digest(binding).take(24))
        val rows = if (previous?.get("binding") == JsonPrimitive(binding) && previous["issue_cohort"] == cohort) {
            (previous["requirements"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        } else {
            emptyList()
        }
        GitHubIssueRemediation.Context(cohort, rows)
    }

    fun semanticSteps(): JsonObject? = taskContract?.get("semantic_criteria") as? JsonObject

    suspend fun retainSemanticSteps(task: String, plan: JsonObject) = mutex.withLock {
        val current = taskContract ?: taskJournal.read() ?: return@withLock
        // Once the user resumed the accepted membership, a later interpretation
        // cannot silently replace its criterion IDs. The original criteria remain.
        if (retainedRemainingWorkLocked(current) != null) return@withLock
        val accepted = (current["requested_actions"] as? JsonPrimitive)?.contentOrNull ?: return@withLock
        if (current["binding"] != JsonPrimitive(binding) ||
            current["request_digest"] != JsonPrimitive(digest(accepted)) ||
            GitHubTaskContinuity.request(task) != GitHubTaskContinuity.request(accepted) ||
            current["semantic_criteria"] != null
        ) {
            return@withLock
        }
        val refinement = GitHubAcceptanceContract.semanticSteps(accepted, plan) ?: return@withLock
        val requirements = GitHubRequestCompletion.requirements(accepted, null, refinement)
        val updated = JsonObject(
            current + mapOf(
                "semantic_criteria" to refinement,
                "acceptance_criteria" to JsonArray(requirements.map(::JsonPrimitive)),
                "acceptance_contract" to GitHubAcceptanceContract.json(accepted, requirements)
            )
        )
        taskContract = taskJournal.retain(updated)
    }

    /** Build fallback/recovery input only from this task's authorized native contract and receipt snapshot. */
    suspend fun prepareVerificationReport(report: JsonObject, receipts: Map<String, JsonObject>): JsonObject =
        GitHubVerificationCheckpoint.prepare(report, taskContract ?: taskJournal.read(), binding, receipts)

    suspend fun acceptedTaskRequest(): String? = ((taskContract ?: taskJournal.read())?.get("requested_actions") as? JsonPrimitive)?.contentOrNull

    suspend fun effectiveIntegrationTask(task: String): String {
        val accepted = taskContract ?: taskJournal.read()
        return GitHubRepresentativeScope.effectiveTask(GitHubIntegrationTestMode.effectiveTask(task, accepted), accepted)
    }

    suspend fun acceptedPromptContract(): JsonObject? = (taskContract ?: taskJournal.read())?.let { contract ->
        val accepted = contract.filterKeys { it in setOf("source_message_id", "repository", "accepted_branch", "accepted_head_sha", "request_digest", "acceptance_criteria", "acceptance_contract", "semantic_criteria", "tool_call_limit", "effective_tool_call_limit", "tool_call_limit_source", "final_output_contract", "integration_test_mode", "integration_pagination_mode", "integration_sample_scope", GitHubVerificationExecution.POLICY) }
        val request = (contract["requested_actions"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val source = if (GitHubReviewComparison.latestPullRequested(request)) GitHubReviewComparison.taskSourceBinding(request, snapshot().first, repository = repository, binding = binding) else null
        val remaining = remainingWorkProgress()?.let(GitHubRemainingWork::preview)
        JsonObject(accepted + source?.let { mapOf("task_source_binding" to it) }.orEmpty() + remaining?.let { mapOf(GitHubRemainingWork.KEY to it) }.orEmpty())
    }

    /** Immutable accepted format plus the same current source fence used by receipt verification. */
    suspend fun acceptedFinalOutput(): JsonObject? = mutex.withLock {
        val contract = taskContract ?: taskJournal.read() ?: return@withLock null
        JsonObject(
            contract.filterKeys { it in setOf("binding", "repository", "request_digest", "final_output_contract") } +
                mapOf("current_head_sha" to (observedHead?.let(::JsonPrimitive) ?: contract["accepted_head_sha"] ?: JsonNull))
        )
    }

    /** Historical run receipts cannot move a diagnosis away from its accepted revision. */
    suspend fun acceptedHeadSha(fallback: String? = null): String? {
        val request = acceptedTaskRequest().orEmpty()
        if (GitHubReviewComparison.latestPullRequested(request)) {
            // The accepted selector precedes source resolution. Main's earlier
            // status and caller fallbacks cannot become this PR task's head.
            val source = GitHubReviewComparison.taskSourceBinding(request, snapshot().first, repository = repository, binding = binding)
            return (source?.get("head_sha") as? JsonPrimitive)?.contentOrNull
        }
        val accepted = (acceptedPromptContract()?.get("accepted_head_sha") as? JsonPrimitive)?.contentOrNull
        if (accepted != null) return accepted
        val observed = snapshot().first.values.firstOrNull {
            it["trusted"] == JsonPrimitive(true) &&
                it["success"] == JsonPrimitive(true) &&
                it["verification_eligible"] != JsonPrimitive(false) &&
                it["head_observation"] == JsonPrimitive(true) &&
                it["repository"] == JsonPrimitive(repository) &&
                it["repository_role"] == JsonPrimitive("WRITE_DESTINATION")
        }?.get("source_head_sha") as? JsonPrimitive
        return (observed?.contentOrNull ?: fallback)?.takeIf { it.matches(Regex("[a-fA-F0-9]{40}")) }
    }

    /** Report the same accepted ceiling and execution counter across process restart. */
    suspend fun stageBudget(receipts: Map<String, JsonObject>, current: Int?, fixtureCalls: Int, verificationReport: JsonObject? = null): JsonObject {
        val contract = (taskContract ?: taskJournal.read())?.takeIf { it["binding"] == JsonPrimitive(binding) && it["repository"] == JsonPrimitive(repository) }
        val retained = if (current == null) {
            val previous = load("verification_current_" + digest(binding).take(24))
            val checklist = previous?.get("test_checklist") as? JsonObject
            checklist?.get("stage_budget") as? JsonObject ?: previous?.get("stage_budget") as? JsonObject
        } else {
            null
        }
        return GitHubChecklistBudget.checkpoint(receipts, current, fixtureCalls, contract, retained, verificationReport ?: diagnostic())
    }

    private var verificationExecutionProgress: JsonObject? = null

    /** Persist optional work accounting under the same task/run ownership fence as its receipts. */
    suspend fun executionProgress(report: JsonObject?): JsonObject? = mutex.withLock {
        val contract = taskContract ?: taskJournal.read() ?: return@withLock null
        check(GitHubVerificationExecution.POLICY !in contract || GitHubVerificationExecution.policy(contract) != null) { "GITHUB_VERIFICATION_EXECUTION_POLICY_INVALID" }
        if (GitHubVerificationExecution.policy(contract) == null) return@withLock null
        val id = "execution_progress_current_" + digest(binding).take(24)
        val previous = verificationExecutionProgress ?: load(id)
        check(previous != null || !retainedRecordExists(id)) { "GITHUB_VERIFICATION_EXECUTION_UNREADABLE" }
        val progress = GitHubVerificationExecution.advance(contract, previous, records, report) ?: return@withLock null
        if (progress != previous) save(id, progress)
        verificationExecutionProgress = progress
        progress
    }

    /** One automatic attempt per frozen input/profile; an explicit retry is fenced by its user-message key. */
    suspend fun reserveFinalExplanation(inputDigest: String, expectedEpoch: Long, expectedReceiptIds: Set<String>, explicitRetryKey: String? = null): Pair<Boolean, JsonObject> = mutex.withLock {
        require(inputDigest.matches(Regex("[a-f0-9]{64}")))
        if (epoch != expectedEpoch || records.keys != expectedReceiptIds) return@withLock false to buildJsonObject { put("status", "EVIDENCE_CHANGED") }
        val receiptSet = digest(expectedReceiptIds.sorted().joinToString("\n"))
        val profile = inferenceProfile?.let { "${it.uid}|${it.compatibleType}|${it.apiUrl}|${it.model}" }.orEmpty()
        val identity = digest("$binding|$inputDigest|$epoch|$receiptSet|$profile|${authorizationDigest.orEmpty()}")
        val previous = load("final_explanation_current_" + digest(binding).take(24))
        val retry = explicitRetryKey?.takeIf(String::isNotBlank)?.let(::digest)
        if (previous?.get("identity") == JsonPrimitive(identity) && previous["binding"] == JsonPrimitive(binding)) {
            val unverified = previous["status"] == JsonPrimitive("COMPLETE") &&
                (previous["stage_budget"] as? JsonObject)?.get("required") == JsonPrimitive(true) &&
                !GitHubIntegrationParticipation.verified(previous)
            val failed = unverified || previous["status"] in setOf(JsonPrimitive("STARTED"), JsonPrimitive("INVALID_RESPONSE"), JsonPrimitive("INSUFFICIENT_BUDGET"))
            if (!failed || retry == null || previous["retry_key_sha256"] == JsonPrimitive(retry)) return@withLock false to previous
        }
        val record = buildJsonObject {
            put("schema", "github.final-explanation-checkpoint.v1")
            put("binding", binding)
            put("identity", identity)
            put("input_sha256", inputDigest)
            put("epoch", epoch)
            put("receipt_set_digest", receiptSet)
            put("status", "STARTED")
            retry?.let { put("retry_key_sha256", it) }
        }
        saveCurrent("final_explanation", record)
        true to record
    }

    /** The checkpoint contains presentation only; it never enters the receipt/acceptance store. */
    suspend fun finishFinalExplanation(reservation: JsonObject, result: JsonObject, expectedEpoch: Long, expectedReceiptIds: Set<String>): Boolean = mutex.withLock {
        if (epoch != expectedEpoch || records.keys != expectedReceiptIds) return@withLock false
        val previous = load("final_explanation_current_" + digest(binding).take(24))
        if (previous != reservation || reservation["binding"] != JsonPrimitive(binding) || reservation["status"] != JsonPrimitive("STARTED")) return@withLock false
        GitHubFinalExplanationCheckpoint.validate(
            result,
            sourceRunId,
            inferenceProfile?.uid?.let(::digest),
            inferenceProfile?.model?.let(::digest)
        )
        saveCurrent("final_explanation", JsonObject(reservation + result))
        true
    }

    /** One bounded delivery snapshot, separate from immutable operation receipts and their verdict. */
    suspend fun retainAnswerIfCurrent(
        text: String,
        verdict: JsonObject,
        expectedEpoch: Long,
        expectedReceiptIds: Set<String>
    ): Boolean = mutex.withLock {
        if (epoch != expectedEpoch || records.keys != expectedReceiptIds) return@withLock false
        require(text.isNotBlank() && text.length <= 1_048_576)
        val receiptDigest = digest(expectedReceiptIds.sorted().joinToString("\n"))
        if (!substantiveReport(verdict)) {
            val key = digest(binding).take(24)
            val prior = load("answer_current_$key")
            if (prior != null &&
                prior["binding"] == JsonPrimitive(binding) &&
                prior["epoch"] == JsonPrimitive(epoch) &&
                prior["receipt_set_digest"] == JsonPrimitive(receiptDigest) &&
                substantiveReport(prior["verdict"] as? JsonObject)
            ) {
                val retained = JsonObject(prior.filterKeys { it in setOf("binding", "epoch", "text", "text_sha256", "receipt_set_digest") })
                if (load("answer_useful_current_$key") != retained) save("answer_useful_current_$key", retained)
            }
        }
        saveCurrent(
            "answer",
            buildJsonObject {
                put("schema", "github.saved-answer.v1")
                put("binding", binding)
                put("epoch", epoch)
                put("text", text)
                put("text_sha256", digest(text))
                put("receipt_set_digest", receiptDigest)
                put("verdict", verdict)
            }
        )
        true
    }

    private fun substantiveReport(verdict: JsonObject?): Boolean = verdict != null &&
        // A receipt-only fallback is rebuilt from the current ledger. Nesting it repeats the same review.
        verdict["fallback"] != JsonPrimitive("receipt_only") &&
        verdict["progress_state"] != JsonPrimitive("BLOCKED_UNCHANGED") &&
        verdict["retained_findings_delivered"] != JsonPrimitive(true) &&
        (
            verdict["completion_verified"] == JsonPrimitive(true) ||
                verdict["answer_verified"] == JsonPrimitive(true) &&
                (verdict["evidence_receipt_ids"] as? JsonArray).orEmpty().isNotEmpty() ||
                (verdict["claims"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().any {
                    it["status"] in setOf(JsonPrimitive("VERIFIED"), JsonPrimitive("HISTORICAL"), JsonPrimitive("INFERRED"))
                }
            )

    suspend fun retainedAnswer(includeEarlierFindings: Boolean = false): Pair<String, JsonObject>? {
        val saved = load("answer_current_" + digest(binding).take(24)) ?: return null
        val text = (saved["text"] as? JsonPrimitive)?.contentOrNull ?: return null
        val verdict = saved["verdict"] as? JsonObject ?: return null
        if (saved["binding"] != JsonPrimitive(binding) ||
            text.isBlank() ||
            text.length > 1_048_576 ||
            saved["text_sha256"] != JsonPrimitive(digest(text)) ||
            saved["receipt_set_digest"] != JsonPrimitive(digest(snapshot().first.keys.sorted().joinToString("\n")))
        ) {
            return null
        }
        if (saved["epoch"] != null && saved["epoch"] != JsonPrimitive(epoch)) return null
        if (includeEarlierFindings && !substantiveReport(verdict)) {
            val prior = load("answer_useful_current_" + digest(binding).take(24))
            val earlier = (prior?.get("text") as? JsonPrimitive)?.contentOrNull
            if (!earlier.isNullOrBlank() &&
                earlier.length <= 1_048_576 &&
                prior["binding"] == saved["binding"] &&
                prior["epoch"] == JsonPrimitive(epoch) &&
                prior["receipt_set_digest"] == saved["receipt_set_digest"] &&
                prior["text_sha256"] == JsonPrimitive(digest(earlier))
            ) {
                if (verdict["retained_findings_delivered"] == JsonPrimitive(true) && verdict["retained_findings_sha256"] == prior["text_sha256"]) return text to verdict
                return "$earlier\n\n## Latest checkpoint\n\n$text" to verdict
            }
        }
        return text to verdict
    }

    /** Useful findings retain their original capture scope; a later interruption cannot erase them. */
    suspend fun retainedFindings(): String? {
        val current = retainedAnswer() ?: return null
        if (substantiveReport(current.second)) return current.first
        val prior = load("answer_useful_current_" + digest(binding).take(24)) ?: return null
        val text = (prior["text"] as? JsonPrimitive)?.contentOrNull ?: return null
        return text.takeIf {
            it.isNotBlank() &&
                it.length <= 1_048_576 &&
                prior["binding"] == JsonPrimitive(binding) &&
                prior["epoch"] == JsonPrimitive(epoch) &&
                prior["text_sha256"] == JsonPrimitive(digest(it)) &&
                prior["receipt_set_digest"] == JsonPrimitive(digest(snapshot().first.keys.sorted().joinToString("\n")))
        }
    }

    private val persistedClaimWindowIds = mutableSetOf<String>()
    private val claimWindowCache = GitHubClaimWindows.WindowCache()
    private val claimCheckpointMutex = Mutex()

    private fun claimBatchKey() = "claim_extraction_current_" + digest(binding).take(24)
    private fun draftDeliveryKey() = "draft_delivery_" + digest(binding).take(24)
    private suspend fun savedDraftDelivery() = load(draftDeliveryKey())?.takeIf { it["binding"] == JsonPrimitive(binding) }

    suspend fun hasDraftDelivery(): Boolean = savedDraftDelivery() != null

    /** The state of this exact answer. Text from the app or a cut-off reply has none. */
    suspend fun draftDelivery(draft: String): GitHubDraftDelivery.State? = GitHubDraftDelivery.state(savedDraftDelivery(), draft)

    /** Progress and verdict snapshots replace each other, so the delivery of an answer has its own record. */
    suspend fun retainDraftDelivery(draft: String, state: GitHubDraftDelivery.State) = save(draftDeliveryKey(), GitHubDraftDelivery.record(binding, draft, state))

    suspend fun retainedClaimExtraction(context: String? = null, requireCurrentTask: Boolean = false): JsonObject? {
        val contract = if (requireCurrentTask) taskContract ?: taskJournal.read() else null
        val saved = load(claimBatchKey())?.takeIf { saved ->
            saved["binding"] == JsonPrimitive(binding) &&
                (context == null || saved["context"] == JsonPrimitive(context)) &&
                saved["authorization"] == (authorizationDigest?.let(::JsonPrimitive) ?: JsonNull) &&
                (
                    !requireCurrentTask ||
                        contract != null &&
                        saved["claim_scope_version"] == JsonPrimitive(1) &&
                        saved["accepted_request_digest"] == contract["request_digest"] &&
                        saved["semantic_criteria_digest"] == JsonPrimitive(digest((contract["semantic_criteria"] ?: JsonNull).toString())) &&
                        saved["evidence_epoch"] == JsonPrimitive(epoch)
                    )
        } ?: return null
        return GitHubClaimWindows.restore(saved, load)
    }

    suspend fun retainClaimBatches(
        context: String,
        plan: String,
        draft: String,
        batches: List<JsonObject?>,
        requirementIds: List<Set<String>>,
        pending: Boolean,
        singleClaimBatch: Int? = null,
        batchRepairs: List<JsonObject?> = List(batches.size) { null },
        recoveryObservations: JsonArray = JsonArray(emptyList())
    ) {
        require(singleClaimBatch == null || pending && singleClaimBatch in 1..batches.size && batches[singleClaimBatch - 1] == null)
        require(batches.size == requirementIds.size)
        require(batchRepairs.size == batches.size && batchRepairs.indices.all { batches[it] == null || batchRepairs[it] == null })
        require(draft.length <= 1_048_576) { "Claim extraction draft exceeds the accepted session bound" }
        val accepted = taskContract ?: taskJournal.read()
        val metadata = buildJsonObject {
            put("binding", binding)
            put("claim_scope_version", 1)
            put("accepted_request_digest", accepted?.get("request_digest") ?: JsonNull)
            put("semantic_criteria_digest", digest((accepted?.get("semantic_criteria") ?: JsonNull).toString()))
            put("evidence_epoch", epoch)
            put("context", context)
            put("plan", plan)
            put("authorization", authorizationDigest)
            put("pending", pending)
            put("draft", draft)
            singleClaimBatch?.let { put("single_claim_batch", it) }
            if (batchRepairs.any { it != null }) put("batch_repairs", JsonArray(batchRepairs.map { it ?: JsonNull }))
            if (pending && recoveryObservations.isNotEmpty()) put("recovery_observations", recoveryObservations)
        }
        claimCheckpointMutex.withLock {
            val manifest = GitHubClaimWindows.retain(metadata, batches, requirementIds, claimWindowCache) { id, window ->
                if (id !in persistedClaimWindowIds) {
                    save(id, window)
                    persistedClaimWindowIds += id
                }
            }
            save(claimBatchKey(), manifest)
        }
    }

    suspend fun retainPolicy(revision: String, tools: List<dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition>) {
        val policy = buildJsonObject {
            put("schema", "github.policy-snapshot.v1")
            put("binding", binding)
            put("authorization_revision", revision)
            put(
                "catalog",
                kotlinx.serialization.json.JsonArray(
                    tools.filter { it.modelVisible }.sortedBy { it.name }.map { tool ->
                        buildJsonObject {
                            put("name", tool.name)
                            put("contract_digest", dev.chungjungsoo.gptmobile.data.agent.ToolContractFingerprint.definition(tool))
                            put("contract_digest_kind", "SEMANTIC_SCHEMA_V1")
                        }
                    }
                )
            )
            put("redaction", "Names and contract digests only; no credentials, provider destinations, prompts or argument values")
        }
        save("policy_" + digest(policy.toString()).take(24), policy)
    }

    /** Fresh preflight/receipt inputs bind reuse; a cached display projection grants no execution authority. */
    suspend fun checklist(task: String, receipts: Map<String, JsonObject>, tools: List<AgentToolDefinition>, remainingToolCalls: Int?, fixturePreflight: JsonObject?, budget: JsonObject?, acceptedContract: JsonObject? = null, executionPlan: JsonObject? = null): JsonObject {
        val accepted = acceptedContract ?: taskContract
        val key = buildJsonObject {
            put("request_sha256", digest(task))
            put("receipts_sha256", GitHubReceiptLedger.digest(receipts))
            put("authorization_sha256", authorizationDigest)
            put("runtime", runtimeIdentity())
            put("tools", JsonArray(tools.map { JsonPrimitive(dev.chungjungsoo.gptmobile.data.agent.ToolContractFingerprint.definition(it)) }))
            put("remaining_tool_calls", remainingToolCalls)
            put("fixture_preflight", fixturePreflight ?: JsonNull)
            put("budget", budget ?: JsonNull)
            put("accepted_contract", accepted ?: JsonNull)
        }
        var cacheHit = false
        return evidencePhases.measure(GitHubEvidencePhase.Kind.CHECKLIST_EVALUATION, observedCacheHit = { cacheHit }) {
            val (value, reused) = checklistCache.resolve(key) {
                GitHubTestChecklist.checkpoint(task, receipts, tools, remainingToolCalls, fixturePreflight, budget, accepted)
            }
            cacheHit = reused
            // The plan is a separate field of the same evaluation. One round saves its progress
            // without a plan and its checkpoint with a plan, and evaluates the matrix once.
            GitHubChecklistSchedule.current(executionPlan, receipts)?.let { JsonObject(value + ("execution_plan" to it)) } ?: value
        }
    }

    /** Restore only original local proof requested by the bound current report; never dispatch a read. */
    suspend fun recoverMissingProof(report: JsonObject?): Int = mutex.withLock {
        if (attemptedRetainedProof.size >= 64) return@withLock 0
        val head = observedHead ?: return@withLock 0
        val savedReport = latestVerdict() ?: load("verification_current_" + digest(binding).take(24))
        val accepted = taskContract ?: taskJournal.read()
        val bound = GitHubRetainedProofRecovery.boundReport(report, savedReport, accepted, binding, repository, head) ?: return@withLock 0
        val known = retainedIds().take(retentionLimitRecords).toSet()
        val ids = GitHubRetainedProofRecovery.ids(bound, binding, repository, head, known)
        var recovered = 0
        for (id in ids) {
            if (attemptedRetainedProof.size >= 64 || !attemptedRetainedProof.add(id)) continue
            val saved = load(id) ?: continue
            val original = restoredOriginal(id, saved) ?: continue
            if (!GitHubRetainedProofRecovery.matches(original, id, binding, repository, head)) continue
            val current = revalidate(original)
            if (!GitHubRetainedProofRecovery.matches(current, id, binding, repository, head)) continue
            if (records[id] == current) continue
            // This replaces only the in-memory review projection with authenticated exact source.
            // Immutable receipt storage, permissions and accepted task limits remain authoritative.
            val restoredBytes = current.toString().encodeToByteArray().size
            val priorBytes = records[id]?.toString()?.encodeToByteArray()?.size ?: 0
            if (bytes - priorBytes + restoredBytes > retentionLimitBytes || id !in records && records.size >= retentionLimitRecords) continue
            records[id] = current
            bytes += restoredBytes - priorBytes
            // Receipt ledger revision/digest changes, while the repository mutation epoch stays fixed.
            recovered++
        }
        recovered
    }

    suspend fun retainProgress(task: String, tools: List<dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition>, failureCode: String? = null, failure: ProviderEvent.Failed? = null, remainingToolCalls: Int? = null) {
        val (receipts, progressEpoch) = snapshot()
        val issueWork = issueRemediation(task)
        val fixturePreflight = if (GitHubTestChecklist.integration(task)) fixtureApprovalPreflight() else null
        val budget = stageBudget(receipts, remainingToolCalls, GitHubSelfTestFixtures.minimumCalls(tools))
        val checkpoint = checklist(task, receipts, tools, remainingToolCalls, fixturePreflight, budget)
        val retention = retentionStatus()
        val previous = diagnostic() ?: load("verification_current_" + digest(binding).take(24))
        val planId = "verification_plan_" + digest("$binding|$task").take(24)
        if (previous == null && load(planId) == null) {
            save(
                planId,
                buildJsonObject {
                    put("binding", binding)
                    put("task_state", GitHubTaskLifecycle.State.PLANNED.name)
                    put("request_digest", digest(task))
                    put("completion_verified", false)
                    put("response_prepared", false)
                    put("response_delivered", false)
                    put("observed_at_ms", now())
                }
            )
        }
        val publishedProgressDigest = publishedChecklistDigest(previous)
        val criterionContracts = GitHubAcceptanceContract.criteria(task, GitHubRequestCompletion.requirements(task, issueWork, semanticSteps())).associateBy { it.id }
        val requirements = if (GitHubTestChecklist.integration(task)) {
            // This checkpoint evaluated the same immutable receipt snapshot,
            // tools and preflight. Reuse its requirements within this progress
            // update instead of rebuilding the capability matrix a second time.
            checkpoint.getValue("requirements") as JsonArray
        } else {
            JsonArray(
                GitHubRequestCompletion.requirements(task, issueWork, semanticSteps()).map { requirement ->
                    if (requirement == GitHubIssueRemediation.INVENTORY_REQUIREMENT && GitHubIssueRemediation.requested(task)) {
                        return@map GitHubIssueRemediation.inventory(issueWork)
                    }
                    GitHubIssueRemediation.group(requirement, issueWork)?.let { group ->
                        return@map GitHubIssueRemediation.assess(group, requireNotNull(issueWork), null, emptySet(), false, receipts, now())
                    }
                    buildJsonObject {
                        put("id", GitHubRequestCompletion.id(requirement))
                        put("requirement", requirement)
                        criterionContracts[GitHubRequestCompletion.id(requirement)]?.let { put("criterion_contract", it.json()) }
                        // An interruption belongs to the run. Only scoped proof or a prerequisite
                        // can establish that an individual criterion was attempted or blocked.
                        put("status", "UNTESTED")
                        put("acceptance_state", "NOT_TESTED")
                        put("acceptance", "Acceptance verification remains pending. Completed API calls alone do not establish this requirement.")
                    }
                }
            )
        }
        val progress = GitHubAcceptanceLedger.attach(
            buildJsonObject {
                put("schema", "github.verification.v1")
                put("binding", binding)
                put("phase", if (failureCode == null) "IN_PROGRESS" else "INTERRUPTED")
                put("request_digest", digest(task))
                put("observed_at_ms", now())
                publishedProgressDigest?.let { put("last_published_checklist_progress_digest", it) }
                put("completion_verified", false)
                retention.forEach { (key, value) -> put(key, value) }
                put("response_prepared", false)
                put("response_delivered", false)
                put("task_outcome", if (failure?.taskOutcome == "BLOCKED") "BLOCKED" else "PARTIAL")
                put("task_state", GitHubTaskLifecycle.progress(failure ?: failureCode?.let { ProviderEvent.Failed(it, errorCode = it) }, receipts.size).name)
                failure?.let { GitHubTaskLifecycle.failureMetadata(it).forEach { (key, value) -> put(key, value) } }
                failureCode?.let { put("failure_code", it) }
                issueWork?.let { put("issue_cohort", it.cohort) }
                put("requirements", requirements)
                put("remaining_requirements", JsonArray(requirements.filter { (it as JsonObject)["acceptance_state"] != JsonPrimitive("PASS") }))
                put("test_checklist", checkpoint)
                put("evidence_count", receipts.size)
                if (retention["evidence_retention_complete"] == JsonPrimitive(true)) GitHubTestChecklist.sourceReadRecovery(tools, receipts)?.let { put("source_read_recovery", it) }
            },
            receipts
        )
        // The existing latest-verification query can recover this status even if
        // the process dies before a final response or a final verifier exists.
        val qualificationContext = criterionContinuityContext(receipts)
        val observedAt = now()
        val evaluated = evidencePhases.measure(GitHubEvidencePhase.Kind.QUALIFICATION) {
            val continued = GitHubCriterionContinuity.preserve(previous, progress, receipts, qualificationContext, observedAt, progressEpoch)
            if (GitHubTestChecklist.integration(task)) continued else GitHubCriterionIncremental.evaluate(task, continued, criterionContracts.values.toList(), receipts, qualificationContext, observedAt, progressEpoch)
        }
        val prepared = GitHubVerificationCheckpoint.prepare(evaluated, taskContract ?: taskJournal.read(), binding, receipts)
        val qualified = GitHubCriterionContinuity.record(prepared, receipts, qualificationContext, observedAt, progressEpoch)
        val indexed = evidencePhases.measure(GitHubEvidencePhase.Kind.LEDGER_PROJECTION) { GitHubAcceptanceLedger.attach(qualified, receipts) }
        val durable = withNextAction(GitHubExecutionLedger.attach(indexed, receipts))
        val cause = GitHubCausalFailure.capture(durable)
        mutex.withLock {
            // A late receipt or mutation cannot be replaced by a progress view of an older epoch.
            if (epoch != progressEpoch || records.snapshot().digest != GitHubReceiptLedger.digest(receipts)) return@withLock
            saveCurrent("verification", withRemainingWorkLocked(JsonObject(durable + listOfNotNull(cause?.let { GitHubCausalFailure.KEY to it })), receipts))
        }
    }

    suspend fun retainChecklist(value: JsonObject) {
        val receipts = snapshot().first
        val checkpoint = withNextAction(GitHubExecutionLedger.attach(GitHubAcceptanceLedger.attach(JsonObject(value + retentionStatus()), receipts), receipts))
        saveCurrent("checklist", JsonObject(checkpoint + ("binding" to JsonPrimitive(binding))))
    }

    suspend fun retainVerdict(value: JsonObject): JsonObject = mutex.withLock {
        retainVerdictLocked(value)
    }

    /**
     * A completion verdict is valid only for the exact receipt epoch that was
     * rendered. The mutex makes this check and current-verdict persistence one
     * operation, so a late child receipt cannot land between them.
     */
    suspend fun retainVerdictIfCurrent(value: JsonObject, expectedEpoch: Long, expectedReceiptIds: Set<String>): JsonObject? = mutex.withLock {
        if (epoch != expectedEpoch || records.keys != expectedReceiptIds) return@withLock null
        retainVerdictLocked(value)
    }

    private suspend fun retainVerdictLocked(value: JsonObject): JsonObject {
        val retention = retentionStatusLocked()
        val limitation = if (retention["evidence_retention_complete"] == JsonPrimitive(false)) {
            buildJsonObject {
                put("completion_verified", false)
                put("partial", true)
                put("resume_required", true)
                put("task_outcome", if (value["task_outcome"] in setOf(JsonPrimitive("BLOCKED"), JsonPrimitive("CONFIGURATION_INVALIDATED"))) value.getValue("task_outcome") else JsonPrimitive("PARTIAL"))
            }
        } else {
            JsonObject(emptyMap())
        }
        val receipts = records.toMap()
        val provenance = sourceRunId?.let { currentRun ->
            val observations = receipts.values.filter { it["trusted"] == JsonPrimitive(true) && it["verification_eligible"] != JsonPrimitive(false) }
            val current = observations.filter { it["source_run_id"] == JsonPrimitive(currentRun) }
            val reused = observations.filterNot { it["source_run_id"] == JsonPrimitive(currentRun) }
            buildJsonObject {
                put("run_id", currentRun)
                put("current_run_receipts", current.size)
                put(
                    "current_run_live_operations",
                    current.count { receipt ->
                        val transport = receipt["execution"] as? JsonObject
                        listOf("read_requests", "mutation_requests").any { ((transport?.get(it) as? JsonPrimitive)?.longOrNull ?: 0L) > 0 }
                    }
                )
                put("reused_receipts", reused.size)
                put("unattributed_reused_receipts", reused.count { it["source_run_id"] == null })
                val sources = reused.mapNotNull { (it["source_run_id"] as? JsonPrimitive)?.contentOrNull }.distinct()
                put("source_run_count", sources.size)
                put("source_run_ids", kotlinx.serialization.json.JsonArray(sources.take(16).map(::JsonPrimitive)))
            }
        }
        val prepared = GitHubVerificationCheckpoint.prepare(value, taskContract ?: taskJournal.read(), binding, receipts)
        val qualified = GitHubCriterionContinuity.record(prepared, receipts, criterionContinuityContext(receipts), now(), epoch)
        val retained = GitHubAcceptanceLedger.attach(JsonObject(qualified + retention + limitation + listOfNotNull(provenance?.let { "verdict_evidence_provenance" to it })), receipts)
        val checklistComplete = (retained["acceptance_ledger"] as? JsonObject)?.get("completion_verified") == JsonPrimitive(true)
        val checked = if (retained["task_outcome"] == JsonPrimitive("COMPLETED") && !checklistComplete) {
            JsonObject(
                retained + buildJsonObject {
                    put("task_outcome", "PARTIAL")
                    put("completion_verified", false)
                    put("partial", true)
                    put("resume_required", true)
                    if (retained["verification_failure"] == null) put("verification_failure", "GITHUB_ACCEPTANCE_CHECKLIST_REQUIRED")
                }
            )
        } else {
            retained
        }
        val execution = withNextAction(GitHubExecutionLedger.attach(checked, receipts))
        val checkpoint = JsonObject(execution + ("task_state" to JsonPrimitive(GitHubTaskLifecycle.terminal(execution).name)))
        val sourceRecovery = if (retention["evidence_retention_complete"] == JsonPrimitive(true)) {
            val tools = currentToolContracts.map { (name, schema) -> dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition(name, "", schema) }
            GitHubTestChecklist.sourceReadRecovery(tools, receipts)
        } else {
            null
        }
        val durable = JsonObject(
            checkpoint.filterKeys { it != "source_read_recovery" } + buildJsonObject {
                put("binding", binding)
                sourceRecovery?.let { put("source_read_recovery", it) }
            }
        )
        val cause = GitHubCausalFailure.capture(durable)
        val explained = withRemainingWorkLocked(JsonObject(durable + (GitHubAcceptanceExplanation.KEY to GitHubAcceptanceExplanation.record(durable, taskContract ?: taskJournal.read())) + listOfNotNull(cause?.let { GitHubCausalFailure.KEY to it })), receipts)
        saveCurrent("verification", explained)
        if (sourceRunId != null && explained["task_outcome"] in setOf(JsonPrimitive("BLOCKED"), JsonPrimitive("PARTIAL"), JsonPrimitive("INTERRUPTED"), JsonPrimitive("FAILED"))) {
            save(GitHubRunIncident.key(sourceRunId), GitHubRunIncident.project(sourceRunId, now(), receipts.values, explained))
        }
        if ((explained["stop_reason"] as? JsonObject)?.get("code") == JsonPrimitive("ACCEPTED_TASK_DEADLINE_REACHED")) {
            val contract = taskContract ?: taskJournal.read()
            if (contract != null) {
                val id = GitHubExecutionLimits.expiredCheckpointKey(contract, deadlineGrant)
                if (load(id) == null) {
                    val count = GitHubWorkMeasurement.from(explained)
                    save(
                        id,
                        buildJsonObject {
                            put("schema", "github.expired-progress.v1")
                            put("binding", binding)
                            contract["request_digest"]?.let { put("request_digest", it) }
                            if (count.assessed) {
                                put("verified", count.passing)
                                put("required", count.required)
                            }
                        }
                    )
                }
            }
        }
        // A terminal page can land after the last planning checkpoint. Mirror the
        // receipt-fenced final cursor so reopening the checklist uses that same page.
        val finalChecklist = explained["test_checklist"] as? JsonObject
        if (finalChecklist != null && (explained["stop_reason"] as? JsonObject)?.get("code") == JsonPrimitive("ACCEPTED_TASK_DEADLINE_REACHED")) {
            val terminalFields = explained.filterKeys { it in setOf("binding", "stop_reason", "effective_recovery", "execution_ledger", "task_recovery_checkpoint", "next_action", "next_action_decision", "evidence_retention_complete") }
            saveCurrent("checklist", JsonObject(finalChecklist + terminalFields))
        }
        return explained
    }

    /** Derive a fresh non-authorizing decision for this protected snapshot and its current permitted routes. */
    internal fun withNextAction(report: JsonObject): JsonObject {
        val prior = report - "next_action_decision"
        if (nextActionMode == GitHubNextActionMode.LEGACY || chooseNextAction == null) return if (prior.size == report.size) report else JsonObject(prior)
        val decision = chooseNextAction.invoke(report)
        val legacy = if (nextActionMode == GitHubNextActionMode.SHADOW) dev.chungjungsoo.gptmobile.data.agent.GitHubRequirementToolFocus.next(report) else null
        return JsonObject(prior + ("next_action_decision" to decision.snapshot(nextActionMode, legacy)))
    }

    /** Qualification binds the active route, authority and exact accepted source, not its display label. */
    private suspend fun criterionContinuityContext(receipts: Map<String, JsonObject>): JsonObject {
        val accepted = taskContract ?: taskJournal.read()
        val request = (accepted?.get("requested_actions") as? JsonPrimitive)?.contentOrNull.orEmpty()
        val selected = if (GitHubReviewComparison.latestPullRequested(request)) {
            GitHubReviewComparison.taskSourceBinding(request, receipts, repository = repository, binding = binding)
        } else {
            null
        }
        return buildJsonObject {
            put("binding", binding)
            put("repository", repository)
            put("branch", branch)
            put("authorization_sha256", authorizationDigest)
            put("runtime", runtimeIdentity())
            put("tool_contracts", JsonObject(currentToolContracts))
            put("provider_route_sha256", inferenceProfile?.let { dev.chungjungsoo.gptmobile.data.context.CapturedProviderAuthority.routeRevision(it) })
            accepted?.get("accepted_head_sha")?.let { put("accepted_head_sha", it) }
            observedHead?.let { put("observed_head_sha", it) }
            if (GitHubReviewComparison.latestPullRequested(request)) {
                put("latest_pull_source", selected?.let { JsonObject(it.filterKeys { key -> key in setOf("selector", "repository", "binding", "request_digest", "pull_number", "branch", "head_sha", "base_sha") }) } ?: JsonNull)
            }
        }
    }

    /** Full projections replace only their task-current slot; immutable operation evidence is never rewritten. */
    private suspend fun saveCurrent(kind: String, snapshot: JsonObject) {
        val id = "${kind}_current_" + digest(binding).take(24)
        val previous = evidencePhases.measure(GitHubEvidencePhase.Kind.PROTECTED_LOAD) { load(id) }
        val value = if (kind == "verification") {
            val contract = taskContract ?: taskJournal.read()
            val request = (contract?.get("requested_actions") as? JsonPrimitive)?.contentOrNull.orEmpty()
            val taskSource = if (GitHubReviewComparison.latestPullRequested(request)) GitHubReviewComparison.taskSourceBinding(request, records, repository = repository, binding = binding) else null
            val plan = GitHubVerificationExecution.plan(contract, snapshot)
            JsonObject(
                snapshot.filterKeys { it !in setOf("task_target", "next_requirement", GitHubVerificationExecution.PLAN, GitHubVerificationExecution.PROGRESS) } + mapOf(
                    "work_measurement" to GitHubWorkMeasurement.from(snapshot).json(),
                    "interaction_measurement" to GitHubInteractionMeasurement.project(snapshot, records, contract, previous?.get("interaction_measurement") as? JsonObject, now()),
                    GitHubDiagnosisLedger.KEY to GitHubDiagnosisLedger.project(snapshot, records, contract, previous?.get(GitHubDiagnosisLedger.KEY) as? JsonObject, now()),
                    GitHubAcceptanceExplanation.KEY to GitHubAcceptanceExplanation.record(snapshot, contract)
                ) +
                    GitHubTaskTarget.project(contract, taskSource)?.let { mapOf("task_target" to it) }.orEmpty() +
                    plan?.let { mapOf(GitHubVerificationExecution.PLAN to it) }.orEmpty() +
                    GitHubVerificationExecution.nextRequirement(snapshot, plan)?.let { mapOf("next_requirement" to it) }.orEmpty() +
                    verificationExecutionProgress?.let { mapOf(GitHubVerificationExecution.PROGRESS to GitHubVerificationExecution.preview(it)) }.orEmpty()
            )
        } else {
            snapshot
        }
        fun comparisonContent(snapshot: JsonObject): JsonObject {
            val fields = snapshot.filterKeys { it != "observed_at_ms" }
            val observed = snapshot["observed_at_ms"]
            val recovery = snapshot["task_recovery_checkpoint"] as? JsonObject
            // GitHubEffectiveRecovery.attach copies this exact enclosing observation time.
            return if (observed != null && recovery?.get("schema") == JsonPrimitive("github.task-recovery-checkpoint.v1") && recovery["observed_at_ms"] == observed) {
                JsonObject(fields + ("task_recovery_checkpoint" to JsonObject(recovery.filterKeys { it != "observed_at_ms" })))
            } else {
                JsonObject(fields)
            }
        }
        if (previous != null && comparisonContent(previous) == comparisonContent(value)) return
        fun summary(snapshot: JsonObject): JsonObject = buildJsonObject {
            put("schema", "github.verification-event.v1")
            put("binding", binding)
            put("snapshot_id", id)
            listOf("phase", "task_state", "task_outcome", "failure_code", "verification_failure", "completion_verified", "response_prepared", "response_delivered", "progress_state").forEach { field -> snapshot[field]?.let { put(field, it) } }
            (snapshot["stop_reason"] as? JsonObject)?.get("code")?.let { put("stop_code", it) }
            if (kind == "verification") OutputContinuationDiagnosis.project(snapshot)?.forEach { (key, observed) -> put(key, observed) }
            val requirements = (snapshot["requirements"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            put("requirements", JsonArray(requirements.take(64).map { row -> JsonObject(row.filterKeys { it in setOf("id", "status", "acceptance_state") }) }))
            ((snapshot["acceptance_ledger"] as? JsonObject)?.get("diagnostic_projection") as? JsonObject)?.takeIf(GitHubAcceptanceDiagnostics::valid)?.let { projection ->
                val states = JsonArray((projection["criteria"] as JsonArray).filterIsInstance<JsonObject>().map { row -> JsonObject(row.filterKeys { it in setOf("id_sha256", "state", "blocker", "next_action") }) })
                put("acceptance_states_sha256", digest(states.toString()))
                put("criterion_count", projection.getValue("criterion_count"))
                put("criteria_omitted", projection.getValue("omitted_count"))
                put(
                    "acceptance_criteria",
                    JsonArray(
                        (projection["criteria"] as JsonArray).filterIsInstance<JsonObject>().filter { it["kind"] == JsonPrimitive("REQUIREMENT") }.map { row ->
                            JsonObject(row.filterKeys { it in setOf("ordinal", "id_sha256", "category", "label", "operation", "state", "blocker", "next_action") })
                        }
                    )
                )
            }
            val checklist = (snapshot["test_checklist"] as? JsonObject) ?: snapshot
            val capabilities = (checklist["capabilities"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            put("capability_states", buildJsonObject { capabilities.groupingBy { (it["status"] as? JsonPrimitive)?.content.orEmpty() }.eachCount().toSortedMap().forEach { (state, count) -> put(state, count) } })
            put("capability_states_sha256", digest(JsonArray(capabilities.map { row -> JsonObject(row.filterKeys { it in setOf("id", "status", "acceptance_state", "blocker_code") }) }).toString()))
            (checklist["authorized_catalog"] as? JsonObject)?.get("inventory_version")?.let { put("inventory_version", it) }
        }
        val event = summary(value)
        evidencePhases.measure(GitHubEvidencePhase.Kind.CHECKPOINT_PERSISTENCE) { save(id, value) }
        if (kind == "verification") {
            // This exact-epoch checkpoint is already committed. Observation failures
            // cannot roll it back, create acceptance evidence or alter its state.
            GitHubCriterionTelemetry.transitions(previous, value, records).forEach { observation ->
                try {
                    observeCriterion(observation)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // The journal reports its own capture gaps; task execution is independent.
                }
            }
        }
        if (previous == null || summary(previous) != event) {
            val observed = now()
            val delta = JsonObject(
                event + buildJsonObject {
                    put("observed_at_ms", observed)
                    put("snapshot_sha256", digest(value.toString()))
                    value["evidence_count"]?.let { put("evidence_count", it) }
                }
            )
            save("verification_event_" + digest("$binding|$kind|$delta").take(24), delta)
        }
    }

    companion object {
        private const val SIMPLE_RECEIPT_MAX_BYTES = 1_400_000
        private const val ORIGINAL_RECEIPT_MAX_BYTES = 8 * 1024 * 1024
        private const val ORIGINAL_CHUNK_MAX_CHARACTERS = 192 * 1024

        fun currentSnapshot(id: String): Boolean = id.matches(Regex("(?:verification|incident|deadline_progress|checklist|answer|answer_useful|claim_extraction|final_explanation|fixture_classification|task_refinement|execution_progress)_current_[a-f0-9]{24}"))

        /** Preparing a verdict does not prove that its visible delivery completed. */
        fun publishedChecklistDigest(checkpoint: JsonObject?): JsonPrimitive? =
            (
                checkpoint?.get("checklist_progress_digest").takeIf { checkpoint?.get("response_delivered") == JsonPrimitive(true) }
                    ?: checkpoint?.get("last_published_checklist_progress_digest")
                ) as? JsonPrimitive

        fun digest(value: String) = ReplayUtf8.observe(value).sha256
    }
}
