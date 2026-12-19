package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** A continuation binds the complete accepted requirement set; it cannot invent a defect census. */
internal object GitHubRemainingWork {
    const val KEY = "remaining_work"
    private const val SCHEMA = "github.remaining-work-inventory.v1"

    // Match the retained criterion owner's bound. Rendered previews are smaller;
    // the durable set is never truncated, including a 400-requirement task.
    private const val MAX_CRITERIA = 4096
    private const val PREVIEW_ROWS = 32
    private val passing = setOf("PASS", "PASSED", "RECOVERED")
    private val identityFields = setOf("schema", "binding", "repository", "source_message_id", "accepted_branch", "accepted_head_sha", "request_digest", "requested_actions")
    private val sourceFields = setOf("repository", "branch", "accepted_head_sha", "observed_head_sha", "latest_pull_source")

    fun key(binding: String): String = "remaining_work_" + GitHubEvidenceBook.digest(binding).take(24)

    /** Called by the task owner after accepting an exact continuation, under its receipt fence. */
    fun freeze(
        contract: JsonObject,
        report: JsonObject?,
        receipts: Map<String, JsonObject>,
        context: JsonObject,
        now: Long,
        epoch: Long,
        instruction: String,
        instructionMessageId: Int,
        taskSource: JsonObject? = null
    ): JsonObject {
        require(GitHubTaskContinuity.fixRemaining(instruction)) { "GITHUB_REMAINING_WORK_CONTROL_REQUIRED" }
        require(instructionMessageId > ((contract["source_message_id"] as? JsonPrimitive)?.intOrNull ?: Int.MAX_VALUE)) { "GITHUB_REMAINING_WORK_ORIGINAL_TASK_REQUIRED" }
        require(now > 0 && epoch >= 0) { "GITHUB_REMAINING_WORK_CHECKPOINT_INVALID" }
        val criteria = criteria(contract)
        val current = current(contract, report, receipts, context, now, epoch)
        val remaining = current.filter { it.state() !in passing }.map { it.getValue("id") }
        val inventory = buildJsonObject {
            put("schema", SCHEMA)
            put("binding", contract.getValue("binding"))
            put("repository", contract.getValue("repository"))
            put("source_message_id", contract.getValue("source_message_id"))
            put("request_digest", contract.getValue("request_digest"))
            put("accepted_identity_sha256", identity(contract))
            put("criteria", JsonArray(criteria))
            put("initial_remaining_ids", JsonArray(remaining))
            put("instruction_message_id", instructionMessageId)
            put("instruction_sha256", GitHubEvidenceBook.digest(instruction))
            put("frozen_at_ms", now)
            put("receipt_epoch", epoch)
            put("receipt_set_sha256", GitHubReceiptLedger.digest(receipts))
            report?.let { put("checkpoint_sha256", GitHubReceiptLedger.fingerprint(it)) }
            put("source", JsonObject(context.filterKeys { it in sourceFields }))
            taskSource?.let { put("task_source_binding", it) }
            put("source_state", if (sourceBound(context)) "BOUND" else "REQUIRES_SOURCE_RESOLUTION")
            put("membership_complete", true)
            put("scope", "ORIGINAL_ACCEPTED_TASK_REQUIREMENTS")
            put("repository_defect_census", false)
            put("execution_authority", false)
        }
        return JsonObject(inventory + ("inventory_id" to JsonPrimitive(GitHubReceiptLedger.fingerprint(inventory))))
    }

    /** The immutable cohort must still describe the same accepted criteria, not merely the same label. */
    fun validate(inventory: JsonObject, contract: JsonObject) {
        val criteria = criteria(contract)
        val remaining = inventory["initial_remaining_ids"] as? JsonArray
        val ids = criteria.map { it.getValue("id") }.toSet()
        check(
            inventory["schema"] == JsonPrimitive(SCHEMA) &&
                inventory["binding"] == contract["binding"] &&
                inventory["repository"] == contract["repository"] &&
                inventory["source_message_id"] == contract["source_message_id"] &&
                inventory["request_digest"] == contract["request_digest"] &&
                inventory["accepted_identity_sha256"] == JsonPrimitive(identity(contract)) &&
                inventory["criteria"] == JsonArray(criteria) &&
                inventory["membership_complete"] == JsonPrimitive(true) &&
                inventory["execution_authority"] == JsonPrimitive(false) &&
                remaining != null &&
                remaining.distinct().size == remaining.size &&
                remaining.all { it in ids } &&
                inventory["inventory_id"] == JsonPrimitive(GitHubReceiptLedger.fingerprint(JsonObject(inventory - "inventory_id")))
        ) { "GITHUB_REMAINING_WORK_IDENTITY_CHANGED: Restore the original accepted inventory; no replacement scope was admitted." }
    }

    /** Map only current qualified acceptance. A successful invocation or a model PASS is insufficient. */
    fun project(
        inventory: JsonObject,
        contract: JsonObject,
        report: JsonObject?,
        receipts: Map<String, JsonObject>,
        context: JsonObject,
        now: Long,
        epoch: Long,
        executionLedger: JsonObject
    ): JsonObject {
        validate(inventory, contract)
        val initialRemaining = (inventory.getValue("initial_remaining_ids") as JsonArray).toSet()
        val current = current(contract, report, receipts, context, now, epoch)
        val unknown = (executionLedger["unresolved_remote_outcomes"] as? JsonPrimitive)?.intOrNull
        val approvals = executionLedger["pending_approvals"] as? JsonArray
        val fence = when {
            executionLedger["schema"] != JsonPrimitive("github.execution-ledger.v1") || unknown == null || approvals == null -> "EXECUTION_STATE_UNAVAILABLE"
            unknown > 0 -> "RECONCILE_REMOTE_OUTCOME"
            approvals.isNotEmpty() -> "WAITING_FOR_APPROVAL"
            executionLedger["requested_task"] == JsonPrimitive("REJECTED") -> "RECONCILE_REJECTED_OPERATION"
            !sourceBound(context) -> "RESOLVE_ACCEPTED_SOURCE"
            else -> null
        }
        val rows = current.map { row ->
            val verified = row.state() in passing
            val ids = ((row[GitHubCriterionContinuity.KEY] as? JsonObject)?.get("receipt_fingerprints") as? JsonObject).orEmpty().keys.sorted()
            buildJsonObject {
                put("id", row.getValue("id"))
                put("requirement", row.getValue("requirement"))
                put("criterion_sha256", GitHubCriterionContinuity.criterionDigest(row))
                put("initially_remaining", row.getValue("id") in initialRemaining)
                put("verified", verified)
                put(
                    "status",
                    if (verified) {
                        "VERIFIED"
                    } else if (row.text("evaluation_state") == "INVALIDATED") {
                        "REQUIRES_REVALIDATION"
                    } else if (row.state() in setOf("FAIL", "FAILED")) {
                        "FAILED"
                    } else {
                        "UNVERIFIED"
                    }
                )
                put("receipt_ids", JsonArray(ids.map(::JsonPrimitive)))
                row["invalidation_reason"]?.let { put("invalidation_reason", it) }
                row[GitHubCriterionContinuity.KEY]?.let { put("qualification", it) }
            }
        }
        val outstanding = rows.filter { it["verified"] != JsonPrimitive(true) }
        return buildJsonObject {
            put("schema", "github.remaining-work-progress.v1")
            put("inventory_id", inventory.getValue("inventory_id"))
            put("binding", inventory.getValue("binding"))
            put("source_message_id", inventory.getValue("source_message_id"))
            put("request_digest", inventory.getValue("request_digest"))
            put("scope", "ORIGINAL_ACCEPTED_TASK_REQUIREMENTS")
            put("repository_defect_census", false)
            put("membership_complete", true)
            put("required_count", rows.size)
            put("initial_remaining_count", initialRemaining.size)
            put("verified_count", rows.size - outstanding.size)
            put("remaining_count", outstanding.size)
            put("reopened_count", outstanding.count { it["initially_remaining"] == JsonPrimitive(false) })
            put("status", fence ?: if (outstanding.isEmpty()) "BOUND_REQUIREMENTS_VERIFIED" else "REMAINING_ACCEPTED_WORK")
            put("source_changed_since_freeze", inventory["source"] != JsonObject(context.filterKeys { it in sourceFields }))
            put("current_source", JsonObject(context.filterKeys { it in sourceFields }))
            put("requirements", JsonArray(rows))
            put("remaining_ids", JsonArray(outstanding.map { it.getValue("id") }))
            put("bound_requirements_verified", fence == null && outstanding.isEmpty())
            put("task_completion_verified", fence == null && outstanding.isEmpty() && report?.get("completion_verified") == JsonPrimitive(true) && executionLedger["requested_task"] == JsonPrimitive("VERIFIED_COMPLETE"))
            put("execution_authority", false)
            put("instruction", "Continue only the original accepted requirements. Reuse source-current qualified completion and reconcile uncertain writes before any retry. Changed proof requires revalidation, not replaying completed writes. This inventory neither authorizes publication nor claims that every repository defect is known.")
        }
    }

    /** Prompt limits never change durable membership or conceal the omitted row count. */
    fun preview(progress: JsonObject): JsonObject {
        val rows = (progress["requirements"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val selected = (rows.filter { it["verified"] != JsonPrimitive(true) } + rows.filter { it["verified"] == JsonPrimitive(true) }).take(PREVIEW_ROWS)
        return JsonObject(
            progress.filterKeys { it !in setOf("requirements", "remaining_ids") } + buildJsonObject {
                put("requirements", JsonArray(selected.map { row -> JsonObject(row.filterKeys { it !in setOf("qualification", "receipt_ids") }) }))
                put("preview_complete", selected.size == rows.size)
                put("omitted_requirement_count", rows.size - selected.size)
                put("full_inventory_store", key(progress.text("binding")))
            }
        )
    }

    private fun current(contract: JsonObject, report: JsonObject?, receipts: Map<String, JsonObject>, context: JsonObject, now: Long, epoch: Long): List<JsonObject> {
        val pending = buildJsonObject {
            put("binding", contract.getValue("binding"))
            put("request_digest", contract.getValue("request_digest"))
            put(
                "requirements",
                JsonArray(
                    criteria(contract).map { criterion ->
                        JsonObject(criterion + mapOf("status" to JsonPrimitive("UNTESTED"), "acceptance_state" to JsonPrimitive("NOT_TESTED")))
                    }
                )
            )
        }
        check(context["binding"] == contract["binding"] && context["repository"] == contract["repository"]) { "GITHUB_REMAINING_WORK_CONTEXT_CHANGED" }
        val qualified = GitHubCriterionContinuity.preserve(report, pending, receipts, context, now, epoch)
        return (qualified.getValue("requirements") as JsonArray).filterIsInstance<JsonObject>()
    }

    private fun criteria(contract: JsonObject): List<JsonObject> {
        check(
            contract["schema"] == JsonPrimitive("github.task-contract.v1") &&
                contract.text("binding").isNotBlank() &&
                contract.text("repository").contains('/') &&
                contract.text("request_digest") == GitHubEvidenceBook.digest(contract.text("requested_actions")) &&
                contract.text("requested_actions").isNotBlank()
        ) { "GITHUB_REMAINING_WORK_CONTRACT_UNAVAILABLE" }
        val accepted = contract["acceptance_criteria"] as? JsonArray
        val compiled = (contract["acceptance_contract"] as? JsonObject)?.get("criteria") as? JsonArray
        check(
            accepted != null &&
                accepted.isNotEmpty() &&
                accepted.size <= MAX_CRITERIA &&
                accepted.distinct().size == accepted.size &&
                accepted.all { it is JsonPrimitive && it.isString && it.content.isNotBlank() } &&
                compiled != null &&
                compiled.size == accepted.size &&
                compiled.all { it is JsonObject }
        ) { "GITHUB_REMAINING_WORK_MEMBERSHIP_UNAVAILABLE: The complete accepted criterion set is required; no truncated inventory was accepted." }
        return accepted.map { value ->
            val text = (value as JsonPrimitive).content
            val id = GitHubRequestCompletion.id(text)
            val criterion = compiled.filterIsInstance<JsonObject>().singleOrNull { it["id"] == JsonPrimitive(id) && it["text"] == value }
            check(criterion != null) { "GITHUB_REMAINING_WORK_CRITERION_CHANGED" }
            buildJsonObject {
                put("id", id)
                put("requirement", text)
                put("criterion_contract", criterion)
            }
        }
    }

    private fun identity(contract: JsonObject) = GitHubReceiptLedger.fingerprint(JsonObject(contract.filterKeys { it in identityFields }))
    private fun sourceBound(context: JsonObject): Boolean = if ("latest_pull_source" in context) {
        (context["latest_pull_source"] as? JsonObject)?.text("head_sha")?.matches(Regex("[a-f0-9]{40}")) == true
    } else {
        listOf("observed_head_sha", "accepted_head_sha").any { context.text(it).matches(Regex("[a-f0-9]{40}")) }
    }
    private fun JsonObject.state(): String = text("acceptance_state").ifBlank { text("status") }
    private fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
}
