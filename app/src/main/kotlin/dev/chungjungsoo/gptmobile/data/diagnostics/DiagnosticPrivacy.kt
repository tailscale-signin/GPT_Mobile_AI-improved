package dev.chungjungsoo.gptmobile.data.diagnostics

import dev.chungjungsoo.gptmobile.data.security.DiagnosticRedactor
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// These run before enqueueing to protect privacy even if the process stops.
// Compile once: logging from text input or frame callbacks must not rebuild patterns.
private val sensitivePayload = Regex("""(?i)(?:\\?["'](?:[a-z_]+_)?(?:query|prompt|arguments|result|document|content|text|thoughts|thinking|reasoning_content|reasoning_text|budget_?message|error_body)\\?["']\s*:|\b(?:[a-z_]+_)?(?:query|prompt|arguments|result|document|content|text|thoughts|thinking|reasoning_content|reasoning_text|budget_?message|error_body)\s*=)""")
private val privateJsonKey = Regex("(?:^|_)(?:query|prompt|arguments|result|document|content|text|thoughts|thinking|reasoningcontent|reasoningtext|budget_?message|error_body)$")
private val secretJsonKey = Regex("^(?:authorization|proxy_authorization|cookie|set_cookie|x_api_key|x_goog_api_key|x_subscription_token|mcp_session_id|anthropic_organization_id|anthropic_workspace_id|openai_organization|openai_project|x_organization_id|x_workspace_id|api_?key|access_?token|refresh_?token|password|client_?secret)$")
private val queryString = Regex("""(https?://[^\s?"']+)\?[^\s"']+""")
private val privatePath = Regex("""(?:/data/|/storage/|/sdcard/|/home/)[^\s,;]+""")
private val privateAddress = Regex("""\b(?:10\.(?:\d{1,3}\.){2}\d{1,3}|192\.168\.\d{1,3}\.\d{1,3}|172\.(?:1[6-9]|2\d|3[01])\.\d{1,3}\.\d{1,3}|100\.(?:6[4-9]|[7-9]\d|1[01]\d|12[0-7])\.\d{1,3}\.\d{1,3})\b""")
private val quotedSecret = Regex("""(?i)("(?:authorization|proxy-authorization|cookie|set-cookie|x-api-key|x-goog-api-key|x-subscription-token|mcp-session-id|anthropic-organization-id|anthropic-workspace-id|openai-organization|openai-project|x-organization-id|x-workspace-id|api_?key|access_?token|refresh_?token|password|client_?secret)"\s*:\s*)"(?:\\.|[^"\\])*"""")
private val privateHeader = Regex("(?i)(?<![A-Za-z0-9_-])(authorization|proxy-authorization|cookie|set-cookie|x-api-key|x-goog-api-key|x-subscription-token|mcp-session-id|anthropic-organization-id|anthropic-workspace-id|openai-organization|openai-project|x-organization-id|x-workspace-id)\\s*[:=]\\s*[^\\r\\n]+")
private val authorizationValue = Regex("(?i)(bearer|basic)\\s+[a-z0-9._~+/=-]+")
private val secretValue = Regex("(?i)([\\\"]?(?:api_?key|access_?token|refresh_?token|password|client_?secret)[\\\"]?\\s*[:=]\\s*[\\\"]?)[^\\\"\\s,}]+")
private val tokenValue = Regex("\\b(?:ghs_[A-Za-z0-9._-]{36,}|(?:sk-|hf_|ghp_|github_pat_)[A-Za-z0-9_-]{8,})")
private val chatCollection = Regex("""(?i)(?<!\S)[VDIWEF]/chats\b|\bchats\s*[:=]""")
private val privateDataClass = Regex("""\b(ChatRoomV2|MessageV2|PlatformV2)\(""")

/** Redact values in complete JSON trees so safe execution receipts keep their structure. */
internal fun redactDiagnosticPayload(message: String): String = redactAdmittedDiagnosticSource(message, credentials = false)

private const val OVERSIZED_DIAGNOSTIC_SOURCE = "[oversized diagnostic message omitted]"

private fun redactAdmittedDiagnosticSource(message: String, credentials: Boolean): String = DiagnosticProcessingBudget.optional { allowance ->
    when {
        allowance.constrained -> DiagnosticProcessingBudget.OMITTED
        message.length > DiagnosticProcessingBudget.MAXIMUM_INPUT_CHARACTERS -> OVERSIZED_DIAGNOSTIC_SOURCE
        !allowance.text(message) -> DiagnosticProcessingBudget.OMITTED
        else -> redactDiagnosticSegments(message, credentials, allowance)
    }
} ?: DiagnosticProcessingBudget.OMITTED

private fun redactDiagnosticSegments(message: String, credentials: Boolean, allowance: DiagnosticProcessingBudget.Allowance): String {
    val sink = DiagnosticTextSink()
    var offset = 0
    // Redact a complete payload before splitting it into persisted physical lines.
    // A multiline JSON string/object or unstructured prompt has one privacy boundary.
    while (offset < message.length) {
        val start = message.indexOfAny(charArrayOf('{', '['), offset)
        val prefixEnd = if (start < 0) message.length else start
        val prefix = message.substring(offset, prefixEnd)
        if (!sink.append(redactDiagnosticText(prefix, credentials))) return DiagnosticProcessingBudget.OMITTED
        // An unstructured payload has no trustworthy end boundary.
        if (start < 0 || sensitivePayload.containsMatchIn(prefix) || credentials && (chatCollection.containsMatchIn(prefix) || privateDataClass.containsMatchIn(prefix))) break
        val end = diagnosticJsonEnd(message, start)
        val value = end?.let { parseDiagnosticJson(message.substring(start, it)) }
        if (value == null) {
            if (prefix.trimEnd().endsWith("executionReceipt=")) {
                // An older/oversized receipt may already be an incomplete prefix.
                // Preserve a parseable metadata object without guessing its missing outcome.
                if (!sink.append(unavailableDiagnosticReceipt(message.substring(start)).toString())) return DiagnosticProcessingBudget.OMITTED
                break
            }
            if (!sink.append(redactDiagnosticText(message.substring(start), credentials))) return DiagnosticProcessingBudget.OMITTED
            break
        }
        if (!writeDiagnosticTree(value, credentials, allowance, sink, 0)) return DiagnosticProcessingBudget.OMITTED
        offset = requireNotNull(end)
    }
    return sink.finish() ?: DiagnosticProcessingBudget.OMITTED
}

/** Reject complex trees before the JSON parser allocates containers. Fatal failures propagate. */
internal fun parseDiagnosticJson(value: String): JsonElement? {
    if (value.length > DiagnosticProcessingBudget.MAXIMUM_INPUT_CHARACTERS || diagnosticUtf8Length(value, DiagnosticProcessingBudget.MAXIMUM_INPUT_BYTES) < 0) return null
    var start = 0
    var end = value.length
    while (start < end && value[start].isWhitespace()) start++
    while (end > start && value[end - 1].isWhitespace()) end--
    if (start == end) return null
    if ((value[start] == '{' || value[start] == '[') && diagnosticJsonEnd(value, start) != end) return null
    return try {
        Json.parseToJsonElement(value)
    } catch (_: IllegalArgumentException) {
        null
    }
}

/** Bound scanning before parsing, including malformed or deeply nested logcat payloads. */
internal fun diagnosticJsonEnd(line: String, start: Int): Int? {
    var depth = 0
    var quoted = false
    var escaped = false
    var nodes = 0
    for (index in start until minOf(line.length, start + 16 * 1024)) {
        val character = line[index]
        if (quoted) {
            if (escaped) {
                escaped = false
            } else if (character == '\\') {
                escaped = true
            } else if (character == '"') {
                quoted = false
            }
        } else {
            when (character) {
                '"' -> quoted = true
                '{', '[' -> if (++depth > DiagnosticProcessingBudget.MAXIMUM_DEPTH || ++nodes > DiagnosticProcessingBudget.MAXIMUM_NODES) return null
                ',', ':' -> if (++nodes > DiagnosticProcessingBudget.MAXIMUM_NODES) return null
                '}', ']' -> if (--depth == 0) return index + 1
            }
        }
    }
    return null
}

/** Identify the rejected bound without retaining parser messages or untrusted source fragments. */
internal fun diagnosticJsonRejection(value: String): DiagnosticProcessingBudget.Reason {
    if (value.length > DiagnosticProcessingBudget.MAXIMUM_INPUT_CHARACTERS) return DiagnosticProcessingBudget.Reason.INPUT_CHARACTERS
    if (diagnosticUtf8Length(value, DiagnosticProcessingBudget.MAXIMUM_INPUT_BYTES) < 0) return DiagnosticProcessingBudget.Reason.INPUT_BYTES
    var depth = 0
    var nodes = 0
    var quoted = false
    var escaped = false
    for (character in value) {
        if (quoted) {
            if (escaped) {
                escaped = false
            } else if (character == '\\') {
                escaped = true
            } else if (character == '"') {
                quoted = false
            }
        } else {
            when (character) {
                '"' -> quoted = true
                '{', '[' -> {
                    if (++depth > DiagnosticProcessingBudget.MAXIMUM_DEPTH) return DiagnosticProcessingBudget.Reason.DEPTH_LIMIT
                    if (++nodes > DiagnosticProcessingBudget.MAXIMUM_NODES) return DiagnosticProcessingBudget.Reason.NODE_LIMIT
                }
                ',', ':' -> if (++nodes > DiagnosticProcessingBudget.MAXIMUM_NODES) return DiagnosticProcessingBudget.Reason.NODE_LIMIT
                '}', ']' -> if (--depth < 0) return DiagnosticProcessingBudget.Reason.JSON_INVALID
            }
        }
    }
    return if (depth != 0 || quoted) DiagnosticProcessingBudget.Reason.JSON_INCOMPLETE else DiagnosticProcessingBudget.Reason.JSON_INVALID
}

private fun writeDiagnosticTree(value: JsonElement, credentials: Boolean, allowance: DiagnosticProcessingBudget.Allowance, sink: DiagnosticTextSink, depth: Int): Boolean {
    if (!allowance.node(depth)) return false
    return when (value) {
        is JsonObject -> {
            if (!sink.append("{")) return false
            var first = true
            for ((key, child) in value) {
                if (!allowance.text(key)) return false
                if (!first && !sink.append(",")) return false
                first = false
                if (!sink.quoted(key) || !sink.append(":")) return false
                val normalized = key.lowercase(Locale.ROOT).replace('-', '_')
                val written = when {
                    privateJsonKey.containsMatchIn(normalized) && !safeDiagnosticPayloadMetadata(normalized, child) -> sink.quoted("[private payload redacted]")
                    credentials && secretJsonKey.matches(normalized) && !diagnosticSemanticAuthorization(value, key, child) -> sink.quoted("[redacted]")
                    else -> writeDiagnosticTree(child, credentials, allowance, sink, depth + 1)
                }
                if (!written) return false
            }
            sink.append("}")
        }
        is JsonArray -> {
            if (!sink.append("[")) return false
            for (index in value.indices) {
                if (index > 0 && !sink.append(",")) return false
                if (!writeDiagnosticTree(value[index], credentials, allowance, sink, depth + 1)) return false
            }
            sink.append("]")
        }
        is JsonPrimitive -> {
            if (!allowance.text(value.content)) return false
            val safe = if (value.isString) JsonPrimitive(redactDiagnosticText(value.content, credentials)) else diagnosticJsonValue(value) as JsonPrimitive
            if (safe.isString) sink.quoted(safe.content) else sink.append(safe.content)
        }
    }
}

/** Serialize only while every node and escaped output fragment fits the current allowance. */
internal fun diagnosticTreeForStorage(value: JsonElement, maximumCharacters: Int, maximumBytes: Int): String? = DiagnosticProcessingBudget.optional { allowance ->
    if (allowance.constrained) {
        allowance.reject(DiagnosticProcessingBudget.Reason.PRESSURE_CONSTRAINED)
        return@optional null
    }
    val sink = DiagnosticTextSink(maximumCharacters, maximumBytes)
    if (writeDiagnosticTree(value, credentials = true, allowance, sink, 0)) sink.finish() else null
}

private fun redactDiagnosticText(message: String, credentials: Boolean): String {
    val start = sensitivePayload.find(message)?.range?.first
    var safe = if (start == null) message else message.take(start) + "[private payload redacted]"
    if (credentials) {
        chatCollection.find(safe)?.let { match ->
            // Logcat repeats the tag on every physical line; middle fragments do
            // not have a data-class header and stay private after file rotation.
            safe = safe.take(match.range.first) + "D/chats: [redacted chat collection]"
        }
        privateDataClass.find(safe)?.let { match ->
            // Free-form values may contain nested parentheses and newlines, so
            // a data-class dump has no trustworthy closing delimiter.
            safe = safe.take(match.range.first) + "${match.groupValues[1]}([redacted])"
        }
        // Remove long installation tokens before the first bounded output pass.
        // Otherwise even a short, safe receipt around a token is lost.
        if (safe.length > DiagnosticProcessingBudget.MAXIMUM_OUTPUT_CHARACTERS) {
            safe = boundedDiagnosticReplace(safe, tokenValue, "[redacted]")
        }
    }
    val payloadSafe = boundedDiagnosticReplace(safe, queryString, "$1?[redacted]")
    return if (credentials) redactDiagnosticCredentials(payloadSafe) else payloadSafe
}

internal fun diagnosticMessageForStorage(message: String, tag: String? = null): String {
    var reason = DiagnosticProcessingBudget.Reason.SERIALIZATION_UNAVAILABLE
    val safe = DiagnosticProcessingBudget.admission.observed({ rejected, _ -> reason = rejected }) { allowance ->
        if (allowance.constrained) {
            allowance.reject(DiagnosticProcessingBudget.Reason.PRESSURE_CONSTRAINED)
            null
        } else {
            admittedDiagnosticMessageForStorage(message, tag).takeUnless { it == DiagnosticProcessingBudget.OMITTED }
        }
    }
    return safe ?: diagnosticOmissionMarker(reason, message.length)
}

internal fun diagnosticOmissionMarker(reason: DiagnosticProcessingBudget.Reason, originalLength: Int): String =
    "${DiagnosticProcessingBudget.OMITTED} · diagnosticOmissionReason=${reason.name} · originalLength=$originalLength"

private fun admittedDiagnosticMessageForStorage(message: String, tag: String?): String {
    if (tag.equals("chats", ignoreCase = true)) return "[redacted chat collection]"
    // A newline cannot prove that a multiline secret or JSON value ended. Only a
    // closed, typed first metadata line may survive an oversized source; never raw text.
    val source = if (message.length <= DiagnosticProcessingBudget.MAXIMUM_INPUT_CHARACTERS) {
        message
    } else {
        oversizedDiagnosticSource(message)
    }
    val safe = redactLogMessage(source)
    if (source !== message || safe.length > 7800 || safe == DiagnosticProcessingBudget.OMITTED && message.length > 7800) {
        val retained = safe.take(7800)
        return "$retained · truncatedAtSource=true · originalLength=${message.length} · retainedLength=${retained.length}"
    }
    return safe
}

internal fun redactLogMessage(message: String): String = redactAdmittedDiagnosticSource(message, credentials = true)

private fun oversizedDiagnosticSource(message: String): String {
    // Inspect at most 128 UTF-16 units before any substring allocation. Refuse JSON,
    // credentials and unstructured/multiline payloads even when a newline is present.
    var end = 0
    while (end < minOf(message.length, 128) && message[end] != '\n') end++
    if (end == 0 || end >= minOf(message.length, 128)) return OVERSIZED_DIAGNOSTIC_SOURCE
    val line = message.substring(0, end).removeSuffix("\r")
    val separator = line.indexOf('=')
    if (separator <= 0) return OVERSIZED_DIAGNOSTIC_SOURCE
    val key = line.substring(0, separator)
    val value = line.substring(separator + 1)
    val scalar = when (key) {
        "durationMs", "elapsedMs", "retryAfterMs" -> value.toLongOrNull()?.takeIf { it in 0..600_000 }?.toString()
        "attempt", "retry_attempt" -> value.toLongOrNull()?.takeIf { it in 0..10_000 }?.toString()
        "httpStatus", "http_status" -> value.toLongOrNull()?.takeIf { it in 100..599 }?.toString()
        "dispatched", "retryable", "terminationRequested", "workerExitConfirmed" -> value.toBooleanStrictOrNull()?.toString()
        else -> null
    } ?: return OVERSIZED_DIAGNOSTIC_SOURCE
    return "$key=$scalar\n$OVERSIZED_DIAGNOSTIC_SOURCE"
}

private fun redactDiagnosticCredentials(message: String): String {
    var text = DiagnosticRedactor.redact(message)
    text = boundedDiagnosticReplace(text, privatePath, "[private-path]")
    text = boundedDiagnosticReplace(text, privateAddress, "[private-address]")
    // Match complete quoted keys as well as raw headers; keep JSON siblings and
    // escaping valid so safe provider records remain structurally exportable.
    text = boundedDiagnosticReplace(text, quotedSecret, "$1\"[redacted]\"")
    text = boundedDiagnosticReplace(text, privateHeader, "$1: [redacted]")
    text = boundedDiagnosticReplace(text, authorizationValue, "$1 [redacted]")
    text = boundedDiagnosticReplace(text, secretValue, "$1[redacted]")
    text = boundedDiagnosticReplace(text, tokenValue, "[redacted]")
    return text
}
