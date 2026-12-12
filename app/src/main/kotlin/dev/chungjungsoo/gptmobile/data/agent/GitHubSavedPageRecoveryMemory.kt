package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Historical ordering hints only. Current native issuance, delivery and authority still decide execution. */
class GitHubSavedPageRecoveryMemory internal constructor(
    private val environment: Environment,
    initial: JsonObject? = null,
    private val now: () -> Long = System::currentTimeMillis,
    private val persist: suspend (JsonObject) -> Unit = {}
) {
    internal data class Environment(val route: String, val authority: String, val appSource: String, val apiVersion: String) {
        fun valid() = digestPattern.matches(route) && digestPattern.matches(authority) && appSource.matches(Regex("[a-f0-9]{40}")) && apiVersion.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}"))
        fun fields() = buildJsonObject {
            put("provider_route_sha256", route)
            put("authorization_sha256", authority)
            put("app_source_sha", appSource)
            put("api_version", apiVersion)
        }
    }

    internal data class Attempt(val key: JsonObject, val witness: JsonObject)
    private val records = rows(initial).associateByTo(linkedMapOf()) { it.text("case_id") }
    private var dirty = false

    internal fun key(tool: AgentToolDefinition, unit: String, originalCapacity: Int, originalBytes: Int, total: Int): JsonObject? {
        if (!environment.valid() || originalCapacity <= 0 || originalBytes <= 0 || total <= 0) return null
        val shape = buildJsonObject {
            put("unit", unit)
            put("original_capacity", originalCapacity)
            put("body_kib_bucket", (originalBytes.toLong() + 1023) / 1024)
            put("source_size_bucket", Integer.highestOneBit(total))
        }
        return buildJsonObject {
            put("schema", KEY_SCHEMA)
            environment.fields().forEach { (name, value) -> put(name, value) }
            put("tool", tool.name)
            put("tool_schema_sha256", hash(tool.inputSchema.toString()))
            put("source_shape_sha256", hash(shape.toString()))
            put("failure_class", "MODEL_TOOL_REPLAY_BUDGET")
        }
    }

    internal fun attempt(key: JsonObject, call: ProviderEvent.ToolCall, source: String, scope: String, parentBody: String, cursor: String, bytes: Int): Attempt? {
        if (!compatible(key) || listOf(source, scope, parentBody).any { !digestPattern.matches(it) } || bytes !in 1..8192) return null
        return Attempt(
            key,
            buildJsonObject {
                put("source_sha256", source)
                put("scope_sha256", scope)
                put("parent_body_sha256", parentBody)
                put("call_sha256", hash("${call.callId}|${call.name}|${call.arguments}"))
                put("cursor_sha256", hash("github.saved-view.cursor.v1\u0000$cursor"))
                put("page_bytes", bytes)
            }
        )
    }

    /** Called only for a newly completed, native-witnessed attempt; restored projections cannot create lessons. */
    internal fun captured(attempt: Attempt, bodyDigest: String?, failure: String?) {
        if (!compatible(attempt.key) || failure != null && failure !in FAILURES || failure == null && bodyDigest?.let(digestPattern::matches) != true) return
        val time = now().takeIf { it > 0 && it <= Long.MAX_VALUE - MAXIMUM_AGE_MILLIS } ?: return
        val id = hash(attempt.key.toString() + "|" + attempt.witness)
        if (id in records) return // Replaying the same completion cannot renew its age or count.
        records[id] = buildJsonObject {
            put("case_id", id)
            put("key", attempt.key)
            put("witness", attempt.witness)
            put("observed_at_ms", time)
            put("expires_at_ms", time + MAXIMUM_AGE_MILLIS)
            put("outcome", if (failure == null) "CAPTURED" else "FAILED")
            bodyDigest?.let { put("body_sha256", it) }
            failure?.let { put("failure_code", it) }
        }
        trim()
        dirty = true
    }

    /** A successful local read is not a successful remedy until that exact body reaches the provider. */
    internal fun delivered(call: ProviderEvent.ToolCall, source: String, scope: String, cursor: String, digest: String) {
        val callDigest = hash("${call.callId}|${call.name}|${call.arguments}")
        val cursorDigest = hash("github.saved-view.cursor.v1\u0000$cursor")
        records.toMap().forEach { (id, record) ->
            val key = record["key"] as? JsonObject ?: return@forEach
            val witness = record["witness"] as? JsonObject ?: return@forEach
            if (record.text("outcome") != "CAPTURED" ||
                !active(record) ||
                !compatible(key) ||
                witness.text("call_sha256") != callDigest ||
                witness.text("source_sha256") != source ||
                witness.text("scope_sha256") != scope ||
                witness.text("cursor_sha256") != cursorDigest ||
                record.text("body_sha256") != digest
            ) {
                return@forEach
            }
            records[id] = JsonObject(record + mapOf("outcome" to JsonPrimitive("DELIVERED"), "delivered_at_ms" to JsonPrimitive(now())))
            dirty = true
        }
    }

    /** Only the fully framed, undispatched private reading admission can report this failure. */
    internal fun deliveryRefused(call: ProviderEvent.ToolCall, digest: String, allowance: Int) {
        if (allowance <= 0) return
        val callDigest = hash("${call.callId}|${call.name}|${call.arguments}")
        records.toMap().forEach { (id, record) ->
            val key = record["key"] as? JsonObject ?: return@forEach
            val witness = record["witness"] as? JsonObject ?: return@forEach
            if (record.text("outcome") == "CAPTURED" && active(record) && compatible(key) && witness.text("call_sha256") == callDigest && record.text("body_sha256") == digest) {
                records[id] = JsonObject(record + mapOf("outcome" to JsonPrimitive("FAILED"), "failure_code" to JsonPrimitive("MODEL_TOOL_REPLAY_BUDGET"), "refused_allowance_tokens" to JsonPrimitive(allowance)))
                dirty = true
            }
        }
    }

    /** Reorder only caller-validated current choices. No cursor, permission or additional attempt comes from memory. */
    internal fun preferred(key: JsonObject?, capacities: List<Int>): List<Int> {
        if (key == null || !compatible(key)) return capacities
        val eligible = records.values.filter { it["key"] == key && active(it) }
        fun rank(bytes: Int): Int {
            val matching = eligible.filter { (it["witness"] as? JsonObject)?.number("page_bytes") == bytes.toLong() }
            val success = matching.filter { it.text("outcome") == "DELIVERED" }.maxOfOrNull { it.number("observed_at_ms") ?: 0 } ?: 0
            // Expiry/eviction needs exact source restoration, not another capacity. Its failure remains recorded.
            val failed = matching.filter { it.text("outcome") == "FAILED" && it.text("failure_code") != "SAVED_VIEW_UNAVAILABLE" }.maxOfOrNull { it.number("observed_at_ms") ?: 0 } ?: 0
            return when {
                success > 0 && success >= failed -> 0
                failed > 0 -> 2
                else -> 1
            }
        }
        return capacities.sortedBy(::rank)
    }

    internal fun snapshot(): JsonObject = buildJsonObject {
        put("schema", SCHEMA)
        put("kind", "recovery_playbooks")
        put("cases", JsonArray(records.values.toList()))
        put("captured_count", records.values.count { it.text("outcome") == "CAPTURED" })
        put("delivered_count", records.values.count { it.text("outcome") == "DELIVERED" })
        put("failed_count", records.values.count { it.text("outcome") == "FAILED" })
        put("scope", "HISTORICAL_ORDERING_ONLY; no execution, delivery or current-task evidence")
    }

    internal suspend fun flush() {
        if (!dirty) return
        persist(snapshot())
        dirty = false
    }

    private fun compatible(key: JsonObject): Boolean = environment.valid() &&
        key.text("schema") == KEY_SCHEMA &&
        environment.fields().all { (name, value) -> key[name] == value } &&
        listOf("tool_schema_sha256", "source_shape_sha256").all { digestPattern.matches(key.text(it)) } &&
        key.text("failure_class") == "MODEL_TOOL_REPLAY_BUDGET"

    private fun active(row: JsonObject): Boolean {
        val observed = row.number("observed_at_ms") ?: return false
        val expires = row.number("expires_at_ms") ?: return false
        val time = now()
        val delivered = row.number("delivered_at_ms")
        return observed > 0 &&
            observed <= time &&
            time < expires &&
            expires - observed in 1..MAXIMUM_AGE_MILLIS &&
            (row.text("outcome") != "DELIVERED" || delivered != null && delivered in observed..time && delivered < expires)
    }

    private fun trim() {
        while (records.size > MAXIMUM_CASES) records.remove(records.minBy { it.value.number("observed_at_ms") ?: 0 }.key)
    }

    internal companion object {
        const val MAXIMUM_CASES = 128
        const val MAXIMUM_AGE_MILLIS = 7 * 24 * 60 * 60 * 1000L
        private const val SCHEMA = "github.saved-page-recovery-memory.v1"
        private const val KEY_SCHEMA = "github.saved-page-recovery-key.v1"
        private val FAILURES = setOf("SAVED_VIEW_PAGE_CAPACITY", "SAVED_VIEW_UNAVAILABLE", "MODEL_TOOL_REPLAY_BUDGET")
        private val digestPattern = Regex("[a-f0-9]{64}")
        private fun hash(value: String) = GitHubEvidenceBook.digest(value)
        private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.orEmpty()
        private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull

        private fun rows(snapshot: JsonObject?): List<JsonObject> {
            if (snapshot?.text("schema") != SCHEMA || snapshot.toString().length > 256 * 1024) return emptyList()
            val rows = snapshot["cases"] as? JsonArray ?: return emptyList()
            if (rows.size > MAXIMUM_CASES) return emptyList()
            return rows.filterIsInstance<JsonObject>().filter { row ->
                val key = row["key"] as? JsonObject
                val witness = row["witness"] as? JsonObject
                val observed = row.number("observed_at_ms")
                val expires = row.number("expires_at_ms")
                key != null &&
                    witness != null &&
                    key.text("schema") == KEY_SCHEMA &&
                    row.text("case_id") == hash(key.toString() + "|" + witness) &&
                    observed != null &&
                    observed > 0 &&
                    expires != null &&
                    expires > observed &&
                    expires - observed <= MAXIMUM_AGE_MILLIS &&
                    listOf("source_sha256", "scope_sha256", "parent_body_sha256", "call_sha256", "cursor_sha256").all { digestPattern.matches(witness.text(it)) } &&
                    (witness["page_bytes"] as? JsonPrimitive)?.intOrNull?.let { it in 1..8192 } == true &&
                    when (row.text("outcome")) {
                        "CAPTURED" -> digestPattern.matches(row.text("body_sha256")) && "failure_code" !in row
                        "DELIVERED" -> digestPattern.matches(row.text("body_sha256")) && "failure_code" !in row && (row.number("delivered_at_ms") ?: 0) in observed until expires
                        "FAILED" -> row.text("failure_code") in FAILURES
                        else -> false
                    }
            }.groupBy { it.text("case_id") }.values.mapNotNull { it.singleOrNull() }
        }

        /** Storage merges exact observations and their delivery upgrade without losing another writer's cases. */
        fun merge(retained: JsonObject?, update: JsonObject): JsonObject {
            val all = rows(retained).associateByTo(linkedMapOf()) { it.text("case_id") }
            for (row in rows(update)) {
                val previous = all[row.text("case_id")]
                if (previous == null ||
                    previous == row ||
                    previous.text("outcome") == "CAPTURED" &&
                    row.text("outcome") in setOf("DELIVERED", "FAILED") &&
                    JsonObject(previous - "outcome") == JsonObject(row - "outcome" - "delivered_at_ms" - "failure_code" - "refused_allowance_tokens")
                ) {
                    all[row.text("case_id")] = row
                }
            }
            val merged = all.values.sortedByDescending { it.number("observed_at_ms") ?: 0 }.take(MAXIMUM_CASES)
            return buildJsonObject {
                put("schema", SCHEMA)
                put("kind", "recovery_playbooks")
                put("cases", JsonArray(merged))
                put("captured_count", merged.count { it.text("outcome") == "CAPTURED" })
                put("delivered_count", merged.count { it.text("outcome") == "DELIVERED" })
                put("failed_count", merged.count { it.text("outcome") == "FAILED" })
            }
        }
    }
}
