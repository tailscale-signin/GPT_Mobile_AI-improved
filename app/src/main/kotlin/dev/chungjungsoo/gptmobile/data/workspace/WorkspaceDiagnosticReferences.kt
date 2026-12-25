package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticRecordChunks
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** All links survive independently of the small display projection; source text stays protected. */
internal data class WorkspaceDiagnosticReferences(val criteria: List<JsonObject>, val continuations: List<JsonObject>, val sourceComplete: Boolean = true) {
    fun completeFor(rows: List<JsonObject>): Boolean = sourceComplete &&
        criteria.size == rows.size &&
        rows.zip(criteria).all { (row, links) ->
            row["id_sha256"] == links["id_sha256"] &&
                row["state"] == links["state"] &&
                row["evidence_receipt_count"] == links["receipt_count"] &&
                links["availability"] in setOf(JsonPrimitive("INLINE_VERIFIED_REFERENCES"), JsonPrimitive("AUTHENTICATED_SOURCE_CONTINUATION")) &&
                row["evidence_receipt_digests"]?.let { hash(it.toString()) } == (links["receipt_prefix_sha256"] as? JsonPrimitive)?.contentOrNull &&
                (row["pending_dependency_count"] == null || row["pending_dependency_count"] == links["dependency_count"] && row["pending_dependency_hashes"]?.let { hash(it.toString()) } == (links["dependency_prefix_sha256"] as? JsonPrimitive)?.contentOrNull)
        }

    fun records(): Sequence<Pair<String, JsonObject>> = sequence {
        criteria.forEach { row ->
            val receipts = (row["receipt_digests"] as? JsonArray).orEmpty()
            val dependencies = (row["dependency_digests"] as? JsonArray).orEmpty()
            val manifest = JsonObject(row - "receipt_digests" - "dependency_digests")
            yield("protected_criterion_references" to manifest)
            listOf("RECEIPT" to receipts, "DEPENDENCY" to dependencies).forEach { (type, values) ->
                values.chunked(32).forEachIndexed { index, page ->
                    yield(
                        "protected_criterion_reference_page" to buildJsonObject {
                            put("id_sha256", row.getValue("id_sha256"))
                            put("source_pointer", row.getValue("source_pointer"))
                            put("reference_type", type)
                            put("offset", index * 32)
                            put("total", values.size)
                            put("digests", JsonArray(page))
                            put("page_sha256", hash(JsonArray(page).toString()))
                        }
                    )
                }
            }
        }
        continuations.forEach { yield("protected_continuation_reference" to it) }
        if (!sourceComplete) yield("protected_continuation_reference" to rootContinuation())
    }

    companion object {
        const val MAXIMUM_CHARACTERS = 256 * 1024
        const val MAXIMUM_ROWS = WorkspaceDiagnosticCriteria.MAXIMUM_PAGES * 64
        private val recoveryFields = setOf("test_checklist", "execution_ledger", "output_checkpoint", "next_action_decision", "next_action", "inventory_progress", "pagination")
        fun isRecoveryField(name: String): Boolean = name in recoveryFields ||
            name.matches(Regex("[a-z_]{1,80}")) &&
            ("recovery" in name || "continuation" in name || "cursor" in name)

        fun rootContinuation(): JsonObject = buildJsonObject {
            put("source_pointer", "")
            put("source_projection", "DIAGNOSTIC_INDEX_AND_RECOVERY_ROOTS_V1")
            put("resolver", "WORKSPACE_DIAGNOSTIC_CONTINUATION_V1")
            put("page_format", WorkspaceDiagnosticSemanticPage.FORMAT)
            put("availability", "AUTHENTICATED_SOURCE_CONTINUATION")
            put("scope", "Complete diagnostic index and permitted recovery roots. History, exchanges, drafts and unrelated source fields are excluded. Every page requires the same source digest, current authorization and unchanged credential-redacted representation.")
        }

        fun from(source: JsonObject): WorkspaceDiagnosticReferences {
            val builder = Builder()
            val ledger = source["acceptance_ledger"] as? JsonObject
            for (kind in listOf("requirements", "capabilities")) {
                (ledger?.get(kind) as? JsonArray).orEmpty().forEachIndexed { index, row ->
                    builder.criterion(row as? JsonObject ?: JsonObject(emptyMap()), kind, index)
                }
            }
            source.keys.filter(::isRecoveryField).forEach(builder::continuation)
            return builder.build()
        }

        /** Resolve only a pointer observed in this exact authenticated source, never a nearby revision. */
        fun resolve(source: JsonObject, sourceSha256: String, reference: JsonObject): JsonElement? {
            if (reference["parent_source_sha256"] != JsonPrimitive(sourceSha256) || DiagnosticRecordChunks.largePayloadDigest(source, 0) != sourceSha256) return null
            val fields = reference["fields"] as? JsonObject ?: return null
            val pointer = (fields["source_pointer"] as? JsonPrimitive)?.contentOrNull ?: return null
            if (pointer.isEmpty()) return if (fields["source_projection"] == JsonPrimitive("DIAGNOSTIC_INDEX_AND_RECOVERY_ROOTS_V1")) rootProjection(source) else null
            val parts = pointer.removePrefix("/").split('/')
            val permitted = if (parts.size == 1) {
                isRecoveryField(parts[0])
            } else {
                parts.size == 3 && parts[0] == "acceptance_ledger" && parts[1] in setOf("requirements", "capabilities") && parts[2].toIntOrNull()?.let { it >= 0 } == true
            }
            if (!pointer.startsWith('/') || !permitted) return null
            var value: JsonElement = source
            for (part in parts) {
                value = when (val parent = value) {
                    is JsonObject -> parent[part] ?: return null
                    is JsonArray -> parent.getOrNull(part.toIntOrNull() ?: return null) ?: return null
                    else -> return null
                }
            }
            if (parts.size == 3) {
                val row = value as? JsonObject ?: return null
                val id = (row["id"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                if (fields["id_sha256"] != JsonPrimitive(hash(id))) return null
            }
            return value
        }

        private fun rootProjection(source: JsonObject): JsonObject = buildJsonObject {
            (source["acceptance_ledger"] as? JsonObject)?.let { ledger ->
                put(
                    "acceptance_ledger",
                    buildJsonObject {
                        for (kind in listOf("requirements", "capabilities")) {
                            (ledger[kind] as? JsonArray)?.let { rows ->
                                put(
                                    kind,
                                    JsonArray(
                                        rows.map { value ->
                                            val row = value as? JsonObject ?: return@map JsonObject(emptyMap())
                                            JsonObject(row.filterKeys { it in setOf("id", "kind", "state", "required", "receipt_ids", "pending_dependencies", "readiness") })
                                        }
                                    )
                                )
                            }
                        }
                    }
                )
            }
            source.keys.filter(::isRecoveryField).sorted().forEach { put(it, source.getValue(it)) }
        }

        /** A continuation response is bounded, digest-linked and never an execution grant. */
        fun resolvePage(source: JsonObject, sourceSha256: String, reference: JsonObject, offset: Int = 0, expectedValueSha256: String? = null, redact: (JsonElement) -> JsonElement = { it }): JsonObject? {
            if (offset < 0 || offset > 0 && expectedValueSha256 == null) return null
            val value = resolve(source, sourceSha256, reference)?.let(redact) ?: return null
            if ((reference["fields"] as? JsonObject)?.get("page_format") == JsonPrimitive(WorkspaceDiagnosticSemanticPage.FORMAT)) {
                val pointer = ((reference["fields"] as JsonObject)["source_pointer"] as? JsonPrimitive)?.contentOrNull ?: return null
                return WorkspaceDiagnosticSemanticPage.resolve(value, sourceSha256, pointer, offset, expectedValueSha256)
            }
            val page = DiagnosticRecordChunks.redactedPage(value, offset, 4096) ?: return null
            if (offset > 0 && expectedValueSha256 != page.digest) return null
            val end = offset + page.content.length
            return buildJsonObject {
                put("schema", "gptmobile.protected-continuation-page.v1")
                put("parent_source_sha256", sourceSha256)
                put("source_pointer", (reference.getValue("fields") as JsonObject).getValue("source_pointer"))
                put("value_sha256", page.digest)
                put("value_sha256_scope", "RETURNED_JSON_AFTER_CREDENTIAL_POLICY; parent_source_sha256 identifies the authenticated original")
                put("characters", page.characters)
                put("offset", offset)
                put("next_offset", end)
                put("complete", end == page.characters)
                put("page_sha256", hash(page.content))
                put("representation", "AUTHORIZED_PROTECTED_JSON; current source and conversation authorization required for every page")
                put("content", page.content)
            }
        }

        private fun hash(value: String) = DiagnosticRecordChunks.sha256(value)
    }

    class Builder {
        private val rows = linkedMapOf<String, MutableList<JsonObject>>()
        private val recovery = mutableListOf<JsonObject>()
        private var retainedCharacters = 0
        private var sourceComplete = true
        private var rowCount = 0

        fun criterion(row: JsonObject, kind: String, index: Int, alreadyHashed: Boolean = false) {
            if (rowCount++ >= MAXIMUM_ROWS) {
                sourceComplete = false
                return
            }
            val id = (row["id"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            fun identities(name: String): List<String>? {
                val values = row[name] as? JsonArray ?: return if (name in row) null else emptyList()
                if (values.size > 16_384) return null
                return values.map { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.contentOrNull ?: return null }.distinct()
            }
            val receipts = identities("receipt_ids")
            val dependencies = identities("pending_dependencies")
            val valid = receipts != null && dependencies != null && id.isNotBlank()
            if (!valid) sourceComplete = false
            val receiptDigests = receipts?.map { JsonPrimitive(if (alreadyHashed) it else hash(it)) }.orEmpty()
            val dependencyDigests = dependencies?.map { JsonPrimitive(if (alreadyHashed) it else hash("gptmobile.acceptance-dependency.v1:$it")) }.orEmpty()
            val all = buildJsonObject {
                put("id_sha256", hash(id))
                put("state", (row["state"] as? JsonPrimitive)?.contentOrNull?.takeIf { it in setOf("PASS", "FAIL", "BLOCKED", "NOT_TESTED") } ?: "NOT_TESTED")
                put("source_pointer", "/acceptance_ledger/$kind/$index")
                put("resolver", "WORKSPACE_DIAGNOSTIC_CONTINUATION_V1")
                put("page_format", WorkspaceDiagnosticSemanticPage.FORMAT)
                put("receipt_count", receipts?.size ?: -1)
                put("dependency_count", dependencies?.size ?: -1)
                put("dependency_observation", if ("pending_dependencies" in row) "RECORDED" else "NOT_RECORDED")
                put("receipt_set_sha256", hash(JsonArray(receiptDigests).toString()))
                put("receipt_prefix_sha256", hash(JsonArray(receiptDigests.take(8)).toString()))
                put("dependency_set_sha256", hash(JsonArray(dependencyDigests).toString()))
                put("dependency_prefix_sha256", hash(JsonArray(dependencyDigests.take(32)).toString()))
                put("receipt_digests", JsonArray(receiptDigests))
                put("dependency_digests", JsonArray(dependencyDigests))
                put("availability", if (valid) "INLINE_VERIFIED_REFERENCES" else "SOURCE_REFERENCE_SHAPE_INVALID")
            }
            val encodedLength = all.toString().length
            val retained = if (encodedLength > MAXIMUM_CHARACTERS - retainedCharacters) {
                // Keep a verified source continuation rather than silently losing the tail.
                JsonObject(all - "receipt_digests" - "dependency_digests" + mapOf("availability" to JsonPrimitive(if (valid) "AUTHENTICATED_SOURCE_CONTINUATION" else "SOURCE_REFERENCE_SHAPE_INVALID")))
            } else {
                retainedCharacters += encodedLength
                all
            }
            rows.getOrPut(kind) { mutableListOf() } += retained
        }

        fun continuation(name: String) {
            if (!isRecoveryField(name)) return
            if (recovery.size >= 256) {
                sourceComplete = false
                return
            }
            recovery += buildJsonObject {
                put("source_pointer", "/$name")
                put("resolver", "WORKSPACE_DIAGNOSTIC_CONTINUATION_V1")
                put("page_format", WorkspaceDiagnosticSemanticPage.FORMAT)
                put("availability", "AUTHENTICATED_SOURCE_CONTINUATION")
                put("scope", "Exact recovery data remains in the authenticated protected source; resolve with current conversation authorization and the same source digest. This reference grants no execution permission.")
            }
        }

        fun build() = WorkspaceDiagnosticReferences(listOf("requirements", "capabilities").flatMap { rows[it].orEmpty() }, recovery, sourceComplete)
    }
}
