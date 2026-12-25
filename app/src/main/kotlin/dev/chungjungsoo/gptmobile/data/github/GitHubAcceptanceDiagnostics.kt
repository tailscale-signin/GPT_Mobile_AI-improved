package dev.chungjungsoo.gptmobile.data.github

import java.security.MessageDigest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Exportable acceptance evidence: fixed labels and digests, never task text or tool payloads. */
internal object GitHubAcceptanceDiagnostics {
    private const val SCHEMA = "github.acceptance-diagnostics.v1"
    private const val LIMIT = 64
    private val classes = setOf("LIVE_ACCOUNT", "CACHED", "LOCAL", "MOCKED", "HISTORICAL_CI_OBSERVATION", "CURRENT_DEVICE_EXECUTION", "APP_GATEWAY", "NOT_TESTED")
    private val tools = setOf("github_context", "github_repository", "github_read", "github_search", "github_stage_patch", "github_write", "github_commit", "github_pr", "github_issue", "github_release", "github_ci", "github_watch_checks", "github_decide", "repository_graph", "repository_workspace")
    private val lifecycleActions = mapOf("create_repository" to "create", "fork_repository" to "fork", "import_repository" to "import", "clone_repository" to "clone", "repository_lifecycle_status" to "status", "repository_lifecycle_capabilities" to "capabilities")
    private val actions = setOf("default", "status", "resolve", "branch", "branches", "branch_dependencies", "commits", "commit", "commit_search", "checks", "changes", "list", "get", "search", "search_code", "search_repository", "ranges", "files", "history", "headers", "context", "comments", "reviews", "create", "update", "close", "comment", "reply", "review", "merge", "write", "delete_branch", "delete_fixture_branch", "commit_staged_patch", "definitions", "workflows", "runs", "run", "jobs", "job", "logs", "artifacts", "failure", "dispatch", "rerun", "rerun_failed_jobs", "rerun_all", "cancel", "index", "query", "node", "callers", "callees", "path", "impact", "architecture", "diff", "diagnose", "contracts", "prs", "symbols", "neighbors", "note", "notes", "requirements", "wiki", "metrics", "federated", "provider", "publish", "create_tag", "tags", "tag", "detail", "by_tag", "repository", "repositories", "capabilities", "efficiency", "recovery")
    private val repositoryActions = setOf("fork", "import", "clone")
    private val nativeActions by lazy {
        dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.names.associateWith { name ->
            val schema = dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool.definition(name).inputSchema
            val properties = schema["properties"] as? JsonObject
            val action = properties?.get("action") as? JsonObject
            (action?.get("enum") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.toSet()
        }
    }
    private val labels = mapOf(
        "BUILD_REVISION_BINDING" to "Running build and repository revision",
        "AUTHORIZED_CATALOG" to "Authorized tool catalog",
        "FIXTURE_LIFECYCLE" to "Disposable fixture lifecycle",
        "EXISTING_FIXTURE_INSPECTION" to "Existing fixture inspection",
        "TOOL_ACTION_COVERAGE" to "GitHub tool action coverage",
        "EVIDENCE_SEPARATION" to "Evidence provenance separation",
        "DEVICE_EXECUTION" to "Current device execution",
        "REPOSITORY_GRAPH" to "Selected repository graph",
        "CI_OBSERVATION" to "Existing CI observation",
        "CI_VERIFICATION" to "CI execution verification",
        "API_OPERATION" to "GitHub API operation",
        "REPOSITORY_LIFECYCLE" to "Repository creation and transfer",
        "REQUIREMENT" to "Requested acceptance criterion"
    )

    fun category(text: String, contract: JsonObject? = null): String {
        val value = text.lowercase()
        val kind = GitHubAcceptanceKind.fromContract(text, contract)
        return when {
            GitHubRepositoryLifecycle.intent(text) != null -> "REPOSITORY_LIFECYCLE"
            listOf("separate", "separation", "distinguish").any { it in value } && "device" in value && ("mock" in value || "live" in value) -> "EVIDENCE_SEPARATION"
            ("bind" in value || "binding" in value) && ("build" in value || "revision" in value) -> "BUILD_REVISION_BINDING"
            ("catalog" in value || "catalogue" in value) && ("discover" in value || "exhaust" in value || "authorized" in value) -> "AUTHORIZED_CATALOG"
            kind == GitHubAcceptanceKind.EXISTING_FIXTURE_INSPECTION -> "EXISTING_FIXTURE_INSPECTION"
            kind == GitHubAcceptanceKind.FIXTURE_LIFECYCLE -> "FIXTURE_LIFECYCLE"
            "graph" in value -> "REPOSITORY_GRAPH"
            Regex("\\b(device|android|instrumentation)\\b").containsMatchIn(value) -> "DEVICE_EXECUTION"
            Regex("\\b(ci|workflows?)\\b").containsMatchIn(value) -> if (ciExecutionRequested(value)) "CI_VERIFICATION" else "CI_OBSERVATION"
            GitHubTaskCoverage.matches(text) && ("tool" in value || "integration" in value) -> "TOOL_ACTION_COVERAGE"
            else -> "REQUIREMENT"
        }
    }

    private fun ciExecutionRequested(value: String): Boolean {
        // A diagnosis reads an existing attempt. Mentioning a workflow or its
        // failed tests cannot grant execution or an owned-run requirement.
        if (GitHubRequestCompletion.informational(value)) return false
        val positive = value.replace(Regex("\\b(?:do not|don't|never)\\s+(?:run|rerun|execute|dispatch|trigger|launch)[^.;\\n]*"), "")
        return Regex("\\b(?:run|rerun|execute|dispatch|trigger|launch)\\s+(?:(?:the|a|an|new|current|owned|ci|test|verification|selected|all|required|unit|integration)\\s+){0,4}(?:ci|workflow|workflows|tests?|jobs?)\\b").containsMatchIn(positive) ||
            Regex("\\b(?:owned|newly dispatched|executed)\\s+(?:ci\\s+)?(?:workflow|run|job)\\b").containsMatchIn(positive)
    }

    fun snapshot(ledger: JsonObject, receipts: Map<String, JsonObject> = emptyMap(), limit: Int = LIMIT): JsonObject {
        require(limit in 1..LIMIT)
        val selected = ArrayList<JsonObject>(limit)
        val digest = CriteriaDigest()
        var count = 0
        for (row in rows(ledger, receipts)) {
            digest.add(row)
            if (count < limit) selected.add(row)
            count++
        }
        return page(count, digest.finish(), selected)
    }

    /** Full safe export, in bounded pages; prompt projections keep their independent small limits. */
    fun pages(ledger: JsonObject, receipts: Map<String, JsonObject> = emptyMap()): List<JsonObject> {
        val digest = CriteriaDigest()
        val chunks = rows(ledger, receipts).onEach { digest.add(it) }.chunked(LIMIT).toList()
        val count = chunks.sumOf { it.size }
        val criteriaDigest = digest.finish()
        return chunks.map { page(count, criteriaDigest, it) }
    }

    private fun rows(ledger: JsonObject, receipts: Map<String, JsonObject>): Sequence<JsonObject> {
        val all = sequenceOf("requirements", "capabilities")
            .flatMap { (ledger[it] as? JsonArray).orEmpty().asSequence() }
            .filterIsInstance<JsonObject>()
        val byId = receipts.values.associateBy { it.text("receipt_id") }
        return all.mapIndexed { index, row ->
            val kind = row.text("kind").takeIf { it in setOf("REQUIREMENT", "CAPABILITY") } ?: "REQUIREMENT"
            val category = if (kind == "CAPABILITY") "API_OPERATION" else row.text("category").takeIf { it in labels } ?: category(row.text("criterion"))
            val state = row.text("state").takeIf { it in setOf("PASS", "FAIL", "BLOCKED", "NOT_TESTED") } ?: "NOT_TESTED"
            val proof = (row["receipt_ids"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.distinct()
            val observed = proof.mapNotNull(byId::get)
            val classified = observed.flatMap(::evidenceClasses).groupingBy { it }.eachCount()
            val qualifyingClasses = observed.filter { it["success"] == JsonPrimitive(true) && it["verification_eligible"] != JsonPrimitive(false) }.flatMap(::evidenceClasses).toSet()
            val stored = row["evidence_class_counts"] as? JsonObject
            val operation = operation(row.text("id"))
            val readiness = row["readiness"] as? JsonObject
            val authorization = readiness?.text("authorization")?.takeIf { it in setOf("AUTHORIZED", "NOT_AUTHORIZED", "DENIED", "UNKNOWN") } ?: "UNKNOWN"
            val disposition = when {
                state == "PASS" -> null
                row["required"] == JsonPrimitive(false) -> GitHubCriterionBlocker.from(row.text("blocker_code")) ?: GitHubCriterionBlocker.OUT_OF_SCOPE
                category == "API_OPERATION" && operation == null -> GitHubCriterionBlocker.OPERATION_IDENTITY_REQUIRED
                GitHubCriterionBlocker.from(row.text("blocker_code")) != null -> GitHubCriterionBlocker.from(row.text("blocker_code"))
                authorization in setOf("NOT_AUTHORIZED", "DENIED") -> GitHubCriterionBlocker.AUTHORIZATION_REQUIRED
                category == "API_OPERATION" && state == "BLOCKED" -> GitHubCriterionBlocker.BLOCKER_DETAIL_NOT_RECORDED
                else -> null
            }
            val counts = buildJsonObject {
                classes.sorted().forEach { name ->
                    val count = classified[name] ?: (stored?.get(name) as? JsonPrimitive)?.intOrNull?.coerceAtLeast(0) ?: 0
                    put(name, count)
                }
            }
            buildJsonObject {
                put("ordinal", index + 1)
                put("id_sha256", GitHubEvidenceBook.digest(row.text("id").ifBlank { "$kind:$index" }))
                put("kind", kind)
                put("category", category)
                put("label", labels.getValue(category))
                operation?.let { put("operation", it) }
                put(
                    "operation_identity",
                    if (operation != null) {
                        "CANONICAL"
                    } else if (category == "API_OPERATION") {
                        "UNRESOLVED"
                    } else {
                        "NOT_APPLICABLE"
                    }
                )
                put("required", row["required"] != JsonPrimitive(false))
                put("applicability", if (row["required"] == JsonPrimitive(false)) "EXCLUDED" else "REQUIRED")
                put("authorization", authorization)
                put("availability", readiness?.text("availability")?.takeIf { it in setOf("AVAILABLE", "UNAVAILABLE", "UNKNOWN") } ?: "UNKNOWN")
                put("attempted", row["attempted"] == JsonPrimitive(true) || observed.isNotEmpty())
                put("state", state)
                put(
                    "proof_scope",
                    when {
                        state != "PASS" -> "UNVERIFIED"
                        kind != "CAPABILITY" -> "TASK_REQUIREMENT"
                        row.text("acceptance_basis") in setOf("LIVE_RESPONSE", "RETAINED_RESPONSE", "MOCK_RESPONSE", "RESPONSE_ONLY") -> row.text("acceptance_basis")
                        qualifyingClasses.any { it in setOf("LIVE_ACCOUNT", "APP_GATEWAY") } -> "LIVE_RESPONSE"
                        qualifyingClasses.any { it in setOf("CACHED", "LOCAL") } -> "RETAINED_RESPONSE"
                        "MOCKED" in qualifyingClasses -> "MOCK_RESPONSE"
                        else -> "RESPONSE_ONLY"
                    }
                )
                put("blocker", disposition?.name ?: blocker(category, state))
                put("next_action", disposition?.nextAction ?: nextAction(category, state))
                put("evidence_receipt_count", proof.size)
                put("evidence_receipt_digests", JsonArray(proof.take(8).map { JsonPrimitive(GitHubEvidenceBook.digest(it)) }))
                put("evidence_class_counts", counts)
                GitHubAcceptanceDependencies.project(row).forEach { (key, value) -> put(key, value) }
            }
        }
    }

    /** Hash the same compact JSON array bytes as the v1 format, one row at a time. */
    private class CriteriaDigest {
        private val digest = MessageDigest.getInstance("SHA-256").apply { update('['.code.toByte()) }
        private var first = true

        fun add(row: JsonObject) {
            if (!first) digest.update(','.code.toByte())
            first = false
            digest.update(row.toString().encodeToByteArray())
        }

        fun finish(): String {
            digest.update(']'.code.toByte())
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }

    private fun page(count: Int, criteriaDigest: String, selected: List<JsonObject>): JsonObject {
        val included = JsonArray(selected)
        return buildJsonObject {
            put("schema", SCHEMA)
            put("criterion_count", count)
            put("included_count", included.size)
            put("omitted_count", count - included.size)
            put("complete", count == included.size)
            put("criteria_sha256", criteriaDigest)
            put("included_sha256", GitHubEvidenceBook.digest(included.toString()))
            put("criteria", included)
        }
    }

    fun validPages(pages: List<JsonObject>): Boolean {
        if (pages.isEmpty()) return false
        val count = (pages.first()["criterion_count"] as? JsonPrimitive)?.intOrNull ?: return false
        val expectedDigest = pages.first().text("criteria_sha256")
        val digest = CriteriaDigest()
        var seen = 0
        for (page in pages) {
            if (!valid(page) || page["criterion_count"] != JsonPrimitive(count) || page.text("criteria_sha256") != expectedDigest) return false
            for (element in page["criteria"] as JsonArray) {
                val row = element as? JsonObject ?: return false
                if (seen >= count) return false
                seen++
                if ((row["ordinal"] as? JsonPrimitive)?.intOrNull != seen) return false
                digest.add(row)
            }
        }
        return seen == count && digest.finish() == expectedDigest
    }

    fun valid(value: JsonObject?): Boolean {
        if (value?.text("schema") != SCHEMA) return false
        val rows = value["criteria"] as? JsonArray ?: return false
        val count = (value["criterion_count"] as? JsonPrimitive)?.intOrNull ?: return false
        val omitted = (value["omitted_count"] as? JsonPrimitive)?.intOrNull ?: return false
        return rows.size <= LIMIT &&
            count == rows.size + omitted &&
            omitted >= 0 &&
            value["included_count"] == JsonPrimitive(rows.size) &&
            value["complete"] == JsonPrimitive(omitted == 0) &&
            value.text("included_sha256") == GitHubEvidenceBook.digest(rows.toString()) &&
            value.text("criteria_sha256").matches(Regex("[a-f0-9]{64}")) &&
            (omitted > 0 || value["criteria_sha256"] == value["included_sha256"]) &&
            rows.all { element ->
                val row = element as? JsonObject ?: return@all false
                row.keys - setOf("operation_identity", "applicability", "authorization", "availability", "attempted", "proof_scope") - GitHubAcceptanceDependencies.fields == setOf("ordinal", "id_sha256", "kind", "category", "label", "required", "state", "blocker", "next_action", "evidence_receipt_count", "evidence_receipt_digests", "evidence_class_counts") + listOfNotNull("operation".takeIf { "operation" in row }) &&
                    GitHubAcceptanceDependencies.valid(row) &&
                    (row["ordinal"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.let { it in 1..count } == true &&
                    row["required"] in setOf(JsonPrimitive(true), JsonPrimitive(false)) &&
                    (row["evidence_receipt_count"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.let { it >= 0 } == true &&
                    row.text("category") in labels &&
                    row.text("label") == labels[row.text("category")] &&
                    row.text("kind") in setOf("REQUIREMENT", "CAPABILITY") &&
                    row.text("state") in setOf("PASS", "FAIL", "BLOCKED", "NOT_TESTED") &&
                    row.text("id_sha256").matches(Regex("[a-f0-9]{64}")) &&
                    validDisposition(row) &&
                    (row["operation"] == null || operation(row.text("operation")) == row.text("operation")) &&
                    (row["evidence_receipt_digests"] as? JsonArray)?.let { it.size <= 8 && it.all { id -> (id as? JsonPrimitive)?.contentOrNull?.matches(Regex("[a-f0-9]{64}")) == true } } == true &&
                    (row["evidence_class_counts"] as? JsonObject)?.let { it.keys == classes && it.values.all { countValue -> (countValue as? JsonPrimitive)?.intOrNull?.let { it >= 0 } == true } } == true
            }
    }

    private fun validDisposition(row: JsonObject): Boolean {
        val disposition = GitHubCriterionBlocker.from(row.text("blocker"))
        val actionValid = if (disposition != null) {
            row.text("state") != "PASS" && row.text("next_action") == disposition.nextAction
        } else {
            row.text("blocker") == blocker(row.text("category"), row.text("state")) && row.text("next_action") == nextAction(row.text("category"), row.text("state"))
        }
        return actionValid &&
            (
                row["operation_identity"] == null ||
                    row.text("operation_identity") == if (row["operation"] != null) {
                        "CANONICAL"
                    } else if (row.text("category") == "API_OPERATION") {
                        "UNRESOLVED"
                    } else {
                        "NOT_APPLICABLE"
                    }
                ) &&
            (row["applicability"] == null || row.text("applicability") == if (row["required"] == JsonPrimitive(false)) "EXCLUDED" else "REQUIRED") &&
            (row["authorization"] == null || row.text("authorization") in setOf("AUTHORIZED", "NOT_AUTHORIZED", "DENIED", "UNKNOWN")) &&
            (row["availability"] == null || row.text("availability") in setOf("AVAILABLE", "UNAVAILABLE", "UNKNOWN")) &&
            (row["proof_scope"] == null || row.text("proof_scope") in setOf("UNVERIFIED", "TASK_REQUIREMENT", "LIVE_RESPONSE", "RETAINED_RESPONSE", "MOCK_RESPONSE", "RESPONSE_ONLY")) &&
            (row["attempted"] == null || row["attempted"] in setOf(JsonPrimitive(true), JsonPrimitive(false)))
    }

    private fun operation(id: String): String? {
        val tool = id.substringBefore(':').githubOperationFamily()
        val action = id.substringAfter(':', "default").ifBlank { "default" }
        if (tool in setOf("github", "github_repository")) lifecycleActions[action]?.let { return "github_repository:$it" }
        if (tool == "repository_graph") return "$tool:$action".takeIf { RepositoryGraphOperationCatalog.find(action) != null }
        return "$tool:$action".takeIf { tool in tools && (action in actions || action in nativeActions[tool].orEmpty() || tool == "github_repository" && action in repositoryActions) }
    }

    private fun blocker(category: String, state: String): String = when {
        state == "PASS" -> "NONE"
        state == "FAIL" -> "VERIFICATION_FAILED"
        state == "BLOCKED" -> "REQUIRED_OPERATION_BLOCKED"
        category == "DEVICE_EXECUTION" -> "DEVICE_EXECUTION_NOT_OBSERVED"
        category == "FIXTURE_LIFECYCLE" -> "FIXTURE_PROOF_INCOMPLETE"
        category == "REPOSITORY_GRAPH" -> "GRAPH_QUALIFICATION_INCOMPLETE"
        category == "REPOSITORY_LIFECYCLE" -> "REPOSITORY_OPERATION_UNVERIFIED"
        else -> "MATCHING_EVIDENCE_MISSING"
    }

    private fun nextAction(category: String, state: String): String = when {
        state == "PASS" -> "RETAIN_VERIFIED_EVIDENCE"
        category == "FIXTURE_LIFECYCLE" -> "RECONCILE_OWNED_FIXTURE_THEN_VERIFY_ABSENCE"
        category == "EXISTING_FIXTURE_INSPECTION" -> "INSPECT_EXISTING_FIXTURE_AT_RECORDED_REVISION"
        category == "BUILD_REVISION_BINDING" -> "OBSERVE_EXACT_BUILD_AND_REPOSITORY_REVISION"
        category == "DEVICE_EXECUTION" -> "RUN_CURRENT_BUILD_ON_RECORDED_DEVICE"
        category == "REPOSITORY_GRAPH" -> "QUALIFY_SELECTED_GATEWAY_AND_COMMIT"
        category == "REPOSITORY_LIFECYCLE" -> "VERIFY_RETAINED_REPOSITORY_OPERATION"
        category == "EVIDENCE_SEPARATION" -> "CLASSIFY_RETAINED_EVIDENCE_SOURCES"
        category in setOf("API_OPERATION", "TOOL_ACTION_COVERAGE") -> "PERFORM_UNVERIFIED_AUTHORIZED_OPERATION"
        category == "CI_OBSERVATION" -> "INSPECT_EXISTING_WORKFLOW_AT_RECORDED_REVISION"
        category == "CI_VERIFICATION" -> "VERIFY_OWNED_WORKFLOW_AT_EXACT_REVISION"
        else -> "INSPECT_PROTECTED_CRITERION_AND_MATCHING_EVIDENCE"
    }

    private fun evidenceClasses(receipt: JsonObject): Set<String> {
        if (receipt["trusted"] != JsonPrimitive(true)) return setOf("NOT_TESTED")
        val tool = receipt.text("tool").githubOperationFamily()
        val action = (receipt["arguments"] as? JsonObject)?.text("action")
        return buildSet {
            add(
                when (GitHubEvidenceOrigin.of(receipt)) {
                    "LIVE" -> if (tool.isGatewayRepositoryTool()) "APP_GATEWAY" else "LIVE_ACCOUNT"
                    "CACHED" -> "CACHED"
                    "LOCAL" -> "LOCAL"
                    "MOCKED" -> "MOCKED"
                    else -> "NOT_TESTED"
                }
            )
            if (tool == "github_ci" && action in setOf("runs", "run", "jobs", "logs", "workflows", "artifacts", "failure")) add("HISTORICAL_CI_OBSERVATION")
        }
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
