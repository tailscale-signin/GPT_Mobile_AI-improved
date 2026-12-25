package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.core.TaskCallAllowance
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Stage allocations live within the already authorized execution ceiling. */
internal object GitHubChecklistBudget {
    const val FIXTURE_CALLS = 4 // create, restore selected branch, dependencies, verified deletion
    const val VERIFICATION_RESERVE = 2

    // A one- or two-call task can spend its approved allowance on the requested read.
    fun ordinaryVerificationReserve(callLimit: Int?, outstandingCriteria: Int = 0): Int {
        if (outstandingCriteria <= 0 || callLimit != null && callLimit <= VERIFICATION_RESERVE) return 0
        val proofWindows = (outstandingCriteria.coerceAtLeast(0).toLong() + GitHubClaimBatches.REQUIREMENTS_PER_BATCH - 1) / GitHubClaimBatches.REQUIREMENTS_PER_BATCH
        val ceiling = minOf(GitHubClaimBatches.MAX_BATCHES, callLimit?.div(4)?.coerceAtLeast(VERIFICATION_RESERVE) ?: GitHubClaimBatches.MAX_BATCHES)
        return maxOf(VERIFICATION_RESERVE, minOf(proofWindows, ceiling.toLong()).toInt())
    }

    fun pendingCriteria(acceptedContract: JsonObject?, verificationReport: JsonObject?): Int =
        if (verificationReport != null) {
            GitHubAcceptanceWork.outstanding(verificationReport).count { !GitHubAcceptanceWork.deferred(it) }
        } else {
            (acceptedContract?.get("acceptance_criteria") as? kotlinx.serialization.json.JsonArray)?.size ?: 0
        }

    private val proofProducers = setOf("REVISION_AND_TESTS", "REGRESSION_AND_TESTS", "VALIDATION_JOBS", "DRAFT_PULL_REQUEST")

    /** Count a compound criterion once, using only its accepted proof routes. */
    private fun requiresProof(criterion: JsonObject, reported: JsonObject? = null): Boolean {
        if (criterion["required"] == JsonPrimitive(false)) return false
        if ((criterion["evidence_producer"] as? JsonPrimitive)?.content in proofProducers) return true
        val observed = (reported?.get("proof_obligations") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        return (criterion["proof_obligations"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().any { proof ->
            if (proof["required"] == JsonPrimitive(false) || (proof["evidence_producer"] as? JsonPrimitive)?.content !in proofProducers) return@any false
            val state = observed.singleOrNull { it["id"] == proof["id"] } ?: return@any true
            !GitHubAcceptanceWork.deferred(state) &&
                GitHubAcceptanceWork.outstanding(buildJsonObject { put("requirements", JsonArray(listOf(state))) }).isNotEmpty()
        }
    }

    /** Source discovery and writing an answer are not future tool-call obligations. */
    fun requestedProofCriteria(task: String): Int =
        GitHubAcceptanceContract.criteria(task, GitHubRequestCompletion.requirements(task)).count { requiresProof(it.json()) }

    fun pendingProofCriteria(acceptedContract: JsonObject?, verificationReport: JsonObject?): Int {
        val compiled = (acceptedContract?.get("acceptance_contract") as? JsonObject)?.get("criteria") as? JsonArray
        if (verificationReport != null) {
            // Older integration checkpoints omit criterion_contract. Recover all
            // proof routes from the same accepted criterion, never from report prose.
            val acceptedCriteria = compiled.orEmpty().filterIsInstance<JsonObject>().associateBy { it["id"] }
            return GitHubAcceptanceWork.outstanding(verificationReport).count { row ->
                val criterion = if (compiled != null) {
                    acceptedCriteria[row["id"]]
                } else {
                    row["criterion_contract"] as? JsonObject
                }
                !GitHubAcceptanceWork.deferred(row) && criterion != null && requiresProof(criterion, row)
            }
        }
        if (compiled != null) return compiled.filterIsInstance<JsonObject>().count { requiresProof(it) }
        val accepted = acceptedContract?.get("acceptance_criteria") as? JsonArray
        if (accepted != null) {
            val requirements = accepted.filterIsInstance<JsonPrimitive>().filter { it.isString }.map { it.content }
            val request = (acceptedContract?.get("requested_actions") as? JsonPrimitive)?.takeIf { it.isString }?.content ?: requirements.joinToString("\n")
            return GitHubAcceptanceContract.criteria(request, requirements).count { requiresProof(it.json()) }
        }
        return (acceptedContract?.get("requested_actions") as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(::requestedProofCriteria) ?: 0
    }

    /** Existing staged/remote work may reserve proof; unstarted task intent may not. */
    fun actionableProofCriteria(receipts: Map<String, JsonObject>, acceptedContract: JsonObject?, verificationReport: JsonObject?): Int {
        val pending = pendingProofCriteria(acceptedContract, verificationReport)
        if (pending == 0) return 0
        val compiled = acceptedContract?.get("acceptance_contract") as? JsonObject
        val rawRequest = (acceptedContract?.get("requested_actions") as? JsonPrimitive)?.takeIf { it.isString }?.content
        val request = rawRequest ?: (compiled?.get("original_request") as? JsonPrimitive)?.takeIf { it.isString }?.content
        val digest = if (rawRequest != null) acceptedContract?.get("request_digest") else compiled?.get("request_digest")
        val repository = (acceptedContract?.get("repository") as? JsonPrimitive)?.content?.takeIf(String::isNotBlank)
        val binding = (acceptedContract?.get("binding") as? JsonPrimitive)?.content?.takeIf(String::isNotBlank)
        val taskSource = request?.takeIf { repository != null && digest == JsonPrimitive(GitHubEvidenceBook.digest(it)) }
            ?.let { GitHubReviewComparison.taskSourceBinding(it, receipts, repository = repository, binding = binding) }
        return if (cleanupReserve(receipts) > 0 || GitHubProofObligations.observed(receipts, taskSource)) pending else 0
    }

    /** Once a fixture exists, optional reads cannot spend its reconciliation/cleanup allowance. */
    fun cleanupReserve(receipts: Map<String, JsonObject>): Int =
        GitHubSelfTestFixtures.checkpoint(receipts).filterIsInstance<JsonObject>().filter { it["final_state_verified"] != JsonPrimitive(true) }
            .sumOf { maxOf(FIXTURE_CALLS, it.number("cleanup_call_reserve")?.coerceIn(0, 128) ?: FIXTURE_CALLS) }

    fun acquisitionAllowed(receipts: Map<String, JsonObject>, current: Int? = null, verificationReserve: Int = 0): Boolean =
        acquisitionCapacity(receipts, current, verificationReserve, requested = 1) > 0

    /** Charge every independent read in a batch, not just the first proposed call. */
    fun acquisitionCapacity(receipts: Map<String, JsonObject>, current: Int? = null, verificationReserve: Int = 0, requested: Int = 1): Int {
        val wanted = requested.coerceAtLeast(0)
        val remaining = remaining(receipts, current) ?: return wanted
        val reserved = verificationReserve.coerceAtLeast(0).toLong() + cleanupReserve(receipts).toLong()
        return minOf(wanted.toLong(), (remaining.toLong() - reserved).coerceAtLeast(0)).toInt()
    }

    fun remaining(receipts: Map<String, JsonObject>, current: Int? = null): Int? {
        if (current != null) return current.coerceAtLeast(0)
        val observations = counters(receipts)
        return TaskCallAllowance.resolve(null, null, observations.minOfOrNull { it.limit }, observations.maxOfOrNull { it.used }, null, null).remaining
    }

    private data class Counter(val receipt: JsonObject, val limit: Int, val used: Int)

    private fun counters(receipts: Map<String, JsonObject>): List<Counter> = receipts.values.mapNotNull { receipt ->
        val raw = receipt["tool_budget"] as? JsonObject ?: return@mapNotNull null
        val used = raw.number("used")?.takeIf { it >= 0 } ?: return@mapNotNull null
        val limit = raw.number("limit")?.takeIf { it >= 0 } ?: return@mapNotNull null
        Counter(receipt, limit, used)
    }

    fun afterDeadline(budget: JsonObject): JsonObject = JsonObject(
        budget + mapOf("stop_reason" to JsonPrimitive("ACCEPTED_TASK_DEADLINE_REACHED"), "acquisition_allowed" to JsonPrimitive(false), "verification_acquisition_allowed" to JsonPrimitive(false))
    )

    fun checkpoint(
        receipts: Map<String, JsonObject>,
        current: Int? = null,
        fixtureCalls: Int = FIXTURE_CALLS,
        acceptedContract: JsonObject? = null,
        retainedBudget: JsonObject? = null,
        verificationReport: JsonObject? = null
    ): JsonObject = buildJsonObject {
        val contractLimit = acceptedContract?.number("effective_tool_call_limit") ?: acceptedContract?.number("tool_call_limit")
        val contractIdentity = acceptedContract?.takeIf { contractLimit != null }?.let { contract ->
            GitHubEvidenceBook.digest(JsonObject(contract.filterKeys { it in setOf("binding", "repository", "source_message_id", "request_digest", "tool_call_limit", "effective_tool_call_limit") }.toSortedMap()).toString())
        }
        val retained = retainedBudget?.takeIf { contractIdentity != null && it["accepted_contract_identity"] == JsonPrimitive(contractIdentity) }
        val observations = counters(receipts)
        val highest = observations.maxByOrNull { it.used }
        val receipt = highest?.receipt
        val observed = receipt?.get("tool_budget") as? JsonObject
        val receiptLimit = observations.minOfOrNull { it.limit }
        val allowance = TaskCallAllowance.resolve(contractLimit, current, receiptLimit, highest?.used, retained?.number("effective_call_limit"), retained?.number("remaining_calls"))
        val limit = allowance.limit
        val remaining = allowance.remaining
        limit?.let { put("effective_call_limit", it) }
        (acceptedContract?.get("tool_call_limit") ?: observed?.get("configured"))?.let { put("configured_call_limit", it) }
        contractIdentity?.let { put("accepted_contract_identity", it) }
        put(
            "limit_source",
            if (contractLimit != null && limit == contractLimit) {
                "AUTHORIZED_RUN_CONTRACT"
            } else if (receiptLimit == limit && receiptLimit != null) {
                "RECORDED_EXECUTION_ALLOWANCE"
            } else if (retained != null && limit != null) {
                (retained["limit_source"] as? JsonPrimitive)?.content ?: "RETAINED_EXECUTION_ALLOWANCE"
            } else {
                "NOT_RECORDED"
            }
        )
        put("limit_rule", "Minimum of the profile/chat allowance, workflow/task policy and explicit request ceiling.")
        remaining?.let { put("remaining_calls", it) }
        put("remaining_source", allowance.source.name)
        // A ceiling without its counter does not imply zero calls used. The
        // accepted identity also prevents a resumed report borrowing another task's allowance.
        if (limit != null && remaining != null) put("used_calls", limit - remaining)
        observed?.get("used")?.let { put("observed_used_calls", it) }
        observed?.get("sequence")?.let { put("observed_counter_sequence", it) }
        receipt?.get("receipt_id")?.let { put("observed_counter_receipt_id", it) }
        put("counter_scope", "Shared task allowance, including automatic result paging and recovery; live execution remaining supersedes receipt snapshots.")
        put("remaining_known", remaining != null)
        val outstanding = pendingCriteria(acceptedContract, verificationReport)
        val proofOutstanding = pendingProofCriteria(acceptedContract, verificationReport)
        val actionable = actionableProofCriteria(receipts, acceptedContract, verificationReport)
        val verificationReserve = ordinaryVerificationReserve(limit, actionable)
        put("verification_reserve", minOf(remaining ?: verificationReserve, verificationReserve))
        put("verification_pending_criteria", outstanding)
        put("proof_pending_criteria", proofOutstanding)
        put("proof_actionable_criteria", actionable)
        put("verification_reserve_scope", "Observed staged writes, owned fixtures and revision-bound CI targets only; task intent, source discovery, claim extraction and final response do not reserve tool calls.")
        val cleanup = cleanupReserve(receipts)
        put("verification_acquisition_allowed", remaining?.let { it > cleanup } == true)
        put("cleanup_reserve", minOf(remaining ?: FIXTURE_CALLS, cleanup))
        put("cleanup_reserve_scope", "Remaining reconciliation and verified cleanup of the existing task-owned fixture; does not raise the accepted allowance.")
        put("fixture_start_minimum", fixtureCalls + verificationReserve)
        put("acquisition_allowed", remaining?.let { it > verificationReserve + cleanup } ?: (limit != 0 && current == null))
        put("hard_limit_policy", "Use the authorized execution ceiling; never expand it to finish a checklist.")
        put("reporting", "Final response capacity remains separately reserved by the run budget.")
    }

    private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.intOrNull
}
