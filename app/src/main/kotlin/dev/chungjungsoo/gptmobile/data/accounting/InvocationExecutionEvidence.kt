package dev.chungjungsoo.gptmobile.data.accounting

import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Read only this invocation's retained transport receipt. Admission and token reservations cannot prove sending. */
internal object InvocationExecutionEvidence {
    private fun evidence(record: ModelInvocation): JsonObject? = record.usageEvidenceJson?.takeIf { it.length <= 2_000_000 }
        ?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }

    fun receipt(record: ModelInvocation): JsonObject? = (evidence(record)?.get("provider_receipt") as? JsonObject)?.takeIf {
        it["schema"] == JsonPrimitive("gptmobile.provider-receipt.v1") && it["invocationId"] == JsonPrimitive(record.id)
    }

    fun gateway(record: ModelInvocation): dev.chungjungsoo.gptmobile.data.network.gateway.GatewayExecution? {
        val value = evidence(record) ?: return null
        if (value["invocation_id"] != JsonPrimitive(record.id)) return null
        val sample = value["gateway_execution"] as? JsonObject ?: return null
        return dev.chungjungsoo.gptmobile.data.network.gateway.GatewayExecution.parse(sample.toString())
    }

    fun destination(record: ModelInvocation) = (evidence(record)?.get("prepared_route") as? JsonObject)?.get("destination")

    fun participation(record: ModelInvocation, runId: String, profileUid: String, model: String): JsonObject? {
        if (record.parentRunId != runId || record.profileUid != profileUid || record.model != model || record.kind != "github-final-explanation" || record.status != "COMPLETED") return null
        val proof = receipt(record) ?: return null
        val retained = evidence(record) ?: return null
        val route = retained["prepared_route"] as? JsonObject ?: return null
        val gateway = gateway(record)
        val reported = (proof["reportedModelId"] as? JsonPrimitive)?.contentOrNull
        if (gateway != null && reported != null && reported != gateway.model) return null
        if ((retained["gateway_receipt_expected"] == JsonPrimitive(true) || gateway != null) && gateway?.confirms(model) != true) return null
        if (route["schema"] != JsonPrimitive("provider.prepared-route.v1") ||
            route["profile_digest"] != JsonPrimitive(researchHash(profileUid)) ||
            route["requested_model_digest"] != JsonPrimitive(researchHash(model)) ||
            (route["route_digest"] as? JsonPrimitive)?.contentOrNull?.matches(Regex("[a-f0-9]{64}")) != true ||
            route["model_selection"] !in setOf(JsonPrimitive("GATEWAY_DEFAULT"), JsonPrimitive("EXPLICIT")) ||
            route["purpose"] != JsonPrimitive("github-final-explanation")
        ) {
            return null
        }
        if (proof["upstreamInferenceDispatched"] != JsonPrimitive(true) || proof["generationCompleted"] != JsonPrimitive(true) || (proof["visibleBytes"] as? JsonPrimitive)?.longOrNull?.let { it > 0 } != true) return null
        return buildJsonObject {
            put("schema", "github.selected-ai-participation.v1")
            put("invocation_id", record.id)
            put("owner_run_id", runId)
            put("same_profile_verified", true)
            gateway?.let {
                put("gateway_id", it.gatewayId)
                put("gateway_execution_id", it.executionId)
                put("gateway_provider", it.provider)
                put("gateway_local_backend", it.localBackend)
                put("gateway_local_only", it.confirmsLocal(model))
            }
            put("inference_observed", true)
            put("generation_completed", true)
            put("profile_digest", route.getValue("profile_digest"))
            put("route_digest", route.getValue("route_digest"))
            put("requested_model_digest", route.getValue("requested_model_digest"))
            put("model_selection", route.getValue("model_selection"))
            proof["reportedModelId"]?.let { put("reported_model_id", it) }
            proof["runtime"]?.let { put("reported_runtime", it) }
        }
    }

    fun presentation(record: ModelInvocation): List<Pair<String, String>> {
        val evidence = evidence(record)
        val proof = receipt(record)
        val route = evidence?.get("prepared_route") as? JsonObject
        fun value(source: JsonObject?, key: String): String? = (source?.get(key) as? JsonPrimitive)?.contentOrNull
        fun state(key: String) = when (proof?.get(key)) {
            JsonPrimitive(true) -> "Observed"
            JsonPrimitive(false) -> "Not dispatched"
            else -> "Not observed"
        }
        return buildList {
            add("Requested model" to record.model.ifBlank { if (record.provider in setOf("LLAMA", "OLLAMA")) "Gateway default (runtime unresolved until observed)" else "Unspecified" })
            add("Profile" to (record.profileUid ?: "Not retained"))
            add("Purpose" to record.kind)
            gateway(record)?.let { sample ->
                add("Gateway installation" to sample.gatewayId)
                add("Gateway request" to sample.executionId.orEmpty())
                add("Gateway inference" to "${sample.provider} · ${sample.state}")
                add("Gateway model" to (sample.model ?: "Unconfirmed"))
                add("Local model verification" to if (sample.confirmsLocal(record.model)) "Verified by Gateway" else "Unverified")
                sample.promptTps?.let { add("Prompt tokens/s" to it.toString()) }
                sample.generationTps?.let { add("Generated tokens/s" to it.toString()) }
            }
            value(route, "route_digest")?.let { add("Prepared route digest" to it) }
            add("Inference dispatch" to state("upstreamInferenceDispatched"))
            add("HTTP dispatch" to state("httpRequestDispatched"))
            add("Remote acceptance" to (value(proof, "remoteAcceptance") ?: "UNKNOWN"))
            add(
                "Model generation" to when (proof?.get("generationCompleted")) {
                    JsonPrimitive(true) -> "Completed (delivery is separate)"
                    JsonPrimitive(false) -> "Not completed"
                    else -> "Not observed"
                }
            )
            add("Reported model" to (value(proof, "reportedModelId") ?: "Unresolved"))
            add("Reported runtime" to (value(proof, "runtime") ?: "Unresolved"))
            value(proof, "serverRequestId")?.let { add("Server request" to it) }
            value(proof, "failurePhase")?.let { add("Failed stage" to it) }
            value(proof, "reasonCode")?.let { add("Cause" to it) }
            val capability = evidence?.get("gateway_capability_failure") as? JsonObject
            value(capability, "gateway_capability_wait_scope")?.let { add("Capability wait scope" to it) }
            value(capability, "gateway_capability_wait_ineligible")?.let { add("Capability wait prerequisite" to it) }
            val cooldown = capability?.get("gateway_capability_cooldown") as? JsonObject
            if (cooldown != null) {
                add("Cooldown source" to "${value(cooldown, "scope")} · probe ${value(cooldown, "probe_id")} · ${value(cooldown, "probe_purpose")}")
                add("Cooldown profile digest" to (value(cooldown, "source_profile_digest") ?: "Unknown"))
                add("Requested profile digest" to (value(cooldown, "requested_profile_digest") ?: "Unknown"))
                add("Cooldown observation" to "network epoch ${value(cooldown, "network_epoch")} · age ${value(cooldown, "age_ms")} ms · remaining ${value(cooldown, "remaining_ms")} ms")
            }
        }
    }
}
