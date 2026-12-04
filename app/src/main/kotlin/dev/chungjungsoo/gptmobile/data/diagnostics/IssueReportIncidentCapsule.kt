Warning: truncated output (original token count: 16880)
Total output lines: 735

package dev.chungjungsoo.gptmobile.data.diagnostics

import android.database.sqlite.SQLiteConstraintException
import dev.chungjungsoo.gptmobile.data.database.ToolEventPersistenceFailure
import dev.chungjungsoo.gptmobile.data.github.GitHubAcceptanceExplanation
import dev.chungjungsoo.gptmobile.data.github.GitHubAcceptancePublicationEvidence
import dev.chungjungsoo.gptmobile.data.github.GitHubCapabilityReadiness
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Versioned, closed incident evidence. It describes observations and never authorizes a retry. */
internal object IssueReportIncidentCapsule {
    const val CLAIM_REPAIR_FEATURE = "CLAIM_EXTRACTION_REPAIR_EVIDENCE_V1"
    val claimRepairStages = setOf("REQUIREMENT_IDS", "CLAIM_INDEXES", "ACCEPTANCE_MAP", "ACCEPTANCE_RECEIPTS")
    val claimRepairCodes = setOf("GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED", "GITHUB_EXTRACTION_REPAIR_STATE_INVALID", "GITHUB_EXTRACTION_INPUT_LIMIT")
    val claimRepairActions = setOf("REVIEW_EXTRACTION_CONTRACT_BEFORE_NEW_ATTEMPT", "INSPECT_SAVED_EXTRACTION_STATE", "UPDATE_EXTRACTION_INPUT_CAPACITY")
    val phases = IssueReportContext.stages + setOf("acceptance_verification", "review_comparison", "approval", "model_preparation", "unknown")
    val actions = setOf(
        "context", "headers", "list", "search", "branches", "commits", "compare", "diff", "files", "file", "tree", "read", "resolve_ref",
        "comments", "history", "reviews", "threads", "checks", "status", "run", "runs", "jobs", "logs", "artifacts", "workflows",
        "create", "update", "close", "reopen", "comment", "create_pull_request", "create_issue", "update_issue", "update_pull_request",
        "merge", "review", "submit_review", "resolve_thread", "rerun", "cancel", "dispatch", "download", "definitions", "capabilities",
        "agent_merge_status", "agent_merge_enable", "agent_merge_update", "agent_merge_disable",
        "continue", "task_status", "verify", "checkpoint", "snapshot", "selection", "catalog", "releases", "tags", "labels", "milestones"
    )
    val fieldNames = setOf(
        "action", "connection_id", "connection_uid", "owner", "repo", "repository", "repository_id", "repository_full_name",
        "issue_number", "pull_number", "pr_number", "pull_request_number", "number", "title", "body", "state", "state_reason", "labels",
        "assignees", "milestone", "head", "base", "ref", "sha", "base_sha", "head_sha", "branch", "path", "paths", "content", "message",
        "draft", "maintainer_can_modify", "merge_method", "commit_title", "commit_message", "expected_updated_at", "event", "comments", "line", "side",
        "start_line", "end_line", "max_lines", "start_offset", "ranges", "evidence_id", "start_side", "commit_id", "in_reply_to", "thread_id", "review_id", "comment_id", "run_id", "job_id", "workflow_id",
        "check_run_id", "artifact_id", "release_id", "tag_name", "query", "q", "sort", "order", "direction", "page", "per_page", "limit",
        "cursor", "after", "view_cursor", "index_cursor", "search_id", "view_id", "operation", "operation_id", "model", "schema", "schema_version",
        "includeLinks", "includeDomains", "excludeDomains", "extractDocument", "documentPageStart", "documentPageLimit", "documentTextOffset", "expectedDocumentSha256",
        "url", "download_url", "accept", "since", "until", "filter", "status", "conclusion", "inputs", "files", "encoding", "recursive", "names", "inventory_cursor", "inventory_version", "catalog_only"
    )
    val dispatchPolicyFields = setOf("dispatch_policy_sections", "dispatch_policy_stage", "dispatch_policy_resume_required")
    private val policySections = setOf("PROFILE", "BUDGET", "SPEND", "TOOLS", "MCP", "PERMISSIONS", "ASSIST", "DELEGATION", "RESEARCH", "GATEWAY", "GITHUB", "REASONING", "ENGINEERING", "PRIVACY")
    private val policyStages = setOf("provider_admission", "tool_precheck", "tool_dispatch", "tool_execution", "delivery", "verification")

    /** Serialized production policy/profile keys only; never scope IDs or settings values. */
    val policyFieldNames = setOf(
        "profileBehavior.delegationEnabled", "profileBehavior.delegationCloudPermission", "profileBehavior.crawlersEnabled", "profileBehavior.crawlerToolIds", "profileBehavior.maxCrawlPages", "profileBehavior.toolPluginStates", "profileBehavior.researchDepthOverride", "profileBehavior.researchEnabledOverride", "profileBehavior.academicSourcesAllowed",
        "githubProfileOverride.webSearch", "githubProfileOverride.githubTools", "githubProfileOverride.engineeringMode", "githubProfileOverride.maximumContext", "githubProfileOverride.contextVariant", "githubProfileOverride.engineeringMemory", "githubProfileOverride.allowCloudEngineeringMemory", "githubProfileOverride.workflowPreset", "githubProfileOverride.quickWorkflows", "githubProfileOverride.engineeringGatewayProfileUid", "githubProfileOverride.executionBatchMode", "githubProfileOverride.sampling",
        "githubProfileOverride.intelligenceLevel", "githubProfileOverride.nextActionPolicy", "githubProfileOverride.evidenceElaboration", "githubProfileOverride.recoveryConsultConsent", "githubProfileOverride.engineeringTeamConsent", "githubProfileOverride.recoveryExecutionConsent", "githubProfileOverride.primaryPatchReviewConsent",
        "assist", "assistPolicy", "budget", "conversationDelegation", "conversationGateway",
        "conversationResearch", "delegation", "devicePrivacy", "engineering", "githubProfileOverride", "githubProfileSelection",
        "llamaReasoning", "location", "plugins", "profile", "profile.accelerator",
        "profile.apiUrl", "profile.batchApiUrl", "profile.batchMode", "profile.compatibleType", "profile.dangerousContentSafetyThreshold",
        "profile.disableAllTools", "profile.disableLocalTools", "profile.disableRemoteTools", "profile.enabled", "profile.harassmentSafetyThreshold",
        "profile.hateSpeechSafetyThreshold", "profile.id", "profile.isFavorite", "profile.labels", "profile.maxTokens",
        "profile.maxToolCalls", "profile.model", "profile.name", "profile.ollamaOptions", "profile.openRouterRouting",
        "profile.providerConnectionUid", "profile.reasoning", "profile.removed", "profile.secretRef", "profile.sexuallyExplicitSafetyThreshold",
        "profile.stream", "profile.systemPrompt", "profile.temperature", "profile.timeout", "profile.token",
        "profile.topK", "profile.topP", "profile.uid", "providerPermissions", "reasoning", "remoteMcp",
        "researchEnabled", "researchReviewer", "spend", "tool_inventory", "tools"
    )
    private const val MAX_POLICY_ENTRIES = 256
    private const val MAX_POLICY_NAMES = 8
    private val policyCounts = setOf("changed_policy_field_count", "changed_policy_unknown_count", "changed_policy_malformed_count", "changed_policy_omitted_count")
    val policyDiagnostics = policyCounts + setOf("changed_policy_fields", "changed_policy_observation")
    val runEvidenceFields = setOf(
        "pending_tool_count", "pending_tool_identity_hashes", "pending_tool_receipt_state", "local_readiness_failure",
        "semantic_read_rules", "dependency_admission_reasons", "fixture_approval_state", "branch_protection_observation", "branch_rules_observation",
        "provider_wait_checkpoint_hash", "provider_wait_claim_hash", "provider_wait_terminal_status", "provider_route_hash", "crash_surface", "crash_boundary"
    )
    private val policyObservation = setOf("OBSERVED", "UNOBSERVED", "INVALID_RESPONSE", "ACCESS_DENIED", "NOT_FOUND_OR_INACCESSIBLE", "RATE_LIMITED", "UNAVAILABLE", "HTTP_FAILURE")
    const val FAILED_EVENT_OUTPUT_FEATURE = "FAILED_EVENT_OUTPUT_FIELDS_V1"
    val failedEventOutputFields = setOf("failed_event_provider_text_seen", "failed_event_answer_emitted")
    val failedEventFields = failedEventOutputFields + setOf("failed_event_code_present", "failed_event_invocation_present", "failed_event_details_present")
    private val recoveryCauseFields = setOf("verification_phase", "continuation_cause", "continuation_trigger", "continuation_saved_characters", "continuation_attempt_count", "continuation_output_cap", "checkpoint_mismatch_reason", "observed_checkpoint_state", "provider_wait_observed_checkpoint_hash")
    const val CONVERSATION_RECOVERY_FEATURE = "CONVERSATION_RECOVERY_DIAGNOSTICS_V1"
    val conversationRecoveryFields = recoveryCauseFields + setOf("issue_continuation_state", "acceptance_advertised_tool_count")
    private val common = DispatchStageDiagnostics.fields + failedEventFields + recoveryCauseFields + setOf("incident_phase", "incident_capture_site", "incident_phase_provenance", "causal_id_hash", "causal_provenance", "causal_failure_code", "incident_evidence_status", "incident_origin", "recovery_observation", "recovery_attempt_count", "retry_delay_ms", "retry_delay_source", "exception_type_hashes", "sqlite_constraint_kind", "provider_wait_state", "provider_wait_persisted", "recovery_authority") + dispatchPolicyFields + policyDiagnostics
    val toolFailureFields = setOf("round_catalog_tool_count", "url_reader_dns_state", "url_reader_availability", "tool_execution_observation", "tool_budget_kind", "tool_budget_phase", "tool_result_bytes_used", "tool_result_bytes_limit", "tool_budget_calls_used", "tool_budget_calls_limit", "tool_permission_scope")
    val gatewayDeliveryFields = setOf("gateway_terminal_status", "gateway_result_quality", "reasoning_probe_observation", "gateway_upstream_status", "gateway_dependency")
    const val TLS_TRANSPORT_PHASE_FEATURE = "TLS_TRANSPORT_PHASE_EVIDENCE_V1"
    val tlsTransportPhaseFields = setOf("tls_last_observed_phase", "tls_requ…11880 tokens truncated…xt(fields["observed_checkpoint_digest"])?.takeIf(HASH::matches)
                ?.let { IssueReportContext.identifierHash("observed-provider-checkpoint", it) }
                ?.let { put("provider_wait_observed_checkpoint_hash", it) }
        }
        // Only the original structured list supplies policy-change evidence. Never publish arbitrary names.
        policyDiagnostics.forEach(::remove)
        if (fields.containsKey("changed_policy_fields")) putAll(policyFields(fields["changed_policy_fields"]))
        // These public aliases come only from the actual comparison failure's checkpoint.
        reviewComparisonFields.forEach(::remove)
        val area = text(fields["diagnostic_area"])?.takeIf { it in IssueReportDiagnostics.areas } ?: when (feature) {
            ReportFeature.TOOLS -> "TOOL"
            ReportFeature.GATEWAY -> "GATEWAY"
            ReportFeature.APP -> "APP"
            else -> "INCIDENT"
        }
        put("diagnostic_area", area)
        val phase = listOf("failed_stage", "failedStage", "failurePhase", "phase", "stage").firstNotNullOfOrNull { text(fields[it]) }
            ?.lowercase(Locale.ROOT)?.takeIf { it in phases } ?: "unknown"
        put("incident_phase", phase)
        if (area != "INCIDENT" ||
            feature != ReportFeature.CHAT ||
            source != "CHAT_FAILURE" ||
            code != "REPLAY_EVIDENCE_REQUIRED" ||
            phase != "planning" ||
            text(fields["failure_origin"]) != "APPLICATION" ||
            fields["dispatched"] !in setOf(false, JsonPrimitive(false))
        ) {
            IssueReportDiagnostics.replayBudgetFields.forEach(::remove)
        }
        if (area != "INCIDENT" ||
            feature != ReportFeature.CHAT ||
            source != "CHAT_FAILURE" ||
            code != "REPLAY_EVIDENCE_REQUIRED" ||
            text(fields["failure_origin"]) != "APPLICATION" ||
            phase !in setOf("planning", "provider_admission", "response_stream") ||
            text(fields["replay_missing_record"]) !in IssueReportDiagnostics.replayMissingRecords
        ) {
            IssueReportDiagnostics.replaySourceFields.forEach(::remove)
        }
        if (area == "INCIDENT" &&
            feature == ReportFeature.CHAT &&
            source == "CHAT_FAILURE" &&
            code == "REPLAY_EVIDENCE_REQUIRED" &&
            text(fields["incident_capture_site"]) == ExceptionCaptureSite.AGENT_FAILED_EVENT.name &&
            fields["failed_event_details_present"] in setOf(false, JsonPrimitive(false))
        ) {
            put("replay_missing_record", "TERMINAL_FAILURE_DETAILS")
        }
        remove("app_search_readiness")
        remove("app_search_settings_scope")
        remove("app_search_user_action")
        remove("app_search_permission_bypass_allowed")
        if (area == "INCIDENT" &&
            feature == ReportFeature.CHAT &&
            source == "CHAT_FAILURE" &&
            code == "TOOL_UNAVAILABLE" &&
            phase == "tool_readiness" &&
            text(fields["operation"]) == "web_search" &&
            (fields["dispatched"] == false || fields["dispatched"] == JsonPrimitive(false)) &&
            text(fields["remote_acceptance"]) == "NO"
        ) {
            text(fields["search_readiness_observation"])?.let { validValue("app_search_readiness", JsonPrimitive(it)) }?.let { put("app_search_readiness", it) }
            text(fields["settings_scope"])?.let { validValue("app_search_settings_scope", JsonPrimitive(it)) }?.let { put("app_search_settings_scope", it) }
            text(fields["user_action"])?.let { validValue("app_search_user_action", JsonPrimitive(it)) }?.let { put("app_search_user_action", it) }
            fields["permission_bypass_allowed"]?.let { value ->
                val primitive = when (value) {
                    is Boolean -> JsonPrimitive(value)
                    is JsonPrimitive -> value
                    else -> null
                }
                primitive?.let { validValue("app_search_permission_bypass_allowed", it) }?.let { put("app_search_permission_bypass_allowed", it) }
            }
        }
        if (area == "INCIDENT" && source == "CHAT_FAILURE" && text(fields["failed_stage"]) == "review_comparison") {
            for ((sourceKey, reportKey) in listOf("state" to "review_comparison_state", "comparison_policy" to "review_comparison_policy")) {
                text(fields[sourceKey])?.let { validValue(reportKey, JsonPrimitive(it)) }?.let { put(reportKey, it) }
            }
        }
        remove("dispatch_gateway_selection_change")
        val policyCode = text(fields["authority_invalidation_code"]) ?: code
        if (policyCode in setOf("DISPATCH_POLICY_CHANGED", "POLICY_STALE")) {
            val changes = fields["changed_policy_fields"]
            val names = when (changes) {
                is JsonArray -> changes.asSequence()
                is List<*> -> changes.asSequence()
                else -> emptySequence()
            }
            val sections = names.take(32).mapNotNull { policySection(text(it)) }.distinct().take(8).toList()
            if (sections.isNotEmpty()) put("dispatch_policy_sections", sections)
            if (names.take(32).any { text(it) == "githubProfileOverride.engineeringGatewayProfileUid" }) {
                text(fields["dispatch_gateway_selection_change"])?.takeIf { it in setOf("SELECTED", "CLEARED", "REPLACED") }
                    ?.let { put("dispatch_gateway_selection_change", it) }
            }
            (text(fields["authority_failed_stage"]) ?: text(fields["blocked_stage"]) ?: phase)
                .takeIf { it in policyStages }?.let { put("dispatch_policy_stage", it) }
            when (val resume = fields["resume_required"]) {
                is Boolean -> put("dispatch_policy_resume_required", resume)
                is JsonPrimitive -> resume.takeUnless { it.isString }?.booleanOrNull?.let { put("dispatch_policy_resume_required", it) }
            }
        }
        val explicit = text(fields["causal_id"])
        val toolCall = if (source == "TOOL_RESULT") text(fields["call_id"]) ?: text(fields["callId"]) else null
        val invocation = if (phase in setOf("model_invocation", "provider_generation", "response_stream")) text(fields["invocation_id"]) ?: text(fields["invocationId"]) else null
        val provenance = when {
            explicit != null -> text(fields["causal_provenance"])?.takeIf { it in enums.getValue("causal_provenance") && it != "UNAVAILABLE" } ?: "EXPLICIT_CAUSE"
            toolCall != null -> "TOOL_CALL"
            invocation != null -> "MODEL_INVOCATION"
            else -> "UNAVAILABLE"
        }
        val causalHash = IssueReportContext.identifierHash("incident-cause:$provenance", explicit ?: toolCall ?: invocation)
        if (causalHash != null) put("causal_id_hash", causalHash) else remove("causal_id_hash")
        put("causal_provenance", if (causalHash == null) "UNAVAILABLE" else provenance)
        put("causal_failure_code", IssueReportCodes.known(text(fields["causal_failure_code"])) ?: code)
        put("incident_evidence_status", if (phase != "unknown" && causalHash != null) "TYPED_EVIDENCE" else "CAUSAL_EVIDENCE_UNAVAILABLE")
        val origin = text(fields["failure_origin"])?.uppercase(Locale.ROOT)?.takeIf { it in enums.getValue("incident_origin") }
            ?: when (source) {
                "TOOL_RESULT" -> "TOOL"
                else -> when (area) {
                    "PROVIDER", "ACCEPTANCE", "GATEWAY" -> area
                    else -> "UNKNOWN"
                }
            }
        put("incident_origin", origin)
        val recovery = text(fields["recovery_observation"])?.takeIf { it in enums.getValue("recovery_observation") } ?: "UNOBSERVED"
        put("recovery_observation", recovery)
        val causes = when (val value = fields["cause_types"]) {
            is JsonArray -> value.mapNotNull(::text)
            is List<*> -> value.mapNotNull(::text)
            else -> emptyList()
        }.take(4).mapNotNull { IssueReportContext.identifierHash("exception-type", it) }
        if (causes.isNotEmpty()) put("exception_type_hashes", causes)
    }

    /** A causal identity is meaningful only in its run. Missing evidence never joins two layers. */
    fun identity(context: IssueReportContext, code: String): CausalIdentity? {
        val values = context.diagnostics?.takeIf { it.schemaVersion == 3 }?.values ?: return null
        val run = context.runIdHash ?: return null
        val cause = text(values["causal_id_hash"]) ?: return null
        val provenance = text(values["causal_provenance"])?.takeUnless { it == "UNAVAILABLE" } ?: return null
        return CausalIdentity(run, cause, provenance, IssueReportCodes.known(text(values["causal_failure_code"])) ?: code)
    }

    data class CausalIdentity(val runHash: String, val causeHash: String, val provenance: String, val code: String)

    private fun policySection(field: String?): String? = when (field?.substringBefore('.')) {
        "profile", "profileBehavior" -> "PROFILE"
        "devicePrivacy" -> "PRIVACY"
        "budget" -> "BUDGET"
        "spend" -> "SPEND"
        "tools", "plugins", "tool_inventory" -> "TOOLS"
        "remoteMcp" -> "MCP"
        "location", "providerPermissions" -> "PERMISSIONS"
        "assist", "assistPolicy" -> "ASSIST"
        "delegation", "conversationDelegation" -> "DELEGATION"
        "conversationResearch", "researchEnabled", "researchReviewer" -> "RESEARCH"
        "conversationGateway" -> "GATEWAY"
        "githubProfileSelection", "githubProfileOverride" -> "GITHUB"
        "reasoning", "llamaReasoning" -> "REASONING"
        "engineering" -> "ENGINEERING"
        else -> null
    }

    private fun text(value: Any?): String? = when (value) {
        is String -> value.takeIf { it.length <= 256 }
        is JsonPrimitive -> value.takeIf { it.isString }?.contentOrNull?.takeIf { it.length <= 256 }
        else -> null
    }

    private val HASH = Regex("[a-f0-9]{64}")
}
