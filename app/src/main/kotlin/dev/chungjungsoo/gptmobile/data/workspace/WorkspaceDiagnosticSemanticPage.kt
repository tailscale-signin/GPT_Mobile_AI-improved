package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticRecordChunks
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Semantic pages of an already authorized, fully redacted value. Never an execution or restore format. */
internal object WorkspaceDiagnosticSemanticPage {
    const val FORMAT = "SEMANTIC_V1"
    private const val MAXIMUM_PAGE_BYTES = 16 * 1024
    private const val MAXIMUM_VALUE_BYTES = 2048
    private const val MAXIMUM_ROWS = 32

    fun resolve(value: JsonElement, sourceSha256: String, pointer: String, offset: Int, expectedValueSha256: String?): JsonObject? {
        if (offset < 0 || offset > 0 && expectedValueSha256 == null) return null
        val valueSha256 = DiagnosticRecordChunks.largePayloadDigest(value, 0) ?: return null
        if (expectedValueSha256 != null && expectedValueSha256 != valueSha256) return null
        fun segment(key: String) = key.replace("~", "~0").replace("/", "~1")
        fun rows(node: JsonElement, path: String, depth: Int = 0): Sequence<JsonObject> = sequence {
            val encoded = node.toString()
            if (encoded.encodeToByteArray().size <= MAXIMUM_VALUE_BYTES) {
                yield(
                    buildJsonObject {
                        put("pointer", path)
                        put("state", "EXACT_VALUE")
                        put("value", node)
                    }
                )
            } else if (depth < 32 && node is JsonObject) {
                // Preserve container identity even when all children are continued on later pages.
                yield(
                    buildJsonObject {
                        put("pointer", path)
                        put("state", "OBJECT")
                        put("count", node.size)
                    }
                )
                for ((key, child) in node) yieldAll(rows(child, "$path/${segment(key)}", depth + 1))
            } else if (depth < 32 && node is JsonArray) {
                yield(
                    buildJsonObject {
                        put("pointer", path)
                        put("state", "ARRAY")
                        put("count", node.size)
                    }
                )
                for ((index, child) in node.withIndex()) yieldAll(rows(child, "$path/$index", depth + 1))
            } else {
                yield(
                    buildJsonObject {
                        put("pointer", path)
                        put("state", "EXACT_VALUE_REQUIRES_TEXT_CONTINUATION")
                        put("value_sha256", DiagnosticRecordChunks.sha256(encoded))
                        put("bytes", encoded.encodeToByteArray().size)
                        put("resolver", "WORKSPACE_DIAGNOSTIC_CONTINUATION_V1")
                        put("original_source_pointer", pointer)
                    }
                )
            }
        }
        val selected = mutableListOf<JsonObject>()
        var bytes = 1024
        var index = 0
        var more = false
        for (candidate in rows(value, pointer)) {
            if (index++ < offset) continue
            val row = if (candidate.toString().encodeToByteArray().size > MAXIMUM_PAGE_BYTES - 1024) {
                buildJsonObject {
                    put("state", "EXACT_PATH_REQUIRES_TEXT_CONTINUATION")
                    put("pointer_sha256", DiagnosticRecordChunks.sha256(candidate.getValue("pointer").toString()))
                    put("original_source_pointer", pointer)
                    put("resolver", "WORKSPACE_DIAGNOSTIC_CONTINUATION_V1")
                }
            } else {
                candidate
            }
            val size = row.toString().encodeToByteArray().size
            if (selected.size == MAXIMUM_ROWS || bytes + size > MAXIMUM_PAGE_BYTES) {
                more = true
                break
            }
            selected += row
            bytes += size
        }
        if (offset > 0 && selected.isEmpty()) return null
        val next = offset + selected.size
        val page = JsonArray(selected)
        return buildJsonObject {
            put("schema", "gptmobile.protected-semantic-page.v1")
            put("parent_source_sha256", sourceSha256)
            put("source_pointer", pointer)
            put("value_sha256", valueSha256)
            put("value_sha256_scope", "COMPLETE_AUTHORIZED_VALUE_AFTER_CREDENTIAL_POLICY")
            put("offset", offset)
            put("next_offset", next)
            put("complete", !more)
            put("page_sha256", DiagnosticRecordChunks.sha256(page.toString()))
            put("rows", page)
            put("execution_authority", false)
            if (more) {
                put(
                    "continuation",
                    buildJsonObject {
                        put("parent_source_sha256", sourceSha256)
                        put("expected_value_sha256", valueSha256)
                        put("source_pointer", pointer)
                        put("offset", next)
                        put("cursor_sha256", DiagnosticRecordChunks.sha256("$sourceSha256\u0000$pointer\u0000$valueSha256\u0000$next"))
                        put("authorization", "REVALIDATE_SAME_CONVERSATION_AND_SOURCE_ON_EVERY_PAGE")
                    }
                )
            }
        }
    }
}
