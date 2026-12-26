package dev.chungjungsoo.gptmobile.data.agent.tool

import io.modelcontextprotocol.kotlin.sdk.types.ElicitRequest
import io.modelcontextprotocol.kotlin.sdk.types.ElicitResult
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

data class McpInputRequest(val id: String, val server: String, val message: String, val schema: JsonObject, val response: CompletableDeferred<ElicitResult>, val runId: String? = null, val expiresAtMillis: Long = System.currentTimeMillis() + 40_000, val deadlineNanos: Long = System.nanoTime() + 40_000_000_000)

/** No URL elicitation, secrets, automatic answers or persisted form values. */
@Singleton
class McpInteractions @Inject constructor() {
    val pending = MutableStateFlow<List<McpInputRequest>>(emptyList())
    fun request(server: String, request: ElicitRequest, runId: String? = null): ElicitResult {
        val schema = runCatching { Json.encodeToJsonElement(request.requestedSchema).jsonObject }.getOrNull()
            ?: return ElicitResult(ElicitResult.Action.Decline)
        val properties = schema["properties"] as? JsonObject ?: return ElicitResult(ElicitResult.Action.Decline)
        if (properties.values.any { it !is JsonObject || !supportedFormField(it) }) return ElicitResult(ElicitResult.Action.Decline)
        if (properties.size > 16 || properties.keys.any { Regex("password|secret|token|credential|credit.card", RegexOption.IGNORE_CASE).containsMatchIn(it) }) return ElicitResult(ElicitResult.Action.Decline)
        val entry = McpInputRequest(UUID.randomUUID().toString(), server, request.message.take(2000), schema, CompletableDeferred(), runId)
        return runBlocking(Dispatchers.IO) {
            pending.update { it + entry }
            try {
                withTimeoutOrNull(40_000) { entry.response.await() } ?: ElicitResult(ElicitResult.Action.Cancel)
            } finally {
                pending.update { items -> items.filterNot { it.id == entry.id } }
            }
        }
    }
    fun respond(id: String, values: JsonObject?): Boolean {
        val entry = pending.value.firstOrNull { it.id == id } ?: return false
        if (System.nanoTime() >= entry.deadlineNanos) {
            entry.response.complete(ElicitResult(ElicitResult.Action.Cancel))
            return false
        }
        return when {
            values == null -> entry.response.complete(ElicitResult(ElicitResult.Action.Decline))
            values.toString().length <= 8000 && schemaError(entry.schema, values) == null ->
                entry.response.complete(ElicitResult(ElicitResult.Action.Accept, content = values))
            else -> false
        }
    }
}

internal fun supportedFormField(field: JsonObject): Boolean =
    (field["type"] as? JsonPrimitive)?.content in setOf("string", "number", "integer", "boolean") &&
        field.keys.all { it in setOf("type", "title", "description", "default", "enum", "enumNames", "minLength", "maxLength", "minimum", "maximum") }

/** Input admission, elicitation and returned outputs share one bounded local schema dialect. */
internal fun schemaError(schema: JsonObject, value: JsonElement, depth: Int = 0): String? =
    dev.chungjungsoo.gptmobile.data.agent.ToolContractValidation.errors(value, schema, depth = depth).firstOrNull()
