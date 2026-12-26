package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** Closed presentation receipt. It cannot become operation evidence or renew an execution budget. */
internal object GitHubFinalExplanationCheckpoint {
    private val gatewayFields = setOf("gateway_id", "gateway_execution_id", "gateway_provider", "gateway_local_backend", "gateway_local_only")

    /** A negotiated execution is one atomic tuple. Historical and direct provider receipts omit it entirely. */
    fun validGatewayBinding(proof: JsonObject): Boolean {
        if (gatewayFields.none(proof::containsKey)) return true
        // Older saved receipts prove only the endpoint. Never upgrade them to checked local weights.
        val localOnly = proof["gateway_local_only"]
        if (localOnly != null && localOnly !in setOf(JsonPrimitive(true), JsonPrimitive(false))) return false
        if (localOnly == JsonPrimitive(true) && proof["gateway_local_backend"] != JsonPrimitive(true)) return false
        return proof.text("gateway_id")?.matches(Regex("(?:gw_)?[0-9a-f]{32}")) == true &&
            proof.text("gateway_execution_id")?.matches(Regex("[0-9a-f]{32}|[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")) == true &&
            proof.text("gateway_provider")?.matches(Regex("[a-zA-Z0-9_. -]{1,64}")) == true &&
            proof["gateway_local_backend"] in setOf(JsonPrimitive(true), JsonPrimitive(false))
    }

    fun validate(result: JsonObject, ownerRunId: String?, profileDigest: String?, modelDigest: String?) {
        require(result.keys.all { it in setOf("status", "stage_budget", "provider_execution", "failure_code", "raw", "raw_sha256", "invocation_id", "reported_model_id") })
        require(result.toString().encodeToByteArray().size <= GitHubFinalExplanation.MAXIMUM_OUTPUT_BYTES * 2 + 1024)
        val status = result.text("status")
        require(status in setOf("COMPLETE", "INVALID_RESPONSE", "INSUFFICIENT_BUDGET"))
        val budget = requireNotNull(result["stage_budget"] as? JsonObject)
        val required = requireNotNull((budget["required"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull)
        val output = requireNotNull((budget["output_tokens_ceiling"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull)
        fun remaining(key: String): Long? = if (key !in budget) null else requireNotNull((budget[key] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull).also { require(it >= 0) }
        val expectedBudget = GitHubExplanationBudget.resolve(required, output, remaining("remaining_task_millis"), remaining("remaining_worker_millis"))
        require(budget == expectedBudget.json())
        require((status == "INSUFFICIENT_BUDGET") == !expectedBudget.admitted)
        result["failure_code"]?.let { require(result.text("failure_code")?.matches(Regex("[A-Z0-9_]{1,100}")) == true) }
        result["invocation_id"]?.let { require(identifier(result.text("invocation_id"))) }
        result["reported_model_id"]?.let { require(modelIdentifier(result.text("reported_model_id"))) }
        if (status == "COMPLETE") {
            val raw = requireNotNull(result.text("raw"))
            require(raw.isNotBlank() && raw.encodeToByteArray().size <= GitHubFinalExplanation.MAXIMUM_OUTPUT_BYTES)
            require(result["raw_sha256"] == JsonPrimitive(GitHubEvidenceBook.digest(raw)))
        } else {
            require("raw" !in result && "raw_sha256" !in result)
        }
        result["provider_execution"]?.let { value ->
            val proof = requireNotNull(value as? JsonObject)
            val fields = setOf("schema", "invocation_id", "owner_run_id", "same_profile_verified", "inference_observed", "generation_completed", "profile_digest", "route_digest", "requested_model_digest", "model_selection", "reported_model_id", "reported_runtime")
            require(proof.keys.all { it in fields || it in gatewayFields })
            require(validGatewayBinding(proof))
            require(proof["schema"] == JsonPrimitive("github.selected-ai-participation.v1"))
            require(identifier(ownerRunId) && proof["owner_run_id"] == JsonPrimitive(ownerRunId))
            require(identifier(result.text("invocation_id")) && proof["invocation_id"] == result["invocation_id"])
            require(listOf("same_profile_verified", "inference_observed", "generation_completed").all { proof[it] == JsonPrimitive(true) })
            require(listOf("profile_digest", "route_digest", "requested_model_digest").all { proof.text(it)?.matches(Regex("[a-f0-9]{64}")) == true })
            profileDigest?.let { require(proof["profile_digest"] == JsonPrimitive(it)) }
            modelDigest?.let { require(proof["requested_model_digest"] == JsonPrimitive(it)) }
            require(proof["model_selection"] in setOf(JsonPrimitive("EXPLICIT"), JsonPrimitive("GATEWAY_DEFAULT")))
            listOf("reported_model_id", "reported_runtime").forEach { key ->
                proof[key]?.takeUnless { it == JsonNull }?.let { require(modelIdentifier(proof.text(key))) }
            }
            if (result["reported_model_id"] != null && proof["reported_model_id"] != null && proof["reported_model_id"] != JsonNull) require(result["reported_model_id"] == proof["reported_model_id"])
        }
        if (status == "INSUFFICIENT_BUDGET") require(result.keys == setOf("status", "stage_budget"))
    }

    private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun identifier(value: String?): Boolean = value?.matches(Regex("[A-Za-z0-9._:-]{1,160}")) == true
    private fun modelIdentifier(value: String?): Boolean = value?.matches(Regex("[A-Za-z0-9][A-Za-z0-9._:/@+-]{0,159}")) == true && "://" !in value
}
