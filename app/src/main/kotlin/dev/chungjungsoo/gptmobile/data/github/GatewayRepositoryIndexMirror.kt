package dev.chungjungsoo.gptmobile.data.github

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.InflaterInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

internal enum class GatewayMirrorPhase(val repair: String) {
    GRAPH_RESPONSE_DECODE("INSPECT_GATEWAY_GRAPH_RESPONSE"),
    GRAPH_PAGE_VALIDATION("INSPECT_INDEX_PAGE_CONTRACT"),
    GRAPH_RECORD_DECODE("INSPECT_ENCODED_INDEX_RECORD"),
    GRAPH_CACHE_READ("INSPECT_LOCAL_INDEX_STORAGE"),
    GRAPH_SHARD_PERSISTENCE("INSPECT_LOCAL_INDEX_STORAGE"),
    GRAPH_MANIFEST_PERSISTENCE("CHECK_SAVED_INDEX"),
    GRAPH_TRANSFER_CLEANUP("CHECK_SAVED_INDEX");

    /** Candidate causes and read-only checks are separate from the observed failure stage. */
    fun diagnosticPlan(): Map<String, String> {
        val (candidate, alternative, check, refutation) = when (this) {
            GRAPH_RESPONSE_DECODE, GRAPH_RECORD_DECODE -> DiagnosticPlan(
                "ENCODING_OR_SCHEMA_MISMATCH",
                "INCOMPLETE_RESPONSE_BODY",
                "CHECK_RETAINED_BODY_DIGEST_AND_DECODE",
                "MATCHING_BODY_DECODES_WITH_SAME_READER"
            )
            GRAPH_PAGE_VALIDATION -> DiagnosticPlan(
                "INCONSISTENT_PAGE_CONTRACT",
                "COMPARISON_MOVED",
                "COMPARE_BOUND_PAGE_GENERATION_AND_CURSOR",
                "SAME_BOUND_PAGE_PASSES_VALIDATION"
            )
            GRAPH_CACHE_READ -> DiagnosticPlan(
                "RETAINED_INDEX_UNREADABLE",
                "TEMPORARY_STORE_UNAVAILABLE",
                "READ_BOUND_INDEX_AND_VERIFY_DIGEST",
                "BOUND_INDEX_READS_WITH_MATCHING_DIGEST"
            )
            GRAPH_SHARD_PERSISTENCE, GRAPH_MANIFEST_PERSISTENCE -> DiagnosticPlan(
                "LOCAL_WRITE_INCOMPLETE",
                "WRITE_COMMITTED_BEFORE_ERROR",
                "READ_BACK_EXPECTED_DIGEST",
                "EXPECTED_DIGEST_PRESENT_AFTER_REOPEN"
            )
            GRAPH_TRANSFER_CLEANUP -> DiagnosticPlan(
                "TRANSFER_MARKER_RETAINED",
                "CLEANUP_COMMITTED_BEFORE_ERROR",
                "READ_MANIFEST_AND_TRANSFER_MARKER",
                "EXPECTED_MANIFEST_PRESENT_AND_MARKER_ABSENT"
            )
        }
        return mapOf("candidate_cause" to candidate, "alternative_cause" to alternative, "next_observation" to check, "refuting_observation" to refutation)
    }

    private data class DiagnosticPlan(val candidate: String, val alternative: String, val check: String, val refutation: String)

    inline fun <T> observe(block: () -> T): T = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: GatewayMirrorFailure) {
        throw failure
    } catch (failure: GatewayGraphAdmissionException) {
        throw failure
    } catch (failure: Exception) {
        throw GatewayMirrorFailure(this, failure)
    }
}

internal class GatewayMirrorFailure(val phase: GatewayMirrorPhase, cause: Exception) : IllegalArgumentException(phase.name, cause)

/** Verified shards are written first; only a complete manifest replaces the last valid map. */
internal class GatewayRepositoryIndexMirror(private val store: GitHubRepositoryStateStore, private val scope: String) {
    private val currentKey = "phone-graph:gateway-sync:current"
    private val pendingKey = "phone-graph:gateway-sync:pending"

    suspend fun request(commitSha: String, pageSize: Int = 16): JsonObject {
        require(pageSize in 1..100)
        val current = store.read(scope, currentKey)?.takeIf { retained(it) }
        var pending = store.read(scope, pendingKey)?.takeIf { it.text("commit_sha") == commitSha }
        if (current == null && pending?.get("delta") == JsonPrimitive(true)) {
            restartTransfer()
            pending = null
        }
        return buildJsonObject {
            put("action", "sync")
            put("sync_page_size", pageSize)
            current?.let {
                put("base_sha", it.getValue("commit_sha"))
                put("base_generation", it.getValue("generation"))
            }
            pending?.let {
                put("sync_generation", it.getValue("generation"))
                put("transfer_id", it.getValue("transfer_id"))
                put("sync_offset", it.getValue("next_offset"))
            }
        }
    }

    suspend fun accept(page: JsonObject, commitSha: String, canApply: suspend () -> Boolean = { true }): Boolean =
        GatewayMirrorPhase.GRAPH_PAGE_VALIDATION.observe { applyPage(page, commitSha, canApply) }

    private suspend fun applyPage(page: JsonObject, commitSha: String, canApply: suspend () -> Boolean): Boolean {
        suspend fun verifyAccess() {
            if (!canApply()) throw GatewayGraphAdmissionException("PERMISSION_REVOKED", "Repository synchronization permission changed.", "RESTORE_SELECTED_GITHUB_CONNECTION")
        }
        verifyAccess()
        if (page.text("status") == "NOT_INDEXED") return false
        val metadata = requireNotNull(page["graph"] as? JsonObject)
        require(metadata.text("commit_sha") == commitSha) { "Repository index revision changed during transfer." }
        val generation = page.text("generation").also { require(it.matches(Regex("[a-f0-9]{64}"))) }
        val access = page.text("access_scope").also { require(it.matches(Regex("(?:public:)?[a-f0-9]{32}"))) }
        val offset = requireNotNull((page["offset"] as? JsonPrimitive)?.intOrNull).also { require(it >= 0) }
        val pending = GatewayMirrorPhase.GRAPH_CACHE_READ.observe { store.read(scope, pendingKey) }
        val current = GatewayMirrorPhase.GRAPH_CACHE_READ.observe { store.read(scope, currentKey) }
        val initial = if (offset == 0) {
            if (page["delta"] == JsonPrimitive(true)) {
                require(current != null && current["generation"] == page["base_generation"] && current.text("access_scope") == access) { "Repository index delta has no verified base." }
                current
            } else {
                null
            }
        } else {
            require(
                pending != null &&
                    pending["generation"] == page["generation"] &&
                    pending["transfer_id"] == page["transfer_id"] &&
                    pending["next_offset"] == page["offset"] &&
                    pending.text("commit_sha") == commitSha &&
                    pending.text("access_scope") == access
            ) { "Repository index page does not continue the retained transfer." }
            pending
        }
        val entries = (initial?.get("entries") as? JsonObject)?.toMutableMap() ?: linkedMapOf()
        val records = requireNotNull(page["records"] as? JsonArray).also { require(it.size <= 100) }
        records.forEach { value ->
            verifyAccess()
            val row = value.jsonObject
            val path = row.text("path")
            require(path.isNotBlank() && path.length <= 4096 && path.split('/').none { it.isBlank() || it in setOf(".", "..") } && path.none { it == '\u0000' || it == '\n' || it == '\r' || it == '\\' }) { "Repository index path is invalid." }
            if (row["deleted"] == JsonPrimitive(true)) {
                require(page["delta"] == JsonPrimitive(true))
                entries.remove(path)
            } else {
                require(row.text("encoding") == "zlib-base64")
                val expected = row.text("digest").also { require(it.matches(Regex("[a-f0-9]{64}"))) }
                val sha = row.text("blob_sha").also { require(it.matches(Regex("[a-f0-9]{40}"))) }
                val encoded = row.text("payload").also { require(it.length <= 48_000) }
                val payload = GatewayMirrorPhase.GRAPH_RECORD_DECODE.observe {
                    val output = ByteArrayOutputStream()
                    InflaterInputStream(ByteArrayInputStream(Base64.getDecoder().decode(encoded))).use { input ->
                        val buffer = ByteArray(4096)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            require(output.size() + count <= 32_768) { "Repository index record exceeds its decoded bound." }
                            output.write(buffer, 0, count)
                        }
                    }
                    output.toByteArray().decodeToString(throwOnInvalidSequence = true)
                }
                require(GitHubRepositoryStateStore.digest(payload) == expected) { "Repository index record failed content verification." }
                val record = GatewayMirrorPhase.GRAPH_RECORD_DECODE.observe { Json.parseToJsonElement(payload).jsonObject }
                require(record.text("path") == path && record.text("blob_sha") == sha && record["source_level_only"] == JsonPrimitive(true) && record["runtime_verified"] == JsonPrimitive(false))
                GatewayMirrorPhase.GRAPH_SHARD_PERSISTENCE.observe { store.write(scope, "phone-graph:gateway-sync:record:$expected", record) }
                entries[path] = buildJsonObject {
                    put("blob_sha", sha)
                    put("digest", expected)
                }
            }
        }
        require(entries.size <= 25_000) { "Repository index mirror reached its bounded phone capacity." }
        val next = (page["next_offset"] as? JsonPrimitive)?.intOrNull
        require(page["next_offset"] == JsonNull || next != null)
        if (next != null) require(next == offset + records.size && next > offset)
        val completed = next == null
        if (completed) require((page["change_count"] as? JsonPrimitive)?.intOrNull == offset + records.size)
        val saved = buildJsonObject {
            put("commit_sha", commitSha)
            put("generation", generation)
            put("access_scope", access)
            put("transfer_id", page.getValue("transfer_id"))
            put("delta", page.getValue("delta"))
            put("next_offset", next?.let(::JsonPrimitive) ?: JsonNull)
            put("entries", JsonObject(entries))
            put("graph", metadata)
            put("observed_branch_head", page.getValue("observed_branch_head"))
            put("synchronized_at", System.currentTimeMillis())
            put(
                "state",
                if (!completed) {
                    "UPDATING"
                } else if (page["stale"] == JsonPrimitive(true)) {
                    "OFFLINE_SNAPSHOT"
                } else if (metadata["coverage_complete"] == JsonPrimitive(true)) {
                    "UP_TO_DATE"
                } else {
                    "PARTIAL_INDEX"
                }
            )
        }
        if (completed) {
            require((page["record_count"] as? JsonPrimitive)?.intOrNull == entries.size)
            val identity = entries.toSortedMap().entries.joinToString("") { (path, value) ->
                val row = value.jsonObject
                "$path\u0000${row.text("blob_sha")}\u0000${row.text("digest")}\n"
            }
            require(GitHubRepositoryStateStore.digest(identity) == generation) { "Repository index manifest failed content verification." }
            val keys = entries.values.map { "phone-graph:gateway-sync:record:${it.jsonObject.text("digest")}" }.toSet()
            require(GatewayMirrorPhase.GRAPH_CACHE_READ.observe { store.presentKeys(scope, keys, requireRetained = true) }.size == keys.size) { "Repository index shards were evicted before transfer completion." }
            verifyAccess()
            GatewayMirrorPhase.GRAPH_MANIFEST_PERSISTENCE.observe { store.write(scope, currentKey, saved) }
            GatewayMirrorPhase.GRAPH_TRANSFER_CLEANUP.observe { store.remove(scope, pendingKey) }
        } else {
            verifyAccess()
            GatewayMirrorPhase.GRAPH_MANIFEST_PERSISTENCE.observe { store.write(scope, pendingKey, saved) }
        }
        return completed
    }

    suspend fun restartTransfer() = store.remove(scope, pendingKey)

    suspend fun snapshot(): JsonObject? = store.read(scope, currentKey)?.let {
        if (retained(it)) it else JsonObject(it + mapOf("state" to JsonPrimitive("PARTIAL_INDEX"), "source_cache_evicted" to JsonPrimitive(true)))
    }

    enum class SnapshotObservation { ABSENT, VERIFIED_MANIFEST, INVALID_METADATA }
    enum class TransferObservation { ABSENT, RETAINED, UNAVAILABLE }

    /** Bounded metadata only. A previously verified manifest does not prove its source shards still exist. */
    data class RecoveryObservation(
        val snapshotState: SnapshotObservation,
        val lastGoodRevision: String? = null,
        val manifestRetained: Boolean? = null,
        val transferState: TransferObservation,
        val transferRevision: String? = null,
        val transferOffset: Int? = null,
        val transferCursorHash: String? = null
    )

    suspend fun recoveryObservation(): RecoveryObservation {
        val current = store.read(scope, currentKey)
        val revision = current?.text("commit_sha")?.takeIf { it.matches(Regex("[a-f0-9]{40}")) }
        val verified = current != null &&
            revision != null &&
            current.text("generation").matches(Regex("[a-f0-9]{64}")) &&
            current["next_offset"] == JsonNull &&
            current["entries"] is JsonObject &&
            current.text("state") in setOf("UP_TO_DATE", "OFFLINE_SNAPSHOT", "PARTIAL_INDEX")
        val pending = store.read(scope, pendingKey)
        val transferRevision = pending?.text("commit_sha")?.takeIf { it.matches(Regex("[a-f0-9]{40}")) }
        val generation = pending?.text("generation")?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }
        val offset = (pending?.get("next_offset") as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it > 0 }
        val cursor = (pending?.get("transfer_id") as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() && it.length <= 4096 }
        val transferRetained = pending != null && transferRevision != null && generation != null && offset != null && cursor != null && store.containsRetainedBody(scope, pendingKey)
        return RecoveryObservation(
            snapshotState = when {
                current == null -> SnapshotObservation.ABSENT
                verified -> SnapshotObservation.VERIFIED_MANIFEST
                else -> SnapshotObservation.INVALID_METADATA
            },
            lastGoodRevision = revision.takeIf { verified },
            manifestRetained = if (verified) store.containsRetainedBody(scope, currentKey) else null,
            transferState = when {
                pending == null -> TransferObservation.ABSENT
                transferRetained -> TransferObservation.RETAINED
                else -> TransferObservation.UNAVAILABLE
            },
            transferRevision = transferRevision.takeIf { transferRetained },
            transferOffset = offset.takeIf { transferRetained },
            transferCursorHash = if (transferRetained) GitHubRepositoryStateStore.digest(listOf("gateway-map-transfer-cursor-v1", scope, transferRevision, generation, offset, cursor).joinToString("\u0000")) else null
        )
    }

    private suspend fun retained(snapshot: JsonObject): Boolean {
        val entries = snapshot["entries"] as? JsonObject ?: return false
        val keys = entries.values.map { "phone-graph:gateway-sync:record:${it.jsonObject.text("digest")}" }.toSet()
        return store.presentKeys(scope, keys, requireRetained = true).size == keys.size
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
