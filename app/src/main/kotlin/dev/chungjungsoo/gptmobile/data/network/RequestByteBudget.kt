package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.context.PromptBudgetReceipt
import dev.chungjungsoo.gptmobile.data.context.PromptBudgets
import dev.chungjungsoo.gptmobile.data.context.RequestAdmission
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Counts only. A response body's Content-Length is never a request capacity. */
internal object RequestByteBudget {
    const val CODE = "REQUEST_BYTES_EXCEEDED"
    const val FEATURE = "REQUEST_BYTE_BUDGET_V1"
    val counts = setOf("request_serialized_bytes", "request_tool_schema_bytes", "request_evidence_bytes", "provider_request_byte_limit")
    val fields = counts + setOf("provider_request_limit_source", "payload_replan_allowed")

    fun fields(budget: PromptBudgetReceipt, limit: Long? = null): JsonObject = buildJsonObject {
        budget.serializedRequestBytes?.let { put("request_serialized_bytes", it) }
        put("request_tool_schema_bytes", budget.components.filter { it.name == "tool_schemas" }.sumOf { it.serializedBytes })
        put("request_evidence_bytes", budget.components.filter { it.name == "tool_results" }.sumOf { it.serializedBytes })
        limit?.let { put("provider_request_byte_limit", it) }
        put("provider_request_limit_source", if (limit == null) "UNREPORTED" else "RESPONSE_HEADER")
    }

    fun responseLimit(header: (String) -> String?): Long? = listOf("X-Gateway-Max-Request-Bytes", "X-Max-Request-Bytes")
        .mapNotNull { name -> header(name)?.trim()?.takeIf { it.matches(Regex("[1-9][0-9]{0,9}")) }?.toLongOrNull()?.takeIf { it <= Int.MAX_VALUE } }
        .minOrNull()

    /** Scope never leaves this invocation; changed credentials, model or authority invalidate the observation. */
    fun scope(config: ProviderRequestConfig, model: String): String = researchHash(
        listOf(config.apiUrl, config.profileUid.orEmpty(), model, config.permissionRevision, config.token.orEmpty()).joinToString("\u0000")
    )

    /** Reduce only replayable tool evidence, retaining the accepted request and exact tool-result pairs. */
    fun replayTarget(details: JsonObject?, replayTokens: Long, admittedLimit: Int): Int? = componentTarget(details, "request_evidence_bytes", minOf(replayTokens, admittedLimit.toLong()))

    fun schemaTarget(details: JsonObject?, currentSchemaTokens: Long): Int? =
        componentTarget(details, "request_tool_schema_bytes", currentSchemaTokens)

    data class JointTarget(val replayTokens: Int, val schemaTokens: Int)

    /** Share a measured byte deficit when removing either component alone could never fit the request. */
    fun jointTarget(details: JsonObject, replay: Long, schemas: Long): JointTarget? {
        if (details["payload_replan_allowed"] != JsonPrimitive(true) || replay !in 2..Int.MAX_VALUE.toLong() || schemas !in 2..Int.MAX_VALUE.toLong()) return null
        fun count(key: String) = (details[key] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it in 1..Int.MAX_VALUE }
        val bytes = count("request_serialized_bytes") ?: return null
        val limit = count("provider_request_byte_limit") ?: return null
        val evidence = count("request_evidence_bytes") ?: return null
        val tools = count("request_tool_schema_bytes") ?: return null
        val adjustable = evidence + tools
        val reduction = bytes - limit + (limit / 50).coerceIn(1, 1024)
        if (adjustable > bytes || reduction < maxOf(evidence, tools) || reduction >= adjustable) return null
        val remaining = adjustable - reduction
        val replayTarget = replay * remaining / adjustable
        val schemaTarget = schemas * remaining / adjustable
        if (replayTarget !in 1 until replay || schemaTarget !in 1 until schemas) return null
        return JointTarget(replayTarget.toInt(), schemaTarget.toInt())
    }

    private fun componentTarget(details: JsonObject?, component: String, current: Long): Int? {
        if (current !in 2..Int.MAX_VALUE.toLong()) return null
        if (details?.get("payload_replan_allowed")?.let { (it as? JsonPrimitive)?.booleanOrNull } != true) return null
        fun count(key: String) = (details[key] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it in 0..Int.MAX_VALUE }
        val bytes = count("request_serialized_bytes")?.takeIf { it > 0 } ?: return null
        val componentBytes = count(component)?.takeIf { it in 1..bytes } ?: return null
        val ceiling = count("provider_request_byte_limit")
        val reduction = if (ceiling != null) {
            val headroom = (ceiling / 50).coerceIn(1, 1024)
            (bytes - ceiling + headroom).coerceAtLeast(headroom)
        } else {
            (componentBytes / 2).coerceAtLeast(1)
        }
        if (reduction >= componentBytes) return null
        return (current * (componentBytes - reduction) / componentBytes).takeIf { it in 1 until current }?.toInt()
    }
}

internal class RequestByteLimitException(val budget: PromptBudgetReceipt, val limit: Long?) :
    IllegalStateException(
        "${RequestByteBudget.CODE}: The serialized request exceeds the byte limit observed for this exact route. " +
            "Compact retained tool evidence or reduce attachments before continuing; this attempt was not sent."
    )

/** One agent run owns both observed route limits and one-use replanning evidence. */
internal class RequestByteBudgetScope : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RequestByteBudgetScope>
    private val limits = mutableMapOf<String, Long>()
    private val rejectedSizes = mutableMapOf<String, Long>()

    // A 413 without a size header is evidence about this attempt only. Keep it
    // separate from provider-declared capacity and never carry it to another run.
    @Synchronized fun requireSmaller(scope: String, bytes: Long) {
        if (bytes > 0) rejectedSizes[scope] = minOf(bytes, rejectedSizes[scope] ?: bytes)
    }

    @Synchronized fun rejectedSize(scope: String): Long? = rejectedSizes[scope]

    private var rejection: Map<String, kotlinx.serialization.json.JsonElement>? = null

    @Synchronized fun limit(scope: String): Long? = limits[scope]

    @Synchronized fun observe(scope: String, limit: Long) {
        require(limit in 1..Int.MAX_VALUE)
        limits[scope] = minOf(limits[scope] ?: limit, limit)
    }

    @Synchronized fun clearReplan() {
        rejection = null
    }

    @Synchronized fun rejected(fields: JsonObject) {
        rejection = fields.filterKeys { it in RequestByteBudget.fields }
    }

    @Synchronized fun consumeReplan(fields: JsonObject?): Boolean {
        val expected = rejection ?: return false
        rejection = null
        return fields != null &&
            fields.filterKeys { it in RequestByteBudget.fields } == expected &&
            fields["payload_replan_allowed"] == JsonPrimitive(true)
    }
}

internal suspend fun requireRequestByteBudget(budget: PromptBudgetReceipt, config: ProviderRequestConfig, model: String) {
    val scope = currentCoroutineContext()[RequestByteBudgetScope] ?: return
    scope.clearReplan()
    val route = RequestByteBudget.scope(config, model)
    val bytes = budget.serializedRequestBytes ?: return
    val limit = scope.limit(route)
    if (limit != null && bytes > limit) {
        scope.rejected(JsonObject(RequestByteBudget.fields(budget, limit) + ("payload_replan_allowed" to JsonPrimitive(true))))
        throw RequestByteLimitException(budget, limit)
    }
    val rejected = scope.rejectedSize(route) ?: return
    if (bytes >= rejected) {
        scope.rejected(JsonObject(RequestByteBudget.fields(budget) + ("payload_replan_allowed" to JsonPrimitive(true))))
        throw RequestByteLimitException(budget, null)
    }
}

/** Only an actual HTTP 413 boundary may mint this bounded replanning observation. */
internal suspend fun requestPayloadRejection(
    status: Int,
    payload: String,
    config: ProviderRequestConfig,
    model: String,
    partialOutput: Boolean,
    header: (String) -> String?
): JsonObject {
    if (status != 413) return JsonObject(emptyMap())
    val budget = PromptBudgets.capture(payload, RequestAdmission.estimate(payload), null, null, "rejected-wire-envelope")
    val limit = RequestByteBudget.responseLimit(header)
    val knownRejected = !partialOutput &&
        !config.requireGatewayConversation &&
        config.gatewayConversationId == null &&
        config.gatewayConversationKey == null &&
        header("X-Gateway-Job-ID").isNullOrBlank()
    val scope = currentCoroutineContext()[RequestByteBudgetScope]
    if (knownRejected && scope != null) {
        val route = RequestByteBudget.scope(config, model)
        if (limit != null) scope.observe(route, limit)
        budget.serializedRequestBytes?.let { scope.requireSmaller(route, it) }
    }
    val result = JsonObject(
        RequestByteBudget.fields(budget, limit) + buildJsonObject {
            put("http_status", status)
            put("payload_replan_allowed", knownRejected)
            put("recovery_action", "REPLAN_REQUEST_BUDGET")
            put("request_replay_allowed", false)
        }
    )
    if (knownRejected) scope?.rejected(result)
    return result
}
