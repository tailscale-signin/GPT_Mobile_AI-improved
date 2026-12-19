package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Refresh fully consumed native proof clauses as receipts arrive; never synthesize a final answer. */
internal object GitHubCriterionIncremental {
    private const val KEY = "incremental_criterion_evaluation"
    private val path = "`?[A-Za-z0-9_./-]+\\.(?:kt|kts|java|md|py|js|ts|tsx|yml|yaml|json|xml)`?"
    private val category = "(?:(?:repository|applicable|relevant|selected|current)\\s+)*(?:instructions?|source(?:\\s+(?:code|files?))?|code|tests?|files?)"
    private val target = "(?:$category(?:\\s+(?:in\\s+)?$path)?|$path)"

    // Unknown purposes, conditions, whole-file quantifiers and additional deliverables
    // stay with the full verifier. An observed window cannot establish those semantics.
    private val inspection = Regex("(?i)^(?:please\\s+)?(?:inspect|read)\\s+(?:the\\s+)?$target(?:\\s+(?:and\\s+)?$target)*[.!]?$")
    private val simpleOperation = Regex("(?i)^(?:please\\s+)?(?:create|make|add|delete|remove|update|edit|close|reopen)\\s+(?:(?:a|an|the|new|existing|github)\\s+)*(?:branch|issue|pull request|pr)\\b")
    private val sha = Regex("[a-fA-F0-9]{40}")
    private val passed = setOf("PASS", "PASSED", "RECOVERED")

    fun evaluate(
        task: String,
        progress: JsonObject,
        criteria: List<GitHubAcceptanceContract.Criterion>,
        receipts: Map<String, JsonObject>,
        context: JsonObject,
        now: Long,
        epoch: Long
    ): JsonObject {
        val original = progress["requirements"] as? JsonArray ?: return progress
        val rows = original.filterIsInstance<JsonObject>()
        val definitions = criteria.associateBy { it.id }
        if (rows.size != original.size ||
            rows.size > 4096 ||
            rows.map { it.text("id") }.distinct().size != rows.size ||
            definitions.size != criteria.size ||
            progress.text("binding").isBlank() ||
            progress["binding"] != context["binding"] ||
            progress["request_digest"] != JsonPrimitive(GitHubEvidenceBook.digest(task)) ||
            context.text("repository").isBlank()
        ) {
            return progress
        }
        val scoped = receipts.filterValues {
            it["binding"] == progress["binding"] &&
                it["repository"] == context["repository"] &&
                it["trusted"] == JsonPrimitive(true) &&
                it["verification_eligible"] != JsonPrimitive(false)
        }
        val eligible = scoped.keys.filterTo(linkedSetOf()) { GitHubCriterionContinuity.eligibleSupport(it, progress, receipts, now, epoch) { receipt -> matchesContext(receipt, context) } }
        // A completed historical write proves that the operation happened. Only
        // its fresh final-state readback can prove the resource still matches.
        val operations = scoped.filterValues { receipt ->
            val args = receipt["arguments"] as? JsonObject
            val native = args?.let { if (receipt.text("tool").substringBefore("__") == "github") it else GitHubOperationTool.nativeArguments(receipt.text("tool"), it) }
            native?.text("action") in setOf("create_branch", "delete_branch", "create_issue", "update_issue", "create_pull_request", "update_pull_request") &&
                receipt["success"] == JsonPrimitive(true) &&
                GitHubEvidenceOrigin.of(receipt) == "LIVE" &&
                receipt["dispatched"] == JsonPrimitive(true) &&
                receipt["shared_result"] != JsonPrimitive(true) &&
                receipt["source_observation_receipt_id"] == null &&
                matchesContext(receipt, context) &&
                GitHubExecutionLedger.receiptState(receipt) == GitHubExecutionLedger.ReceiptState.COMPLETED &&
                (receipt["observed_at_ms"] as? JsonPrimitive)?.longOrNull?.let { it in 1..now } == true
        }.keys
        val selectedSource = context["latest_pull_source"] as? JsonObject
        val head = selectedSource?.text("head_sha") ?: context.text("observed_head_sha").ifBlank { context.text("accepted_head_sha") }
        val source = selectedSource ?: buildJsonObject {
            put("binding", progress.getValue("binding"))
            put("repository", context.getValue("repository"))
            put("head_sha", head)
        }
        val sourceResolved = sha.matches(head) &&
            ("latest_pull_source" !in context || selectedSource != null) &&
            source["binding"] == progress["binding"] &&
            source["repository"] == context["repository"]
        val sourcePaths by lazy {
            eligible.associateWith { id ->
                scoped[id]?.takeIf { it["source_head_sha"] == JsonPrimitive(head) }?.let(GitHubCriterionAcceptance::observedSourcePaths).orEmpty()
            }
        }
        val completed = linkedSetOf<String>()
        var evaluated = 0
        val result = rows.map { row ->
            val criterion = definitions[row.text("id")]
            val exactContract = criterion != null &&
                row["criterion_contract"] == criterion.json() &&
                row.text("requirement") == criterion.text &&
                row["required"] != JsonPrimitive(false) &&
                row.text("status") !in setOf("OUT_OF_SCOPE", "NOT_REQUESTED")
            val supported = exactContract && criterion.proofObligations.isEmpty()
            val sourceClause = supported && criterion!!.producer == GitHubAcceptanceContract.Producer.SOURCE_OBSERVATION && inspection.matches(criterion.text.trim())
            val comparisonClause = supported &&
                criterion!!.producer == GitHubAcceptanceContract.Producer.COMPARISON_OBSERVATION &&
                GitHubReviewComparison.comparisonOnly(criterion.text) &&
                !criterion.text.trimStart().startsWith("report", true)
            val operationClause = supported &&
                criterion!!.producer == GitHubAcceptanceContract.Producer.REQUEST_SPECIFIC &&
                simpleOperation.containsMatchIn(criterion.text.trim()) &&
                GitHubOperationAcceptance.supports(criterion.text)
            if (!sourceClause && !comparisonClause && !operationClause) {
                if (exactContract) {
                    val missing = criterion.dependencies.filter { it !in completed }
                    if (missing.isNotEmpty()) {
                        return@map JsonObject(
                            row + buildJsonObject {
                                put("pending_dependencies", JsonArray(missing.map(::JsonPrimitive)))
                                if (row.state() in passed) {
                                    put("acceptance_state", "BLOCKED")
                                    put("status", "BLOCKED")
                                    put("acceptance_mismatch", "DEPENDENCIES_INCOMPLETE")
                                    put("acceptance", "Revalidate the prerequisite evidence before accepting this dependent result.")
                                }
                            }
                        )
                    }
                    if (row.state() in passed) completed += row.text("id")
                    if ((row["pending_dependencies"] as? JsonArray).orEmpty().isNotEmpty()) {
                        return@map JsonObject(
                            row + buildJsonObject {
                                put("pending_dependencies", JsonArray(emptyList()))
                                if (row.text("acceptance_mismatch") == "DEPENDENCIES_INCOMPLETE") {
                                    put("acceptance_state", "NOT_TESTED")
                                    put("status", "UNTESTED")
                                    put("acceptance_mismatch", "ACCEPTANCE_EVIDENCE_MISSING")
                                    put("acceptance", "Prerequisites are verified. Check the independent evidence for this criterion.")
                                }
                            }
                        )
                    }
                }
                return@map row
            }
            evaluated++
            val exact = requireNotNull(criterion)
            val links = when {
                sourceClause -> {
                    val relevant = GitHubCriterionAcceptance.sourceSelector(exact.text)
                    sourcePaths.filterValues { it.any(relevant) }.keys
                }
                operationClause -> eligible + operations
                else -> eligible.filterTo(linkedSetOf()) { scoped[it]?.get("source_head_sha") == JsonPrimitive(head) }
            }
            val mapping = buildJsonObject {
                put("operation_receipts", JsonArray(operations.sorted().map(::JsonPrimitive)))
                put("verification_receipts", JsonArray(eligible.sorted().map(::JsonPrimitive)))
            }
            val missing = exact.dependencies.filter { it !in completed }
            val assessment = when {
                missing.isNotEmpty() -> GitHubRequestCompletion.Assessment(GitHubAcceptanceLedger.State.BLOCKED, "Verify the unchanged preceding criteria before this proof can pass")
                (!operationClause || "latest_pull_source" in context) && !sourceResolved -> GitHubRequestCompletion.Assessment(GitHubAcceptanceLedger.State.BLOCKED, "The accepted repository source revision is unresolved; unrelated or previous-head observations cannot satisfy this criterion")
                operationClause && pendingDecision(scoped) -> GitHubRequestCompletion.Assessment(GitHubAcceptanceLedger.State.BLOCKED, "An unresolved operation or user decision remains; reconcile it before accepting final resource state")
                operationClause -> GitHubOperationAcceptance.evaluate(exact.text, mapping, scoped, now)?.let { GitHubRequestCompletion.Assessment(it.state, it.reason) }
                else -> GitHubCriterionAcceptance.evaluate(exact, null, links, scoped, now, source)
            } ?: GitHubRequestCompletion.Assessment(GitHubAcceptanceLedger.State.NOT_TESTED, "The native predicate did not establish this complete criterion")
            if (assessment.state == GitHubAcceptanceLedger.State.PASS) completed += exact.id
            JsonObject(
                row.filterKeys { it !in setOf(GitHubCriterionContinuity.KEY, "retained_assessment", "current_evaluation_reason", "retention_scope", "invalidation_reason", "last_qualified_assessment", "acceptance_mismatch", "missing_evidence_ids") } + buildJsonObject {
                    put("acceptance_state", assessment.state.name)
                    put(
                        "status",
                        when (assessment.state) {
                            GitHubAcceptanceLedger.State.PASS -> "PASSED"
                            GitHubAcceptanceLedger.State.FAIL -> "FAILED"
                            GitHubAcceptanceLedger.State.BLOCKED -> "BLOCKED"
                            GitHubAcceptanceLedger.State.NOT_TESTED -> "UNTESTED"
                        }
                    )
                    put("acceptance", assessment.reason)
                    put("evaluation_state", "EVALUATED")
                    put("acceptance_evaluator_branch", "INCREMENTAL_NATIVE_PROOF")
                    put("evaluation_scope", "CRITERION_PROOF_ONLY")
                    put("evaluated_at_ms", now)
                    put("receipt_ids", JsonArray(links.sorted().map(::JsonPrimitive)))
                    put("pending_dependencies", JsonArray(missing.map(::JsonPrimitive)))
                    if (!operationClause && sourceResolved) put("task_source_binding", source)
                }
            )
        }
        if (evaluated == 0 && result == rows) return progress
        return JsonObject(
            progress + buildJsonObject {
                put("requirements", JsonArray(result))
                put("remaining_requirements", JsonArray(result.filter { it["required"] != JsonPrimitive(false) && it.text("status") !in setOf("OUT_OF_SCOPE", "NOT_REQUESTED") && it.state() !in passed }))
                put("completion_verified", false)
                put("response_prepared", false)
                put("response_delivered", false)
                put(
                    KEY,
                    buildJsonObject {
                        put("schema", "github.incremental-criterion-evaluation.v1")
                        put("evaluated_criteria", evaluated)
                        put("accepted_evidence_epoch", epoch)
                        put("execution_authority", false)
                        put("scope", "Fully consumed deterministic proof clauses only; analysis, semantic implementation, reporting and response delivery still require their own verification.")
                    }
                )
            }
        )
    }

    private fun pendingDecision(receipts: Map<String, JsonObject>): Boolean {
        val reconciled = GitHubExecutionLedger.reconciledReceiptIds(receipts)
        return GitHubPendingApproval.snapshot(receipts).isNotEmpty() ||
            receipts.any { (id, receipt) ->
                receipt.text("error_code") in setOf("GITHUB_DECISION_REQUIRED", "USER_INPUT_REQUIRED") ||
                    GitHubExecutionLedger.receiptState(receipt) == GitHubExecutionLedger.ReceiptState.DISPATCHED ||
                    GitHubExecutionLedger.receiptState(receipt) == GitHubExecutionLedger.ReceiptState.UNKNOWN_OUTCOME &&
                    id !in reconciled
            }
    }

    private fun matchesContext(receipt: JsonObject, context: JsonObject): Boolean {
        for ((current, recorded) in listOf(
            "authorization_sha256" to GitHubPolicyReadRecovery.AUTHORITY,
            "runtime" to "runtime_identity",
            "provider_route_sha256" to "provider_route_sha256"
        )) {
            if (current in context && context[current] != (receipt[recorded] ?: kotlinx.serialization.json.JsonNull)) return false
        }
        val schemas = context["tool_contracts"] as? JsonObject
        if (schemas != null && (schemas.isNotEmpty() || receipt["tool_schema_sha256"] != null)) {
            val expected = schemas[receipt.text("tool")] ?: return false
            if (receipt["tool_schema_sha256"] != JsonPrimitive(GitHubEvidenceBook.digest(expected.toString()))) return false
        }
        return true
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.orEmpty()
    private fun JsonObject.state() = text("acceptance_state").ifBlank { text("status") }
}
