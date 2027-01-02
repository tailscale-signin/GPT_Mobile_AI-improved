package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.GitHubLookupRoute
import dev.chungjungsoo.gptmobile.data.github.GitHubNextActionMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Selects fitting GitHub schemas per round while preserving the authorized discovery inventory. */
class ProgressiveToolCatalog(
    definitions: List<AgentToolDefinition>,
    task: String,
    initialNames: Set<String>? = null,
    private val acquireCold: (suspend (String, List<String>) -> List<AgentToolDefinition>)? = null,
    private val acquisitionState: (() -> ToolCatalogAcquisition)? = null,
    val githubMode: Boolean = false,
    // The selected provider's admitted context, not the user's preferred maximum.
    // Null retains the existing window for callers without route-capacity evidence.
    private var contextCeilingTokens: Int? = null,
    private val reliability: Map<String, Int> = emptyMap(),
    internal val onExecution: (suspend (String, AgentToolResult) -> Unit)? = null,
    private val proactiveSelection: Boolean = true,
    private val adaptiveContext: Boolean = true,
    private val historicalFailureGuidance: Map<String, List<JsonObject>> = emptyMap(),
    internal val onInvocation: (suspend (String, JsonObject, AgentToolResult) -> Unit)? = null,
    // A reply such as "display it" asks for photos only as part of its conversation, which this task text lacks.
    private val wantsPhotos: Boolean = dev.chungjungsoo.gptmobile.data.photos.PhotoIntent.of(task) != dev.chungjungsoo.gptmobile.data.photos.PhotoIntent.NONE
) : AgentTool {
    // Local schema selection is not an external evidence operation. Cold acquisitions
    // retain their own wrapped child admission rather than charging this facade too.
    override val coordinatesChildWork = true
    private var advanced = advancedTask(task)
    private val integrationPreset = task.lineSequence().any { it.trim() == "[github-workflow-preset:test_integration]" }
    internal val scopedGitHubStatus = githubMode && !integrationPreset && dev.chungjungsoo.gptmobile.data.github.GitHubStatusRequest.matches(task)
    private val lookup = if (githubMode && !integrationPreset) GitHubLookupRoute.from(task) else null
    private val scopedRead = scopedGitHubStatus || lookup != null
    private val ciDiagnosis = githubMode && dev.chungjungsoo.gptmobile.data.github.GitHubCiObservationReport.matches(task)
    private val requestIntent = IntelligenceIntent.from(task, selectedRepository = githubMode)
    private val githubUpfront = githubMode && requestIntent.repository && !scopedRead || integrationPreset
    private val conversational = !githubUpfront && CurrentRequestContract.from(task).conversational
    private val toolAllowance get() = if (advanced) MAX_TOOLS else INITIAL_TOOLS
    private val schemaAllowance get() = minOf(
        if (advanced) MAX_SCHEMA_TOKEN_ALLOWANCE else SCHEMA_TOKEN_ALLOWANCE,
        contextSchemaAllowance(contextCeilingTokens)
    )
    private val objectiveRanking = ObjectiveToolRanking(task)
    private val taskText = task
    private val codeResearch = githubMode && dev.chungjungsoo.gptmobile.data.github.GitHubCodeResearch.matches(task)
    private val taskFeatureSelection = ReviewedFeatureSelection(task)
    private val namedProducts = if (githubMode) IndexedFeatureToolSelection(task) else null
    private val candidates = definitions.filter { it.modelVisible }.associateBy { it.name }.toMutableMap()
    private var visibilityRevision = 0L

    // The runner can add or omit our own discovery endpoint on each round.
    // Only the visibility of actual tools changes the cold inventory.
    private var liveVisibleNames: Set<String> = candidates.keys - NAME
        set(value) {
            if (field != value) visibilityRevision++
            field = value
        }
    private var stableNames = emptySet<String>()
    private var hardSchemaRoom: Long? = null
    private val historicalFailureContracts = candidates.mapValues { contractFingerprint(it.value) }
    private fun failureGuidance(tool: AgentToolDefinition): JsonArray? {
        if (historicalFailureContracts[tool.name] != contractFingerprint(tool)) return null
        val now = System.currentTimeMillis()
        val rows = historicalFailureGuidance[tool.name].orEmpty().filter { row ->
            val observed = (row["observed_at"] as? JsonPrimitive)?.content?.toLongOrNull()
            val expires = (row["expires_at"] as? JsonPrimitive)?.content?.toLongOrNull()
            row["schema"] == JsonPrimitive("profile.tool-failure-knowledge.v1") && observed != null && expires != null && now >= observed && now < expires
        }.take(3)
        return rows.takeIf { it.isNotEmpty() }?.let(::JsonArray)
    }
    private val schemaProjections = ToolSchemaProjectionCache()
    private val actionSelections = mutableMapOf<String, Pair<String, String>>()

    // Per-session, per-authorized-contract schema proof. It contains no execution
    // evidence or permission grant and is invalidated by live admission changes.
    private val acquiredActions = linkedSetOf<ActionContract>()

    // Catalog construction must not query unrelated connection readiness.
    private var acquiredActionsEpoch: String? = null
    private val requirementActions = mutableMapOf<String, Pair<String, String>>()
    private val explicitSelections = linkedSetOf<String>()
    private data class PendingDiscovery(val name: String, val contract: String, val action: String?)

    // At most one discovery request is pending. A local saved-query batch
    // tracks each admitted contract separately until it returns a receipt.
    private var pendingDiscovery = emptyList<PendingDiscovery>()
    private var stagedRequiredOperations = emptyList<String>()
    private val completedStagedContracts = mutableMapOf<String, String>()
    private var candidateRevision = 0L
    private var requirementFocusKey: Triple<GitHubRequirementToolFocus.Focus, Long, GitHubNextActionMode>? = null
    private var requirementFocusNames = emptyList<String>()
    private var requirementOfferNames: Set<String>? = null
    private var verifiedOutputPending = false
    private var reconciliationOnly = false
    private var completionCheckpointKey: String? = null
    private var invalidatedCompletionKey: String? = null
    private var lastAdmittedContracts = emptyMap<String, AgentToolDefinition>()

    private fun invalidateRequirementProjection(): Boolean {
        val changed = verifiedOutputPending || requirementFocusKey != null || requirementOfferNames != null
        if (verifiedOutputPending) invalidatedCompletionKey = completionCheckpointKey
        verifiedOutputPending = false
        reconciliationOnly = false
        requirementActions.clear()
        requirementFocusNames = emptyList()
        requirementOfferNames = null
        requirementFocusKey = null
        return changed
    }

    @Volatile private var conciseReadSchemas = false

    fun useConciseReadSchemas() {
        conciseReadSchemas = true
    }

    private fun presented(tool: AgentToolDefinition): AgentToolDefinition {
        val selected = actionSelections[tool.name] ?: requirementActions[tool.name] ?: run {
            val source = if (tool.name in explicitSelections) tool else GitHubActionSchema.initialRead(tool)
            return if (conciseReadSchemas) schemaProjections.project(source, concise = true) ?: source else source
        }
        if (selected.first != contractFingerprint(tool)) return tool
        return schemaProjections.project(tool, selected.second) ?: tool
    }
    private fun advertisedNames(): Set<String> = if (stableNames.isEmpty()) {
        active.intersect(liveVisibleNames)
    } else {
        stableNames + active.filter { name -> name in liveVisibleNames && candidates[name]?.let(::isGitHubTool) != true }
    }

    private fun stableContract(tool: AgentToolDefinition): AgentToolDefinition {
        val action = actionSelections[tool.name]?.second ?: return tool
        val graph = tool.name.substringBefore("__") == "repository_graph"
        return if (graph || action == GitHubSavedQuerySelection.ACTION) presented(tool) else tool
    }

    private fun advertised(tool: AgentToolDefinition): AgentToolDefinition =
        if (tool.name in stableNames && isGitHubTool(tool)) stableContract(tool) else presented(tool)

    private fun presentedSchemas(): Map<String, String> = advertisedNames().mapNotNull(candidates::get)
        .associate { it.name to ToolContractFingerprint.schema(advertised(it).inputSchema) }
    private data class ExecutionBinding(val source: AgentToolDefinition, val executable: AgentToolDefinition)
    private val executionBindings = mutableMapOf<String, ExecutionBinding>()
    private val deferredEngineering = setOf("github_write", "github_commit", "github_stage_patch", "github_release", "github_watch_checks")

    // Explicit engineering tasks need stage/commit schemas without a repeated
    // discovery round; all executable authorization and wire-context gates remain.
    // Larger write/release and check-watch contracts stay on-demand.
    private val upfrontEngineering = if (githubMode && requestIntent.repository && !scopedRead && !integrationPreset && !codeResearch) {
        dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.taskTools(task)
            .intersect(setOf("github_stage_patch", "github_commit"))
    } else {
        emptySet()
    }
    private fun deferInitially(operation: String?): Boolean =
        operation != null && operation in deferredEngineering && operation != lookup?.operation && operation !in upfrontEngineering

    private fun preferredInitialContracts(
        definitions: List<AgentToolDefinition>,
        initialNames: Set<String>?,
        eligible: (AgentToolDefinition) -> Boolean = { true }
    ): List<AgentToolDefinition> = selectGitHubContracts(
        definitions,
        initialNames.orEmpty(),
        nameOf = { it.name },
        familyOf = { dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(it) },
        eligible = eligible
    )

    private fun supportsAction(tool: AgentToolDefinition, operation: String, action: String?): Boolean {
        if (action == null) return true
        if (operation != "repository_graph") return schemaProjections.project(tool, action) != null
        val properties = tool.inputSchema["properties"] as? JsonObject
        val selector = properties?.get("action") as? JsonObject
        return (selector?.get("enum") as? JsonArray)?.contains(JsonPrimitive(action)) == true
    }

    private val plannedOperations = when {
        !requestIntent.repository -> if (dev.chungjungsoo.gptmobile.data.github.GitHubDesignRequest.readsRepository(task)) setOf("github_read") else emptySet()
        lookup != null -> setOf(lookup.operation)
        codeResearch -> RepositoryToolHint.readOperations
        else -> dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.taskTools(task)
    }
    private val issueIntake = githubMode && !integrationPreset && dev.chungjungsoo.gptmobile.data.github.GitHubIssueRemediation.requested(task)
    private val taskRequired = definitions.filter { definition ->
        definition.modelVisible &&
            !conversational &&
            (
                definition.name == "read_recovery_context" ||
                    AgentToolCapability.USER_DECISION in definition.capabilities &&
                    (!definition.name.startsWith("github_") || requestIntent.repository) ||
                    lookup?.matchesTool(definition) == true ||
                    (
                        dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(definition.name) in plannedOperations &&
                            !deferInitially(dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(definition.name))
                        )
                )
    }.let { preferredInitialContracts(it, initialNames) }.also { initial ->
        for (tool in initial) {
            val operation = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(tool.name)
            val action = when {
                lookup != null && operation == lookup.operation -> lookup.action
                scopedGitHubStatus && operation == "github_ci" -> "runs"
                ciDiagnosis && operation == "github_context" -> "status"
                ciDiagnosis && operation == "github_ci" -> "runs"
                else -> continue
            }
            if (schemaProjections.project(tool, action) != null) actionSelections[tool.name] = contractFingerprint(tool) to action
        }
    }
    private val implementationTools = if (upfrontEngineering.isEmpty()) {
        emptyList()
    } else {
        taskRequired.filter {
            dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(it.name) in setOf("github_read", "github_stage_patch", "github_commit", "github_ci", "github_pr")
        }.sortedBy { listOf("github_read", "github_stage_patch", "github_commit", "github_ci", "github_pr").indexOf(dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(it.name)) }
    }
    private val requiredCapabilities = if (!codeResearch && Regex("(?i)\\b(research|search|sources|papers|studies|latest|news|verify|article|citations)\\b").containsMatchIn(task)) setOf(AgentToolCapability.WEB_SEARCH, AgentToolCapability.PAGE_READER) else emptySet()
    private val omissions = mutableMapOf<String, String>()

    // A person asking to see something should not depend on the model guessing that a photo tool exists.
    private val photoTools = if (!githubMode && wantsPhotos) {
        definitions.filter { it.modelVisible && it.name == dev.chungjungsoo.gptmobile.data.agent.tool.ShowPhotosTool.NAME }
    } else {
        emptyList()
    }
    private val active = (
        if (conversational) {
            emptyList()
        } else if (scopedRead) {
            // Keep the first round scoped to the requested reads and preserve authorized discovery.
            window(taskRequired)
        } else if (githubUpfront) {
            val rankedTask = ranked(task)
            window(
                taskRequired.filter { issueIntake && dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(it.name) == "github_issue" } + implementationTools + rankedTask.filter {
                    !codeResearch &&
                        !integrationPreset &&
                        (initialNames == null || it.name in initialNames) &&
                        (namedProducts?.selects(it) == true || taskFeatureSelection.route(it.name) != null) &&
                        !taskFeatureSelection.declined(it) &&
                        namedProducts?.excludes(it) != true
                } + taskRequired + rankedTask.filter {
                    (initialNames == null || it.name in initialNames) &&
                        !deferInitially(dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(it.name))
                } + if (!codeResearch && taskRequired.none(::isGitHubTool)) {
                    candidates.values.filter {
                        isGitHubTool(it) &&
                            (initialNames == null || it.name in initialNames) &&
                            !deferInitially(dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(it.name))
                    }.let { preferredInitialContracts(it, initialNames) }
                } else {
                    emptyList()
                }
            )
        } else {
            // "Show me how to…" shares a word with show_photos. Only a visual request brings it into the first round.
            val eligible = ranked(task).filter { it.name != dev.chungjungsoo.gptmobile.data.agent.tool.ShowPhotosTool.NAME && (initialNames == null || it.name in initialNames) && !deferInitially(dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(it.name)) }
            val preferred = DirectFactRoute.tool(task)
            window(photoTools + taskRequired + (eligible.firstOrNull { it.name == preferred }?.let { listOf(it) } ?: eligible))
        }
        ).map { it.name }.toMutableSet()
    private val discovered = active.toMutableSet()
    private val advertisedContracts = mutableSetOf<String>()
    private var advertisedSelectorContracts = emptyMap<String, Pair<String, String>>()

    // A catalog lives for one run: repeated discovery should not refetch the same cold source.
    private data class DiscoveryKey(val query: String, val names: List<String>)
    private data class DiscoveryVersion(val contracts: Long, val visibility: Long, val acquisition: String)
    private val acquiredQueryKeys = linkedMapOf<DiscoveryKey, DiscoveryVersion>()
    private val unknownNameVersions = linkedMapOf<DiscoveryKey, DiscoveryVersion>()

    @Synchronized
    private fun discoveryVersion(acquisition: String) = DiscoveryVersion(candidateRevision, visibilityRevision, acquisition)

    private val acquisitionMutex = Mutex()
    private data class Observation(val contract: String, val outcome: String, val at: Long, val errorCode: String?, val succeeded: Int, val failed: Int, val unknown: Int)
    private val observations = mutableMapOf<String, Observation>()
    private data class ActionContract(val name: String, val contract: String, val action: String)
    private val actionMeasurements = mutableMapOf<ActionContract, GitHubNextActionPolicy.RouteMeasurement>()
    private val observedCalls = linkedSetOf<String>()
    private var listedInventoryVersion: String? = null
    private val listedInventory = mutableSetOf<String>()

    // Offsets are issued by this catalog, never reconstructed from the page size.
    private val issuedInventoryOffsets = mutableSetOf<Int>()
    private var lastSelection: String? = null
    private var unchangedSelections = 0

    // One correction per distinct live inventory, with a hard run-wide ceiling.
    private val inventoryRestartVersions = linkedSetOf<String>()

    @Volatile private var acquisitionCode: String? = if (acquireCold == null) null else "ACQUISITION_PENDING"

    @Volatile private var failedAcquisitionRevision: String? = null

    internal fun acquisitionReadinessCode(): String? {
        if (acquisitionMutex.isLocked) return acquisitionCode
        val state = acquisitionState?.invoke() ?: return acquisitionCode
        return if (failedAcquisitionRevision == state.revision) acquisitionCode else state.readinessCode
    }

    private fun contractFingerprint(tool: AgentToolDefinition): String = fingerprint(
        buildJsonObject {
            put("version", tool.contractVersion.toString())
            put("contract", ToolContractFingerprint.definition(tool))
            put("wire", ToolContractFingerprint.schema(tool.inputSchema))
            tool.githubSelectedRepository?.let { put("selected_repository", it) }
            tool.githubSelectedRef?.let { put("selected_ref", it) }
            put("normalize_mcp_scalars", tool.normalizeMcpScalars)
        }.toString()
    )
    private fun selectionContractChanged(before: AgentToolDefinition?, after: AgentToolDefinition): Boolean =
        before == null ||
            contractFingerprint(before) != contractFingerprint(after) ||
            before.capabilities != after.capabilities ||
            before.dependsOn != after.dependsOn ||
            before.workflowLinks != after.workflowLinks ||
            before.modelVisible != after.modelVisible ||
            before.schemaProjection != after.schemaProjection ||
            before.githubSelectedRepository != after.githubSelectedRepository ||
            before.githubSelectedRef != after.githubSelectedRef ||
            before.normalizeMcpScalars != after.normalizeMcpScalars

    @Synchronized
    internal fun recordObservation(name: String, result: AgentToolResult, observedAtEpochMillis: Long = System.currentTimeMillis(), arguments: JsonObject? = null) {
        val candidate = candidates[resolveName(name)] ?: return
        val contract = contractFingerprint(candidate)
        val savedQueryCompleted = !result.isError &&
            result.sharedResult &&
            result.executionReceipt?.get("saved_view_cursor_issued") == JsonPrimitive(true) &&
            arguments?.get("view_query") is JsonObject &&
            arguments["view_cursor"] is JsonPrimitive &&
            (((result.content as? ToolResultContent.Json)?.value as? JsonObject)?.get("query_result") as? JsonObject)?.get("schema") == JsonPrimitive("github.saved-evidence-query.v1")
        // Advertising a schema is not execution. Keep the exact discovery handoff
        // until its action returns a dispatched receipt, including an uncertain
        // outcome which must be reconciled by the existing execution policy. A
        // successful local saved-query receipt also settles its discovery handoff;
        // it remains excluded from the external dispatch counters below.
        pendingDiscovery.firstOrNull {
            it.name == candidate.name &&
                it.contract == contract &&
                (result.dispatched || it.action == "saved_query" && savedQueryCompleted) &&
                (
                    it.action == null ||
                        arguments?.let { args -> GitHubRoundPolicy.recoverySelector(candidate.name, args) } == it.action ||
                        it.action == "saved_query" &&
                        arguments?.get("view_query") is JsonObject &&
                        arguments["view_cursor"] is JsonPrimitive
                    )
        }?.let {
            pendingDiscovery = pendingDiscovery - it
            requirementFocusKey = null
        }
        if (name in stagedRequiredOperations && githubSchemaPhaseComplete(name, result, arguments)) completedStagedContracts[name] = contract
        if (!result.dispatched || result.sharedResult) return
        if (!observedCalls.add("${candidate.name}:$contract:${result.callId}")) return
        while (observedCalls.size > 8192) observedCalls.remove(observedCalls.first())
        val previous = observations[candidate.name]?.takeIf { it.contract == contract }
        val outcome = when {
            result.errorCode in ToolResultEnvelope.unknownOutcomeCodes -> "unknown"
            result.isError -> "failed"
            else -> "succeeded"
        }
        fun count(old: Int?, matches: Boolean) = ((old ?: 0).toLong() + if (matches) 1 else 0).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val action = (arguments?.get("action") as? JsonPrimitive)?.content
        if (action != null && action.length <= 64 && schemaProjections.project(candidate, action) != null) {
            val key = ActionContract(candidate.name, contract, action)
            val old = actionMeasurements[key]
            val sample = result.measurement?.durationMs?.takeIf { outcome == "succeeded" && it in 0..3_600_000L }
            val previousLatency = old?.latencyMillis
            val latency = if (sample != null && previousLatency != null) (previousLatency * 3 + sample) / 4 else sample ?: previousLatency
            actionMeasurements[key] = GitHubNextActionPolicy.RouteMeasurement(count(old?.samples, true), count(old?.succeeded, outcome == "succeeded"), latency)
        }
        observations[candidate.name] = Observation(
            contract,
            outcome,
            observedAtEpochMillis,
            result.errorCode?.takeIf { it.matches(Regex("[A-Z0-9_]{1,64}")) },
            count(previous?.succeeded, outcome == "succeeded"),
            count(previous?.failed, outcome == "failed"),
            count(previous?.unknown, outcome == "unknown")
        )
    }

    private fun coverage(): JsonObject {
        val current = candidates.values.mapNotNull { tool -> observations[tool.name]?.takeIf { it.contract == contractFingerprint(tool) } }
        return buildJsonObject {
            put("schema", "tools.discovery-coverage.v1")
            put("scope", "current_run_authorized_contracts")
            put("authorized_tools", candidates.size)
            put("inventory_entries_listed", if (listedInventoryVersion == inventoryVersion(candidates.values.sortedBy { it.name })) listedInventory.size else 0)
            put("schemas_ever_advertised", candidates.values.count { "${it.name}:${contractFingerprint(it)}" in advertisedContracts })
            put("schemas_selected_for_next_round", advertisedNames().size)
            put("distinct_tools_dispatched", current.size)
            put("dispatched_calls", current.sumOf { it.succeeded.toLong() + it.failed + it.unknown })
            put("successful_calls", current.sumOf { it.succeeded.toLong() })
            put("failed_calls", current.sumOf { it.failed.toLong() })
            put("unknown_outcome_calls", current.sumOf { it.unknown.toLong() })
            put("acceptance_status", "NOT_MEASURED")
            put("interpretation", "Inventory entries and advertised schemas are not executed tests. Only dispatched receipts increment execution counts; acceptance requires its own criterion-linked evidence.")
        }
    }
    override val definition = AgentToolDefinition(
        NAME,
        "Discover via query/names or {}. Copy continuation_call." + if (githubMode) " repository_hint selects repository reads." else "",
        buildJsonObject {
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    put(
                        "query",
                        buildJsonObject {
                            put("type", "string")
                            put("maxLength", 4096)
                            put("description", "Keywords only. Omit action for search.")
                        }
                    )
                    if (githubMode) put("repository_hint", RepositoryToolHint.schema)
                    put(
                        "names",
                        buildJsonObject {
                            put("type", "array")
                            put("maxItems", 12)
                            put("items", buildJsonObject { put("type", "string") })
                        }
                    )
                    put(
                        "action",
                        buildJsonObject {
                            put("type", "string")
                            put("description", if (githubMode) "One name per action. Local saved_query accepts exact names on one connection." else "Schema action for exactly one tool in names.")
                        }
                    )
                    put(
                        "catalog_only",
                        buildJsonObject {
                            put("type", "boolean")
                            put("description", "True: offline catalog. Follow acquisition_call once if pending. False: acquire schemas only.")
                        }
                    )
                    put(
                        "inventory_cursor",
                        buildJsonObject {
                            put("type", "integer")
                            put("minimum", 0)
                            put("maximum", Int.MAX_VALUE)
                        }
                    )
                    put(
                        "inventory_version",
                        buildJsonObject {
                            put("type", "string")
                        }
                    )
                }
            )
            // Only local saved views support a shared selector across several tools.
            put(
                "anyOf",
                JsonArray(
                    listOfNotNull(
                        buildJsonObject {
                            // Express absence directly; advertising action:null here
                            // encourages proposals that contradict action:string above.
                            put(
                                "properties",
                                buildJsonObject {
                                    for (field in listOf("query", "names", "catalog_only", "inventory_cursor", "inventory_version")) put(field, buildJsonObject {})
                                    if (githubMode) put("repository_hint", buildJsonObject {})
                                }
                            )
                            put("additionalProperties", false)
                        },
                        buildJsonObject {
                            put("required", JsonArray(listOf(JsonPrimitive("action"), JsonPrimitive("names"))))
                            put(
                                "properties",
                                buildJsonObject {
                                    put(
                                        "names",
                                        buildJsonObject {
                                            put("minItems", 1)
                                            put("maxItems", 1)
                                        }
                                    )
                                }
                            )
                        },
                        GitHubSavedQuerySelection.alternative.takeIf { githubMode }
                    )
                )
            )
            put("additionalProperties", false)
        }
    )

    @Synchronized
    internal fun restoreCompletedPhase(name: String) {
        if (name in stagedRequiredOperations) candidates[name]?.let { completedStagedContracts[name] = contractFingerprint(it) }
    }

    @Synchronized
    internal fun stageRequiredOperations(names: List<String>) {
        stagedRequiredOperations = names
    }

    /** Preserve a requirement's selected action across pagination and corrective reads. */
    @Synchronized
    internal fun focusedOperation(allowed: List<AgentToolDefinition>): String? {
        val pending = pendingDiscovery.firstOrNull { selection ->
            val candidate = candidates[selection.name]
            candidate?.let(::contractFingerprint) == selection.contract &&
                allowed.any { definition ->
                    definition.name == selection.name &&
                        (contractFingerprint(definition) == selection.contract || selection.action?.let { action -> schemaProjections.project(requireNotNull(candidate), action) == definition } == true)
                }
        }
        return pending?.name ?: requirementFocusNames.firstOrNull { name ->
            allowed.any { it.modelVisible && it.name == name }
        }
    }

    /** The final routing decision may select a smaller model after profile discovery. */
    @Synchronized
    internal fun limitContext(tokens: Int) {
        if (adaptiveContext && tokens in 1 until (contextCeilingTokens ?: Int.MAX_VALUE)) {
            contextCeilingTokens = tokens
            // The preceding route's measured room cannot be reused for a smaller model.
            hardSchemaRoom = null
            stableNames = emptySet()
        }
    }

    @Synchronized
    internal fun schemaRoom(tokens: Long) {
        hardSchemaRoom = tokens.coerceAtLeast(0)
    }

    @Synchronized
    internal fun stableOffer(name: String): Boolean = name in stableNames

    private fun stableContracts(definitions: Collection<AgentToolDefinition>, fallback: List<AgentToolDefinition>): List<AgentToolDefinition>? {
        if (!githubUpfront || reconciliationOnly || stagedRequiredOperations.isNotEmpty()) return null
        val available = hardSchemaRoom ?: contextCeilingTokens?.let { contextSchemaAllowance(it).toLong() } ?: return null
        // Keep the entire authorized GitHub contract stable across objective and evidence
        // changes. Explicit graph actions and local saved queries retain their selected contracts.
        val github = definitions.filter {
            isGitHubTool(it) && !taskFeatureSelection.declined(it) && namedProducts?.excludes(it) != true
        }.map(::stableContract)
        return GitHubRoundPolicy.stable(github, fallback.filterNot(::isGitHubTool), available, { it.name }) {
            providerSchemaTokens(it, githubMode)
        }
    }

    @Synchronized
    fun selected(allowed: List<AgentToolDefinition>, exchanges: List<AgentToolExchange> = emptyList(), observeAuthorization: Boolean = true): List<AgentToolDefinition> {
        val definitions = allowed.filter { it.modelVisible }.associateBy { it.name }
        // Provider wrappers can receive an already projected subset. Only the
        // runner's live allowed inventory can revoke the preceding admission.
        if (observeAuthorization) {
            liveVisibleNames = definitions.keys - NAME
            stableNames = emptySet()
            schemaProjections.retainAuthorized(definitions.values)
            acquiredActions.removeAll { saved ->
                val current = definitions[saved.name]
                val candidate = candidates[saved.name]
                current == null || candidate == null || selectionContractChanged(candidate, current) || contractFingerprint(candidate) != saved.contract
            }
        }
        if (observeAuthorization &&
            verifiedOutputPending &&
            lastAdmittedContracts.any { (name, previous) ->
                val current = definitions[name]
                current == null || selectionContractChanged(previous, current)
            }
        ) {
            invalidateRequirementProjection()
        }
        if (verifiedOutputPending) return emptyList()
        // A completed first phase releases its slot for the next requested operation.
        // Intersection with allowed is repeated after every suspension or revocation.
        val next = stagedRequiredOperations.firstOrNull { name ->
            val candidate = candidates[name] ?: return@firstOrNull false
            name in definitions && completedStagedContracts[name] != contractFingerprint(candidate)
        }
        val pending = pendingDiscovery.filter { selection ->
            candidates[selection.name]?.let(::contractFingerprint) == selection.contract &&
                selection.name in definitions &&
                (!reconciliationOnly || dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(selection.name, buildJsonObject { selection.action?.let { put("action", it) } }))
        }.map { it.name }
        val scoped = requirementOfferNames?.toMutableSet()?.apply {
            // A deliberately discovered exact handoff remains available until
            // its dispatched receipt. Discovery does not reopen unrelated offers.
            fun include(name: String) {
                if (!add(name)) return
                definitions[name]?.dependsOn.orEmpty().forEach(::include)
            }
            pending.forEach(::include)
            add(NAME)
        }
        val ordered = (pending + listOfNotNull(next) + active.filterNot { next != null && it in stagedRequiredOperations } + NAME)
            .filter { scoped == null || it in scoped }
        val contracts = ordered.distinct().mapNotNull(definitions::get)
        val presented = contracts.map(::presented)
        var remaining = contextSchemaAllowance(contextCeilingTokens) - 256
        val fallback = if (contextCeilingTokens == null) {
            presented
        } else {
            buildList {
                for (tool in presented) {
                    val cost = schemaTokens(tool)
                    if (tool.name == NAME || cost <= remaining) {
                        add(tool)
                        if (tool.name != NAME) remaining -= cost
                    }
                }
            }
        }
        val stable = stableContracts(definitions.values, fallback)
        val admitted = stable ?: fallback
        if (observeAuthorization) stableNames = stable.orEmpty().filter(::isGitHubTool).mapTo(linkedSetOf()) { it.name }
        // Keep only the bounded advertised window for terminal invalidation, not
        // another full authorized catalog. Immutable copies also detect callers
        // mutating a schema that was previously admitted by reference.
        if (observeAuthorization) {
            lastAdmittedContracts = admitted.mapNotNull { tool -> definitions[tool.name]?.takeUnless { it.name == NAME } }.associate { tool ->
                tool.name to (lastAdmittedContracts[tool.name]?.takeIf { it == tool } ?: PreparedTurn.freezeDefinition(tool))
            }
        }
        if (stable != null || !githubMode || !proactiveSelection || exchanges.isEmpty()) return admitted
        val priority = (pending + listOfNotNull(next) + requirementFocusNames).toSet()
        val (pinned, ordinary) = admitted.partition { it.name in priority }
        return pinned + objectiveRanking.forSession(ordinary, exchanges)
    }

    /** Choose an existing authorized read contract before fitting its next provider request. */
    @Synchronized
    internal fun admitRecoveryAction(definition: AgentToolDefinition, action: String): AgentToolDefinition? {
        val candidate = candidates[definition.name] ?: return null
        if (!definition.modelVisible || contractFingerprint(candidate) != contractFingerprint(definition)) return null
        val selector = JsonObject(if (action.isBlank()) emptyMap() else mapOf("action" to JsonPrimitive(action)))
        if (definition.name.substringBefore("__") == "repository_graph") {
            // Graph reads have a separate action registry. Index preparation and
            // notes keep their normal authorization and cannot acquire a retry.
            if (!dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(definition.name, selector)) return null
        } else {
            val native = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.nativeArguments(definition.name, selector) ?: return null
            // The bounded check wait observes one revision. Its wait limit is validated with the call.
            val nativeAction = (native["action"] as? JsonPrimitive)?.content.orEmpty()
            if (nativeAction != "watch_checks" && !dev.chungjungsoo.gptmobile.data.github.GitHubTargetPolicy.isReadAction(nativeAction)) return null
        }
        val projected = schemaProjections.project(candidate, action) ?: return null
        actionSelections[candidate.name] = contractFingerprint(candidate) to action
        pendingDiscovery = listOf(PendingDiscovery(candidate.name, contractFingerprint(candidate), action))
        val selected = window(listOf(candidate) + active.mapNotNull(candidates::get))
        active.clear()
        active.addAll(selected.map { it.name })
        if (candidate.name !in active) return null
        discovered.add(candidate.name)
        return projected
    }

    /** Select only from registered contracts. Discovery of a missing family has no side effects here. */
    @Synchronized
    internal fun nextAction(checkpoint: JsonObject): GitHubNextActionPolicy.Decision {
        val families = candidates.values.groupBy { dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(it.name) ?: it.name.substringBefore("__") }
        return GitHubNextActionPolicy.decide(checkpoint, measured = { operation, action ->
            // Mixing two backend aliases would attribute observations to a route that may not be selected.
            val tool = families[operation]?.singleOrNull()
            tool?.let { actionMeasurements[ActionContract(it.name, contractFingerprint(it), action)] }
        }) { operation, action ->
            families[operation].orEmpty().any { tool -> supportsAction(tool, operation, action) }
        }
    }

    /** Restore a previously acquired exact action before another native checklist round. */
    @Synchronized
    internal fun reuseChecklistAction(checkpoint: JsonObject): Boolean {
        if (acquiredActionsEpoch != acquisitionState?.invoke()?.revision) {
            acquiredActions.clear()
            acquiredActionsEpoch = acquisitionState?.invoke()?.revision
            return false
        }
        val plan = (checkpoint["execution_plan"] ?: (checkpoint["test_checklist"] as? JsonObject)?.get("execution_plan")) as? JsonObject ?: return false
        if (plan["schema"] != JsonPrimitive("github.checklist-schedule.v1")) return false
        val rows = (plan["candidates"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        if (rows.any { it["selected"] == JsonPrimitive(true) }) return false
        val recoverable = setOf(
            "EXACT_SCHEMA_DISCOVERY_REQUIRED",
            "ACTION_SCHEMA_DISCOVERY_REQUIRED",
            "SCHEMA_BUDGET_RECOVERY_REQUIRED",
            "SCHEMA_AND_OPERATION_BUDGET_REQUIRED",
            "DISCOVERY_TOOL_NOT_ADVERTISED",
            "DISCOVERY_SCHEMA_REJECTED",
            "TOOL_NOT_ADVERTISED_AFTER_DISCOVERY"
        )
        for (row in rows.sortedBy { it["discovery_selected"] != JsonPrimitive(true) }) {
            if ((row["admission"] as? JsonPrimitive)?.content !in recoverable) continue
            val name = (row["tool"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
            val args = row["arguments"] as? JsonObject ?: continue
            val action = (args["action"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
            val tool = candidates[name]?.takeIf { it.modelVisible } ?: continue
            val contract = contractFingerprint(tool)
            if (ActionContract(name, contract, action) !in acquiredActions) continue
            // A cached projection only changes the next schema window. Live
            // authorization, call budget and argument admission still apply.
            if (!dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(name, args) &&
                !dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isLocalGraphIndexing(name, args)
            ) {
                continue
            }
            val projected = schemaProjections.project(tool, action) ?: continue
            if (ToolArgumentValidator.errors(args, projected.inputSchema).isNotEmpty()) continue
            val previous = actionSelections.put(name, contract to action)
            val selected = window(listOf(tool) + active.mapNotNull(candidates::get))
            if (selected.none { it.name == name }) {
                if (previous == null) actionSelections.remove(name) else actionSelections[name] = previous
                continue
            }
            pendingDiscovery = listOf(PendingDiscovery(name, contract, action))
            active.clear()
            active.addAll(selected.map { it.name })
            return true
        }
        return false
    }

    /** Project the current proof action from existing authorized contracts; discovery and admission remain independent. */
    @Synchronized
    internal fun focusRequirement(checkpoint: JsonObject?, mode: GitHubNextActionMode = GitHubNextActionMode.ACTIVE): Boolean {
        if (conversational || lookup != null) return false
        if (checkpoint == null) return invalidateRequirementProjection()
        val previousOffers = requirementOfferNames
        val decision = if (mode == GitHubNextActionMode.ACTIVE) nextAction(checkpoint) else null
        // A retained plan can coexist with a newer stop, verification or
        // reconciliation decision. Consult that decision before reusing a slot.
        if (integrationPreset &&
            (
                decision?.action in setOf(GitHubNextActionPolicy.Action.ACQUIRE, GitHubNextActionPolicy.Action.DISCOVER) ||
                    decision?.reason == "CHECK_RETAINED_EVIDENCE"
                ) &&
            reuseChecklistAction(checkpoint)
        ) {
            invalidateRequirementProjection()
            return true
        }
        // Status requests may advance a CI read already in scope or close
        // their offers for delivery. Never import another engineering phase.
        if (scopedGitHubStatus &&
            decision?.action != GitHubNextActionPolicy.Action.RECONCILE &&
            decision?.reason !in setOf("DELIVER_VERIFIED_RESULT", "FINAL_OUTPUT_VALIDATION")
        ) {
            val target = decision?.focus
            val action = target?.actions?.get("github_ci")
            if (target?.operations != listOf("github_ci") || action !in setOf("runs", "jobs", "logs", "workflows")) {
                return invalidateRequirementProjection()
            }
        }
        reconciliationOnly = decision?.action == GitHubNextActionPolicy.Action.RECONCILE
        val wasOutputPending = verifiedOutputPending
        val complete = decision?.reason in setOf("DELIVER_VERIFIED_RESULT", "FINAL_OUTPUT_VALIDATION")
        val completionKey = if (complete) {
            ToolContractFingerprint.exact(JsonObject(checkpoint.filterKeys { it in setOf("binding", "repository", "head_sha", "current_head_sha", "accepted_head_sha", "verification_epoch", "acceptance_ledger") }))
        } else {
            null
        }
        verifiedOutputPending = complete && completionKey != invalidatedCompletionKey
        completionCheckpointKey = completionKey
        if (!complete) invalidatedCompletionKey = null
        val focus = if (mode == GitHubNextActionMode.ACTIVE) {
            // A policy WAIT, VERIFY or unavailable route must not revive a legacy acquisition.
            // The native decision also reconciles contradictory completion flags
            // against the full accepted ledger before returning a delivery state.
            decision?.focus
        } else {
            GitHubRequirementToolFocus.next(checkpoint)
        }
        if (focus == null) {
            // WAIT/VERIFY has no acquisition target. Retire its old action projection
            // and allow the same criterion to be selected again after its blocker clears.
            val previous = presentedSchemas()
            val hadFocus = requirementFocusNames.isNotEmpty()
            requirementActions.clear()
            requirementFocusNames = emptyList()
            requirementOfferNames = if (reconciliationOnly) {
                taskRequired.filter { it.name == "read_recovery_context" || AgentToolCapability.USER_DECISION in it.capabilities }.mapTo(linkedSetOf()) { it.name }
            } else {
                null
            }
            requirementFocusKey = null
            return hadFocus || previousOffers != requirementOfferNames || wasOutputPending != verifiedOutputPending || previous != presentedSchemas()
        }
        // A criterion identity can stay stable while the current budget or proof
        // policy narrows its allowed routes. Cache the entire selected focus, not
        // just the criterion identity, so stale tool priorities are retired.
        val key = Triple(focus, candidateRevision, mode)
        if (requirementFocusKey == key) return false
        val previous = presentedSchemas()
        val previousActive = active.toList()
        val previousFocus = requirementFocusNames
        requirementActions.clear()
        val focused = focus.operations.flatMap { operation ->
            candidates.values.filter { (dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(it.name) ?: it.name.substringBefore("__")) == operation }
                .let { family ->
                    preferredInitialContracts(family, null) { tool -> supportsAction(tool, operation, focus.actions[operation]) }
                }
        }
        val pending = pendingDiscovery.filter { candidates[it.name]?.let(::contractFingerprint) == it.contract }.map { it.name }
        for (tool in focused) {
            if (tool.name in pending) continue
            // A settled discovery action cannot pin an obsolete phase forever.
            // The next accepted criterion may require a different action in the
            // same tool family; its native contract remains the authority.
            actionSelections.remove(tool.name)
            explicitSelections.remove(tool.name)
            val operation = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(tool.name) ?: tool.name.substringBefore("__")
            val action = focus.actions[operation] ?: continue
            if (schemaProjections.project(tool, action) != null) requirementActions[tool.name] = contractFingerprint(tool) to action
        }
        val explicit = if (reconciliationOnly) {
            emptyList()
        } else {
            (pending + explicitlyRequiredToolNames(taskText, candidates.keys)).mapNotNull { candidates[resolveName(it)] }
        }
        val retainedDiscovery = explicitSelections.mapNotNull(candidates::get)
        val recovery = taskRequired.filter { it.name == "read_recovery_context" || AgentToolCapability.USER_DECISION in it.capabilities }
        // The focused action's declared evidence sources can fit in the same schema window.
        // Resolve exact, already-authorized aliases; prefetch never calls or acquires a tool.
        val sources = focused.flatMap { tool ->
            val operation = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(tool.name)
            val action = focus.actions[operation] ?: return@flatMap emptyList()
            tool.workflowLinks.filter { it.action == action && it.sourceTool != tool.name }.mapNotNull { candidates[it.sourceTool] }
        }
        // A prior discovery must not starve the current admitted implementation phase.
        // The pending exact action and explicit user requirements remain first.
        val scoped = mode == GitHubNextActionMode.ACTIVE && (focused.isNotEmpty() || decision?.action == GitHubNextActionPolicy.Action.REUSE_EVIDENCE)
        val ordered = explicit + recovery + focused + sources + if (scoped) {
            emptyList()
        } else {
            retainedDiscovery + ranked(focus.query) + taskRequired + active.mapNotNull(candidates::get)
        }
        val expanded = mutableListOf<AgentToolDefinition>()
        val included = mutableSetOf<String>()
        fun include(tool: AgentToolDefinition) {
            if (!included.add(tool.name)) return
            tool.dependsOn.mapNotNull(candidates::get).forEach(::include)
            expanded += tool
        }
        ordered.forEach(::include)
        requirementOfferNames = expanded.mapTo(linkedSetOf()) { it.name }.takeIf { scoped }
        val selected = window(expanded)
        // Retain the prior window for a later criterion when no schema fits;
        // current offers still respect the scope and keep discovery available.
        if (selected.isNotEmpty()) {
            active.clear()
            active.addAll(selected.map { it.name })
            discovered.addAll(active)
        }
        requirementFocusNames = focused.map { it.name }.distinct().filter { it in active }
        requirementFocusKey = key
        return wasOutputPending != verifiedOutputPending || previousOffers != requirementOfferNames || previousFocus != requirementFocusNames || previousActive != active.toList() || previous != presentedSchemas()
    }

    /** Reflect trusted execution wrappers without adding names or changing discovery selection. */
    @Synchronized
    internal fun bindExecutionContracts(definitions: Collection<AgentToolDefinition>) {
        definitions.filter { it.modelVisible && it.name != NAME }.forEach { definition ->
            val existing = candidates[definition.name] ?: return@forEach
            val source = executionBindings[definition.name]?.source ?: existing
            executionBindings[definition.name] = ExecutionBinding(source, definition)
            if (selectionContractChanged(existing, definition)) {
                candidateRevision++
                invalidateRequirementProjection()
            }
            candidates[definition.name] = definition
        }
    }

    private fun acquiredDefinition(definition: AgentToolDefinition): AgentToolDefinition {
        val binding = executionBindings[definition.name] ?: return definition
        val source = binding.source
        if (contractFingerprint(source) == contractFingerprint(definition) &&
            source.capabilities == definition.capabilities &&
            source.dependsOn == definition.dependsOn &&
            source.workflowLinks == definition.workflowLinks &&
            source.modelVisible == definition.modelVisible
        ) {
            return binding.executable
        }
        // A new remote contract needs fresh execution binding. Do not conceal a
        // changed schema behind an earlier local recovery wrapper.
        executionBindings.remove(definition.name)
        return definition
    }

    /** The caller must authorize and bind a new tool before registering its exact schema. */
    @Synchronized
    internal fun admitAuthorizedTool(definition: AgentToolDefinition): Boolean {
        if (conversational || !definition.modelVisible || definition.name == NAME) return false
        val existing = candidates[definition.name]
        if (existing != null && existing != definition) return false
        if (existing == null) candidateRevision++
        liveVisibleNames = liveVisibleNames + definition.name
        candidates[definition.name] = definition
        val explicitRequired = explicitlyRequiredToolNames(taskText, candidates.keys).mapNotNull { candidates[resolveName(it)] }
        val selected = window(explicitRequired + definition + implementationTools + taskRequired + active.mapNotNull(candidates::get))
            .distinctBy { it.name }
        active.clear()
        active.addAll(selected.map { it.name })
        if (definition.name in active) discovered.add(definition.name)
        // Every later selection still intersects this window with the caller's allowed tools.
        return definition.name in active
    }

    @Synchronized
    internal fun selectionOmissions(allowed: List<AgentToolDefinition>): Map<String, String> {
        val allowedNames = allowed.mapTo(HashSet()) { it.name }
        val pending = pendingDiscovery.map { it.name }
        // `allowed` may already be the context-planner window. Include deferred catalog
        // candidates as well, so the trace never reports an empty omission summary merely
        // because filtering happened in an earlier admission stage.
        return (candidates.values + allowed).distinctBy { it.name }
            .filterNot { it.name == NAME || !verifiedOutputPending && it.name in allowedNames && (it.name in stableNames || it.name in active && (requirementOfferNames?.contains(it.name) != false || it.name in pending)) }
            .associate { tool ->
                tool.name to when {
                    !tool.modelVisible -> "HIDDEN_COMPATIBILITY_SCHEMA"
                    verifiedOutputPending -> "ACCEPTANCE_VERIFIED_OUTPUT_PENDING"
                    requirementOfferNames?.contains(tool.name) == false && tool.name !in pending -> "OUTSIDE_CURRENT_REQUIREMENT"
                    tool.name in active && tool.name !in allowedNames -> "NOT_ADMITTED_TO_ROUND"
                    else -> omissions[tool.name] ?: "DEFERRED_NOT_REQUESTED"
                }
            }
    }

    @Synchronized
    internal fun recordSelection(allowed: List<AgentToolDefinition>, selected: List<AgentToolDefinition>) {
        selected.filter { it.name in candidates }.forEach { advertisedContracts += "${it.name}:${contractFingerprint(it)}" }
        advertisedSelectorContracts = selected.filter { it.modelVisible }.mapNotNull { selectedTool ->
            candidates[selectedTool.name]?.takeIf { it.modelVisible && selectedTool == advertised(it) }
                ?.let { it.name to (contractFingerprint(it) to contractFingerprint(selectedTool)) }
        }.toMap()
        val omitted = selectionOmissions(allowed)
        val identity = fingerprint(selected.joinToString { it.name + contractFingerprint(it) } + omitted.toSortedMap())
        if (identity == lastSelection) {
            unchangedSelections++
            if (unchangedSelections % 32 == 0) dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("ToolCatalog", "UNCHANGED_SELECTION · selection=$identity · repeatedRounds=$unchangedSelections · advertised=${selected.size} · omitted=${omitted.size}")
            return
        }
        lastSelection = identity
        unchangedSelections = 0
        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("ToolCatalog", "SELECTED_SCHEMA · authorized=${(candidates.keys + allowed.map { it.name }).size} · admittedToRound=${allowed.size} · advertised=${selected.size} · names=${selected.joinToString { it.name }} · omitted=${omitted.size} · omissionReasons=${omitted.values.groupingBy { it }.eachCount().toSortedMap()} · estimatedTokens=${selected.sumOf { schemaTokens(it).toLong() }} · selectionTargetTokens=$schemaAllowance · selectionTargetScope=OPTIONAL_SCHEMA_WINDOW · wireContextLimit=HARD · measurement=UTF8_ESTIMATE")
        ToolCatalogDiagnostics.recordOmissions("catalog", omitted, schemaAllowance.toLong(), inventoryNames = (candidates.keys + allowed.map { it.name }).toSet())
    }

    private val lookupVerbs = setOf("inspect", "describe", "schema", "get_schema", "details", "help", "info", "show", "discover", "lookup", "actions", "list_actions")

    /** Normalize bounded local discovery aliases, unused nulls and exact currently advertised names. */
    @Synchronized
    internal fun canonicalArguments(arguments: JsonObject): JsonObject {
        if ("inventory_version" in arguments && "names" in arguments) {
            ToolCatalogInventorySelection.recover(
                arguments,
                listedInventoryVersion,
                inventoryVersion(candidates.values.sortedBy { it.name }),
                listedInventory,
                candidates.filterValues { it.modelVisible }.keys
            )?.let { return it }
        }
        if (arguments.keys.any { it !in setOf("query", "names", "action", "repository_hint", "catalog_only") }) return arguments
        val normalized = arguments.filterNot { (key, value) -> key in setOf("query", "names") && value == JsonNull }.toMutableMap()
        // Discovery selectors are local metadata. Remove duplicate exact names
        // and repeated hint identifiers while retaining every distinct selector.
        // Unknown names and oversized distinct lists still go through validation.
        (normalized["names"] as? JsonArray)?.takeIf { it.size in 1..48 }?.let { names ->
            val exact = names.all { item ->
                (item as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { candidates[it]?.modelVisible } == true
            }
            val unique = names.distinct()
            if (exact && unique.size in 1..12) normalized["names"] = JsonArray(unique)
        }
        if (githubMode && normalized["catalog_only"] == JsonPrimitive(true)) {
            (normalized["repository_hint"] as? JsonObject)?.let { RepositoryToolHint.normalize(it) }?.let {
                normalized["repository_hint"] = it
            }
        }
        // A provider may mistake the names selector for a discovery action.
        // Recover only exact local tools whose complete simple contract declares
        // no action field. Never reinterpret a backend action or acquire a connection.
        if (normalized["action"] == JsonPrimitive("names") &&
            arguments.keys.all { it in setOf("query", "names", "action", "catalog_only") } &&
            normalized["catalog_only"] in setOf(null, JsonPrimitive(true)) &&
            (normalized["query"] == null || (normalized["query"] as? JsonPrimitive)?.isString == true)
        ) {
            val names = normalized["names"] as? JsonArray ?: ToolArgumentValidator.encodedDiscoveryNames(normalized["names"])
            val localSelectors = names != null &&
                names.size in 1..12 &&
                names.distinct().size == names.size &&
                names.all { name ->
                    val literal = (name as? JsonPrimitive)?.takeIf { it.isString }?.content
                    val candidate = literal?.let(candidates::get) ?: return@all false
                    val schema = candidate.inputSchema
                    val fields = schema["properties"] as? JsonObject ?: return@all false
                    candidate.modelVisible &&
                        "action" !in fields &&
                        schema["type"] == JsonPrimitive("object") &&
                        schema.keys.none { it in setOf("allOf", "anyOf", "oneOf", "if", "then", "else", "\$ref") }
                }
            if (localSelectors) {
                normalized.remove("action")
                normalized["names"] = requireNotNull(names)
                normalized["catalog_only"] = JsonPrimitive(true)
            }
        }
        // Some providers encode an entire names array as a JSON string. Recover
        // only exact local inventory names, with no action or cold acquisition.
        if (arguments.keys.all { it in setOf("query", "names", "catalog_only") } &&
            arguments["catalog_only"] in setOf(null, JsonPrimitive(true))
        ) {
            val decoded = ToolArgumentValidator.encodedDiscoveryNames(arguments["names"])
            if (decoded != null && decoded.all { name -> candidates[(name as JsonPrimitive).content]?.modelVisible == true }) {
                normalized["names"] = decoded
                normalized["catalog_only"] = JsonPrimitive(true)
            }
        }
        // A null action selects no backend action. Recover only explicit local
        // queries or exact visible names, without acquiring another connection.
        if (normalized["action"] == JsonNull &&
            arguments.keys.all { it in setOf("query", "names", "action", "catalog_only") } &&
            normalized["catalog_only"] in setOf(null, JsonPrimitive(true))
        ) {
            val query = (normalized["query"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }
            val names = normalized["names"] as? JsonArray
            val exactNames = names?.takeIf { it.size in 1..12 }?.all { name ->
                val literal = (name as? JsonPrimitive)?.takeIf { it.isString }?.content
                literal != null && literal in candidates
            } == true
            if ((query != null || exactNames) && ("names" !in normalized || exactNames)) {
                normalized.remove("action")
                normalized["catalog_only"] = JsonPrimitive(true)
            }
        }
        // A query-only search describes local discovery, not a named tool action.
        // Keep the query unchanged and never turn an explicit acquisition choice into a local one.
        val discoveryQuery = (normalized["query"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }
        if (normalized["action"] == JsonPrimitive("search") &&
            "names" !in normalized &&
            arguments.keys.all { it in setOf("query", "names", "action", "catalog_only") } &&
            // GitHub also has a real search action. Require an explicit local selector there.
            (!githubMode || normalized["catalog_only"] == JsonPrimitive(true)) &&
            discoveryQuery != null &&
            normalized["catalog_only"] in setOf(null, JsonPrimitive(true))
        ) {
            normalized.remove("action")
            normalized["catalog_only"] = JsonPrimitive(true)
        }
        // A bare search selector has no query or named action to execute.
        // Offer the bounded local inventory so the model can choose an exact
        // tool. Explicit acquisition and malformed queries keep their meaning.
        if (normalized["action"] == JsonPrimitive("search") &&
            "names" !in arguments &&
            "query" !in arguments &&
            arguments.keys.all { it in setOf("query", "names", "action", "catalog_only") } &&
            normalized["catalog_only"] in setOf(null, JsonPrimitive(true))
        ) {
            normalized.remove("action")
            normalized["catalog_only"] = JsonPrimitive(true)
        }
        // Providers sometimes put an inventory selector in the action slot.
        // A catalog action with one tool can be a real backend action; preserve it.
        // Multi-name catalog discovery stays local and keeps every requested name.
        val names = normalized["names"] as? JsonArray
        if (normalized["action"] == JsonPrimitive("read") && names?.size == 1) {
            val name = (names.single() as? JsonPrimitive)?.takeIf { it.isString }?.content
            val candidate = name?.let { candidates[resolveName(it)] }
            if (candidate?.modelVisible == true &&
                dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(candidate.name) == "github_read" &&
                schemaProjections.project(candidate, "ranges") != null
            ) {
                normalized["action"] = JsonPrimitive("ranges")
            }
        }
        // "Inspect" or "describe" beside one tool names this lookup, not an operation of that tool.
        // An action that the tool declares keeps its meaning, and any other unknown action is still refused.
        val described = (normalized["action"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        // A batch of descriptions can also refer to ordinary local tools.
        // Only remove the selector when none of the visible contracts accepts
        // it as a real action. Preserve all names and never acquire a server.
        if (described in lookupVerbs) {
            val selectors = names ?: ToolArgumentValidator.encodedDiscoveryNames(normalized["names"])
            val inspection = if (selectors == null) JsonObject(normalized) else JsonObject(normalized + ("names" to selectors))
            val lookup = GitHubRoundPolicy.localInspection(inspection, lookupVerbs) { name, verb ->
                val candidate = candidates[name]
                val fields = candidate?.inputSchema?.get("properties") as? JsonObject
                candidate?.modelVisible == true &&
                    name in liveVisibleNames &&
                    fields != null &&
                    "action" !in fields &&
                    candidate.inputSchema["type"] == JsonPrimitive("object") &&
                    candidate.inputSchema.keys.none { it in setOf("allOf", "anyOf", "oneOf", "if", "then", "else", "\$ref") } &&
                    schemaProjections.project(candidate, verb) == null
            }
            if (lookup != null && ToolArgumentValidator.errors(lookup, definition.inputSchema).isEmpty()) return lookup
        }
        if (githubMode && described in lookupVerbs) {
            // Some providers serialize a whole selector list as one JSON string.
            // Recheck visibility and action ownership for every decoded name.
            val selectors = names ?: ToolArgumentValidator.encodedDiscoveryNames(normalized["names"])
            val inspection = if (selectors == null) JsonObject(normalized) else JsonObject(normalized + ("names" to selectors))
            val lookup = GitHubRoundPolicy.localInspection(inspection, lookupVerbs) { name, verb ->
                val candidate = candidates[name]
                candidate?.modelVisible == true &&
                    name in liveVisibleNames &&
                    dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(name) != null &&
                    schemaProjections.project(candidate, verb) == null
            }
            if (lookup != null && ToolArgumentValidator.errors(lookup, definition.inputSchema).isEmpty()) return lookup
        }
        if (described in lookupVerbs && names?.size == 1) {
            val name = (names.single() as? JsonPrimitive)?.takeIf { it.isString }?.content
            val candidate = name?.let { candidates[resolveName(it)] }
            if (candidate?.modelVisible == true && schemaProjections.project(candidate, requireNotNull(described)) == null) normalized.remove("action")
        }
        // An explicitly local inventory request may omit names or carry an
        // encoded array of exact visible names. It never opens a connection.
        val inventoryNames = names ?: ToolArgumentValidator.encodedDiscoveryNames(normalized["names"])?.takeIf { decoded ->
            decoded.all { name -> candidates[(name as JsonPrimitive).content]?.modelVisible == true }
        }
        val inventoryAction = normalized["action"] == JsonPrimitive("catalog_only") ||
            normalized["action"] == JsonPrimitive("catalog") &&
            inventoryNames != null &&
            inventoryNames.size != 1
        if (inventoryAction &&
            arguments.keys.all { it in setOf("query", "names", "action", "catalog_only") } &&
            (inventoryNames != null || "names" !in normalized) &&
            normalized["catalog_only"] in setOf(null, JsonPrimitive(true))
        ) {
            normalized.remove("action")
            if (inventoryNames.isNullOrEmpty()) {
                normalized.remove("names")
            } else {
                normalized["names"] = inventoryNames
            }
            normalized["catalog_only"] = JsonPrimitive(true)
        }
        val name = (normalized["names"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (name != null) {
            val candidate = candidates[name]?.takeIf { it.modelVisible && name.length in 1..160 } ?: return arguments
            if (advertisedSelectorContracts[name] != (contractFingerprint(candidate) to contractFingerprint(advertised(candidate)))) return arguments
            normalized["names"] = JsonArray(listOf(JsonPrimitive(name)))
        }
        val corrected = JsonObject(normalized)
        return corrected.takeIf { ToolArgumentValidator.errors(it, definition.inputSchema).isEmpty() } ?: arguments
    }

    @Synchronized
    internal fun localAcquisitionCorrection(arguments: JsonObject): JsonObject? {
        if (!githubMode) return null
        return GitHubRoundPolicy.localSelection(arguments, liveVisibleNames.intersect(candidates.keys))
            ?.takeIf { ToolArgumentValidator.errors(it, definition.inputSchema).isEmpty() }
    }

    /** Split an invalid local action selection only when every exact tool supports that action. */
    @Synchronized
    internal fun singleActionSelectors(arguments: JsonObject): List<JsonObject> {
        if (arguments.keys.any { it !in setOf("action", "names", "query", "catalog_only") } ||
            arguments["catalog_only"] !in setOf(null, JsonPrimitive(true))
        ) {
            return emptyList()
        }
        val action = (arguments["action"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return emptyList()
        // Saved queries share one connection and must pass as a complete batch.
        // Splitting a rejected batch into individual actions loses that invariant.
        if (action == GitHubSavedQuerySelection.ACTION) return emptyList()
        val names = arguments["names"] as? JsonArray ?: ToolArgumentValidator.encodedDiscoveryNames(arguments["names"]) ?: return emptyList()
        if (names.size !in 2..12 || names.distinct().size != names.size) return emptyList()
        return names.map { name ->
            val literal = (name as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return emptyList()
            val candidate = candidates[literal]?.takeIf { it.modelVisible && literal in liveVisibleNames } ?: return emptyList()
            if (schemaProjections.project(candidate, action) == null) return emptyList()
            val selector = JsonObject(arguments + ("names" to JsonArray(listOf(name))) + ("catalog_only" to JsonPrimitive(true)))
            if (ToolArgumentValidator.errors(selector, definition.inputSchema).isNotEmpty()) return emptyList()
            selector
        }
    }

    @Synchronized
    private fun ambiguousSelection(callId: String, arguments: JsonObject): AgentToolResult? {
        val ambiguous = synchronized(this) {
            (arguments["names"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }.take(12)
                .map { it to AuthorizedToolNames.resolve(it, candidates.keys) }.filter { it.second.ambiguous }
        }
        if (ambiguous.isNotEmpty()) {
            // Local inspection can enumerate visible alternatives without
            // choosing a connection, acquiring a schema or changing the window.
            val inspect = arguments["catalog_only"] == JsonPrimitive(true) &&
                arguments.keys == setOf("names", "query", "catalog_only") &&
                (arguments["names"] as? JsonArray)?.size == 1 &&
                (arguments["query"] as? JsonPrimitive)?.content?.isNotBlank() == true
            return AgentToolResult(
                callId,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("state", if (inspect) "LOCAL_ALTERNATIVES" else "PRECHECK_REJECTED")
                        put("reason_code", "TOOL_FACADE_AMBIGUOUS")
                        put("dispatched", false)
                        put("retryable", false)
                        put("permissions_changed", false)
                        put("message", "Choose an exact current tool name. Similar names do not establish equivalent accounts, capabilities or permission scopes; repeating this selector cannot resolve the ambiguity.")
                        put(
                            "ambiguous_selectors",
                            JsonArray(
                                ambiguous.map { (requested, resolution) ->
                                    val visible = resolution.alternatives.filter { it in liveVisibleNames && candidates[it]?.modelVisible == true }
                                    buildJsonObject {
                                        put("requested_name", requested)
                                        put("alternatives", JsonArray(visible.take(4).map(::JsonPrimitive)))
                                        put("alternative_count", visible.size)
                                        put("alternatives_complete", visible.size <= 4)
                                    }
                                }
                            )
                        )
                    }
                ),
                !inspect,
                errorCode = "AMBIGUOUS_TOOL_FACADE".takeUnless { inspect },
                dispatched = false
            )
        }
        return null
    }

    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
        val arguments = canonicalArguments(arguments)
        val invalid = ToolArgumentValidator.errors(arguments, definition.inputSchema)
        if (invalid.isNotEmpty()) return ToolArgumentValidator.rejection(callId, definition.name, arguments, definition.inputSchema, invalid, catalog = this)
        ambiguousSelection(callId, arguments)?.let { return it }
        val query = (arguments["query"] as? JsonPrimitive)?.content.orEmpty().take(4096)
        val repositoryHint = RepositoryToolHint.parse(arguments)
        val names = (arguments["names"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }.take(12).map(::resolveName)
        if ("repository_hint" in arguments && (!githubMode || repositoryHint == null)) {
            return AgentToolResult(callId, ToolResultContent.Text("Repository hints require a selected GitHub chat and at least one identifier. Use feature_ids, symbols or paths, each with at most 12 unique nonblank strings of at most 256 characters."), true, errorCode = "INVALID_ARGUMENTS", dispatched = false)
        }
        if (("inventory_cursor" in arguments || "inventory_version" in arguments) && (query.isNotBlank() || names.isNotEmpty() || "action" in arguments || repositoryHint != null)) {
            return AgentToolResult(callId, ToolResultContent.Text("Use inventory_cursor alone to continue the tool inventory; query/names start a separate discovery."), true, errorCode = "INVALID_ARGUMENTS", dispatched = false)
        }
        if ("action" in arguments && names.size != 1) {
            // Never permit a multi-name selector to acquire a connection.
            return selectResult(callId, arguments)
        }
        // Selecting an action on an already-known contract is local inspection.
        // A rejected action must not open another connection simply to rediscover
        // the same contract. Explicit acquisition remains available.
        if ("action" in arguments && repositoryHint == null && arguments["catalog_only"] != JsonPrimitive(false)) {
            val local = synchronized(this) {
                val selector = names.singleOrNull()?.let(candidates::get)
                if (selector?.modelVisible == true) selectResult(callId, arguments) else null
            }
            if (local != null) return local
        }
        if (acquireCold != null && repositoryHint == null && "inventory_cursor" !in arguments && arguments["catalog_only"] != JsonPrimitive(true)) {
            // Cache exact unknown names per catalog version. Broad/empty discovery remains retryable.
            // Never suspend while holding the selection monitor.
            val key = DiscoveryKey(query.trim().lowercase(java.util.Locale.ROOT), names.sorted())
            acquisitionMutex.withLock {
                val acquisitionRevision = acquisitionState?.invoke()?.revision.orEmpty()
                val lookupVersion = discoveryVersion(acquisitionRevision)
                if (acquiredQueryKeys[key] != lookupVersion && unknownNameVersions[key] != lookupVersion) {
                    failedAcquisitionRevision = null
                    acquisitionCode = "ACQUISITION_PENDING"
                    val acquired = try {
                        acquireCold.invoke(query, names).filter { it.modelVisible }
                    } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                        acquisitionCode = "ACQUISITION_TIMED_OUT"
                        failedAcquisitionRevision = acquisitionState?.invoke()?.revision
                        throw timeout
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        acquisitionCode = "ACQUISITION_FAILED"
                        failedAcquisitionRevision = acquisitionState?.invoke()?.revision
                        throw failure
                    }
                    if (acquired.isNotEmpty()) {
                        synchronized(this) {
                            val unchangedDuringFetch = lookupVersion == discoveryVersion(acquisitionRevision)
                            // New cold contracts can enter discovery. A repeated inventory
                            // snapshot cannot revive a name removed by live authorization.
                            liveVisibleNames = liveVisibleNames + acquired.map { it.name }.filterNot(candidates::containsKey)
                            acquired.forEach {
                                val definition = acquiredDefinition(it)
                                if (selectionContractChanged(candidates[it.name], definition)) candidateRevision++
                                candidates[it.name] = definition
                            }
                            if (githubUpfront && !codeResearch) active.addAll(acquired.filter(::isGitHubTool).map { it.name })
                            // Include our own additions, but never stamp another producer's
                            // newer snapshot or a concurrent permission change as observed.
                            if (unchangedDuringFetch) {
                                acquiredQueryKeys[key] = discoveryVersion(acquisitionRevision)
                                while (acquiredQueryKeys.size > 128) acquiredQueryKeys.remove(acquiredQueryKeys.keys.first())
                            }
                        }
                    } else if (query.isBlank() && names.isNotEmpty() && names.none { synchronized(this) { it in candidates } }) {
                        unknownNameVersions[key] = lookupVersion
                        while (unknownNameVersions.size > 128) unknownNameVersions.remove(unknownNameVersions.keys.first())
                    }
                    // A short interactive wait can return before the application-owned
                    // producer. Its later result changes the revision and can be picked
                    // up in this same run without repeating unchanged discovery.
                    acquisitionCode = acquisitionState?.invoke()?.readinessCode
                }
            }
        }
        return selectResult(callId, arguments)
    }

    private fun invalidInventoryCursor(callId: String) = AgentToolResult(
        callId,
        ToolResultContent.Text("Invalid inventory_cursor; use the exact continuation_call from the preceding inventory page."),
        true,
        errorCode = "INVALID_ARGUMENTS",
        dispatched = false
    )

    private fun inventoryVersion(inventory: List<AgentToolDefinition>): String = fingerprint(
        JsonArray(
            inventory.map { tool ->
                buildJsonObject {
                    put("name", tool.name)
                    put("semantic_schema_fingerprint", ToolContractFingerprint.definition(tool))
                    put("invocation_contract_version", tool.contractVersion.toString())
                    put("dependencies", JsonArray(tool.dependsOn.sorted().map(::JsonPrimitive)))
                    put("workflow_links", workflowLinks(tool))
                }
            }
        ).toString()
    )

    private fun workflowLinks(tool: AgentToolDefinition): JsonArray = JsonArray(
        tool.workflowLinks.sortedWith(compareBy({ it.action }, { it.sourceTool }, { it.sourceAction }, { it.purpose })).map { link ->
            buildJsonObject {
                put("action", link.action)
                put("source_tool", link.sourceTool)
                put("source_action", link.sourceAction)
                put("purpose", link.purpose)
                put("source_available", link.sourceTool in candidates)
                put("relation", "optional_evidence")
            }
        }
    )

    private fun selectResult(callId: String, arguments: JsonObject): AgentToolResult = synchronized(this) {
        ambiguousSelection(callId, arguments)?.let { return@synchronized it }
        val query = (arguments["query"] as? JsonPrimitive)?.content.orEmpty().take(4096)
        val repositoryHint = RepositoryToolHint.parse(arguments)
        val names = (arguments["names"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }.take(12).map(::resolveName)
        // An action switch can change the advertised contract without adding a tool name.
        // Capture the old wire schemas before changing or restoring that selection.
        val previousActive = advertisedNames().toSet()
        val previousSchemas = presentedSchemas()
        if ("action" in arguments && names.size != 1) {
            val batch = if (githubMode) {
                GitHubSavedQuerySelection.resolve(arguments) { literal ->
                    val tool = candidates[literal]
                    literal in liveVisibleNames && tool?.modelVisible == true && schemaProjections.project(tool, GitHubSavedQuerySelection.ACTION) != null
                }
            } else {
                null
            }
            if (batch == null || batch != names) {
                // Preserve the whole request and explain the incompatible contracts.
                // Only identify tools that were already visible on this connection.
                val requested = (arguments["names"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
                val reason = when {
                    requested.any { it !in liveVisibleNames || candidates[it]?.modelVisible != true } ->
                        "Use the exact currently visible names returned by the local catalog."
                    requested.map { it.substringAfter("__", "") }.distinct().size > 1 ->
                        "Saved queries must use tools from a single connection. Inspect the contracts before selecting a connection."
                    else -> {
                        val unsupported = requested.filter { schemaProjections.project(candidates.getValue(it), GitHubSavedQuerySelection.ACTION) == null }
                        if (unsupported.isEmpty()) {
                            "The requested tools cannot share a local saved-query selection."
                        } else {
                            "No saved_query contract for ${unsupported.joinToString()}. Inspect all requested contracts locally before choosing a supported read."
                        }
                    }
                }
                return@synchronized ToolArgumentValidator.rejection(
                    callId,
                    definition.name,
                    arguments,
                    definition.inputSchema,
                    listOf(reason),
                    catalog = this
                )
            }
            for (name in batch) actionSelections[name] = contractFingerprint(candidates.getValue(name)) to GitHubSavedQuerySelection.ACTION
        } else if ("action" in arguments) {
            val action = (arguments["action"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val tool = names.singleOrNull()?.let(candidates::get)
            if (tool == null || action == null || schemaProjections.project(tool, action) == null) {
                val properties = tool?.inputSchema?.get("properties") as? JsonObject
                val actions = ((properties?.get("action") as? JsonObject)?.get("enum") as? JsonArray)?.let { declared ->
                    val supported = declared.filter { value ->
                        val name = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
                        name != null && tool != null && schemaProjections.project(tool, name) != null
                    }
                    val savedQuery = JsonPrimitive("saved_query").takeIf { tool != null && schemaProjections.project(tool, "saved_query") != null }
                    JsonArray((supported + listOfNotNull(savedQuery)).distinct())
                }
                // Suggest a casing or whitespace correction only when the declared enum
                // has a single match. The proposal is local discovery, never execution.
                val spelling = action?.trim()?.takeIf { it.isNotEmpty() }?.let { requested ->
                    actions?.singleOrNull { declared ->
                        (declared as? JsonPrimitive)?.content?.equals(requested, ignoreCase = true) == true
                    }
                }
                // A missing selector is not a request for the entire catalog.
                // Preserve the exact requested name in a local-only proposal.
                val requestedName = ((arguments["names"] as? JsonArray)?.singleOrNull() as? JsonPrimitive)
                    ?.takeIf { it.isString && it.content.isNotBlank() && it.content.length <= 160 }
                val correction = (tool?.name?.let(::JsonPrimitive) ?: requestedName)?.let { name ->
                    buildJsonObject {
                        put("tool", NAME)
                        put(
                            "arguments",
                            buildJsonObject {
                                put("names", JsonArray(listOf(name)))
                                spelling?.let { put("action", it) }
                                put("catalog_only", true)
                            }
                        )
                    }
                }
                val content = buildJsonObject {
                    put("schema", "gptmobile.arguments.v2")
                    put("operation", NAME)
                    if (tool == null) {
                        put("message", "The requested name is unavailable. Inspect the exact name locally once. If still missing, inspect a matching visible name before choosing an action or continue without this tool.")
                        put("selector_failure", "NAME_UNAVAILABLE")
                        if (requestedName != null) {
                            // Suggestions are names only. Do not change the active selection, acquire
                            // another connection, or bind the rejected action to a similar tool.
                            val matches = ranked(requestedName.content, explicitDiscovery = true)
                                .asSequence().filter { it.modelVisible && it.name in liveVisibleNames }.map { it.name }.take(3).map(::JsonPrimitive).toList()
                            if (matches.isNotEmpty()) put("visible_name_suggestions", JsonArray(matches))
                        }
                    } else {
                        put("selector_failure", "ACTION_UNAVAILABLE")
                        put(
                            "message",
                            when {
                                spelling != null -> "Use the exact action spelling in the proposed local lookup. Inspect its contract before making a separate tool call."
                                actions.isNullOrEmpty() -> "No actions can be selected for this tool. Omit action and inspect the named tool's local contract once."
                                else -> "Inspect the local contract once and select an exact value from available_actions. Stop if none matches the intended operation."
                            }
                        )
                    }
                    put("state", "PRECHECK_REJECTED")
                    put("dispatched", false)
                    put("retryable", false)
                    put("corrected_proposal_limit", if (correction == null) 0 else 1)
                    actions?.let { put("available_actions", it) }
                    correction?.let { put("correction_call", it) }
                }
                return@synchronized AgentToolResult(
                    callId,
                    ToolResultContent.Json(content),
                    true,
                    errorCode = "INVALID_ARGUMENTS",
                    dispatched = false,
                    executionReceipt = buildJsonObject {
                        put("failed_stage", "tool_precheck")
                        put("phase", "PRECHECK_REJECTED")
                        val field = if (tool == null) "names" else "action"
                        put("validation_error_count", 1)
                        put("invalid_field_count", 1)
                        put("invalid_fields", JsonArray(listOf(JsonPrimitive(field))))
                        put("validation_field_names", JsonArray(listOf(JsonPrimitive(field))))
                        put("invalid_field_classes", JsonArray(listOf(JsonPrimitive(if (tool == null) "COMPOSITE_CONSTRAINT" else "INVALID_ENUM"))))
                        put("reason_code", "TOOL_ARGUMENT_CONSTRAINT_REJECTED")
                        put("dispatched", false)
                        put("retryable", false)
                        put("requires_reconciliation", false)
                    }
                )
            }
            actionSelections[tool.name] = contractFingerprint(tool) to action
        } else {
            names.forEach(actionSelections::remove)
        }
        names.forEach(requirementActions::remove)
        if (query.isBlank() && names.isEmpty() && repositoryHint == null) {
            // Cold inventory must seed an executable window, otherwise an empty call can
            // discover tools forever while every subsequent request advertises only us.
            if (active.isEmpty() && !conversational) {
                active.addAll(
                    window(
                        ranked(taskText).filter {
                            !deferInitially(dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(it.name))
                        }
                    ).map { it.name }
                )
                discovered.addAll(active)
            }
            val inventory = candidates.values.sortedBy { it.name }
            val cursorValue = arguments["inventory_cursor"]
            val cursor = if (cursorValue == null) 0 else (cursorValue as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toIntOrNull()
            if (cursor == null) return@synchronized AgentToolResult(callId, ToolResultContent.Text("inventory_cursor must be the exact integer returned in continuation_call."), true, errorCode = "INVALID_ARGUMENTS", dispatched = false)
            if (cursor < 0) return@synchronized invalidInventoryCursor(callId)
            val version = inventoryVersion(inventory)
            val expectedVersion = (arguments["inventory_version"] as? JsonPrimitive)?.content
            if ((cursor > 0 && expectedVersion == null) || (expectedVersion != null && expectedVersion != version)) {
                val offerRestart = inventoryRestartVersions.size < 3 && inventoryRestartVersions.add(version)
                return@synchronized AgentToolResult(
                    callId,
                    ToolResultContent.Json(
                        buildJsonObject {
                            put("schema", "tools.inventory-restart.v1")
                            put("error_code", "STALE_INVENTORY")
                            put("message", if (offerRestart) "The inventory version is missing or stale. Use the exact correction_call once to restart this read." else "Inventory restart was already offered for this version or the run-wide correction limit was reached. Stop repeating stale arguments and retain partial catalog coverage.")
                            put("permissions_changed", false)
                            put("restart_offered", offerRestart)
                            if (offerRestart) {
                                put(
                                    "correction_call",
                                    buildJsonObject {
                                        put("tool", NAME)
                                        put("arguments", JsonObject(emptyMap()))
                                    }
                                )
                            }
                            put("coverage", coverage())
                        }
                    ),
                    true,
                    errorCode = "STALE_INVENTORY",
                    dispatched = false,
                    executionReceipt = buildJsonObject {
                        put("failed_stage", "inventory_pagination")
                        put("catalog_pagination_invalidated", true)
                        put("reason_code", if (expectedVersion == null) "INVENTORY_VERSION_MISSING" else "INVENTORY_VERSION_CHANGED")
                        put("retryable", false)
                        put("requires_argument_correction", offerRestart)
                        put("permissions_changed", false)
                    },
                    inventoryPaginationEvidence = ToolInventoryPaginationEvidence.capture(
                        callId,
                        arguments,
                        if (expectedVersion == null) ToolInventoryPaginationEvidence.Reason.MISSING_VERSION else ToolInventoryPaginationEvidence.Reason.VERSION_MISMATCH,
                        offerRestart
                    )
                )
            }
            if (cursor > inventory.size) return@synchronized invalidInventoryCursor(callId)
            // A restored catalog may not have its earlier in-memory offsets. A
            // version-bound resumed page is still partial until all entries have
            // been observed. Within this catalog reject unissued jumps.
            if (cursor > 0 && listedInventoryVersion == version && cursor !in issuedInventoryOffsets) {
                return@synchronized invalidInventoryCursor(callId)
            }
            // GitHub mode mounts the complete authorized GitHub catalog at admission.
            // Its compact inventory is listed in one bounded batch when possible.
            val advertisedNames = advertisedNames()
            val items = inventory.drop(cursor).take(if (githubUpfront) 256 else 12)
            val next = cursor + items.size
            if (listedInventoryVersion != version) {
                listedInventoryVersion = version
                listedInventory.clear()
                issuedInventoryOffsets.clear()
            }
            val previousListedCount = listedInventory.size
            listedInventory.addAll(items.map { it.name })
            val newlyListedCount = listedInventory.size - previousListedCount
            if (next < inventory.size) issuedInventoryOffsets.add(next)
            return@synchronized AgentToolResult(
                callId,
                ToolResultContent.Json(
                    buildJsonObject {
                        put(
                            "authorized_inventory",
                            JsonArray(
                                items.map { tool ->
                                    buildJsonObject {
                                        val schema = fingerprint(tool.inputSchema.toString())
                                        val observation = observations[tool.name]?.takeIf { it.contract == contractFingerprint(tool) }
                                        put("name", tool.name)
                                        put("description", tool.description.take(160))
                                        put("currently_advertised", tool.name in advertisedNames)
                                        put(
                                            "operational_status",
                                            if (observation == null) {
                                                "not tested"
                                            } else {
                                                "last execution ${observation.outcome}"
                                            }
                                        )
                                        observation?.let {
                                            put("observed_at_epoch_ms", it.at)
                                            val now = System.currentTimeMillis()
                                            put(
                                                "observation_freshness",
                                                if (it.at > now) {
                                                    "clock changed"
                                                } else if (now - it.at > 300_000) {
                                                    "stale"
                                                } else {
                                                    "recent"
                                                }
                                            )
                                            if (it.at <= now) put("observed_age_ms", now - it.at)
                                            put("observed_success_count", it.succeeded)
                                            put("observed_failure_count", it.failed)
                                            put("observed_unknown_count", it.unknown)
                                            it.errorCode?.let { code -> put("observed_error_code", code) }
                                        }
                                        put("schema_fingerprint", schema)
                                        failureGuidance(tool)?.let { put("recent_failure_guidance", it) }
                                        put("semantic_schema_fingerprint", ToolContractFingerprint.definition(tool))
                                        put("invocation_contract_version", tool.contractVersion.toString())
                                        put("invocation_contract_supported", tool.contractVersion.supported)
                                        val dependencies = tool.dependsOn.sorted()
                                        put("dependency_metadata", if (dependencies.isEmpty() && tool.workflowLinks.isEmpty()) "not declared" else "declared")
                                        put("declared_dependencies", JsonArray(dependencies.map(::JsonPrimitive)))
                                        put("unavailable_dependencies", JsonArray(dependencies.filterNot(candidates::containsKey).map(::JsonPrimitive)))
                                        put("workflow_links", workflowLinks(tool))
                                        omissions[tool.name]?.let { put("omission_reason", it) }
                                    }
                                }
                            )
                        )
                        put("authorized_tool_count", inventory.size)
                        put("available_next_round", JsonArray(advertisedNames.map { name -> buildJsonObject { put("name", name) } }))
                        put("catalog_unchanged", previousActive == advertisedNames && previousSchemas == presentedSchemas())
                        put("newly_advertised", JsonArray(advertisedNames.filterNot { it in previousActive }.map(::JsonPrimitive)))
                        put("inventory_version", version)
                        put("contract_version", 1)
                        put("returned", items.size)
                        put("inventory_offset", cursor)
                        put("inventory_remaining_after_page", inventory.size - next)
                        put("inventory_entries_not_yet_listed", inventory.size - listedInventory.size)
                        put("inventory_new_entries", newlyListedCount)
                        put("inventory_page_advanced", newlyListedCount > 0)
                        put("coverage", coverage())
                        acquisitionState?.invoke()?.let { put("connection_discovery", it.receipt()) }
                        put("has_more", next < inventory.size)
                        if (next < inventory.size) {
                            put(
                                "continuation_call",
                                buildJsonObject {
                                    put("tool", NAME)
                                    put(
                                        "arguments",
                                        buildJsonObject {
                                            put("inventory_cursor", next)
                                            put("inventory_version", version)
                                        }
                                    )
                                }
                            )
                        }
                        put("permissions_changed", false)
                        put(
                            "mount_policy",
                            if (githubUpfront) {
                                "AUTHORIZED_GITHUB_ON_DEMAND"
                            } else if (lookup != null) {
                                "SCOPED_GITHUB_LOOKUP"
                            } else if (scopedGitHubStatus) {
                                "SCOPED_GITHUB_STATUS"
                            } else {
                                "PROGRESSIVE_WINDOW"
                            }
                        )
                        put("note", "Observations describe dispatched calls in this run, not a live probe or a guarantee of current health. Workflow links are optional evidence relationships and never grant access. Tools outside this authorized catalog are not executable.")
                    }
                ),
                false,
                dispatched = false,
                executionReceipt = buildJsonObject {
                    put("inventory_page_advanced", newlyListedCount > 0)
                    put("inventory_new_entries", newlyListedCount)
                    put("inventory_version", version)
                    put("inventory_offset", cursor)
                }
            )
        }
        val exact = candidates[resolveName(query.trim())]
        // Discovery may reveal repository intent after an ordinary first message.
        // This raises only the schema window; runtime context and grants still apply.
        if (advancedTask(query) || names.any { it in candidates && it.contains("github", true) } || exact?.name?.contains("github", true) == true) advanced = true
        // An exact name selects that contract; shared name fragments do not expand a precise lookup.
        val undiscovered = if (repositoryHint != null || exact == null && query.isNotBlank()) ranked(query, repositoryHint, explicitDiscovery = true) else emptyList()
        val selectedFeatures = ReviewedFeatureSelection(query.ifBlank { taskText }, taskText)
        val selectedProducts = if (githubMode) IndexedFeatureToolSelection(query.ifBlank { taskText }, taskText) else null
        val found = (names.mapNotNull(candidates::get) + listOfNotNull(exact) + undiscovered).distinctBy { it.name }.take(12)
        val pinned = requiredCapabilities.mapNotNull { capability ->
            (active.mapNotNull(candidates::get) + ranked(taskText)).firstOrNull { capability in it.capabilities && !selectedFeatures.declined(it) && selectedProducts?.excludes(it) != true }
        }
        val explicit = names.mapNotNull(candidates::get) + listOfNotNull(exact)
        explicitSelections.addAll(explicit.map { it.name })
        val retained = ranked(taskText).filter { it.name in active }
        val eligible = (explicit + implementationTools + pinned + found + taskRequired + retained + active.mapNotNull(candidates::get))
            .filterNot { selectedProducts?.excludes(it) == true }
        val selected = window(eligible).distinctBy { it.name }
        active.clear()
        active.addAll(selected.map { it.name })
        explicitSelections.retainAll(active)
        val localBatch = arguments["action"] == JsonPrimitive(GitHubSavedQuerySelection.ACTION) && names.size > 1
        val handoffs = if (localBatch) names.mapNotNull(candidates::get).filter { it.name in active } else listOfNotNull(explicit.firstOrNull { it.name in active })
        if (handoffs.isNotEmpty()) {
            pendingDiscovery = handoffs.map { tool ->
                PendingDiscovery(tool.name, contractFingerprint(tool), actionSelections[tool.name]?.second)
            }
        }
        val advertisedNames = advertisedNames()
        val admitted = found.filter { it.name in advertisedNames }
        discovered.addAll(admitted.map { it.name })
        val currentEpoch = acquisitionState?.invoke()?.revision
        if (currentEpoch != acquiredActionsEpoch) acquiredActions.clear()
        acquiredActionsEpoch = currentEpoch
        for (tool in admitted) {
            val selector = (advertised(tool).inputSchema["properties"] as? JsonObject)?.get("action") as? JsonObject
            val actions = (selector?.get("enum") as? JsonArray).orEmpty() + listOfNotNull(selector?.get("const"))
            actions.filterIsInstance<JsonPrimitive>().filter { it.isString }.forEach { action ->
                acquiredActions += ActionContract(tool.name, contractFingerprint(tool), action.content)
            }
        }
        val unchanged = previousActive == advertisedNames && previousSchemas == presentedSchemas()
        val result = buildJsonObject {
            if (repositoryHint != null) {
                val contextArguments = buildJsonObject {
                    put("action", "task_context_bundle")
                    put("query", repositoryHint.terms.take(2000))
                }
                // A matching name is only a discovery hint. The current admitted
                // schema must support the exact call before it can be proposed.
                admitted.firstOrNull {
                    (it.name == "repository_graph" || it.name.startsWith("repository_graph__")) &&
                        ToolArgumentValidator.errors(contextArguments, advertised(it).inputSchema).isEmpty()
                }?.let { graph ->
                    put(
                        "repository_context_call",
                        buildJsonObject {
                            put("name", graph.name)
                            put("arguments", contextArguments)
                        }
                    )
                }
            }
            put(
                "available_next_round",
                JsonArray(
                    admitted.map { tool ->
                        buildJsonObject {
                            put("name", tool.name)
                            put("description", advertised(tool).description.take(800))
                            failureGuidance(tool)?.let { put("recent_failure_guidance", it) }
                            selectedFeatures.route(tool.name)?.let { feature ->
                                put("feature_id", feature.id)
                                put("expected_evidence", feature.proof)
                            }
                        }
                    }
                )
            )
            put("schema_budget_excluded", JsonArray(found.filterNot { it.name in advertisedNames }.map { JsonPrimitive(it.name) }))
            put("schema_token_allowance", schemaAllowance)
            put("schema_allowance_scope", "OPTIONAL_SCHEMA_WINDOW")
            put("schema_allowance_is_wire_limit", false)
            put(
                "required_schema_policy",
                if (stableNames.isNotEmpty()) {
                    "GITHUB_AUTHORIZED_SCHEMAS_UPFRONT"
                } else if (githubUpfront && upfrontEngineering.isNotEmpty()) {
                    "GITHUB_ENGINEERING_SCHEMAS_UPFRONT"
                } else if (githubUpfront) {
                    "GITHUB_OPERATION_SCHEMAS_ON_DEMAND"
                } else if (lookup != null) {
                    "SCOPED_GITHUB_LOOKUP_WITH_AUTHORIZED_DISCOVERY"
                } else if (scopedGitHubStatus) {
                    "SCOPED_GITHUB_STATUS_WITH_AUTHORIZED_DISCOVERY"
                } else {
                    "REQUEST_REQUIRED_SCHEMAS_FIRST"
                }
            )
            put("wire_schema_estimate_tokens", (advertisedNames.mapNotNull(candidates::get) + definition).sumOf { schemaTokens(advertised(it)).toLong() })
            put("selected_actions", JsonObject(advertisedNames.mapNotNull { name -> actionSelections[name]?.takeIf { it.first == candidates[name]?.let(::contractFingerprint) }?.let { name to JsonPrimitive(it.second) } }.toMap()))
            put("wire_context_budget_enforced", true)
            put("selection_policy", "Explicitly requested capabilities receive priority; other authorized capabilities remain discoverable. Availability still requires the next request's context admission. Executable permissions are unchanged.")
            // A deferred native directory has no connection-state callback. Its
            // own acquisition state still means unknown, not disabled or absent.
            val readiness = acquisitionReadinessCode()
            val incompleteDiscovery = readiness != null
            val acquisitionAvailable = !localBatch && acquireCold != null && arguments["catalog_only"] == JsonPrimitive(true) && readiness in setOf("ACQUISITION_PENDING", "ACQUISITION_TIMED_OUT")
            readiness?.let { put("acquisition_readiness", it) }
            put(
                "availability_note",
                when (readiness) {
                    "ACQUISITION_PENDING" -> "The authorized catalog has not finished loading. A missing name is not proof of a disabled permission or absent tool. Ready authorized tools remain usable; discovery does not grant permissions."
                    "ACQUISITION_TIMED_OUT" -> "Catalog acquisition timed out before availability was established. This is a readiness timeout, not a failed search or crawler execution. Ready authorized tools remain usable."
                    "ACQUISITION_FAILED" -> "Authorized catalog acquisition failed. Inspect the retained discovery failure and its recovery condition before retrying; ready authorized tools remain usable. A missing name is not proof that the selected server has no such tool."
                    else -> "Unknown names are not in the authorized catalog. Enable/configure the relevant connection or permission before discovery; schema admission alone cannot grant access."
                }
            )
            if (acquisitionAvailable) {
                put("acquisition_required", true)
                put(
                    "acquisition_call",
                    buildJsonObject {
                        put("tool", definition.name)
                        put(
                            "arguments",
                            buildJsonObject {
                                put("query", query.ifBlank { taskText.take(4096) })
                                put("catalog_only", false)
                            }
                        )
                    }
                )
            }
            put("unknown_names", JsonArray(names.filterNot(candidates::containsKey).map(::JsonPrimitive)))
            if (names.any { it !in candidates }) {
                put(
                    "unknown_name_recovery",
                    if (acquisitionAvailable) {
                        "This was passive inspection. Use acquisition_call once for the authorized lookup; preserve its readiness outcome instead of concluding that the tool is disabled."
                    } else if (incompleteDiscovery) {
                        "Inspect the retained acquisition failure or connection_discovery. Retry after the relevant connection's state changes; do not repeat discovery while the same acquisition or recovery backoff is pending."
                    } else {
                        "These names are absent from this authorized catalog. Choose exact names from discovery; do not repeat unchanged unknown-name requests. Retry only after the catalog changes."
                    }
                )
            }
            put("authorized_tool_count", candidates.size)
            put("remaining_tool_count", candidates.size - discovered.count { it in candidates })
            put("advertised_tool_count", advertisedNames.size)
            put("coverage", coverage())
            acquisitionState?.invoke()?.let { put("connection_discovery", it.receipt()) }
            put("catalog_unchanged", unchanged)
            put("newly_advertised", JsonArray(advertisedNames.filterNot { it in previousActive }.map(::JsonPrimitive)))
            if (unchanged) {
                put(
                    "next_step",
                    if (acquisitionAvailable) {
                        "This was passive catalog inspection. Use acquisition_call once to load the authorized capability; repeating this passive snapshot cannot establish that it is unavailable."
                    } else if (incompleteDiscovery) {
                        "Readiness is incomplete. Inspect its retained reason and use ready authorized tools; do not repeat unchanged discovery or claim the missing capability was tested."
                    } else {
                        "No new schemas became available. Use an advertised tool or produce a partial answer; do not repeat this identical discovery."
                    }
                )
            }
        }
        AgentToolResult(callId, ToolResultContent.Json(result), false, dispatched = false)
    }

    @Synchronized
    private fun resolveName(name: String): String = AuthorizedToolNames.resolve(name, candidates.keys).name ?: name

    private fun window(ordered: List<AgentToolDefinition>): List<AgentToolDefinition> {
        var tokens = 256L
        val selected = mutableListOf<AgentToolDefinition>()
        omissions.clear()
        val admittedFamilies = mutableSetOf<Pair<String, String>>()
        val eligible = (listOfNotNull(candidates["read_recovery_context"]) + ordered).distinctBy { it.name }
        fun familyOf(tool: AgentToolDefinition): Pair<String, String> {
            val operation = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(tool.name) ?: tool.name
            return operation to tool.name.substringAfter("__", "")
        }
        val alternatives = eligible.groupBy(::familyOf)
        for (tool in eligible) {
            val family = familyOf(tool)
            if (family in admittedFamilies) continue
            // An individual authorized GitHub schema may exceed the soft discovery
            // window. Hard provider context admission still precedes all dispatch.
            val cost = schemaTokens(presented(tool))
            val singleGitHubContract =
                contextCeilingTokens == null &&
                    (githubMode || integrationPreset) &&
                    isGitHubTool(tool) &&
                    selected.all { it.name == "read_recovery_context" } &&
                    (
                        tool.name in explicitSelections ||
                            pendingDiscovery.any { it.name == tool.name } ||
                            alternatives[family].orEmpty().none { sibling ->
                                sibling.name != tool.name && tokens + schemaTokens(presented(sibling)) <= schemaAllowance
                            }
                        )
            val reason = when {
                cost + 256 > schemaAllowance && !singleGitHubContract -> "SCHEMA_TOO_LARGE"
                selected.size >= toolAllowance -> "TOOL_COUNT_WINDOW"
                tokens + cost > schemaAllowance && !singleGitHubContract -> "SCHEMA_WINDOW_BUDGET"
                else -> null
            }
            if (reason == null) {
                tokens += cost
                selected += tool
                admittedFamilies += family
            } else {
                omissions[tool.name] = reason
            }
        }
        return selected
    }

    private fun ranked(query: String, repositoryHint: RepositoryToolHint? = null, explicitDiscovery: Boolean = false): List<AgentToolDefinition> {
        if (!proactiveSelection && !explicitDiscovery) return emptyList()
        val needle = query.lowercase(java.util.Locale.ROOT).trim()
        val words = Regex("[\\p{L}\\p{N}]+").findAll(needle).map { it.value }.filter { it.length > 2 && it !in STOP_WORDS }.toSet()
        // An explicit catalog lookup is distinct from task initialization even when
        // the provider repeats the original task text verbatim.
        val explicitPullLookup = explicitDiscovery &&
            Regex("\\bgithub\\b").containsMatchIn(needle) &&
            Regex("\\b(?:prs?|pull requests?)\\b").containsMatchIn(needle)
        val github = if (IntelligenceIntent.from(query, selectedRepository = githubMode).repository ||
            repositoryHint != null ||
            explicitPullLookup ||
            (explicitDiscovery || query != taskText) &&
            dev.chungjungsoo.gptmobile.data.agent.tool.isGitHubTask(query)
        ) {
            val requested = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.taskTools(query)
            requested + (if (explicitPullLookup) setOf("github_pr") else emptySet()) +
                (if (githubMode && repositoryHint != null) RepositoryToolHint.readOperations else emptySet())
        } else {
            emptySet()
        }
        val features = if (query == taskText) taskFeatureSelection else ReviewedFeatureSelection(query, taskText)
        val products = when {
            !githubMode || scopedRead || integrationPreset -> null
            query == taskText -> namedProducts
            GitHubLookupRoute.from(query) != null || dev.chungjungsoo.gptmobile.data.github.GitHubStatusRequest.matches(query) -> null
            else -> IndexedFeatureToolSelection(query, taskText)
        }
        val sourceOnly = githubMode && (codeResearch || repositoryHint != null || dev.chungjungsoo.gptmobile.data.github.GitHubCodeResearch.matches(query))
        val objective = ObjectiveToolRanking(query)
        val relevance = mutableMapOf<String, Int>()
        return candidates.values.map { tool ->
            val name = tool.name.lowercase(java.util.Locale.ROOT)
            val description = tool.description.take(1024).lowercase(java.util.Locale.ROOT)
            val operation = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(name)
            val sourceFamily = if (sourceOnly && AgentToolCapability.GITHUB in tool.capabilities && dev.chungjungsoo.gptmobile.data.github.GitHubMcpRepositoryTool.isReadOnlyOperation(name.substringAfterLast("__"))) {
                dev.chungjungsoo.gptmobile.data.agent.tool.GitHubProviderPolicy.equivalent(name)
            } else {
                operation
            }
            val score = when {
                features.declined(tool) || products?.excludes(tool) == true -> 0
                githubMode && repositoryHint != null && (name == "repository_graph" || name.startsWith("repository_graph__")) -> 1100
                sourceOnly && sourceFamily in RepositoryToolHint.readOperations -> 1050
                sourceOnly -> 0
                name == needle -> 10000
                products?.selects(tool) == true -> 1200 + words.count { it in name }
                operation != null -> if (operation in github) 1000 - github.indexOf(operation) else 0
                github.isNotEmpty() && "github" in name -> 900
                // A GitHub discovery can be more specific than the original turn. Generic
                // words such as "status" must not pull in Health or unrelated web tools.
                features.route(name) != null -> 650 + words.count { it in name }
                github.isNotEmpty() || products?.hasNamedProduct == true -> 0
                tool.capabilities.any { it in requiredCapabilities } -> 500
                needle.isNotEmpty() && needle in name -> 100
                else -> words.sumOf { word -> (if (word in name) 8 else 0) + (if (word in description) 1 else 0) }
            }
            tool to score
        }.filter { it.second > 0 }.sortedWith(compareByDescending<Pair<AgentToolDefinition, Int>> { it.second }.thenByDescending { relevance.getOrPut(it.first.name) { objective.relevance(it.first) } }.thenByDescending { reliability[it.first.name] ?: 50 }.thenBy { it.first.name }).map { it.first }
    }

    companion object {
        private fun fingerprint(value: String): String = java.security.MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        const val NAME = "discover_available_tools"
        const val INITIAL_TOOLS = 8
        const val MAX_TOOLS = 16
        private val STOP_WORDS = setOf("the", "and", "for", "this", "that", "with", "please", "can", "could", "use", "help", "what", "how", "all", "work", "continue")

        // Leaves room for the discovery schema and source content in the parent request planner.
        const val SCHEMA_TOKEN_ALLOWANCE = 2_000
        const val MAX_SCHEMA_TOKEN_ALLOWANCE = 6_000

        // Do not spend an unknown/small provider's entire budget advertising tools.
        // The remaining capacity funds system instructions, prompt, completion and receipts.
        private fun contextSchemaAllowance(ceiling: Int?): Int =
            ceiling?.takeIf { it > 0 }?.let { (it / 3).coerceAtLeast(128) } ?: Int.MAX_VALUE
        private fun advancedTask(task: String): Boolean =
            dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.taskTools(task).isNotEmpty() || Regex("(?iu)\\b(research|study|studies|papers)\\b").containsMatchIn(task)
        internal fun schemaTokens(tool: AgentToolDefinition): Int = UniversalToolRegistry.schemaTokens(tool)
        internal fun isGitHubTool(tool: AgentToolDefinition): Boolean = AgentToolCapability.GITHUB in tool.capabilities || tool.name.split("__").any { it == "github" || it.startsWith("github_") || it in setOf("repository_graph", "repository_workspace", "gitmcp") }
        fun create(
            definitions: List<AgentToolDefinition>,
            task: String,
            initialNames: Set<String>? = null,
            githubMode: Boolean = false,
            contextCeilingTokens: Int? = null
        ): ProgressiveToolCatalog? =
            if (
                definitions.any { it.name == NAME } ||
                definitions.none { !it.modelVisible || dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.operationName(it.name) != null || githubMode && AgentToolCapability.GITHUB in it.capabilities } &&
                definitions.size <= INITIAL_TOOLS &&
                definitions.sumOf { schemaTokens(it).toLong() } <= minOf(SCHEMA_TOKEN_ALLOWANCE, contextSchemaAllowance(contextCeilingTokens))
            ) {
                null
            } else {
                ProgressiveToolCatalog(definitions, task, initialNames, githubMode = githubMode, contextCeilingTokens = contextCeilingTokens)
            }
    }
}

/** Carry only this run's local catalog through trusted provenance and budget wrappers. */
internal interface ProgressiveCatalogCarrier {
    val progressiveCatalog: ProgressiveToolCatalog?
}

internal fun AgentTool.argumentCatalog(): ProgressiveToolCatalog? = this as? ProgressiveToolCatalog
    ?: (this as? ProgressiveCatalogCarrier)?.progressiveCatalog

// Schema projection must not erase the provider's authority, receipt completion or recovery policy.
internal fun AgentProviderSession.withToolCatalog(catalog: ProgressiveToolCatalog): AgentProviderSession = object : AgentProviderSession by this@withToolCatalog {
    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> {
        val selected = catalog.selected(tools, exchanges, observeAuthorization = false)
        catalog.recordSelection(tools, selected)
        return this@withToolCatalog.streamRound(selected, exchanges).map { event ->
            if (event is ProviderEvent.RequestConfigured) event.copy(advertisedToolCount = selected.count { it.modelVisible }) else event
        }
    }
}
