package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** A saved repair allowance belongs to one exact extraction payload and response schema. */
internal class GitHubClaimRepair(
    private val original: GitHubClaimBatches.Request,
    retained: JsonObject? = null,
    initialMaxClaims: Int = original.maxClaims
) {
    private val identity = identity(original)
    private var limit = initialMaxClaims
    private var schemaRepairs = 0
    private var outputReduced = initialMaxClaims < original.maxClaims
    private var correction = false
    private var exhausted = false
    private var invalidState = false
    private var attemptState = "READY"
    private var outputCapacityAtExhaustion: Int? = null
    private var capacityRecoveryUsed = false
    private var inFlightRecoveryUsed = false
    private var inFlightRecoveryEligible = false
    private var streamRecoveryUsed = false
    var rejectionWaitUsed = false
        private set
    private var kind: String? = null
    private var stage: String? = null
    private var criterionCorrection: GitHubClaimBatches.Request? = null
    var reviewFindings: JsonObject? = null
        private set

    init {
        require(initialMaxClaims in 1..original.maxClaims && original.maxClaims <= GitHubClaimBatches.MAX_CLAIMS)
        retained?.takeIf { it["request_sha256"] == JsonPrimitive(identity) }?.let { saved ->
            val savedLimit = saved.integer("max_claims")
            val reserved = saved.integer("schema_repairs_reserved")
            val flags = listOf("output_reduced", "schema_correction", "exhausted", "rejection_wait_used")
            val savedAttempt = (saved["attempt_state"] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content
            val savedKind = (saved["validation_kind"] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content
            val savedStage = (saved["validation_stage"] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content
            val savedCapacity = saved.integer("output_capacity_at_exhaustion")
            val savedCapacityRecovery = saved["capacity_recovery_used"]
            val savedInFlightRecovery = saved["in_flight_recovery_used"]
            val savedInFlightEligibility = saved["in_flight_recovery_eligible"]
            val savedStreamRecovery = saved["stream_recovery_used"]
            invalidState = saved["schema"] != JsonPrimitive(SCHEMA) ||
                savedLimit !in 1..original.maxClaims ||
                reserved !in 0..MAX_SCHEMA_REPAIRS ||
                savedAttempt !in setOf("READY", "IN_FLIGHT", "BLOCKED", "OUTPUT_LIMIT_EXHAUSTED") ||
                savedAttempt == "OUTPUT_LIMIT_EXHAUSTED" &&
                savedLimit != 1 ||
                flags.any { saved[it] !in setOf(JsonPrimitive(true), JsonPrimitive(false)) } ||
                ("output_capacity_at_exhaustion" in saved && (savedCapacity == null || savedCapacity <= 0)) ||
                (savedCapacityRecovery != null && savedCapacityRecovery !in setOf(JsonPrimitive(true), JsonPrimitive(false))) ||
                (savedCapacityRecovery == JsonPrimitive(true) && savedCapacity == null) ||
                (savedInFlightRecovery != null && savedInFlightRecovery !in setOf(JsonPrimitive(true), JsonPrimitive(false))) ||
                (savedInFlightEligibility != null && savedInFlightEligibility !in setOf(JsonPrimitive(true), JsonPrimitive(false))) ||
                (savedStreamRecovery != null && savedStreamRecovery !in setOf(JsonPrimitive(true), JsonPrimitive(false))) ||
                (savedInFlightEligibility == JsonPrimitive(true) && savedAttempt != "IN_FLIGHT") ||
                "validation_kind" in saved &&
                savedKind !in GitHubClaimBatches.invalidKinds ||
                "validation_stage" in saved &&
                savedStage !in GitHubClaimBatches.validationStages
            if (savedStage == "CRITERION_MAPPING" && "review_findings" !in saved) invalidState = true
            if ("criterion_correction_sha256" in saved && savedStage != "CRITERION_MAPPING") invalidState = true
            if (!invalidState && "review_findings" in saved) {
                val proposed = saved["review_findings"] as? JsonObject
                reviewFindings = proposed?.let {
                    runCatching { GitHubClaimBatches.validate(it, original) }.getOrNull()
                }
                invalidState = savedStage !in setOf("RECOMMENDATION_MAPPING", "CRITERION_MAPPING") ||
                    reserved != 1 ||
                    saved["schema_correction"] != JsonPrimitive(true) ||
                    reviewFindings?.let {
                        it == proposed &&
                            when (savedStage) {
                                "RECOMMENDATION_MAPPING" -> GitHubClaimBatches.needsRecommendationCorrection(it, original)
                                "CRITERION_MAPPING" -> {
                                    // Legacy reservations were for one criterion. Never widen a saved dispatch.
                                    val expected = saved["criterion_correction_sha256"]
                                    val count = requireNotNull(savedLimit)
                                    criterionCorrection = criterionRequest(it, count, allowMultiple = expected != null)
                                    // A reservation from before review context was retained may
                                    // only resume with the exact payload it originally reserved.
                                    if (expected != null && criterionCorrection?.let { request -> JsonPrimitive(identity(request)) } != expected) {
                                        criterionCorrection = criterionRequest(it, count, allowMultiple = true, legacyCatalog = true)
                                    }
                                    criterionCorrection?.let { request -> expected == null || expected == JsonPrimitive(identity(request)) } == true
                                }
                                else -> false
                            }
                    } != true
            }
            if (!invalidState) {
                limit = requireNotNull(savedLimit)
                schemaRepairs = requireNotNull(reserved)
                outputReduced = saved["output_reduced"] == JsonPrimitive(true)
                correction = saved["schema_correction"] == JsonPrimitive(true)
                exhausted = saved["exhausted"] == JsonPrimitive(true)
                attemptState = requireNotNull(savedAttempt)
                outputCapacityAtExhaustion = savedCapacity
                capacityRecoveryUsed = savedCapacityRecovery == JsonPrimitive(true)
                inFlightRecoveryUsed = savedInFlightRecovery == JsonPrimitive(true)
                inFlightRecoveryEligible = savedInFlightEligibility == JsonPrimitive(true)
                streamRecoveryUsed = savedStreamRecovery == JsonPrimitive(true)
                rejectionWaitUsed = saved["rejection_wait_used"] == JsonPrimitive(true)
                kind = savedKind
                stage = savedStage
            }
        }
    }

    private fun criterionRequest(findings: JsonObject, count: Int, allowMultiple: Boolean, legacyCatalog: Boolean = false): GitHubClaimBatches.Request? {
        val selected = if (count < original.maxClaims) GitHubClaimBatches.withClaimLimit(original, count) else original
        return try {
            GitHubClaimBatches.withMissingCriterionCorrection(selected, findings, allowMultiple, legacyCatalog)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /** A confirmed output-limit stop may recover once under a larger admitted allowance. */
    fun reserveCapacityRecovery(admittedOutputTokens: Int?): Boolean {
        val previous = outputCapacityAtExhaustion ?: return false
        if (invalidState || exhausted || capacityRecoveryUsed || attemptState != "OUTPUT_LIMIT_EXHAUSTED") return false
        if (admittedOutputTokens == null || admittedOutputTokens <= previous) return false
        capacityRecoveryUsed = true
        attemptState = "READY"
        return true
    }

    fun request(admittedOutputTokens: Int? = null): GitHubClaimBatches.Request {
        if (invalidState) {
            throw GitHubClaimExtraction.Failure(
                "GITHUB_EXTRACTION_REPAIR_STATE_INVALID",
                observations = JsonObject(observations() + ("claim_extraction_repair_blocker" to JsonPrimitive("SAVED_REPAIR_STATE_MALFORMED")))
            )
        }
        if (exhausted) throw exhaustedFailure()
        if (attemptState == "IN_FLIGHT") {
            if (inFlightRecoveryUsed) {
                throw GitHubClaimExtraction.Failure(
                    "GITHUB_EXTRACTION_REPAIR_STATE_INVALID",
                    observations = JsonObject(
                        observations() +
                            mapOf(
                                "claim_extraction_repair_blocker" to
                                    JsonPrimitive("SAVED_REPAIR_OUTCOME_UNKNOWN_RETRY_EXHAUSTED")
                            )
                    )
                )
            }
            // A saved schema correction may recover a process interruption once.
            // Initial, reduced-output, capacity-recovery, and explicitly failed
            // dispatches still require reconciliation. Legacy rows lack proof.
            if (!inFlightRecoveryEligible || !correction || schemaRepairs == 0 || outputReduced || capacityRecoveryUsed) {
                throw GitHubClaimExtraction.Failure(
                    "GITHUB_EXTRACTION_REPAIR_STATE_INVALID",
                    observations = JsonObject(observations() + ("claim_extraction_repair_blocker" to JsonPrimitive("SAVED_REPAIR_ATTEMPT_REQUIRES_INSPECTION")))
                )
            }
            inFlightRecoveryUsed = true
            inFlightRecoveryEligible = false
            attemptState = "READY"
        }
        val recoveryCapacityInsufficient = attemptState == "READY" && capacityRecoveryUsed && (admittedOutputTokens ?: 0) <= (outputCapacityAtExhaustion ?: 0)
        if (attemptState == "OUTPUT_LIMIT_EXHAUSTED" || recoveryCapacityInsufficient) {
            throw GitHubClaimExtraction.Failure(
                "GITHUB_EXTRACTION_OUTPUT_LIMIT",
                observations = JsonObject(
                    observations() + mapOf(
                        "claim_extraction_max_claims" to JsonPrimitive(limit),
                        "claim_extraction_repair_blocker" to JsonPrimitive("MINIMUM_CLAIM_OUTPUT_LIMIT"),
                        "retryable_without_new_input" to JsonPrimitive(false)
                    )
                )
            )
        }
        if (attemptState != "READY") {
            throw GitHubClaimExtraction.Failure(
                "GITHUB_EXTRACTION_REPAIR_STATE_INVALID",
                observations = JsonObject(observations() + ("claim_extraction_repair_blocker" to JsonPrimitive("SAVED_REPAIR_ATTEMPT_REQUIRES_INSPECTION")))
            )
        }
        criterionCorrection?.let { return it }
        val selected = if (limit < original.maxClaims) {
            GitHubClaimBatches.withClaimLimit(original, limit, invalidResponse = correction && !outputReduced)
        } else {
            original
        }
        return if (correction) GitHubClaimBatches.withSchemaCorrection(selected, kind, stage) else selected
    }

    /** Persist every dispatch, including the initial attempt, before opening the verifier. */
    fun beginAttempt(): Boolean {
        check(attemptState == "READY" && !invalidState && !exhausted)
        attemptState = "IN_FLIGHT"
        inFlightRecoveryEligible = correction && schemaRepairs > 0 && !outputReduced && !capacityRecoveryUsed && !inFlightRecoveryUsed && !streamRecoveryUsed
        return true
    }

    /** Only the collector's known-not-accepted rejection policy may release a dispatch. */
    fun reserveRejectionWait() {
        check(!rejectionWaitUsed)
        rejectionWaitUsed = true
        inFlightRecoveryEligible = false
        attemptState = "READY"
    }

    /** Reserve one new read-only invocation for an accepted interrupted stream. */
    fun reserveStreamRecovery(failure: GitHubClaimExtraction.Failure): Boolean {
        if (invalidState || exhausted || streamRecoveryUsed || attemptState != "IN_FLIGHT" || !GitHubClaimExtraction.canRecoverStream(failure)) return false
        streamRecoveryUsed = true
        inFlightRecoveryEligible = false
        attemptState = "READY"
        return true
    }

    /** Only locally validated terminal dispositions can reserve a new tool-free extraction. */
    fun advance(failure: GitHubClaimExtraction.Failure, admittedOutputTokens: Int? = null): Boolean {
        if (invalidState || exhausted || !failure.repairAllowed) return false
        inFlightRecoveryEligible = false
        if (failure.code == "GITHUB_EXTRACTION_OUTPUT_LIMIT") {
            if (limit <= 1) {
                // The collector permits repair only after a confirmed terminal
                // disposition. At one claim there is no smaller safe payload.
                attemptState = "OUTPUT_LIMIT_EXHAUSTED"
                outputCapacityAtExhaustion = admittedOutputTokens?.takeIf { it > 0 } ?: outputCapacityAtExhaustion
                return false
            }
            limit = 1
            outputReduced = true
            correction = false
            attemptState = "READY"
            return true
        }
        if (failure.code != "GITHUB_EXTRACTION_INVALID_RESPONSE" ||
            failure.observations?.get("claim_extraction_completed") != JsonPrimitive(true) ||
            failure.providerFailure?.transportComplete != true
        ) {
            return false
        }
        val details = failure.providerFailure.failureDetails
        kind = (details?.get("claim_extraction_failure_kind") as? JsonPrimitive)?.content?.takeIf(GitHubClaimBatches.invalidKinds::contains)
        stage = (details?.get("claim_extraction_validation_stage") as? JsonPrimitive)?.content?.takeIf(GitHubClaimBatches.validationStages::contains)
        if (schemaRepairs >= MAX_SCHEMA_REPAIRS) {
            exhausted = true
            attemptState = "READY"
            return false
        }
        if (stage in setOf("RECOMMENDATION_MAPPING", "CRITERION_MAPPING")) {
            reviewFindings = failure.reviewFindings
            if (stage == "CRITERION_MAPPING") {
                criterionCorrection = reviewFindings?.let { criterionRequest(it, limit, allowMultiple = true) }
                if (criterionCorrection == null) {
                    invalidState = true
                    attemptState = "BLOCKED"
                    return false
                }
            }
        }
        schemaRepairs++
        // A complete malformed response needs a format correction, not narrower
        // task coverage. Valid cardinality overflow is already repaired locally.
        correction = true
        attemptState = "READY"
        return true
    }

    fun retainUnrepairedFailure(failure: GitHubClaimExtraction.Failure): Boolean {
        if (attemptState != "IN_FLIGHT") return false
        // A returned failure is not an unobserved process interruption.
        inFlightRecoveryEligible = false
        attemptState = when {
            // A typed rejection proves the correction was not accepted. It may
            // resume after the saved cooldown without renewing the wait allowance.
            GitHubClaimExtraction.rejectedDecision(failure) != null -> "READY"
            failure.providerFailure?.transportComplete == true -> "BLOCKED"
            else -> "IN_FLIGHT"
        }
        return true
    }

    fun checkpoint(): JsonObject = buildJsonObject {
        put("schema", SCHEMA)
        put("request_sha256", identity)
        put("max_claims", limit)
        put("schema_repairs_reserved", schemaRepairs)
        put("output_reduced", outputReduced)
        put("schema_correction", correction)
        put("exhausted", exhausted)
        put("attempt_state", attemptState)
        outputCapacityAtExhaustion?.let { put("output_capacity_at_exhaustion", it) }
        put("capacity_recovery_used", capacityRecoveryUsed)
        put("in_flight_recovery_used", inFlightRecoveryUsed)
        put("in_flight_recovery_eligible", inFlightRecoveryEligible)
        put("stream_recovery_used", streamRecoveryUsed)
        put("rejection_wait_used", rejectionWaitUsed)
        kind?.let { put("validation_kind", it) }
        stage?.let { put("validation_stage", it) }
        reviewFindings?.let { put("review_findings", it) }
        criterionCorrection?.takeIf { it.requirementIds.size > 1 }?.let { put("criterion_correction_sha256", identity(it)) }
    }

    fun describe(failure: GitHubClaimExtraction.Failure, blockedBy: String? = null): GitHubClaimExtraction.Failure = GitHubClaimExtraction.Failure(
        when {
            blockedBy == "INPUT_LIMIT" -> "GITHUB_EXTRACTION_INPUT_LIMIT"
            exhausted && failure.code == "GITHUB_EXTRACTION_INVALID_RESPONSE" -> "GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED"
            else -> failure.code
        },
        failure.providerFailure,
        repairAllowed = failure.repairAllowed && !exhausted && !invalidState && attemptState != "OUTPUT_LIMIT_EXHAUSTED" && blockedBy == null,
        observations = JsonObject(failure.observations.orEmpty() + observations().filterKeys { it !in setOf("claim_extraction_failure_kind", "claim_extraction_validation_stage") } + buildJsonObject { blockedBy?.let { put("claim_extraction_repair_blocker", it) } }),
        rejectionRecoveryAllowed = failure.rejectionRecoveryAllowed
    )

    private fun observations(): JsonObject = buildJsonObject {
        put("claim_extraction_next_max_claims", limit)
        put("claim_extraction_schema_repairs_reserved", schemaRepairs)
        put("claim_extraction_schema_repair_limit", MAX_SCHEMA_REPAIRS)
        put("claim_extraction_repair_exhausted", exhausted)
        put("claim_extraction_repair_state_valid", !invalidState)
        put("claim_extraction_repair_attempt_state", attemptState)
        outputCapacityAtExhaustion?.let { put("claim_extraction_output_capacity_at_exhaustion", it) }
        put("claim_extraction_capacity_recovery_used", capacityRecoveryUsed)
        if (attemptState == "OUTPUT_LIMIT_EXHAUSTED") {
            put("claim_extraction_max_claims", limit)
            put("claim_extraction_repair_blocker", "MINIMUM_CLAIM_OUTPUT_LIMIT")
            put("retryable_without_new_input", false)
        }
        put("claim_extraction_rejection_wait_used", rejectionWaitUsed)
        put("claim_extraction_in_flight_recovery_eligible", inFlightRecoveryEligible)
        kind?.let { put("claim_extraction_failure_kind", it) }
        stage?.let { put("claim_extraction_validation_stage", it) }
    }

    private fun exhaustedFailure(): GitHubClaimExtraction.Failure {
        val fields = JsonObject(observations() + mapOf("claim_extraction_completed" to JsonPrimitive(true), "claim_extraction_max_claims" to JsonPrimitive(limit)))
        return GitHubClaimExtraction.Failure(
            "GITHUB_EXTRACTION_SCHEMA_REPAIR_EXHAUSTED",
            ProviderEvent.Failed(
                "The app could not read the result of its own answer check, even after one correction. The saved GitHub results are kept.",
                errorCode = "GITHUB_EXTRACTION_INVALID_RESPONSE",
                transportComplete = true,
                failureDetails = fields
            ),
            observations = fields
        )
    }

    companion object {
        private const val SCHEMA = "github.claim-repair.v1"
        private const val MAX_SCHEMA_REPAIRS = 1

        fun identity(request: GitHubClaimBatches.Request): String = GitHubEvidenceBook.digest(
            "$SCHEMA|${GitHubClaimBatches.responseSchemaJson(request.maxClaims)}|${request.maxClaims}|${request.requirementIds.sorted()}|${request.payload}"
        )

        /** A damaged checkpoint for an unchanged plan cannot renew its repair allowance. */
        fun retained(request: GitHubClaimBatches.Request, saved: JsonElement?, index: Int, total: Int, samePlan: Boolean): JsonObject? {
            if (saved == null) return null
            val identity = JsonPrimitive(identity(request))
            fun invalid() = buildJsonObject { put("request_sha256", identity) }
            val rows = saved as? JsonArray ?: return if (samePlan) invalid() else null
            if (samePlan) {
                if (rows.size != total || index !in rows.indices) return invalid()
                val row = rows[index]
                if (row == JsonNull) return null
                return (row as? JsonObject)?.takeIf { it["request_sha256"] == identity } ?: invalid()
            }
            val matches = rows.filterIsInstance<JsonObject>().filter { it["request_sha256"] == identity }
            return if (matches.size > 1) invalid() else matches.singleOrNull()
        }

        private fun JsonObject.integer(key: String): Int? = (get(key) as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.intOrNull
    }
}
