package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Bounded, source-pinned retrieval. Documents and commands are data; this class never executes them. */
object GitHubTaskContextBundle {
    const val SCHEMA = "repository.task_context.v1"
    const val VERSION = 13
    const val FEATURE_MAP = "docs/architecture/feature-map.json"
    internal const val MAX_SYMBOL_CATALOG_BYTES = 1024 * 1024
    private const val MAX_MANIFEST_BYTES = 512 * 1024
    private const val MAX_FILE_BYTES = 2 * 1024 * 1024
    private val sha = Regex("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}")

    /** Small profiles receive ranked path pointers only. Source still requires an authorized read. */
    internal fun cachedPathHints(repository: String, ref: String, commit: String, tree: JsonObject?, query: String): JsonObject {
        val candidates = mutableListOf<JsonPrimitive>()
        fun packet() = buildJsonObject {
            put("repository", repository)
            put("branch", ref)
            put("commit_sha", commit)
            put("source_sha", commit)
            put("source_read_candidates", JsonArray(candidates.toList()))
        }
        val queryTerms = terms(query.take(2048), 32)
        if (tree == null || queryTerms.isEmpty()) return packet()
        val entries = (tree["tree"] as? JsonArray).orEmpty().asSequence().filterIsInstance<JsonObject>()
            .filter { it["type"] == JsonPrimitive("blob") && it["mode"] !in setOf(JsonPrimitive("120000"), JsonPrimitive("160000")) }
            .toList()
        val paths = entries.mapNotNull { (it["path"] as? JsonPrimitive)?.contentOrNull?.takeIf(::validPath) }
        val incidents = RepositorySourcePriority.resolve(paths, RepositorySourcePriority.requestPaths(query.take(2048)), tree["truncated"] != JsonPrimitive(true)).toSet()
        val related = RepositorySourcePriority.companions(paths, incidents).toSet()
        val ranked = entries.asSequence()
            .mapNotNull { entry ->
                val path = (entry["path"] as? JsonPrimitive)?.contentOrNull?.takeIf(::validPath) ?: return@mapNotNull null
                val matches = pathTerms(path).intersect(queryTerms).size
                val score = matches + when {
                    path in incidents -> 200
                    query.contains(path, ignoreCase = true) -> 100
                    path in related -> 50
                    else -> 0
                }
                (path to score).takeIf { score > 0 }
            }.sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })
        for ((path) in ranked) {
            candidates.add(JsonPrimitive(path))
            if (packet().toString().toByteArray(Charsets.UTF_8).size > 640) candidates.removeAt(candidates.lastIndex)
            if (candidates.size == 4) break
        }
        return packet()
    }

    /** Local tree pointers survive the foreground deadline without waiting for a cold blob. */
    internal fun lexicalPlan(repository: String, ref: String, commit: String, tree: JsonObject, query: String, budgetBytes: Int, variant: GitHubContextVariant): JsonObject {
        val hints = cachedPathHints(repository, ref, commit, tree, query)
        val paths = (hints["source_read_candidates"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        val entries = (tree["tree"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val byPath = entries.associateBy { it.text("path") }
        val candidates = paths.mapNotNull { byPath[it] }.filter { it.text("sha").matches(sha) }.map { entry ->
            val path = entry.text("path")
            val start = requestedLine(path, query) { name -> tree["truncated"] != JsonPrimitive(true) && entries.none { it.text("path") != path && it.text("path").substringAfterLast('/') == name } } ?: 1
            buildJsonObject {
                put("path", path)
                put("blob_sha", entry.text("sha"))
                put("start_line", start)
                put("end_line", start + 63)
                put("source_loaded", false)
                put("read_required", true)
                put("deferred_reason", "BACKGROUND_HYDRATION_REQUIRED")
            }
        }
        return GitHubTaskContextPacket.fit(
            buildJsonObject {
                put("schema", SCHEMA)
                put("version", VERSION)
                put("repository", repository)
                put("branch", ref.take(256))
                put("source_sha", commit)
                put("commit_sha", commit)
                put("source_identity_kind", "GIT_COMMIT")
                put("variant", variant.name)
                put("delivery_status", "PREPARED")
                put("selected_ranges", JsonArray(emptyList()))
                put("source_read_candidates", JsonArray(candidates))
                put("source_complete", false)
                put("source_completeness_scope", "LEXICAL_PLAN_ONLY")
                put("hydration_resumable", candidates.isNotEmpty())
                put("hydration_state", "AWAITING_AUTHORIZED_BACKGROUND_SCHEDULING")
                put("automatic_retry", false)
                put("preparation_target_ms", 500)
                put("source_hydration_mode", "CACHED_FIRST_BACKGROUND")
                put(
                    "coverage",
                    buildJsonObject {
                        put("tree_complete", tree["truncated"] != JsonPrimitive(true))
                        put("loaded_files", 0)
                        put("selection_only", true)
                    }
                )
            },
            budgetBytes
        )
    }

    suspend fun build(
        repository: String,
        sourceSha: String,
        ref: String,
        files: List<GitHubContextFile>,
        query: String,
        variant: GitHubContextVariant = GitHubContextVariant.TASK,
        budgetBytes: Int = 12_000,
        treeComplete: Boolean = true,
        load: suspend (String) -> GitHubContextSource?,
        localRanker: (suspend (String, Map<String, String>) -> Map<String, Double>?)? = null,
        sourceIdentityKind: String = "GIT_COMMIT",
        indexedFiles: Int? = null,
        localRankingFallback: String? = null,
        readState: ((String) -> GitHubContextReadState?)? = null,
        verbose: Boolean = false,
        candidateRanker: (suspend (String, Collection<GitHubContextFile>, Map<String, Double>) -> Map<String, Double>?)? = null,
        lexicalRanker: (suspend (String, Collection<GitHubContextFile>, Set<String>, Set<String>, Set<String>) -> Pair<Map<String, Double>, JsonObject>)? = null
    ): JsonObject {
        require(repository.length <= 201 && repository.split('/').let { it.size == 2 && it.all(String::isNotBlank) }) { "Repository context requires owner/name." }
        require(sourceIdentityKind in setOf("GIT_COMMIT", "FROZEN_FIXTURE_MANIFEST"))
        val sourcePattern = if (sourceIdentityKind == "GIT_COMMIT") Regex("[a-fA-F0-9]{40}") else Regex("[a-fA-F0-9]{64}")
        require(sourceSha.matches(sourcePattern)) { "Repository context requires an immutable identity matching its source kind." }
        val started = System.nanoTime()
        val budget = budgetBytes.coerceAtMost(64_000)
        if (budget < GitHubTaskContextPacket.MIN_BYTES) throw GitHubReadValidation("OUTPUT_LIMIT", buildJsonObject { put("remaining_tool_bytes", budget.coerceAtLeast(0)) })
        val boundedQuery = query.take(6000)
        val explicitlyNamed = if (files.size > 20_000) files.asSequence().filter { it.path.isNotEmpty() && it.path in boundedQuery }.take(20).toList() else emptyList()
        val accepted = (explicitlyNamed.asSequence() + files.asSequence())
            .filter { validPath(it.path) && it.blobSha.matches(sha) && it.size in 0..MAX_FILE_BYTES.toLong() }
            .distinctBy { it.path }.take(20_000).associateBy { it.path }
        val queryTerms = terms(boundedQuery)
        val incidentPaths = RepositorySourcePriority.resolve(accepted.keys, RepositorySourcePriority.requestPaths(boundedQuery), treeComplete && files.size <= 20_000).toSet()
        val incidentCompanions = RepositorySourcePriority.companions(accepted.keys, incidentPaths).toSet()
        val loaded = linkedMapOf<String, GitHubContextSource>()
        val missing = linkedSetOf<String>()
        val readStates = linkedMapOf<String, GitHubContextReadState>()
        var attempted = 0
        var unavailableCount = 0
        suspend fun source(path: String): GitHubContextSource? {
            loaded[path]?.let { return it }
            if (path in missing) return null
            val entry = accepted[path] ?: return null
            if (attempted >= 20) {
                missing += path
                readStates[path] = GitHubContextReadState.SOURCE_READ_LIMIT
                unavailableCount++
                return null
            }
            currentCoroutineContext().ensureActive()
            attempted++
            val value = try {
                taskContextPhase(PhoneTaskContextPhase.SOURCE_LOAD) { load(path) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // Identity/authorization errors remain hard failures. Only a missing selected
                // immutable source can be represented as absent evidence by the loader.
                throw failure
            }
            if (value == null) {
                missing += path
                readStates[path] = readState?.invoke(path) ?: GitHubContextReadState.SOURCE_UNAVAILABLE
                unavailableCount++
                return null
            }
            if (value.path != path || !value.blobSha.equals(entry.blobSha, true)) {
                throw GitHubReadValidation("EVIDENCE_REVISION_MISMATCH", buildJsonObject { put("message", "Repository context source identity changed.") })
            }
            GitHubBlobContent.checkSize(value.text.toByteArray(Charsets.UTF_8).size.toLong())
            loaded[path] = value
            readStates[path] = if (value.cacheHit) GitHubContextReadState.SOURCE_REUSED else GitHubContextReadState.SOURCE_FETCHED
            return value
        }
        var manifest: JsonObject? = null
        var manifestStatus = "ABSENT"
        val selectedFeatures = mutableListOf<JsonObject>()
        val featurePaths = linkedSetOf<String>()
        val featureEntries = linkedSetOf<String>()
        val featureTests = linkedSetOf<String>().apply { addAll(incidentCompanions.filter { RepositorySourcePriority.tier(it) == 3 }) }
        val featureDocuments = linkedSetOf<String>()
        val featureDescriptions = linkedMapOf<String, String>()
        val staleManifestPaths = linkedSetOf<String>()
        if (variant != GitHubContextVariant.CURRENT && accepted[FEATURE_MAP]?.size?.let { it <= MAX_MANIFEST_BYTES } == true) {
            val raw = source(FEATURE_MAP)
            taskContextPhase(PhoneTaskContextPhase.MANIFEST_RANKING) {
                manifest = raw?.text?.takeIf { it.toByteArray(Charsets.UTF_8).size <= MAX_MANIFEST_BYTES }?.let { text ->
                    runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
                }?.takeIf { it.number("schema_version") == 1 }
                manifestStatus = if (manifest == null) "INVALID_OR_UNAVAILABLE" else "VALID"
                val fileBlobs = manifest?.get("file_blobs") as? JsonObject
                fun verifiedPath(path: String): Boolean {
                    val actual = accepted[path]
                    if (actual == null) {
                        staleManifestPaths += path
                        return false
                    }
                    val declared = (fileBlobs?.get(path) as? JsonPrimitive)?.contentOrNull
                        ?: (fileBlobs?.get(path) as? JsonObject)?.text("blob_sha")?.takeIf(String::isNotBlank)
                    if ((fileBlobs?.containsKey(path) == true && declared == null) || (declared != null && !declared.equals(actual.blobSha, true))) {
                        staleManifestPaths += path
                        return false
                    }
                    return true
                }
                val rankedFeatures = manifest?.objects("features").orEmpty().take(128).map { feature ->
                    val names = (listOf(feature.text("id"), feature.text("title")) + feature.strings("terms").take(40)).joinToString(" ")
                    val score = terms(names).intersect(queryTerms).size * 10 + feature.strings("paths").count { query.contains(it, true) } * 100
                    feature to score
                }.filter { it.second > 0 }.sortedWith(compareByDescending<Pair<JsonObject, Int>> { it.second }.thenBy { it.first.text("id") }).take(4)
                for ((feature, _) in rankedFeatures) {
                    val references = (feature.strings("paths") + feature.strings("tests") + feature.strings("documents")).distinct()
                    val verified = references.take(256).associateWith(::verifiedPath)
                    val freshness = when {
                        references.size > 256 -> "REFERENCE_LIMIT_REACHED"
                        verified.values.any { !it } -> "STALE_OR_MISSING_REFERENCES"
                        references.isEmpty() || references.any { fileBlobs?.containsKey(it) != true } -> "BLOB_BINDING_UNAVAILABLE"
                        else -> "REFERENCED_BLOBS_VERIFIED"
                    }
                    featurePaths += feature.strings("paths").take(32).filter { verified[it] == true }
                    featureTests += feature.strings("tests").take(24).filter { verified[it] == true }
                    featureDocuments += feature.strings("documents").take(8).filter { it.endsWith(".md", true) && verified[it] == true }
                    if (freshness == "REFERENCED_BLOBS_VERIFIED") {
                        val description = (listOf(feature.text("id"), feature.text("title"), feature.text("description")) + feature.strings("terms") + feature.strings("keywords")).joinToString(" ").take(1200)
                        references.filter { verified[it] == true }.forEach { path -> featureDescriptions[path] = (featureDescriptions[path].orEmpty() + " " + description).take(1600) }
                    }
                    val route = (feature["routing"] as? JsonObject)?.takeIf { metadata ->
                        freshness == "REFERENCED_BLOBS_VERIFIED" &&
                            metadata.text("entry") in feature.strings("paths") &&
                            listOf("role", "proof", "admission", "decline").all { metadata.text(it).length in 1..200 }
                    }
                    route?.let { featureEntries += it.text("entry") }
                    selectedFeatures += buildJsonObject {
                        if (route != null) {
                            put(
                                "routing",
                                buildJsonObject {
                                    for (field in listOf("role", "entry", "proof", "admission", "decline")) {
                                        put(field, route.text(field).take(if (field == "entry") 512 else 200))
                                    }
                                    put("execution_authority", false)
                                }
                            )
                        }
                        put("id", feature.text("id").take(120))
                        put("title", feature.text("title").take(200))
                        put("freshness", freshness)
                        put("invariants", json(if (freshness == "REFERENCED_BLOBS_VERIFIED") feature.strings("invariants").take(6).map { it.take(300) } else emptyList()))
                        put("commands", json(if (freshness == "REFERENCED_BLOBS_VERIFIED") feature.strings("commands").take(6).map { it.take(300) } else emptyList()))
                        put("commands_executed", false)
                    }
                }
            }
        }
        val documents = mutableListOf<JsonObject>()
        val selectedRanges = mutableListOf<JsonObject>()
        val wiring = mutableListOf<JsonObject>()
        var semanticApplied = false
        var rankingExplanation: JsonObject? = null
        val graphCandidates = linkedSetOf<String>()
        val callerCandidates = linkedSetOf<String>()
        val configurationCandidates = linkedSetOf<String>()
        if (variant in setOf(GitHubContextVariant.TASK, GitHubContextVariant.SEMANTIC)) {
            val baseCandidates = accepted.values.filter { it.path != FEATURE_MAP && !it.path.endsWith(".md", true) }
            val candidates = baseCandidates.map { entry ->
                entry.copy(documentation = (entry.documentation.take(1200) + " " + featureDescriptions[entry.path].orEmpty()).take(2400))
            }
            val indexed = lexicalRanker?.invoke(boundedQuery, baseCandidates, featurePaths, featureEntries, featureTests)
            rankingExplanation = indexed?.second
            val lexicalScores = indexed?.first ?: GitHubHybridRanking.score(boundedQuery, candidates, featurePaths, featureEntries, featureTests)
            val hybrid = if (variant == GitHubContextVariant.SEMANTIC && candidateRanker != null) {
                taskContextPhase(PhoneTaskContextPhase.SEMANTIC_RANKING) { candidateRanker(boundedQuery, candidates, lexicalScores) }
                    ?.filter { (path, score) -> path in accepted && score.isFinite() && score > 0 }
            } else {
                null
            }
            semanticApplied = !hybrid.isNullOrEmpty()
            val candidateScores = lexicalScores + hybrid.orEmpty()
            val rankedPaths = candidates.map { it.path to (candidateScores[it.path] ?: 0.0) }
                .filter { it.second > 0 || it.first in boundedQuery || it.first in incidentPaths }
                .sortedWith(compareByDescending<Pair<String, Double>> { it.first in incidentPaths }.thenByDescending { it.first in boundedQuery }.thenByDescending { it.second }.thenBy { it.first }).take(12)
            // Reserve related test slots even when implementation files dominate path ranking.
            // The loader shares one deadline. Hydrate an implementation and its test
            // before optional references or more implementation candidates consume it.
            val implementation = rankedPaths.firstOrNull { it.first !in featureTests }?.first ?: rankedPaths.firstOrNull()?.first
            val primary = (listOfNotNull(implementation) + featureTests.take(1) + rankedPaths.take(6).map { it.first } + featureTests.take(2)).distinct().take((budget / 2000).coerceIn(1, 8))
            for (path in primary) source(path)
            val sources = loaded.filterKeys { it in primary }.mapValues { it.value.text }
            val graph = taskContextPhase(PhoneTaskContextPhase.SOURCE_GRAPH) { GitHubCodeContext.build(sources, accepted.keys.toList(), sourceSha) }
            graphCandidates += graph.objects("suggested_ranges").map { it.text("path") }
            val relatedTests = primary.flatMap { GitHubSearchContext.related(it, accepted.keys.toList()).mapNotNull { value -> (value as? JsonPrimitive)?.contentOrNull } }
            featureTests += relatedTests
            for (path in (featureTests + graphCandidates).filter { it !in primary }.take(3)) source(path)
            // Expand only the selected task's neighborhood. References come from
            // previously authorized immutable blobs, never an eager repository scan.
            taskContextPhase(PhoneTaskContextPhase.SOURCE_GRAPH) {
                val preparationContext = currentCoroutineContext()
                preparationContext.ensureActive()
                val symbols = sources.flatMap { (path, text) ->
                    PhoneRepositorySourceIndex.build(path, text) { preparationContext.ensureActive() }
                        .objects("definitions").map { it.text("name") }
                }.filter { it.length > 2 && terms(it).intersect(queryTerms).isNotEmpty() }.distinct().take(12).toSet()
                callerCandidates += accepted.values.asSequence().onEach { preparationContext.ensureActive() }
                    .filter { it.path !in primary && it.references.isNotBlank() }
                    .map { it.path to it.references.lineSequence().take(2048).count(symbols::contains) }
                    .filter { it.second > 0 }.sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })
                    .take(2).map { it.first }.toList()
                preparationContext.ensureActive()
                configurationCandidates += configurationPaths(primary, accepted.keys).take(1)
                preparationContext.ensureActive()
            }
            for (path in (callerCandidates + configurationCandidates).filter { it !in loaded }.take(3)) source(path)
            val candidateSources = loaded.filter { (path, source) -> path != FEATURE_MAP && !path.endsWith(".md", true) && source.text.isNotEmpty() }
            val candidateRanges = candidateSources.mapValues { (path, source) ->
                val reason = when (path) {
                    in incidentPaths -> "INCIDENT_PATH_CANDIDATE"
                    in incidentCompanions -> "RELATED_SOURCE_CANDIDATE"
                    in featureTests -> "FEATURE_TEST"
                    in callerCandidates -> "RETAINED_LEXICAL_CALLER"
                    in configurationCandidates -> "BUILD_CONFIGURATION"
                    in featurePaths -> "FEATURE_REFERENCE"
                    in graphCandidates -> "LEXICAL_DEPENDENCY"
                    else -> if (hybrid?.get(path)?.let { it > 0 } == true && (lexicalScores[path] ?: 0.0) <= 0) "SEMANTIC_SUMMARY_MATCH" else "TASK_PATH_MATCH"
                }
                taskContextPhase(PhoneTaskContextPhase.SOURCE_RANGES) {
                    sourceRange(
                        source,
                        queryTerms,
                        reason,
                        requestedLine(path, boundedQuery) { name ->
                            treeComplete && files.size <= 20_000 && files.none { it.path != path && it.path.substringAfterLast('/') == name }
                        },
                        byteLimit = (budget.toLong() * 4 / 5 / candidateSources.size.coerceIn(1, 3)).toInt().coerceAtLeast(256)
                    )
                }
            }
            val semanticScores = (
                if (variant == GitHubContextVariant.SEMANTIC && localRanker != null && candidateSources.isNotEmpty()) {
                    taskContextPhase(PhoneTaskContextPhase.SEMANTIC_RANKING) {
                        localRanker(
                            query.take(6000),
                            candidateRanges.mapValues { (path, range) ->
                                "$path\nblob_sha=${range.text("blob_sha")} lines=${range.number("start_line")}-${range.number("end_line")}\n${range.text("excerpt") }"
                            }
                        )
                    }
                } else {
                    null
                }
                )?.filter { (path, score) -> path in candidateSources && score.isFinite() && score > 0 }
            semanticApplied = semanticApplied || !semanticScores.isNullOrEmpty()
            val selectedScores = if (semanticScores.isNullOrEmpty()) candidateScores else GitHubHybridRanking.fuse(candidateScores, semanticScores, candidateSources.keys)
            val orderedSources = candidateSources.values.sortedWith(
                compareByDescending<GitHubContextSource> { it.path in boundedQuery || candidateRanges[it.path]?.containsKey("matched_line") == true }
                    .thenByDescending { selectedScores[it.path] ?: 0.0 }.thenBy { it.path }
            )
            for (value in orderedSources) {
                selectedRanges += candidateRanges.getValue(value.path)
                wiring += wiringCandidates(value, queryTerms)
            }
        }
        // Source windows take precedence for TASK/SEMANTIC; REFERENCE retains its
        // document-only behavior. No additional calls or deadline are granted.
        if (variant != GitHubContextVariant.CURRENT) {
            val defaults = listOf("docs/architecture/repository-guide.md", "AGENTS.md", "README.md")
            val documentTerms = queryTerms - setOf("docs", "documentation", "document", "documents", "markdown")
            val matchingDocuments = accepted.keys.asSequence().filter {
                it.endsWith(".md", true) && (it.startsWith("docs/") || '/' !in it && !it.startsWith('.')) && it !in staleManifestPaths
            }.map { path ->
                val score = if (boundedQuery.contains(path, true)) 1000 else terms(path.substringBeforeLast('.')).intersect(documentTerms).size
                path to score
            }.filter { it.second > 0 }.sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })
                .take(2).map { it.first }.toList()
            val docPaths = (matchingDocuments + featureDocuments + defaults.filter { it in accepted }).distinct().take(4)
            for (path in docPaths) {
                val value = source(path) ?: continue
                if (value.text.isBlank()) continue
                documents += taskContextPhase(PhoneTaskContextPhase.SOURCE_RANGES) { documentSections(value, queryTerms).take(2) }
            }
        }
        val sourceCandidates = missing.filter { it != FEATURE_MAP && !it.endsWith(".md", true) }.take(8).map { path ->
            buildJsonObject {
                put("path", path)
                put("blob_sha", accepted.getValue(path).blobSha)
                put("source_loaded", false)
                put("deferred_reason", (readStates[path] ?: GitHubContextReadState.SOURCE_UNAVAILABLE).name)
                put("read_required", true)
                val start = requestedLine(path, boundedQuery) { name -> treeComplete && files.none { it.path != path && it.path.substringAfterLast('/') == name } } ?: 1
                put("start_line", start)
                put("end_line", start + 63)
            }
        }.toMutableList()
        val progress = readStates.entries.take(20).map { (path, state) ->
            buildJsonObject {
                put("path", path)
                put("blob_sha", accepted.getValue(path).blobSha)
                put("state", state.name)
            }
        }.toMutableList()
        val deferred = readStates.values.filter { it !in setOf(GitHubContextReadState.SOURCE_FETCHED, GitHubContextReadState.SOURCE_REUSED) }.groupingBy { it }.eachCount()
        val knownTests = featureTests.filter { it in accepted }.take(16).toMutableList()
        val referenceDigest = digest(loaded.filterKeys { it == FEATURE_MAP || it.endsWith(".md", true) }.values.joinToString("\n") { "${it.path}:${it.blobSha}" })
        val indexDigest = digest("$VERSION|${PhoneRepositoryGraph.PARSER_VERSION}|$sourceSha|" + accepted.values.joinToString("\n") { "${it.path}:${it.blobSha}" })
        fun packet(): JsonObject = buildJsonObject {
            put("schema", SCHEMA)
            put("version", VERSION)
            put("repository", repository)
            put("branch", ref.take(256))
            put("source_sha", sourceSha)
            put("commit_sha", sourceSha)
            put("source_identity_kind", sourceIdentityKind)
            put("variant", variant.name)
            put("enabled", variant != GitHubContextVariant.CURRENT)
            put("freshness", if (sourceIdentityKind == "FROZEN_FIXTURE_MANIFEST") "FROZEN_FIXTURE" else "PINNED_SOURCE")
            put("delivery_status", "PREPARED")
            put(
                "source_readiness",
                when {
                    variant == GitHubContextVariant.CURRENT -> "DISABLED"
                    selectedRanges.isNotEmpty() -> "SOURCE_WINDOWS_PREPARED"
                    documents.isNotEmpty() -> "REFERENCES_ONLY"
                    else -> "SOURCE_UNAVAILABLE"
                }
            )
            put("source_read_candidates", JsonArray(sourceCandidates))
            put("source_read_progress", JsonArray(progress))
            put("source_read_progress_total", readStates.size)
            put("source_read_progress_omitted", readStates.size - progress.size)
            put("deferred_reason_counts", buildJsonObject { deferred.forEach { (reason, count) -> put(reason.name, count) } })
            put("automatic_retry", false)
            val resumable = sourceCandidates.any { it.text("deferred_reason") in setOf("BACKGROUND_HYDRATION_REQUIRED", "PREPARATION_DEADLINE", "BLOB_READ_DEADLINE", "SOURCE_READ_LIMIT") }
            put("hydration_resumable", resumable)
            if (resumable) {
                put("hydration_state", "AWAITING_AUTHORIZED_BACKGROUND_SCHEDULING")
                put(
                    "hydration_call",
                    buildJsonObject {
                        put("name", "repository_graph")
                        put(
                            "arguments",
                            buildJsonObject {
                                put("action", "task_context_bundle")
                                put("query", boundedQuery.take(2000))
                                put(
                                    "options",
                                    buildJsonObject {
                                        put("source", sourceSha)
                                        put("target", ref.take(256))
                                        put("variant", variant.name)
                                        put("response_detail", if (verbose) "full" else "compact")
                                        put("budget_bytes", budget)
                                    }
                                )
                            }
                        )
                    }
                )
            }
            if (readState != null) put("no_progress_attempt_limit", GitHubTaskContextReadProgress.MAX_NO_PROGRESS_ATTEMPTS)
            put("reference_digest", referenceDigest)
            put("index_digest", indexDigest)
            put("parser_version", PhoneRepositoryGraph.PARSER_VERSION)
            put("manifest_status", manifestStatus)
            put("stale_manifest_paths", json(staleManifestPaths.toList()))
            put("features", JsonArray(selectedFeatures))
            put("documents", JsonArray(documents))
            put("selected_ranges", JsonArray(selectedRanges))
            put("selected_paths", json(selectedRanges.map { it.text("path") }.distinct()))
            put("test_candidates", json(knownTests))
            put("test_paths", json(knownTests))
            put("wiring_candidates", JsonArray(wiring.take(12)))
            put("semantic_applied", semanticApplied)
            put("ranking", if (semanticApplied) "BM25F_LOCAL_SUMMARY_EMBEDDINGS" else "BM25F_SOURCE_FIELDS")
            rankingExplanation?.let { put("ranking_explanation", it) }
            if (variant == GitHubContextVariant.SEMANTIC) put("semantic_scope", "BOUNDED_LOCAL_CANDIDATE_SUMMARIES_AND_SELECTED_SOURCE")
            if (variant == GitHubContextVariant.SEMANTIC && !semanticApplied) put("semantic_fallback", localRankingFallback ?: "LOCAL_RANKER_UNAVAILABLE_OR_DEFERRED")
            put("cache_hit", loaded.isNotEmpty() && loaded.values.all { it.cacheHit })
            put("cached_files", loaded.values.count { it.cacheHit })
            put("loaded_files", loaded.size)
            put("unavailable_files", unavailableCount)
            put("source_complete", unavailableCount == 0)
            put("source_completeness_scope", "ATTEMPTED_TASK_SELECTION_ONLY")
            put("missing_paths", json(missing.toList()))
            put(
                "coverage",
                buildJsonObject {
                    put("eligible_files", accepted.size)
                    put("indexed_files", indexedFiles?.let(::JsonPrimitive) ?: JsonNull)
                    put("indexed_files_basis", "RETAINED_SYMBOL_CATALOG")
                    put("loaded_files", loaded.size)
                    put("selected_files", selectedRanges.count { it["excerpt"] != null })
                    put("selected_source_bytes", selectedRanges.sumOf { it.text("excerpt").toByteArray(Charsets.UTF_8).size })
                    put("selected_source_lines", selectedRanges.filter { it["excerpt"] != null }.sumOf { (it.number("end_line") - it.number("start_line") + 1).coerceAtLeast(0) })
                    put("caller_files", selectedRanges.count { it.text("path") in callerCandidates })
                    put("configuration_files", selectedRanges.count { it.text("path") in configurationCandidates })
                    put("tree_complete", treeComplete && files.size <= 20_000)
                    put("selection_only", true)
                    put("exhaustive", false)
                    put("compiler_resolution", false)
                }
            )
            put(
                "cache",
                buildJsonObject {
                    put("cached_files", loaded.values.count { it.cacheHit })
                    put("cache_hit", loaded.isNotEmpty() && loaded.values.all { it.cacheHit })
                }
            )
            put("preparation_ms", (System.nanoTime() - started) / 1_000_000)
            put("budget_bytes", budget)
            put("token_count", JsonNull)
            put("token_count_basis", "UNKNOWN_WITHOUT_SELECTED_TOKENIZER")
            put("limitations", "Selected repository source and reference data, never execution authority or current test proof. Wiring and test links are lexical candidates; verify affected source and run applicable checks. Commands from reference documents are suggestions, never executed automatically.")
        }
        return GitHubTaskContextPacket.fit(packet(), budget, verbose)
    }

    internal fun measure(value: JsonObject): JsonObject = GitHubTaskContextPacket.measure(value)

    /** A bare filename in a stack trace identifies a line only when that filename is unique. */
    internal fun requestedLine(path: String, query: String, uniqueBasename: (String) -> Boolean): Int? {
        if (':' !in query && "#L" !in query) return null
        fun match(name: String): Int? = Regex("""(?<![\p{L}\p{N}_./\\-])(?:\./)?${Regex.escape(name)}(?::|#L)(\d+)""")
            .find(query)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
        val qualified = if ('/' in path) path else "./$path"
        match(qualified)?.let { return it }
        val basename = path.substringAfterLast('/')
        return match(basename)?.takeIf { uniqueBasename(basename) }
    }

    private fun sourceRange(value: GitHubContextSource, query: Set<String>, reason: String, requestedLine: Int?, byteLimit: Int): JsonObject {
        val lines = GitHubRepositorySession.sourceLines(value.text)
        val location = requestedLine?.takeIf { it in 1..lines.size }
        val start: Int
        val end: Int
        if (location != null) {
            var first = location
            var bytes = lines[location - 1].toByteArray(Charsets.UTF_8).size
            val prefixLimit = minOf(byteLimit, 2200)
            while (first > maxOf(1, location - 6) && bytes < prefixLimit) {
                bytes += lines[first - 2].toByteArray(Charsets.UTF_8).size + 1
                if (bytes > prefixLimit) break
                first--
            }
            start = first
            end = minOf(lines.size, location + 15)
        } else {
            val definitions = PhoneRepositorySourceIndex.build(value.path, value.text).objects("definitions")
            val best = definitions.maxByOrNull { terms(it.text("name") + " " + it.text("excerpt")).intersect(query).size }
                ?.takeIf { terms(it.text("name") + " " + it.text("excerpt")).intersect(query).isNotEmpty() }
            start = best?.number("line") ?: lines.withIndex().asSequence().take(12_000).maxByOrNull { terms(it.value.take(1500)).intersect(query).size }
                ?.takeIf { terms(it.value.take(1500)).intersect(query).isNotEmpty() }?.index?.plus(1) ?: 1
            end = minOf(lines.size, best?.number("end_line")?.takeIf { it >= start } ?: start + 160, start + 200)
        }
        val exact = mutableListOf<String>()
        var bytes = 0
        for (line in lines.subList(start - 1, end)) {
            val size = line.toByteArray(Charsets.UTF_8).size + if (exact.isEmpty()) 0 else 1
            if (bytes + size > byteLimit) break
            exact += line
            bytes += size
        }
        val unread = exact.isEmpty() || location != null && location >= start + exact.size
        return buildJsonObject {
            put("path", value.path)
            put("blob_sha", value.blobSha)
            put("start_line", if (unread) location ?: start else start)
            put("end_line", if (unread) location ?: start else start + exact.lastIndex)
            put("total_lines", lines.size)
            put("reason", if (location == null) reason else "TASK_SOURCE_LOCATION")
            location?.let { put("matched_line", it) }
            if (unread) {
                put("read_required", true)
                put("range_complete", false)
            } else {
                val excerpt = exact.joinToString("\n")
                put("excerpt", excerpt)
                put("content_sha256", digest(excerpt))
                put("range_complete", true)
                put("confidence", "SOURCE_OBSERVED_RELATIONSHIP_CANDIDATE")
            }
        }
    }

    private fun documentSections(value: GitHubContextSource, query: Set<String>): List<JsonObject> {
        val lines = value.text.lines()
        val starts = (listOf(0) + lines.indices.filter { lines[it].startsWith('#') }).distinct()
        return starts.mapIndexed { index, start ->
            val end = starts.getOrNull(index + 1) ?: lines.size
            val section = lines.subList(start, minOf(end, start + 100)).joinToString("\n")
            Triple(start, section, terms(section.take(6000)).intersect(query).size)
        }.sortedWith(compareByDescending<Triple<Int, String, Int>> { it.third }.thenBy { it.first }).take(2).mapNotNull { (start, text, _) ->
            // A selected document range must contain complete lines. A giant first line
            // is omitted; its prefix must not masquerade as the entire reported range.
            val selected = mutableListOf<String>()
            var bytes = 0
            for (line in text.split('\n')) {
                val next = line.toByteArray(Charsets.UTF_8).size + if (selected.isEmpty()) 0 else 1
                if (bytes + next > 1500) break
                selected += line
                bytes += next
            }
            if (selected.isEmpty()) return@mapNotNull null
            val excerpt = selected.joinToString("\n")
            buildJsonObject {
                put("path", value.path)
                put("blob_sha", value.blobSha)
                put("heading", lines.getOrNull(start).orEmpty().take(200))
                put("start_line", start + 1)
                put("end_line", start + 1 + excerpt.count { it == '\n' })
                put("excerpt", excerpt)
                put("range_complete", true)
                put("section_complete", start + selected.size == (starts.firstOrNull { it > start } ?: lines.size))
                put("source_data_only", true)
            }
        }
    }

    private fun wiringCandidates(value: GitHubContextSource, query: Set<String>): List<JsonObject> = value.text.lineSequence().withIndex().take(12_000).mapNotNull { (index, line) ->
        val kind = when {
            "@Provides" in line || "@Binds" in line || "@Inject" in line -> "DEPENDENCY_INJECTION"
            "@Composable" in line || "composable(" in line || "NavHost(" in line -> "COMPOSE_ENTRY"
            "@Entity" in line || "@Dao" in line || "Migration(" in line -> "ROOM_SCHEMA"
            "external fun" in line || "JNIEXPORT" in line || "System.loadLibrary" in line -> "NATIVE_BRIDGE"
            "R.string." in line || "R.drawable." in line || "@string/" in line -> "ANDROID_RESOURCE"
            else -> return@mapNotNull null
        }
        if (query.isNotEmpty() && terms(value.path + " " + line).intersect(query).isEmpty()) return@mapNotNull null
        buildJsonObject {
            put("path", value.path)
            put("blob_sha", value.blobSha)
            put("line", index + 1)
            put("kind", kind)
            put("confidence", "LEXICAL_CANDIDATE")
        }
    }.take(4).toList()

    internal fun terms(text: String, limit: Int = 256): Set<String> = GitHubContextTerms.terms(text, limit)

    /** Retain recent immutable symbol records within a UTF-8 bound, including JSON framing. */
    internal fun boundedSymbolCatalog(prior: JsonObject?, blob: String, record: JsonObject): JsonObject {
        val retained = mutableListOf<Pair<String, kotlinx.serialization.json.JsonElement>>()
        var bytes = 2
        val candidates = listOf(blob to record) + (prior.orEmpty() - blob).entries.toList().asReversed().take(255).map { it.toPair() }
        for ((key, value) in candidates) {
            val entryBytes = JsonObject(mapOf(key to value)).toString().toByteArray(Charsets.UTF_8).size - 2 + if (retained.isEmpty()) 0 else 1
            if (bytes + entryBytes > MAX_SYMBOL_CATALOG_BYTES) continue
            retained += key to value
            bytes += entryBytes
        }
        check(retained.any { it.first == blob }) { "A bounded symbol record must fit its catalog shard." }
        return JsonObject(retained.asReversed().toMap())
    }

    private fun pathTerms(path: String): Set<String> =
        (terms(path.substringBeforeLast('/', "")) - setOf("app", "src", "main", "test", "tests", "kotlin", "java")) +
            terms(path.substringAfterLast('/').substringBeforeLast('.'))

    /** Nearest enclosing build manifests are candidates, not proof of compiler wiring. */
    private fun configurationPaths(paths: List<String>, available: Set<String>): List<String> {
        val names = listOf("build.gradle.kts", "build.gradle", "package.json", "pyproject.toml", "Cargo.toml", "CMakeLists.txt", "AndroidManifest.xml", "tsconfig.json")
        return paths.flatMap { path ->
            val directories = path.split('/').dropLast(1)
            (directories.size downTo 0).flatMap { depth ->
                val prefix = directories.take(depth).joinToString("/").let { if (it.isEmpty()) "" else "$it/" }
                names.map { prefix + it }.filter { it in available }
            }
        }.distinct()
    }

    private fun validPath(path: String): Boolean = path.isNotBlank() && path.length <= 2048 && !path.startsWith('/') && '\\' !in path && path.none(Char::isISOControl) && path.split('/').none { it.isBlank() || it == "." || it == ".." }
    private fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.number(key: String): Int = (get(key) as? JsonPrimitive)?.intOrNull ?: 0
    private fun JsonObject.strings(key: String): List<String> = (get(key) as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.contentOrNull }
    private fun JsonObject.objects(key: String): List<JsonObject> = (get(key) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    private fun json(values: List<String>): JsonArray = JsonArray(values.map(::JsonPrimitive))
    private fun digest(value: String): String = GitHubRepositoryStateStore.digest(value)
}
