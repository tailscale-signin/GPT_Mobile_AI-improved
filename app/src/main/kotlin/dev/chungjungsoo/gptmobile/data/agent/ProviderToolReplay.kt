package dev.chungjungsoo.gptmobile.data.agent

import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Protected replay data, never a model-supplied execution instruction. */
@Serializable
data class ProviderToolInvocation(val name: String, val arguments: JsonObject) {
    fun fingerprint(callId: String): String = MessageDigest.getInstance("SHA-256")
        .digest("$callId:$name:$arguments".toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

/** Capture at the runner boundary before changing execution names or arguments. */
internal fun ProviderEvent.ToolCall.captureProviderInvocation(): ProviderEvent.ToolCall {
    val original = providerInvocation()
    if (originalInvocation != null) return this
    // A legacy hash can identify the still-intact provider arguments. Save that
    // verified envelope before routing changes their execution representation.
    return copy(originalInvocationFingerprint = originalInvocationFingerprint ?: original.fingerprint(callId), originalInvocation = original)
}

/** A hash alone cannot reconstruct a legacy call changed by routing. Never guess its envelope. */
internal fun ProviderEvent.ToolCall.providerInvocation(): ProviderToolInvocation {
    val original = originalInvocation ?: ProviderToolInvocation(name, arguments)
    check(originalInvocationFingerprint == null && originalInvocation == null || original.fingerprint(callId) == originalInvocationFingerprint) {
        "CLIENT_TOOL_RESULT_IDENTITY_MISMATCH: The original provider call is unavailable or changed. Restore its verified gateway handoff before returning the saved result; no operation was replayed."
    }
    return original
}

/** Only provider adapters stamp decoded arguments. Synthetic planner calls share the tool-call type. */
@Serializable
data class ProviderWireEvidence(val binding: String, val schemaHash: String?, val format: String = "NATIVE_JSON", val exactSchemaHash: String? = null) {
    internal fun matches(call: ProviderEvent.ToolCall): Boolean {
        val original = call.originalInvocation ?: return false
        if (original.fingerprint(call.callId) != call.originalInvocationFingerprint) return false
        if (exactSchemaHash != null && !exactSchemaHash.matches(Regex("[a-f0-9]{64}"))) return false
        return format in formats && binding == bind(call.callId, original.name, requireNotNull(call.originalInvocationFingerprint), schemaHash, format, exactSchemaHash)
    }

    internal companion object {
        private val formats = setOf("NATIVE_JSON", "PROMPT_JSON", "TAGGED_TEXT")

        fun capture(call: ProviderEvent.ToolCall, schema: JsonObject?, format: String = "NATIVE_JSON"): ProviderEvent.ToolCall {
            require(format in formats)
            val original = call.captureProviderInvocation()
            val hash = schema?.let(ToolContractFingerprint::schema)
            val exact = schema?.let(ToolContractFingerprint::exact)
            return original.copy(wireEvidence = ProviderWireEvidence(bind(call.callId, call.name, requireNotNull(original.originalInvocationFingerprint), hash, format, exact), hash, format, exact))
        }

        private fun bind(callId: String, name: String, invocation: String, schema: String?, format: String, exact: String?): String {
            val fields = if (exact == null) {
                listOf("provider-wire.v1", callId, name, invocation, schema.orEmpty(), format)
            } else {
                listOf("provider-wire.v2", callId, name, invocation, schema.orEmpty(), format, exact)
            }
            val identity = JsonArray(fields.map(::JsonPrimitive))
            return MessageDigest.getInstance("SHA-256").digest(identity.toString().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        }
    }
}

/** Actual post-adapter wire evidence, never reconstructed from a runner schema or synthetic call. */
internal fun ProviderEvent.ToolCall.contractWireIdentity(): JsonObject? {
    val evidence = wireEvidence?.takeIf { it.matches(this) } ?: return null
    val original = originalInvocation ?: return null
    return buildJsonObject {
        put("provider_wire_binding", evidence.binding)
        put("provider_tool_name", original.name)
        put("provider_wire_format", evidence.format)
        put("provider_arguments_sha256", ToolContractFingerprint.exact(original.arguments))
        evidence.schemaHash?.let { put("provider_schema_semantic_sha256", it) }
        evidence.exactSchemaHash?.let { put("advertised_schema_sha256", it) }
    }
}
