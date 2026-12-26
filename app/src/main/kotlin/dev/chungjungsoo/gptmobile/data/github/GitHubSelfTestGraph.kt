package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Revision-bound graph preparation. Index calls retain the repository's durable checkpoint gate. */
internal object GitHubSelfTestGraph {
    private data class Evidence(val sha: String, val observations: List<JsonObject>, val graph: List<JsonObject>) {
        val preparation = graph.lastOrNull { it.action() in setOf("status", "index") }
        val state = preparation?.takeIf { it["success"] == JsonPrimitive(true) }?.let(GitHubInventoryObservation::planningRoot)
        val job = state?.get("index_job") as? JsonObject
        val indexed = state != null &&
            state["has_more"] == JsonPrimitive(false) &&
            state.text("status") != "NOT_INDEXED" &&
            state["stale"] != JsonPrimitive(true) &&
            (job == null || job.text("state") == "COMPLETED") &&
            if (state["qualification_scope"] == JsonPrimitive(RepositorySourcePriority.BOUNDED_SAMPLE)) {
                qualifiedSample(state, preparation)
            } else {
                (state["graph"] as? JsonObject)?.get("processing_complete") != JsonPrimitive(false) && job?.get("processing_complete") != JsonPrimitive(false)
            }
    }

    private val pendingJobStates = setOf("QUEUED", "RUNNING", "PAUSED", "INTERRUPTED")
    private val phoneActions = setOf("status", "index", "task_context_bundle", "architecture", "query", "node", "callers", "callees", "path", "impact", "metrics")

    // A selected phone map is a positive observation, not a failed Gateway attempt.
    // Keep every requested read visible, including those the current map cannot run.
    fun gatewayReadsOnPhone(receipts: List<JsonObject>): Set<String> {
        val preparation = evidence(receipts)?.preparation ?: return emptySet()
        if (preparation["success"] != JsonPrimitive(true) || preparation.mapSource() != "phone") return emptySet()
        if ((preparation["arguments"] as? JsonObject)?.text("map_source") != "phone" && preparation.completedSource() != "phone") return emptySet()
        return RepositoryGraphOperationCatalog.operations.filter { it.readOnly && it.action !in phoneActions }.map { it.action }.toSet()
    }

    private fun evidence(receipts: List<JsonObject>, graphOwner: JsonObject? = null): Evidence? {
        val current = GitHubSelfTestPrerequisites.selected(receipts) ?: return null
        val source = current.source
        val selected = GitHubInventoryObservation.planningRoot(source) ?: return null
        val sha = current.head.content
        val repository = source.text("repository").takeIf { it.isNotBlank() } ?: return null
        if (source.text("binding").isBlank()) return null
        val observations = current.receipts
        val graph = observations.filter { receipt ->
            if (receipt.text("tool").githubOperationFamily() != "repository_graph") return@filter false
            if (receipt.mapSource() == null) return@filter false
            if (receipt["success"] != JsonPrimitive(true)) return@filter true
            val root = GitHubInventoryObservation.planningRoot(receipt) ?: return@filter false
            val metadata = (root["graph"] as? JsonObject) ?: root
            val execution = receipt["execution"] as? JsonObject
            if (execution != null &&
                execution["schema"] == JsonPrimitive("gptmobile.repository-graph.v1") &&
                (
                    "repository_scope" in execution &&
                        !execution.text("repository_scope").equals(repository, true) ||
                        "source_head_sha" in execution &&
                        !execution.text("source_head_sha").equals(sha, true)
                    )
            ) {
                return@filter false
            }
            metadata.text("repository").equals(repository, ignoreCase = true) &&
                metadata.text("commit_sha").equals(sha, ignoreCase = true) &&
                (metadata["branch"] == null || selected["branch"] == null || metadata["branch"] == selected["branch"])
        }
        val owner = graphOwner ?: graph.lastOrNull { it.action() in setOf("status", "index") } ?: graph.lastOrNull()
        return Evidence(sha, observations, graph.filter { it["tool"] == owner?.get("tool") && it.mapSource() == owner?.mapSource() })
    }

    /** Only the current map's exact, trusted, pre-dispatch rejection can block its planned reads. */
    fun sourceSharingBlocked(receipts: List<JsonObject>): Boolean = evidence(receipts)?.let(::sharingBlocked) == true

    private fun sharingBlocked(evidence: Evidence): Boolean {
        val receipt = evidence.graph.lastOrNull() ?: return false
        val execution = receipt["execution"] as? JsonObject ?: return false
        return receipt.mapSource() == "gateway" &&
            receipt["success"] == JsonPrimitive(false) &&
            receipt["dispatched"] == JsonPrimitive(false) &&
            receipt.text("error_code") == GatewayGraphSharing.BLOCKER_CODE &&
            execution.text("phase") == "PRECHECK_REJECTED" &&
            execution.text("target_revision").equals(evidence.sha, ignoreCase = true)
    }

    /** A fresh Continue can observe the same attempt again. A single request cannot poll indefinitely. */
    fun statusForPendingIndex(pending: JsonObject, tools: List<AgentToolDefinition>, receipts: Collection<JsonObject>, requestKey: String): ProviderEvent.ToolCall? {
        if (!pending.ownsPendingGatewayIndex() || pending.mapSource() != "gateway") return null
        val attempt = (pending["execution"] as? JsonObject)?.text("graph_index_attempt_hash") ?: return null
        if (!attempt.matches(Regex("[a-f0-9]{64}"))) return null
        val args = buildJsonObject {
            put("action", "status")
            put("map_source", "gateway")
            put("options", buildJsonObject { put("expected_index_attempt_hash", attempt) })
        }
        val tool = tools.singleOrNull { it.modelVisible && it.name == pending.text("tool") && it.name.githubOperationFamily() == "repository_graph" } ?: return null
        if (ToolArgumentValidator.errors(args, tool.inputSchema).isNotEmpty()) return null
        val id = "graph-status-" + GitHubEvidenceBook.digest("${pending.text("binding")}:${pending.text("repository")}:${pending.text("branch")}:${tool.name}:gateway:$attempt:$requestKey").take(24)
        if (receipts.any { it["call_id"] == JsonPrimitive(id) }) return null
        return ProviderEvent.ToolCall(id, tool.name, args)
    }

    /** Acknowledged jobs keep running on the host. Each request observes them once without re-indexing. */
    fun statusForSavedIndex(tools: List<AgentToolDefinition>, receipts: List<JsonObject>, requestKey: String): ProviderEvent.ToolCall? {
        val evidence = evidence(receipts) ?: return null
        if (sharingBlocked(evidence)) return null
        val observed = evidence.graph.lastOrNull { it["success"] == JsonPrimitive(true) && it.action() in setOf("status", "index") } ?: return null
        val job = GitHubInventoryObservation.planningRoot(observed)?.get("index_job") as? JsonObject ?: return null
        val needsSnapshot = observed.action() == "index" && job.text("state") == "COMPLETED" && evidence.state?.get("has_more") != JsonPrimitive(false)
        if ((job.text("state") !in pendingJobStates && !needsSnapshot) || job.text("id").isBlank()) return null
        val generation = (job["generation"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it > 0 } ?: return null
        val args = JsonObject(buildJsonObject { put("action", "status") } + observed.sourceArguments())
        val tool = tools.singleOrNull {
            it.modelVisible && it.name == observed.text("tool") && ToolArgumentValidator.errors(args, it.inputSchema).isEmpty()
        } ?: return null
        val id = "graph-job-status-" + GitHubEvidenceBook.digest("${observed.text("binding")}:${evidence.sha}:${tool.name}:${observed.mapSource()}:${job.text("id")}:$generation:$requestKey").take(24)
        if (receipts.any { it["call_id"] == JsonPrimitive(id) }) return null
        return ProviderEvent.ToolCall(id, tool.name, args)
    }

    /** A saved host retry time is in Unix seconds. Defer long waits to Continue, preserving the AI window. */
    fun finalStatusDelay(receipts: List<JsonObject>, nowMillis: Long, remainingMillis: Long?): Long? {
        val job = evidence(receipts)?.job ?: return null
        if (job.text("state") == "COMPLETED") return 0L.takeIf { remainingMillis == null || remainingMillis >= 8_000L }
        if (job.text("state") !in setOf("QUEUED", "RUNNING")) return null
        val next = listOf("next_attempt_at", "retry_at").mapNotNull { key ->
            (job[key] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull?.takeIf { it.isFinite() && it >= 0.0 }
        }.maxOrNull()
        // A new job's next_attempt_at usually equals its admission time. Give the worker time to start.
        val delay = if (next == null) 1_000L else (kotlin.math.ceil(next * 1000).toLong() - nowMillis).coerceAtLeast(1_000L)
        return delay.takeIf { it <= 2_500L && (remainingMillis == null || remainingMillis >= it + 8_000L) }
    }

    private fun JsonObject.explicitlyIncomplete(): Boolean {
        val graph = this["graph"] as? JsonObject
        val job = this["index_job"] as? JsonObject
        return this["stale"] == JsonPrimitive(true) ||
            graph?.get("processing_complete") == JsonPrimitive(false) ||
            graph?.get("coverage_complete") == JsonPrimitive(false) ||
            job?.get("processing_complete") == JsonPrimitive(false) ||
            job?.get("coverage_complete") == JsonPrimitive(false)
    }

    /** Bounded source reads do not require completion of a repository-wide graph. */
    private fun targetedSourceReads(tools: List<AgentToolDefinition>, evidence: Evidence): List<ProviderEvent.ToolCall> {
        val state = evidence.state ?: return emptyList()
        if (state["index_required_for_targeted_read"] != JsonPrimitive(false)) return emptyList()
        val preparation = evidence.preparation ?: return emptyList()
        val repository = preparation.text("repository").split('/')
        if (repository.size != 2 || repository.any(String::isBlank)) return emptyList()
        val paths = (state["qualification_candidate_paths"] as? JsonArray).orEmpty().filterIsInstance<JsonPrimitive>()
            .filter { it.isString && it.content.isWorkspacePath() }.distinct().take(RepositorySourcePriority.SAMPLE_FILES)
        if (paths.isEmpty()) return emptyList()
        val args = buildJsonObject {
            put("owner", repository[0])
            put("repo", repository[1])
            put("commit_sha", evidence.sha)
            put("action", "ranges")
            put(
                "ranges",
                JsonArray(
                    paths.map { path ->
                        buildJsonObject {
                            put("path", path)
                            put("start_line", 1)
                            put("max_lines", 128)
                        }
                    }
                )
            )
        }
        val connection = preparation.text("tool").substringAfter("__", "")
        val reader = tools.singleOrNull { tool ->
            tool.modelVisible &&
                tool.name.githubOperationFamily() == "github_read" &&
                tool.name.substringAfter("__", "") == connection &&
                ToolArgumentValidator.errors(args, tool.inputSchema).isEmpty()
        } ?: return emptyList()
        if (evidence.observations.any { it.text("tool") == reader.name && it["arguments"] == args }) return emptyList()
        return listOf(ProviderEvent.ToolCall("graph-source-sample-" + GitHubEvidenceBook.digest("${preparation.text("binding")}|${evidence.sha}|${reader.name}|$args").take(24), reader.name, args))
    }

    fun qualification(receipts: List<JsonObject>): JsonObject = buildJsonObject {
        val observed = evidence(receipts)
        val state = observed?.state
        put("schema", "github.graph-qualification.v1")
        observed?.sha?.let { put("source_sha", it) }
        val graph = state?.get("graph") as? JsonObject
        val complete = observed?.indexed == true &&
            state != null &&
            !state.explicitlyIncomplete() &&
            state["qualification_scope"] != JsonPrimitive(RepositorySourcePriority.BOUNDED_SAMPLE) &&
            graph != null &&
            graph["processing_complete"] == JsonPrimitive(true) &&
            graph["coverage_complete"] == JsonPrimitive(true)
        put("graph_complete", complete)
        observed?.preparation?.mapSource()?.let { put("map_source", it) }
        observed?.job?.let { job ->
            job.text("state").takeIf { it in pendingJobStates || it in setOf("COMPLETED", "FAILED", "CANCELLED") }?.let { put("index_state", it) }
            listOf("queue_reason", "recovery_action", "error_code").forEach { key ->
                job.text(key).takeIf { it.matches(Regex("[A-Z][A-Z0-9_]{0,79}")) }?.let { put(key, it) }
            }
            listOf("completed_files", "total_files", "generation").forEach { key ->
                (job[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it >= 0 }?.let { put(key, it) }
            }
        }
        put("bounded_graph_sample_complete", observed?.indexed == true && state?.get("qualification_scope") == JsonPrimitive(RepositorySourcePriority.BOUNDED_SAMPLE))
        put("targeted_source_requires_full_index", state?.get("index_required_for_targeted_read") != JsonPrimitive(false))
        put("compiler_execution_inferred_from_graph", false)
        put("test_execution_inferred_from_graph", false)
        put("proof_boundaries", "Tree enumeration, source loading, graph analysis, compiler execution and executed tests require their own observations.")
    }

    fun available(tools: List<AgentToolDefinition>, receipts: List<JsonObject>, bounded: Boolean = false): List<ProviderEvent.ToolCall> {
        val evidence = evidence(receipts) ?: return emptyList()
        if (sharingBlocked(evidence)) return emptyList()
        // A failed index can have changed remote state. Only an independently
        // successful status reconciliation may unlock a subsequent preparation.
        // Read status once; never turn a missing mutation response into a replay.
        if (evidence.preparation?.action() == "index" && evidence.preparation["success"] != JsonPrimitive(true)) {
            val args = JsonObject(buildJsonObject { put("action", "status") } + evidence.preparation.sourceArguments())
            val tool = tools.singleOrNull {
                it.modelVisible && it.name == evidence.preparation.text("tool") && ToolArgumentValidator.errors(args, it.inputSchema).isEmpty()
            } ?: return emptyList()
            return listOf(ProviderEvent.ToolCall("graph-reconciliation-" + GitHubEvidenceBook.digest("${evidence.sha}:${tool.name}:${evidence.preparation}").take(24), tool.name, args))
        }
        val state = evidence.state ?: return emptyList()
        if (evidence.preparation?.get("success") != JsonPrimitive(true)) return emptyList()
        // An accepted background job owns its cursor. A status read, not another
        // index mutation, observes progress; stopped jobs require explicit action.
        val sources = targetedSourceReads(tools, evidence)
        if (evidence.job != null && !evidence.indexed) return sources
        val recipes = buildList {
            fun recipe(action: String, vararg fields: Pair<String, JsonElement>) {
                if (evidence.preparation.mapSource() != "gateway" && action !in phoneActions) return
                add(
                    buildJsonObject {
                        put("action", action)
                        evidence.preparation.sourceArguments().forEach { (key, value) -> put(key, value) }
                        fields.forEach { (key, value) ->
                            if (key == "options" && value is JsonObject) {
                                val bound = evidence.preparation.qualificationOptions()
                                put(key, JsonObject(bound + value))
                            } else {
                                put(key, value)
                            }
                        }
                    }
                )
            }
            val candidates = (state["qualification_candidate_paths"] as? JsonArray).orEmpty()
                .filterIsInstance<JsonPrimitive>().filter { it.isString && it.content.isWorkspacePath() }.distinct()
            if (evidence.preparation.mapSource() == "phone" &&
                state["bounded_qualification_supported"] == JsonPrimitive(true) &&
                state["qualification_scope"] != JsonPrimitive(RepositorySourcePriority.BOUNDED_SAMPLE) &&
                candidates.size in 1..RepositorySourcePriority.SAMPLE_FILES &&
                !evidence.indexed
            ) {
                recipe(
                    "index",
                    "options" to buildJsonObject {
                        put("qualification_scope", RepositorySourcePriority.BOUNDED_SAMPLE)
                        put("paths", JsonArray(candidates))
                    }
                )
                return@buildList
            }
            if (state.text("status") == "NOT_INDEXED") {
                recipe("index")
                return@buildList
            }
            if (state["has_more"] == JsonPrimitive(true)) {
                state.text("index_cursor").takeIf { it.isNotBlank() }?.let { cursor ->
                    recipe("index", "options" to buildJsonObject { put("index_cursor", cursor) })
                }
                return@buildList
            }
            if (!evidence.indexed) return@buildList
            listOf("architecture", "notes", "requirements", "wiki", "metrics", "prs").forEach { recipe(it) }
            val observations = evidence.graph.filter { it["success"] == JsonPrimitive(true) }.mapNotNull { receipt ->
                GitHubInventoryObservation.planningRoot(receipt)?.let { receipt.action() to it }
            }
            val samplePaths = (evidence.preparation.qualificationOptions()["paths"] as? JsonArray)?.toSet()
            fun sourceNodes(root: JsonObject) = (root["nodes"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                .filter { node ->
                    listOf("id", "path").all { key -> (node[key] as? JsonPrimitive)?.let { it.isString && it.content.isNotBlank() } == true } &&
                        node.text("kind") != "directory" &&
                        node["indexed"] != JsonPrimitive(false) &&
                        node.text("path").isWorkspacePath() &&
                        (samplePaths == null || node["path"] in samplePaths) &&
                        (node["commit_sha"] == null || node.text("commit_sha").equals(evidence.sha, ignoreCase = true))
                }
            val roots = observations.map { it.second }
            val architecture = observations.lastOrNull { it.first == "architecture" }?.second
            val nodes = (observations.filter { it.first == "query" }.flatMap { sourceNodes(it.second) } + roots.flatMap(::sourceNodes))
                .distinctBy { it["id"] }.sortedBy { it.text("kind") == "file" }
            val legacyPaths = (architecture?.get("communities") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                .flatMap { (it["files"] as? JsonArray).orEmpty().filterIsInstance<JsonPrimitive>() }.filter { it.isString && it.content.isNotBlank() }
            // Paged architecture returns file nodes; their immutable revision is
            // carried by the validated graph envelope, with optional node checks.
            val paths = (legacyPaths.filter { it.content.isWorkspacePath() && (samplePaths == null || it in samplePaths) } + nodes.map { it.getValue("path") }).distinct()
            // A compact context request asserts the selected SHA. Graph sampling
            // options describe the index, not the context packet's coverage.
            if (evidence.preparation.mapSource() == "phone") {
                val path = (paths + samplePaths.orEmpty()).filterIsInstance<JsonPrimitive>()
                    .firstOrNull { it.isString && it.content.length <= 2000 && it.content.isWorkspacePath() }
                if (path != null) {
                    add(
                        buildJsonObject {
                            put("action", "task_context_bundle")
                            put("map_source", "phone")
                            put("query", path)
                            put(
                                "options",
                                buildJsonObject {
                                    put("commit_sha", evidence.sha)
                                    put("response_detail", "compact")
                                    put("budget_bytes", 8192)
                                }
                            )
                        }
                    )
                }
            }
            val lastInspection = evidence.graph.lastOrNull { it.action() == "unreachable" }
            val sourcePage = lastInspection?.let { reachabilityPage(it) }
            if (lastInspection != null && sourcePage != null && sourcePage["has_more"] == JsonPrimitive(true)) {
                val next = sourcePage.pageCursor("next_cursor")
                if (next != null && hasPageStart(lastInspection, sourcePage, evidence.graph)) {
                    val options = (lastInspection["arguments"] as JsonObject).getValue("options") as JsonObject
                    recipe("unreachable", "options" to JsonObject(options + ("result_cursor" to next)))
                }
            } else {
                paths.filterIsInstance<JsonPrimitive>().firstOrNull { it.isString && it.content.endsWith(".py") }?.let { path ->
                    recipe("unreachable", "options" to buildJsonObject { put("paths", JsonArray(listOf(path))) })
                }
            }
            paths.firstOrNull()?.let { path ->
                recipe(
                    "query",
                    "query" to path,
                    "options" to buildJsonObject {
                        put("limit", 8)
                        put("depth", 1)
                    }
                )
            }
            // A relationship probe on a symbol without relationships returns nothing and shows nothing.
            // Take one that an observed call links in the direction that the probe follows.
            val calls = observedCalls(observations.map { it.second }, evidence.sha)
            nodes.firstOrNull()?.get("id")?.let { symbol ->
                recipe("node", "symbol" to symbol)
                recipe("callers", "symbol" to (calls.firstOrNull()?.get("target") ?: symbol))
                recipe("callees", "symbol" to (calls.firstOrNull()?.get("source") ?: symbol))
                recipe("impact", "symbol" to (calls.firstOrNull()?.get("target") ?: symbol))
            }
            val ids = nodes.mapNotNull { it["id"] }.toSet()
            // Architecture depends_on edges aggregate file relationships. Only
            // actual query/traversal relationships can supply a direct path probe.
            observations.filter { it.first in setOf("query", "node", "callers", "callees", "impact", "path") }
                .sortedBy { it.first != "query" }.flatMap { (_, root) -> (root["edges"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>() }
                .filter { it.text("relation") != "depends_on" }.sortedBy { it.text("relation") == "contains" }
                .firstOrNull { it["source"] in ids && it["target"] in ids && it["source"] != it["target"] }?.let { edge ->
                    recipe(
                        "path",
                        "options" to buildJsonObject {
                            put("source", edge.getValue("source"))
                            put("target", edge.getValue("target"))
                            put("depth", 2)
                        }
                    )
                }
            // A real source dependency supplies an inspected contract pair. The
            // result remains a source-level candidate, never protocol/test proof.
            val knownPaths = paths.toSet()
            val legacyContract = (architecture?.get("dependencies") as? JsonObject).orEmpty().entries.firstNotNullOfOrNull { (consumer, targets) ->
                if (JsonPrimitive(consumer) !in knownPaths) return@firstNotNullOfOrNull null
                (targets as? JsonArray).orEmpty().firstOrNull { it in knownPaths && it != JsonPrimitive(consumer) }?.let { producer ->
                    buildJsonObject {
                        put("producer", producer)
                        put("consumer", consumer)
                    }
                }
            }
            val filePaths = architecture?.let(::sourceNodes).orEmpty().associate { it.getValue("id") to it.getValue("path") }
            val pagedContract = (architecture?.get("edges") as? JsonArray).orEmpty().filterIsInstance<JsonObject>().firstNotNullOfOrNull { edge ->
                if (edge.text("relation") != "depends_on") return@firstNotNullOfOrNull null
                val consumer = filePaths[edge["source"]] ?: return@firstNotNullOfOrNull null
                val producer = filePaths[edge["target"]]?.takeIf { it != consumer } ?: return@firstNotNullOfOrNull null
                buildJsonObject {
                    put("producer", producer)
                    put("consumer", consumer)
                }
            }
            (legacyContract ?: pagedContract)?.let { recipe("contracts", "options" to it) }
            evidence.observations.asReversed().firstNotNullOfOrNull { receipt ->
                val args = receipt["arguments"] as? JsonObject ?: return@firstNotNullOfOrNull null
                if (receipt["success"] != JsonPrimitive(true) || receipt.text("tool").githubOperationFamily() != "github_ci" || args.text("action") != "logs" || args.text("expected_head_sha") != evidence.sha) return@firstNotNullOfOrNull null
                val root = GitHubInventoryObservation.planningRoot(receipt) ?: return@firstNotNullOfOrNull null
                (root["excerpts"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().map { it.text("text") }.joinToString("\n")
                    .takeIf { it.isNotBlank() }?.take(24000)
            }?.let { recipe("diagnose", "options" to buildJsonObject { put("log", it) }) }
        }
        // One issued continuation per read in the accepted sample. Any prior
        // attempt consumes this slot, including a failed or interrupted page.
        val pages = if (bounded && evidence.indexed && evidence.preparation.mapSource() == "phone") {
            evidence.graph.groupBy { it.action() }.values.mapNotNull { attempts ->
                val first = attempts.singleOrNull() ?: return@mapNotNull null
                if (first.qualificationOptions() != evidence.preparation.qualificationOptions()) return@mapNotNull null
                phonePage(first)
            }
        } else {
            emptyList()
        }
        return sources + (recipes + pages).mapNotNull { args ->
            val tool = tools.firstOrNull {
                it.modelVisible && it.name == evidence.preparation.text("tool") && ToolArgumentValidator.errors(args, it.inputSchema).isEmpty()
            } ?: return@mapNotNull null
            val prior = evidence.graph.filter { it.text("tool") == tool.name && it.action() == args.text("action") }
            val options = args["options"] as? JsonObject
            val continuation = when (args.text("action")) {
                "index" -> options?.get("index_cursor") != null
                "unreachable" -> options?.pageCursor("result_cursor") != null
                else -> args in pages
            }
            if (prior.any { (it["arguments"] as? JsonObject)?.minus("map_source") == args - "map_source" } || !continuation && prior.isNotEmpty()) return@mapNotNull null
            ProviderEvent.ToolCall("graph-preparation-" + GitHubEvidenceBook.digest("${evidence.sha}:${tool.name}:$args").take(24), tool.name, args)
        }
    }

    private val phonePages = setOf("architecture", "query", "metrics", "impact", "callers", "callees")
    private val pageCursorPattern = Regex("phone(-query)?-v1:[a-f0-9]{24}:([a-f0-9]{24}):([0-9]{1,9})(?::([0-9]{1,9}))?")

    /** A genuine first page binds the source, exact query and both advancing offsets.
     * PhoneRepositoryGraph rechecks the current snapshot before serving that cursor. */
    private fun phonePage(receipt: JsonObject): JsonObject? {
        val action = receipt.action()
        if (action !in phonePages || receipt.completedSource() != "phone" || receipt.mapSource() != "phone") return null
        val args = receipt["arguments"] as? JsonObject ?: return null
        val options = args["options"] as? JsonObject ?: return null
        if (options.keys.any { it !in setOf("paths", "qualification_scope", "limit", "depth") }) return null
        val root = receipt["result"] as? JsonObject ?: return null
        val graph = root["graph"] as? JsonObject ?: return null
        val execution = receipt["execution"] as? JsonObject ?: return null
        if (root["has_more"] != JsonPrimitive(true) ||
            root["result_offset"] != JsonPrimitive(0) ||
            graph["source"] != JsonPrimitive("phone") ||
            GitHubInventoryQuery.commitSha(graph["commit_sha"]) == null ||
            graph.text("repository").isBlank() ||
            graph["commit_sha"] != execution["source_head_sha"] ||
            graph["repository"] != execution["repository_scope"] ||
            graph.text("branch").isBlank() ||
            root["source_current"] == JsonPrimitive(false) ||
            root["selected_task_changed_during_operation"] == JsonPrimitive(true) ||
            !qualifiedSample(root, receipt) ||
            !qualifiedSample(graph, receipt)
        ) {
            return null
        }
        val cursor = root.text("next_cursor")
        val parts = pageCursorPattern.matchEntire(cursor)?.groupValues ?: return null
        val query = action == "query"
        if (query != parts[1].isNotEmpty() || query != parts[4].isNotEmpty()) return null
        val pinned = JsonObject(options + (args - "options" - "map_source") + mapOf("ref" to graph.getValue("branch"), "commit_sha" to graph.getValue("commit_sha")))
        if (parts[2] != PhoneRepositoryGraph.queryIdentity(pinned)) return null
        val nodes = (root["nodes"] as? JsonArray)?.size ?: return null
        val count = (root["total_matches"] as? JsonPrimitive)?.intOrNull ?: return null
        if (nodes != parts[3].toInt() || nodes > count) return null
        if (query) {
            val edges = (root["edges"] as? JsonArray)?.size ?: return null
            val links = (root["total_links"] as? JsonPrimitive)?.intOrNull ?: return null
            if (root["edge_result_offset"] != JsonPrimitive(0) || edges != parts[4].toInt() || edges > links || nodes + edges == 0 || nodes == count && edges == links) return null
        } else if (nodes == 0 || nodes == count) {
            return null
        }
        return JsonObject(args + mapOf("map_source" to JsonPrimitive("phone"), "options" to JsonObject(options + ("result_cursor" to JsonPrimitive(cursor)))))
    }

    fun incomplete(action: String, receipt: JsonObject): Boolean = incomplete(action, receipt, emptyList())

    fun incomplete(action: String, receipt: JsonObject, receipts: List<JsonObject>): Boolean {
        if (action == "status" || receipt["success"] != JsonPrimitive(true)) return false
        val root = GitHubInventoryObservation.planningRoot(receipt) ?: return action == "unreachable"
        if (action == "unreachable") {
            val page = reachabilityPage(receipt) ?: return true
            return page["has_more"] != JsonPrimitive(false) || !hasPageStart(receipt, page, receipts)
        }
        val job = root["index_job"] as? JsonObject
        val bounded = root["qualification_scope"] == JsonPrimitive(RepositorySourcePriority.BOUNDED_SAMPLE)
        val incompleteScope = if (bounded) !qualifiedSample(root, receipt) else root.explicitlyIncomplete()
        val unfinishedJob = job != null && job.text("state") != "COMPLETED"
        val incomplete = root.text("status") == "NOT_INDEXED" ||
            (action == "index" && (root["has_more"] != JsonPrimitive(false) || incompleteScope || unfinishedJob))
        if (!incomplete || action != "index" || job == null || job.text("id").isBlank()) return incomplete
        val generation = (job["generation"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it > 0 } ?: return true
        val graph = evidence(receipts, receipt)?.graph ?: return true
        val original = graph.indexOf(receipt).takeIf { it >= 0 } ?: return true
        val observed = graph.drop(original + 1).lastOrNull { it.action() == "status" && it["success"] == JsonPrimitive(true) }
            ?.let(GitHubInventoryObservation::planningRoot) ?: return true
        val completed = observed["index_job"] as? JsonObject ?: return true
        return completed["id"] != job["id"] ||
            completed["generation"] != JsonPrimitive(generation) ||
            completed["state"] != JsonPrimitive("COMPLETED") ||
            observed["has_more"] != JsonPrimitive(false) ||
            observed.explicitlyIncomplete()
    }

    /** A selected repository is already known; distinguish graph preparation from missing source selectors. */
    fun blocker(action: String, receipts: List<JsonObject>): GitHubCriterionBlocker? {
        if (action == "status") return null
        val evidence = evidence(receipts) ?: return GitHubCriterionBlocker.REPOSITORY_INPUT_REQUIRED
        if (evidence.preparation == null) return GitHubCriterionBlocker.GRAPH_INDEX_REQUIRED
        if (evidence.preparation["success"] != JsonPrimitive(true)) return GitHubCriterionBlocker.GRAPH_INDEX_UNCONFIRMED
        if (evidence.job != null && !evidence.indexed) return GitHubCriterionBlocker.CONTINUATION_REQUIRED
        if (evidence.state?.text("status") == "NOT_INDEXED") {
            return if (evidence.graph.any { it.action() == "index" }) GitHubCriterionBlocker.GRAPH_INDEX_UNCONFIRMED else GitHubCriterionBlocker.GRAPH_INDEX_REQUIRED
        }
        if (!evidence.indexed) return GitHubCriterionBlocker.CONTINUATION_REQUIRED
        return if (action in setOf("query", "node", "callers", "callees", "path", "impact", "contracts", "diff", "diagnose", "unreachable")) GitHubCriterionBlocker.GRAPH_INPUT_REQUIRED else null
    }

    fun requiredInputs(action: String, receipts: List<JsonObject>): List<String> {
        val evidence = evidence(receipts) ?: return listOf("Trusted selected repository status with the exact immutable commit SHA and task binding")
        if (sharingBlocked(evidence)) return listOf(GatewayGraphSharing.GUIDANCE)
        if (action == "status") return listOf("Authorized graph status for the selected repository, branch and immutable revision")
        if (evidence.preparation == null) return listOf("Successful repository_graph status for the selected revision before preparing its index")
        if (evidence.preparation["success"] != JsonPrimitive(true)) return listOf("Resolve the recorded graph admission or transport failure; reconcile an uncertain index with status on the same gateway before continuing")
        if (evidence.job != null && !evidence.indexed) {
            return listOf("Observe the saved indexing job on the same gateway and revision; let active work finish, or explicitly resume a paused job. Do not send another index batch while that job owns the cursor.")
        }
        if (evidence.state?.text("status") == "NOT_INDEXED") {
            return if (evidence.graph.any { it.action() == "index" }) {
                listOf("The index attempt is unconfirmed and status has not proved progress; reconcile the retained checkpoint on the original gateway before retrying")
            } else {
                listOf("Build the selected revision's graph with repository_graph action=index through its checkpoint gate")
            }
        }
        if (!evidence.indexed && evidence.state?.get("qualification_scope") == JsonPrimitive(RepositorySourcePriority.BOUNDED_SAMPLE)) {
            return listOf("The named source sample is not fully qualified. Inspect its failed or partial files and continue only its own issued cursor; full repository coverage is a separate result.")
        }
        if (!evidence.indexed) return listOf("Continue the exact observed index_cursor until has_more=false, within the retained call budget and cleanup reserve")
        return when (action) {
            "diff" -> listOf("A distinct exact base_sha whose graph is already indexed under the same repository, branch and gateway principal; selecting a different revision is not an automatic smoke-test action")
            "diagnose" -> listOf("A non-empty bounded log excerpt from the selected revision's observed job; synthetic failure text cannot establish diagnostic coverage")
            "unreachable" -> listOf("An indexed Python source path on the selected Gateway revision")
            "contracts" -> listOf("Two indexed source paths with an observed dependency to inspect as the producer and consumer")
            "task_context_bundle" -> listOf("A qualified source path on the phone map at the selected immutable commit")
            "query" -> listOf("An indexed source path observed in graph architecture")
            "node", "callers", "callees", "impact" -> listOf("An exact node ID observed in a successful query of this repository revision")
            "path" -> listOf("Two observed node IDs joined by an edge in this repository revision")
            "note", "federated", "provider" -> listOf("Separately authorized graph write or configuration inputs; the integration read planner does not infer these")
            else -> emptyList()
        }
    }

    /** Missing source keeps the phone default; only a bound native uncertainty receipt proves a legacy Gateway attempt. */
    private fun JsonObject.pageCursor(key: String): JsonPrimitive? =
        (get(key) as? JsonPrimitive)?.takeIf { it.isString && it.content.length in 1..512 && it.content.all { c -> c.isLetterOrDigit() || c == '-' || c == '_' } }

    private fun reachabilityPage(receipt: JsonObject): JsonObject? {
        if (receipt["trusted"] != JsonPrimitive(true) ||
            receipt["success"] != JsonPrimitive(true) ||
            receipt["repository_role"] == JsonPrimitive("READ_SOURCE") ||
            receipt["verification_eligible"] == JsonPrimitive(false) ||
            receipt.action() != "unreachable" ||
            receipt.mapSource() != "gateway"
        ) {
            return null
        }
        val options = (receipt["arguments"] as? JsonObject)?.get("options") as? JsonObject ?: return null
        val path = (options["paths"] as? JsonArray)?.singleOrNull() as? JsonPrimitive ?: return null
        if (!path.isString || ("result_cursor" in options && options.pageCursor("result_cursor") == null)) return null
        val page = GitHubInventoryObservation.planningRoot(receipt) ?: return null
        return page.takeIf {
            it.text("status") == "ANALYZED" &&
                it["path"] == path &&
                it["stale"] == JsonPrimitive(false) &&
                it.text("commit_sha").matches(Regex("[0-9a-f]{40}")) &&
                it.text("blob_sha").matches(Regex("[0-9a-f]{40}"))
        }
    }

    private fun hasPageStart(receipt: JsonObject, page: JsonObject, history: List<JsonObject>): Boolean {
        fun input(row: JsonObject) = ((row["arguments"] as? JsonObject)?.get("options") as? JsonObject)?.pageCursor("result_cursor")
        val target = input(receipt) ?: return true
        val reachable = mutableSetOf<JsonPrimitive?>(null)
        for (row in history) {
            if (row["binding"] != receipt["binding"] || row["repository"] != receipt["repository"] || row["tool"] != receipt["tool"]) continue
            val prior = reachabilityPage(row) ?: continue
            if (prior["has_more"] != JsonPrimitive(true) || input(row) !in reachable) continue
            if (listOf("path", "commit_sha", "blob_sha", "repository", "branch").any { prior[it] != page[it] }) continue
            val cursor = prior.pageCursor("next_cursor") ?: continue
            if (cursor == target) return true
            reachable += cursor
        }
        return false
    }

    /** The native tool resolves an omitted source at dispatch. Pin its actual
     * choice on dependent calls so a later change of default cannot move them. */
    private fun JsonObject.completedSource(): String? {
        val execution = get("execution") as? JsonObject ?: return null
        if (get("success") != JsonPrimitive(true) ||
            text("call_id").isBlank() ||
            execution.text("schema") != "gptmobile.repository-graph.v1" ||
            execution.text("phase") != "COMPLETED" ||
            execution["call_id"] != get("call_id") ||
            execution.text("action") != action()
        ) {
            return null
        }
        return execution.text("map_source").takeIf { it == "phone" || it == "gateway" }
    }

    private fun JsonObject.mapSource(): String? {
        val arguments = get("arguments") as? JsonObject ?: return null
        val execution = get("execution") as? JsonObject
        if (get("success") == JsonPrimitive(true) && execution?.text("schema") == "gptmobile.repository-graph.v1" && "map_source" in execution) {
            val source = completedSource() ?: return null
            return source.takeIf { "map_source" !in arguments || arguments["map_source"] == JsonPrimitive(source) }
        }
        return when (arguments["map_source"]) {
            JsonPrimitive("phone") -> "phone"
            JsonPrimitive("gateway") -> "gateway"
            null -> if (ownsPendingGatewayIndex()) "gateway" else "phone"
            else -> null
        }
    }

    private fun JsonObject.sourceArguments(): Map<String, JsonElement> {
        val source = mapSource() ?: return emptyMap()
        val selected = if (source == "gateway" || completedSource() != null || (get("arguments") as? JsonObject)?.containsKey("map_source") == true) {
            mapOf("map_source" to JsonPrimitive(source))
        } else {
            emptyMap()
        }
        val qualification = qualificationOptions()
        return if (qualification.isEmpty()) selected else selected + ("options" to qualification)
    }

    private fun JsonObject.qualificationOptions(): JsonObject {
        if (mapSource() != "phone") return JsonObject(emptyMap())
        val options = (get("arguments") as? JsonObject)?.get("options") as? JsonObject ?: return JsonObject(emptyMap())
        return if (options["qualification_scope"] == JsonPrimitive(RepositorySourcePriority.BOUNDED_SAMPLE)) {
            JsonObject(options.filterKeys { it in setOf("qualification_scope", "paths") })
        } else {
            JsonObject(emptyMap())
        }
    }

    private fun qualifiedSample(root: JsonObject, receipt: JsonObject?): Boolean {
        if (receipt?.mapSource() != "phone" || root["qualification_complete"] != JsonPrimitive(true)) return false
        val expected = receipt.qualificationOptions()["paths"] as? JsonArray ?: return false
        val observed = root["qualification_paths"] as? JsonArray ?: return false
        return expected.size in 1..RepositorySourcePriority.SAMPLE_FILES &&
            expected.size == observed.size &&
            expected.distinct().size == expected.size &&
            expected.toSet() == observed.toSet() &&
            expected.all { it is JsonPrimitive && it.isString && it.content.isWorkspacePath() }
    }

    private val relationshipActions = setOf("callers", "callees", "impact")

    /** Calls that a query or traversal of this revision returned, with both ends named. */
    private fun observedCalls(roots: List<JsonObject>, revision: String): List<JsonObject> = roots
        .flatMap { (it["edges"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>() }
        .filter { edge ->
            edge.text("relation") == "call_candidate" &&
                listOf("source", "target").all { key -> (edge[key] as? JsonPrimitive)?.let { it.isString && it.content.isNotBlank() } == true } &&
                edge["source"] != edge["target"] &&
                (edge["source_sha"] == null || edge.text("source_sha").equals(revision, ignoreCase = true))
        }

    /** An empty relationship answer proves nothing while an earlier read had named a symbol with calls. */
    private fun emptyRelationshipProbe(action: String, receipt: JsonObject, result: JsonObject, context: JsonObject, history: List<JsonObject>): Boolean {
        if (action !in relationshipActions || (result["edges"] as? JsonArray).orEmpty().isNotEmpty()) return false
        val earlier = history.takeWhile { it !== receipt }.filter {
            it["success"] == JsonPrimitive(true) &&
                it["binding"] == receipt["binding"] &&
                it["repository"] == receipt["repository"] &&
                it.text("tool").githubOperationFamily() == "repository_graph" &&
                it.completedSource() == "phone"
        }
        return observedCalls(earlier.mapNotNull { it["result"] as? JsonObject }, context.text("commit_sha")).isNotEmpty()
    }

    /** The answer came from the map on this phone, not from a Gateway. */
    internal fun answeredByPhone(receipt: JsonObject): Boolean = receipt.completedSource() == "phone"

    /** A complete operation on a named sample never certifies a full repository index. */
    fun completedSampleOperation(action: String, receipt: JsonObject, context: JsonObject, history: List<JsonObject>): Boolean {
        if (action !in phoneActions ||
            action in setOf("status", "task_context_bundle") ||
            receipt.text("tool").githubOperationFamily() != "repository_graph" ||
            receipt.action() != action ||
            receipt["trusted"] != JsonPrimitive(true) ||
            receipt["verification_eligible"] == JsonPrimitive(false) ||
            receipt["repository_role"] == JsonPrimitive("READ_SOURCE") ||
            receipt["binding"] != context["binding"] ||
            receipt["repository"] != context["repository"] ||
            receipt.completedSource() != "phone"
        ) {
            return false
        }
        val execution = receipt["execution"] as? JsonObject ?: return false
        if (execution["repository_scope"] != context["repository"] ||
            execution["source_head_sha"] != context["commit_sha"] ||
            listOf("index_outcome_unknown", "current_index_outcome_unknown", "requires_reconciliation").any { execution[it] == JsonPrimitive(true) }
        ) {
            return false
        }
        val result = receipt["result"] as? JsonObject ?: return false
        val graph = result["graph"] as? JsonObject ?: return false
        val args = receipt["arguments"] as? JsonObject ?: return false
        if (emptyRelationshipProbe(action, receipt, result, context, history)) return false
        val following = (args["options"] as? JsonObject)?.containsKey("result_cursor") == true
        if (following) {
            val start = history.takeWhile { it !== receipt }.lastOrNull {
                it["tool"] == receipt["tool"] && it.action() == action && it["binding"] == receipt["binding"] && it["repository"] == receipt["repository"]
            } ?: return false
            val first = start["result"] as? JsonObject ?: return false
            val firstGraph = first["graph"] as? JsonObject ?: return false
            if (listOf("repository", "branch", "commit_sha", "tree_sha").any { firstGraph[it] != graph[it] }) return false
            if (start["verification_eligible"] == JsonPrimitive(false) || start["repository_role"] == JsonPrimitive("READ_SOURCE") || phonePage(start) != args) return false
            if (listOf("total_matches", "total_links").any { result[it] != first[it] }) return false
            // The map of a real repository has thousands of rows. The sample owes one following page that
            // starts where the first one ended, not the end of the list.
            fun continued(field: String, offset: String, total: String): Int? {
                val base = (first[field] as? JsonArray)?.size ?: return null
                val size = (result[field] as? JsonArray)?.size ?: return null
                val all = (result[total] as? JsonPrimitive)?.intOrNull ?: return null
                return size.takeIf { result[offset] == JsonPrimitive(base) && base + size <= all && (size > 0 || base == all) }
            }
            val nodes = continued("nodes", "result_offset", "total_matches") ?: return false
            val edges = if (action == "query") continued("edges", "edge_result_offset", "total_links") ?: return false else 0
            if (nodes + edges == 0) return false
        }
        return graph["repository"] == context["repository"] &&
            graph["branch"] == context["branch"] &&
            graph["commit_sha"] == context["commit_sha"] &&
            graph["source"] == JsonPrimitive("phone") &&
            graph["processing_complete"] == JsonPrimitive(true) &&
            graph["graph_truncated"] == JsonPrimitive(false) &&
            (following || result["has_more"] == JsonPrimitive(false) && result["query_page_complete"] != JsonPrimitive(false)) &&
            result["source_current"] != JsonPrimitive(false) &&
            result["selected_task_changed_during_operation"] != JsonPrimitive(true) &&
            (result.text("status") == "INDEXED" || action == "index" && result.text("status") == "PARTIALLY_INDEXED") &&
            listOf(result, graph).all { it["qualification_scope"] == JsonPrimitive(RepositorySourcePriority.BOUNDED_SAMPLE) && qualifiedSample(it, receipt) }
    }

    private fun JsonObject.ownsPendingGatewayIndex(): Boolean {
        if (get("trusted") != JsonPrimitive(true) || get("verification_eligible") == JsonPrimitive(false) || text("tool").githubOperationFamily() != "repository_graph") return false
        if (listOf("binding", "repository", "branch", "call_id").any { text(it).isBlank() }) return false
        val arguments = get("arguments") as? JsonObject ?: return false
        val execution = get("execution") as? JsonObject ?: return false
        return execution["schema"] == JsonPrimitive("gptmobile.repository-graph.v1") &&
            execution["call_id"] == get("call_id") &&
            execution["map_source"] in setOf(null, JsonPrimitive("gateway")) &&
            execution["action"] == arguments["action"] &&
            arguments.text("action") in setOf("index", "status", "query", "node", "callers", "callees", "path", "impact", "architecture", "diff", "diagnose", "contracts", "prs", "note", "notes", "requirements", "wiki", "metrics", "federated", "provider", "unreachable") &&
            execution["index_outcome_unknown"] == JsonPrimitive(true) &&
            execution.text("graph_index_attempt_hash").matches(Regex("[a-f0-9]{64}"))
    }

    private fun JsonObject.action() = (get("arguments") as? JsonObject)?.text("action").orEmpty()
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
