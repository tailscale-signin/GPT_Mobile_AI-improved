package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.GitHubActionSchema
import dev.chungjungsoo.gptmobile.data.agent.GitHubCiInvestigationRecovery
import dev.chungjungsoo.gptmobile.data.agent.ProgressiveToolCatalog
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator
import dev.chungjungsoo.gptmobile.data.agent.ToolContractFingerprint
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Exact admission inventories describe a missing capability; they never enable a disabled tool. */
internal object GitHubCapabilityReadiness {
    const val FEATURE = "CAPABILITY_READINESS_EVIDENCE_V1"
    val observations = setOf("CATALOG_NO_GITHUB_CAPABILITIES", "CATALOG_CAPABILITIES_NOT_ADVERTISED", "CATALOG_EXECUTOR_NOT_BOUND", "CATALOG_ACQUISITION_INCOMPLETE", "CATALOG_CAPABILITIES_ADVERTISED")
    val countFields = setOf("github_authorized_tool_count", "github_advertised_tool_count", "github_executable_tool_count")

    // Decision cards and discovery directories are not repository operations.
    private fun executable(tool: AgentToolDefinition): Boolean = tool.modelVisible &&
        tool.name.substringBefore("__") != "github_decide" &&
        tool.name != ProgressiveToolCatalog.NAME &&
        (ProgressiveToolCatalog.isGitHubTool(tool) || tool.name.isGatewayRepositoryTool())

    fun hasExecutableOperations(tools: List<AgentToolDefinition>): Boolean = tools.any(::executable)

    /**
     * Explicit local catalog selection is not a repository observation. A remote
     * read, mutation, unknown call or previous probe retains its own recovery policy.
     */
    fun onlyLocalCatalogHistory(exchanges: List<AgentToolExchange>): Boolean = exchanges.all { exchange ->
        exchange.calls.isNotEmpty() &&
            exchange.calls.size == exchange.results.size &&
            exchange.calls.map { it.callId }.distinct().size == exchange.calls.size &&
            exchange.calls.all { call ->
                call.name == ProgressiveToolCatalog.NAME &&
                    call.arguments["catalog_only"] == JsonPrimitive(true) &&
                    "repository_hint" !in call.arguments &&
                    call.arguments.keys.all { it in setOf("query", "names", "catalog_only", "action", "inventory_cursor", "inventory_version") } &&
                    exchange.results.count { it.callId == call.callId && !it.isError && !it.sharedResult } == 1
            }
    }

    private const val PROBE_PREFIX = "github-session-preflight-"
    private val accessBlockers = setOf(
        "AUTH_REQUIRED", "GITHUB_AUTHORIZATION_UNVERIFIED", "GITHUB_AUTHENTICATION_REQUIRED",
        "PERMISSION_DENIED", "PERMISSION_REVOKED", "GITHUB_ENDPOINT_PERMISSION_REQUIRED",
        "GITHUB_SSO_REQUIRED", "GITHUB_FORBIDDEN_UNKNOWN", "GITHUB_NOT_FOUND_OR_INACCESSIBLE",
        "GITHUB_REPOSITORY_UNAVAILABLE", "GITHUB_REF_UNAVAILABLE"
    )

    /** Plan a single read from trusted native selection metadata, never from model prose. */
    /**
     * [request] lets profiles that start a question together share one check. A status question and a change
     * keep their own live check, because the answer or the write depends on it.
     */
    fun statusProbe(tools: List<AgentToolDefinition>, request: String = ""): ProviderEvent.ToolCall? {
        val contexts = tools.filter {
            it.modelVisible &&
                GitHubOperationTool.operationName(it.name) == "github_context" &&
                it.githubSelectedRepository?.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) == true &&
                !it.githubSelectedRef.isNullOrBlank()
        }.groupBy { Triple(it.name.substringAfter("__", ""), it.githubSelectedRepository, it.githubSelectedRef) }
        val selected = contexts.values.singleOrNull() ?: return null
        for (tool in selected.sortedBy { !it.name.substringBefore("__").endsWith("_inspect") }) {
            val repository = requireNotNull(tool.githubSelectedRepository)
            val args = buildJsonObject {
                put("action", "status")
                put("owner", repository.substringBefore('/'))
                put("repo", repository.substringAfter('/'))
                put("ref", requireNotNull(tool.githubSelectedRef))
                put("verify_live", true)
            }
            val projected = GitHubActionSchema.project(tool, "status") ?: continue
            if (ToolArgumentValidator.errors(args, projected.inputSchema).isNotEmpty()) continue
            return ProviderEvent.ToolCall(
                PROBE_PREFIX + GitHubEvidenceBook.digest(tool.name + args.toString()).take(24),
                tool.name,
                args,
                localReadReason = "INITIAL_STATUS_OBSERVATION".takeIf { shareable(request) }
            )
        }
        return null
    }

    private fun shareable(request: String): Boolean = request.isNotBlank() &&
        !GitHubStatusRequest.matches(request) &&
        !GitHubRequestCompletion.requestsExecution(request) &&
        !Regex("(?i)\\b(?:independent(?:ly)?|separately|recheck|refresh|reverify)\\b").containsMatchIn(request)

    /** Only the current probe's typed result can stop dependent acquisition. */
    fun probeFailure(exchange: AgentToolExchange, automaticCall: ProviderEvent.ToolCall? = null): ProviderEvent.Failed? {
        val call = exchange.calls.singleOrNull() ?: return null
        if (automaticCall != null && (automaticCall.callId != call.callId || automaticCall.name != call.name || automaticCall.arguments != call.arguments)) return null
        val nativeProbe = call.callId.startsWith(PROBE_PREFIX)
        val ciProbe = automaticCall != null && GitHubCiInvestigationRecovery.isAutomaticRead(call)
        if ((!nativeProbe && !ciProbe) ||
            GitHubOperationTool.operationName(call.name) != "github_context" ||
            call.arguments["action"] != JsonPrimitive("status") ||
            call.arguments["verify_live"] != JsonPrimitive(true)
        ) {
            return null
        }
        val result = exchange.results.singleOrNull()?.takeIf { it.callId == call.callId } ?: return null
        val code = result.errorCode?.takeIf { it in accessBlockers && result.isError && !result.sharedResult } ?: return null
        val guidance = when (code) {
            "GITHUB_AUTHORIZATION_UNVERIFIED", "GITHUB_AUTHENTICATION_REQUIRED" -> "Verify the selected connection and its credential readiness. This failure alone does not establish remote credential rejection."
            else -> GitHubFailurePolicy.recoveryHint(code)
        }
        return ProviderEvent.Failed(
            "GitHub repository access preflight did not pass ($code). $guidance The probe receipt and unfinished task remain saved; dependent repository acquisition is paused.",
            errorCode = code,
            taskOutcome = "BLOCKED",
            failureDetails = buildJsonObject {
                put("failed_stage", "tool_readiness")
                put("dispatched", result.dispatched)
                put(
                    "repository_authorization_state",
                    when {
                        !result.dispatched -> "UNTESTED_BY_PREFLIGHT"
                        code in setOf("GITHUB_FORBIDDEN_UNKNOWN", "GITHUB_ENDPOINT_PERMISSION_REQUIRED", "GITHUB_SSO_REQUIRED") -> "DENIED_FOR_OPERATION"
                        else -> "UNCONFIRMED"
                    }
                )
                put("resume_from_checkpoint", true)
                put("permission_bypass_allowed", false)
                put("retryable", false)
                put("recovery_action", "RETRY_AFTER_CONFIGURATION_CHANGE")
            }
        )
    }

    /** Local admission evidence. Historical snapshots can diagnose a change but cannot enable a call. */
    fun snapshot(
        binding: String,
        authorized: List<AgentToolDefinition>,
        executors: List<AgentToolDefinition>,
        advertised: List<AgentToolDefinition>
    ): JsonObject {
        fun contracts(tools: List<AgentToolDefinition>, wire: Boolean): JsonArray = JsonArray(
            tools.filter(::executable).map { tool ->
                buildJsonObject {
                    put("operation", tool.name)
                    put("contract", ToolContractFingerprint.definition(tool))
                    put("version", tool.contractVersion.toString())
                    tool.githubSelectedRepository?.let { put("repository", it) }
                    tool.githubSelectedRef?.let { put("ref", it) }
                    if (wire) put("schema", GitHubEvidenceBook.digest(tool.inputSchema.toString()))
                }
            }.distinct().sortedBy { it.toString() }
        )
        val records = buildJsonObject {
            put("schema", "github.capability-snapshot.v1")
            put("binding", binding)
            put("authorized", contracts(authorized, false))
            put("executable", contracts(executors, false))
            put("advertised", contracts(advertised, true))
        }
        return JsonObject(records + ("digest" to JsonPrimitive(GitHubEvidenceBook.digest(records.toString()))))
    }

    /** A round may be served locally. Only a provider event can supply its invocation identity. */
    fun roundEvidence(snapshot: JsonObject, round: Int, invocationId: String? = null): JsonObject {
        val identity = buildJsonObject {
            put("schema", "github.capability-round.v1")
            put("binding", snapshot.getValue("binding"))
            put("inventory_digest", snapshot.getValue("digest"))
            put("round", round)
            put("stage", if (invocationId == null) "SESSION_INPUT" else "OBSERVED_INVOCATION")
            invocationId?.let { put("invocation_sha256", GitHubEvidenceBook.digest(it)) }
        }
        return JsonObject(identity + ("digest" to JsonPrimitive(GitHubEvidenceBook.digest(identity.toString()))))
    }

    fun initialFailure(
        advertised: List<AgentToolDefinition>,
        authorized: List<AgentToolDefinition>,
        executors: List<AgentToolDefinition> = authorized,
        acquisition: String? = null,
        binding: String? = null
    ): ProviderEvent.Failed? {
        if (hasExecutableOperations(executors)) return null
        // A real authorized discovery route may still recover a cold catalog.
        if (advertised.any { it.modelVisible && it.name == ProgressiveToolCatalog.NAME }) return null
        val incomplete = acquisition?.takeIf { it in setOf("ACQUISITION_PENDING", "ACQUISITION_FAILED", "ACQUISITION_TIMED_OUT") }
        val known = hasExecutableOperations(authorized) || hasExecutableOperations(advertised)
        val reason = when {
            known -> "CATALOG_EXECUTOR_NOT_BOUND"
            incomplete != null -> "CATALOG_ACQUISITION_INCOMPLETE"
            else -> "CATALOG_NO_GITHUB_CAPABILITIES"
        }
        val evidence = observe(advertised, authorized, reason)
        return ProviderEvent.Failed(
            guidance(reason),
            errorCode = when {
                known -> "REQUIRED_TOOL_EXECUTOR_UNAVAILABLE"
                incomplete != null -> "REQUIRED_TOOL_$incomplete"
                else -> "REQUIRED_TOOL_CAPABILITY_UNAVAILABLE"
            },
            taskOutcome = "BLOCKED",
            failureDetails = buildJsonObject {
                evidence.forEach { (key, value) -> put(key, value) }
                binding?.let { put("capability_snapshot_digest", snapshot(it, authorized, executors, advertised).getValue("digest")) }
                put("github_executable_tool_count", executors.filter(::executable).distinctBy { it.name }.size)
                put("failed_stage", "tool_readiness")
                put("failure_origin", "APPLICATION")
                put("dispatched", false)
                put("remote_acceptance", "NO")
                put("resume_from_checkpoint", true)
                put("permission_bypass_allowed", false)
                put("retryable", incomplete == "ACQUISITION_TIMED_OUT")
                put("recovery_action", if (known || incomplete != null) "REFRESH_TOOL_CATALOG" else "RETRY_AFTER_CONFIGURATION_CHANGE")
            }
        )
    }

    fun observe(advertised: List<AgentToolDefinition>, authorized: List<AgentToolDefinition>, catalogObservation: String?): JsonObject {
        fun count(tools: List<AgentToolDefinition>) = tools.filter(::executable).distinctBy { it.name }.size
        val allowed = count(authorized)
        val exposed = count(advertised)
        // No directory can expose an empty admitted inventory. Report that local
        // prerequisite first instead of suggesting a remote authorization failure
        // or merely reloading schemas that were never available in this round.
        val observation = when {
            catalogObservation == "CATALOG_TOOL_NOT_EXPOSED" && allowed == 0 && exposed == 0 -> "CATALOG_NO_GITHUB_CAPABILITIES"
            catalogObservation != null -> catalogObservation
            exposed > 0 -> if (allowed > 0) "CATALOG_CAPABILITIES_ADVERTISED" else "CATALOG_EXECUTOR_NOT_BOUND"
            allowed == 0 -> "CATALOG_NO_GITHUB_CAPABILITIES"
            else -> "CATALOG_CAPABILITIES_NOT_ADVERTISED"
        }
        return buildJsonObject {
            put("github_prerequisite_observation", observation)
            put(
                "github_inventory_state",
                if (observation == "CATALOG_ACQUISITION_INCOMPLETE") {
                    "ACQUISITION_INCOMPLETE"
                } else if (observation == "CATALOG_EXECUTOR_NOT_BOUND") {
                    "EXECUTOR_NOT_BOUND"
                } else if (allowed == 0) {
                    "ABSENT_FROM_SELECTED_INVENTORY"
                } else if (exposed == 0) {
                    "AUTHORIZED_SCHEMA_NOT_EXPOSED"
                } else {
                    "ADVERTISED"
                }
            )
            put("repository_authorization_state", "UNTESTED_BY_INVENTORY")
            put("github_authorized_tool_count", allowed)
            put("github_advertised_tool_count", exposed)
        }
    }

    fun blockerCode(evidence: JsonObject): String = when (evidence["github_inventory_state"]) {
        JsonPrimitive("AUTHORIZED_SCHEMA_NOT_EXPOSED"), JsonPrimitive("ADVERTISED") -> "REQUIRED_TOOL_SCHEMA_UNAVAILABLE"
        JsonPrimitive("EXECUTOR_NOT_BOUND") -> "REQUIRED_TOOL_EXECUTOR_UNAVAILABLE"
        else -> "REQUIRED_TOOL_CAPABILITY_UNAVAILABLE"
    }

    fun guidance(observation: String?): String = when (observation) {
        "CATALOG_EXECUTOR_NOT_BOUND" -> "The selected GitHub operations have no active executor for this request. Refresh the selected connection and resume the saved task."
        "CATALOG_ACQUISITION_INCOMPLETE" -> "Discovery of the selected connection is incomplete. Resume after its catalog is available."
        "CATALOG_TOOL_NOT_EXPOSED" -> "The authorized tool catalog is not exposed in this round. Review the selected GitHub connection and enabled tools, then resume the saved task."
        "CATALOG_INITIAL_REQUEST_UNAVAILABLE" -> "The GitHub catalog could not prepare its initial discovery request. Review connection readiness, then resume the saved task."
        "CATALOG_NO_GITHUB_CAPABILITIES" -> "No GitHub operations are available in the selected profile/chat tool inventory. Review the profile's tool switches, the chat's GitHub tool selection, and the selected GitHub connection, then resume the saved task. This admission check did not dispatch a GitHub operation, so repository authorization remains untested by this check. In Settings, open Integrations or GitHub workspace connection setup; enable the intended connection and profile/chat tools, verify access, then resume the saved task. Alternatively, start a separate request with Analyze GitHub evidence offline: followed by a sanitized git status, diff, or CI log (include commit SHA and run/attempt/job IDs if known). Supplied material supports analysis without repository calls, not live verification or remote changes. The selected AI provider still receives your prompt; remove secrets before sending. To check access yourself, run `gh auth status` locally and confirm the repository and branch. For offline evidence, use `git branch --show-current`, `git log --oneline -10`, `gh pr list --state open`, `gh pr diff PR_NUMBER`, or `gh run view RUN_ID --log-failed`. Replace the placeholders with the actual identifiers and share only sanitized output."
        else -> "Authorized GitHub operations are missing from this round's tool inventory. Reload the selected connection's tools, then resume the saved task."
    }

    fun validValue(key: String, value: JsonElement): JsonElement? = (value as? JsonPrimitive)?.takeIf {
        key in countFields && !it.isString && it.intOrNull in 0..16_000_000
    }
}
