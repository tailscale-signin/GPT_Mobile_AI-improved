package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Preserve the accepted wording while giving each explicit deliverable its own proof obligation. */
internal object GitHubAcceptanceContract {
    /** The accepted request remains the authority. These routes describe the evidence a verifier can inspect. */
    enum class Producer(val subject: String, val predicate: String?, vararg val observations: String) {
        COMPARISON_OBSERVATION("PR_COMPARISON", "COMPLETE_BOUND_COMPARISON", "COMPARISON_INVENTORY"),
        SOURCE_OBSERVATION("REQUESTED_SOURCE", "REQUESTED_SOURCE_INSPECTED", "SOURCE_WINDOW"),
        DEFECT_ANALYSIS("SOURCE_FINDING", "FINDING_LINKED_TO_SOURCE", "SOURCE_WINDOW"),
        REVISION_AND_TESTS("PUBLISHED_REVISION", "PUBLISHED_CHANGE_TESTED", "IMPLEMENTATION_RECEIPT", "TEST_EXECUTION"),
        REGRESSION_AND_TESTS("REGRESSION_CHANGE", "CHANGED_REGRESSION_TESTED", "IMPLEMENTATION_RECEIPT", "TEST_CHANGE", "TEST_EXECUTION"),
        VALIDATION_JOBS("VALIDATION_TARGET", "EXECUTED_VALIDATION_AT_REVISION", "TEST_EXECUTION"),
        DIFF_REVIEW("PR_COMPARISON", "BOUND_DIFF_REVIEWED", "COMPARISON_INVENTORY"),
        DRAFT_PULL_REQUEST("PULL_REQUEST", "MATCHING_DRAFT_OBSERVED", "PULL_REQUEST_STATE"),
        EVIDENCE_REPORT("REQUESTED_REPORT", "REPORT_CITES_QUALIFYING_OBSERVATIONS", "LINKED_RECEIPT"),
        REQUEST_SPECIFIC("ACCEPTED_CLAUSE", null)
    }

    enum class Coverage { TARGETED, EXHAUSTIVE }

    private val exhaustive = Regex("""(?i)\b(?:all|every|each|entire|whole|full|complete|exhaustive|comprehensive)\b(?:\s+(?:the|repository|relevant|applicable|changed|source|test|implementation|code|project|pull request|of|in))*\s+(?:source|code|files?|repository|repo|codebase|paths?|lines?|tests?|changes|diff|issues?|workflows?|checks?|features?|review|audit|inventory)\b|\b(?:repo(?:sitory)?-wide|exhaustively)\b""")

    fun explicitlyExhaustive(text: String): Boolean = exhaustive.containsMatchIn(text.replace(quoted, " "))

    data class Criterion(
        val text: String,
        val sourceStart: Int?,
        val sourceEnd: Int?,
        val producer: Producer,
        val dependencies: List<String>,
        val proofObligations: List<ProofObligation> = emptyList()
    ) {
        val id: String get() = GitHubRequestCompletion.id(text)
        val coverage = if (explicitlyExhaustive(text) || producer in setOf(Producer.COMPARISON_OBSERVATION, Producer.DIFF_REVIEW)) Coverage.EXHAUSTIVE else Coverage.TARGETED

        fun json(): JsonObject = buildJsonObject {
            put("id", id)
            put("text", text)
            put("coverage_scope", coverage.name)
            put("dependency_role", if (dependencies.isEmpty()) "INDEPENDENT" else "DEPENDENT")
            put("acceptance_kind", GitHubAcceptanceKind.fromCriterion(text).name)
            put("evidence_producer", producer.name)
            put(
                "proof_route",
                buildJsonObject {
                    put("schema", "github.criterion-proof-route.v1")
                    put("subject", producer.subject)
                    put("scope", "ACCEPTED_TASK")
                    put("mapping", if (producer.predicate == null) "NEEDS_INTERPRETATION" else "COMPILED")
                    producer.predicate?.let { put("predicate", it) }
                    put("observation_types", JsonArray(producer.observations.map(::JsonPrimitive)))
                }
            )
            put("depends_on", JsonArray(dependencies.map(::JsonPrimitive)))
            if (proofObligations.isNotEmpty()) put("proof_obligations", JsonArray(proofObligations.map(ProofObligation::json)))
            if (sourceStart != null && sourceEnd != null) {
                put(
                    "source_span",
                    buildJsonObject {
                        put("start", sourceStart)
                        put("end_exclusive", sourceEnd)
                        put("unit", "UTF16_CODE_UNITS")
                    }
                )
            } else {
                put("source", "DERIVED_POLICY_OBLIGATION")
            }
        }
    }

    /** A proof route refines verification, never the accepted operation or its conditions. */
    data class ProofObligation(val id: String, val parentId: String, val text: String, val phase: String, val producer: Producer, val dependencies: List<String>, val conditional: Boolean) {
        fun json(): JsonObject = buildJsonObject {
            put("id", id)
            put("parent_criterion_id", parentId)
            put("text", text)
            put("phase", phase)
            put("evidence_producer", producer.name)
            put("depends_on", JsonArray(dependencies.map(::JsonPrimitive)))
            put("condition_scope", "COMPLETE_ORIGINAL_CRITERION")
            put("conditional", conditional)
            put("execution_authority", false)
            put("source", "SUBORDINATE_PROOF_OBLIGATION")
        }
    }

    private const val VERB = "(?:inspect|read|identify|implement|fix|repair|add|run|validate|review|prepare|report|create|update|test|publish|merge|deploy|delete|remove|push|commit|install|cancel|rerun|apply)"
    private val start = Regex("(?i)^(?:please\\s+)?$VERB\\b")
    private val politePrefix = Regex("(?i)^please\\s+")
    private val separator = Regex("(?i)(?:[.;!?]\\s+|,\\s+(?:and\\s+)?|\\s+(?:and(?:\\s+then)?|then|also)\\s+)(?=(?:please\\s+)?$VERB\\b)")
    private val conditional = Regex("(?i)\\b(?:if|unless|until|when|once|after|before|provided that)\\b")
    private val quoted = Regex("(?s)```.*?(?:```|\\z)|~~~.*?(?:~~~|\\z)|`[^`\\r\\n]*`|\"(?:\\\\.|[^\"\\\\])*\"|“[^”]*”|‘[^’]*’|(?<![\\p{L}\\p{N}])'[^'\\r\\n]*'")
    private const val PROOF_VERB = "(?:examine|diagnose|investigate|audit|analyze|analyse|offer|provide|improve|upgrade|close|resolve|$VERB)"
    private val proofStart = Regex("(?i)^(?:please\\s+)?$PROOF_VERB\\b")
    private val proofSeparator = Regex("(?i)(?:[.;!?]\\s+|,\\s+(?:and\\s+)?|\\s+(?:and(?:\\s+then)?|then|also)\\s+)(?=(?:please\\s+)?$PROOF_VERB\\b)")

    private fun proofParts(text: String): List<String> {
        if (GitHubDesignVerification.isCriterion(text)) return listOf(text)
        val masked = text.replace(quoted) { " ".repeat(it.value.length) }
        if (!proofStart.containsMatchIn(masked) || masked.trimStart().startsWith(">")) return listOf(text)
        var position = 0
        val parts = proofSeparator.findAll(masked).map { cut ->
            text.substring(position, cut.range.first).trim().also { position = cut.range.last + 1 }
        }.toList() + text.substring(position).trim()
        return parts.takeIf { it.all { part -> proofStart.containsMatchIn(part.replace(quoted) { " ".repeat(it.value.length) }) } } ?: listOf(text)
    }

    private fun proofObligations(text: String, initialProducer: Producer): List<ProofObligation> {
        val parts = proofParts(text)
        if (parts.size > 8 || initialProducer !in setOf(Producer.REQUEST_SPECIFIC, Producer.REVISION_AND_TESTS)) return emptyList()
        if (!proofStart.containsMatchIn(text.replace(quoted) { " ".repeat(it.value.length) })) return emptyList()
        val conditionPresent = conditional.containsMatchIn(text.replace(quoted) { " ".repeat(it.value.length) })
        if (parts.size == 1 && !conditionPresent && initialProducer == Producer.REQUEST_SPECIFIC) return emptyList()
        val parent = GitHubRequestCompletion.id(text)
        val result = mutableListOf<ProofObligation>()
        fun add(part: String, phase: String, route: Producer) {
            val id = GitHubEvidenceBook.digest("$parent|$phase|${result.size}|$part").take(24)
            result += ProofObligation(id, parent, part, phase, route, result.takeLast(1).map { it.id }, conditionPresent)
        }
        var conditionAdded = false
        for (part in parts) {
            val condition = conditional.find(part.replace(quoted) { " ".repeat(it.value.length) })
            val route = if (condition == null) producer(part) else producer(part.substring(0, condition.range.first).trim().removeSuffix("only").trim())
            if (conditionPresent && !conditionAdded && (condition != null || route !in setOf(Producer.SOURCE_OBSERVATION, Producer.DEFECT_ANALYSIS, Producer.COMPARISON_OBSERVATION))) {
                add(text, "CONDITIONAL_RESOLUTION", Producer.REQUEST_SPECIFIC)
                conditionAdded = true
            }
            val phase = when (route) {
                Producer.COMPARISON_OBSERVATION, Producer.SOURCE_OBSERVATION, Producer.DEFECT_ANALYSIS -> "DIAGNOSIS"
                Producer.REVISION_AND_TESTS, Producer.REGRESSION_AND_TESTS -> "CHANGE"
                Producer.VALIDATION_JOBS -> "VALIDATION"
                Producer.EVIDENCE_REPORT -> "REPORT"
                else -> "ACCEPTED_CONDITIONS"
            }
            if (route != Producer.REQUEST_SPECIFIC || !conditionAdded) add(part, phase, route)
        }
        if (result.any { it.phase == "CHANGE" } && result.none { it.phase == "VALIDATION" }) {
            add("Validate the requested implementation at its resulting revision", "VALIDATION", Producer.VALIDATION_JOBS)
        }
        return result.takeIf { it.size <= 12 }.orEmpty()
    }

    /** Ambiguous conditionals and quoted instructions stay intact; decomposition never grants authority. */
    fun split(text: String): List<String> {
        if (GitHubDesignVerification.isCriterion(text)) return listOf(text)
        val masked = text.replace(quoted) { " ".repeat(it.value.length) }
        if (!start.containsMatchIn(masked) || conditional.containsMatchIn(masked) || masked.trimStart().startsWith(">")) return listOf(text)
        val cuts = separator.findAll(masked).toList()
        if (cuts.isEmpty()) return listOf(text)
        var position = 0
        val parts = cuts.map { cut ->
            text.substring(position, cut.range.first).trim().also { position = cut.range.last + 1 }
        } + text.substring(position).trim()
        return parts.takeIf { it.all { part -> start.containsMatchIn(part.replace(quoted) { " ".repeat(it.value.length) }) } } ?: listOf(text)
    }

    /** Only literal, complete clause partitions may refine proof requirements. The accepted instruction still governs authorization. */
    fun semanticSteps(task: String, plan: JsonObject): JsonObject? {
        val steps = (plan["steps"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .mapNotNull { (it["criterion"] as? JsonPrimitive)?.takeIf { item -> item.isString }?.contentOrNull }
            .filter { it.length in 8..480 }.distinct()
        val request = GitHubTaskContinuity.request(task)
        if (steps.size !in 2..8 || GitHubTestChecklist.integration(task) || GitHubStatusRequest.matches(task)) return null
        val parts = buildJsonObject {
            for (row in GitHubRequestCompletion.requirements(task)) {
                if (row !in request) continue
                val proposals = steps.filter { it in row }
                if (validPartition(row, proposals)) put(GitHubRequestCompletion.id(row), JsonArray(proposals.map(::JsonPrimitive)))
            }
        }
        if (parts.isEmpty()) return null
        return buildJsonObject {
            put("request_digest", GitHubEvidenceBook.digest(request))
            put("parts", parts)
        }
    }

    private fun validPartition(row: String, parts: List<String>): Boolean {
        if (parts.size !in 2..8 || parts.distinct().size != parts.size || quoted.containsMatchIn(row) || conditional.containsMatchIn(row)) return false
        if (Regex("""(?i)\b(?:no|not|never|without|except|only|before|after|unless|mustn['’]t|don['’]t|as long as|as soon as|subject to)\b""").containsMatchIn(row)) return false
        var offset = 0
        val separator = Regex("""(?i)(?:\s*[,;.!?]\s*(?:(?:and|then|also)\s+)?|\s+(?:and(?:\s+then)?|then|also)\s+)""")
        for ((index, part) in parts.withIndex()) {
            if (part.length !in 8..480 || part.trim() != part) return false
            val start = row.indexOf(part, offset)
            if (start < 0 || index == 0 && start != 0 || index > 0 && !separator.matches(row.substring(offset, start))) return false
            offset = start + part.length
        }
        return row.substring(offset).trim().all { it in ".!?" }
    }

    fun applySemanticSteps(task: String, requirements: List<String>, semantic: JsonObject?): List<String> {
        if (semantic == null || semantic["request_digest"] != JsonPrimitive(GitHubEvidenceBook.digest(GitHubTaskContinuity.request(task)))) return requirements
        val parts = semantic["parts"] as? JsonObject ?: return requirements
        return requirements.flatMap { row ->
            val clauses = (parts[GitHubRequestCompletion.id(row)] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { item -> item.isString }?.contentOrNull }
            clauses.takeIf { validPartition(row, it) } ?: listOf(row)
        }.distinct()
    }

    fun producer(text: String): Producer {
        if (GitHubDesignVerification.isCriterion(text)) return Producer.REVISION_AND_TESTS
        val plain = text.replace(quoted) { " ".repeat(it.value.length) }.trim().removePrefix("- ").replaceFirst(politePrefix, "")
        if (GitHubRequestCompletion.implementationCoverageReview(text)) return Producer.SOURCE_OBSERVATION
        if (conditional.containsMatchIn(plain) || proofParts(text).size > 1) return Producer.REQUEST_SPECIFIC
        return when {
            GitHubReviewComparison.comparisonOnly(plain) -> Producer.COMPARISON_OBSERVATION
            // A request for an existing CI failure is observational. A source
            // finding or a new job execution would answer a different question.
            Regex("""(?i)^(?:diagnose|investigate|inspect|check)\s+(?:CI|workflow)\s+(?:failures?|errors?)(?:\s+on\s+the\s+(?:selected|current)\s+(?:revision|branch))?[.!?]?$""").matches(plain) -> Producer.REQUEST_SPECIFIC
            Regex("""(?i)^(?:inspect|read)\s+(?:the\s+)?\x60?[A-Za-z0-9_./-]+\.(?:kt|kts|java|md|py|js|ts|tsx|yml|yaml|json|xml)\x60?[.!]?$""").matches(text.trim()) -> Producer.SOURCE_OBSERVATION
            Regex("(?i)^(?:inspect|read)\\b.*\\b(?:instructions?|source|code|codebase|tests?|files?)\\b").containsMatchIn(plain) -> Producer.SOURCE_OBSERVATION
            Regex("(?i)^(?:identify|examine|diagnose|investigate|audit|analy[sz]e)\\b.*\\b(?:issues?|bugs?|defects?|correctness|failures?|diagnostics?)\\b").containsMatchIn(plain) -> Producer.DEFECT_ANALYSIS
            Regex("(?i)^add\\b.*\\b(?:regression|tests?)\\b").containsMatchIn(plain) -> Producer.REGRESSION_AND_TESTS
            Regex("(?i)^(?:implement|fix|repair)\\b").containsMatchIn(plain) -> Producer.REVISION_AND_TESTS
            Regex("(?i)^(?:update|upgrade|improve)\\b.*\\b(?:code|source|system|implementation|features?|intelligence)\\b").containsMatchIn(plain) -> Producer.REVISION_AND_TESTS
            Regex("(?i)^(?:run|validate|test)\\b.*\\b(?:validation|tests?|checks?|build)\\b").containsMatchIn(plain) -> Producer.VALIDATION_JOBS
            Regex("(?i)^review\\b.*\\b(?:diff|changes)\\b").containsMatchIn(plain) -> Producer.DIFF_REVIEW
            Regex("(?i)^(?:prepare|create)\\s+(?:a |the )?draft (?:pull request|pr)\\b").containsMatchIn(plain) -> Producer.DRAFT_PULL_REQUEST
            Regex("(?i)^report\\b.*\\b(?:changes|validation|results)\\b").containsMatchIn(plain) -> Producer.EVIDENCE_REPORT
            Regex("(?i)^(?:offer|provide)\\b.*\\b(?:solutions?|recommendations?|findings)\\b").containsMatchIn(plain) -> Producer.EVIDENCE_REPORT
            else -> Producer.REQUEST_SPECIFIC
        }
    }

    fun criteria(task: String, requirements: List<String>): List<Criterion> {
        val request = GitHubTaskContinuity.request(task)
        val previous = mutableListOf<Criterion>()
        return requirements.map { text ->
            val location = request.indexOf(text).takeIf { it >= 0 }
            val producer = producer(text)
            val dependencies = when (producer) {
                Producer.DEFECT_ANALYSIS -> previous.filter { it.producer in setOf(Producer.COMPARISON_OBSERVATION, Producer.SOURCE_OBSERVATION) }
                Producer.REVISION_AND_TESTS -> previous.filter { it.producer == Producer.DEFECT_ANALYSIS }
                Producer.REGRESSION_AND_TESTS, Producer.VALIDATION_JOBS, Producer.DIFF_REVIEW, Producer.DRAFT_PULL_REQUEST ->
                    previous.filter { it.producer in setOf(Producer.REVISION_AND_TESTS, Producer.REGRESSION_AND_TESTS) }
                Producer.EVIDENCE_REPORT -> previous
                else -> emptyList()
            }.map(Criterion::id)
            Criterion(text, location, location?.plus(text.length), producer, dependencies, proofObligations(text, producer)).also(previous::add)
        }
    }

    fun json(task: String, requirements: List<String>): JsonObject = buildJsonObject {
        val request = GitHubTaskContinuity.request(task)
        put("schema", "github.acceptance-contract.v1")
        put("request_digest", GitHubEvidenceBook.digest(request))
        put("original_request", request)
        put("intent_contract", GitHubTaskIntent.compile(request))
        put("criteria", JsonArray(criteria(task, requirements).map(Criterion::json)))
        put("constraint_scope", "The entire accepted request, authorization, budgets and deadline apply to every criterion; splitting does not broaden authority or renew limits.")
    }

    /** Add a compiled view of a legacy frozen request without changing its accepted limits or wording. */
    fun refineRetained(contract: JsonObject): JsonObject {
        val request = (contract["requested_actions"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return contract
        if (contract["request_digest"] != JsonPrimitive(GitHubEvidenceBook.digest(request))) return contract
        val compiled = contract["acceptance_contract"]
        val accepted = contract["acceptance_criteria"] as? JsonArray
        if (accepted != null && accepted.all { it is JsonPrimitive && it.isString }) {
            val old = accepted.map { (it as JsonPrimitive).content }
            val standaloneHeadings = GitHubTaskContinuity.request(request).lineSequence().map(String::trim)
                .filter { GitHubRequestCompletion.sectionTitle(it) != null }.toSet()
            val requested = GitHubRequestCompletion.requirements(request).toSet()
            val sourceOnly = GitHubRequestMaterial.project(request).sourceLines
                .flatMap { line -> listOf(line, GitHubRequestMaterial.item(line)) + split(GitHubRequestMaterial.item(line)) }.toSet()
            // A bullet can name an actual deliverable with the same text as a
            // heading. Only remove a legacy heading that has no substantive use.
            val executionMetadata = if (GitHubTestChecklist.integration(request)) {
                GitHubRequestMaterial.project(request).lines.filter(GitHubIntegrationTestMode::metadataLine).toSet()
            } else {
                emptySet()
            }
            val retained = old.filterNot { (it in standaloneHeadings || it in sourceOnly || it in executionMetadata) && it !in requested }
            if (retained.isNotEmpty() && retained.size < old.size && (compiled == null || sameSourceCriteria(compiled as? JsonObject, json(request, old)))) {
                return JsonObject(contract + mapOf("acceptance_criteria" to JsonArray(retained.map(::JsonPrimitive)), "acceptance_contract" to json(request, retained)))
            }
        }
        if (compiled != null) {
            val retained = accepted?.filterIsInstance<JsonPrimitive>()?.filter { it.isString }?.map { it.content }
                ?: GitHubRequestCompletion.requirements(request)
            val current = json(request, retained)
            return if (sameSourceCriteria(compiled as? JsonObject, current)) JsonObject(contract + ("acceptance_contract" to current)) else contract
        }
        return JsonObject(contract + ("acceptance_contract" to json(request, GitHubRequestCompletion.requirements(request))))
    }

    /** Producer/dependency metadata is derived; accepted wording and source identities remain exact. */
    private fun sameSourceCriteria(saved: JsonObject?, current: JsonObject): Boolean {
        if (saved == null || JsonObject(saved - setOf("criteria", "intent_contract")) != JsonObject(current - setOf("criteria", "intent_contract"))) return false
        if (saved["intent_contract"] != null && saved["intent_contract"] != current["intent_contract"]) return false
        val oldRows = saved["criteria"] as? JsonArray ?: return false
        val currentRows = current["criteria"] as? JsonArray ?: return false
        if (oldRows.size != currentRows.size) return false
        return oldRows.zip(currentRows).all { (before, after) ->
            before is JsonObject &&
                after is JsonObject &&
                JsonObject(before - setOf("evidence_producer", "depends_on", "proof_route", "proof_obligations", "coverage_scope", "dependency_role")) == JsonObject(after - setOf("evidence_producer", "depends_on", "proof_route", "proof_obligations", "coverage_scope", "dependency_role"))
        }
    }
}
