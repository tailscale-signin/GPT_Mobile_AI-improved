package dev.chungjungsoo.gptmobile.data.github

import java.security.MessageDigest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Historical topology is useful after restart; it never supplies current execution or check authority. */
data class GatewayWorkspaceHistory(
    val observedAtMillis: Long,
    val sourceMatchesSavedJob: Boolean,
    val revisionMatchesSavedJob: Boolean,
    val graphComplete: Boolean,
    val detailsComplete: Boolean,
    val requirementCount: Int,
    val taskCount: Int,
    val shownTasks: Int,
    val reasons: List<String>
)

/** The configuration revision comes from the encrypted credential record, never from a token hash. */
internal data class GatewayWorkspaceObservationOwner(
    val chatId: Int,
    val requestId: String,
    val profileUid: String,
    val endpoint: String,
    val gatewayId: String,
    val principalId: String,
    val jobId: String,
    val repository: String,
    val branch: String,
    val requestIdentity: String,
    val configurationRevision: String,
    val accepted: List<JsonObject>,
    val objective: String
) {
    init {
        require(chatId > 0)
        require(listOf(requestId, profileUid, gatewayId, principalId, jobId, repository, branch).all { it.isNotBlank() && it.length <= 512 && it.none(Char::isISOControl) })
        require(endpoint.length in 1..4096 && endpoint.none(Char::isISOControl))
        require(requestIdentity.matches(GatewayWorkspaceObservation.SHA256) && configurationRevision.matches(GatewayWorkspaceObservation.SHA256))
        require(accepted.size <= 256 && accepted.map { it.text("id") }.distinct().size == accepted.size)
        require(accepted.all { it.text("id").matches(GatewayWorkspaceObservation.ID) })
        require(objective.length <= 262_144)
    }

    val identity: JsonObject get() = buildJsonObject {
        put("chat_id", chatId)
        put("request_id", requestId)
        put("profile_uid", profileUid)
        put("endpoint", endpoint)
        put("gateway_id", gatewayId)
        put("principal_id", principalId)
        put("job_id", jobId)
        put("repository", repository)
        put("branch", branch)
        put("request_identity", requestIdentity)
        put("configuration_revision", configurationRevision)
        put("acceptance_sha256", GatewayWorkspaceObservation.digest(JsonArray(accepted)))
    }

    val reference: String get() = "gateway-workspace-observation:" + GatewayWorkspaceObservation.digest(JsonObject(identity.filterKeys { it !in setOf("configuration_revision", "acceptance_sha256", "request_identity") }))
}

/** Complete portable codec. Saved fields are an allowlist, not a copy of an executable workspace. */
internal object GatewayWorkspaceObservation {
    const val MAX_BYTES = 524_288
    internal val SHA256 = Regex("[a-f0-9]{64}")
    internal val ID = Regex("[A-Za-z0-9_-]{1,80}")
    private val SHA = Regex("[a-f0-9]{40}|[a-f0-9]{64}")
    private val roles = setOf("planner", "editor", "reviewer", "retrieval", "test worker")
    private val definitionFields = setOf("id", "type", "phase", "paths", "checks", "evidence", "depends_on")
    private val nodeFields = setOf("id", "role", "paths", "requirement_ids", "depends_on")

    fun digest(value: JsonElement): String = digest(canonical(value).toString())

    fun digest(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private fun canonical(value: JsonElement): JsonElement = when (value) {
        is JsonObject -> JsonObject(value.toSortedMap().mapValues { canonical(it.value) })
        is JsonArray -> JsonArray(value.map(::canonical))
        else -> value
    }

    private fun bytes(value: JsonElement) = value.toString().toByteArray(Charsets.UTF_8).size

    fun capture(owner: GatewayWorkspaceObservationOwner, board: GatewayAgentWorkspace, observedAtMillis: Long): JsonObject {
        require(board.historicalObservation == null && observedAtMillis > 0)
        require(board.schemaVersion == 1 && board.jobId == owner.jobId && board.principalId == owner.principalId && board.gatewayId == owner.gatewayId)
        require(board.repository == owner.repository && board.branch == owner.branch && board.headSha.matches(SHA) && board.revision >= 0)
        val acceptedIds = owner.accepted.map { it.text("id") }
        require(board.requirements.size <= acceptedIds.size && board.requirements.map { it.text("id") }.distinct().size == board.requirements.size)
        board.requirements.forEach { observed ->
            val index = acceptedIds.indexOf(observed.text("id"))
            require(index >= 0 && normalizedDefinition(observed) == owner.accepted[index]) { "The observed accepted requirement changed after the saved job was read" }
        }
        var definitionBytes = 0
        var detailsComplete = true
        val accepted = owner.accepted.map { original ->
            require(original.keys.all { it in definitionFields })
            val dependencies = original.strings("depends_on", 32)
            require(dependencies.all { it in acceptedIds })
            val complete = bytes(original) <= 8_192 && definitionBytes + bytes(original) <= 131_072
            if (complete) definitionBytes += bytes(original) else detailsComplete = false
            buildJsonObject {
                put("id", original.getValue("id"))
                put("definition_sha256", digest(original))
                put("type", original.text("type"))
                put("phase", original.text("phase"))
                put("dependency_indices", JsonArray(dependencies.map { JsonPrimitive(acceptedIds.indexOf(it)) }))
                if (complete) put("definition", original)
            }
        }
        val reasons = linkedSetOf<String>()
        if (board.requirements.size != acceptedIds.size) {
            reasons += "ACCEPTANCE_PROJECTION_INCOMPLETE"
            detailsComplete = false
        }
        val plan = board.taskPlan
        val rawItems = plan["items"]?.let { requireNotNull(it as? JsonArray) } ?: JsonArray(emptyList())
        val total = (plan["total"] as? JsonPrimitive)?.intOrNull ?: rawItems.size
        require(total in 0..80 && rawItems.size <= 80 && rawItems.size <= total)
        val rows = rawItems.map { it as? JsonObject ?: error("Invalid retained task node") }
        val ids = rows.map { it.text("id") }
        require(ids.distinct().size == ids.size && ids.all { it.matches(ID) })
        var pathBytes = 0
        val nodes = rows.map { row ->
            val dependencies = row.strings("depends_on", 79)
            val requirements = row.strings("requirement_ids", 32)
            val paths = row.strings("paths", 60)
            require(dependencies.all { it in ids } && requirements.isNotEmpty() && requirements.all { it in acceptedIds })
            require(row.text("role") in roles && paths.all { it.isWorkspacePath() })
            val keptPaths = paths.takeWhile { path ->
                val size = bytes(JsonPrimitive(path))
                (pathBytes + size <= 98_304).also { if (it) pathBytes += size }
            }
            if (keptPaths.size != paths.size) detailsComplete = false
            buildJsonObject {
                put("id", row.getValue("id"))
                put("role", row.getValue("role"))
                put("dependency_indices", JsonArray(dependencies.map { JsonPrimitive(ids.indexOf(it)) }))
                put("requirement_indices", JsonArray(requirements.map { JsonPrimitive(acceptedIds.indexOf(it)) }))
                put("paths", JsonArray(keptPaths.map(::JsonPrimitive)))
                put("path_count", paths.size)
                put("definition_sha256", digest(JsonObject(row.filterKeys { it in nodeFields })))
            }
        }
        requireAcyclic(nodes)
        requireAcyclic(accepted)
        val graphComplete = plan.text("state") in setOf("CURRENT", "STALE") &&
            total == nodes.size &&
            rows.flatMap { it.strings("requirement_ids", 32) }.containsAll(acceptedIds) &&
            (plan["omitted_items"] as? JsonPrimitive)?.intOrNull.let { it == null || it == 0 }
        if (!graphComplete) reasons += "UPSTREAM_TASKS_OMITTED"
        if (plan.text("state") !in setOf("CURRENT", "STALE")) reasons += "PLAN_NOT_AVAILABLE"
        if (!detailsComplete) reasons += "DETAIL_BYTE_BUDGET"
        if (board.projection["complete"] == JsonPrimitive(false)) reasons += "UPSTREAM_PROJECTION_INCOMPLETE"
        val planHead = plan.text("head_sha").takeIf { it.matches(SHA) }
        if (planHead != null && planHead != board.headSha || plan.text("state") == "STALE") reasons += "PLAN_WAS_STALE"
        val objective = board.objective.ifBlank { owner.objective }
        require(objective.length <= 262_144)
        val excerpt = objective.take(8_192)
        if (excerpt != objective) reasons += "OBJECTIVE_EXCERPT"
        val payload = buildJsonObject {
            put("schema", "gateway.workspace-observation.v1")
            put("owner", owner.identity)
            put("head_sha", board.headSha)
            put("revision", board.revision)
            put("observed_at_ms", observedAtMillis)
            put("objective", excerpt)
            put("objective_sha256", digest(objective))
            put("objective_characters", objective.length)
            put("accepted", JsonArray(accepted))
            put("nodes", JsonArray(nodes))
            put("task_count", total)
            put("graph_complete", graphComplete)
            put("details_complete", detailsComplete && excerpt == objective)
            put("reasons", JsonArray(reasons.map(::JsonPrimitive)))
            put("observed_plan_state", plan.text("state").takeIf { it in setOf("CURRENT", "STALE", "NOT_PLANNED") } ?: "UNKNOWN")
            planHead?.let { put("plan_head_sha", it) }
            (plan["plan_revision"] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 }?.let { put("plan_revision", it) }
            put("execution_authority", false)
            put("completion_authority", false)
            put("publication_authority", false)
        }
        require(bytes(payload) <= MAX_BYTES) { "The historical workspace exceeds its bounded observation budget" }
        return payload
    }

    fun restore(owner: GatewayWorkspaceObservationOwner, payload: JsonObject, savedHeadSha: String?, savedRevision: Int): GatewayAgentWorkspace? = try {
        require(savedHeadSha?.matches(SHA) == true && savedRevision >= 0)
        require(bytes(payload) <= MAX_BYTES && payload["schema"] == JsonPrimitive("gateway.workspace-observation.v1") && payload["owner"] == owner.identity)
        require(listOf("execution_authority", "completion_authority", "publication_authority").all { payload[it] == JsonPrimitive(false) })
        val head = payload.text("head_sha")
        val revision = requireNotNull((payload["revision"] as? JsonPrimitive)?.intOrNull).also { require(it >= 0) }
        val observedAt = requireNotNull((payload["observed_at_ms"] as? JsonPrimitive)?.longOrNull).also { require(it > 0) }
        require(head.matches(SHA))
        val accepted = payload.objects("accepted", 256)
        val nodes = payload.objects("nodes", 80)
        val acceptedIds = owner.accepted.map { it.text("id") }
        require(accepted.map { it.text("id") } == acceptedIds)
        val ids = nodes.map { it.text("id") }
        require(ids.distinct().size == ids.size && ids.all { it.matches(ID) })
        val requirements = accepted.mapIndexed { index, value ->
            val original = owner.accepted[index]
            require(value.text("definition_sha256") == digest(original))
            require(value.text("type") == original.text("type") && value.text("phase") == original.text("phase"))
            val dependencies = value.indices("dependency_indices", accepted.size, 32).map(acceptedIds::get)
            require(dependencies == original.strings("depends_on", 32))
            val definition = value["definition"] as? JsonObject
            require(definition == null || definition == original)
            buildJsonObject {
                put("id", value.getValue("id"))
                put("type", value.getValue("type"))
                put("phase", value.getValue("phase"))
                put("depends_on", JsonArray(dependencies.map(::JsonPrimitive)))
                put("definition_sha256", value.getValue("definition_sha256"))
                definition?.let { put("definition", it) }
                put("details_complete", definition != null)
                put("state", "HISTORICAL_UNVERIFIED")
            }
        }
        val items = nodes.map { value ->
            require(value.text("definition_sha256").matches(SHA256) && value.text("role") in roles)
            val dependencies = value.indices("dependency_indices", nodes.size, 79).map(ids::get)
            val mapped = value.indices("requirement_indices", accepted.size, 32).map(acceptedIds::get)
            require(mapped.isNotEmpty())
            val paths = value.strings("paths", 60)
            val pathCount = requireNotNull((value["path_count"] as? JsonPrimitive)?.intOrNull)
            require(pathCount in paths.size..60 && paths.all { it.isWorkspacePath() })
            buildJsonObject {
                put("id", value.getValue("id"))
                put("role", value.getValue("role"))
                put("requirement_ids", JsonArray(mapped.map(::JsonPrimitive)))
                put("depends_on", JsonArray(dependencies.map(::JsonPrimitive)))
                put("paths", JsonArray(paths.map(::JsonPrimitive)))
                put("omitted_paths", pathCount - paths.size)
                put("definition_sha256", value.getValue("definition_sha256"))
                put("state", "HISTORICAL_UNVERIFIED")
                put("ready", false)
                put("receipt_ids", JsonArray(emptyList()))
            }
        }
        requireAcyclic(nodes)
        requireAcyclic(accepted)
        val total = requireNotNull((payload["task_count"] as? JsonPrimitive)?.intOrNull).also { require(it in nodes.size..80) }
        val graphComplete = requireNotNull((payload["graph_complete"] as? JsonPrimitive)?.booleanOrNull)
        val detailsComplete = requireNotNull((payload["details_complete"] as? JsonPrimitive)?.booleanOrNull)
        require(!graphComplete || total == nodes.size && items.flatMap { it.strings("requirement_ids", 32) }.containsAll(acceptedIds))
        val reasons = payload.strings("reasons", 8).also { require(it.all { reason -> reason.matches(Regex("[A-Z_]{1,80}")) }) }
        val objective = payload.text("objective").also { require(it.length <= 8_192) }
        require(payload.text("objective_sha256").matches(SHA256))
        require((payload["objective_characters"] as? JsonPrimitive)?.intOrNull?.let { it in objective.length..262_144 } == true)
        require(
            !detailsComplete ||
                accepted.all { it["definition"] != null } &&
                items.all { it["omitted_paths"] == JsonPrimitive(0) } &&
                payload["objective_characters"] == JsonPrimitive(objective.length)
        )
        GatewayAgentWorkspace(
            schemaVersion = 1, jobId = owner.jobId, principalId = owner.principalId, gatewayId = owner.gatewayId,
            repository = owner.repository, branch = owner.branch, headSha = head, revision = revision,
            state = "HISTORICAL", objective = objective, requirements = requirements,
            taskPlan = buildJsonObject {
                put("state", "HISTORICAL_UNVERIFIED")
                put("items", JsonArray(items))
                put("total", total)
                put("omitted_items", total - nodes.size)
                put("completion_authority", false)
                payload["plan_head_sha"]?.let {
                    require((it as? JsonPrimitive)?.contentOrNull?.matches(SHA) == true)
                    put("head_sha", it)
                }
                payload["plan_revision"]?.let {
                    require((it as? JsonPrimitive)?.intOrNull?.let { value -> value >= 0 } == true)
                    put("plan_revision", it)
                }
            },
            historicalObservation = GatewayWorkspaceHistory(observedAt, head == savedHeadSha, revision == savedRevision, graphComplete, detailsComplete, accepted.size, total, nodes.size, reasons)
        )
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IllegalStateException) {
        null
    } catch (_: NoSuchElementException) {
        null
    }

    private fun requireAcyclic(rows: List<JsonObject>) {
        val remaining = rows.indices.toMutableSet()
        val completed = mutableSetOf<Int>()
        while (remaining.isNotEmpty()) {
            val ready = remaining.filter { completed.containsAll(rows[it].indices("dependency_indices", rows.size, rows.size)) }
            require(ready.isNotEmpty()) { "A saved task graph cannot contain a dependency cycle" }
            completed.addAll(ready)
            remaining.removeAll(ready.toSet())
        }
    }

    private fun normalizedDefinition(row: JsonObject): JsonObject = buildJsonObject {
        put("id", row.getValue("id"))
        put("type", row["type"] ?: JsonPrimitive("SOURCE_CHANGE"))
        put("phase", row["phase"] ?: JsonPrimitive("PRE_MERGE"))
        listOf("paths", "checks", "evidence", "depends_on").forEach { put(it, row[it] ?: JsonArray(emptyList())) }
    }

    private fun JsonObject.objects(key: String, maximum: Int): List<JsonObject> =
        requireNotNull(this[key] as? JsonArray).also { require(it.size <= maximum) }.map { it as? JsonObject ?: error("Invalid historical object") }

    private fun JsonObject.indices(key: String, size: Int, maximum: Int): List<Int> =
        requireNotNull(this[key] as? JsonArray).also { require(it.size <= maximum) }.map {
            requireNotNull((it as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.intOrNull).also { index -> require(index in 0 until size) }
        }.also { require(it.distinct().size == it.size) }
}

/** One replaceable encrypted record per accepted owner; an older response cannot replace a newer graph. */
internal class GatewayWorkspaceObservationJournal(
    private val load: suspend (String) -> JsonObject?,
    private val save: suspend (GatewayWorkspaceObservationOwner, String, JsonObject) -> Boolean,
    private val now: () -> Long = System::currentTimeMillis
) {
    private val publication = Mutex()

    suspend fun retain(owner: GatewayWorkspaceObservationOwner, board: GatewayAgentWorkspace): Boolean = publication.withLock {
        val proposed = GatewayWorkspaceObservation.capture(owner, board, now())
        val previous = load(owner.reference)
        if (previous != null && GatewayWorkspaceObservation.restore(owner, previous, board.headSha, board.revision) != null) {
            val revision = requireNotNull((previous["revision"] as? JsonPrimitive)?.intOrNull)
            if (revision > board.revision) return@withLock false
            if (revision == board.revision) return@withLock previous.filterKeys { it != "observed_at_ms" } == proposed.filterKeys { it != "observed_at_ms" }
        }
        save(owner, owner.reference, proposed)
    }

    suspend fun read(owner: GatewayWorkspaceObservationOwner, savedHeadSha: String?, savedRevision: Int): GatewayAgentWorkspace? =
        load(owner.reference)?.let { GatewayWorkspaceObservation.restore(owner, it, savedHeadSha, savedRevision) }
}

private fun JsonObject.text(key: String): String = (this[key] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull.orEmpty()

private fun JsonObject.strings(key: String, maximum: Int): List<String> =
    (this[key]?.let { requireNotNull(it as? JsonArray) } ?: if (key == "depends_on" || key == "paths") JsonArray(emptyList()) else error("Missing historical references"))
        .also { require(it.size <= maximum) }.map { requireNotNull((it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull) }
        .also { require(it.distinct().size == it.size) }
