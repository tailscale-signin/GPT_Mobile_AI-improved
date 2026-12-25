package dev.chungjungsoo.gptmobile.data.research

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class ResearchQuestion(val id: String, val text: String, val evidenceNeeded: String = "", val requirement: ResearchEvidenceRequirement? = null) {
    fun json() = buildJsonObject {
        put("id", id)
        put("text", text)
        put("evidenceNeeded", evidenceNeeded)
        requirement?.let { put("requirement", kotlinx.serialization.json.Json.encodeToJsonElement(ResearchEvidenceRequirement.serializer(), it)) }
    }
}

data class ResearchQuery(val id: String, val text: String, val questionIds: List<String>)
data class ResearchPlanContract(val questions: List<ResearchQuestion>, val queries: List<ResearchQuery>, val noResearchNeeded: Boolean = false, val fallback: Boolean = false) {
    fun json() = buildJsonObject {
        put("schemaVersion", 1)
        put("questions", JsonArray(questions.map { it.json() }))
        put(
            "queries",
            JsonArray(
                queries.map { query ->
                    buildJsonObject {
                        put("id", query.id)
                        put("text", query.text)
                        put("questionIds", JsonArray(query.questionIds.map(::JsonPrimitive)))
                    }
                }
            )
        )
        put("noResearchNeeded", noResearchNeeded)
        put("fallback", fallback)
    }
    fun validateTask(task: String) {
        val policyPhrases = listOf("source goal", "coverage policy", "retry failed stage", "proceed primary-only")
        require(questions.none { question -> policyPhrases.any { phrase -> question.text.contains(phrase, true) && !task.contains(phrase, true) } }) { "Planner researched an operational instruction instead of the accepted task" }
    }

    companion object {
        /** Explicit adapters for old strings, observed question objects, and versioned rows. */
        fun parse(value: JsonObject, requiresEvidence: Boolean = false): ResearchPlanContract {
            require(value["schemaVersion"] == null || value.number("schemaVersion") == 1) { "Unsupported planner schema" }
            val questions = parseQuestions(value["questions"] as? JsonArray ?: error("Missing questions array"))
            val rows = value["queries"] as? JsonArray ?: error("Missing queries array")
            require(rows.size <= 64) { "Too many research queries" }
            val queries = rows.mapIndexed { index, row ->
                val objectRow = row as? JsonObject
                val text = if (row is JsonPrimitive && row.isString) row.content else objectRow?.planText("text").orEmpty().ifBlank { objectRow?.planText("query").orEmpty() }
                require(text.isNotBlank() && text.length <= 500) { "Invalid query text" }
                val refs = objectRow?.get("questionIds")?.let { references ->
                    require(references is JsonArray) { "Query questionIds must be an array" }
                    references.map { ref ->
                        require(ref is JsonPrimitive && ref.isString) { "Question references must be strings" }
                        ref.content
                    }
                } ?: questions.map { it.id }
                require(refs.isNotEmpty() && refs.distinct().size == refs.size) { "Query must reference distinct questions" }
                require(refs.all { ref -> questions.any { it.id == ref } }) { "Query references an unknown question" }
                val id = objectRow?.planText("id").orEmpty().ifBlank { "QRY${index + 1}" }
                require(id.matches(Regex("[A-Za-z0-9_-]{1,64}"))) { "Invalid query ID" }
                ResearchQuery(id, text, refs)
            }
            val decision = value["noResearchNeeded"]
            require(decision == null || decision is JsonPrimitive && !decision.isString && decision.booleanOrNull != null) { "Invalid no-research decision" }
            val unnecessary = (decision as? JsonPrimitive)?.booleanOrNull == true
            if (unnecessary && !requiresEvidence) return ResearchPlanContract(emptyList(), emptyList(), noResearchNeeded = true)
            require(!unnecessary || !requiresEvidence) { "Required evidence cannot be waived by the planner" }
            require(questions.isNotEmpty() || unnecessary && queries.isEmpty()) { "Empty plan is not an explicit no-research decision" }
            require(queries.map { it.id }.distinct().size == queries.size)
            return ResearchPlanContract(questions, queries, unnecessary)
        }

        fun fallback(task: String, requiresEvidence: Boolean = !isResearchConversationOnly(task)): ResearchPlanContract {
            require(task.isNotBlank()) { "A research task is required" }
            if (!requiresEvidence && isResearchConversationOnly(task)) return ResearchPlanContract(emptyList(), emptyList(), noResearchNeeded = true)
            val segments = fallbackTaskSegments(task)
            val questions = segments.mapIndexed { index, text ->
                ResearchQuestion("Q${index + 1}", text, "Relevant evidence with explicit source and limitations; all accepted task segments and exclusions remain binding")
            }
            return ResearchPlanContract(
                questions,
                questions.mapIndexed { index, question -> ResearchQuery("QRY${index + 1}", question.text.take(500).trimEnd(), listOf(question.id)) },
                fallback = true
            )
        }

        /** A malformed planner cannot erase late constraints by truncating the accepted task. */
        private fun fallbackTaskSegments(task: String): List<String> {
            val segments = mutableListOf<String>()
            var start = 0
            while (start < task.length) {
                while (start < task.length && task[start].isWhitespace()) start++
                if (start == task.length) break
                var end = minOf(task.length, start + 1000)
                if (end < task.length) {
                    if (Character.isHighSurrogate(task[end - 1]) && Character.isLowSurrogate(task[end])) end--
                    val boundary = (end - 1 downTo start + 500).firstOrNull { task[it].isWhitespace() }
                    if (boundary != null) end = boundary
                }
                segments += task.substring(start, end).trim()
                require(segments.size <= 64) { "RESEARCH_PLAN_CAPACITY: The complete accepted task exceeds 64 fallback segments; no clauses were waived" }
                start = end
            }
            return segments
        }
    }
}

fun parseQuestions(rows: JsonArray): List<ResearchQuestion> {
    require(rows.size <= 64) { "Too many research questions" }
    return rows.mapIndexed { index, row ->
        val obj = row as? JsonObject
        val text = if (row is JsonPrimitive && row.isString) row.content else obj?.planText("text").orEmpty().ifBlank { obj?.planText("question").orEmpty() }
        val evidence = obj?.planText("evidenceNeeded").orEmpty().ifBlank { obj?.planText("evidence_needed").orEmpty() }
        val id = obj?.planText("id").orEmpty().ifBlank { "Q${index + 1}" }
        require(text.isNotBlank() && text.length <= 1000 && evidence.length <= 2000 && id.matches(Regex("[A-Za-z0-9_-]{1,64}"))) { "Invalid research question" }
        ResearchQuestion(id, text, evidence, (obj?.get("requirement") as? JsonObject)?.let { kotlinx.serialization.json.Json.decodeFromJsonElement(ResearchEvidenceRequirement.serializer(), it) })
    }.also { require(it.map { q -> q.id }.distinct().size == it.size) { "Duplicate question IDs" } }
}

private fun JsonObject.planText(key: String): String {
    val value = get(key) ?: return ""
    require(value is JsonPrimitive && value.isString) { "$key must be a string" }
    return value.content
}
