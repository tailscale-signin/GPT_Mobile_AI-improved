package dev.chungjungsoo.gptmobile.data.github

import java.security.MessageDigest
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Literal original-task clauses. This compiler can restrict operations; it never authorizes one. */
internal object GitHubTaskIntent {
    const val SCHEMA = "engineering.intent.v1"
    private const val MAX_CONTRADICTIONS = 256
    private const val VERBS = "(?:investigate|inspect|review|read|plan|implement|repair|fix|modify|edit|change|changing|update|verify|validate|test|run|commit(?:s|ting)?|push(?:es|ing)?|merge|merging|enqueue|enqueueing|enqueuing|queue|queueing|queuing|publish|publishing|release|releasing|deploy|deploying|delete|deleting|remove|removing|close|closing|create|creating|keep|leave)"
    private const val PREFIX = "(?:(?:please\\s+)?(?:(?:can|could|would|will)\\s+you\\s+(?:please\\s+)?|i\\s+(?:want|need|would like)\\s+you\\s+to\\s+)?)"
    private const val NEGATIVE = "(?:do\\s+not|don['’]t|never|without|no|avoid|(?:you\\s+)?(?:must|should|may)\\s+not|mustn['’]t|shouldn['’]t)"

    // A whitespace run belongs to one optional prefix, avoiding quadratic
    // backtracking when a long quoted source becomes a masked prefix.
    private val directive = Regex("(?i)^\\s*(?:[-*]\\s+|\\d+[.)]\\s+)?$PREFIX(?:(?<negative>$NEGATIVE)\\s+)?(?<verb>$VERBS)\\b")
    private val nextVerb = Regex("(?i)\\s*(?:,|and|or)\\s*(?<verb>$VERBS)\\b")
    private val condition = Regex("(?i)\\b(?:if|unless|until|when|once|after|before|provided that|except)\\b")
    private val boundary = Regex("(?:\\r\\n|\\r|\\n)+|;\\s*|(?<=[.!?])\\s+")
    private val join = Regex("(?i)(?:,\\s*)?\\b(?:and(?:\\s+then)?|or|then|but|also)\\s+(?=$PREFIX(?:$NEGATIVE\\s+)?$VERBS\\b)")
    private val negativeLead = Regex("(?i)$PREFIX$NEGATIVE\\s+")
    private val negativeTail = Regex("(?i)(?:,\\s*|\\s)(?=$NEGATIVE\\s+$VERBS\\b)")
    private val ciCondition = Regex("(?i)(?:if|when|once|after|until|unless)\\s+(?:(?:all|required|the)\\s+)*+(?:ci(?:\\s+(?:checks|tests))?|checks|tests)\\s+(?:pass(?:es|ed)?|(?:have|has)\\s+passed|(?:are|is)\\s+green)[.!?\\s]*")
    private val referenceStart = setOf("quoted report", "pasted report", "reference material", "source material", "<report>", "<summary>", "<update>")
    private val referenceEnd = Regex("(?:end (?:of )?(?:the )?(?:pasted )?(?:report|summary|update)|</(?:report|summary|update)>|\\[end (?:report|summary|update)])")
    private fun sha(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.rows(key: String) = (get(key) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    private data class ClauseRange(val start: Int, val end: Int, val negative: Boolean, val parentStart: Int, val parentEnd: Int, val condition: Boolean)
    private data class Directive(val negative: Boolean, val verbs: List<String>, val end: Int)

    /** An iterative shared-verb scan avoids recursive regex depth on long operation groups. */
    private fun directive(text: String): Directive? {
        if (text.isBlank()) return null
        val first = directive.find(text) ?: return null
        val verbs = linkedSetOf(requireNotNull(first.groups["verb"]).value.lowercase(Locale.ROOT))
        var end = first.range.last + 1
        while (true) {
            val next = nextVerb.matchAt(text, end) ?: break
            verbs += requireNotNull(next.groups["verb"]).value.lowercase(Locale.ROOT)
            end = next.range.last + 1
        }
        return Directive(first.groups["negative"] != null, verbs.toList(), end)
    }

    private fun prose(text: String): String {
        val masked = GitHubRequestMaterial.prose(text)
        val chars = masked.toCharArray()
        val sourceLines = GitHubRequestMaterial.project(text).sourceLineIndices + GitHubRequestMaterial.capturedReportLines(text)
        var reference = false
        var offset = 0
        for ((lineIndex, match) in Regex("[^\\r\\n]*(?:\\r\\n|\\r|\\n|$)").findAll(masked).withIndex()) {
            val line = match.value
            val title = line.trim().trimStart('#').trim().lowercase(Locale.ROOT).trimEnd(':')
            val end = minOf(chars.size, offset + line.length)
            val closing = referenceEnd.matches(title)
            if (closing || reference || title in referenceStart) {
                for (index in offset until end) if (chars[index] !in "\r\n") chars[index] = ' '
                reference = !closing
            }
            if (lineIndex in sourceLines) for (index in offset until end) if (chars[index] !in "\r\n") chars[index] = ' '
            offset = end
        }
        return String(chars)
    }

    private fun operation(verb: String, tail: String): String? = when {
        verb in setOf("investigate", "inspect", "review", "read") -> "INVESTIGATE"
        verb == "plan" -> "PLAN"
        verb in setOf("implement", "repair", "fix", "modify", "edit", "change", "changing", "update") -> "SOURCE_CHANGE"
        verb in setOf("verify", "validate", "test") || verb == "run" && Regex("(?i)\\b(?:tests?|checks?|validation)\\b").containsMatchIn(tail) -> "VERIFY"
        verb.startsWith("commit") -> "COMMIT"
        verb.startsWith("push") -> "PUSH"
        verb in setOf("merge", "merging", "enqueue", "enqueueing", "enqueuing", "queue", "queueing", "queuing") -> "MERGE"
        verb in setOf("release", "releasing") -> "RELEASE"
        verb in setOf("deploy", "deploying") -> "DEPLOY"
        verb in setOf("publish", "publishing") -> if (Regex("(?i)\\brelease\\b").containsMatchIn(tail)) "RELEASE" else "PUBLISH"
        verb in setOf("delete", "deleting", "remove", "removing") -> "DELETE"
        verb in setOf("close", "closing") || verb in setOf("keep", "leave") && Regex("(?i)\\bopen\\b").containsMatchIn(tail) -> "CLOSE"
        verb in setOf("create", "creating") && Regex("(?i)\\b(?:pull request|pr)\\b").containsMatchIn(tail) -> "CREATE_PR"
        else -> null
    }

    fun target(kind: String, values: List<String> = emptyList()): JsonObject = buildJsonObject {
        put("kind", kind)
        put("values", JsonArray(values.map(::JsonPrimitive)))
    }

    private fun target(text: String, action: String): JsonObject {
        if (action in setOf("CLOSE", "MERGE")) {
            val numbers = Regex("#([1-9][0-9]{0,8})\\b").findAll(text).map { it.groupValues[1].toInt() }.toSet().sorted().map(Int::toString)
            val issue = Regex("(?i)\\bissues?\\b").containsMatchIn(text)
            val pull = Regex("(?i)\\b(?:pull requests?|prs?)\\b").containsMatchIn(text)
            val milestone = Regex("(?i)\\bmilestones?\\b").containsMatchIn(text)
            return target(
                if (milestone && !issue && !pull) {
                    "MILESTONE"
                } else if (issue && !pull) {
                    "ISSUE"
                } else if (pull && !issue || action == "MERGE") {
                    "PR"
                } else {
                    "UNRESOLVED"
                },
                numbers
            )
        }
        if (action in setOf("SOURCE_CHANGE", "DELETE")) {
            val paths = Regex("(?<![A-Za-z0-9_./-])([A-Za-z0-9_./-]+\\.[A-Za-z0-9_]+)(?![A-Za-z0-9_./-])").findAll(text.trimEnd(' ', '.', ',', '!', '?', ':', ';')).map { it.groupValues[1] }
                .filter { !it.startsWith('/') && it.split('/').none { part -> part in setOf("", ".", "..") } }.toSet().sorted()
            if (paths.isNotEmpty()) return target("PATH", paths)
            if (action == "DELETE") {
                val kinds = mutableListOf<String>()
                for ((pattern, kind) in listOf("branches?" to "BRANCH", "dependenc(?:y|ies)" to "DEPENDENCY", "labels?" to "LABEL", "assignees?" to "ASSIGNEE", "reactions?" to "REACTION", "reviewers?" to "REVIEWER", "tags?" to "TAG", "releases?" to "RELEASE")) {
                    if (Regex("(?i)\\b$pattern\\b").containsMatchIn(text)) kinds += kind
                }
                if (kinds.isNotEmpty()) return target(kinds.singleOrNull() ?: "UNRESOLVED")
            }
        }
        return target("ALL")
    }

    fun compile(text: String): JsonObject {
        val source = sha(text)
        val clauses = mutableListOf<JsonObject>()
        var complete = true
        var reason: String? = null
        if (text.codePointCount(0, text.length) > 65536) {
            complete = false
            reason = "SOURCE_BOUND_EXCEEDED"
        } else {
            val masked = prose(text)
            val ranges = mutableListOf<Pair<Int, Int>>()
            var position = 0
            boundary.findAll(masked).forEach { cut ->
                ranges += position to cut.range.first
                position = cut.range.last + 1
            }
            ranges += position to text.length
            val expanded = ranges.flatMap { (first, last) ->
                val piece = masked.substring(first, last)
                var initial = directive(piece)
                val conditional = condition.find(piece)
                val leadingCondition = conditional != null && conditional.range.first == piece.length - piece.trimStart().length && ',' in piece
                val commandStart = if (leadingCondition) piece.indexOf(',') + 1 else 0
                if (leadingCondition) initial = directive(piece.substring(commandStart))
                val verbEnd = initial?.let { commandStart + it.end } ?: 0
                val candidates = (join.findAll(piece) + negativeTail.findAll(piece)).filter { it.range.first >= verbEnd }.sortedBy { it.range.first }.toList()
                val cuts = candidates.filterIndexed { index, cut -> index == 0 || cut.range.first > candidates[index - 1].range.last }
                var offset = first
                var negative = false
                var negativeScope = initial?.negative == true
                cuts.map { cut ->
                    ClauseRange(offset, first + cut.range.first, negative, first, last, leadingCondition).also {
                        if (Regex("(?i)\\bbut\\b").containsMatchIn(cut.value)) negativeScope = false
                        if (negativeLead.matchAt(piece, cut.range.last + 1) != null) negativeScope = true
                        negative = negativeScope
                        offset = first + cut.range.last + 1
                    }
                } + ClauseRange(offset, last, negative, first, last, leadingCondition)
            }
            for ((start, stop, inheritedNegative, parentStart, parentEnd, inheritedCondition) in expanded) {
                var first = start
                var last = stop
                while (first < last && text[first].isWhitespace()) first++
                while (last > first && text[last - 1].isWhitespace()) last--
                if (first == last) continue
                if (clauses.size >= 256) {
                    complete = false
                    reason = "CLAUSE_BOUND_EXCEEDED"
                    break
                }
                val plain = masked.substring(first, last)
                val original = text.substring(first, last)
                val conditionPlain = if (inheritedCondition) masked.substring(parentStart, parentEnd) else plain
                val conditional = condition.find(conditionPlain)
                var match = directive(plain)
                var base = 0
                if (match == null && conditional?.range?.first == plain.length - plain.trimStart().length) {
                    val comma = plain.indexOf(',')
                    if (comma >= 0) {
                        base = comma + 1
                        match = directive(plain.substring(base))
                    }
                }
                var negative = inheritedNegative || match?.negative == true
                val actions = mutableListOf<JsonObject>()
                if (match != null) {
                    val tail = original.substring(base + match.end)
                    val foundVerbs = match.verbs
                    negative = negative || foundVerbs.any { it in setOf("keep", "leave") } && Regex("(?i)\\bopen\\b").containsMatchIn(tail)
                    foundVerbs.forEach { verb ->
                        operation(verb, tail)?.takeIf { action -> actions.none { it.text("operation") == action } }?.let { action ->
                            actions += buildJsonObject {
                                put("operation", action)
                                put("target", target(tail, action))
                            }
                        }
                    }
                }
                clauses += buildJsonObject {
                    put("id", sha("$source:$first:$last").take(24))
                    put("text", original)
                    put(
                        "source_span",
                        buildJsonObject {
                            put("start", first)
                            put("end_exclusive", last)
                            put("unit", "UTF16_CODE_UNITS")
                        }
                    )
                    put(
                        "kind",
                        if (actions.isNotEmpty() && conditional != null) {
                            "CONDITIONAL"
                        } else if (actions.isNotEmpty() && negative) {
                            "PROHIBITION"
                        } else if (actions.isNotEmpty()) {
                            "REQUEST"
                        } else if (plain.isBlank()) {
                            "REFERENCE"
                        } else {
                            "UNINTERPRETED"
                        }
                    )
                    put("negative", negative)
                    put("operations", JsonArray(actions))
                    if (inheritedNegative || inheritedCondition) {
                        put(
                            "context_span",
                            buildJsonObject {
                                put("start", parentStart)
                                put("end_exclusive", parentEnd)
                                put("unit", "UTF16_CODE_UNITS")
                            }
                        )
                    }
                    if (actions.isNotEmpty() && conditional != null) {
                        put(
                            "condition",
                            buildJsonObject {
                                val suffix = conditionPlain.substring(conditional.range.first)
                                val conditionText = if (conditional.range.first == conditionPlain.length - conditionPlain.trimStart().length && ',' in suffix) suffix.substringBefore(',') else suffix
                                val conditionEnd = conditional.range.first + conditionText.length
                                val conditionStart = if (inheritedCondition) parentStart else first
                                put("state", "UNRESOLVED")
                                put("source", "ORIGINAL_REQUEST")
                                put("scope", "COMPLETE_ORIGINAL_CLAUSE")
                                put(
                                    "source_span",
                                    buildJsonObject {
                                        put("start", conditionStart + conditional.range.first)
                                        put("end_exclusive", conditionStart + conditionEnd)
                                        put("unit", "UTF16_CODE_UNITS")
                                    }
                                )
                                val until = Regex("(?i)^\\s*(?:until|unless)\\s").containsMatchIn(conditionText)
                                if (negative == until && ciCondition.matches(conditionText.trim())) put("predicate", "CI_PASSED")
                            }
                        )
                    }
                }
            }
        }
        // Bound diagnostic edges, while retaining every clause for actual operation admission.
        val contradictions = clauses.asSequence().filter { it.text("kind") == "REQUEST" }.flatMap { positive ->
            clauses.asSequence().filter { it.text("kind") == "PROHIBITION" }.flatMap { negative ->
                positive.rows("operations").asSequence().flatMap { wanted ->
                    negative.rows("operations").asSequence().filter { denied ->
                        val genericWork = wanted.text("operation") == "SOURCE_CHANGE" && (wanted["target"] as JsonObject).text("kind") == "ALL" && (denied["target"] as JsonObject).text("kind") == "PATH"
                        !genericWork && affects(denied.text("operation"), wanted.text("operation")) && overlaps(denied["target"] as JsonObject, wanted["target"] as JsonObject)
                    }
                        .map {
                            buildJsonObject {
                                put("operation", wanted.text("operation"))
                                put("request_clause", positive.text("id"))
                                put("prohibition_clause", negative.text("id"))
                            }
                        }
                }
            }
        }.take(MAX_CONTRADICTIONS + 1).toList()
        return buildJsonObject {
            put("schema", SCHEMA)
            put("source_sha256", source)
            put("source_length_utf16", text.length)
            put("authority", "CONSTRAINTS_ONLY")
            put("authorization_granted", false)
            put("clauses", JsonArray(clauses))
            put("contradictions", JsonArray(contradictions.take(MAX_CONTRADICTIONS)))
            if (contradictions.size > MAX_CONTRADICTIONS) put("contradictions_truncated", true)
            put("analysis_complete", complete)
            reason?.let { put("reason", it) }
            if (reason != "SOURCE_BOUND_EXCEEDED") put("uninterpreted_clause_ids", JsonArray(clauses.filter { it.text("kind") in setOf("UNINTERPRETED", "REFERENCE") }.map { it.getValue("id") }))
        }
    }

    private fun affects(restriction: String, action: String) = restriction == action || restriction == "PUBLISH" && action in setOf("COMMIT", "PUSH", "CREATE_PR", "PUBLISH_PR", "MERGE", "RELEASE", "DEPLOY")

    private fun overlaps(restriction: JsonObject, actual: JsonObject): Boolean {
        if (restriction.text("kind") in setOf("ALL", "UNRESOLVED") || actual.text("kind") in setOf("ALL", "UNRESOLVED")) return true
        val before = (restriction["values"] as? JsonArray).orEmpty()
        val after = (actual["values"] as? JsonArray).orEmpty()
        return restriction["kind"] == actual["kind"] && (before.isEmpty() || after.isEmpty() || before.any { it in after })
    }

    /** Only the native staged-file owner may defer these until its retained files are resolved. */
    fun withoutPathRestrictions(contract: JsonObject): JsonObject = JsonObject(
        contract + (
            "clauses" to JsonArray(
                contract.rows("clauses").map { clause ->
                    JsonObject(clause + ("operations" to JsonArray(clause.rows("operations").filter { (it["target"] as JsonObject).text("kind") != "PATH" })))
                }
            )
            )
    )

    /** Arbitrary CI commands have no trusted effect contract merely because they are workflows. */
    fun hasNonVerificationRestrictions(contract: JsonObject): Boolean = contract.rows("clauses").any { clause ->
        clause.text("kind") in setOf("PROHIBITION", "CONDITIONAL") && clause.rows("operations").any { it.text("operation") !in setOf("INVESTIGATE", "PLAN", "VERIFY") }
    }

    fun rejection(contract: JsonObject, action: String, selected: JsonObject = target("ALL"), guardedConditions: Set<String> = emptySet()): String? {
        if (action in setOf("INVESTIGATE", "PLAN")) return null
        if (contract["analysis_complete"] != JsonPrimitive(true)) return "TASK_INTENT_INCOMPLETE"
        for (row in contract.rows("clauses")) {
            if (row.text("kind") !in setOf("PROHIBITION", "CONDITIONAL")) continue
            if (row.rows("operations").any { affects(it.text("operation"), action) && overlaps(it["target"] as JsonObject, selected) }) {
                if (row.text("kind") == "CONDITIONAL" && (row["condition"] as? JsonObject)?.text("predicate") in guardedConditions) continue
                return if (row.text("kind") == "PROHIBITION") "TASK_INTENT_PROHIBITED" else "TASK_INTENT_CONDITION_UNRESOLVED"
            }
        }
        return null
    }
}
