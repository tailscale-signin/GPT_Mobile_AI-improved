package dev.chungjungsoo.gptmobile.data.security

import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticProcessingBudget
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticTextSink
import dev.chungjungsoo.gptmobile.data.diagnostics.boundedDiagnosticReplace
import java.net.URI
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Query values belong in the vault, not in connection rows or diagnostic output. */
object EndpointSecrets {
    private const val MARKER = "__vault__"
    fun reference(uid: String) = "endpoint_$uid"
    fun protectedReference(connection: ToolConnection): String? =
        reference(connection.connectionUid).takeIf { connection.endpointUrl?.contains(MARKER) == true }
    fun masked(url: String): String = runCatching {
        val uri = URI(url)
        if (uri.rawQuery == null) return url
        url.substringBefore('?') + "?" + uri.rawQuery.split('&').joinToString("&") { it.substringBefore('=') + "=" + MARKER }
    }.getOrDefault("[invalid endpoint]")

    suspend fun resolve(connection: ToolConnection, vault: SecretVault): String {
        val visible = connection.endpointUrl.orEmpty()
        val reference = protectedReference(connection) ?: return visible
        val bytes = vault.read(reference) ?: error("Re-enter the saved endpoint credentials.")
        return try {
            bytes.decodeToString().also { require(masked(it) == visible) { "Saved endpoint does not match this connection." } }
        } finally {
            bytes.fill(0)
        }
    }

    suspend fun protect(connection: ToolConnection, vault: SecretVault): ToolConnection {
        val endpoint = connection.endpointUrl ?: return connection
        if (endpoint.contains(MARKER)) {
            return connection
        }
        val uri = URI(endpoint)
        require(uri.userInfo == null) { "Use the credential field instead of credentials in the URL authority." }
        if (uri.rawQuery == null) return connection
        val bytes = endpoint.encodeToByteArray()
        try {
            vault.put(reference(connection.connectionUid), bytes)
            val verified = vault.read(reference(connection.connectionUid)) ?: error("Endpoint credential storage failed.")
            try {
                check(verified.contentEquals(bytes)) { "Endpoint credential verification failed." }
            } finally {
                verified.fill(0)
            }
        } finally {
            bytes.fill(0)
        }
        return connection.copy(endpointUrl = masked(endpoint))
    }
}

object DiagnosticRedactor {
    private val queryValue = Regex("([?&][^=\\s&#]+)=([^&#\\s]+)")
    private val userInfo = Regex("(https?://)[^/\\s@]+@", RegexOption.IGNORE_CASE)
    private val sensitiveKey = Regex("password|secret|token|authorization|cookie|api.?key|credential", RegexOption.IGNORE_CASE)
    fun arguments(value: JsonObject): String = DiagnosticProcessingBudget.optional { allowance ->
        if (allowance.constrained) return@optional DiagnosticProcessingBudget.OMITTED
        val sink = DiagnosticTextSink(8000)
        fun clean(element: JsonElement, depth: Int = 0): Boolean {
            if (!allowance.node(depth)) return false
            if (depth > 8) return sink.quoted("[nested content omitted]")
            return when (element) {
                is JsonObject -> {
                    if (element.size > 64 || !sink.append("{")) return false
                    var first = true
                    for ((key, child) in element) {
                        if (!allowance.text(key)) return false
                        if (!first && !sink.append(",")) return false
                        first = false
                        if (!sink.quoted(key) || !sink.append(":")) return false
                        if (!(if (sensitiveKey.containsMatchIn(key)) sink.quoted("[redacted]") else clean(child, depth + 1))) return false
                    }
                    sink.append("}")
                }
                is JsonArray -> {
                    if (element.size > 64 || !sink.append("[")) return false
                    for (index in element.indices) {
                        if (index > 0 && !sink.append(",")) return false
                        if (!clean(element[index], depth + 1)) return false
                    }
                    sink.append("]")
                }
                is JsonPrimitive -> {
                    if (!allowance.text(element.content)) return false
                    if (element.isString) {
                        val safe = redact(element.content)
                        sink.quoted(if (safe.length > 2000) DiagnosticProcessingBudget.OMITTED else safe)
                    } else {
                        sink.append(element.toString())
                    }
                }
            }
        }
        if (clean(value)) sink.finish() ?: DiagnosticProcessingBudget.OMITTED else DiagnosticProcessingBudget.OMITTED
    } ?: DiagnosticProcessingBudget.OMITTED

    fun redact(text: String): String = DiagnosticProcessingBudget.optional { allowance ->
        when {
            allowance.constrained -> DiagnosticProcessingBudget.OMITTED
            text.length > DiagnosticProcessingBudget.MAXIMUM_INPUT_CHARACTERS -> "[oversized diagnostic message omitted]"
            !allowance.text(text) -> DiagnosticProcessingBudget.OMITTED
            else -> boundedDiagnosticReplace(boundedDiagnosticReplace(text, queryValue, "$1=[redacted]"), userInfo, "$1[redacted]@")
        }
    } ?: DiagnosticProcessingBudget.OMITTED
}
