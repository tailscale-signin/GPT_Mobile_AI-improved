package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import java.security.MessageDigest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** The first live status fixes a suite's target. A later observation can invalidate it, never rebase it. */
internal object GitHubIntegrationRunContext {
    const val SCHEMA = "github.integration-run-context.v1"
    const val SUITE_VERSION = "github-capability-conformance.v1"
    const val AUTHORIZATION_IDENTITY = "github_authorization_identity_sha256"
    private const val GITHUB_IDENTITY_SCOPE = "TASK_BOUND_GITHUB_ACCOUNT_CONNECTION"
    private val sha = Regex("[a-fA-F0-9]{40}")

    /** Evidence binds the executor contract, which survives action-specific wire projections. */
    fun toolContracts(definitions: Map<String, AgentToolDefinition>): Map<String, JsonObject> =
        definitions.mapValues { (_, definition) -> definition.contractSchema }

    fun capture(receipt: JsonObject, apiVersion: String, contract: JsonObject? = null): JsonObject? {
        if (!status(receipt) || receipt["execution_context_error"] != null) return null
        val data = data(receipt)
        val repository = receipt.text("repository")
        val branch = data.text("branch")
        val revision = data.text("commit_sha")
        if (!repository.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) || branch.isBlank() || !sha.matches(revision) || receipt.text("binding").isBlank()) return null
        val arguments = receipt["arguments"] as? JsonObject
        // A live branch lookup may race the PR metadata read. Its answer is
        // useful drift evidence, never permission to lock a different SHA.
        val pin = arguments?.text("commit_sha").orEmpty()
        if (pin.isNotEmpty() && !pin.equals(revision, true)) return null
        val selectedBranch = arguments?.text("branch").orEmpty().ifBlank { arguments?.text("ref").orEmpty() }.ifBlank { receipt.text("workspace_branch") }
        val targetMatches = if (sha.matches(selectedBranch)) selectedBranch.equals(revision, true) else selectedBranch == branch
        if (selectedBranch.isNotBlank() && !targetMatches) return null
        val identity = buildJsonObject {
            put("schema", SCHEMA)
            put("suite_version", SUITE_VERSION)
            put("owner", repository.substringBefore('/'))
            put("repository_name", repository.substringAfter('/'))
            put("repository", repository)
            put("branch", branch)
            put("commit_sha", revision.lowercase())
            put("binding", receipt.getValue("binding"))
            put("run_id", receipt["source_run_id"] ?: JsonPrimitive("integration_" + digest(receipt.text("binding")).take(24)))
            put("source_receipt_id", receipt["receipt_id"] ?: JsonNull)
            put("started_at_ms", receipt["observed_at_ms"] ?: JsonNull)
            // Generic dispatch revisions also include provider settings and document consent.
            // They remain enforced at dispatch, but are not GitHub account identity.
            val githubIdentity = AUTHORIZATION_IDENTITY in receipt
            put("authentication_identity_sha256", receipt[if (githubIdentity) AUTHORIZATION_IDENTITY else GitHubPolicyReadRecovery.AUTHORITY] ?: JsonNull)
            put("authentication_identity_scope", if (githubIdentity) GITHUB_IDENTITY_SCOPE else "TASK_BOUND_ACCOUNT_CONNECTION_AND_AUTHORIZATION_REVISION")
            put("api_version", apiVersion)
            put("tool_version_sha256", contract?.let { JsonPrimitive(digest(it.toString())) } ?: receipt["tool_schema_sha256"] ?: JsonNull)
            put("pull_number", arguments?.get("pull_number") ?: data["pull_number"] ?: JsonNull)
            receipt["runtime_identity"]?.let { put("runtime_identity", it) }
        }
        return JsonObject(identity + ("context_sha256" to JsonPrimitive(digest(identity.toString()))))
    }

    fun valid(context: JsonObject): Boolean = context.text("schema") == SCHEMA &&
        sha.matches(context.text("commit_sha")) &&
        context.text("binding").isNotBlank() &&
        context.text("repository").isNotBlank() &&
        context.text("branch").isNotBlank() &&
        context.text("context_sha256") == digest(JsonObject(context.filterKeys { it != "context_sha256" }).toString())

    fun snapshot(receipts: Map<String, JsonObject>): JsonObject = snapshot(receipts, null)

    fun snapshot(receipts: Map<String, JsonObject>, task: String?): JsonObject {
        val observed = receipts.values.filter { it["trusted"] == JsonPrimitive(true) && it["verification_eligible"] != JsonPrimitive(false) }
        val saved = observed.firstNotNullOfOrNull { (it["execution_context"] as? JsonObject)?.takeIf(::valid) }
        val context = saved ?: observed.firstNotNullOfOrNull { capture(it, it.text("api_version").ifBlank { "UNKNOWN" }) }
        // A restored suite must not silently claim coverage of a different
        // request, connection or revision after the source selector is resolved.
        val pullSelected = context != null && task != null && GitHubReviewComparison.latestPullRequested(task)
        val binding = if (pullSelected) GitHubReviewComparison.taskSourceBinding(requireNotNull(task), receipts) else null
        val sourceStatus = if (pullSelected) observed.firstOrNull { status(it) && it["repository_role"] != JsonPrimitive("READ_SOURCE") } else null
        val sourceConflict = if (pullSelected && context != null) {
            sourceStatus == null ||
                binding == null ||
                binding["binding"] != context["binding"] ||
                !binding.text("repository").equals(context.text("repository"), true) ||
                binding.text("tool_connection") != sourceStatus.text("tool").substringAfter("__", "") ||
                !binding.text("head_sha").equals(context.text("commit_sha"), true) ||
                context.text("branch") !in setOf(binding.text("branch"), binding.text("head_sha"))
        } else {
            false
        }
        val toolVersions = linkedMapOf<String, String>()
        observed.forEach { receipt -> receipt.text("tool_schema_sha256").takeIf(String::isNotBlank)?.let { toolVersions.putIfAbsent(receipt.text("tool"), it) } }
        val missing = buildList {
            if (context == null) {
                add("LIVE_REPOSITORY_STATUS_AT_EXACT_SHA")
                if (observed.any { status(it) && it.text("workspace_branch").isNotBlank() && it.text("workspace_branch") != data(it).text("branch") }) add("SELECTED_BRANCH_STATUS_MISMATCH")
            } else {
                if ((context["started_at_ms"] as? JsonPrimitive)?.longOrNull?.let { it > 0 } != true) add("OBSERVATION_TIMESTAMP")
                if (context.identity("authentication_identity_sha256") == null) add("AUTHENTICATION_IDENTITY")
                if (!context.text("tool_version_sha256").matches(Regex("[a-f0-9]{64}"))) add("TOOL_CONTRACT_VERSION")
                if (!context.text("api_version").matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) add("DECLARED_API_VERSION")
            }
        }
        val conflicts = if (context == null) {
            emptyList()
        } else {
            observed.mapNotNull { receipt ->
                val selectedRepository = receipt.text("repository").equals(context.text("repository"), true)
                if (receipt.text("repository_role") == "READ_SOURCE") return@mapNotNull null
                val reasons = buildList {
                    if (sourceConflict && (receipt === sourceStatus || sourceStatus == null && receipt["execution_context"] == saved)) {
                        add("REQUESTED_PR_REVISION_NOT_OBSERVED")
                    }
                    if (receipt.text("binding").isNotBlank() && receipt["binding"] != context["binding"]) add("TASK_OR_AUTHENTICATION_BINDING_CHANGED")
                    if (receipt["execution_context_error"] != null) add("IMMUTABLE_CONTEXT_UNAVAILABLE")
                    val githubIdentity = context.text("authentication_identity_scope") == GITHUB_IDENTITY_SCOPE
                    val authority = receipt.identity(if (githubIdentity) AUTHORIZATION_IDENTITY else GitHubPolicyReadRecovery.AUTHORITY)
                    val expectedAuthority = context.identity("authentication_identity_sha256")
                    if (selectedRepository && expectedAuthority != null) {
                        if (githubIdentity && authority == null) {
                            add("AUTHORIZATION_IDENTITY_UNAVAILABLE")
                        } else if (authority != null && authority != expectedAuthority) {
                            add("AUTHORIZATION_IDENTITY_CHANGED")
                        }
                    }
                    if (selectedRepository && receipt.text("api_version").isNotBlank() && context.text("api_version") != "UNKNOWN" && receipt["api_version"] != context["api_version"]) add("DECLARED_API_VERSION_CHANGED")
                    val version = receipt.text("tool_schema_sha256")
                    if (version.isNotBlank() && toolVersions[receipt.text("tool")] != version) add("TOOL_CONTRACT_VERSION_CHANGED")
                    val data = data(receipt)
                    val observedBranch = data.text("branch").ifBlank { receipt.text("branch") }
                    val arguments = receipt["arguments"] as? JsonObject
                    val explicitBranch = arguments?.text("branch").orEmpty().ifBlank { arguments?.text("ref").orEmpty() }
                    if (selectedRepository &&
                        live(receipt) &&
                        receipt["success"] == JsonPrimitive(true) &&
                        (status(receipt) || receipt["head_observation"] == JsonPrimitive(true)) &&
                        observedBranch == context.text("branch")
                    ) {
                        val revision = data.text("commit_sha").ifBlank { data.text("head_sha") }.ifBlank { receipt.text("source_head_sha") }
                        if (sha.matches(revision) && !revision.equals(context.text("commit_sha"), true)) add("BRANCH_REVISION_CHANGED")
                    }
                    if (status(receipt) && !selectedRepository && receipt.text("repository_role") != "LIFECYCLE_DESTINATION") add("REPOSITORY_CHANGED")
                    if (status(receipt) && selectedRepository && observedBranch != context.text("branch") && explicitBranch.isBlank()) add("SELECTED_BRANCH_CHANGED")
                    if (status(receipt) && explicitBranch.isNotBlank() && !sha.matches(explicitBranch) && explicitBranch != observedBranch) add("REQUESTED_BRANCH_NOT_OBSERVED")
                    val embedded = receipt["execution_context"] as? JsonObject
                    // The selected context already passed this check. An equal copy needs no second digest.
                    if (embedded != null && embedded != saved && (!valid(embedded) || embedded["context_sha256"] != context["context_sha256"])) add("IMMUTABLE_CONTEXT_CHANGED")
                    addAll(resourceConflicts(receipt, context.takeIf { selectedRepository }))
                }
                if (reasons.isEmpty()) {
                    null
                } else {
                    buildJsonObject {
                        put("receipt_id", receipt["receipt_id"] ?: JsonNull)
                        put("reasons", JsonArray(reasons.map(::JsonPrimitive)))
                        put("observed_sha", data(receipt)["commit_sha"] ?: receipt["source_head_sha"] ?: JsonNull)
                    }
                }
            }
        }
        val conflictReasons = conflicts.flatMap { (it["reasons"] as? JsonArray).orEmpty() }.distinct()
        return buildJsonObject {
            put("schema", "github.integration-revision-state.v1")
            put(
                "state",
                if (conflicts.isNotEmpty()) {
                    "INVALIDATED"
                } else if (missing.isNotEmpty()) {
                    "INCOMPLETE"
                } else {
                    "LOCKED"
                }
            )
            put("qualification_eligible", conflicts.isEmpty() && missing.isEmpty())
            put("acquisition_allowed", conflicts.isEmpty())
            put("restart_required", conflicts.isNotEmpty())
            put("context", context ?: JsonNull)
            if (binding != null && !sourceConflict) {
                put("requested_pull_number", binding.getValue("pull_number"))
                put("requested_base_sha", binding.getValue("base_sha"))
                put("requested_head_sha", binding.getValue("head_sha"))
            }
            put("missing_prerequisites", JsonArray(missing.map(::JsonPrimitive)))
            put("conflicts", JsonArray(conflicts))
            put("conflict_reason_codes", JsonArray(conflictReasons))
            put(
                "reason",
                when {
                    conflicts.isNotEmpty() -> "Revision context invalidated: ${conflictReasons.joinToString { (it as JsonPrimitive).content }}. Retain the original receipts, reconcile and clean owned fixtures, then start a new suite at one exact revision."
                    missing.isNotEmpty() -> "Qualification requires ${missing.joinToString()}. Historical receipts are retained without inventing missing metadata."
                    else -> "Every suite observation retains the first verified repository, revision, authentication and tool/API context."
                }
            )
        }
    }

    fun invalidated(receipts: Map<String, JsonObject>): Boolean = invalidated(receipts, null)

    fun invalidated(receipts: Map<String, JsonObject>, task: String?): Boolean = snapshot(receipts, task)["state"] == JsonPrimitive("INVALIDATED")

    /** Nested graph selectors must not silently become a successful read of another source revision. */
    fun resourceConflicts(receipt: JsonObject, context: JsonObject? = receipt["execution_context"] as? JsonObject): List<String> {
        if (receipt["trusted"] != JsonPrimitive(true) || receipt["success"] != JsonPrimitive(true) || receipt.text("tool").githubOperationFamily() != "repository_graph") return emptyList()
        val arguments = receipt["arguments"] as? JsonObject ?: return emptyList()
        if (arguments.text("action") != "task_context_bundle") return emptyList()
        val options = arguments["options"] as? JsonObject
        val requestedShas = listOf(
            arguments.text("commit_sha"),
            options?.text("commit_sha").orEmpty(),
            options?.text("source").orEmpty().takeIf(sha::matches).orEmpty(),
            context?.text("commit_sha").orEmpty()
        ).filter(String::isNotBlank)
        val requestedBranches = listOf(arguments.text("branch"), options?.text("target").orEmpty().takeUnless(sha::matches).orEmpty(), context?.text("branch").orEmpty()).filter(String::isNotBlank)
        val root = data(receipt)
        val actual = (root["graph"] as? JsonObject) ?: root
        val observedShas = listOf(actual.text("source_sha"), actual.text("commit_sha")).filter(String::isNotBlank)
        return buildList {
            if (requestedShas.isNotEmpty() && (observedShas.isEmpty() || observedShas.any { actualSha -> !sha.matches(actualSha) || requestedShas.any { !it.equals(actualSha, true) } })) add("REQUESTED_GRAPH_REVISION_NOT_OBSERVED")
            if (observedShas.map { it.lowercase() }.distinct().size > 1) add("GRAPH_REVISION_FIELDS_DISAGREE")
            if (requestedBranches.any { actual.text("branch") != it }) add("REQUESTED_GRAPH_BRANCH_NOT_OBSERVED")
        }
    }

    private fun status(receipt: JsonObject): Boolean = receipt["trusted"] == JsonPrimitive(true) &&
        receipt["success"] == JsonPrimitive(true) &&
        live(receipt) &&
        receipt.text("tool").githubOperationFamily() == "github_context" &&
        (receipt["arguments"] as? JsonObject)?.text("action") == "status"

    private fun live(receipt: JsonObject): Boolean = receipt["shared_result"] != JsonPrimitive(true) &&
        GitHubEvidenceOrigin.of(receipt) == "LIVE" &&
        (receipt["execution"] as? JsonObject)?.text("live_read_status") !in setOf("NOT_PERFORMED", "RESPONSE_NOT_FULLY_OBSERVED")
    private fun data(receipt: JsonObject): JsonObject = (receipt["result"] as? JsonObject)?.let { (it["data"] as? JsonObject) ?: it } ?: JsonObject(emptyMap())
    private fun JsonObject.identity(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString && it.content.matches(Regex("[a-f0-9]{64}")) }?.content
    private fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun digest(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
}
