package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook
import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** A saved pointer is meaningful only within its native source, scope and operation. */
internal object GitHubSavedEvidence {
    enum class Kind { CI_RUN, CI_JOBS, CI_LOG, SOURCE, INVENTORY, OBSERVATION }
    data class Page(val kind: Kind, val arguments: JsonObject, val source: String, val scope: String, val body: JsonObject, val range: GitHubSavedPageRange) {
        val identity: String get() = "$scope|$source|${kind.name}"
    }

    fun kind(operation: String, action: String): Kind = when {
        operation == "github_ci" && action in setOf("logs", "failure") -> Kind.CI_LOG
        operation == "github_ci" && action in setOf("jobs", "job") -> Kind.CI_JOBS
        operation == "github_ci" && action in setOf("run", "runs") -> Kind.CI_RUN
        operation == "github_read" -> Kind.SOURCE
        action in setOf("checks", "status", "workflows", "tree", "branches") -> Kind.INVENTORY
        else -> Kind.OBSERVATION
    }

    fun page(call: ProviderEvent.ToolCall, result: AgentToolResult): Page? {
        val cursor = GitHubSavedReadProgress.cursor(call.arguments) ?: return null
        if (result.callId != call.callId || result.isError || result.errorCode != null || result.dispatched) return null
        val receipt = result.executionReceipt ?: return null
        val body = GitHubReplayRecovery.envelope(result.content) ?: return null
        val family = call.name.githubOperationFamily()
        val source = receipt.text("saved_view_source_sha256").takeIf(ToolResultDeliveryProof::valid) ?: return null
        val scope = receipt.text("saved_view_scope_hash").takeIf(ToolResultDeliveryProof::valid) ?: return null
        val action = receipt.text("saved_view_source_action")
        val args = receipt["saved_view_source_arguments"] as? JsonObject ?: return null
        val range = GitHubSavedPageRange.fromPage(body) ?: return null
        if (receipt["saved_view_cursor_issued"] != JsonPrimitive(true) ||
            receipt["saved_view_expired"] != JsonPrimitive(false) ||
            receipt["saved_view_owner_operation"] != JsonPrimitive(family) ||
            receipt["saved_view_cursor_hash"] != JsonPrimitive(GitHubEvidenceBook.digest("github.saved-view.cursor.v1\u0000${cursor.value}")) ||
            receipt["saved_view_body_sha256"] != JsonPrimitive(GitHubEvidenceBook.digest(body.toString())) ||
            receipt["saved_view_body_bytes"] != JsonPrimitive(ReplayUtf8.byteCount(body.toString()).toInt()) ||
            body["operation"] != JsonPrimitive(family) ||
            args.text("action") != action ||
            receipt.text("saved_view_evidence_kind") != kind(family, action).name ||
            range.start != cursor.offset ||
            GitHubSavedPageRange.fromReceipt(receipt)?.let { it != range } == true ||
            receipt["requires_reconciliation"] == JsonPrimitive(true)
        ) {
            return null
        }
        return Page(kind(family, action), args, source, scope, body, range)
    }

    /** Restore complete values from exact native fragments; gaps and conflicting text never become evidence. */
    class Reconstruction {
        private class TextParts(val total: Int) {
            val characters = CharArray(total)
            val present = java.util.BitSet(total)
            var count = 0

            fun add(offset: Int, value: String): Boolean {
                for (index in value.indices) {
                    val position = offset + index
                    if (present[position] && characters[position] != value[index]) return false
                    if (!present[position]) {
                        characters[position] = value[index]
                        present.set(position)
                        count++
                    }
                }
                return true
            }
        }
        private class Source(val arguments: JsonObject) {
            val values = linkedMapOf<String, JsonElement>()
            val parts = linkedMapOf<String, TextParts>()
            var characters = 0
            var rejected = false
        }
        private val sources = linkedMapOf<String, Source>()
        private var retainedCharacters = 0
        private var retainedPointers = 0

        fun observe(page: Page): JsonObject? {
            val fragments = page.body["fragments"] as? JsonArray ?: return page.body
            if (page.identity !in sources && sources.size >= 64) return null
            val source = sources.getOrPut(page.identity) { Source(page.arguments) }
            if (source.rejected || source.arguments != page.arguments) return null
            val values = source.values
            fun reject(): Boolean {
                source.rejected = true
                return false
            }
            fun reserve(pointer: String, characters: Int): Boolean {
                if (pointer in values || pointer in source.parts) return true
                val cost = pointer.length + characters
                if (values.size + source.parts.size >= 1024 ||
                    retainedPointers >= 8192 ||
                    source.characters.toLong() + cost > 256 * 1024 ||
                    retainedCharacters.toLong() + cost > 1024 * 1024
                ) {
                    return false
                }
                source.characters += cost
                retainedCharacters += cost
                retainedPointers++
                return true
            }
            fun compatiblePointer(pointer: String): Boolean = (values.keys + source.parts.keys).none {
                it != pointer && (it.startsWith("$pointer/") || pointer.startsWith("$it/"))
            }
            var nodes = 0
            fun store(pointer: String, value: JsonElement, depth: Int): Boolean {
                if (++nodes > 2048 || depth > 16 || pointer.length > 1024) return true
                // A native fragment may contain a whole small object or array.
                // Flatten its leaves so later pages share exactly the same pointer space.
                if (value is JsonObject && value.isNotEmpty()) {
                    return value.all { (key, child) -> store(pointer + "/" + key.replace("~", "~0").replace("/", "~1"), child, depth + 1) }
                }
                if (value is JsonArray && value.isNotEmpty()) {
                    return value.take(1024).withIndex().all { (index, child) -> store("$pointer/$index", child, depth + 1) }
                }
                val old = values[pointer]
                if (old != null) return old == value || reject()
                val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (pointer in source.parts) {
                    val parts = source.parts.getValue(pointer)
                    if (text == null || text.length != parts.total || !parts.add(0, text)) return reject()
                    source.parts.remove(pointer)
                } else {
                    val size = text?.length ?: value.toString().length
                    if (size > 64 * 1024 || !reserve(pointer, size)) return true
                }
                if (!compatiblePointer(pointer)) return reject()
                values[pointer] = value
                return true
            }
            for (row in fragments.asSequence().filterIsInstance<JsonObject>().flatMap(dev.chungjungsoo.gptmobile.data.agent.tool.GitHubSavedFragments::records).take(512)) {
                val pointer = row.text("pointer")
                if (row["kind"] != null ||
                    row["pointer"] !is JsonPrimitive ||
                    pointer.isNotEmpty() &&
                    !pointer.startsWith('/') ||
                    pointer.length > 1024 ||
                    Regex("~(?![01])").containsMatchIn(pointer)
                ) {
                    continue
                }
                val depth = if (pointer.isEmpty()) 0 else pointer.count { it == '/' }
                if (depth > 16) continue
                val value = row["value"] ?: continue
                if (row["offset"] != null || row["total_characters"] != null) {
                    val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
                    val offset = (row["offset"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: continue
                    val total = (row["total_characters"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: continue
                    if (total !in 0..64 * 1024 || offset < 0 || offset.toLong() + text.length > total || !compatiblePointer(pointer)) continue
                    val old = values[pointer]
                    if (old != null) {
                        val complete = (old as? JsonPrimitive)?.takeIf { it.isString }?.content
                        if (complete == null || complete.length != total || !complete.regionMatches(offset, text, 0, text.length)) {
                            reject()
                            return null
                        }
                        continue
                    }
                    if (!reserve(pointer, total)) continue
                    val parts = source.parts.getOrPut(pointer) { TextParts(total) }
                    if (parts.total != total || !parts.add(offset, text)) {
                        reject()
                        return null
                    }
                    if (parts.count == total) {
                        source.parts.remove(pointer)
                        values[pointer] = JsonPrimitive(String(parts.characters))
                    }
                } else if (!store(pointer, value, depth)) {
                    return null
                }
            }
            var assembledNodes = 0
            fun assemble(entries: List<Pair<List<String>, JsonElement>>, depth: Int): JsonElement {
                if (depth > 16 || ++assembledNodes > 8192) return JsonNull
                entries.firstOrNull { it.first.isEmpty() }?.let { return it.second }
                val groups = entries.filter { it.first.isNotEmpty() }.groupBy { it.first.first() }
                if (groups.isEmpty()) return JsonObject(emptyMap())
                val indexes = groups.keys.map { it.toIntOrNull() }
                return if (indexes.all { it != null && it in 0..1023 } && groups.keys.all { it == it.toIntOrNull().toString() }) {
                    val last = requireNotNull(indexes.filterNotNull().maxOrNull())
                    // Sparse pointers must not amplify a few retained leaves into
                    // unbounded arrays while reconstructing an incomplete page.
                    if (assembledNodes + last + 1 > 8192) return JsonNull
                    assembledNodes += last + 1 - groups.size
                    JsonArray((0..last).map { index -> groups[index.toString()]?.let { assemble(it.map { row -> row.first.drop(1) to row.second }, depth + 1) } ?: JsonNull })
                } else {
                    JsonObject(groups.mapValues { (_, rows) -> assemble(rows.map { it.first.drop(1) to it.second }, depth + 1) })
                }
            }
            return assemble(values.map { (pointer, value) -> (if (pointer.isEmpty()) emptyList() else pointer.drop(1).split('/').map { it.replace("~1", "/").replace("~0", "~") }) to value }, 0) as? JsonObject
        }
    }

    fun diagnostic(page: Page): JsonObject = buildJsonObject {
        put("evidence_kind", page.kind.name)
        put("source_sha256", page.source)
        put("scope_sha256", page.scope)
        put("range", page.range.receipt())
        put("coverage_scope", "CAPTURED_NATIVE_PAGE")
    }

    val readReasons = setOf("FIRST_READ", "ISSUED_UNREAD_RANGE", "ADVANCED_DELIVERED_RANGE", "ALREADY_DELIVERED_RANGE", "EXPLICIT_REREAD", "FAILED_DELIVERY", "CHANGED_REPRESENTATION")

    fun decision(call: ProviderEvent.ToolCall, result: AgentToolResult): JsonObject? {
        val page = page(call, result) ?: return null
        val reason = call.localReadReason?.takeIf(readReasons::contains) ?: when {
            call.callId.startsWith("saved-result-consume-restore-") -> "FAILED_DELIVERY"
            call.callId.startsWith("saved-result-consume-resize-") -> "CHANGED_REPRESENTATION"
            call.callId.startsWith("saved-result-consume-") -> "ISSUED_UNREAD_RANGE"
            else -> "FIRST_READ"
        }
        return JsonObject(diagnostic(page) + ("read_reason" to JsonPrimitive(reason)))
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
